# ADR 0003: Block data model and block semantics

Status: Proposed (design stage, waiting for owner approval)

## Context

M2-06 needs a one-directional block (A blocks B) that: removes the friendship, cancels pending friend requests, hides A from B (search, profile), refuses new friend requests from B, and is never revealed to B. Messaging effects come later with M3. Doc `04-kien-truc-ky-thuat.md` shows a `blocked` status on `friendships`; the built model (ADR 0002) has one document per friendship with no status, so that does not apply. Same constraints as ADR 0002: no transactions, atomic single-document operations, and `GlobalExceptionHandler.handleDuplicate` maps any `DuplicateKeyException` to `EMAIL_TAKEN`.

## Decision

1. New collection `blocks`: one document per directed block `{ id, blockerId, blockedId, createdAt }`. Unique index on `(blockerId, blockedId)`; index `(blockerId, createdAt desc)` for the block list. "Is there a block between A and B" is two indexed existence lookups (A->B, B->A). Not stored on `friendships`, not on `users`.
2. Block is an atomic upsert on `(blockerId, blockedId)` with `setOnInsert createdAt`. If a concurrent upsert still throws `DuplicateKeyException`, `BlockService` catches it and treats it as success (idempotent). It never reaches the global handler.
3. Order inside `block()`: (a) upsert the block (so every later check already refuses B), (b) delete the friendship by `pairKey`, (c) `updateMulti` the pending request of that `pairKey` to `CANCELLED` with `respondedAt`. No transaction. Known gap, kept as a `shortcut:` comment: a friend request being created at the very moment of the block can survive as `PENDING`; it is harmless because every send/accept path re-checks the block, and it is cancelled by a second block call.
4. Endpoints are idempotent and keyed by the target user id (`PUT /blocks/{userId}`, `DELETE /blocks/{userId}`, `GET /blocks`), see the design doc.
5. Silence: no realtime event, no notification, and no response field ever reveals "B blocked you" (404 for search/profile/friend request).
6. Unblock deletes the block only. Friendship and cancelled requests are not restored. Existing conversations and history are untouched.
7. Cancelled requests keep counting toward the sender's daily limit (same rule as withdraw, ADR 0002).

## Decisions for the owner to review (defaults adopted from the requirements)

| # | Question | Decision |
|---|---|---|
| Q3 | Friend requests | Block cancels pending requests both ways; B's request to A returns `404 NOT_FOUND` (looks like no such user). |
| Q4 | Profile/search | B gets `404 NOT_FOUND` for A in search and `GET /users/{A}`. |
| Q6 | Relation value | A sees B with `relation: "blocked"` (additive to `RelationStatus`). |
| Q7 | Blocker sends to blocked | A must unblock first. For friend requests now: `409 USER_BLOCKED` (new code, reveals nothing because A made the block). Same code for A's message send in M3. |
| Q8 | Shared groups | No effect on group membership or group messages. |
| Q9 | Idempotence | Block twice and unblock a non-blocked user both succeed with `204`. Self-block `400 VALIDATION_FAILED`. Unknown or malformed id: `404 NOT_FOUND`. Unblock of self: `204` no-op (nothing to remove). |
| Q10 | Contract | Add endpoints and values additively (design doc section 8). |
| Q11 | Multi-device | No event; the blocker's other devices refresh by REST (same as unfriend). |
| Q12 | Presence | Rule recorded only; nothing to build until M6-04. |
| new | Mutual blocks | If both users blocked each other, each sees the other as `blocked` (own block wins); the "blocked by them" 404 applies only when the viewer has not blocked the target. |
| new | New code | `USER_BLOCKED` (409) is the only new error code; the contract gets it as an addition. |

## Consequences

- Only the blocker's own block is ever visible to the blocker; the blocked person sees `404`/`MESSAGING_RESTRICTED`, identical to other cases.
- One extra indexed lookup per search, profile view, friend request and (later) message send. Fine for 100 users.
- Block survives unfriend/unblock cycles independently of `friendships` and `friend_requests`; no change to ADR 0002 collections or indexes.
- Blocking does not stop the blocked person seeing the blocker's messages in a shared group (decision Q8). Revisit if the owner wants stronger blocking.
