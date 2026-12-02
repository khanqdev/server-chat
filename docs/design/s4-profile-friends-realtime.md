# S4 – Profile, friends and realtime: backend design

Requirement: `docs/requirements/s4-profile-friends-realtime.md`. The API itself is already designed in
`web-chat/docs/design/s4-profile-friends-realtime.md` section 9 and contract v0.3 (cited below as A1…D2); this document
only adds what is backend-specific: models, indexes, concurrency, security wiring, and where the backend differs or
fills a gap (section 7, for Kam to approve).

## 1. Packages and files

```
controller/  UserController (/users/**), FriendController (/friends/**, /friend-requests/**)
dto/         UserSummary, UpdateMeRequest (JsonNode based), UserLookupResponse, FriendRequestResponse, PageResponse<T>
model/       User (+ bio), FriendRequest, Friendship
repository/  FriendRequestRepository, FriendshipRepository
service/     UserService (profile, search, relation), FriendService (requests, friends, limit), EventPublisher (STOMP events)
security/    JwtAuthenticationFilter (new, REST), JwtChannelInterceptor (rewritten for /ws), StompErrorHandler, WsSessionExpiry
config/      WebSocketConfig (/ws, heartbeat, TaskScheduler)
```

## 2. Data model (MongoDB)

**`users`** (existing): add `bio: String | null`. `fullName` stays the field behind `displayName`. No migration needed: missing `bio` reads as `null`.

**`friend_requests`**

| Field | Type | Notes |
|---|---|---|
| `_id` | ObjectId | request id returned to clients |
| `fromId`, `toId` | String | user ids |
| `pairKey` | String | `min(fromId,toId) + ":" + max(...)`, same for both directions |
| `status` | `pending \| accepted \| declined \| cancelled` | |
| `createdAt` | Instant | |
| `respondedAt` | Instant? | set when it leaves `pending` |

Indexes:
- `pairKey` **unique, partial `{status: "pending"}`**: at most one pending request per pair, in either direction. This is the pair lock of B4.
- `{toId, status, createdAt desc}` and `{fromId, status, createdAt desc}`: the two list queries (B3).
- `{fromId, createdAt}`: the rolling 24 h count (B5). Old non-pending docs are kept (they feed the count; ~100 users, small).

**`friendships`**: one doc per pair.

| Field | Type | Notes |
|---|---|---|
| `_id` | ObjectId | |
| `pairKey` | String | **unique** |
| `userIds` | String[2] | indexed (multikey), `find({userIds: me})` lists my friends |
| `createdAt` | Instant | |

## 3. REST behaviour beyond section 9

- **Auth for REST.** Today there is no JWT filter on the HTTP chain (only the STOMP interceptor), so `anyRequest().authenticated()` rejects everything outside `/auth/**`. Add `JwtAuthenticationFilter` (before `UsernamePasswordAuthenticationFilter`): valid Bearer → `Authentication` whose name is the **user id**. Missing/invalid → the existing entry point returns `401 UNAUTHORIZED`; expired → `401 TOKEN_EXPIRED` so the FE refreshes.
- **JWT subject becomes the user id** (was the internal `username`). REST and STOMP then both identify the user without a DB lookup, and the STOMP principal is the user id that `convertAndSendToUser` needs (C2). Tokens stay HS256, 15 min. Access tokens issued before the deploy fail once with 401 and the FE refreshes; refresh tokens are unaffected.
- **PATCH /users/me (A1).** Body read as `JsonNode` so "absent" and `null` differ. `displayName`: must be a string if present (`null` → invalid), trim, 2–50. `bio`: string or `null`, trim, ≤160, blank → `null`. All invalid fields are reported together in `details.fields`.
- **Search (A3).** `email` trim + lower-case (same normalisation as registration), `@Email`-style check → `VALIDATION_FAILED {fields:["email"]}`. Lookup by the unique `email` index. Limit 20/min per user (Bucket4j in a Caffeine cache, like `RateLimitFilter`) → `429 RATE_LIMITED` + `Retry-After`.
- **Relation** for search and `/users/{id}`: `self` if same id; `friend` if a friendship with the pairKey exists; else the pending request by pairKey gives `outgoing_request` / `incoming_request` and `requestId`; else `none`.
- **Friend list (B1).** Load my friendships, then the users, sort in Java with `Collator(vi)` at `PRIMARY` strength (case- and diacritic-insensitive), tie-break by id. Cursor = base64url of the last item's id; the next page starts after it in the sorted list. Bad cursor (not decodable or not a 24-hex id) → `VALIDATION_FAILED {fields:["cursor"]}`. `shortcut:` whole list sorted in memory, fine for ~100 users; move to a Mongo collation query if lists grow past a few thousand.
- **Request lists (B3).** Mongo query sorted `createdAt desc, _id desc`; cursor = base64url of `createdAt|id` of the last item.
- **Send (B4/B5)**, in this order:
  1. `toUserId` not a 24-hex id or equals me → `400 VALIDATION_FAILED {fields:["toUserId"]}`; unknown → `404`.
  2. Friendship exists → `409 ALREADY_FRIENDS`.
  3. Pending by `pairKey`: from me → `409 REQUEST_EXISTS`; from them → **auto-accept**: atomically flip theirs to `accepted` (`findAndModify` with `status: pending`), upsert the friendship, insert *my* request with `status: accepted` (so it counts toward B5), return it as `201`, and send `friend.accepted { user: me }` to them.
  4. Limit: count my requests with `createdAt > now - 24h`; ≥ 30 → `429 FRIEND_REQUEST_LIMIT`, `retryAfterSec = oldest.createdAt + 24h - now` (≥ 1), same value in `Retry-After`.
  5. Insert pending. A `DuplicateKeyException` on the partial index means the other side (or a double click) won the race: go back to step 2 once. This gives exactly one friendship for simultaneous sends.
  6. `201`, then `friend.requested` (the FriendRequest) to the recipient.
- **Accept / decline / withdraw (B6–B9).** One `findAndModify` on `{_id, toId|fromId: me, status: pending}`; `null` or a malformed id → `404 NOT_FOUND`. Accept then upserts the friendship (`pairKey` unique, upsert is idempotent) and sends `friend.accepted { user: accepter }` to the sender.
- **Unfriend (B2).** `deleteByPairKey`, always `204`.
- `UserSummary.avatarUrl` is always `null` in S4.

## 4. Realtime (C1–C5)

- `WebSocketConfig`: `addEndpoint("/ws")` **without SockJS**, `setAllowedOriginPatterns(ALLOWED_ORIGINS)`; simple broker on `/queue` with heartbeat `10000,10000` and a `ThreadPoolTaskScheduler`; user prefix `/user`; app prefix `/app`.
- `JwtChannelInterceptor` (inbound):
  - `CONNECT`: `Authorization: Bearer` → principal name = user id. Missing/bad → `UNAUTHORIZED`, expired → `TOKEN_EXPIRED` (thrown as a `MessageDeliveryException` carrying the code).
  - `SUBSCRIBE`: only `/user/queue/events` and `/user/queue/acks`; anything else → `FORBIDDEN`.
  - `SEND`/`SUBSCRIBE` without a principal → `UNAUTHORIZED`. Sender trust rule is unchanged: identity only from the principal.
- `StompErrorHandler` (`registry.setErrorHandler`): turns those exceptions into `ERROR` with header `message: <CODE>`, `content-type: application/json`, body `{"error":{"code":"<CODE>"}}`. Spring closes the socket after an `ERROR` frame.
- **Expiry while connected**: on `CONNECT` the interceptor schedules a task at the token's `exp` that sends `ERROR TOKEN_EXPIRED` to that session through `clientOutboundChannel` (which closes it); the task is cancelled on `SessionDisconnectEvent`.
- `EventPublisher.publish(userId, type, data)` sends `{ type, ts, data }` with `convertAndSendToUser(userId, "/queue/events", …)`, called after the DB write succeeds.
- `RateLimitFilter` skips `/ws` (one upgrade request per connection; the old `/ws-chat` exemption goes with it).

## 5. Legacy realtime code

`/ws-chat` (SockJS), `ChatController` (`/app/chat.*`), `WebSocketEventListener`, the `ChatMessage` model and `MessageRepository` were a test version that does not match the contract (CLAUDE.md, MVP status). They share the inbound channel with `/ws`, so the subscribe whitelist and the user-id principal would break them anyway. **Recommended: remove them in this sprint** (section 7, D-1); the chat sprint builds `messages` to the contract.

## 6. Tests

Integration tests (`@Import(TestcontainersConfiguration)`, `@ActiveProfiles("test")`, `@Testcontainers(disabledWithoutDocker = true)`), using `MockMvc` with real JWTs:
- `UserControllerIT`: me, patch (trim, bio null/blank, too long → fields), search (self, none, 404, bad email, relation + requestId).
- `FriendControllerIT`: send/withdraw/accept/decline, 404 rules (B9), ALREADY_FRIENDS, REQUEST_EXISTS, auto-accept, limit 30 + Retry-After, unfriend idempotent, friend list order (Vietnamese names) and cursor, concurrent cross-send → one friendship.
- `WebSocketIT`: plain WebSocket STOMP client; CONNECT without/with bad/with expired token → `ERROR` code; valid CONNECT + subscribe `/user/queue/events` receives `friend.requested`; subscribe to `/topic/x` → `ERROR FORBIDDEN`.

## 7. Differences from the frontend docs and gaps filled (for Kam)

1. **D-1 Remove the legacy `/ws-chat` code** (section 5). Recommended. Alternative: keep it on a separate channel, which costs extra config and still needs rework in the chat sprint.
2. **JWT subject = user id** (section 3). No FE change: the FE treats the token as opaque.
3. **"Hidden from search" does not exist yet** (no privacy setting in MVP), so search returns 404 only for unknown emails. The identical-body rule is kept for when it is added.
4. **`GET /users/{id}`** (not specified in v0.3, not used by the FE): returns the same shape as search, `{ user, relation, requestId }`, `404` if unknown.
5. **Auto-accept response (B4)** is a new request *from me to them* with `status: "accepted"`. This matches the FE code (`useSendRequest` drops incoming requests whose `from.id === request.to.id`). The FE MSW mock returns the reverse request instead, a small mock bug the FE can fix later.
6. **Search limit** 20/min/user is implemented (A3 said "recommended"). It is per server instance, in memory.
7. **Limit race (B5)**: two sends at exactly 29/30 in the same millisecond may both pass. `shortcut:` acceptable for ~100 users.
8. **Forbidden subscribe** uses `ERROR message: FORBIDDEN` (C3 only said "rejected with ERROR").
