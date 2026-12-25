# S6 – reply, reaction, recall, group chat (M3-05, 06, 07, M4-01, 02, 03): design notes

Requirements: stories and acceptance criteria in the user-story doc. API: contract v0.3 sections 1, 2.4, 2.5, 3, 5.
Screens: approved wireframe (`Main.dc.html`, `CreateGroup`, `GroupInfo`). This note only records what those leave open.
Kam reviews it with the S6 pull requests.

## Scope
- In: reply, 6 reactions, recall within 24 h, create group, group chat, add/remove members (owner only), member list,
  system messages `group.created`, `member.added`, `member.removed`.
- S7: leave, dissolve, rename, group avatar (needs upload), mute, the "members may add" setting.

## API decisions
- `POST /conversations/group {name?, memberIds}` -> `201 Conversation`. `memberIds`: deduplicated, without the caller,
  2..99, all friends. `422 GROUP_TOO_SMALL | GROUP_FULL | NOT_FRIENDS`. `name` trimmed, at most 100; blank = unnamed.
  For an unnamed group the server returns `name` = first 3 members' display names joined by ", " (differs from the
  contract's "client composes it": the list has no member names).
- `POST /conversations/{id}/members {userIds}` -> `200 Conversation`; owner only (`403 FORBIDDEN`); friends of the owner;
  existing members are ignored; `422 GROUP_FULL`. `DELETE /conversations/{id}/members/{userId}` -> `204`; owner only;
  the owner cannot remove themselves (`400 VALIDATION_FAILED`, fields `userId`); a non-member is `204`.
  Member endpoints on a direct conversation -> `400 VALIDATION_FAILED` (GET members still works).
- `POST /messages/{id}/recall` -> `200 Message` (idempotent). `403 NOT_SENDER`, `422 RECALL_WINDOW_EXPIRED`.
- `PUT /messages/{id}/reaction {type}` and `DELETE /messages/{id}/reaction` -> `200 Message`.
  Types: `like love haha wow sad angry`. Recalled or system message -> `400 VALIDATION_FAILED`.
- A message the caller cannot see (not a member: `403 NOT_MEMBER`; sent before they joined: `404 NOT_FOUND`).
- `replyToId` (REST and `/app/messages.send`): same conversation, visible to the sender, not system, not recalled;
  otherwise `VALIDATION_FAILED`, fields `replyToId`.
- `replyTo.preview` is `string | null` and `replyTo.sender` may be null. Preview is null when the original was recalled
  or was sent before the viewer joined.

## Behaviour
- New members see only messages with `seq > joinedSeq` (history, reply previews, events). Their `lastReadSeq` starts at
  `joinedSeq`.
- `MessageDto.myReaction` and `replyTo` are per viewer, also in `message.new`.
- Group create: `conversation.created` to all, then `message.new` (system). Add: `conversation.created` to the added,
  `conversation.updated` to the others, then `message.new` (system) to all. Remove: `conversation.removed
  {conversationId, reason:"removed"}` to the removed; `conversation.updated` and the system `message.new` to the rest.
- `message.recalled {conversationId, messageId, seq}`; `reaction.updated {conversationId, messageId, reactions, userId,
  type|null}`; both to all members who can see the message.
- System message: `type:"system"`, `sender:null`, `content:null`, `system:{event, actor, targets, data:{}}`.
  List preview: `type:"system"`, `text:null`. It counts as unread like any message.
- A recalled last message: preview `recalled:true`, `text:null`.
- Block and friends-only rules apply to direct chats only.

## Data
- Groups reuse `conversations` and `participants` (+ `joinedSeq`, `joinedAt`); add `type`, `name`, `ownerId`. Documents
  without `type` are direct. Groups get a synthetic unique `pairKey` so the existing unique index stays as it is.
- Messages add `type`, `system`, `replyToId`, `reactions` (userId -> type), `recalled`.

## Client
- "+" next to the list opens the create-group dialog; an info button in a group header opens the group panel.
- Group bubbles from others show avatar and name; system messages are centered text translated from `system.event`.
- Message actions (reply, react, recall) on hover and focus, reachable by keyboard and touch. Recall only on own
  messages younger than 24 h, with a confirm dialog.
- Group receipts: small avatars of members whose `lastReadSeq` reached my last message; otherwise sent/delivered.
- Removed while the chat is open: keep the loaded messages read-only with a notice; the list drops the conversation.
