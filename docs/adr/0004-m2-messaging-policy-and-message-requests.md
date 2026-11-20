# ADR 0004: Messaging policy hook and message-request folder (implement with M3)

Status: Proposed (design stage, waiting for owner approval). Nothing here is built before M3-01/M3-02 exist.

## Context

M2-06 (blocked send), M2-07 ("Tin nhắn chờ") and M16-03 (`whoCanMessage`) all answer the same question when someone wants to message someone: is it allowed, and in which inbox does it land for the recipient? Conversations and messages do not exist in the new contract yet. If each of M3's endpoints (`POST /conversations/direct`, message send over STOMP) re-implemented the rules, they would drift. The old `/ws-chat` code is not touched and no new realtime feature uses it.

## Decision

1. One service method is the only place these rules live: `MessagingPolicy.decide(senderId, recipientId)` returning an enum:
   - `DENIED_BLOCKED_BY_RECIPIENT` -> `403 MESSAGING_RESTRICTED` (same code as "friends only", so the block is not revealed);
   - `DENIED_SENDER_BLOCKED_RECIPIENT` -> `409 USER_BLOCKED` (the sender made the block, so it may be said);
   - `DENIED_FRIENDS_ONLY` -> `403 MESSAGING_RESTRICTED` (recipient `whoCanMessage = friends` and not friends);
   - `ALLOW_MAIN` (friends, or an existing conversation already in the recipient's main folder);
   - `ALLOW_REQUEST` (not friends, recipient `everyone`).
   Order of checks: recipient blocked sender, sender blocked recipient, `friends`-only and not friend, friend, else request. `POST /conversations/direct` and message send both call it before creating or storing anything. It reads `BlockRepository` (ADR 0003), `FriendshipRepository.existsByPairKey` and the recipient's `whoCanMessage` (M16-03; until that setting is stored, treat as `everyone`).
2. The folder is stored per participant on the direct conversation: `participants[i].folder` in `{ "main", "request" }`. The sender's folder is always `main`. The recipient's folder is `request` when the policy returns `ALLOW_REQUEST` at conversation creation, else `main`.
3. The folder changes only by explicit transitions, in one atomic update on the conversation document each:
   - recipient sends a message in the conversation (reply) -> `main`;
   - recipient calls `POST /conversations/{id}/accept-request` -> `main`;
   - the two users become friends (`FriendService.accept`, including auto-accept, calls `conversationService.promoteRequests(a, b)`) -> `main`.
   `main` is permanent: later messages, unfriend, and unblock never move it back to `request`. (This answers Q18: an existing conversation stays where it is.)
4. In `request` folder: messages are stored and delivered over the realtime channel like any message, with `conversation.me.folder = "request"`; M6 push and sound are suppressed for `folder = request`; unread is tracked but the client excludes requests from the main badge. The sender is not told (`me.folder` for the sender is `main`).
5. API additions (proposed contract changes, section 8 of the design doc): `Conversation.me.folder`, `GET /conversations?folder=main|requests` (default `main`), `POST /conversations/{id}/accept-request`.
6. If the recipient later blocks the sender, the conversation and history stay as they are; the policy refuses new messages (`DENIED_BLOCKED_BY_RECIPIENT`).

## Decisions for the owner to review

| # | Question | Decision |
|---|---|---|
| Q13 | Decline/delete a request | Not built. The recipient can ignore, accept, reply, or block. |
| Q14 | Does the sender know | No. Sender sees a normal conversation. |
| Q15 | Friends via request | Conversation moves to main automatically. |
| Q16 | Badge | Requests do not count in the main badge. No server-side count endpoint; the client derives it from `GET /conversations?folder=requests`. Messages still arrive in realtime. |
| Q17 | Block after request | Conversation kept, no new messages. |
| Q18 | Unfriended person | Existing conversation stays in main (permanent rule above); only a brand-new conversation with a non-friend goes to requests. This differs slightly from the requirements' proposal (next message goes to requests) because it is simpler and avoids a conversation jumping between folders. |
| Q19 | Demo 1 | If M2-07 is not built by Demo 1, strangers land in main; acceptable. |
| new | `whoCanMessage` default | `everyone` until M16-03 stores it. |

## Consequences

- M3 gets one hook instead of scattered checks; part B tests for blocked send, friends-only and requests are written against the policy and the two endpoints.
- Folder is per participant on the conversation document, so no separate "requests" collection and no data migration when a request is accepted.
- Group chat is out of scope (no policy call); a blocked user in a shared group is unaffected (ADR 0003).
