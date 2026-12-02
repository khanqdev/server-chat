# ADR 0001: How M2 publishes friend events before the `/ws` endpoint exists

Status: Proposed (design stage, waiting for owner approval). Superseded by `docs/design/s4-profile-friends-realtime.md`: `/ws` now exists and `/ws-chat` is removed.

## Context

Contract section 3.3 defines `friend.requested` and `friend.accepted` on `/user/queue/events`, on the new `/ws` endpoint. The code only has `/ws-chat` (SockJS). Moving to `/ws` is a separate S4 technical task. CLAUDE.md forbids adding new realtime features on the old endpoint.

Facts found in the code: `WebSocketConfig` already enables the simple broker on `/queue` and sets the user destination prefix `/user`. `JwtChannelInterceptor` sets the STOMP `Principal` name to the user's `username` (the JWT subject). So `SimpMessagingTemplate.convertAndSendToUser(username, "/queue/events", payload)` reaches every open session of that user, on whichever endpoint registered them. The endpoint only decides how a client connects; it does not appear in the destination.

## Decision

1. M2 publishes through one small class `RealtimeEventPublisher.publishToUser(User recipient, String type, Object data)` that wraps the contract envelope `{ type, ts, data }` and calls `convertAndSendToUser(recipient.getUsername(), "/queue/events", envelope)`.
2. M2 does NOT touch `WebSocketConfig`, does NOT add `/ws`, and does NOT add any `@MessageMapping`. Publishing is server-side only, so no feature is added to the old endpoint. The `/ws` work (other S4 task) needs no change in M2 code; the destination is identical.
3. Until `/ws` ships, a client can receive the events on `/ws-chat` by subscribing to `/user/queue/events` (existing authenticated-subscribe rule in `JwtChannelInterceptor` applies). This is enough for end-to-end tests and for the 29/11 milestone. When `/ws` lands, the FE switches endpoint only.
4. Publishing is best effort: any exception from the template is caught and logged; the REST call still succeeds (state is already stored; the client can refresh by REST).
5. Only `friend.requested` and `friend.accepted` are published. No events for withdraw, decline, unfriend, profile change, or the actor's own other devices (owner may add later; contract section 6 allows new event types).

## Consequences

- `/ws` is not a prerequisite of M2; M2 can be built and verified in parallel with the `/ws` task.
- Events sent while the recipient is offline are lost (simple broker, no queue). Clients must load `GET /friend-requests?direction=incoming` and `GET /friends` after (re)connect. This matches contract 3.4 (catch up by REST).
- The simple in-memory broker works only with a single server instance (already true for the whole app).
- If the `/ws` task changes how the `Principal` name is set (for example to userId instead of username), `RealtimeEventPublisher` is the only place to adapt.
