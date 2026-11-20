# QA review: M2-06 part A (block / unblock)

Commits: 5a53012, 3c40e4b, 0305e84, f98249b (docs db4e920, a01f570). Scope: part A only.

## Verdict

Ready for owner review. No blocker or high finding. One medium (race) and several low items are listed for the backend; none needs to hold the review.

## Test results (re-run by QA, JDK 25, Docker running)

`./mvnw test`: 57 run, 0 failures, 0 errors, 0 skipped. BUILD SUCCESS. Matches the Lead's numbers. QA added no tests.

## Acceptance criteria

| AC | Status | Evidence |
|----|--------|----------|
| AC1 block stranger | Passed | BlockIT.blockStrangerStoresOneWayBlock; BlockListIT lists it |
| AC2 unfriend | Passed | BlockIT.blockRemovesFriendship |
| AC3 cancel pending both ways | Passed | BlockIT.blockCancelsPendingRequestsInBothDirections; BlockFriendRequestIT cancelled request cannot be accepted/declined |
| AC4 search 404 identical | Passed | BlockVisibilityIT.blockerIsHiddenFromSearchLikeAnUnknownUser compares full status + body with an unknown email |
| AC5 profile 404 | Passed | BlockVisibilityIT.blockerIsHiddenFromProfile compares body with a nonexistent id |
| AC6 friend request refused | Passed | BlockFriendRequestIT.blockedUserGets404AndNothingIsCreated |
| AC7 blocked send | Deferred (needs M3) | |
| AC8 no event | Passed for block; unblock not asserted | BlockIT.blockSendsNoRealtimeEvent. BlockService has no publisher dependency, so unblock is silent too, but no test covers it |
| AC9 presence | Deferred (needs M6-04) | |
| AC10 unblock keeps no friendship | Passed | BlockIT.unblockDoesNotRestoreFriendship |
| AC11 unblock restores visibility | Passed | BlockVisibilityIT.unblockMakesBothVisibleAgain; BlockFriendRequestIT.afterUnblockRequestWorks |
| AC12 idempotent | Passed | BlockIT.blockAndUnblockAreIdempotent |
| AC13 self 400 / unknown 404 | Passed | BlockIT.invalidTargets |
| AC14 GET /blocks | Passed | BlockListIT (only mine, newest first, no email, 45 items no gap/dup, limit/cursor 400, deleted skipped) |
| AC15 history kept | Deferred (needs M3) | |
| AC16 concurrent PUT | Passed | BlockIT.concurrentBlocksCreateOneDocument (6 threads, all 204, 1 doc) |
| AC17 401 | Passed for PUT/DELETE only | BlockIT.requiresToken. No test for GET /blocks without a token (L1) |
| AC18 B blocked A | Passed, wording conflict | See next section |
| M2-07 (all) | Deferred (needs M3 / M6-04) | |

ACs with no or partial test: AC8 unblock half, AC17 for GET /blocks.

## AC18 conflict (design AC18 vs design 3.2)

Requirements AC18 says: if B blocked A, A must not see anything that reveals the block, except that a send fails. It does not say "A still finds B". That phrase exists only in the design's test plan and is not supported by the requirements.

Requirements AC4 and AC5 say the blocked user cannot find or open the blocker, with the same 404 as an unknown user. For the pair (blocker B, blocked A) that is what design 3.2 and the code do: A gets a 404 for B, byte-identical to a nonexistent user. This is the reading the requirements support. The design AC18 line should be corrected. The test `blockedUserStillFindsBlockerOnlyWhenNoBlockAgainstThem` already asserts the 3.2 behavior (A gets 404) but its name says the opposite.

Residual inference: a user who knew B (for example a former friend) sees B vanish. This is inherent to AC4 and accepted. The 404 body leaks nothing.

## Checks requested

- Friendship removed: yes (`mongo.remove` by pairKey).
- Pending requests cancelled in both directions: yes (updateMulti on pairKey + PENDING sets CANCELLED).
- No realtime event: yes, BlockService has no publisher.
- Idempotency: block is an upsert with setOnInsert; unblock removes by filter. Both return 204 repeatedly.
- Self-block: 400 VALIDATION_FAILED, checked before the existence check.
- Concurrent PUT: unique index uniq_block plus upsert; a DuplicateKeyException is caught inside BlockService and treated as success, so it never reaches the handler that maps duplicate keys to EMAIL_TAKEN.
- No info leak: the blocked user's 404 uses the same ApiException (NOT_FOUND, "User not found") as the nonexistent path in search, profile and friend request. Tests compare full bodies for search and profile. The friend-request 404 is checked by status only (L2).
- GET /blocks paging: sorted createdAt desc then _id desc; cursor is createdAt millis + id with strict less-than and tie-break. Deleted users are dropped after the page cut, so a page can be short (even empty) with a non-null nextCursor. This is intended; clients must keep following nextCursor. Limit and cursor validation reuse `FriendService.checkLimit` and PageCursor; bad input gives 400.
- Security: /blocks routes are behind the HTTP security chain (401 tested for PUT/DELETE). The blocker id always comes from `auth.getName()`; the path variable is only the target; no ids in a body. The diff does not touch JwtChannelInterceptor, refresh rotation, or ChatController sender trust. The list filter is `blockerId == me`, so a user never learns who blocked them.

## Findings

### Medium

- M1. Accept can create a friendship across a block (race). `FriendService.accept` does not check blocks, and block uses no transaction (the code comment calls this a shortcut). Sequence: recipient accept flips PENDING to ACCEPTED, the block removes friendships and cancels pending (nothing left to cancel), then accept upserts the friendship. A block and a friendship then coexist. Similar: a request inserted between the block check in `sendRequest` and the insert survives the block and can be accepted later. Fix: in `accept`, check both block directions before the friendship upsert (and re-check after), and refuse with 404 or roll back. Window is tiny at ~100 users.

### Low

- L1. No test for `GET /blocks` without a token.
- L2. Friend-request 404 for the blocked sender is not compared byte-for-byte with an unknown-user 404 in BlockFriendRequestIT. The code uses the same exception; add the comparison.
- L3. No test for the short page with non-null `nextCursor` when a deleted user falls after the page cut.
- L4. No test that unblock publishes no event (AC8 second half).
- L5. Misnamed test (see AC18 section); rename it and fix the design AC18 line.
- L6. New error code `USER_BLOCKED` (409, shown only to the blocker) and the `blocked` relation value are not in `05-api-contract.md`. They are additive; the Lead should record them.
- L7. `unblock` of a well-formed unknown id returns 204 while `block` of it returns 404. Intentional and commented; no action.
- L8. `ApiException` messages are English ("User not found"), while CLAUDE.md asks for Vietnamese. The existing M2 code uses the same English-plus-code convention, so it is consistent; noted only.

## Fix list for the backend (none blocking)

1. M1: block re-check in `FriendService.accept`.
2. Add tests L1 to L4; rename the test in L5.
3. Lead: correct design AC18 wording; note `USER_BLOCKED` and `blocked` in the contract.
