# Home Safe

Home Safe is an Android passenger safety app. Pick the route you expect the driver to follow before the trip. The phone checks your location against that route, asks the driver to stop after a confirmed deviation and alerts trusted contacts if it cannot confirm a stop.

## What happens during an incident

1. **Check the route.** A Kotlin foreground service compares GPS readings with the selected route. It adjusts the allowed distance for GPS accuracy and rejects stale readings and implausible jumps. A single bad reading cannot trigger an alarm.
2. **Ask the driver to stop.** After a sustained deviation, the phone sounds an alarm, vibrates and speaks a stop request. It checks for a stop using speed or changes in position.
3. **Capture evidence.** CameraX supplies frames to MediaPipe for on-device person detection. The app encrypts qualifying photos locally and queues them for upload.
4. **Alert contacts.** If the app cannot confirm a stop, it queues SMS alerts. The emergency message links to a browser page with the latest uploaded location and incident photos. The app opens the emergency dialer and the passenger confirms the call.

**Connectivity matters.** Route setup needs a network connection. Once the trip is armed, route checks and local alarms run on the phone. SMS requests and photo uploads require connectivity. Contacts can only see information that has reached the server.

[Route decisions](android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) · [Person detection](android/app/src/main/java/com/routeguard/app/evidence/PersonDetector.kt) · [SMS worker](server/src/worker/alert-worker.ts) · [Incident viewer](server/app/e/%5BshareToken%5D/page.tsx)

## Using the app

1. Enter the passenger's name, choose India (`112`) or the United States (`911`), and add a trusted contact with an international phone number such as `+919876543210`.
2. Grant precise location, camera, and notification permissions. Camera permission is requested during setup; capture starts only after confirmed deviation.
3. Search for a destination and select the exact driving route. Long-press the map to add up to 10 must-pass waypoints.
4. Tap **Begin protected trip** while the app is open. Monitoring runs in a foreground service with an ongoing notification.
5. Use **Call now** or **Alert contacts** for manual escalation. **Send alert now** also works from the tracking-failure notification if precise location is unavailable. Ending protection requires a hold gesture followed by biometrics or the phone's device credential. Android 9 and 10 use the device credential directly.

The app suggests a country from network, SIM, or locale information, but only India and the United States are supported. Confirm the selection before travel.

## Alarm and escalation behavior

A single off-route reading cannot trigger the alarm. Confirmation requires at least three eligible off-route readings spanning five seconds. An accepted on-route reading clears an unconfirmed suspicion.

These times start **after deviation is confirmed**, rather than after the first off-route reading:

| Time | Behavior |
| --- | --- |
| `T+0` | Sound the alarm, vibrate, repeat “Please stop the car. Stop the car,” and start incident photo analysis. |
| `T+10s` | Queue the early-warning SMS and speak the final 10-second warning if no stop has been confirmed. |
| `T+20s` | Enter the final stop-verification stage. |
| `T+25s` | Queue the emergency SMS, increase photo-analysis frequency, announce emergency calling, and open the configured number in Android's system dialer. |

During escalation, speed below 5 km/h must span five seconds to confirm a stop. When speed is unavailable, the state machine uses displacement below 10 metres across the stop window. A confirmed stop silences the alarm and produces a distinct vibration and announcement. Subsequent speed or displacement can re-arm escalation using the original alarm timeline. Returning to the route after the alarm begins does not dismiss it.

**Emergency calling opens the dialer; the passenger must complete the call.** The app does not automatically connect a call to police or verify that a call connected.

### GPS stutter and loss

The route state machine accepts fixes at most 10 seconds old with reported accuracy of 50 metres or better. It rejects non-increasing timestamps and jumps implying travel above 100 m/s. The route corridor is `min(80m, max(35m, accuracy × 1.5))`.

- Rejected fixes do not replace the trusted location used by motion detection, evidence metadata, or incident heartbeats.
- A gap longer than five seconds between accepted fixes restarts partial deviation and escalation-stop confirmation. Recovery requires fresh evidence rather than counting the outage toward confirmation.
- After 10 seconds without an accepted fix, the phone vibrates, speaks a GPS-loss warning, and shows degraded monitoring in the ordinary tracking notification. Loss and recovery announcements occur once per transition.
- GPS loss after a confirmed deviation does not cancel escalation or prove the vehicle stopped. Alerts use the last accepted location when a fresh one is unavailable.

Stream tests cover stale fixes, accuracy spikes, jumps, stutters, tunnel recovery, outages during escalation, and 300 seeded jittery readings. Device behavior still needs field testing.

## Architecture

[High-level design](docs/HLD.md) · [Low-level design](docs/LLD.md)

```text
Android app
  ├─ Google Maps SDK: route display and selection
  ├─ Fused Location Provider → local state machine → alarm / dialer
  ├─ CameraX → on-device person detection → encrypted local photo queue
  └─ HTTPS API
       ├─ Google Places / Routes proxy
       ├─ PostgreSQL: devices, contacts, trips, events, evidence metadata, SMS jobs
       ├─ Separate Node worker → console or Twilio SMS provider
       └─ Presigned object URLs → S3-compatible storage

Contact's browser → /e/<shareToken> → latest uploaded location and incident photos
```

PostgreSQL doubles as the durable SMS queue, so no Redis or separate message broker is required. Workers claim batches with `FOR UPDATE SKIP LOCKED`, recover processing locks older than two minutes, and retry provider failures up to five attempts with exponential backoff.

| Path | Purpose |
| --- | --- |
| [`android/`](android/) | Kotlin/Jetpack Compose app, Maps, Room, CameraX, WorkManager, and MediaPipe vision. |
| [`android/app/src/main/java/com/routeguard/app/core/`](android/app/src/main/java/com/routeguard/app/core/) | Route geometry, safety transitions, motion detection, and GPS health. |
| [`server/app/api/v1/`](server/app/api/v1/) | Next.js API route handlers. |
| [`server/app/e/[shareToken]/page.tsx`](server/app/e/%5BshareToken%5D/page.tsx) | Contact-facing incident viewer. |
| [`server/src/worker/`](server/src/worker/) | SMS job processing and worker entry point. |
| [`server/db/migrations/`](server/db/migrations/) | Versioned SQL migrations. |
| [`server/scripts/test-integration.sh`](server/scripts/test-integration.sh) | Disposable PostgreSQL integration-test runner. |
| [`docker-compose.yml`](docker-compose.yml) | PostgreSQL, MinIO, bucket initialization, migrations, API, and worker. |
| [`spec.md`](spec.md) | Product specification, user stories, acceptance criteria, and planned features. Some requirements extend beyond the current implementation. |

## Local setup

### Requirements

- Node.js 22 or newer and npm.
- PostgreSQL and a private S3-compatible bucket. The Compose setup uses PostgreSQL 17 and MinIO.
- Docker with Compose, or Podman with a compatible Compose provider, when using containers.
- For Android: JDK 17, Android SDK platform 37, platform tools, and an Android 8.0/API 26 or newer device or emulator with Google Play services. The wrapper selects Gradle 9.5.0.
- Google Cloud credentials for Maps SDK for Android, Routes API, and Places API (New) to use route planning.

Use separate Google keys: an Android-restricted key for map rendering and a backend key for Places/Routes requests. Keep the backend key out of the APK.

### 1. Start development storage

From the repository root, copy the environment template:

```bash
cp server/.env.example server/.env
```

For a backend running on the host, start the storage services and expose their ports on loopback. The inline override is needed because the base Compose file does not publish the PostgreSQL or MinIO API ports:

```bash
docker compose -f docker-compose.yml -f - up -d postgres minio minio-init <<'YAML'
services:
  postgres:
    ports:
      - "127.0.0.1:5432:5432"
  minio:
    ports:
      - "127.0.0.1:9000:9000"
YAML
```

Bucket initialization creates `routeguard-evidence`. MinIO's administration console is at `http://localhost:9001`; its development credentials are `routeguard` / `replace-me`.

### 2. Run the backend and SMS worker

Edit `server/.env`. The template's localhost addresses match the host setup above. Set `GOOGLE_MAPS_SERVER_API_KEY` for route planning. Leave `SMS_PROVIDER=console` during development to log messages without sending SMS.

```bash
cd server
npm ci
node --env-file=.env --import tsx src/migrate.ts
npm run dev
```

In another terminal, start the worker from `server/`:

```bash
node --env-file=.env --import tsx src/worker/index.ts
```

Next.js loads `.env` for `dev`, `build`, and `start`. Standalone migration and worker scripts read `process.env`, so use the explicit `--env-file` commands above, or export the environment before running `npm run db:migrate` / `npm run worker`.

Visit `http://localhost:3000`. Check database connectivity with:

```bash
curl --fail http://localhost:3000/api/v1/health
```

A healthy response contains `"status":"ok"` and `"database":"ok"`. Health checks PostgreSQL connectivity; it does not verify Google, SMS delivery, or storage.

### 3. Configure and build Android

Put these properties in your user-level `~/.gradle/gradle.properties`:

```properties
mapsApiKey=YOUR_ANDROID_MAPS_KEY
routeguardApiBaseUrl=http://10.0.2.2:3000/
```

Keep the trailing slash. `10.0.2.2` reaches the host from the standard Android emulator. For a connected physical phone, use a reachable HTTPS API origin or run `adb reverse tcp:3000 tcp:3000` and build the debug app with `routeguardApiBaseUrl=http://127.0.0.1:3000/`.

Set `ANDROID_HOME` to your SDK directory or configure `sdk.dir` in `android/local.properties`. Then build and install:

```bash
cd android
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug builds allow HTTP; release builds disable cleartext traffic. Rebuild after changing either Gradle property. The application ID is `com.routeguard.app`.

For photo uploads and viewing, `S3_ENDPOINT` must be reachable by the backend, phone, and contact's browser. `localhost`, `10.0.2.2`, and container-only names are not interchangeable across these clients. Use a shared reachable endpoint, with HTTPS for release use. MinIO's console on port 9001 is separate from its S3 API on port 9000.

## Backend configuration

Supported variables are listed in [`server/.env.example`](server/.env.example) and validated in [`server/src/lib/env.ts`](server/src/lib/env.ts).

| Variable | Purpose / default |
| --- | --- |
| `APP_BASE_URL` | Public origin used in emergency SMS incident links; default `http://localhost:3000`. |
| `DATABASE_URL` | PostgreSQL connection string. |
| `DATABASE_POOL_MAX` | Maximum connections per Node process; default `20`. |
| `DEVICE_TOKEN_PEPPER` | Secret used when hashing device tokens. Replace the development value with at least 32 random characters. |
| `GOOGLE_MAPS_SERVER_API_KEY` | Places and Routes key. Missing configuration returns HTTP 503 for those endpoints. |
| `SMS_PROVIDER` | `console` (default) or `twilio`. Console mode writes phone numbers and message bodies to worker logs. |
| `TWILIO_ACCOUNT_SID`, `TWILIO_AUTH_TOKEN`, `TWILIO_FROM_NUMBER` | Credentials and sender used when Twilio is selected. |
| `S3_ENDPOINT`, `S3_REGION`, `S3_BUCKET` | Object-storage endpoint, region, and existing private bucket. |
| `S3_ACCESS_KEY_ID`, `S3_SECRET_ACCESS_KEY` | Storage credentials held by the backend. |
| `S3_FORCE_PATH_STYLE` | Path-style bucket addressing; default `true`, suitable for MinIO. |
| `WORKER_POLL_MS` | Idle polling interval; default `1000`. |
| `WORKER_BATCH_SIZE` | Jobs claimed per iteration; default `20`, range `1`–`100`. |

### Complete container stack

When Next.js and the worker run inside Compose, update `server/.env` to use the container network:

```dotenv
NODE_ENV=production
DATABASE_URL=postgres://routeguard:routeguard@postgres:5432/routeguard
```

Configure `APP_BASE_URL` and `S3_ENDPOINT` as addresses reachable by their intended clients. `http://minio:9000` works between containers, but presigned URLs using that hostname will not work on a phone or external browser. Expose or reverse-proxy MinIO's API through the shared storage endpoint. Keep MinIO service credentials and the `S3_*` values consistent, and replace the development secrets before deployment.

```bash
docker compose up --build -d
docker compose logs -f web worker
```

The stack applies migrations before starting the API and worker. PostgreSQL and MinIO use named volumes. For a host-managed production deployment, run `npm run build` followed by `npm start`, with the worker in a separate supervised process and environment variables supplied to both.

The API avoids proxying photo bytes: the phone uploads directly to storage. Each API/worker process has its own database pool, and rate limits use a bounded map per process. Account for both when sizing or adding Node processes. This repository does not establish a maximum supported user count.

## Evidence, privacy, and connectivity

- **Trip data:** starting a trip registers the passenger name, destination, selected route, country, and contacts with the server. Ordinary continuous GPS samples remain on the phone. Incident events and location heartbeats upload during escalation.
- **Capture:** after confirmed deviation, the rear camera requests 640×480 analysis frames. EfficientDet Lite0 runs locally with a `0.55` score threshold. Frames containing a detected person are saved as JPEGs at quality 72. Analysis starts immediately, then runs every three seconds, increasing to every two seconds in emergency mode.
- **Encryption:** queued photos use AES-GCM with an Android Keystore key. The worker decrypts them before uploading JPEGs to private storage. Local encryption does not provide end-to-end encryption for server-stored photos; configure HTTPS and storage encryption separately.
- **Offline behavior:** once a trip starts, route detection, alarms, and stop logic run locally. Alert, event, and photo workers wait for connectivity and retry failures. Initial registration, route lookup, and trip creation require the backend. There is no direct-device SMS fallback.
- **Retention:** no automatic evidence deletion occurs, and local encrypted files remain after upload. An authenticated endpoint deletes selected server evidence; a complete in-app evidence-management screen is not implemented. Avoid storage lifecycle rules if evidence must remain indefinitely.
- **Sharing:** emergency SMS includes `/e/<shareToken>`. Anyone holding that link can view the latest uploaded location and up to 100 recent evidence entries. Refresh the page for new data. Object read/upload URLs expire after five minutes; trip share tokens currently have no expiry mechanism.
- **Authentication and retries:** APIs use per-installation bearer tokens stored as peppered hashes on the server. Incident operations check trip ownership. Client identifiers provide request-level idempotency. SMS retries skip recipients whose provider acceptance was recorded, and a timeout or interruption before recording acceptance can still lead to a repeat message.

## API overview

Paths are relative to the server origin. All `/api/v1` endpoints require `Authorization: Bearer <deviceToken>` except registration and health.

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/v1/health` | Database health and server time. |
| `POST` | `/api/v1/devices/register` | Register an installation or retry with the same registration credential. |
| `GET` | `/api/v1/places/search?q=...` | Search destinations through Google Places. |
| `POST` | `/api/v1/routes` | Compute driving routes with optional waypoints. |
| `POST` | `/api/v1/trips` | Create or retry a trip registration with contacts. |
| `POST` | `/api/v1/trips/{tripId}/events` | Store an incident event and update the trip location when the event is newer. |
| `POST` | `/api/v1/trips/{tripId}/alerts` | Queue an `early_warning` or `emergency` SMS job. A manual emergency alert can omit location when GPS has supplied no fix. |
| `POST` | `/api/v1/trips/{tripId}/evidence/presign` | Register metadata and obtain an upload URL. The PUT must match the declared content type and byte length. Changing either on a retry returns HTTP 409. |
| `DELETE` | `/api/v1/evidence/{evidenceId}` | Delete an owned server evidence object and row. |
| `GET` | `/e/{shareToken}` | Render incident location and photos using the share token. |

Request shapes are defined in Android's [`ApiModels.kt`](android/app/src/main/java/com/routeguard/app/network/ApiModels.kt) and validated by the server handlers. Apply database migrations and upgrade the API before distributing an updated Android app. Older installed apps can keep their registered device token. A legacy installation that lost its original token cannot retry registration against the same installation ID without its credential.

## Tests and build artifacts

Backend checks, from `server/`:

```bash
npm run test:coverage
npm run typecheck
npm run build
npm run test:integration
```

Integration tests require Docker or Podman. The runner starts disposable PostgreSQL on a random loopback port, applies migrations, exercises registration → trip → event → alert → worker processing with console SMS, and removes the container afterward. It sends no real SMS.

Android checks, from `android/`:

```bash
./gradlew :app:testDebugUnitTest :app:jacocoDebugUnitTestCoverageVerification :app:jacocoDebugUnitTestReport
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease :app:bundleRelease
```

Run debug lint and release packaging in separate invocations to avoid the observed KSP-generated-source race. Android's coverage gate requires 100% method coverage for selected business/safety classes; the backend gate requires 100% function coverage for included API/library/worker code. These gates do not imply coverage of every hardware callback or browser interaction.

| Output | Location |
| --- | --- |
| Debug APK | `android/app/build/outputs/apk/debug/app-debug.apk` |
| Release APK | `android/app/build/outputs/apk/release/app-release-unsigned.apk` |
| Release bundle | `android/app/build/outputs/bundle/release/app-release.aab` |
| Android unit-test report | `android/app/build/reports/tests/testDebugUnitTest/index.html` |
| Android coverage | `android/app/build/reports/jacoco/jacocoDebugUnitTestReport/html/index.html` |
| Android lint | `android/app/build/reports/lint-results-debug.html` |
| Backend coverage | `server/coverage/index.html` |

Release signing is not configured. Configure a keystore and signing settings before distributing a production release.

## Current boundaries

The native app is designed to monitor an armed trip with the screen locked, subject to Android foreground-service rules and device power management. Camera activation from the background, alarm audibility, notification actions, and GPS outages still require tests on physical devices.

Several specification items remain future work: a PWA route monitor, video recording/later upload, automatic arrival handling, full contact/evidence management screens, and SMS delivery receipts. Twilio acceptance means the provider accepted the request; it does not prove delivery to a contact.

The service can reload an active trip from Room after recreation, but currently constructs a fresh safety state machine. It does not restore an interrupted alarm's in-memory timers and escalation stage. Process-restart recovery remains incomplete.
