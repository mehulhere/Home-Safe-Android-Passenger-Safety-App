# Home Safe high-level design

This document covers the mobile clients and server. The Android sections describe the full configuration unless marked otherwise. The full configuration below includes optional services unavailable in the public Android build.

[Project overview](../README.md) · [Low-level design](LLD.md)

Home Safe protects an Android passenger who has selected the driving route they expect to follow. The phone detects sustained departures from that route and asks the driver to stop. If it cannot confirm a stop within the escalation window, it opens the system emergency dialer. Automatic contact alerts also require corroborating GPS evidence. Contacts can use the emergency SMS link to view incident data that has reached the server.

On protected trips, a separate [live sensor check](../android/app/src/main/java/com/routeguard/app/field/LiveFusion.kt) can confirm an additional alarm from simultaneous satellite and motion-model evidence. It runs on-device in memory. It cannot veto the original GPS detector. A separate [sparse GPS history](../android/app/src/main/java/com/routeguard/app/core/IndependentGps.kt) also evaluates trusted callbacks during dense sampling. Every alarm source shares incident persistence, the alarm clock, stop detection and the contact evidence policy. A [120-second observer](../android/app/src/main/java/com/routeguard/app/field/ParallelReview.kt) can report an alternative outcome in the opt-in archive. It has no connection to the alarm controls.

Protected trips and the in-app drive recorder each have a separate, persistent recording opt-in. Each saves trips locally for passenger review, labeling and explicit export. The offline replay runs without dispatching any safety effects. Each mode also offers separate opt-in sensor collection and on-device shadow scoring. A bounded queue carries sensor samples to the recording writer. Shadow outcomes stay in the local recording archive. The production alarm, contact policy, manual SOS and backend never consume them. The silent recorder provides no protection. [Recording instructions](../README.md#optional-local-trip-recording)

## iPhone TestFlight build

[HomeSafe for iPhone](../ios/README.md) shares installation registration, place search and car routing with the website APK. Both clients use local alarms and user-confirmed emergency calling. Neither sends SMS or captures photos in this configuration. The iPhone detector uses Core Location for alarms. A separate on-device motion check uses the same model weights as Android. Core Location speed and course can share position errors, so this advisory check has no authority over incidents. Only high-fidelity protected recordings save its results.

## Website build

One launcher offers Passenger safety and Drive recorder. An unfinished protected trip opens directly. The [website APK](../README.md#android-website-releases) keeps the signed recorder package so its local archive survives updates. The private recorder runs independently with explicit opt-in.

The website variant sets `LOCAL_ALERTS_ONLY`. It registers an installation without a passenger name and uses [self-hosted Delhi NCR planning](../README.md#delhi-ncr-routing). It saves India’s 112 dialer setting without requesting a contact or camera access. A local protected trip has no server trip ID. The service skips incident capture, event uploads and alert dispatch. The screen and notification omit SOS controls. Local alarms, dialer and authenticated stop remain active.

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
    Page -->|"Check object size"| Storage
    Page -->|"Return position and signed image URLs"| Contact
    Contact -->|"Fetch images using signed GET"| Storage
```

| Component | Responsibility |
| --- | --- |
| Android planner | Collects the safety profile, contact and permissions. Uses the current location to plan a trip, displays Google routes and lets the passenger select an exact polyline with optional must-pass waypoints. [Activity](../android/app/src/main/java/com/routeguard/app/MainActivity.kt) · [Planner](../android/app/src/main/java/com/routeguard/app/ui/RouteGuardViewModel.kt) |
| Android tracking service | Makes safety decisions on the phone. Owns location sampling, GPS health, deviation and stop confirmation, local notifications, alarm, incident capture and emergency dialer actions. [Tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) · [Safety state machine](../android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) |
| Android persistence and workers | Room stores setup, the active route, incident timing, alert status, events and photo metadata. App-private files hold encrypted photos. WorkManager schedules network-dependent alert requests, event uploads and photo uploads. [Room database](../android/app/src/main/java/com/routeguard/app/data/RouteGuardDatabase.kt) · [Tracking workers](../android/app/src/main/java/com/routeguard/app/tracking/) · [Evidence worker](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceUploadWorker.kt) |
| Next.js API and PostgreSQL | Proxy Places and Routes, register devices and trips, enforce device ownership, persist incident metadata and queue SMS jobs. PostgreSQL owns the durable job state alongside the trip data. [API handlers](../server/app/api/v1/) · [SQL schema](../server/db/migrations/001_initial.sql) |
| SMS worker and providers | A separate Node process claims jobs, resolves opted-in recipients by alert stage and records provider acceptance per contact. Twilio submits real SMS requests. The console provider logs development messages. [SMS worker](../server/src/worker/alert-worker.ts) · [Providers](../server/src/lib/providers/) |
| Incident viewer and object storage | The viewer resolves a trip share token, shows the latest uploaded location and signs reads for photos that pass a storage check. Phones and browsers transfer photo bytes directly to and from storage. [Incident viewer](../server/app/e/%5BshareToken%5D/page.tsx) · [Storage adapter](../server/src/lib/storage.ts) |

## Trip lifecycle

1. **Plan and arm.** The app registers its installation as needed, searches destinations through the API and requests driving routes from Google. Planning requires precise location, camera permission and, on Android 13+, notification permission. The passenger selects a route and starts protection with the app open and a secure screen lock configured. Trip creation stores the selected route and contact preferences on the server. The app saves the returned server trip ID before starting the foreground service. [Android repository](../android/app/src/main/java/com/routeguard/app/repository/AppRepository.kt) · [Trip endpoint](../server/app/api/v1/trips/route.ts)
2. **Monitor.** The service compares accepted fixes with the route corridor and tracks movement along and across the planned road. Leaving the corridor requires at least three readings over at least five seconds, with more evidence for ambiguous drift. Sustained reverse or parallel travel can confirm separately. A gap over five seconds breaks the confirmation window. The screen draws a temporary detour trace, while the service owns safety decisions. [Route geometry](../android/app/src/main/java/com/routeguard/app/core/RouteGeometry.kt) · [GPS health](../android/app/src/main/java/com/routeguard/app/core/GpsHealthMonitor.kt)
3. **Escalate.** The phone starts its alarm, voice prompt, vibration and person-gated photo analysis when deviation is confirmed. If a stop is still unconfirmed, the phone issues a local warning at 10 seconds, enters final verification at 20 seconds and opens the Android dialer at 25 seconds. The trial requires additional movement and GPS evidence for both automatic contact requests. Weak evidence may suppress them even during a real departure. Manual SOS bypasses this requirement. The passenger completes the call. A stop confirmed before emergency silences the alarm. Movement can resume escalation against the original deadline. [Safety state machine](../android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) · [Alarm and dialer controller](../android/app/src/main/java/com/routeguard/app/alerts/SafetyAlertController.kt)
4. **Request help manually.** The passenger can open the dialer or send an SOS independently of route deviation. A manual SOS can start without a location and enables location sharing as fixes arrive. It leaves automatic escalation and camera triggers unchanged. **New SOS…** requires confirmation and creates a separate request. Cancelling leaves earlier requests intact. [Trip controls](../android/app/src/main/java/com/routeguard/app/ui/ActiveTripScreen.kt) · [Alert worker](../android/app/src/main/java/com/routeguard/app/tracking/AlertDeliveryWorker.kt)
5. **Share the incident.** Once connected, Android workers submit events, alert requests and photos independently. The SMS worker refreshes the map link from the latest known position before each send. Emergency messages include the viewer link even when location is unavailable. The visible page checks for new positions every ten seconds. Reloading checks for additional photos. [Alert handler](../server/app/api/v1/trips/%5BtripId%5D/alerts/route.ts) · [Event handler](../server/app/api/v1/trips/%5BtripId%5D/events/route.ts) · [Location updates](../server/app/e/%5BshareToken%5D/LiveLocation.tsx)
6. **End protection.** A three-second hold or delayed accessibility confirmation starts device authentication. Android 9 and 10 use the screen-lock credential directly. Other supported versions offer strong biometrics or the device credential. Success ends the local trip and stops tracking, alarm and capture. Queued work and the share link can outlast local monitoring. The API has no trip-close operation. [Authentication](../android/app/src/main/java/com/routeguard/app/MainActivity.kt) · [Client API](../android/app/src/main/java/com/routeguard/app/network/RouteGuardApi.kt)

## Failure and recovery

| Condition | User-visible or operational behavior |
| --- | --- |
| Connectivity loss before arming | Destination lookup and trip registration require the API. A failed trip registration leaves the local protection service unstarted. |
| Connectivity loss on an armed trip | Deviation checks, alarm, stop confirmation and dialer actions continue locally. Pending incident work can resume with connectivity. Contacts see whatever has reached the server. The app has no direct-device SMS fallback. |
| Loss of acceptable GPS fixes | After ten seconds without an accepted fix, monitoring becomes degraded. The app hides live position and speed. The alarm clock continues, and requests may use the last known fix. A gap over five seconds also resets partial stop confirmation. |
| Android recreates the service | Reopening the app also requests a restart for an unfinished trip. The service reloads the active trip, restores a saved incident and catches up to its deadline. Partial suspicion and stop windows start fresh. A confirmed stop remains quiet. Android controls whether and when a restart occurs. |
| Tracking cannot start | A startup failure such as missing precise location leaves the trip available with degraded GPS and a failure notification. The initial SOS action can still queue help. A running service retries failed location subscriptions and camera startup separately. |
| SMS provider error or worker interruption | PostgreSQL retains job status and records acceptance per recipient. Retries skip recorded successes. Interruption between provider acceptance and recording it can still cause a duplicate. Android checks job status and exposes failures or uncertainty. Handset receipt remains unknown. |
| Evidence upload delayed or unavailable | Encrypted photos remain on the phone. The viewer loads position separately and omits unavailable objects or those with unexpected lengths. At process startup, the app requeues unfinished event and photo uploads by UUID, even for ended trips. Upload retries are bounded. |

## Data and trust boundaries

- **Device and API.** The app stores a per-installation bearer token in app-private preferences. The server stores a peppered hash and scopes incident writes and evidence deletion to the owning device. Android app backups exclude trip data, app files and preferences. [Device authentication](../server/src/lib/auth.ts) · [Trip ownership](../server/src/lib/trips.ts) · [Backup rules](../android/app/src/main/res/xml/data_extraction_rules.xml)
- **Location and capture.** Trip registration includes passenger and contact details, the selected route and destination. During ordinary monitoring the service keeps the latest accepted fix locally. During an incident or manual SOS, events and periodic heartbeats can upload coordinates and speed. A confirmed stop keeps the incident active. Camera analysis begins after confirmed deviation and retains person-positive frames. [Tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) · [Evidence controller](../android/app/src/main/java/com/routeguard/app/evidence/IncidentEvidenceController.kt)
- **Photo storage.** Android encrypts queued photos with a Keystore-backed AES-GCM key. The worker decrypts the JPEG for upload using a five-minute signed URL. The server can issue signed reads for the uploaded image. Transport and bucket encryption depend on deployment configuration. [Evidence cipher](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceCipher.kt) · [Evidence upload](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceUploadWorker.kt) · [Storage adapter](../server/src/lib/storage.ts)
- **Contact access and retention.** A person holding the share URL can view passenger name, destination, uploaded position and up to 100 recent photos whose stored lengths match their metadata. Signed object URLs expire after five minutes. The trip share token has no built-in expiry, and photos have no automatic deletion. An authenticated server endpoint supports explicit evidence deletion. [Incident viewer](../server/app/e/%5BshareToken%5D/page.tsx) · [Evidence deletion](../server/app/api/v1/evidence/%5BevidenceId%5D/route.ts)

## Runtime dependencies and tradeoffs

The [Compose stack](../docker-compose.yml) defines PostgreSQL, MinIO, bucket initialization, migrations, the Next.js web service and the SMS worker. PostgreSQL and object storage use persistent volumes. The web service waits for migrations and bucket initialization. The worker waits for the database and migrations. The API and share origin must be reachable by their clients, and signed object URLs must resolve from both the phone and the contact's browser. The [health route](../server/app/api/v1/health/route.ts) checks PostgreSQL connectivity. The [README](../README.md#local-setup) covers runtime configuration.

| Decision | Tradeoff |
| --- | --- |
| Evaluate the selected route on the phone | Keeps local decisions available on an armed trip without network latency. Android lifecycle, permissions and GPS quality govern continuity. |
| Detect distance from the polyline | Runs without a network map match and handles ordinary GPS jitter through a corridor and a confirmation window. It cannot distinguish every parallel road, infer direction of travel or determine why a driver left the route. |
| Use PostgreSQL for persistence and SMS jobs | Keeps deployment to one database and permits transactional worker claims. Notification throughput depends on polling, database availability and SMS provider capacity. A job shares one attempt budget across recipients, with individual acceptance records. |
| Upload directly to private object storage | Keeps image bytes off the application server's request path. Photo data and metadata commit independently, and storage must be reachable from each client that uses a signed URL. |
| Share by bearer link | Lets a contact open an incident with no account. Possession conveys access, and refreshing the page issues new object URLs while the trip token is valid. |

## Verification coverage

The [Android state tests](../android/app/src/test/java/com/routeguard/app/core/SafetyStateMachineTest.kt) and [GPS stream simulations](../android/app/src/test/java/com/routeguard/app/core/GpsFailureSimulationTest.kt) exercise deviation confirmation, recovery and escalation during GPS loss. The [database lifecycle integration test](../server/src/integration/safety-lifecycle.integration.test.ts) exercises registration, idempotent trip and event writes, alert deduplication, separate repeat requests and partial SMS retries against PostgreSQL with a console provider. [Test commands](../README.md#tests-and-build-artifacts) cover the broader automated suite. Physical-device testing is still needed for locked-screen monitoring, camera activation, alarm audibility and system dialer behavior.

## Offline validation

The [replay harness](../android/simulation/README.md) and the [drive recorder](../android/app/src/main/java/com/routeguard/app/field/FieldTrace.kt) run the same detector without dispatching its effects. The recorder uses a private process and backup-excluded files. The release app opens a non-exported activity through an explicit intent. Debug and website builds use the same chooser. Its process initializer skips the main trip repository and upload recovery. The normal app retains independent responsibility for existing protection and queued work.
