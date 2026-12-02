# S4 – Profile, friends and realtime: backend design

Requirement: `docs/requirements/s4-profile-friends-realtime.md`. The API is already designed in
`web-chat/docs/design/s4-profile-friends-realtime.md` section 9 and contract v0.3 (cited as A1…D2).

The REST side of M2-01..M2-06 was built earlier on `master` (`docs/design/m2-profile-search-friends.md`,
`docs/design/m2-block-and-message-requests.md`, ADRs 0001–0004). This design keeps that code and only:

1. adds the `/ws` endpoint (C1–C5) and removes the legacy `/ws-chat` code (Kam, 2026-12-02), and
2. changes the REST behaviour where `master` differs from contract v0.3.

## 1. Realtime (C1–C5)

- `WebSocketConfig`: `addEndpoint("/ws")` without SockJS, `setAllowedOriginPatterns(ALLOWED_ORIGINS)`; simple broker on
  `/queue` only, heartbeat `10000,10000` with its own `ThreadPoolTaskScheduler` (`wsTaskScheduler`).
- `JwtChannelInterceptor`: `CONNECT` needs `Authorization: Bearer`; missing/invalid → `UNAUTHORIZED`, expired →
  `TOKEN_EXPIRED`. `SUBSCRIBE` only to `/user/queue/events` and `/user/queue/acks`, else `FORBIDDEN`.
- `StompErrorHandler`: those failures become `ERROR` with header `message: <CODE>`, `content-type: application/json`,
  body `{"error":{"code":"<CODE>"}}`. Spring closes the socket after `ERROR`.
- `WsSessionExpiry`: at `CONNECT`, schedules `ERROR TOKEN_EXPIRED` for the token's `exp` on that session through
  `clientOutboundChannel`; cancelled on `SessionDisconnectEvent`.
- The STOMP principal name stays the **username** (the JWT subject). Contract C2 says "user id"; clients cannot see the
  difference, and `RealtimeEventPublisher` already addresses users by username (ADR 0001), so no change there.
- Removed: `/ws-chat` (SockJS), `ChatController`, `WebSocketEventListener`, `ChatMessage`, `MessageRepository`.
  `RateLimitFilter` now exempts `/ws` instead of `/ws-chat`.

## 2. REST changes to match contract v0.3

| Item | `master` before | Now (v0.3) |
|---|---|---|
| A1 `PATCH /users/me` unknown fields | 400 `VALIDATION_FAILED` | ignored |
| A1 `avatarFileId` | non-null → 422 `UPLOAD_NOT_FOUND` | ignored until M5 |
| A1 bio max | 200 | 160 |
| A1 invalid fields | first one only | all in `details.fields` |
| A3 search response | `{user, relation}` | `{user, relation, requestId}`; also on `GET /users/{id}` |
| A3 malformed email | 404 | 400 `VALIDATION_FAILED {fields:["email"]}` |
| A3 search rate limit | none | 20/min/user → 429 `RATE_LIMITED` + `Retry-After` (in memory) |
| B1/B3 `limit` | 1–50, else 400 | default 20, `< 1` → 20, `> 100` → 100 (also `/blocks`) |
| B1 sort | `Collator(vi)` default strength | `PRIMARY` (case and diacritic insensitive) |
| B2 unfriend when not friends | 404 | 204 (idempotent) |
| B4 auto-accept | 200, the other person's request | 201, a new request from me to them with `status: accepted`; counts toward B5 |
| B5 limit | 30 per calendar day (Asia/Ho_Chi_Minh), no header | 30 per rolling 24 h; `Retry-After` + `details.retryAfterSec` |
| B7 decline | 200 with body | 204 |
| REST expired token | 401 `UNAUTHORIZED` | 401 `TOKEN_EXPIRED` |

`app.friend.zone` is removed. M2-06 behaviour (blocks, `blocked` relation, `USER_BLOCKED`) is unchanged.

## 3. Tests

Existing `*IT` tests were updated for the rows above. New `WebSocketIT`: CONNECT without/with bad/with expired token,
expiry while connected, forbidden subscribe, and `friend.requested` to two sessions of the recipient plus
`friend.accepted` on auto-accept.

## 4. Notes for the frontend

- Auto-accept response matches `useSendRequest`; the FE MSW mock returns the reverse request (small mock bug).
- `/blocks` and the `blocked` relation exist on the backend (M2-06) but are not in contract v0.3 yet.
