# ADR 0002: Friend data model and concurrency without transactions

Status: Proposed (design stage, waiting for owner approval)

## Context

M2 needs: at most one pending request per pair of users (either direction), symmetric friendship, exactly-once accept, and sorted, cursor-paged lists, for about 100 users. The project already solves races with atomic MongoDB operations (`findAndModify`, atomic `remove`, unique indexes), not with transactions. Multi-document transactions need a replica set; the Testcontainers MongoDB used by tests is a standalone node, and production uses Atlas.

Also: `GlobalExceptionHandler.handleDuplicate` maps every `DuplicateKeyException` to `409 EMAIL_TAKEN`. New code must catch duplicates locally, or friend races would answer with a wrong code.

## Decision

1. Collection `friend_requests`: one document per request, `status` in `PENDING|ACCEPTED|DECLINED|CANCELLED`, field `pairKey` = `"<smallerId>:<largerId>"` (string compare of the two user ids). A partial unique index on `pairKey` where `status = PENDING` guarantees one pending request per pair in either direction. Finished requests stay as history and are also what the daily limit counts.
2. Collection `friendships`: ONE document per friendship: `pairKey` (unique) and `userIds: [a, b]` (multikey index). "Friends of me" is `userIds = me`; unfriend is delete by `pairKey`. One document means "become friends" and "stop being friends" are single atomic writes.
3. State transitions use a conditional `findAndModify` (`id`, `toUserId`/`fromUserId` = caller, `status = PENDING` -> new status). Only the caller that gets the document back continues (creates the friendship, publishes the event). This gives exactly-once accept and makes "accept after cancel" fail with no friendship (AC M2-04-AC8, AC9).
4. After a successful accept the friendship is written with an upsert on `pairKey` (idempotent). No transaction. Known gap: a crash between the two writes leaves an `ACCEPTED` request without a friendship. Accepted for MVP (about 100 users); documented as a `shortcut:` comment.
5. `FriendService` catches `DuplicateKeyException` itself around the request insert and re-evaluates (see design doc); it never lets it reach the global handler.
6. Friend list sorting: load the user's friend ids (small set), load users, sort in memory with `java.text.Collator` for locale `vi`, tie-break by id; cursor encodes the last item's `(displayName, id)`. Not scalable beyond a few thousand friends per user; acceptable for the target size.

## Consequences

- No transaction support needed; tests run on the standalone Testcontainers MongoDB.
- Daily limit check is count-then-insert, so two truly simultaneous requests at 29/30 could reach 31. Accepted.
- Unfriending deletes the friendship only; old requests stay `ACCEPTED`. A later request is allowed because the partial index only covers `PENDING`.
- If friend counts grow large, move to a denormalised per-user friend list with a stored sort key.
