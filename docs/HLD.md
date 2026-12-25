# Home Safe high-level design

Implementation baseline `fc92c0c`. Check later changes to the linked source when working on a newer revision.

[Project overview](../README.md) · [Low-level design](LLD.md)

Home Safe protects an Android passenger who has selected the driving route they expect to follow. The phone detects sustained departures from that route and asks the driver to stop. If it cannot confirm a stop within the escalation window, it queues alerts to trusted contacts and opens the system emergency dialer. Contacts can use the emergency SMS link to view incident data that has reached the server.

## System architecture

```mermaid
flowchart LR
    Passenger["Passenger"] --> App["Android app and foreground trip service"]
    GPS["Android fused location and camera"] --> App
    App -->|"Display the route"| Maps["Google Maps SDK"]
    App -->|"Plan, register, and synchronize"| API["Next.js API"]
    API -->|"Place search and driving routes"| Google["Google Places and Routes"]
    API -->|"Trip records and SMS jobs"| DB[("PostgreSQL")]
    DB -->|"Claim eligible SMS jobs"| Worker["Node SMS worker"]
    Worker -->|"Send to opted-in contacts"| SMS["Twilio or development console"]
    SMS -->|"Twilio SMS with incident link"| Contact["Trusted contact"]
    Contact -->|"Open incident link"| Page["Next.js incident viewer"]
    Page -->|"Trip and evidence metadata"| DB
    API -->|"Presign upload or delete evidence"| Storage[("Private S3-compatible storage")]
    App -->|"Upload using signed PUT"| Storage
    Page -->|"Return signed image URLs"| Contact
    Contact -->|"Fetch images using signed GET"| Storage
```

| Component | Responsibility |
| --- | --- |
| Android planner | Collects the safety profile, contact and permissions. Uses the current location to plan a trip, displays Google routes and lets the passenger select an exact polyline with optional must-pass waypoints. [Activity](../android/app/src/main/java/com/routeguard/app/MainActivity.kt) · [Planner](../android/app/src/main/java/com/routeguard/app/ui/RouteGuardViewModel.kt) |
| Android tracking service | Makes safety decisions on the phone. Owns location sampling, GPS health, deviation and stop confirmation, local notifications, alarm, incident capture and emergency dialer actions. [Tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) · [Safety state machine](../android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) |
| Android persistence and workers | Room stores setup, the active route, incident events and photo metadata. App-private files hold encrypted photos. WorkManager schedules network-dependent alert requests, event uploads and photo uploads. [Room database](../android/app/src/main/java/com/routeguard/app/data/RouteGuardDatabase.kt) · [Tracking workers](../android/app/src/main/java/com/routeguard/app/tracking/) · [Evidence worker](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceUploadWorker.kt) |
| Next.js API and PostgreSQL | Proxy Places and Routes, register devices and trips, enforce device ownership, persist incident metadata and queue SMS jobs. PostgreSQL owns the durable job state alongside the trip data. [API handlers](../server/app/api/v1/) · [SQL schema](../server/db/migrations/001_initial.sql) |
| SMS worker and providers | A separate Node process claims jobs, resolves opted-in recipients by alert stage and calls the configured provider. Twilio submits real SMS requests. The console provider logs development messages. [SMS worker](../server/src/worker/alert-worker.ts) · [Providers](../server/src/lib/providers/) |
| Incident viewer and object storage | The viewer resolves a trip share token, shows the uploaded location and signs URLs for photos in the private bucket. Phones and browsers transfer photo bytes directly to and from storage. [Incident viewer](../server/app/e/%5BshareToken%5D/page.tsx) · [Storage adapter](../server/src/lib/storage.ts) |

## Trip lifecycle

1. **Plan and arm.** The app registers its installation as needed, searches destinations through the API and requests driving routes from Google. The passenger selects a route and starts protection while the app is open. Trip creation stores the selected route and contact preferences on the server. The app saves the returned server trip ID before starting the foreground service. [Android repository](../android/app/src/main/java/com/routeguard/app/repository/AppRepository.kt) · [Trip endpoint](../server/app/api/v1/trips/route.ts)
2. **Monitor.** The service compares accepted fixes with the route corridor. Sustained deviation requires at least three eligible off-route readings spanning five seconds. GPS quality and continuity checks keep a single noisy fix or an outage from confirming a deviation. [Route geometry](../android/app/src/main/java/com/routeguard/app/core/RouteGeometry.kt) · [GPS health](../android/app/src/main/java/com/routeguard/app/core/GpsHealthMonitor.kt)
3. **Escalate.** The phone starts its alarm, voice prompt, vibration and person-gated photo analysis when deviation is confirmed. If a stop is still unconfirmed after 10 seconds, the phone queues an early-warning SMS request. It enters final verification at 20 seconds and queues the emergency alert at 25 seconds while opening the Android dialer. The passenger completes the call. [Safety state machine](../android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) · [Alarm and dialer controller](../android/app/src/main/java/com/routeguard/app/alerts/SafetyAlertController.kt)
4. **Share the incident.** On connectivity, Android workers submit incident events, alert requests and qualifying photos. The SMS worker sends the stage-specific messages to opted-in contacts. The emergency message includes a map link for the alert's fix and an incident viewer link. Refreshing the viewer can show later uploads. [Alert handler](../server/app/api/v1/trips/%5BtripId%5D/alerts/route.ts) · [Event handler](../server/app/api/v1/trips/%5BtripId%5D/events/route.ts) · [Incident viewer](../server/app/e/%5BshareToken%5D/page.tsx)
5. **Disarm.** A three-second hold followed by Android biometric or device-credential authentication ends the local trip and stops tracking, the alarm and capture. The server has no corresponding trip-close route in this implementation, so the existing share link and queued work can outlast local monitoring. [Protected-trip controls](../android/app/src/main/java/com/routeguard/app/ui/RouteGuardApp.kt) · [Authentication entry point](../android/app/src/main/java/com/routeguard/app/MainActivity.kt) · [Client API contract](../android/app/src/main/java/com/routeguard/app/network/RouteGuardApi.kt)

## Failure and recovery

| Condition | User-visible or operational behavior |
| --- | --- |
| Connectivity loss before arming | Destination lookup and trip registration require the API. A failed trip registration leaves the local protection service unstarted. |
| Connectivity loss on an armed trip | Deviation checks, alarm, stop confirmation and dialer actions continue locally. Pending incident work can resume with connectivity. Contacts see whatever has reached the server. The app has no direct-device SMS fallback. |
| Loss of acceptable GPS fixes | After 10 seconds the phone announces GPS loss and shows degraded monitoring in the ordinary tracking notification. A gap over five seconds breaks partial deviation and escalation-stop confirmation. Once alarmed, the escalation clock continues and alert coordinates can come from the last accepted fix. |
| Android interrupts or recreates the service | The service can reload the persisted active trip and selected route. It creates a fresh safety state machine, so an interrupted alarm stage, timing window and last accepted fix are lost. Camera activation and locked-screen behavior depend on Android foreground-service and power-management rules. |
| SMS provider error or worker interruption | PostgreSQL keeps jobs durable. Stale claims become eligible again and handled provider failures retry with backoff. Retrying a partially sent job can send a duplicate to an earlier recipient. Provider acceptance gives no handset delivery confirmation. |
| Evidence upload delayed or unavailable | The app retains an encrypted local copy and retries upload failures. The viewer can encounter metadata whose photo has yet to upload. |

## Data and trust boundaries

- **Device and API.** The app stores a per-installation bearer token in app-private preferences. The server stores a peppered hash and scopes incident writes and evidence deletion to the owning device. Android app backups exclude trip data, app files and preferences. [Device authentication](../server/src/lib/auth.ts) · [Trip ownership](../server/src/lib/trips.ts) · [Backup rules](../android/app/src/main/res/xml/data_extraction_rules.xml)
- **Location and capture.** Trip registration includes passenger and contact details, the selected route and destination. During ordinary monitoring the service keeps the latest accepted fix locally. Incident state changes with effects and periodic incident heartbeats can upload coordinates and speed. Camera analysis begins after confirmed deviation and retains person-positive frames. [Tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) · [Evidence controller](../android/app/src/main/java/com/routeguard/app/evidence/IncidentEvidenceController.kt)
- **Photo storage.** Android encrypts queued photos with a Keystore-backed AES-GCM key. The worker decrypts the JPEG for upload using a five-minute signed URL. The server can issue signed reads for the uploaded image. Transport and bucket encryption depend on deployment configuration. [Evidence cipher](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceCipher.kt) · [Evidence upload](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceUploadWorker.kt) · [Storage adapter](../server/src/lib/storage.ts)
- **Contact access and retention.** A person holding the share URL can view passenger name, destination, uploaded position and up to 100 recent evidence entries. Signed object URLs expire after five minutes. The trip share token has no built-in expiry, and photos have no automatic deletion. An authenticated server endpoint supports explicit evidence deletion. [Incident viewer](../server/app/e/%5BshareToken%5D/page.tsx) · [Evidence deletion](../server/app/api/v1/evidence/%5BevidenceId%5D/route.ts)

## Deployment and tradeoffs

The [Compose stack](../docker-compose.yml) defines PostgreSQL, MinIO, bucket initialization, migrations, the Next.js web service and the SMS worker. PostgreSQL and object storage use persistent volumes. The web service waits for migrations and bucket initialization. The worker waits for the database and migrations. The API and share origin must be reachable by their clients, and signed object URLs must resolve from both the phone and the contact's browser. The [health route](../server/app/api/v1/health/route.ts) checks PostgreSQL connectivity. The [README](../README.md#local-setup) covers runtime configuration.

| Decision | Tradeoff |
| --- | --- |
| Evaluate the selected route on the phone | Keeps local decisions available on an armed trip without network latency. Android lifecycle, permissions and GPS quality govern continuity. |
| Detect distance from the polyline | Runs without a network map match and handles ordinary GPS jitter through a corridor and a confirmation window. It cannot distinguish every parallel road, infer direction of travel or determine why a driver left the route. |
| Use PostgreSQL for persistence and SMS jobs | Keeps deployment to one database and permits transactional worker claims. Notification throughput depends on polling, database availability and SMS provider capacity. A job has one retry boundary for all of its recipients. |
| Upload directly to private object storage | Keeps image bytes off the application server's request path. Photo data and metadata commit independently, and storage must be reachable from each client that uses a signed URL. |
| Share by bearer link | Lets a contact open an incident with no account. Possession conveys access, and refreshing the page issues new object URLs while the trip token is valid. |

## Verification coverage

The [Android state tests](../android/app/src/test/java/com/routeguard/app/core/SafetyStateMachineTest.kt) and [GPS stream simulations](../android/app/src/test/java/com/routeguard/app/core/GpsFailureSimulationTest.kt) exercise deviation confirmation, recovery and escalation during GPS loss. The [database lifecycle integration test](../server/src/integration/safety-lifecycle.integration.test.ts) exercises registration, idempotent trip and event writes, alert deduplication and console SMS processing against PostgreSQL. [Test commands](../README.md#tests-and-build-artifacts) cover the broader automated suite. Physical-device testing is still needed for locked-screen monitoring, camera activation, alarm audibility and system dialer behavior.
