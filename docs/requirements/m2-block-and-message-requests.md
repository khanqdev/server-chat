# Requirements: M2 Block / unblock and message requests (M2-06, M2-07)

Status: DRAFT, waiting for owner decision on scope (see scope note). Not scheduled in any sprint.

Sources: `01-phan-tich-nghiep-vu.md` (M2, lines 66-67), `02-user-stories-mvp.md` (M2-06, M2-07, M16-03), `03-roadmap-mvp-moi.md` v0.4 (section 2), `05-api-contract.md` v0.2 (sections 1, 2.4, 2.5, 3.3, 7), existing `docs/requirements/m2-profile-search-friends.md`, `docs/design/m2-profile-search-friends.md`, ADR 0001 and 0002.

## Scope note (read first)

- **M2-06 (Block / unblock, 3 SP)** was moved out of MVP by roadmap v0.4 section 2 ("Dời sau ra mắt"). The temporary replacement is M16-03 "only friends can message" (`whoCanMessage = friends`). `02-user-stories-mvp.md` still lists it as Must (stale, see end of file); the roadmap wins.
- **M2-07 (Tin nhắn chờ / message requests, 3 SP)** is a **Should** story. All Should stories are deferred to the Jan-Feb 2027 update (roadmap section 2).
- Contract section 7 also lists block as a post-MVP exclusion.
- Therefore both stories are **not in the MVP scope of 120 SP**. This document records the requirements so they are ready if the owner chooses to build them. **Whether to build now or after launch is an open question for the owner (Q1); this document does not decide it.**
- Nothing here is scheduled. No sprint, no milestone, no cut-order change is implied.

## Goal

Give a user control over unwanted contact: (a) block a person so they cannot reach or find me, and (b) have messages from non-friends land in a separate "Tin nhắn chờ" inbox instead of the main inbox, with no push notification, until I accept or reply.

## Existing state (do not rebuild)

From M2-01..05 (built):
- Friendships (`friendships`, one doc per pair, `pairKey`), friend requests (`friend_requests`, partial unique index on pending `pairKey`), `FriendService`, `relationOf(me, other)` returning `none | friend | outgoing_request | incoming_request | self`, `GET /users/search?email=`, `GET /users/{userId}`, `RealtimeEventPublisher` sending to `/user/queue/events` (`friend.requested`, `friend.accepted`), daily limit of 30 requests.
- `UserSettings.whoCanMessage` exists in `MeResponse` with default `everyone`; the setting itself is M16-03 (S8) and not built.
- Contract error code `MESSAGING_RESTRICTED` (403) exists for `POST /conversations/direct` and message send.

NOT existing: any block data or endpoint, any conversation/message code in the new contract (M3 not started), "Tin nhắn chờ" inbox, presence/online status (M6-04, deferred).

## Dependencies

- **M2-06 core** (block list, block/unblock endpoints, auto-unfriend, cancel pending requests, hidden from search and profile) depends only on M2-01..05 and can be built on its own.
- **M2-06 messaging effect** ("cannot message") needs 1-1 chat: it can only be built and tested once **M3-01 (conversation list) and M3-02 (send/receive 1-1)** exist, because the check lives in `POST /conversations/direct` and message send.
- **M2-06 "cannot see online"** needs presence (M6-04), which is deferred. The rule is recorded but cannot be built or tested until presence exists.
- **M2-07 entirely** depends on M3-01 and M3-02 (conversations, message delivery, unread counts) and on M6 notifications (M6-01/02 push, to be suppressed for requests). Only the product rules can be agreed now; nothing is testable before M3-01/M3-02.
- **M16-03** (`whoCanMessage`, S8) interacts with both (see Cross-story section).

## Common rules

- All endpoints need a valid access token, otherwise `401 UNAUTHORIZED`.
- Users are identified by `id` (24-char hex), never by username.
- The server returns only `code` (+ `details`); Vietnamese strings below are proposed client catalogue text keyed by code.
- New endpoints and events are additive; they do not change existing contract structures (contract section 6/7).
- Unfriend and block are silent toward the other person: no event, no notification.

---

## M2-06 Block and unblock a user (3 SP, deferred, was Must)

**User story:** As a signed-in user, I want to block and unblock a person, so that they cannot contact or find me.

**In scope**
- Block a user; unblock a user; list the people I blocked.
- Effects on friendship, friend requests, search, profile, and messaging (below).

**Out of scope:** report a user (M11-01, deferred), admin tools, block in group chats (a blocked user in a shared group is not removed or hidden; see Q8), blocking calls (calls are phase 2), online status itself (M6-04 deferred), temporary/timed blocks.

**Business rules**
- Block is one-directional: A blocks B. A can block any existing user other than self, whether or not they are friends.
- Blocking an already-blocked user is idempotent (success, no change).
- Blocking auto-unfriends (source: M2-06 AC). It also cancels any pending friend request between A and B in either direction (proposed, sources do not say; Q3).
- The blocked person B:
  - cannot find A by search (`GET /users/search`), same `404 NOT_FOUND` as "no such user" so the block is not revealed;
  - cannot open A's profile by id (proposed: same `404 NOT_FOUND`; sources do not say, Q4);
  - cannot send A a friend request (proposed: `404 NOT_FOUND`, not revealing the block; Q3);
  - cannot message A: sending fails with a "Không thể gửi tin nhắn" result (no wording or code in the contract, Q5);
  - cannot see A's online status (applies once presence exists);
  - receives **no notification** that they were blocked, and no event.
- A, the blocker, is not restricted by the block in the same way: A sees B in search/profile with `relation: "blocked"` (proposed new value, Q6) so the UI can offer "Unblock". Whether A can message B while B is blocked is not stated (Q7).
- Unblock: removes the block only. It does **not** restore the friendship, and cancelled friend requests do not come back. Either side can send a new friend request afterwards (subject to the daily limit).
- Existing conversations and message history are not deleted by block or unblock.

**Acceptance criteria**

- M2-06-AC1: Given A and B are strangers, when A blocks B, then `204` (or `200`; code is a design choice) and B appears in A's blocked list.
- M2-06-AC2: Given A and B are friends, when A blocks B, then they are no longer friends: B is gone from A's `GET /friends` and A is gone from B's.
- M2-06-AC3: Given a pending friend request exists between A and B in either direction, when A blocks B, then that request becomes `cancelled`, and it is gone from both users' incoming and outgoing lists. (Subject to Q3.)
- M2-06-AC4: Given A blocked B, when B searches A's exact email, then `404 NOT_FOUND`, with a body identical to "no such user".
- M2-06-AC5: Given A blocked B, when B calls `GET /users/{A}`, then `404 NOT_FOUND` (subject to Q4).
- M2-06-AC6: Given A blocked B, when B sends a friend request to A, then it is refused and no request is created, and the response does not reveal the block (subject to Q3).
- M2-06-AC7: Given A blocked B, when B tries to open a 1-1 chat with A or send a message to A, then the send is refused, nothing is stored or delivered to A, and B's client shows "Không thể gửi tin nhắn". (Testable once M3-02 exists.)
- M2-06-AC8: Given A blocked B, then B receives no event on `/user/queue/events` and no push notification, now or later, about the block or about the unblock.
- M2-06-AC9: Given A blocked B, then B cannot see A's online status. (Testable only once presence exists.)
- M2-06-AC10: Given A blocked B and then unblocks B, then `204`, B is gone from A's blocked list, and A and B are **not** friends (`relation: "none"`).
- M2-06-AC11: Given A unblocked B, then B can find A by search again, can send A a friend request, and can message A subject to the normal rules (`whoCanMessage`, message requests).
- M2-06-AC12: Given A blocks B twice, then the second call succeeds and nothing changes (idempotent). Given A unblocks someone not blocked, then it succeeds with no change (proposed idempotent; Q9).
- M2-06-AC13: Given A blocks themself, then `400 VALIDATION_FAILED`. Given an unknown or malformed user id, then `404 NOT_FOUND`.
- M2-06-AC14: Given `GET /blocks`, then I get only the users **I** blocked as `UserSummary`, cursor-paginated (`{ items, nextCursor }`); I never learn who blocked me.
- M2-06-AC15: Given A blocked B, then existing 1-1 history between A and B is not deleted.
- M2-06-AC16: Given concurrent identical block requests, then exactly one block record exists.
- M2-06-AC17: Given no token, then `401 UNAUTHORIZED`.
- M2-06-AC18: Given B blocked A (and A did not block B), then A cannot see anything in any API response that reveals the block, except that messaging to B fails as in AC7.

**Proposed endpoints (names are a suggestion for the Architect, not a design):** block, unblock, list blocked. The contract defines none; they would be added (Q10).

**Error messages (vi, client catalogue, proposed):** message send blocked: "Không thể gửi tin nhắn." · `NOT_FOUND` on search: "Không tìm thấy người dùng." · self-block: "Bạn không thể chặn chính mình."

**Realtime events:** none to the blocked user. Events to the blocker's other devices (multi-device sync) are not defined (Q11).

---

## M2-07 Messages from strangers go to "Tin nhắn chờ" (3 SP, Should, deferred)

**User story:** As a signed-in user, I want messages from people who are not my friends to go into "Tin nhắn chờ", so that strangers do not clutter or interrupt my main inbox.

**In scope**
- First message from a non-friend creates a conversation that is flagged as a message request for the recipient, shown in a separate "Tin nhắn chờ" list.
- No push notification for a request.
- Accepting the request, or replying to it, moves the conversation to the main inbox.

**Out of scope:** spam detection, report/block shortcuts on the request screen beyond using M2-06, request expiry or auto-delete, a "decline and delete" action (not in the source story; Q13), group invitations from non-friends, message previews rules beyond below.

**Business rules** (sources: M2-07 AC, `01` line 66)
- Applies when sender and recipient are **not friends** and the recipient's `whoCanMessage = everyone`.
- Sender's view: the sender sees the conversation as normal; sends are delivered (stored) and the sender is not told it is in "Tin nhắn chờ" (proposal; Q14).
- Recipient's view: the conversation appears in "Tin nhắn chờ", not in the main inbox. No push notification and no sound for it.
- Move to the main inbox when the recipient **replies** or **accepts**. After the move, the conversation behaves like any other, and later messages notify normally.
- If sender and recipient become friends (friend request accepted), the conversation should move to the main inbox (proposal; sources do not say; Q15).
- If `whoCanMessage = friends`, strangers are rejected with `403 MESSAGING_RESTRICTED` (contract); they do not reach "Tin nhắn chờ".
- If the sender is blocked by the recipient, the message is refused (M2-06) and nothing reaches "Tin nhắn chờ".
- Messages in a request are stored and unread counts are tracked, but they are shown separately and do not count in the main inbox badge (proposal; Q16).

**Acceptance criteria** (all testable only once M3-01/M3-02 and the inbox exist)

- M2-07-AC1: Given S and R are not friends and R has `whoCanMessage = everyone`, when S sends R a first message, then the message is stored and the conversation appears in R's "Tin nhắn chờ" and not in R's main inbox.
- M2-07-AC2: Given the above, then R receives no push notification and no notification sound for the message. (Realtime delivery of the message itself to R's open app is allowed and handled by M3; whether it triggers any in-app badge is Q16.)
- M2-07-AC3: Given the conversation is in R's "Tin nhắn chờ", when R replies, then it moves to R's main inbox and later messages from S notify R normally.
- M2-07-AC4: Given the same, when R accepts the request without replying, then it moves to R's main inbox.
- M2-07-AC5: Given S and R are friends, when S sends a first message, then the conversation goes to R's main inbox (not "Tin nhắn chờ").
- M2-07-AC6: Given R has `whoCanMessage = friends` and S is not a friend, then S's attempt fails with `403 MESSAGING_RESTRICTED` and nothing appears in "Tin nhắn chờ".
- M2-07-AC7: Given R blocked S, then S's attempt is refused as in M2-06-AC7 and nothing appears in "Tin nhắn chờ".
- M2-07-AC8: Given S's conversation with R is in "Tin nhắn chờ", when S sends more messages, then they are stored, appear in the same request thread, and still produce no push notification.
- M2-07-AC9: Given a conversation sits in "Tin nhắn chờ", then only R sees it there; the sender's list shows it as a normal conversation (Q14).
- M2-07-AC10: Given R accepted a request, then the move is permanent: it does not go back to "Tin nhắn chờ" on later messages.
- M2-07-AC11: Given R later blocks S (M2-06), then the conversation leaves "Tin nhắn chờ" visibility for new messages (no new messages arrive); existing history is kept (Q17).
- M2-07-AC12: Given S and R become friends while the conversation is in "Tin nhắn chờ", then it moves to the main inbox (subject to Q15).
- M2-07-AC13: Given R opens "Tin nhắn chờ" and it is empty, then an empty list is returned (`items: []`).

**Error messages (vi, proposed):** `MESSAGING_RESTRICTED`: "Người này chỉ nhận tin nhắn từ bạn bè." · list title: "Tin nhắn chờ".

**Realtime events:** none defined. A request must not trigger a push; whether an in-app event differs from a normal `message.new` is for the Architect once M3 is designed (Q16).

---

## Cross-story items

**Interaction summary (A = recipient / blocker, B = other person)**

| Situation | Result |
|---|---|
| B is blocked by A, B searches or opens A | `404 NOT_FOUND`, indistinguishable from "no such user" (Q4) |
| B is blocked by A, B messages A | Refused, "Không thể gửi tin nhắn", never in "Tin nhắn chờ" |
| B not blocked, not a friend, A `whoCanMessage = everyone` | Message goes to A's "Tin nhắn chờ" (M2-07) |
| B not blocked, not a friend, A `whoCanMessage = friends` | `403 MESSAGING_RESTRICTED` (M16-03), never in "Tin nhắn chờ" |
| B is a friend of A | Normal inbox |
| A blocks B | Friendship removed, pending requests between them cancelled |
| A unblocks B | Block removed only; friendship not restored |

**Order of checks when B tries to message A** (proposal for Architect, to confirm): blocked, then `whoCanMessage = friends` and not friend, then friend (main inbox), else message request. This keeps the block invisible to B and keeps M16-03 and M2-07 mutually exclusive per recipient setting.

**Relation to M16-03.** Roadmap replaces M2-06 temporarily with M16-03. If the owner builds M2-06 later, M16-03 stays; both coexist. If `whoCanMessage = friends` is the only control in MVP, M2-07 never triggers in practice for users who set it; for `everyone` users, M2-07 is what separates strangers from friends. Without M2-07 and without M2-06, a stranger's message from an `everyone` user lands in the main inbox (this is the MVP behaviour per M2 requirements Q6 and design decision 6, which are not yet decided for chat).

**Privacy**
- The blocked person must never learn about the block: same `404`, no events, no notifications, no list that exposes it.
- Block lists are visible only to the blocker.
- A user cannot probe whether someone blocked them (AC18).

**Limits and rate limits:** none specified. Whether blocking needs a limit against abuse is not required for ~100 users (not asked).

**Data M3/M4 will need from this feature (if built):** a single check "is there a block between A and B in either direction" and "are they friends", used by direct conversation creation, message send and (decision pending) group add (Q8).

---

## Open questions for the owner

1. **Build now or after launch?** Roadmap v0.4 defers M2-06 to after launch (replaced by M16-03) and M2-07 is Should (Jan-Feb 2027). Should either stay deferred, or be pulled into MVP? If pulled in, what is cut (cut order today: M5-03, M6-03, M4-06, M7-01)? Cost is 3 SP each, 6 SP total, and M2-07 cannot start before M3-01/M3-02.
2. **Which one if only one?** If only one is pulled in, which? (M2-06 can be built before M3; M2-07 cannot.)
3. **Friend requests and block.** Sources say block auto-unfriends only. Proposal: block also cancels pending requests in both directions, and a blocked user cannot send A a request (response looks like "user not found"). Confirm, or choose another behaviour (for example: only cancel A's own outgoing request).
4. **Profile and search for the blocked user.** Sources say blocked users cannot find the blocker in search. Proposal: also hide the profile (`GET /users/{id}`) with the same `404`. But a blocked user who already has the id (from a shared group) could otherwise see A's name and bio. Confirm.
5. **Blocked-send error.** The story shows "Không thể gửi tin nhắn" but the contract has no code. Proposal: reuse `403 MESSAGING_RESTRICTED` (same as "friends only", which also hides the block), or add a new code (for example `403 BLOCKED`, which would reveal the block and conflicts with "do not notify"). Which one?
6. **Relation value for the blocker.** Proposal: add `relation: "blocked"` (A sees B as blocked) to `RelationStatus`. This extends the contract enum (additive). Confirm, or keep the blocked list as the only way to see blocks.
7. **Can the blocker message the blocked person?** Sources do not say. Proposal: A must unblock first (a send from A to B is refused with a clear client message, not the generic one). Confirm.
8. **Block and shared groups.** Sources are silent. Proposal: block does not affect group membership or group messages (MVP-level simplicity), only 1-1 contact. Alternative: hide the blocked user's group messages for the blocker, or prevent adding blocked users to groups. Which?
9. **Unblock of a non-blocked user** and **block of self**: proposed idempotent success and `400 VALIDATION_FAILED`. Confirm.
10. **Endpoints and contract.** Block endpoints and `GET /blocks` do not exist in the contract. OK to add them additively (contract section 7 allows new endpoints without changing existing structures)? The Architect would name them.
11. **Multi-device sync.** After blocking or unblocking, should the blocker's other devices get an event, or refresh by REST (same treatment as unfriend in M2-05)? Proposal: refresh by REST.
12. **Presence.** "Cannot see online" depends on M6-04 (deferred). Confirm it is recorded only and tested when presence exists.
13. **Request actions.** The M2-07 story has only "reply or accept". Is a "decline/delete" action wanted? Without it, the recipient can only ignore or block.
14. **Does the sender know?** Proposal: the sender sees the chat as normal and is not told it went to "Tin nhắn chờ" (like Messenger). Confirm, or show "đang chờ người nhận chấp nhận".
15. **Friendship via request.** If S and R become friends while the conversation is in "Tin nhắn chờ", should it move to the main inbox automatically? Proposal: yes.
16. **Badge and unread.** Do requests count in the main unread badge? Proposal: no; "Tin nhắn chờ" has its own indicator (or none). Does the app show any in-app indicator for new requests, given "no push"?
17. **Block after request.** If R blocks S while the conversation is in "Tin nhắn chờ", is the conversation kept (history only) or removed from R's list? Proposal: kept, read-only for new messages.
18. **Who is a "stranger"?** Proposal: not friends (including former friends who unfriended, which silently makes them strangers). Confirm that an unfriended person's next message goes to "Tin nhắn chờ" and that existing conversation history from before the unfriend stays in the main inbox (M2 requirements Q12 on unfriend is still open).
19. **Message requests when `whoCanMessage = everyone` is the default.** Roadmap Demo 1 (13/12) expects two users to chat; with M2-07 off, strangers land in the main inbox. Confirm that is acceptable if M2-07 stays deferred.

## Source documents that look wrong, stale or contradictory (report to Lead; not edited)

- `02-user-stories-mvp.md` lists M2-06 as **Must** (3 SP) and counts it in the M2 total; roadmap v0.4 moved it out of MVP. The story file was not updated.
- `01-phan-tich-nghiep-vu.md` M2 describes block as part of the baseline scope ("Kết bạn, chặn", line 37) and "Tin nhắn chờ" as the stranger behaviour; this is not the current MVP scope.
- `05-api-contract.md` has no block endpoints, no `blocked` relation value, no error code for blocked sends, and no "message request" field on `Conversation`. Section 7 lists block as a post-MVP exclusion but says nothing about message requests. These would have to be added additively if the stories are built.
- `04-kien-truc-ky-thuat.md` line 43 shows `friendships` with `status` (pending/accepted/blocked) and `requestedBy`, but the built model (ADR 0002) uses separate `friend_requests` and one-document `friendships` with no `blocked` status. A block would need its own collection; the Architect should not follow `04` on this point.
