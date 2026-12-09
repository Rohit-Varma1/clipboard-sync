# Private clipboard relay

One private installation, one encrypted clipboard group, up to 25 devices (a paired browser is one). The website in `web/` is served from the same Worker; it decrypts in the browser, so the relay still only sees ciphertext. No accounts, analytics or content logging. The relay holds ciphertext plus device names, hashed credentials, operation IDs, ordering metadata and receive cursors.

## Local checks

```sh
npm ci
npm test
npm audit
```

The Node tests create an isolated temporary Worker configuration, random setup secret and temporary SQLite state. They never target a deployed service. They exercise authorization, one-use invitations, duplicate retries, origin spoofing, encrypted live delivery, offline history/pin snapshots, conflicting pin updates, private bounded image upload/download, legacy text-only clients and group reset. Retention checks use the actual Durable Object methods with an isolated SQLite database and a fake bucket to test expiry, interrupted cleanup and pinned-image quotas without waiting seven days.

For manual local Android tests, create an ignored `.dev.vars` file with a random `SETUP_SECRET`, run `npm run dev`, and use `adb reverse tcp:8787 tcp:8787`. Only debug builds allow unencrypted loopback HTTP. The app's isolated network test reads `cache/sync-network-test.json` from its private app directory with fields `url` and `setup`, deletes that input, and runs three synthetic clients. Use a fresh local Worker persistence directory for each run.

```sh
adb shell am instrument -w -e suite sync com.rohitvarma.clipboard.test/com.rohitvarma.clipboard.StoreInstrumentation
```

The test needs both debug APKs installed. Its clients have isolated stores/preferences and substitute clipboard/lock-state adapters; it does not pair the real app, modify the system clipboard, or upload real history. Physical multi-phone, lock/sleep and Shizuku testing remain necessary.

For an actual cross-phone check, the separate androidTest APK also contains `SystemClipboardProbeActivity`. It accepts commands only from its own private `files/clipboard-probe.json`, acts while foreground and writes a private result file. `copy` uses ordinary Android clipboard APIs with synthetic `CLIPBOARD_CROSS_TEST ` text; `expect` compares the actual clipboard with a supplied synthetic value without exporting unrelated content. Sensitive pairing handoffs are marked sensitive, kept out of the visible fixture, and use protected temporary files. This fixture is absent from the normal app APK. It does not substitute the production capture, network or clipboard-write path.

## Deployment and first phone

Authenticate Wrangler to the intended Cloudflare account. Deploy `wrangler.jsonc`, then set the `SETUP_SECRET` Worker secret using Wrangler's secret input. Keep the operator secret outside Git; never embed it in an APK, command-line argument, URL or document. Do not use the local test secret for deployment.

```sh
npx wrangler r2 bucket create rohit-clipboard-images
npm run deploy
npx wrangler secret put SETUP_SECRET
```

The health route is `GET /health`. All clipboard routes require either the operator setup secret, a short-lived invitation, or an authenticated paired device. The setup secret can create only the first group; it cannot read an existing group's encrypted content. First-phone retries reuse the device's persisted pending credentials.

The app prefills this installation's public relay address. Override it with `-PsyncRelayUrl=https://YOUR-WORKER.workers.dev`, or enter another address in **Across your devices → First phone?** with the operator setup code. Pairing enables All copies, with existing history remaining local. Add subsequent phones using a fresh QR/code from a trusted paired phone.

### Hosting cost

On 26 September 2026 this installation's Cloudflare dashboard showed **Workers Free** as the current plan and $0.00 Workers billable usage. No paid subscription was enabled. Text routing uses Workers and a SQLite Durable Object. Image sync added a private Standard R2 bucket (`rohit-clipboard-images`), separate from public download artifacts, within the existing account. The update did not change the Workers subscription.

The free allowances include 100,000 Worker requests/day, 100,000 Durable Object requests/day, 13,000 GB-s/day of object duration, 5 million SQL rows read/day, 100,000 rows written/day, and 5 GB total SQL storage. These are account allowances, not per-phone allowances. One clipboard operation can use several requests and database operations. Bounded history and hibernating WebSockets keep ordinary personal use small. Exceeding a free limit causes operations to fail; it does not automatically purchase an upgrade. Daily quotas reset at midnight UTC. Workers Paid starts at $5/month plus applicable overages and requires a separate plan change. Check current [Workers pricing](https://developers.cloudflare.com/workers/platform/pricing/) and [Durable Objects pricing](https://developers.cloudflare.com/durable-objects/platform/pricing/) before changing the account plan.

Image storage and requests use the account's R2 allowances alongside its other buckets. Current Standard R2 allowances are 10 GB-month, 1 million Class A operations and 10 million Class B operations per month, with free egress. Usage above these allowances is billed; the app's 512 MiB retention cap is not an account billing cap. See [R2 pricing](https://developers.cloudflare.com/r2/pricing/).

## Private image protocol

Create the `IMAGES` bucket binding before deploying an image-capable Worker. Keep r2.dev and custom-domain access disabled; no browser CORS or public URLs are needed. On this installation both were verified disabled/absent after deployment. Existing Durable Object state and paired device keys stay in place.

`PUT /v1/images/<UUID>` accepts at most 8 MiB + 28 bytes and requires the same device/group credentials as other clipboard routes. GET/HEAD are authenticated, return opaque bytes and disable caching. The key is `<group>/<blob>`; the blob body is a 12-byte nonce, AES-GCM ciphertext and 16-byte tag, authenticated with `clipboard-image-v1|<group>|<blob>`. The encrypted v2 event contains MIME, dimensions, byte count and plaintext SHA-256. Its AAD appends the blob ID to the v1 routing fields. The server cannot inspect or validate plaintext pixels; recipients authenticate, hash and validate image bounds before saving.

Clients upload before publishing a copy or pin. Concurrent identical-image transfers are idempotent even if devices use different nonces. The server limits retained ciphertext to 512 MiB and 2,000 objects. It deletes expired or oldest unpinned objects first, preserves active shared pins, and returns 507 if pinned content fills the budget. Unreferenced uploads expire after an hour; announced unpinned images expire after seven days. A Durable Object alarm performs cleanup, including ciphertext from a reset group. Former credentials lose access immediately on reset.

WebSocket clients request `images=1`. Older clients receive only v1 text events and snapshots, with the full cursor head so skipped image events cannot trap them in reconnect loops. Image expiration is a normal 404: receivers retain an unavailable placeholder and continue processing later events. Failed uploads remain queued but do not prevent text uploads; the image retry interval is one minute while connected.

The standalone Android fixture also supports `copyImage` and `expectImage` with a required known SHA-256. Its provider exposes only `files/image-fixtures/test.png`, read-only, from the separate test APK. It is not included in the production app.

## Lifecycle and limitations

The owner can reset all pairing from the app. This clears the old relay group, pending invitations, retained operations and pin records, rotates the app's encryption key and credential, and disconnects former devices. The initiating phone keeps its local saved content/pins. Former devices must explicitly pair again; previously delivered/decrypted content cannot be retracted.

History retains the newest 2,000 operations. Pin records and unpin tombstones are retained separately, up to 500 distinct IDs, so a device returning after a history gap can reconcile pins. The relay rejects additional pin IDs at the limit instead of silently dropping deletion state. This development version needs a future compaction policy for indefinitely growing tombstones. Receiver cursors acknowledge durable app processing, not human viewing or successful pasting.

Ordinary events are marked eligible for a live write only when newly queued in the same boot and younger than ten seconds. A relay clock anchor and local monotonic clock conservatively bound socket transit age without relying on synchronized phone clocks. Backlog batches and pin snapshots are never current-clipboard writes. A delayed transport or server clock jump can conservatively make an event history-only.

WebSockets do not guarantee immediate delivery through Android Doze, OEM battery management or force-stop. No FCM push or nearby transport exists yet. Keep platform and actual-device acceptance distinct from the local protocol tests.

## Website (web/, 2026-12-09)

`https://rohit-clipboard-sync.your-subdomain.workers.dev/` shows the group's clips in a browser: Pinned (group order, names), Recent, search, picture previews, live arrivals. Copy, Send text to every device, Pin/Unpin, Name, Move (drag or buttons), Delete everywhere, Sign out.

- Pairing: the Pixel's **Add a browser** shows a QR of `<relay>/#pair=<code>` (scan with a phone's camera) and copies the link; the page also takes a pasted `clipboard://pair#…` code, or scans one with the computer's camera where the browser has BarcodeDetector. The code stays after `#` (never sent to the server) and is removed from the address bar at once. The browser joins as a device of kind `web`.
- Browsers can't send headers on a WebSocket: they `POST /v1/ticket` (authenticated) and open `/v1/socket?ticket=…`, one use, 60 s.
- The key is imported as a non-extractable CryptoKey and kept in IndexedDB with the device credentials. Clips are never stored in the browser: each page load replays the relay's history.
- One live tab: a Web Lock picks it; another tab offers "Use it here".
- `kind: web` devices are never recording recipients and never get version-3 envelopes.
- `POST /v1/devices/remove {id}`: the group's creator removes any other device, any device removes itself. Its sockets close with 4003, its tickets go, and recordings stop waiting for it.
- Deletion is a version-5 envelope (`kind: delete`, payload `text` or `sha256`), sent only to sockets with `deletes=1`. The relay refuses it while the clip is a shared pin (`pinned`), marks that clip's copy rows `gone` (kept so a sender's retry is still a duplicate, never replayed), and keeps the deletion in history. A device asking for deletions for the first time gets every retained deletion it skipped as an older version, once (`devices.deletes_from`). Clients remove the clip and unpinned clips with the same text or picture, but never a pin, a recording, or a clip copied again more than a minute after the deletion.
- Checks: `npm test` (relay), `PLAYWRIGHT=<playwright-core> node test/web-e2e.mjs [--shots DIR]` (76 browser checks in Chromium and WebKit against a local relay, with a scripted owner phone).
