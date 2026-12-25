# S5 – 1-1 chat (M3-01, 02, 03, 11, 12): design notes

Requirements are the stories and acceptance criteria in `docs/source/02-user-stories-mvp.md`; the API is contract v0.3
(`web-chat/docs/plan/05-api-contract.md`, sections 1, 2.4, 2.5, 3, 5); the screen is the approved wireframe
`web-chat/docs/design/Main.dc.html`; the client realtime flow is `web-chat/docs/plan/06-kien-truc-frontend.md` section 5.
This note only records what those leave open. Kam reviews it with the S5 pull requests.

## Scope

- Direct conversations, text messages only. No group, reply, reaction, recall, typing (M3-04, Should), attachments,
  message-request folder (M2-07, ADR 0004 folders), push.
- REST: `GET /conversations` (`cursor`, `limit`, `updatedAfter`), `GET /conversations/{id}`, `POST /conversations/direct`,
  `GET /conversations/{id}/members`, `GET|POST /conversations/{id}/messages` (`beforeSeq`, `afterSeq`, `limit`),
  `POST /conversations/{id}/read`.
- STOMP: `/app/messages.send`, `/app/messages.delivered`, `/app/messages.read`; acks on `/user/queue/acks`; events
  `conversation.created`, `message.new`, `delivery.updated`, `read.updated`.

## Data

- `conversations`: `type=direct`, unique `pairKey`, two participants `{userId, lastReadSeq, lastDeliveredSeq}` embedded,
  `lastSeq`, `lastMessage`, `createdAt`, `updatedAt`.
- `messages`: unique `(conversationId, seq)` and unique `(senderId, clientMsgId)`. `seq` comes from an atomic `$inc` on the
  conversation. A lost duplicate race may leave a gap: **clients must not assume `seq` is contiguous.**

## Behaviour

- A conversation with no message is not listed (`lastSeq = 0`); it is still readable by id.
- First message: `conversation.created` to both participants, then `message.new`. `message.new` goes to every session of
  both participants, the sender included.
- Sending sets the sender's `lastReadSeq` and `lastDeliveredSeq` to the new `seq`, so `unreadCount = lastSeq - lastReadSeq`.
- `delivered` and `read` only move forward, are capped at `lastSeq`, and publish only when the value changes. Read
  implies delivered. The peer's values for the status ticks come from `GET .../members`.
- Messaging policy (ADR 0004 without folders): recipient blocked sender -> `403 MESSAGING_RESTRICTED`; sender blocked
  recipient -> `409 USER_BLOCKED`; recipient friends-only and not a friend -> `403 MESSAGING_RESTRICTED`. Checked when a
  conversation is created and on every send. An existing conversation and its history stay readable.
- Non-participant -> `403 NOT_MEMBER`; unknown conversation -> `404 NOT_FOUND`.
- Content: trimmed, not empty, at most 5000 characters. Rate limit 20 messages / 10 s per user, then blocked 30 s
  (`RATE_LIMITED`, `details.retryAfterSec`), in memory.
- A failed STOMP send answers with an `ok:false` ack, never an `ERROR` frame (that would close the socket).
- **Security:** STOMP `SEND` is allowed only to `/app/**`. Without this a client can publish straight to
  `/user/<name>/queue/events` and forge events for someone else.
- Event `userId` fields are the `User.id`; the STOMP principal stays the username.

## Client

- `/c/:conversationId`; the conversation list is the home screen; contacts get a "message" action
  (`POST /conversations/direct`, then navigate).
- The outbox is kept in memory, sends in order per conversation, keeps the same `clientMsgId` on retry, and flushes on
  reconnect. A reload drops unsent messages.
