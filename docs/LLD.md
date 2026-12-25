# Home Safe low-level design

Implementation baseline `fc92c0c`. Check later changes to the linked source when working on a newer revision.

[High-level design](HLD.md) · [Project overview](../README.md)

## Trip initialization and local persistence

`MainActivity` connects Compose to the planner and trip flows published by `RouteGuardViewModel`. Setup persists the passenger settings and contact before attempting device registration. The route planner validates route selection and sends origin, destination and up to 10 via waypoints to the API. The Routes proxy asks Google for alternate driving routes when there are no intermediates. [View model](../android/app/src/main/java/com/routeguard/app/ui/RouteGuardViewModel.kt) · [Planner policy](../android/app/src/main/java/com/routeguard/app/ui/PlannerPolicy.kt) · [Routes proxy](../server/app/api/v1/routes/route.ts)

```mermaid
sequenceDiagram
    participant VM as Android view model
    participant Repo as AppRepository
    participant Room
    participant API as Next.js API
    participant DB as PostgreSQL
    participant Service as TripTrackingService

    VM->>Repo: Begin trip with selected route
    Repo->>Room: Read settings and contacts
    opt Installation token missing
        Repo->>API: Register installation
        API->>DB: Upsert device and token hash
        API-->>Repo: Return device bearer token
    end
    Repo->>Room: Save chosen route
    Repo->>API: POST trip with client trip UUID
    API->>DB: Begin transaction
    API->>DB: Upsert trip, contacts and stage preferences
    API->>DB: Commit transaction
    API-->>Repo: Return server trip ID and share token
    Repo->>Room: Persist active trip with server trip ID
    Repo-->>VM: Return active trip
    VM->>Service: Start foreground service
    Service->>Room: Load active trip and selected polyline
    Service->>Service: Start location updates and one-second ticker
```

The trip handler uses a single transaction to create the trip, upsert each contact and attach stage preferences. Replaying a request with the same device ID and client trip ID retains the server trip ID and share token. The repository creates a fresh client UUID for each new `beginTrip` invocation. If a trip response is lost after commit, a fresh start can create a second server-side trip. Failure before the repository saves the active row can leave the saved route on the phone without arming the service. [App repository](../android/app/src/main/java/com/routeguard/app/repository/AppRepository.kt) · [Trip handler](../server/app/api/v1/trips/route.ts)

| Android store | Main fields and use |
| --- | --- |
| Private preferences | Installation UUID and current device bearer token. |
| `settings` and `trusted_contacts` | Passenger details, country and emergency number, contact IDs and phone numbers, per-stage opt-ins and cancellation policy. |
| `saved_routes` and `active_trips` | Selected route, destination and polyline. The active row also has the client ID, server ID, latest accepted coordinates, latest speed, displayed state and start/end timestamps. |
| `safety_events` | Per-event UUID, trip ID, event type, capture time, fix metadata and upload flag. |
| `evidence` and app-private files | Per-photo UUID, trip ID, confidence, capture time, coordinates, encrypted file path, upload state, server ID and last error. |

[Auth store](../android/app/src/main/java/com/routeguard/app/data/AuthStore.kt) · [Room entities](../android/app/src/main/java/com/routeguard/app/data/Entities.kt) · [DAO](../android/app/src/main/java/com/routeguard/app/data/RouteGuardDao.kt) · [Exported Room schema](../android/app/schemas/com.routeguard.app.data.RouteGuardDatabase/1.json)

## Monitoring and escalation

The foreground service decodes the saved polyline and adapts Fused Location Provider callbacks into `LocationFix` values. It computes age from Android's monotonic location timestamp and gives the state machine an elapsed-realtime timestamp from callback processing. Wall-clock time is used for persisted and uploaded incident records. The normal location request targets a 3.5-second interval with 5 metres of displacement. Suspicion switches the request to one second with 1 metre of displacement and returning to the armed state restores the normal request. These are request parameters. Actual callback cadence depends on Android and GPS availability. [Tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt)

```mermaid
stateDiagram-v2
    [*] --> ArmedOnRoute
    ArmedOnRoute --> SuspectedDeviation: First accepted off-route fix
    SuspectedDeviation --> ArmedOnRoute: Accepted on-route fix
    SuspectedDeviation --> SuspectedDeviation: Off-route fix after a gap starts fresh proof
    SuspectedDeviation --> ConfirmedDeviationAlarm: Three or more fixes across at least five seconds
    ConfirmedDeviationAlarm --> FinalWarning: Alarm age reaches 10 seconds
    FinalWarning --> FinalStopVerification: Alarm age reaches 20 seconds
    FinalStopVerification --> EmergencyEscalation: Alarm age reaches 25 seconds
    ConfirmedDeviationAlarm --> StoppedAfterAlarm: Stop confirmed
    FinalWarning --> StoppedAfterAlarm: Stop confirmed
    FinalStopVerification --> StoppedAfterAlarm: Stop confirmed
    StoppedAfterAlarm --> ConfirmedDeviationAlarm: Reported movement resumes
```

| Rule | Behavior |
| --- | --- |
| Fix eligibility | Accept a fix no more than 10 seconds old with reported accuracy of 50 metres or better. Reject a non-increasing elapsed timestamp or a jump implying speed above 100 m/s from the previous accepted fix. Rejected fixes leave the trusted location unchanged. |
| Route distance | Scan the polyline segments and find the nearest point using a local planar projection. A route with one point uses Haversine distance. The off-route test is strictly greater than the accuracy-adjusted corridor `min(80, max(35, 1.5 × accuracyMetres))`. |
| Confirmation | At least three accepted off-route readings must span at least five seconds. An accepted on-route fix clears suspicion. A gap over five seconds between accepted fixes clears the partial proof before evaluating the new fix. |
| GPS health | The health monitor emits a loss transition after 10 seconds without accepted fixes and recovery on the first accepted fix afterward. Rejected samples never refresh GPS health, motion detection, evidence location or incident heartbeat location. |
| Escalation clock | A one-second ticker advances the three timed stages from the original alarm timestamp. A delayed tick can catch up through several stages. GPS loss leaves the clock running. Returning to the route after confirmation leaves the alarm state active. |
| Stop confirmation | Before emergency escalation, accepted readings below 5 km/h must span five seconds. With speed missing, displacement must stay under 10 metres from the stop-window anchor. A long reading gap or movement clears partial confirmation. |
| Movement after stop | A confirmed stop silences the alarm and pauses escalation. The ticker re-arms the alarm when an accepted speed of at least 5 km/h is available and GPS health is good. It reuses the original alarm timestamp, so escalation can resume immediately at an elapsed stage. |

[State machine](../android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) · [Route geometry](../android/app/src/main/java/com/routeguard/app/core/RouteGeometry.kt) · [GPS health](../android/app/src/main/java/com/routeguard/app/core/GpsHealthMonitor.kt)

The state machine emits effects and the service performs them. At confirmation the service starts the alarm and incident camera. At 10 seconds it queues early warning and speaks the final warning. At 25 seconds it increases the evidence analysis rate, queues emergency, speaks and opens `ACTION_DIAL`. The separate `VehicleMotionDetector` supports the ordinary on-route stopped announcement using reported speed. The **Call now** action opens the dialer directly. **Alert contacts** queues the emergency stage using the last accepted fix and has no coordinate to submit before the first accepted fix. [Tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) · [Motion detector](../android/app/src/main/java/com/routeguard/app/core/VehicleMotionDetector.kt) · [Alarm controller](../android/app/src/main/java/com/routeguard/app/alerts/SafetyAlertController.kt)

Room stores the current display state and latest fix. The alarm clock, accepted-fix history and confirmation windows remain in process memory. A recreated service loads the active trip and initializes a new `ArmedOnRoute` state machine. The location setup stops the service if precise location permission is missing. Missing camera permission skips incident capture while leaving the other escalation effects available. Authenticated ending updates the Room row to `Ended`, then stops tracking, alarm and capture. It leaves queued work and server records in place. [Tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) · [DAO](../android/app/src/main/java/com/routeguard/app/data/RouteGuardDao.kt)

## Backend interfaces and persistence

Device registration returns a random bearer token and stores its peppered hash. Re-registering an installation replaces the previous token hash. Android's network interceptor adds the token to backend requests matching the configured API scheme, host and port, excluding registration. Trip operations verify ownership before writing. The API validates request payloads with Zod and returns client errors for invalid parameters, missing or invalid authentication, missing owned records and rate limits. Rate limiting uses fixed-window counters in each API process. [Registration](../server/app/api/v1/devices/register/route.ts) · [Authentication](../server/src/lib/auth.ts) · [HTTP errors](../server/src/lib/http.ts) · [Rate limits](../server/src/lib/rate-limit.ts) · [Android interceptor](../android/app/src/main/java/com/routeguard/app/network/DeviceAuthInterceptor.kt)

| Endpoint | Persistence or request contract |
| --- | --- |
| `POST /api/v1/devices/register` | Upsert `devices` by installation UUID. Registration uses an IP-based limit. |
| `GET /api/v1/places/search` and `POST /api/v1/routes` | Authenticated Google proxies. Return HTTP 503 when the server map key is missing and HTTP 502 for upstream HTTP errors. [Places](../server/app/api/v1/places/search/route.ts) · [Routes](../server/app/api/v1/routes/route.ts) |
| `POST /api/v1/trips` | Upsert `trips` by device and client trip ID. Attach `contacts` through `trip_contacts` with preferences for each stage. The API and database enforce the India/112 and United States/911 pairs. [Trip handler](../server/app/api/v1/trips/route.ts) · [Country migration](../server/db/migrations/002_country_emergency_pair.sql) |
| `POST /api/v1/trips/{tripId}/events` | Insert a `safety_events` row unique per trip and client event ID, then update the trip's latest coordinates and speed. HTTP 202 is returned after both statements succeed. [Event handler](../server/app/api/v1/trips/%5BtripId%5D/events/route.ts) |
| `POST /api/v1/trips/{tripId}/alerts` | Insert an `alert_jobs` row unique per trip and idempotency key. HTTP 202 reports both acceptance and whether the key already existed. [Alert handler](../server/app/api/v1/trips/%5BtripId%5D/alerts/route.ts) |
| `POST /api/v1/trips/{tripId}/evidence/presign` | Upsert `evidence` metadata by trip and client evidence ID. Return its stable storage key, server evidence ID and signed PUT URL. [Presign handler](../server/app/api/v1/trips/%5BtripId%5D/evidence/presign/route.ts) |
| `DELETE /api/v1/evidence/{evidenceId}` | Look up evidence through its owned trip, remove the object and then delete the metadata row. A storage failure leaves the row intact. [Delete handler](../server/app/api/v1/evidence/%5BevidenceId%5D/route.ts) |
| `GET /e/{shareToken}` | Resolve the bearer share token, render trip information and sign reads for up to 100 recent evidence rows. [Incident viewer](../server/app/e/%5BshareToken%5D/page.tsx) |

[SQL schema](../server/db/migrations/001_initial.sql) · [Android API and data models](../android/app/src/main/java/com/routeguard/app/network/)

### Incident event upload

The service saves Room rows for state snapshots with effects and for incident heartbeats about every five seconds when accepted fixes arrive. It then schedules network-constrained work by event UUID. The worker reads the event and its server trip ID, posts the event and marks it uploaded on HTTP success. Tracking failures with an available fix can be written to Room through a separate path that does not schedule a worker. [Tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) · [Event worker](../android/app/src/main/java/com/routeguard/app/tracking/EventUploadWorker.kt)

The event insert and trip location update are separate SQL statements. The insert ignores duplicate event IDs, while the following update runs for every accepted request. A late or replayed upload can overwrite a newer position in the viewer. In addition, the Android serializer omits null fields while the server requires explicit nullable speed and battery fields. An event with either value missing can receive an HTTP 400 and exhaust its retries. [Android API serialization](../android/app/src/main/java/com/routeguard/app/network/ApiClient.kt) · [Event schema and SQL](../server/app/api/v1/trips/%5BtripId%5D/events/route.ts)

### Alert request and SMS delivery

```mermaid
sequenceDiagram
    participant Phone as Android alert worker
    participant API as Alert endpoint
    participant DB as PostgreSQL
    participant Worker as Node SMS worker
    participant Provider as SMS provider

    Phone->>API: POST stage, stable key and last accepted fix
    API->>DB: Insert pending job or ignore duplicate key
    API-->>Phone: 202 accepted and duplicate indicator
    Worker->>DB: Begin claim transaction
    Worker->>DB: Release stale claims and lock ready rows
    Worker->>DB: Set processing, lock time and attempt count
    Worker->>DB: Commit claim
    Worker->>DB: Resolve opted-in contacts for this stage
    loop For each opted-in contact
        Worker->>Provider: Submit message
        Provider-->>Worker: Provider result or error
    end
    alt All sends succeed
        Worker->>DB: Mark sent and persist provider results
    else Provider error
        Worker->>DB: Mark pending with backoff or failed
    end
```

1. Android enqueues network-constrained unique work by local trip and stage, with the accepted fix captured in the work input. The repository sends a stable per-trip, per-stage idempotency key. The automatic and manual emergency actions use the same stage and key. Request failures retry until the worker reaches its attempt cutoff. [Alert worker](../android/app/src/main/java/com/routeguard/app/tracking/AlertDeliveryWorker.kt) · [App repository](../android/app/src/main/java/com/routeguard/app/repository/AppRepository.kt)
2. The API builds the message from the trip, current request coordinates and local time string. The early warning includes a map link. The emergency message adds the incident viewer URL. The API accepts work after the insert or recognized duplicate. Provider operations happen later in another process. [Alert handler](../server/app/api/v1/trips/%5BtripId%5D/alerts/route.ts) · [Message templates](../server/src/lib/messages.ts)
3. The SMS worker returns claims older than two minutes to `pending`, locks ready rows in creation order using `FOR UPDATE SKIP LOCKED` and updates the batch in the same transaction. The worker processes claimed jobs concurrently outside the transaction and sends sequentially to recipients within each job. On provider error, the next attempt is delayed by `min(300, 5 × 2^attempts)` seconds, with the first retry after 10 seconds. A provider failure at attempt five or later marks the job terminal. An interrupted send can be retried from the start, so duplicate job submissions and duplicate recipient sends have different guarantees. [Worker implementation](../server/src/worker/alert-worker.ts)
4. A job reaches `sent` when the configured provider returns successfully for all selected recipients. The development console writes phone numbers and bodies to logs. Twilio returns provider acceptance and a message ID. No delivery-receipt callback updates the job based on handset delivery. [Console provider](../server/src/lib/providers/console-sms.ts) · [Twilio provider](../server/src/lib/providers/twilio-sms.ts)

### Evidence capture, upload and viewing

1. Confirmed deviation starts rear-camera analysis if camera permission is available. CameraX requests 640 × 480 frames and keeps the latest frame when the analyzer falls behind. The first frame is eligible immediately, with subsequent analysis gated to three seconds normally and two seconds in emergency mode. MediaPipe EfficientDet Lite0 considers up to five detections at a 0.55 score threshold. The controller keeps frames with a person category and records the highest person score. [Capture controller](../android/app/src/main/java/com/routeguard/app/evidence/IncidentEvidenceController.kt) · [Capture policy](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceCapturePolicy.kt) · [Person detector](../android/app/src/main/java/com/routeguard/app/evidence/PersonDetector.kt)
2. The controller compresses a qualifying frame to JPEG, encrypts it with AES-GCM using an Android Keystore key, persists the photo metadata and schedules the worker by evidence UUID. The worker marks the row `uploading`, decrypts the image, requests a signed URL and PUTs the JPEG directly to storage. On success it marks the Room row `uploaded` and stores the server evidence ID. On failure it records `failed` and an error and retries until the attempt cutoff. Local encrypted files remain after successful upload. [Evidence cipher](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceCipher.kt) · [Keystore](../android/app/src/main/java/com/routeguard/app/evidence/AndroidEvidenceKeyStore.kt) · [Evidence worker](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceUploadWorker.kt)
3. The presign endpoint checks trip ownership and validates reported JPEG or WebP metadata, including a reported byte size up to 5,000,000. It commits the row before it issues a five-minute, content-type-bound PUT URL. Retrying the same evidence UUID reuses its object key. The API has no upload-completion step. A successful presign therefore does not confirm that image bytes exist in storage. [Presign handler](../server/app/api/v1/trips/%5BtripId%5D/evidence/presign/route.ts) · [Storage adapter](../server/src/lib/storage.ts)
4. The server-rendered viewer looks up the trip by its share token and signs five-minute GET URLs for the 100 newest rows by capture time. The view shows the trip row update time, which can also change on a trip-registration retry. It reads metadata without checking object existence, so a pending or failed PUT can appear as an unavailable image. The browser loads images directly from storage. Explicit deletion removes the object first and its row second. Local and server retention are independent. [Viewer](../server/app/e/%5BshareToken%5D/page.tsx) · [Delete handler](../server/app/api/v1/evidence/%5BevidenceId%5D/route.ts)

## Verification coverage

| Area | Existing tests |
| --- | --- |
| GPS and state | Threshold edges, rejected samples, five-second proof windows, timer catch-up, stop and restart transitions, tunnel recovery and a seeded 300-reading jitter stream. [State machine tests](../android/app/src/test/java/com/routeguard/app/core/SafetyStateMachineTest.kt) · [GPS simulations](../android/app/src/test/java/com/routeguard/app/core/GpsFailureSimulationTest.kt) · [Route geometry tests](../android/app/src/test/java/com/routeguard/app/core/RouteGeometryTest.kt) |
| Android persistence and authentication | Trip registration before local arming, stable alert keys, active-trip queries, evidence state and same-origin bearer handling. [Repository tests](../android/app/src/test/java/com/routeguard/app/repository/AppRepositoryTest.kt) · [DAO tests](../android/app/src/test/java/com/routeguard/app/data/RouteGuardDaoTest.kt) · [Interceptor tests](../android/app/src/test/java/com/routeguard/app/network/DeviceAuthInterceptorTest.kt) |
| Photo policy and storage | Capture cadence, local encryption round trip and tamper rejection, signed URL generation, evidence metadata retries and object-first deletion. [Capture tests](../android/app/src/test/java/com/routeguard/app/evidence/EvidenceCapturePolicyTest.kt) · [Cipher tests](../android/app/src/test/java/com/routeguard/app/evidence/EvidenceCipherTest.kt) · [Storage tests](../server/src/lib/storage.test.ts) · [Presign tests](../server/app/api/v1/trips/%5BtripId%5D/evidence/presign/route.test.ts) · [Deletion tests](../server/app/api/v1/evidence/%5BevidenceId%5D/route.test.ts) |
| Server lifecycle | PostgreSQL-backed registration, authorization, trip/event replay, alert deduplication and console provider processing. Worker unit tests exercise lock recovery, polling and retry transitions. [Lifecycle integration test](../server/src/integration/safety-lifecycle.integration.test.ts) · [Worker tests](../server/src/worker/alert-worker.test.ts) |

The database lifecycle test invokes the server handlers with test requests and uses the console provider. It leaves the physical Android service, browser image loading, live Google and object storage calls, and Twilio delivery to separate verification. [Integration runner](../server/scripts/test-integration.sh) · [Test commands](../README.md#tests-and-build-artifacts)
