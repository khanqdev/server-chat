# Requirements: M2 Profile, user search, friends (M2-01..M2-05)

Status: DRAFT, waiting for owner approval. Sprint S4 (16/11 to 29/11/2026), 12 SP. Milestone 29/11: "friend requests work". Demo 1 (13/12/2026) depends on this data (see cross-story section).

Sources: `01-phan-tich-nghiep-vu.md` (M2), `02-user-stories-mvp.md` (M2-01..05), `03-roadmap-mvp-moi.md` v0.4, `05-api-contract.md` v0.2 (sections 1, 2.2, 2.3, 3.3, 4, 5).

## Goal

Let a signed-in user maintain a small public profile, find another person by exact email, and build a friend list through friend requests, with realtime notification of requests and acceptances. Friends are the basis for 1-1 chat (M3) and group creation (M4).

## Existing state (do not rebuild)

- `User` has: `id`, `username` (internal handle, JWT subject), `email`, `fullName`, `password`, `authProvider`, `googleId`, `language`, login-lock fields, `createdAt`.
- `MeResponse` (contract "Me") exists and is returned inside auth responses. `displayName` is mapped from `fullName`; `avatarUrl` and `bio` are always `null` today; `settings` are contract defaults except `language`.
- `UserRepository` has lookup by username, email, googleId.
- Error format `{ error: { code, message, details } }`, `ApiException(status, code, message)` and `ErrorCode` already follow contract 0.1. Server `message` is English debug text; clients translate by `code`.
- NOT existing: `GET/PATCH /users/me`, `GET /users/search`, `GET /users/{userId}`, any friend or friend-request data or endpoints, `bio` and avatar storage, any `friend.*` event, the `/ws` endpoint (the current endpoint is `/ws-chat`; moving to `/ws` is the other S4 technical task).

## Common rules (apply to all five stories)

- All endpoints need a valid access token; otherwise `401 UNAUTHORIZED`.
- Users are identified in the API by `id` (24-char hex string), never by `username`.
- User-facing text: the server returns only `code` (+ `details`). The Vietnamese texts below are the proposed strings for the client i18n catalogue (vi), to keep one source of truth for qa and FE. English strings are the FE's job.
- Out of scope for the whole feature (stories deferred or not in MVP): block/unblock (M2-06), "Tin nhắn chờ" (M2-07), search by phone or username, cover photo, birth date, "hide from search" toggle UI (see open questions), online/last-seen status, account deletion.

---

## M2-01 Update display name, avatar, bio (3 SP, Must)

**User story:** As a signed-in user, I want to update my display name, avatar and bio, so that people I chat with recognise me.

**In scope**
- `GET /users/me` returns my `Me` object (displayName, avatarUrl, bio, email, settings, ...).
- `PATCH /users/me` updates any of `displayName`, `bio`, `avatarFileId` (partial update; omitted fields unchanged).
- Profile edits are visible to other users through `UserSummary` (`displayName`, `avatarUrl`).

**Out of scope:** cover photo, birth date, changing email or password, changing settings (`PATCH /users/me/settings` belongs to M16), the file upload mechanism itself (M5-01/02, scheduled S7).

**Business rules**
- `displayName` is required, 2 to 50 characters (after trimming surrounding whitespace).
- `avatarFileId`: image jpg/png/webp, at most 5 MB, cropped to a square. The file must have been uploaded by the same user with purpose `avatar`.
- `avatarFileId: null` removes the avatar (back to no avatar).
- `bio`: optional, may be null or empty. Maximum length is not defined in the sources (open question).
- A user can only edit their own profile.
- Accounts created by Google sign-in use the Google name as the default displayName (already the case through `fullName`); using the Google picture as default avatar is stated in M1-08 (open question, see below).

**Acceptance criteria**
- M2-01-AC1: Given I am signed in, when I `GET /users/me`, then I get `200` with my `Me` object including `id`, `displayName`, `email`, `bio` (null if unset), `avatarUrl` (null if unset).
- M2-01-AC2: Given I send `PATCH /users/me` with `displayName` of 2 to 50 characters, then `200`, the response shows the new name, and a following `GET /users/me` returns it.
- M2-01-AC3: Given `displayName` has 1 character, 51 characters, or only whitespace, when I PATCH, then `400 VALIDATION_FAILED` with `details.fields` containing `displayName`, and nothing is changed.
- M2-01-AC4: Given `displayName` is explicitly `null` or empty, then `400 VALIDATION_FAILED` (name is mandatory).
- M2-01-AC5: Given I PATCH only `bio`, then `displayName` and avatar are unchanged.
- M2-01-AC6: Given I PATCH `avatarFileId` of a valid, completed avatar upload that I own, then `200` and `avatarUrl` in `Me` is non-null.
- M2-01-AC7: Given `avatarFileId` does not exist, is not mine, is not an avatar upload, or is a type other than jpg/png/webp, or is over 5 MB, then the request is rejected (`404 NOT_FOUND` for unknown or foreign file; `422 FILE_TYPE_BLOCKED` or `413 FILE_TOO_LARGE` for type or size), and my avatar is unchanged.
- M2-01-AC8: Given I PATCH `avatarFileId: null`, then `avatarUrl` becomes null.
- M2-01-AC9: Given another user searches me or views my profile after my edit, then they see the updated `displayName` and `avatarUrl`.
- M2-01-AC10: Given the PATCH body contains fields I may not change (`email`, `id`, `settings`), then they are ignored or rejected with `400 VALIDATION_FAILED`, and never applied.
- M2-01-AC11: Given no token, then `401 UNAUTHORIZED`.

**Error messages (vi, client catalogue):** `VALIDATION_FAILED` on displayName: "Tên hiển thị phải từ 2 đến 50 ký tự." · `FILE_TOO_LARGE`: "Ảnh đại diện tối đa 5MB." · `FILE_TYPE_BLOCKED`: "Ảnh đại diện chỉ hỗ trợ jpg, png, webp." · `UNAUTHORIZED`: "Bạn chưa đăng nhập."

**Realtime events:** none required by the contract. (Profile changes do not push to friends; they appear on next fetch. See open questions.)

**Dependency note:** avatar upload (`/uploads`, M5-01/02) is scheduled for S7, after this sprint. In S4, avatar can only be fully delivered if the upload endpoints exist (open question).

---

## M2-02 Find a person by exact email (2 SP, Must)

**User story:** As a signed-in user, I want to find another person by their exact email, so that I can send them a friend request.

**In scope**
- `GET /users/search?email=` returns at most one person and my relation to them.
- `GET /users/{userId}` returns a public profile and my relation to that user.

**Out of scope:** fuzzy or partial search, listing or browsing users, search by phone or username, search by name (M7-01 searches only my friends and groups), blocking effects.

**Business rules**
- Only an exact email match returns a result. No suggestions, no prefixes, no listings (anti-scraping).
- A user who enabled "hide from search" is not returned. The sources mention this flag but define no way to set it (open question); until decided, no user is hidden.
- Not found and hidden look identical to the caller: `404 NOT_FOUND`, same response shape and message, so existence cannot be probed.
- Result is `{ user: UserSummary, relation: RelationStatus }`. `UserSummary` has only `id`, `displayName`, `avatarUrl`. The searched email and any other private data are never returned.
- `relation` is one of `none`, `friend`, `outgoing_request`, `incoming_request`, `self`.
- Searching my own email returns me with `relation: "self"`.
- Email match is case-insensitive and ignores surrounding whitespace (open question whether the stored email is already normalised).

**Acceptance criteria**
- M2-02-AC1: Given user B exists with email `b@x.com`, when I search `b@x.com`, then `200` with B's `UserSummary` and `relation: "none"`.
- M2-02-AC2: Given the same, when I search ` B@X.COM ` (different case, surrounding spaces), then I get B.
- M2-02-AC3: Given I search `b@x` or `b` or `@x.com` (partial), then `404 NOT_FOUND`.
- M2-02-AC4: Given no user has that email, then `404 NOT_FOUND`.
- M2-02-AC5: Given B is my friend, then `relation: "friend"`; given I sent B a pending request, `outgoing_request`; given B sent me a pending request, `incoming_request`.
- M2-02-AC6: Given I search my own email, then `200` with `relation: "self"`.
- M2-02-AC7: Given the search succeeds, then the response body contains no email, no password hash, no googleId, no username.
- M2-02-AC8: Given `email` is missing, empty, or not a valid email format, then `400 VALIDATION_FAILED`.
- M2-02-AC9: Given a user hidden from search (once that flag exists), then `404 NOT_FOUND`, identical to AC4.
- M2-02-AC10: Given I `GET /users/{userId}` for an existing user, then `200` with public profile (`UserSummary`, bio, relation). Unknown id returns `404 NOT_FOUND`. Which extra fields are public is an open question.
- M2-02-AC11: Given an unauthenticated call, then `401 UNAUTHORIZED`.

**Error messages (vi):** `NOT_FOUND` on search: "Không tìm thấy người dùng." · `VALIDATION_FAILED`: "Email không hợp lệ."

**Realtime events:** none.

---

## M2-03 Send and withdraw a friend request (3 SP, Must)

**User story:** As a signed-in user, I want to send a friend request and withdraw it, so that I can connect with people and undo a mistaken request.

**In scope**
- `POST /friend-requests` with `{ toUserId }`.
- `DELETE /friend-requests/{id}` to withdraw a request I sent.
- `GET /friend-requests?direction=incoming|outgoing`: pending requests I received or sent (also serves M2-04). Cursor pagination per contract 0.

**Out of scope:** block interaction (M2-06 deferred), request messages or notes, request suggestions.

**Business rules**
- At most one pending request between two users, in either direction.
- Cannot send to myself, to an unknown user, or to someone already my friend (`409 ALREADY_FRIENDS`).
- If a pending request already exists from me to them: `409 REQUEST_EXISTS`.
- If they already sent me a pending request: sending is treated as accepting it (auto-accept); we become friends and their request becomes `accepted`.
- Limit: 30 friend requests per day per sender; over the limit returns `429 FRIEND_REQUEST_LIMIT`. What counts as one request and how the day is measured are open questions. Auto-accept should not count as a new request (proposal, confirm).
- Only the sender can withdraw, and only while the request is `pending`. A withdrawn request has status `cancelled` and no longer appears in lists.
- Concurrent duplicate sends must not create two pending requests.

**Acceptance criteria**
- M2-03-AC1: Given A and B are strangers, when A POSTs `{ toUserId: B }`, then `201` with a `FriendRequest` (`status: "pending"`, `from` A, `to` B) and it appears in A's outgoing list and B's incoming list.
- M2-03-AC2: Given A already has a pending request to B, when A sends again, then `409 REQUEST_EXISTS` and no second request exists.
- M2-03-AC3: Given A and B are friends, when A sends, then `409 ALREADY_FRIENDS`.
- M2-03-AC4: Given B has a pending request to A, when A sends to B, then A and B become friends, the earlier request is `accepted`, no pending request remains, and B receives `friend.accepted` (see events).
- M2-03-AC5: Given `toUserId` is A's own id, then the request is rejected (`400 VALIDATION_FAILED`, to be confirmed) and nothing is created.
- M2-03-AC6: Given `toUserId` does not exist or is malformed, then `404 NOT_FOUND` (unknown) or `400 VALIDATION_FAILED` (malformed).
- M2-03-AC7: Given A already sent 30 requests today, when A sends the 31st, then `429 FRIEND_REQUEST_LIMIT` and no request is created. The 30th succeeds.
- M2-03-AC8: Given A has a pending request `R` to B, when A calls `DELETE /friend-requests/R`, then `204`, `R` becomes `cancelled`, and it is gone from both lists.
- M2-03-AC9: Given user C is neither sender of `R`, when C calls `DELETE /friend-requests/R`, then it is refused (`403 FORBIDDEN`, or `404 NOT_FOUND` to avoid leaking; open question) and `R` is unchanged.
- M2-03-AC10: Given `R` is already accepted, declined or cancelled, when A withdraws it, then it is refused and no state changes (code is an open question).
- M2-03-AC11: Given two concurrent identical POSTs from A to B, then exactly one pending request exists.
- M2-03-AC12: Given `GET /friend-requests?direction=outgoing` (or `incoming`), then only my pending requests of that direction are returned, newest first, with `nextCursor`. Missing or invalid `direction` returns `400 VALIDATION_FAILED`.
- M2-03-AC13: Given A sends a request, then B receives `friend.requested` on `/user/queue/events` on every device with an open connection.

**Error messages (vi):** `ALREADY_FRIENDS`: "Hai bạn đã là bạn bè." · `REQUEST_EXISTS`: "Đã có lời mời kết bạn đang chờ." · `FRIEND_REQUEST_LIMIT`: "Bạn đã gửi quá 30 lời mời hôm nay. Vui lòng thử lại vào ngày mai." · `NOT_FOUND`: "Không tìm thấy người dùng hoặc lời mời." · `VALIDATION_FAILED` (self): "Bạn không thể kết bạn với chính mình."

**Realtime events**
- `friend.requested`, data `FriendRequest`, sent to the recipient (all their devices).
- No event is defined for withdrawal (see open questions).

---

## M2-04 Accept or decline a friend request (2 SP, Must)

**User story:** As a signed-in user, I want to accept or decline a friend request I received, so that I control who becomes my friend.

**In scope**
- `POST /friend-requests/{id}/accept`, `POST /friend-requests/{id}/decline`.
- Incoming list from `GET /friend-requests?direction=incoming` (defined in M2-03).

**Out of scope:** ignoring or blocking the sender (M2-06), notifying the sender about a decline.

**Business rules**
- Only the recipient (`to`) of a `pending` request can accept or decline.
- Accept: both users become friends (symmetric relation), request status becomes `accepted`.
- Decline: status becomes `declined`; no friendship is created; the sender is not notified.
- A processed request cannot be processed again.
- Whether the sender may send a new request after a decline is not defined (open question).

**Acceptance criteria**
- M2-04-AC1: Given B has a pending incoming request `R` from A, when B accepts, then `200` with `FriendRequest` (`status: "accepted"`), A appears in B's friends and B appears in A's friends, and `R` is no longer in any pending list.
- M2-04-AC2: Given the same, when B accepts, then A receives `friend.accepted` with `{ user: UserSummary of B }` on every connected device.
- M2-04-AC3: Given `R` pending, when B declines, then `200` with `status: "declined"`, no friendship exists, and `R` is gone from B's incoming and A's outgoing lists.
- M2-04-AC4: Given B declines, then A receives no event and no error text revealing the decline.
- M2-04-AC5: Given a user who is not the recipient (including the sender A) calls accept or decline on `R`, then it is refused (`403 FORBIDDEN` or `404 NOT_FOUND`, open question) and `R` is unchanged.
- M2-04-AC6: Given `R` was already accepted, declined or cancelled, when B accepts or declines again, then it is refused and no state changes (code is an open question; accept after cancel must not create a friendship).
- M2-04-AC7: Given an unknown or malformed `id`, then `404 NOT_FOUND`.
- M2-04-AC8: Given B double-submits accept concurrently, then exactly one friendship exists and `friend.accepted` is sent once.
- M2-04-AC9: Given A withdrew `R` just before B accepts, then B's accept is refused and no friendship is created.

**Error messages (vi):** `NOT_FOUND`: "Lời mời không còn tồn tại." · `FORBIDDEN`: "Bạn không có quyền thực hiện thao tác này."

**Realtime events**
- `friend.accepted`, data `{ user: UserSummary }` (the accepter), sent to the original sender.
- No event for decline.
- The accepter's other devices get no event; they refresh by REST (see open questions).

---

## M2-05 View friend list and unfriend (2 SP, Must)

**User story:** As a signed-in user, I want to see my friends and remove one, so that I can manage my contacts.

**In scope**
- `GET /friends?cursor=&limit=`: my friends as `UserSummary`, sorted by display name, cursor-paginated (`{ items, nextCursor }`, default limit 20).
- `DELETE /friends/{userId}`: remove a friend (symmetric: both sides stop being friends).

**Out of scope:** online status, mutual friends, friend groups or labels, blocking, search over the friend list (M7-01), automatic removal from groups.

**Business rules**
- Friendship is symmetric: one record of "A and B are friends" appears in both lists.
- Only friends are listed; pending requests are not.
- Unfriending is silent: the other person is not notified.
- After unfriending, either can send a new request (subject to the daily limit).
- Unfriending does not delete existing conversations or messages. Whether the old 1-1 conversation stays usable is decided by M3 and the `whoCanMessage` setting (open question).

**Acceptance criteria**
- M2-05-AC1: Given I have friends, when I `GET /friends`, then `200` with `items` of `UserSummary` sorted by `displayName` ascending (Vietnamese-aware order, ties broken by id) and `nextCursor`.
- M2-05-AC2: Given I have no friends, then `200` with `items: []` and `nextCursor: null`.
- M2-05-AC3: Given more friends than `limit`, then pages follow `nextCursor` with no duplicates and no gaps; the last page has `nextCursor: null`.
- M2-05-AC4: Given `limit` is missing, then the default (20) applies; `limit` over the maximum or below 1 returns `400 VALIDATION_FAILED` or is clamped (maximum is an open question).
- M2-05-AC5: Given B is my friend, when I `DELETE /friends/B`, then `204`, and B is gone from my list and I am gone from B's list.
- M2-05-AC6: Given I `DELETE /friends/X` and X is not my friend (or unknown), then `404 NOT_FOUND`.
- M2-05-AC7: Given I unfriend B, then B receives no event and no notification.
- M2-05-AC8: Given I unfriended B, then searching B shows `relation: "none"` and I can send a new request to B.
- M2-05-AC9: Given a friend changes display name or avatar, then the next `GET /friends` shows the new values.
- M2-05-AC10: Given I `DELETE /friends/{my own id}`, then `404 NOT_FOUND` (not a friend) and nothing changes.

**Error messages (vi):** `NOT_FOUND`: "Người này không có trong danh sách bạn bè."

**Realtime events:** none defined for unfriend (open question: other devices of mine and the former friend's UI stay stale until refresh).

---

## Cross-story items

**Privacy**
- Anti-scraping: no listing of users, exact email only, same `404` for "not found" and "hidden".
- Public data is limited to `UserSummary` plus `bio` on the public profile. Email, username, googleId, auth providers, settings, login-lock data are never exposed to other users.
- Pending request lists show only the two parties' `UserSummary`.
- A friend request is visible only to its sender and recipient.

**Limits and rate limits**
- 30 friend requests per sender per day (`FRIEND_REQUEST_LIMIT`, 429).
- General per-IP rate limiting already exists (`RateLimitFilter`) and applies to the new endpoints as-is. Whether `GET /users/search` needs its own stricter limit against email enumeration is an open question; nothing is specified in the contract.
- Display name 2 to 50 characters; avatar 5 MB, jpg/png/webp.

**Data that M3 (1-1 chat, Demo 1 on 13/12/2026) depends on**
- A stable user `id` (hex string) and `UserSummary { id, displayName, avatarUrl }` for every user, used as `Conversation.peer` and `Message.sender`.
- A reliable way to answer "are A and B friends?" (needed by `POST /conversations/direct` when a user's `whoCanMessage = friends`, and by group creation `NOT_FRIENDS`).
- A way for two users to find each other and become friends before Demo 1: search by email, send, accept. This must work end to end by 29/11.
- `friend.requested` and `friend.accepted` delivered over `/user/queue/events` on the new `/ws` endpoint; this couples M2 acceptance to the S4 WebSocket work.
- `UserSettings.whoCanMessage` default is `everyone` (already the contract default in `MeResponse`). M2 does not implement the setting (M16-03, S8).

---

## Open questions for the owner

1. **Avatar before upload exists.** `PATCH /users/me` takes `avatarFileId`, but the upload endpoints (`/uploads`, M5-01/02) are planned for S7, after S4. Should M2-01 in S4 deliver only displayName and bio (avatar later, when M5-01/02 lands), or should a minimal avatar upload be pulled forward? Also: does Google sign-in copy the Google picture as the default avatar (M1-08 says "Tên và ảnh Google được dùng làm hồ sơ mặc định"; the `User` model stores no picture today)?
2. **"Hide from search".** M2-02 says a user who turned on "ẩn khỏi tìm kiếm" is not found, but there is no such field in `UserSettings`, no endpoint in `PATCH /users/me/settings`, and no story. Is this flag in MVP (then which story and sprint), or is every user findable in MVP?
3. **Bio length and bio rules.** No maximum length is given for `bio`. Proposal: 0 to 200 characters. Confirm or change.
4. **Public profile fields.** Contract `GET /users/{userId}` says "public profile + relation" without a DTO. Proposal: `UserSummary` + `bio` + `relation`, no email. Confirm. Also: can anyone view any profile by id (ids are not secret once seen in a conversation), or only friends and people who share a conversation?
5. **Email matching.** Should search be case-insensitive and trimmed (proposal: yes)? Is the stored email already lower-cased on registration and Google sign-in? (The architect should verify; flagged here because it changes the AC.)
6. **Strangers can message in MVP?** M2-06 (block) and M2-07 ("Tin nhắn chờ") are deferred. Contract `POST /conversations/direct` only restricts when the peer set `whoCanMessage = friends` (M16-03, S8). So for Demo 1, can any user message any user without being friends, or must 1-1 chat require friendship? This decides whether friends are strictly needed for Demo 1.
7. **Friend request limit definition.** Is "30 per day" a calendar day (which timezone: UTC or Vietnam time) or a rolling 24 hours? Do withdrawn and declined requests still count (proposal: yes, they count; auto-accept of a reverse request does not)?
8. **Re-sending after decline or cancel.** Can A send a new request to B right after B declined (proposal: yes, within the daily limit), or is there a cool-down?
9. **Error codes for unspecified cases.** The contract has no code for: sending a request to myself, accepting or declining or withdrawing a request that is not yours, and acting on an already-processed request. Proposal: self-request `400 VALIDATION_FAILED`; not-yours `404 NOT_FOUND` (does not leak existence); already-processed `404 NOT_FOUND`. Alternative is adding new codes (e.g. `403 FORBIDDEN`, `409 REQUEST_NOT_PENDING`) to the contract. Which one?
10. **Missing realtime events.** Contract 3.3 has only `friend.requested` (to recipient) and `friend.accepted` (to sender). Nothing is defined for: request withdrawn (recipient's UI shows a dead request), request declined, unfriend, my own other devices after I accept or send (multi-device sync, M1-05), or profile change of a friend. Accept that these refresh only by REST, or add events (e.g. `friend.request.cancelled`, `friend.removed`)? Contract section 6 says new events can be added without changing existing ones.
11. **Auto-accept notification.** On auto-accept (A sends while B already asked A), the contract says "tự chấp nhận". Who gets `friend.accepted`: only B (the original sender, per contract 3.3), or both?
12. **Unfriend and existing 1-1 chat.** After unfriending, what happens to the existing 1-1 conversation? Proposal: history stays and the conversation stays open, unless the peer has `whoCanMessage = friends`. Also: is a removed friend still allowed in groups the user created (contract only checks friendship at group creation)?
13. **Search enumeration limit.** Should `GET /users/search` have its own rate limit (for example 10 per minute per user) in addition to the global per-IP limit? The contract does not set one.
14. **Friends sort order.** "Sorted by name": is Vietnamese-aware, accent-aware collation required, or is simple case-insensitive ordering acceptable? Maximum `limit` for list endpoints (proposal: 50)?
15. **Display name rules.** Is trimming applied, and may a name contain any characters (emoji, digits)? Do existing registration validation rules (2 to 50) already match? Do existing accounts that have no `fullName` or a name outside 2 to 50 need migration or a forced update?

## Source documents that look wrong, stale or contradictory (report to Lead; agents do not edit `docs/source/`)

- `02-user-stories-mvp.md` (v0.2) still lists M2-06 as **Must** and M2-02's AC mentions "ẩn khỏi tìm kiếm", but the roadmap v0.4 moves M2-06 out of MVP; the story file was not updated. The roadmap says Must + Should deferred = 22 + 37 SP, while this file's M2 summary row (7 stories, 18 SP) still counts M2-06 and M2-07.
- `01-phan-tich-nghiep-vu.md` (M2) describes search by phone, email or username, cover photo, birth date, blocking in MVP, and "Tin nhắn chờ"; `02` and `05` narrow this to exact email and deferred block. Not a defect, but `01` is not the current scope; the roadmap, then `02`, then `05` win.
- `05-api-contract.md` section 7 still lists MVP gọn exclusions (block) but section 2 and `02` have no `GET /users/me` conflict: `GET /users/me` is listed as an endpoint to build, while `MeResponse` already exists inside auth responses only. Not wrong, but note that no endpoint returns it yet.
- `05-api-contract.md` base URL is `/api/v1`; the code reads the prefix from `app.api.prefix`. `CLAUDE.md` says the contract wins; the architect should confirm the prefix value matches `/api/v1`.
- `05-api-contract.md` says the server does not return translated text (client translates by `code`), while the brief for this requirement and `CLAUDE.md` mention Vietnamese user-facing server messages. The code already follows the contract (`ErrorCode`, English `message` for debugging). This file therefore lists Vietnamese strings as client catalogue text, keyed by code. Please confirm that is the intended rule for M2 (and tell the Lead if `CLAUDE.md` should be updated).
- `03-roadmap-mvp-moi.md` header says "MVP gọn (117 SP)" in the v0.2 note and 120 SP elsewhere (117 + 3 for M16-02). Consistent once the v0.3 note is read, but easy to misread.
