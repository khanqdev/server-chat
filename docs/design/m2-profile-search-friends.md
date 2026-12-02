# Design: M2 Profile, user search, friends (M2-01..M2-05)

> Superseded in part by `docs/design/s4-profile-friends-realtime.md` (contract v0.3): limits, auto-accept, decline, unfriend, bio length and unknown fields changed there.

Status: DRAFT, waiting for owner approval. Input: `docs/requirements/m2-profile-search-friends.md` (approved), `docs/source/05-api-contract.md` v0.2 (wins on conflicts), `CLAUDE.md`.
ADRs: `docs/adr/0001-m2-realtime-events-on-existing-endpoint.md`, `docs/adr/0002-m2-friend-data-model.md`.

## 1. Findings from the code (verified)

| Question | Finding |
|---|---|
| API prefix | `app.api.prefix=${API_PREFIX:/api/v1}`. The default equals the contract base path `/api/v1`. Controllers use `@RequestMapping("${app.api.prefix}/...")` like `AuthController`. |
| Email normalisation | Lower-cased and trimmed at registration (`OtpPolicy.normalizeEmail`, used by `RegistrationService` and `AuthService`) and lower-cased at Google sign-in (`GoogleAuthService`). Stored emails are therefore lower-case; search normalises the input the same way and uses `findByEmail`. Only legacy accounts created before email was mandatory could differ (the `email` index is sparse); no migration planned. |
| User fields | `id, username, email, fullName, password, authProvider, googleId, language, failedLoginAttempts, loginLockedUntil, createdAt`. No `bio`, no avatar field. `MeResponse.from` maps `fullName` to `displayName` and hard-codes `avatarUrl=null`, `bio=null`. Registration already validates displayName 2..50 (`@Size`) and trims it; Google users get the Google name or the email local-part. |
| Error mechanism | `ApiException(status, code, message[, details])` + `ErrorCode` string constants + `GlobalExceptionHandler` producing `{ error: { code, message, details } }`. Server messages are English debug text; the client translates by `code` (contract section 0). The Vietnamese strings in the requirements are client catalogue text. CLAUDE.md wording "Vietnamese user-facing messages" is out of date for REST errors (report to Lead). New `ApiException` messages: English. Code comments: Vietnamese. |
| Existing codes | Present: `VALIDATION_FAILED, UNAUTHORIZED, FORBIDDEN, NOT_FOUND, EMAIL_TAKEN, RATE_LIMITED`. Missing and needed: `ALREADY_FRIENDS` (409), `REQUEST_EXISTS` (409), `FRIEND_REQUEST_LIMIT` (429), `UPLOAD_NOT_FOUND` (422). |
| Trap: duplicate key | `GlobalExceptionHandler.handleDuplicate` maps ANY `DuplicateKeyException` to `409 EMAIL_TAKEN`. Friend code must catch duplicates itself (ADR 0002). |
| GAP: HTTP auth | `SecurityConfig` has `anyRequest().authenticated()` but NO filter turns the `Authorization: Bearer` header into an authentication (only `JwtChannelInterceptor` does that, for STOMP). Today every protected REST call would get 401. M2 is the first feature with protected REST endpoints, so a `JwtAuthenticationFilter` must be added first (section 2). This does not change `JwtChannelInterceptor`. |
| STOMP principal | `JwtChannelInterceptor` sets the principal name to `username`; events are addressed by `username` (ADR 0001). |
| Rate limiting | `RateLimitFilter` general bucket (60/min per IP) already covers every new endpoint. |

## 2. Prerequisite: HTTP JWT authentication filter

Add `security/JwtAuthenticationFilter extends OncePerRequestFilter`, wired in `SecurityConfig` with `addFilterBefore(..., UsernamePasswordAuthenticationFilter.class)`.
- Reads `Authorization: Bearer <jwt>`, calls `JwtTokenProvider.getValidatedUsername(token)`; if present, sets the `SecurityContext` to `UsernamePasswordAuthenticationToken(username, null, List.of())`.
- Missing or invalid token: do nothing; the existing `authenticationEntryPoint` returns `401 UNAUTHORIZED` in the contract error shape. `/auth/**` stays `permitAll` (a bad token there is simply ignored).
- Controllers take `Authentication auth`; `auth.getName()` is the username; services resolve it with `userRepository.findByUsername`. User no longer exists: `401 UNAUTHORIZED`.
- Do not expose the filter as a servlet-container bean (or disable its `FilterRegistrationBean`), otherwise it runs twice.
- Tests: valid token 200; none, garbage, expired: `401` with `error.code=UNAUTHORIZED` (covers M2-01-AC11 and M2-02-AC11).

## 3. REST API (base `${app.api.prefix}` = `/api/v1`, all need a Bearer token)

Shared DTOs (Java records in `dto/`):
- `UserSummary { id, displayName, avatarUrl }`. `displayName` = `fullName`, falling back to `username` if null. `avatarUrl` is null while no file module exists.
- `PageResponse<T> { List<T> items, String nextCursor }`.
- `FriendRequestDto { id, from: UserSummary, to: UserSummary, status ("pending"|"accepted"|"declined"|"cancelled"), createdAt }`.
- `MeResponse.from(User)` now fills `bio` and `avatarUrl` from the user.
- `RealtimeEvent { type, ts, data }` (event envelope).

### 3.1 M2-01 profile

| Endpoint | Behaviour |
|---|---|
| `GET /users/me` | `200 MeResponse`. |
| `PATCH /users/me` | Body read as `Map<String,Object>` so "omitted" differs from `null`. Allowed keys: `displayName`, `bio`, `avatarFileId`. Any other key (`email`, `id`, `settings`, ...) gives `400 VALIDATION_FAILED` with `details.fields=[key]` and nothing applied (the "rejected" branch of AC10). Empty body `{}` gives `200`, unchanged. |

Rules:
- `displayName`: if present, must be a string with trimmed length 2..50, else `400 VALIDATION_FAILED` `details.fields=["displayName"]` (null, empty, whitespace, 1 or 51 chars all fail: AC3, AC4). Stored trimmed.
- `bio`: if present, null or a string; trimmed; max 200 chars else `400`; empty string stored as null.
- `avatarFileId`: `null` clears the avatar. Non-null: in S4 always `422 UPLOAD_NOT_FOUND` (no upload module yet; nothing stored). Hook for M5: `User.avatarFileId` (String) exists now, and `avatarUrl` is derived in ONE place, `UserSummary.of(User)` (and `MeResponse.from`), which returns `null` when `avatarFileId == null` and later a URL built from the file id. M5 replaces the non-null branch with ownership/type/size checks (`404`, `422 FILE_TYPE_BLOCKED`, `413 FILE_TOO_LARGE`) without changing DTOs or the endpoint.
- Persist with `mongoTemplate.updateFirst(Query by id, Update.set(...))`, never `save()` of the whole user (it would race with the login-lock counters). Return the fresh `MeResponse`.
- `fullName` is the only profile source and every reader loads it live, so AC9 and M2-05-AC9 need no propagation.

### 3.2 M2-02 search and public profile

| Endpoint | Behaviour |
|---|---|
| `GET /users/search?email=` | `email` missing, blank, or longer than 254 chars: `400 VALIDATION_FAILED` (`fields=["email"]`). Otherwise normalise (`trim().toLowerCase(Locale.ROOT)`), `findByEmail`; none: `404 NOT_FOUND`. Found: `200 { user: UserSummary, relation }`. No email, username or googleId in the body. |
| `GET /users/{userId}` | Malformed or unknown id: `404 NOT_FOUND`. Else `200 { user: UserSummary, bio, relation }`. Any signed-in user may view any profile by id. |

Decision on an AC conflict: M2-02-AC3 says partial input (`b`, `b@x`, `@x.com`) returns 404, while AC8 says "not a valid email format" returns 400. Implemented as: only missing, blank or oversized input is 400; anything else is an exact lookup that returns 404 when there is no match. QA tests AC3 and AC8 with this reading.

Relation, one method `relationOf(meId, otherId)`: same id: `self`; friendship exists for `pairKey`: `friend`; pending request for `pairKey` with `fromUserId == me`: `outgoing_request`, else `incoming_request`; otherwise `none`.

### 3.3 M2-03 / M2-04 friend requests

| Endpoint | Success | Errors |
|---|---|---|
| `POST /friend-requests` `{toUserId}` | `201 FriendRequestDto` (pending), or `200` with the accepted request on auto-accept | see algorithm |
| `DELETE /friend-requests/{id}` | `204`, status becomes `cancelled` | not found, not mine, not pending: `404 NOT_FOUND` |
| `POST /friend-requests/{id}/accept` | `200 FriendRequestDto` (accepted) | not found, not recipient, not pending: `404 NOT_FOUND` |
| `POST /friend-requests/{id}/decline` | `200 FriendRequestDto` (declined) | same as accept |
| `GET /friend-requests?direction=incoming\|outgoing&cursor=&limit=` | `200 PageResponse<FriendRequestDto>`, pending only, newest first, default limit 20 | bad or missing direction, bad cursor, limit outside 1..50: `400 VALIDATION_FAILED` |

Send algorithm `FriendService.sendRequest(me, toUserId)`, in order:
1. `toUserId` null, blank or not a valid ObjectId: `400 VALIDATION_FAILED` (`fields=["toUserId"]`). Equal to me: `400 VALIDATION_FAILED` (`fields=["toUserId"]`). User not found: `404 NOT_FOUND`.
2. Friendship exists for `pairKey`: `409 ALREADY_FRIENDS`.
3. Pending request for `pairKey`: from me: `409 REQUEST_EXISTS`. From them: auto-accept, i.e. run the accept routine on it with me as recipient and return `200` with the accepted request. It does not count toward the daily limit. `friend.accepted` goes to the original sender (them) only.
4. Daily limit: count `friend_requests` with `fromUserId = me` and `createdAt >= startOfToday(zone)`; if >= limit: `429 FRIEND_REQUEST_LIMIT`. Config: `app.friend.request-daily-limit=30`, `app.friend.zone=Asia/Ho_Chi_Minh` (calendar day). All statuses count, so withdraw and decline give no quota back.
5. Insert `FriendRequest(PENDING)` inside `try/catch DuplicateKeyException`. On duplicate (concurrent send, M2-03-AC11) re-run steps 2-3 once: the outcome is `REQUEST_EXISTS` (same direction) or auto-accept (reverse direction).
6. Publish `friend.requested` (data `FriendRequestDto`) to the recipient. Return `201`.

Accept routine `accept(requestId, recipientId)`:
1. `findAndModify` where `id`, `toUserId = recipientId`, `status = PENDING`, set `ACCEPTED` and `respondedAt`, `returnNew`. No document: `404 NOT_FOUND`.
2. Upsert `friendships` by `pairKey` (`setOnInsert` `userIds`, `createdAt`).
3. Publish `friend.accepted` with `{ user: UserSummary(accepter) }` to the sender.

Decline: same `findAndModify` to `DECLINED`; no friendship, no event. Withdraw: `findAndModify` on `id`, `fromUserId = me`, `status = PENDING` to `CANCELLED`. After decline or cancel the sender may send again (limit still applies).

### 3.4 M2-05 friends

| Endpoint | Behaviour |
|---|---|
| `GET /friends?cursor=&limit=` | `200 PageResponse<UserSummary>`. Default limit 20, max 50; outside 1..50: `400 VALIDATION_FAILED` (reject, not clamp). Sorted by `displayName` using `Collator.getInstance(Locale.forLanguageTag("vi"))`, tie broken by id. Cursor = base64url of the last item's `displayName` + a NUL separator + `id`; the next page is items strictly after it in the same order. |
| `DELETE /friends/{userId}` | Delete the friendship by `pairKey`; deleted count 0 (not a friend, unknown, malformed, or my own id): `404 NOT_FOUND`; else `204`. No event. Conversations untouched. |

`shortcut: the whole friend list is loaded and sorted in memory; upgrade when one user can have thousands of friends.`

## 4. Realtime (ADR 0001)

Class `service/RealtimeEventPublisher`. Envelope per contract 3.3: `{ "type": "friend.requested", "ts": "<ISO-8601 UTC>", "data": <FriendRequestDto> }` and `{ "type": "friend.accepted", "ts": ..., "data": { "user": <UserSummary> } }`, sent with `convertAndSendToUser(recipient.username, "/queue/events", envelope)`. Best effort (catch and log). No new endpoint, no new `@MessageMapping`, `WebSocketConfig` unchanged. `/ws` is NOT part of this feature (separate S4 task); until it exists a client can subscribe to `/user/queue/events` over `/ws-chat`. No events for withdraw, decline, unfriend, profile change, or the actor's other devices.

## 5. MongoDB

Collections are created by Spring Data; `auto-index-creation` is already on.

`friend_requests` (`model/FriendRequest`): `id, fromUserId, toUserId, pairKey, status (enum), createdAt, respondedAt`.
- Unique partial index: `@CompoundIndex(name="uniq_pending_pair", def="{'pairKey':1}", unique=true, partialFilter="{'status':'PENDING'}")`.
- `{toUserId:1, status:1, createdAt:-1}` for the incoming list.
- `{fromUserId:1, createdAt:-1}` for the outgoing list and the daily-limit count.

`friendships` (`model/Friendship`): `id, pairKey, userIds[2], createdAt`.
- Unique index on `pairKey`; multikey index on `userIds`.

`users` (existing): add `bio` (String, nullable) and `avatarFileId` (String, nullable). No index, no migration (absent means null). No `hideFromSearch` field.

`pairKey` = smaller id + ":" + larger id (string compare of the 24-hex user ids).

## 6. Security and privacy notes

- Every endpoint is authenticated by the new HTTP filter; the caller always comes from the token, never from the body (same rule as `ChatController`). `JwtChannelInterceptor`, sender trust and refresh-token rotation are untouched.
- "Not mine", "not pending" and "unknown" all return the same `404 NOT_FOUND`, so request ids and processed state do not leak.
- Search: exact email only, no listing, response limited to `UserSummary` (plus `bio` on the profile endpoint).
- Enumeration: no extra limiter in S4; the general per-IP bucket (60/min) applies.
- Friend requests are only readable by their two parties (lists filter by caller id).
- Output is JSON; the FE must not render names or bios as HTML.

## 7. Implementation checklist (backend agent)

Suggested commit series; the first commit also contains the docs.

0. `docs`: commit `docs/requirements/`, this design, the ADRs.
1. `security/JwtAuthenticationFilter` + `SecurityConfig` wiring (section 2) with its test.
2. `exception/ErrorCode`: add `ALREADY_FRIENDS, REQUEST_EXISTS, FRIEND_REQUEST_LIMIT, UPLOAD_NOT_FOUND`. `GlobalExceptionHandler`: no change (leave `handleDuplicate` alone).
3. `model/User`: add `bio`, `avatarFileId` with getters and setters. Add `dto/UserSummary` (with `of(User)`), `dto/PageResponse`; update `MeResponse.from`.
4. `controller/UserController` (`${app.api.prefix}/users`: `me` GET and PATCH, `search`, `{userId}`) + `service/UserService` (profile update via `mongoTemplate.updateFirst`, search, public profile, `relationOf`).
5. `model/FriendRequestStatus`, `model/FriendRequest`, `model/Friendship` with the indexes above; `repository/FriendRequestRepository`, `repository/FriendshipRepository` (simple finders, `existsByPairKey`); atomic operations through `MongoTemplate`.
6. `service/FriendService` (send, withdraw, accept, decline, list requests, list friends, unfriend), a `PairKey` helper and a small cursor codec (`PageCursor`), `controller/FriendController` for `/friend-requests` and `/friends`.
7. `service/RealtimeEventPublisher` + `dto/RealtimeEvent`; call it from send, accept and auto-accept.
8. `application.properties`: `app.friend.request-daily-limit=${FRIEND_REQUEST_DAILY_LIMIT:30}` and `app.friend.zone=${FRIEND_ZONE:Asia/Ho_Chi_Minh}`; add placeholders to `.env.example`.
9. Tests below, then `./mvnw test` with JDK 25 (say "skipped, no Docker" if Docker is missing).

Conventions: code comments Vietnamese; `ApiException` messages English; no new exception handler needed.

## 8. Tests per acceptance criterion

Integration tests: `@SpringBootTest` + MockMvc, `@Import(TestcontainersConfiguration.class)`, `@ActiveProfiles("test")`, `@Testcontainers(disabledWithoutDocker = true)`. Create users through `UserRepository`, tokens through `JwtTokenProvider.generateToken(username)`. Realtime is asserted with a mocked `SimpMessagingTemplate` (verify `convertAndSendToUser(username, "/queue/events", ...)`). Pure logic (PairKey, cursor codec) as plain unit tests without Docker.

| Test class | Covers |
|---|---|
| `JwtAuthenticationFilterTest` | M2-01-AC11, M2-02-AC11 (no, garbage, expired token: 401 `UNAUTHORIZED`) |
| `UserProfileIT` | M2-01-AC1, AC2, AC3 (1, 51, whitespace), AC4 (null, empty), AC5, AC8 (`avatarFileId:null`), AC9 (other user sees new name), AC10 (`email`, `id`, `settings` give 400, unchanged). AC6 and AC7 are adapted for S4: non-null `avatarFileId` gives `422 UPLOAD_NOT_FOUND` and the avatar is unchanged; full AC6/AC7 move to M5 (QA marks them deferred) |
| `UserSearchIT` | M2-02-AC1, AC2 (case and spaces), AC3 (partial gives 404), AC4, AC5 (friend, outgoing, incoming), AC6 (self), AC7 (JSON has no `email`, `password`, `googleId`, `username` keys), AC8 (missing or blank gives 400), AC10 (profile 200 with bio; unknown and malformed id 404). AC9 not applicable (no hidden flag) |
| `FriendRequestIT` | M2-03-AC1, AC2, AC3, AC4 (auto-accept: friends, accepted, no pending, `friend.accepted` to B), AC5 (self 400), AC6 (unknown 404, malformed 400), AC7 (30th ok, 31st `429`; seed rows through the repository), AC8, AC9 (other user 404, unchanged), AC10 (accepted, declined, cancelled give 404), AC11 (concurrent POSTs via `ExecutorService`: exactly one pending document, the other `REQUEST_EXISTS`), AC12 (direction filter, newest first, `nextCursor`, invalid direction 400), AC13 (`friend.requested` sent to B's username with `FriendRequestDto` data) |
| `FriendRequestDecisionIT` | M2-04-AC1, AC2 (`friend.accepted` with `{user}` to A), AC3, AC4 (no event on decline), AC5 (sender and stranger get 404, unchanged), AC6 (already processed, accept after cancel: 404, no friendship), AC7, AC8 (concurrent double accept: one friendship, event once), AC9 |
| `FriendListIT` | M2-05-AC1 (sorted by name incl. Vietnamese accents, tie by id), AC2, AC3 (45 friends paged, no duplicate or gap, last `nextCursor` null), AC4 (default 20; limit 0 and 51 give 400), AC5 (symmetric delete), AC6 (not friend or unknown 404), AC7 (no event to B), AC8 (relation none, re-send works), AC9 (renamed friend shows new name), AC10 (own id 404) |
| `PairKeyTest`, `PageCursorTest` | order independence of `pairKey`; cursor round trip; malformed cursor gives 400 |

## 9. Decisions (default, owner may override)

1. Avatar: S4 ships displayName and bio. `avatarFileId` is in the model and PATCH; null clears; non-null gives `422 UPLOAD_NOT_FOUND` until M5-01/02. No upload endpoint pulled forward. The Google picture is not copied as default avatar (nothing to store it in yet; wire with M5).
2. Hide from search: not in MVP; every user is findable by exact email.
3. Bio: 0..200 characters, trimmed, empty stored as null.
4. Public profile: `UserSummary + bio + relation`, no email; any signed-in user can view any profile by id.
5. Email match: trim and lower-case (verified: stored emails are lower-case).
6. Strangers messaging in MVP: not decided by M2. M2 only provides the "are friends?" check (`FriendshipRepository.existsByPairKey`).
7. Daily limit: calendar day in `Asia/Ho_Chi_Minh`; withdrawn and declined requests count; auto-accept does not.
8. Re-send after decline or cancel: allowed, no cool-down.
9. Unspecified error cases: self-request `400 VALIDATION_FAILED`; not yours, already processed, unknown request: `404 NOT_FOUND`. No new codes beyond the contract list.
10. Realtime: only `friend.requested` and `friend.accepted`; nothing for withdraw, decline, unfriend, profile change, multi-device sync (clients refresh by REST). ADR 0001.
11. Auto-accept: `friend.accepted` goes to the original sender only; the actor gets the result in the HTTP response.
12. Unfriend: deletes only the friendship; conversations and group membership untouched; M3/M4 decide usability.
13. Search enumeration: no extra rate limit; the general per-IP limit applies.
14. Friends sort: Vietnamese collator, tie by id; limit default 20, max 50, out of range rejected with 400.
15. Display name: trimmed, 2..50 (same as registration), any characters; no migration of old accounts (rule enforced on PATCH only).
16. `/ws` endpoint: NOT part of M2; events use `convertAndSendToUser`, which is endpoint-agnostic (ADR 0001).
17. POST `/friend-requests` returns `201` for a new request and `200` for an auto-accept (contract is silent).

## 10. Recommendations for the owner (not decisions)

- Per-user limit on `GET /users/search` (for example 10/min) if email enumeration worries you; cheap to add later.
- Add `friend.request.cancelled` and `friend.removed` events later so a recipient's UI does not keep a dead request (contract section 6 allows new events).
- Update CLAUDE.md: REST error messages are English debug text plus codes, not Vietnamese.
- The HTTP JWT filter (section 2) was missing; confirm it is acceptable to add it inside this feature.
