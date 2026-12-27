# Home Safe

The [Android download](https://mehulpahuja.dev/home-safe.apk) opens with two modes. An active protected trip takes priority over the chooser.

| Mode | What happens | Network use |
| --- | --- | --- |
| **Passenger safety** | Choose a driving route in Delhi NCR. The phone monitors GPS, sounds a local alarm for a sustained deviation and can open the 112 dialer. You place the call. | Search and planning send an installation ID, query and route endpoints to the Home Safe server. Version 0.1.3 uses mehulpahuja.dev through Cloudflare. New builds use api.mehulpahuja.dev directly. Monitoring runs on the phone. |
| **Drive recorder** | Opt in to save GPS and optional motion data for review or export. No alarms or contact alerts. | Recording works offline. |

**The public APK cannot send SMS, share location with contacts or capture incident photos.** The full configuration described below supports those features with a separate backend setup. The public route preview shows the path without a street basemap. Verify your destination before starting. A device screen lock is required to end protection.

[HomeSafe for iPhone](ios/README.md) also offers **Passenger safety** and **Drive recorder**. The iOS 17+ TestFlight build uses the same Delhi NCR backend. Core Location drives local alarms. An advisory Core Motion check uses Android’s motion model to compare phone rotation with travel direction. It cannot change alarms. iOS lacks Android’s raw satellite measurements, so Android’s simulation results do not transfer. The iPhone app asks for confirmation before opening Phone for 112. SMS and photo sharing are unavailable.

## What happens during an incident in the full configuration

1. **Check the route.** A Kotlin foreground service compares GPS readings with the selected route. It adjusts the allowed distance for GPS accuracy and rejects stale readings and implausible jumps. A single bad reading cannot trigger an alarm.
2. **Ask the driver to stop.** After a sustained deviation, the phone sounds an alarm, vibrates and speaks a stop request. It checks for a stop using speed or changes in position.
3. **Capture evidence.** CameraX supplies frames to MediaPipe for on-device person detection. The app encrypts qualifying photos locally and queues them for upload.
4. **Alert contacts.** During the trial, automatic SMS requests also require sustained GPS evidence after the alarm. The emergency message links to a browser page with the latest uploaded location and incident photos. The app opens the emergency dialer and the passenger confirms the call.

**Connectivity matters.** Route setup needs a network connection. Once the trip is armed, route checks and local alarms run on the phone. SMS requests and photo uploads require connectivity. Contacts can only see information that has reached the server.

[Route decisions](android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) · [Person detection](android/app/src/main/java/com/routeguard/app/evidence/PersonDetector.kt) · [SMS worker](server/src/worker/alert-worker.ts) · [Incident viewer](server/app/e/%5BshareToken%5D/page.tsx)

## Using the app

Choose **Drive recorder** for a normal drive. Use **Change mode** when idle. In the website build, choose **Passenger safety**, save the safety settings, allow precise location and notifications, then search for a destination. The following steps apply to the full configuration.

1. Enter the passenger's name, choose India (`112`) or the United States (`911`), and add a trusted contact with an international phone number such as `+919876543210`.
2. Grant precise location, camera, and notification permissions. Camera permission is requested during setup; capture starts only after confirmed deviation.
3. Search for a destination and select the exact driving route. Long-press the map to add up to 10 must-pass waypoints.
4. Tap **Begin protected trip** while the app is open. The blue line shows the selected route. During a detour, the planned route becomes dashed and the solid line connects recent fixes recorded while this screen is open. Amber means a possible deviation and red means a confirmed one. The GPS label shows the age of the last fix. If the signal is lost, the app hides speed and current position. Tap the location button to fit the route and last position. Monitoring runs in a foreground service with an ongoing notification.
5. Use **Call 112** in India, **Call 911** in the US, or **Alert contacts** for manual escalation. After the first SOS, tap **New SOS…** and confirm **Send SOS** to alert contacts again. **Cancel** leaves the original request unchanged. **Send alert now** also works from the tracking-failure notification if precise location is unavailable. Ending protection requires a hold gesture followed by biometrics or the phone's device credential. Android 9 and 10 use the device credential directly.

The app suggests a country from network, SIM, or locale information, but only India and the United States are supported. Confirm the selection before travel.

## Alarm and escalation behavior

For travel outside the route corridor, confirmation requires at least three eligible off-route readings spanning at least five seconds. A clear turn away or repeated large separation can confirm quickly. Smaller offsets need longer observation because GPS errors can persist. Repeated identical positions with missing or stationary speed cannot confirm a departure on their own. If reported speed suggests little movement and GPS positions already disagreed with speed before the vehicle left the route, the phone can wait up to 20 seconds outside the corridor for stronger evidence. An accepted on-route reading clears that suspicion.

The phone also checks for sustained backtracking and consistent travel alongside the route. These checks use changes in position, progress along the route, speed and reported accuracy. They can trigger even inside the corridor. After a sudden sideways jump, the detector briefly discounts a tightly clustered offset that could be GPS bias. When GPS accuracy is moderate, a parallel departure needs a clear transition from near the route to a sustained offset. Reported speed must also agree with progress along the route before, during and after the transition. A real move that resembles GPS drift can take longer to confirm or go undetected. Closely spaced roads, noisy fixes and routes that double back can still cause mistakes. The app cannot infer whether a detour is authorized. Select the intended road before starting protection.

**Immediate alarms.** The phone evaluates the current detector and a second GPS history sampled about every three seconds from the same location stream. The first qualifying confirmation starts one incident. A separate 120-second analysis can estimate whether a parallel-road alarm would have cleared. It has no authority to hold an alarm, reset its clock or change contact eligibility.

**Motion and satellite confirmation.** During a protected trip the phone can also confirm a sustained departure when satellite motion from Doppler and carrier phase agrees with the observed path, gyro rotation supports the turn and the motion model agrees on the same fix. The original detector always runs first. The new check can add alarms and cannot cancel a detection. Missing data leaves ordinary protection in place. Once signals are usable the phone can request faster GPS updates, which may use more battery. These checks have been tested on simulated inputs. Their real-world false-alarm and missed-departure rates are unknown.

These times start **after deviation is confirmed**, rather than after the first off-route reading:

| Time | Behavior |
| --- | --- |
| `T+0` | Sound the alarm, vibrate, repeat “Please stop the car. Stop the car,” and start incident photo analysis. |
| `T+10s` | Speak the final warning if no stop has been confirmed. Queue the early warning only if the contact rule is met. |
| `T+20s` | Enter the final stop-verification stage. |
| `T+25s` | Queue the emergency SMS if eligible, increase photo-analysis frequency, announce emergency calling, and open the configured number in Android's system dialer. |

**Trial contact rule.** Both automatic messages require at least three additional reliable, consistent fixes over five or more seconds with continued movement. The [rule](android/app/src/main/java/com/routeguard/app/core/AutomaticContactPolicy.kt) checks distance relative to accuracy or sustained wrong-way or parallel travel. Once met, it stays met for that incident. Late evidence releases only the current stage. An actual deviation with weak GPS may produce no automatic SMS. Use **Alert contacts** for manual SOS. Alarm, photo and dialer timing remain independent.

During escalation, speed below 5 km/h must span five seconds to confirm a stop. When speed is unavailable, the state machine uses displacement below 10 metres across the stop window. A confirmed stop silences the alarm and produces a distinct vibration and announcement. Subsequent speed or displacement can re-arm escalation using the original alarm timeline. Returning to the route after the alarm begins does not dismiss it.

**Emergency calling opens the dialer; the passenger must complete the call.** The app does not automatically connect a call to police or verify that a call connected.

### GPS stutter and loss

The route state machine accepts fixes at most 10 seconds old with reported accuracy of 50 metres or better. It rejects non-increasing timestamps and jumps implying travel above 100 m/s. The route corridor is `min(80m, max(35m, accuracy × 1.5))`.

- Rejected fixes do not replace the trusted location used by motion detection, evidence metadata, or incident heartbeats.
- A gap longer than five seconds between accepted fixes restarts partial deviation and escalation-stop confirmation. Recovery requires fresh evidence rather than counting the outage toward confirmation.
- After 10 seconds without an accepted fix, the phone vibrates, speaks a GPS-loss warning, and shows degraded monitoring in the ordinary tracking notification. Loss and recovery announcements occur once per transition.
- GPS loss after a confirmed deviation does not cancel escalation or prove the vehicle stopped. Alerts use the last accepted location when a fresh one is unavailable.

After a gap, a distant or unusually fast jump may need a second consistent fix before it becomes the trusted location. The [offline simulator](android/simulation/README.md) exercises the detector without sending alerts.

### Optional local trip recording

Both modes start with recording off. Enable each once to save every subsequent trip in that mode until you turn it off. Recording starts with a trip and uses private, backup-excluded storage. Disabling future recording keeps past trips.

- **Protected trips.** Open **Optional trip recording** in setup or **Safety settings**. Monitoring continues. Incident sharing requires the full configuration. The recorder uses the same location callbacks as tracking. The live detector uses motion and satellite signals in memory whether or not recording is enabled. Saving those extra signals requires separate shadow consent.
- **Drive recorder.** Choose **Drive recorder**, enable **Allow trip recording**, grant precise location and notification permissions, then select **Start drive**. A foreground notification lets you stop while the phone is locked. Each session ends after at most eight hours. The recorder provides **no protection**. It never dispatches detector effects, starts camera capture or uploads a trip. Existing protected work stays independent.

| Mode | What the phone requests | Useful for |
| --- | --- | --- |
| Standard GPS | A precise fused fix each second | Baseline routes, repeated drives and gaps |
| High fidelity | Fused fixes plus one-second receiver GPS, motion, orientation, magnetic field, pressure, raw GNSS and navigation when available | Comparing handset movements with vehicle movement and studying drift |
| Protected trip with optional shadow recording | Original protection callbacks and an independent sensor log | Comparing actual alarms with hypothetical outcomes |

High fidelity needs its own opt-in. It uses additional battery and up to 256 MiB of extra storage per drive. Actual sample rates vary. **Switch to standard GPS** stops further sensor recording and leaves GPS running. Turning off recording also clears sensor consent. On protected trips the corresponding controls are **Allow shadow mode** and **Stop shadow mode**.

Start a drive with Home Safe open. The Android foreground service keeps requesting location when you switch apps or lock the screen. With High fidelity enabled, a drive that uses sensors which can pause during sleep requests a partial wake lock. The screen can still turn off. The lock ends when sensor recording stops or at the eight-hour drive limit. Standard GPS and protected trips do not request this lock. Battery restrictions, missing hardware and process termination can still leave gaps. See the [iPhone recording instructions](ios/README.md#record-and-export) for iOS behavior.

As a passenger, mark when you move the phone, the vehicle turns or stops, GPS jumps, or you leave and rejoin the route. The marker time is the tap time. After saving, choose the phone placement and label the drive. Save a reference for each direction, then select it from **New reference** to record a repeat. A reference can itself contain GPS error. The phone can score repeats and protected trips against their reference or plan. **Replay locally** evaluates GPS alone. Check counts, gaps, interruptions and satellite coverage before using a recording. Emulator hints and provider mock flags are separate, and neither guarantees a physical drive. [Technical details](docs/LLD.md#shadow-mode)

**Export recordings** creates an unencrypted ZIP for that mode with precise locations, timestamps, device model, sensor quality, labels, detector decisions and any additional shadow recordings. Choose a private local folder. No recordings are automatically exported. Delete individual recordings or all recordings in each library when finished. Remove repeats before their reference. Deleting local data leaves exported copies intact.

Run `python3 android/simulation/inspect_drives.py /path/to/home-safe-trips.zip` from the repository root to check the export locally. It summarizes observed rates, GPS gaps, markers, missing sensor data and emulator flags without printing coordinates. Review the flags before using a trip for training.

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

Replace `YOUR_ANDROID_MAPS_KEY` with a [Maps SDK for Android key](https://developers.google.com/maps/documentation/android-sdk/get-api-key) restricted to the app ID `com.routeguard.app` and your signing certificate’s SHA-1. Keep the separate Places and Routes server key on the server. When the Android key or Google Play services are missing, the planner and active trip show the route without a street map. Map gestures require Google Maps. If the map times out, tap **Retry map** to try loading the street map again. Route planning still requires a configured server.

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
| `OSRM_URL` | Internal OSRM endpoint. When set, routes use OSRM and search uses the imported `local_places` table. See [Delhi NCR routing](#delhi-ncr-routing). |
| `SMS_PROVIDER` | `disabled` by default in production, `console` otherwise, or `twilio` for a configured sender. Console logs phone numbers and message bodies. Use fictional data only. |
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
- **Sharing:** emergency SMS includes `/e/<shareToken>`. Anyone holding that link can view the latest uploaded location and up to 100 verified photos. The location updates automatically. Refresh the page to check for new photos. Object read/upload URLs expire after five minutes; trip share tokens currently have no expiry mechanism.
- **Authentication and retries:** APIs use per-installation bearer tokens stored as peppered hashes on the server. Incident operations check trip ownership. Client identifiers provide request-level idempotency. SMS retries skip recipients whose provider acceptance was recorded, and a timeout or interruption before recording acceptance can still lead to a repeat message.

## API overview

Paths are relative to the server origin. All `/api/v1` endpoints require `Authorization: Bearer <deviceToken>` except registration and health.

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/v1/health` | Database health and server time. |
| `POST` | `/api/v1/devices/register` | Register an installation or retry with the same registration credential. |
| `GET` | `/api/v1/places/search?q=...` | Search destinations through Google Places. |
| `POST` | `/api/v1/routes` | Compute driving routes with optional waypoints. |
| `POST` | `/api/v1/trips` | Identical retries reuse the trip without consuming quota. Changes to the route, passenger, destination, contact numbers or alert preferences return 409. |
| `POST` | `/api/v1/trips/{tripId}/events` | Store an incident event and update the trip location when the event is newer. |
| `POST` | `/api/v1/trips/{tripId}/alerts` | Queue an `early_warning` or `emergency` SMS job. A manual SOS can omit location when GPS has supplied no fix. Use a new idempotency key for each confirmed SOS and reuse that key for its retries. |
| `GET` | `/api/v1/trips/{tripId}/alerts?idempotencyKey=...` | Check an alert job on the registered device. Status is `pending`, `processing`, `sent` or `failed`. A sent job means the SMS provider accepted the messages. Handset delivery is unconfirmed. |
| `POST` | `/api/v1/trips/{tripId}/evidence/presign` | Register metadata and obtain an upload URL. The PUT must match the declared content type and byte length. Changing either on a retry returns HTTP 409. |
| `DELETE` | `/api/v1/evidence/{evidenceId}` | Delete an owned server evidence object and row. |
| `GET` | `/e/{shareToken}` | Show the latest location immediately and load up to 100 verified photos separately. |

The private trip page checks `GET /e/{shareToken}/location` every 10 seconds while visible. Fixes dated more than two minutes ahead cannot replace a reliable location. The SMS worker refreshes the map link before sending.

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

The regular release variant is unsigned. The website build uses a separate identity and signing process.

### Delhi NCR routing

The Android website build and iPhone client target `https://api.mehulpahuja.dev/api/v1/`. Before publishing a build, verify HTTPS and test registration, search and a route on this hostname. Older installations still use `https://mehulpahuja.dev/api/v1/`. Serve both paths from the same backend without redirecting or caching API requests. The iPhone client rejects redirects. Both hosts must accept the same installation credentials and apply registration limits using the original client IP.

The reverse proxy allows only health, installation registration, place search and driving routes. Keep PostgreSQL and OSRM on loopback, disable query logging and use `SMS_PROVIDER=disabled`. The SMS worker, incident pages and object storage are outside this deployment. The health check covers the database. Test a search and route separately after a map refresh.

Map data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright), licensed under ODbL 1.0. The [place extraction script](server/scripts/places.py) and the following recipe describe how to reproduce the regional data from the [northern](https://download.geofabrik.de/asia/india/northern-zone/northern-zone-261226.osm.pbf) and [central](https://download.geofabrik.de/asia/india/central-zone/central-zone-261226.osm.pbf) Geofabrik extracts dated 26 December 2026. Use Osmium CLI, Python with osmium 4.4.0 and OSRM 26.11.0 with the standard car profile. Run from the repository root in a clean workspace with the two downloads. Keep generated map files outside Git.

```sh
for region in northern central; do
  osmium extract -s complete_ways --set-bounds -b 76.75,28.20,77.80,29.00 "$region-zone-261226.osm.pbf" -o "$region-local.osm.pbf"
done
osmium merge northern-local.osm.pbf central-local.osm.pbf -o ncr.osm.pbf
osmium check-refs ncr.osm.pbf
python3 server/scripts/places.py ncr.osm.pbf > places.tsv
osrm-extract -p /opt/car.lua ncr.osm.pbf
osrm-partition ncr.osrm
osrm-customize ncr.osrm
osrm-routed --algorithm mld --ip 127.0.0.1 --port 5087 --verbosity NONE ncr.osrm
```

With OSRM running, execute `python3 server/scripts/route_places.py places.tsv > road-places.tsv` in a second shell. This adds nearby city names, alternative spellings and marked road points for campuses and other large destinations. These road points are approximate. They do not establish which gate is accessible. After migration 004, import into an empty table from psql with the following command. Set `OSRM_URL=http://127.0.0.1:5087` in the server environment. Search results for large areas can represent their centers. The router rejects points too far from a road.

```sql
\copy local_places FROM 'road-places.tsv' WITH (FORMAT csv, DELIMITER E'\t', QUOTE E'\x01', FORCE_NOT_NULL (context))
```

### Android website releases

Every push to `main` starts [the Android workflow](.github/workflows/android.yml). A manual run on `main` can also issue a new build. Run N produces version `0.1.N` and Android version code N + 1. Retrying a run keeps the number. Failed runs can leave gaps. Keep the workflow filename stable so GitHub retains the counter.

The [website APK](https://mehulpahuja.dev/home-safe.apk) installs as **HomeSafe – Passenger Safety** (`com.routeguard.app.recorder`). The old test app (`com.routeguard.app`) keeps its own recordings. Export them before uninstalling it. Download and open the new APK to update the existing signed recorder in place. Website publication does not install it on phones. Choose **Drive recorder** for offline recording. No production backend credentials are bundled.

A clean runner runs unit tests and lint, then packages the unsigned website variant. To reproduce the package locally, run `./gradlew -PwebsiteRun=1 :app:assembleWebsite` from `android/`. A separate job checks the package, version and label, signs it and verifies its pinned certificate. The `home-safe-android` GitHub environment accepts the `main` branch only. It holds `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`, `APK_UPLOAD_KEY`, `APK_KNOWN_HOSTS` and `APK_TARGET`. Keep a private backup of the signing key. Losing it prevents in-place updates.

The server runs [receive.py](android/deploy/receive.py) as a forced SSH command with forwarding and interactive access disabled. The receiver and its private state live outside the web root on the same filesystem. It rejects older runs, checks the upload length and SHA-256, keeps the previous APK privately and atomically replaces the download. GitHub downloads it again, compares every byte and checks the [public build metadata](https://mehulpahuja.dev/home-safe.json). Keep `home-safe.apk` and `home-safe.json` intact when publishing other portfolio changes. To roll back code, revert it on `main` so Android gets a higher version code. The iOS workflow remains scoped to `codex/ios`.

## Current boundaries

The native app is designed to monitor an armed trip with the screen locked, subject to Android foreground-service rules and device power management. Camera activation from the background, alarm audibility, notification actions, and GPS outages still require tests on physical devices.

Several specification items remain future work: a PWA route monitor, video recording/later upload, automatic arrival handling, full contact/evidence management screens, and SMS delivery receipts. Twilio acceptance means the provider accepted the request; it does not prove delivery to a contact.

Android controls when a killed service restarts. Reopening Home Safe also requests monitoring for an unfinished trip. Recovery restores confirmed incidents and their original deadlines, keeps confirmed stops quiet and starts partial confirmation windows over. Time while the process is absent can delay alerts. If tracking is unavailable, restore precise location access and reopen the app.

On startup, Home Safe checks for unscheduled or interrupted incident events and encrypted photo uploads. Retries keep the original event or photo ID and request a fresh upload URL for each photo. Completed and exhausted uploads stay out of the queue.
