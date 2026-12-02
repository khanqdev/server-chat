# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Project overview

A Spring Boot 4.1.1 / Java 25 chat server: REST + OTP-based registration/login (local and Google
Sign-In) backed by MongoDB, JWT access tokens + rotating refresh tokens, profile and friends REST
endpoints, and a STOMP-over-WebSocket layer (plain WebSocket at `/ws`) for realtime events.
It's a learning project (`com.example.chat_server`); code comments are written in Vietnamese and
error messages returned to clients are Vietnamese user-facing text — keep new comments/messages in
that style for consistency.

Note: the original package name `com.example.chat-server` is invalid Java, so the project uses
`com.example.chat_server` everywhere instead (see `HELP.md`).

## Commands

Build/run via the Maven wrapper (no local Maven install needed):

```
./mvnw compile              # compile
./mvnw spring-boot:run       # run the app (needs .env, see below)
./mvnw test                  # run all tests
./mvnw test -Dtest=ChatServerApplicationTests          # run a single test class
./mvnw test -Dtest=ChatServerApplicationTests#contextLoads   # run a single test method
./mvnw package                # build the jar
```

On Windows use `mvnw.cmd` instead of `./mvnw` from `cmd.exe`/PowerShell if `./mvnw` doesn't resolve.

**JDK 25 is required.** The project compiles with `--release 25`, so a JDK 21 default fails with
`release version 25 not supported`. Point `JAVA_HOME` at a JDK 25 before any `./mvnw` command, in the
same shell, for example:

```
# Git Bash on the owner's Windows machine
export JAVA_HOME="/c/Users/choco/.jdk/jdk-25.0.2"; export PATH="$JAVA_HOME/bin:$PATH"
# PowerShell
$env:JAVA_HOME = "C:\Users\choco\.jdk\jdk-25.0.2"; $env:Path = "$env:JAVA_HOME\bin;$env:Path"
```

Check with `./mvnw -v` (it must print `Java version: 25`).

### Tests and MongoDB

Tests use the `test` profile (`src/test/resources/application-test.properties`, test-only JWT key,
rate limit off) and a real MongoDB 8 started by Testcontainers (`TestcontainersConfiguration`,
`@ServiceConnection`). This needs Docker running. Without Docker, tests marked
`@Testcontainers(disabledWithoutDocker = true)` are **skipped**, not failed. In that case say "skipped,
no Docker" in the report; skipped is not the same as passed. New integration tests should
`@Import(TestcontainersConfiguration.class)`, use `@ActiveProfiles("test")`, and carry the same
`@Testcontainers(disabledWithoutDocker = true)` annotation. Pure unit tests need neither.

### Local environment

Configuration is environment-driven via `spring.config.import=optional:file:.env[.properties]` in
`application.properties`. Copy `.env.example` to `.env` and fill in real values before running:

- `MONGODB_URI` — MongoDB Atlas (or local) connection string.
- `JWT_SECRET` — base64, ≥256 bits (`openssl rand -base64 64`).
- `GOOGLE_CLIENT_ID` — required only for Google Sign-In (`/api/auth/google`); that endpoint returns
  503 if unset.
- `MAIL_HOST`/`MAIL_*` — SMTP for OTP emails; if `MAIL_HOST` is blank, OTPs are only logged (dev-only
  fallback via `OtpMailService`).
- `RATE_LIMIT_*` — see Rate limiting below. **`RATE_LIMIT_SKIP_LOCALHOST` must be `false` in
  production.**

## Architecture

### Auth flow (two-step registration + JWT/refresh-token pair)

- **Registration is two-step and OTP-gated**: `AuthController` → `RegistrationService`.
  `POST /api/auth/register` creates a `PendingRegistration` (TTL-indexed Mongo doc, not a `User`
  yet) and emails a 6-digit OTP. `POST /api/auth/register/verify` atomically consumes an attempt via
  `MongoTemplate.findAndModify` (capped at 5 attempts, 5 min TTL) before comparing the OTP hash, then
  does an atomic `remove` on the pending doc so only one concurrent request can win and create the
  `User`. Resend has a 60s cooldown enforced server-side.
- **Local login** (`AuthService`) and **Google login** (`GoogleAuthService`, via
  `POST /api/auth/google`) both terminate in `TokenService.issueTokens`, which is the single place
  access + refresh tokens are minted.
- **Refresh tokens are single-use/rotating**: `TokenService.refresh` deletes the stored hash
  (`deleteByTokenHash` return value guards against concurrent double-use) before issuing a new pair.
  Only the SHA-256 hash of the refresh token is persisted (`RefreshTokenRepository`), never the raw
  token.
- **Google ID tokens** are verified with a `NimbusJwtDecoder` against Google's live JWKS, with
  explicit issuer + audience (`GOOGLE_CLIENT_ID`) validators — audience check matters because
  without it any token issued to _any_ Google app would validate. An existing local account can be
  linked to Google by matching verified email; an account can only ever link to one Google ID.
  Username is auto-generated from the email local-part when no account exists yet.
- JWTs are HS256, carry only the internal `username` as subject (`JwtTokenProvider`), and are stateless —
  there's no access-token revocation; only refresh tokens are revocable (`/api/auth/logout`).

### REST auth and WebSocket / STOMP

- REST auth: `JwtAuthenticationFilter` (in `SecurityConfig`) turns the Bearer JWT into an
  `Authentication` whose name is the username; services load the user with `UserService.requireCurrent`. An expired token
  answers `401 TOKEN_EXPIRED`, anything else `401 UNAUTHORIZED`.
- `WebSocketConfig` registers one endpoint `/ws` (plain WebSocket, **no SockJS**), a simple broker on
  `/queue` with heartbeat 10s,10s, user prefix `/user`, app prefix `/app`.
- Auth for WebSocket is **not** handled by Spring Security's HTTP filter chain (which `permitAll`s
  `/ws`) but by `JwtChannelInterceptor`, a STOMP `ChannelInterceptor`: it requires a `Bearer` JWT on
  `CONNECT`, sets the `Principal` name to the username, and only allows subscribing to
  `/user/queue/events` and `/user/queue/acks`. Failures become STOMP `ERROR` frames with
  `message: <CODE>` and body `{"error":{"code":...}}` (`StompErrorHandler`), then the socket closes.
  `WsSessionExpiry` sends `ERROR TOKEN_EXPIRED` when a connected session's token passes its `exp`.
  When touching WebSocket auth, this interceptor — not `SecurityConfig` — is the place to look.
- Server-to-client events go through `RealtimeEventPublisher.publishToUser(user, type, data)` (envelope
  `{type, ts, data}` to `/user/queue/events`). **Identity always comes from the authenticated
  `Principal`, never from a client payload.** The old `/ws-chat` chat/typing/WebRTC code was removed in S4
  (Kam, 2026-12-02); chat is rebuilt to the contract in its own sprint.

### Rate limiting

`RateLimitFilter` (registered via `RateLimitConfig` at `Ordered.HIGHEST_PRECEDENCE`, ahead of the
Spring Security chain) is a token-bucket limiter (Bucket4j) keyed by client IP, with per-IP buckets
cached in a bounded Caffeine cache (`RATE_LIMIT_MAX_TRACKED_CLIENTS`, 2h expire-after-access, to
bound memory under a flood of spoofed/rotating IPs). Every request consumes from a `general` bucket;
POSTs to specific auth endpoints (`login`/`google` share one budget, `register`/`resend-otp` share
another, `verify` has its own) additionally consume from an endpoint-specific bucket — both must
succeed. `/ws` (the WebSocket upgrade) is exempt. Search by email has its own in-memory limit of
20/min per user (`UserService`). `RATE_LIMIT_SKIP_LOCALHOST=true` (the dev default) bypasses limits entirely for
loopback IPs.

### Error handling

All exceptions funnel through `GlobalExceptionHandler` (`@RestControllerAdvice`) into a single
`ErrorResponse` shape (`status`, `error`, `fieldErrors`, `timestamp`). Business-logic failures should
be thrown as `ApiException(HttpStatus, message)` rather than ad-hoc exceptions, so they map to the
correct status and a user-facing Vietnamese message automatically. Bean Validation failures,
unreadable JSON bodies, duplicate-key races (two requests both passing an "already exists" check
before the unique index catches it), and mail-send failures each have dedicated handlers.

### Data layer

MongoDB via Spring Data (`spring.data.mongodb.auto-index-creation=true` — required since unique
indexes on username/email and TTL indexes on OTP/refresh-token expiry are declared on the entities,
not created manually). Key collections/repositories: `User`, `PendingRegistration` (OTP flow,
TTL-expired), `RefreshToken` (hash only, TTL-expired), `FriendRequest` ("friend_requests", partial unique index on `pairKey` while pending), `Friendship` ("friendships", unique `pairKey`), `Block` ("blocks").

## Stack versions

- Java 25, Spring Boot 4.1.1, Maven wrapper (`./mvnw`). Do not switch to Gradle or an older JDK.
- Frontend (not in this repo): React + Vite + TypeScript in the separate `web-chat` repo. This repo is backend only; agents here do not write frontend code.
- Realtime: STOMP at `/ws` with `/user/queue/events` and `/user/queue/acks`. The contract is section 3 of `docs/source/05-api-contract.md`; feature designs in `docs/design/` refine it.
- `docs/source/05-api-contract.md` is v0.2. The current contract is v0.3 in the `web-chat` repo (`docs/plan/05-api-contract.md`, lines tagged **[v0.3]**: profile, search, friends, `/ws`). Where they differ, v0.3 wins.
- Before building anything, check the existing code. Do not duplicate or rewrite existing features.

## Team workflow (agents in `.claude/agents/`)

This session is the **Lead**. Subagents cannot call other subagents, so the Lead coordinates them.

Agents: `product`, `architect`, `backend`, `qa`. Their prompts are in `.claude/agents/`.

### Stages and owner approval (mandatory)

1. **Requirements:** Lead calls `product` to write `docs/requirements/<feature>.md`. **Stop and wait for the owner to approve.**
2. **Design:** Lead calls `architect` to write `docs/design/<feature>.md` and ADRs in `docs/adr/`. **Stop and wait for the owner to approve.**
3. **Build:** `backend` implements directly on `master` (no feature branch), in small commits. Only start after step 2 is approved.
4. **Verify:** `qa` checks acceptance criteria, runs tests, and writes `docs/reviews/<feature>.md`. Fixes go back to `backend`.
5. **Review and push:** Lead reports the commits to the owner. **Agents commit locally on `master` but never push**; the owner reviews the commits and pushes.

The Lead never moves to the next stage without approval. If an agent reports a blocker, the Lead reports it to the owner.

### Rules for all agents

- Write docs and comments in the style of this file: docs in English. Code comments and user-facing error messages stay in Vietnamese, as described above.
- Never read, print, or commit `.env` files, JWT secrets, Google client secrets, or MongoDB connection strings. Use placeholders in docs.
- Work on `master`. Keep commits small with clear messages, one feature per series of commits. Never push, merge, rebase or rewrite history.
- Run `./mvnw test` (with JDK 25, see Commands) before reporting success. Do not claim tests pass without running them.
- Respect rate-limit and auth design in this file. Do not weaken `JwtChannelInterceptor`, the rule that identity comes only from the `Principal`, or refresh-token rotation.

### Repo layout for agents

- Backend: `src/main/java/com/example/chat_server/` (Spring Boot), tests in `src/test/`.
- Docs: `docs/source/` (planning docs, read-only input, see below), `docs/requirements/`, `docs/design/`, `docs/adr/`, `docs/reviews/`.
- Keep the Vietnamese error-message convention when adding new `ApiException` messages.

## Source docs (`docs/source/`)

Planning docs written in Vietnamese with the owner. They are the input for every agent. Agents read them but do not edit them; if one is wrong or out of date, report it to the Lead.

| File | What it holds | Main readers |
|------|---------------|--------------|
| `01-phan-tich-nghiep-vu.md` | Business analysis: modules M1–M16, business rules, priorities | product |
| `02-user-stories-mvp.md` | User stories with story IDs and acceptance criteria (v0.2) | product, qa |
| `03-roadmap-mvp-moi.md` | Roadmap v0.4: "MVP gọn" scope, sprints, milestones | product, Lead |
| `04-kien-truc-ky-thuat.md` | Technical architecture and tech stack (v0.1) | architect, backend |
| `05-api-contract.md` | API contract v0.2: DTOs, REST `/api/v1`, STOMP `/ws`, limits, error codes | architect, backend, qa |

If the contract and the current code disagree, the contract wins for new work. Existing endpoints already aligned with it are the auth endpoints (contract section 2.1).

## MVP scope and status (source: `docs/source/03-roadmap-mvp-moi.md`)

- Scope: "MVP gọn", 120 story points. Target launch 28–31/01/2027, before Tết (06/02/2027). Feature freeze 17/01/2027.
- Users: about 100 people, email and Google sign-in only. No phone sign-in in MVP.
- Current status (19/11/2026):
  - Done: M1-01, M1-02, M1-03, M1-04, M1-06, M1-08 (email, OTP, login, password reset, logout, Google, both FE and BE).
  - In progress: M1-05 (multi-device sessions work; message sync waits for chat), M16-02 (i18n and language switch exist; full translation pending).
  - Not started: M2 (profile, search, friends), M3 (1-1 chat), M4 (groups), M5 (files), M6 (notifications), M7 (search).
- The earlier test code for group chat, typing and WebRTC signaling was removed in S4. Calls are phase 2.
- Next sprint (S4, 16/11–29/11): M2-01..05 plus the realtime setup described above.
- Demo 1 is 13/12/2026: two users chat 1-1 in realtime. If it is not running by then, the Lead cuts scope in this order: M5-03, M6-03, M4-06, M7-01.
- Definition of done: tests pass, acceptance criteria met, code reviewed by a human (the owner or a teammate), deployed to staging. An agent's review (qa) does not replace the human review.
