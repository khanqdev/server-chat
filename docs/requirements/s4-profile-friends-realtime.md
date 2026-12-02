# S4 – Profile, friends and realtime: backend requirements

Stories: M2-01, M2-02, M2-03, M2-04, M2-05, plus the S4 technical item (STOMP connection at `/ws`).

This document does not repeat the product work. The user-facing requirement is the frontend one, already approved by Kam:
`khanqdev/web-chat` → `docs/requirements/s4-profile-friends-realtime.md`. The API shape is pinned in
`web-chat/docs/design/s4-profile-friends-realtime.md` section 9 (A1–A3, B1–B9, C1–C6, D1–D2) and merged into the
contract as `05-api-contract.md` v0.3 (lines tagged **[v0.3]**). Where the contract copy in `docs/source/` (v0.2) and v0.3 differ, v0.3 wins.

## Scope (backend)

| Story | Endpoints |
|---|---|
| M2-01 | `GET /users/me`, `PATCH /users/me` (`displayName`, `bio`; no avatar in S4) |
| M2-02 | `GET /users/search?email=`, `GET /users/{userId}` |
| M2-03 | `POST /friend-requests`, `DELETE /friend-requests/{id}`, `GET /friend-requests?direction=outgoing` |
| M2-04 | `GET /friend-requests?direction=incoming`, `POST /friend-requests/{id}/accept`, `POST /friend-requests/{id}/decline` |
| M2-05 | `GET /friends`, `DELETE /friends/{userId}` |
| Realtime | STOMP 1.2 on plain WebSocket `/ws`, `CONNECT` auth, `ERROR` frames, heartbeat, `friend.requested`, `friend.accepted` on `/user/queue/events` |

All REST paths are under `${API_PREFIX}` (`/api/v1`) and need `Authorization: Bearer <accessToken>`.

## Acceptance criteria (backend)

- Every rule in design section 9 (A1–A3, B1–B9, C1–C5) holds, with the status codes and error codes listed there.
- Errors use the contract body `{ error: { code, message, details } }`; `VALIDATION_FAILED` lists `details.fields` with the request field names.
- `429 FRIEND_REQUEST_LIMIT` sends `Retry-After` and `details.retryAfterSec` with the same value.
- Two users sending each other a request at the same moment end with exactly one friendship.
- REST always reflects the true state (events are not replayed after reconnect).
- An integration test covers each endpoint's happy path and its main error, plus a STOMP test for CONNECT auth and one event.

## Out of scope

Avatar upload (M5), blocking (M2-06), message requests (M2-07), `friend.removed` / decline / withdraw events (C6), chat and every other event in contract section 3.3.
