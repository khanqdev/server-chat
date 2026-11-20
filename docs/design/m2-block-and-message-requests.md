# Design: M2 Block / unblock and message requests (M2-06, M2-07)

Status: DRAFT, waiting for owner approval. Input: `docs/requirements/m2-block-and-message-requests.md` (approved; owner chose to build now and accepted the product proposals), `docs/source/05-api-contract.md` v0.2 (wins on conflicts), `docs/design/m2-profile-search-friends.md`, `CLAUDE.md`.
ADRs: `docs/adr/0003-m2-block-data-model-and-semantics.md`, `docs/adr/0004-m2-messaging-policy-and-message-requests.md`.

Split: **Part A** is buildable and testable now (sections 2 to 6). **Part B** depends on M3 (1-1 chat does not exist) and is only specified here, marked "implement with M3" (section 7). The old `/ws-chat` endpoint and WebRTC are not touched.

## 1. Findings from the code (verified)

| Question | Finding |
|---|---|
| Reuse | `PairKey.of`, `PageCursor` (key + id, base64url), `PageResponse`, `UserSummary.of`, `FriendService.checkLimit`, `UserService.requireCurrent/invalid/relationOf`, `ErrorCode`, `ApiException`. Controllers take `Authentication auth`, base path `${app.api.prefix}`. |
| Relation | `UserService.relationOf(me, other)` returns `self | friend | outgoing_request | incoming_request | none`. `searchByEmail` and `publicProfile` call it. |
| Friend requests | `FriendService.sendRequest` validates the id, loads the target, then checks friendship, pending, limit, inserts. Transitions use `findAndModify` (`transition`). `unfriend` removes by `pairKey`. |
| Duplicate trap | `GlobalExceptionHandler.handleDuplicate` maps any `DuplicateKeyException` to `409 EMAIL_TAKEN`; block code catches its own (ADR 0003). |
| Missing | No block data, no `USER_BLOCKED` code, no conversations, no `whoCanMessage` storage (M16-03 not built; it is only in `MeResponse` defaults). |

## 2. Part A: data model (ADR 0003)

`blocks` (`model/Block`): `id, blockerId, blockedId, createdAt`.
- `@CompoundIndex(name="uniq_block", def="{'blockerId':1,'blockedId':1}", unique=true)`.
- `@CompoundIndex(name="blocker_created", def="{'blockerId':1,'createdAt':-1}")`.
- `repository/BlockRepository`: `existsByBlockerIdAndBlockedId`, `deleteByBlockerIdAndBlockedId` (or `MongoTemplate.remove`).

New code in `ErrorCode`: `USER_BLOCKED` (409).

## 3. Part A: REST (base `/api/v1`, Bearer token required, `401 UNAUTHORIZED` otherwise)

| Endpoint | Behaviour |
|---|---|
| `PUT /blocks/{userId}` | `204`. Self: `400 VALIDATION_FAILED` (`fields=["userId"]`). Malformed or unknown id: `404 NOT_FOUND`. Already blocked: `204`, nothing changes. |
| `DELETE /blocks/{userId}` | `204` always for a valid existing-or-not id string; malformed id: `404 NOT_FOUND`. Not blocked, or own id: `204` no-op. Removes the block only. |
| `GET /blocks?cursor=&limit=` | `200 PageResponse<UserSummary>` of users I blocked, newest block first, default limit 20, 1..50 else `400` (reuse `checkLimit`). Cursor = `PageCursor(createdAt epoch millis, blockId)`, same pattern as `listRequests`. Users that no longer exist are skipped. Never reveals who blocked me. |

`PUT`/`DELETE` by id (not `POST {userId}`) because both are idempotent and the id is the identity.

Class layout: `service/BlockService` (block, unblock, list, `isBlocked(blockerId, blockedId)`), `controller/BlockController` (`${app.api.prefix}/blocks`). `BlockService` depends on `UserService` (`requireCurrent`, `invalid`), `UserRepository`, `BlockRepository`, `MongoTemplate`; it must not depend on `FriendService` (avoid a cycle). It deletes friendship and cancels requests directly with `MongoTemplate` using `PairKey`.

### 3.1 `BlockService.block(me, targetId)`

1. `targetId` not a valid ObjectId: `404`. Equal to me: `400`. User not found: `404`.
2. Upsert `blocks` on `(me, target)` with `setOnInsert createdAt`; catch `DuplicateKeyException` as success.
3. `remove` the `friendships` doc by `pairKey` (ignore count).
4. `updateMulti` `friend_requests` where `pairKey` and `status = PENDING` to `CANCELLED`, `respondedAt = now` (either direction).
5. Return. No publisher call (nothing to B, nothing to my devices).

`shortcut:` comment: no transaction; a request inserted at the same instant may survive until the next block call; every send path re-checks the block.

### 3.2 Search, profile, relation (changes in `UserService`)

Viewer V, target T (inject `BlockRepository`):
- `searchByEmail` and `publicProfile`, after loading T: if T blocked V and V did not block T, throw the same `404 NOT_FOUND, "User not found"` used for "no such user" (identical body: AC4/AC5/AC18).
- `relationOf`: after the `self` check, if V blocked T return `"blocked"`, before friend/request checks (a block removes both, so this is only an ordering safety).
- Only the viewer's own block is ever surfaced as a value. `GET /friends`, `GET /friend-requests` need no change: friendships and pending requests are removed on block.

### 3.3 Friend requests (changes in `FriendService.sendRequest`)

After the user lookup and before the friendship/pending checks (so blocked sender cannot probe state):
- T blocked me (and I did not block T): `404 NOT_FOUND` (same body as unknown user), no request created, no event.
- I blocked T: `409 USER_BLOCKED`.
Mutual blocks: my own block wins (`409`).
`accept`/auto-accept path: no change needed because `block` cancels pending requests; tests prove a cancelled request cannot be accepted.

### 3.4 Realtime

None. Block and unblock send no event to anyone (AC8). The blocker's other devices refresh by REST. `RealtimeEventPublisher` is not called.

## 4. Part A: security and privacy

- Caller identity from the token only. Block list returns only my own blocks.
- B can never distinguish "A blocked me" from "A does not exist": same status, code, message, and no timing-heavy extra work beyond one indexed lookup.
- No block information in `MeResponse`, friends, requests or events.
- Rate limit: the general per-IP bucket applies; no extra limiter (about 100 users).

## 5. Part A: commit plan for the backend agent (small commits, each green)

Run `./mvnw test` with JDK 25 before reporting; say "skipped, no Docker" for integration tests if Docker is missing. IT style as in design `m2-profile-search-friends.md` section 8 (`@SpringBootTest` + MockMvc, `@Import(TestcontainersConfiguration.class)`, `@ActiveProfiles("test")`, `@Testcontainers(disabledWithoutDocker = true)`, mocked `SimpMessagingTemplate`).

0. `docs: M2-06/M2-07 design and ADRs 0003, 0004` (this design and the two ADRs).
1. `feat(blocks): block model and block/unblock endpoints (M2-06)`. Files: `ErrorCode.USER_BLOCKED`, `model/Block`, `repository/BlockRepository`, `service/BlockService` (block, unblock only), `controller/BlockController` (PUT, DELETE). Tests `BlockIT`: AC1 (stranger, then visible in list is covered in commit 2; here assert via repository), AC2 (friends become non-friends in `GET /friends` for both), AC3 (pending request in each direction becomes `CANCELLED` and is gone from both users' incoming/outgoing lists), AC8 (no `convertAndSendToUser` call), AC10 (unblock gives `204`, `relation` none, still not friends), AC12 (block twice, unblock non-blocked, both `204`), AC13 (self `400`, unknown and malformed id `404`), AC15 is N/A until M3 (assert friendship only), AC16 (concurrent PUTs via `ExecutorService`: exactly one `blocks` doc, all `204`), AC17 (no token `401`).
2. `feat(blocks): list blocked users with cursor (M2-06)`. `BlockService.list`, `GET /blocks`. Tests `BlockListIT`: AC14 (only my blocks, newest first, UserSummary shape, no email), the other user's list does not show me, 45 blocks paged without duplicate or gap, last `nextCursor` null, limit 0 and 51 give `400`, bad cursor `400`, deleted user skipped, empty list `items: []`.
3. `feat(blocks): hide blocker from search and profile, blocked relation (M2-06)`. `UserService` changes in 3.2. Tests `BlockVisibilityIT`: AC4 (response body identical to a search for a non-existent email: compare status, `error.code`, `error.message`), AC5 (`GET /users/{A}` is 404 for B), AC18 (B blocked A: A still finds B, relation `none`; nothing reveals the block), A sees B with `relation: "blocked"` in search and profile, mutual block (each sees `blocked`), AC11 (after unblock B finds A again, relation `none`).
4. `feat(blocks): refuse friend requests across a block (M2-06)`. `FriendService.sendRequest` changes in 3.3. Tests `BlockFriendRequestIT`: AC6 (B to A gives `404`, no `friend_requests` doc, no event), A to B gives `409 USER_BLOCKED`, mutual block gives `409`, after unblock a request works (AC11), a request cancelled by block cannot be accepted or declined (`404`, no friendship), blocking while a request is pending does not count extra toward the daily limit.
5. `test(blocks): end-to-end block flow` (optional, only if gaps remain): friends, A blocks B, unfriended, B invisible, A unblocks, both can friend again. No production code.

Deferred to part B or later (QA marks them "deferred", not "failed"): AC7 (blocked send), AC9 (presence, M6-04), AC15 (history kept, needs M3), all of M2-07.

## 6. Part A: tests that need no Docker

None needed beyond existing `PairKeyTest`/`PageCursorTest`. If the backend agent factors a pure helper, give it a plain unit test.

## 7. Part B: depends on M3 (implement with M3)

Specified here so M3's design does not need to reinvent it; do not build before M3-01/M3-02. Details and decisions: ADR 0004.

7.1 Single policy hook (implement with M3): `MessagingPolicy.decide(senderId, recipientId)` returning `DENIED_BLOCKED_BY_RECIPIENT | DENIED_SENDER_BLOCKED_RECIPIENT | DENIED_FRIENDS_ONLY | ALLOW_MAIN | ALLOW_REQUEST`. Called by `POST /conversations/direct` and by message send, before anything is stored.

| Result | Client sees |
|---|---|
| `DENIED_BLOCKED_BY_RECIPIENT` | `403 MESSAGING_RESTRICTED` (nothing stored, nothing delivered) |
| `DENIED_SENDER_BLOCKED_RECIPIENT` | `409 USER_BLOCKED` |
| `DENIED_FRIENDS_ONLY` | `403 MESSAGING_RESTRICTED` |
| `ALLOW_MAIN` / `ALLOW_REQUEST` | message stored; recipient folder `main` / `request` |

7.2 Data model (implement with M3): per-participant `folder` (`main | request`) on the direct conversation document. Sender always `main`. Set at creation. Moves to `main` on recipient reply, `POST /conversations/{id}/accept-request`, or friendship accept (`FriendService.accept` calls `conversationService.promoteRequests(a, b)`). `main` is permanent. Index for the inbox query: `(participants.userId, participants.folder, updatedAt desc)` (final shape per M3 design).

7.3 Behaviour in `request` folder (implement with M3/M6): stored and delivered in realtime with `conversation.me.folder = "request"`; no push, no sound; main badge excludes it; empty list returns `items: []`.

7.4 Tests for part B (to be written with M3): AC7, M2-07-AC1 to AC13 against the policy and the two endpoints; table-driven unit test of `decide` over (blocked either way, friends or not, `everyone` or `friends`).

## 8. Proposed contract changes (do not edit `docs/source`; Lead to forward to the owner)

- Section 2.4 (users): add `PUT /blocks/{userId}` -> `204`, `DELETE /blocks/{userId}` -> `204`, `GET /blocks?cursor&limit` -> `PageResponse<UserSummary>`.
- Type `RelationStatus`: add `"blocked"` (viewer blocked the other user).
- Error codes (section 8 table): add `USER_BLOCKED` (409, "You blocked this user; unblock first"). `MESSAGING_RESTRICTED` (403) also covers "recipient blocked you" (intentionally indistinguishable).
- Part B (with M3): `Conversation.me.folder: "main" | "request"`, `GET /conversations?folder=main|requests` (default `main`), `POST /conversations/{id}/accept-request` -> `200 Conversation`.
- Section 7 (post-MVP exclusions): block is no longer excluded if the owner approves this design.

## 9. Decisions (default, owner may override)

All items from the requirements' open questions are resolved in the ADR tables (ADR 0003: Q3, Q4, Q6 to Q12, mutual blocks, `USER_BLOCKED`; ADR 0004: Q13 to Q19). In short:
1. Build now (owner), part A first; part B with M3.
2. Block cancels pending requests both ways, refuses new ones (404 for the blocked user, `409 USER_BLOCKED` for the blocker).
3. Blocked user gets 404 on search and profile; blocker sees `relation: "blocked"`.
4. Blocked send returns `403 MESSAGING_RESTRICTED`; blocker sending gets `409 USER_BLOCKED`.
5. No events, no notifications; other devices refresh by REST.
6. Groups unaffected.
7. Idempotent block/unblock; self-block `400`; unknown id `404`.
8. Unblock does not restore friendship.
9. Folder is per participant on the conversation; permanent once `main`.

## 10. Needs the owner (summary)

- Confirm the two new API surfaces in section 8 (especially the new `USER_BLOCKED` 409 code, which is not in the contract).
- Confirm Q18 reading: an existing conversation stays in main after unfriend (differs slightly from the requirements' proposal).
- Confirm that a blocked person in a shared group is unaffected (Q8).
- Note the roadmap: this is 6 SP outside the 120 SP MVP; the Lead should confirm what is cut and update the cut order. Part B cannot start before M3-01/M3-02.
- Recommendation (not a decision): `CLAUDE.md` still says REST errors are Vietnamese text; the code sends English text plus codes (already reported in the M2 design).
