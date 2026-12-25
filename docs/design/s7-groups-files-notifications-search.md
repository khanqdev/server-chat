# S7 – leave/dissolve/rename, images and files, notifications, search: design notes

Stories: M4-05, 06, 10, 11; M5-01, 02; M6-01, 02; M7-01. API: contract v0.3 sections 2.4-2.8, 3, 4, 5.
Screens: approved wireframe (`Main.dc.html`, `GroupInfo`). Only what those leave open is recorded here.
Out of scope: mute (M6-03), gallery (M5-03), video player (M5-04), user avatar upload, message search.

## Part A - groups and files

### Groups
- `POST /conversations/{id}/leave {newOwnerId?}` -> 204. Owner without `newOwnerId` -> `422 OWNER_MUST_TRANSFER`.
  System `member.left` (and `owner.transferred`, targets = new owner); leaver gets `conversation.removed`, reason `left`.
- `DELETE /conversations/{id}` -> 204, owner only; `status: dissolved`, system `group.dissolved`; history stays readable;
  every write (send, members, leave, rename, reaction, recall) -> `422 CONVERSATION_DISSOLVED`. UI confirms twice.
- `PATCH /conversations/{id} {name?, avatarFileId?}` -> 200 Conversation, owner only; `group.renamed`
  (`data.newName`), `group.avatarChanged`. Blank name = back to the automatic name.

### Uploads (S3-compatible storage: local container now, Cloudflare R2 later)
- Env: `S3_ENDPOINT`, `S3_REGION`, `S3_BUCKET`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`. Unset -> upload endpoints `503`,
  the app still starts. `docker-compose.yml` starts Mongo and the storage for local runs.
- `POST /uploads`, `POST /uploads/{fileId}/complete` as in contract 2.6; purposes `attachment` and `group_avatar`.
  Max 100 MB (avatar 5 MB, images only). Executable extensions and dotless tricks (`a.exe.`) are `422 FILE_TYPE_BLOCKED`.
- The presigned PUT signs content type and length. `complete` checks the stored object and, for jpeg/png/gif up to
  40 megapixels, records width/height and writes a thumbnail (max 480 px); otherwise `thumbUrl` is null.
- GET URLs are presigned for 1 h. Only jpeg, png, gif, webp are served inline; everything else is served with
  `Content-Disposition: attachment` and `application/octet-stream` (an uploaded HTML or SVG must never render).
- A file can be attached only by its uploader, once, after `complete`, with the matching purpose.
- Send: `type` `image` (1-20 image files) or `file` (exactly 1); `content` is an optional caption (<= 5000).
  List preview: `type`, `text` = caption or file name. Recall deletes the objects. Files never attached are deleted
  after 24 h by a scheduled job.

### Client (part A)
- Composer: choose, drag and drop, paste images; images are downscaled (long edge 2048) before upload, except gif.
- Upload progress with cancel; retry on failure. Images show thumbnails, the original opens in a new tab; files show
  name, size and a download link.
- Group panel: rename, change avatar, leave (owner picks the new owner first), dissolve.

## Part B - notifications and search
- `GET /push/vapid-public-key`, `POST|DELETE /push/subscriptions` (contract 2.8). Env `VAPID_PUBLIC_KEY`,
  `VAPID_PRIVATE_KEY`, `VAPID_SUBJECT`; unset -> `503` and the client hides the prompt.
- Subscription endpoints must be `https` and on a known push service host (fcm.googleapis.com,
  *.push.services.mozilla.com, *.push.apple.com, *.notify.windows.com): the server POSTs to them, so anything else is
  SSRF. An endpoint belongs to one user (last subscriber wins). Delete it on 404/410 and on logout.
- `/app/focus {conversationId|null}` is tracked per WebSocket session, cleared on disconnect. A push goes to each other
  member who has no session focused on that conversation; never for system messages; sent off the request thread.
  Payload `{type, conversationId, title, body (first 50 chars or null), messageType, seq}`.
- Client: ask for permission after login behind an explanation with "not now"; service worker `public/sw.js` shows the
  notification (vi/en from `navigator.language`) and opens the conversation on click. Tab title `(n) Web Chat`.
- `GET /search?q=&limit=10` -> `{friends, groups}`; case- and diacritic-insensitive (including đ) over the caller's
  friends and groups; `q` 1-50 characters. The search box above the conversation list shows the two sections, debounced.
