# Home Safe low-level design

This document covers the mobile clients and server. The Android sections describe the full configuration unless marked otherwise. The contracts below describe source behavior. The full configuration below includes optional services unavailable in the public Android build.

[High-level design](HLD.md) · [Project overview](../README.md)

## iPhone trip lifecycle

[Mode selection](../ios/HomeSafe/HSModeController.m) replaces the navigation root. The recorder retains its own library and settings. [Passenger safety](../ios/HomeSafe/HSSafetyController.m) requests precise GPS after destination selection. [The HTTPS client](../ios/HomeSafe/HSPlannerClient.m) stores an installation credential in Keychain, rejects redirects and ignores superseded responses. The controller requires alerts, sound and device authentication capability, and asks the passenger to review the route again if the origin moves 25 metres.

[The protected session](../ios/HomeSafe/HSProtectedTrip.m) stores a backup-excluded route and alarm state for recovery. Confirmed alarms survive GPS loss. Core Location callbacks feed [the portable GPS detector](../ios/HomeSafe/HSRouteDetector.c). Its projected progress and independent sparse samples use the same GPS stream. They cannot detect every shared error. Background execution depends on iOS. After termination, monitoring resumes only when reopened. [Authenticated stop](../ios/HomeSafe/HSSafetyController.m) removes the temporary route. Explicitly opted-in recordings remain in the local library.

[The motion observer](../ios/HomeSafe/HSMotionCheck.c) receives a copy of the signed projection after GPS effects have been applied. Core Motion supplies gravity, angular rate and user acceleration at a requested 25 Hz. A 256-sample ring integrates rotation about world up between successive trusted measurements. Rapid tilt, jolts, missing samples, stale, imprecise or ambiguous fixes break continuity. A single motion manager shares device motion with an optional high-fidelity recorder. Stopping recording leaves the in-memory observer active. Relaunch starts with an empty observation window.

[The portable classifier](../ios/HomeSafe/HSMotionModel.c) evaluates 76 features from 21 approximately one-second fixes against the nine Android folds. The model needs rotation agreement above 0.12 radians, margin at least 3 and no definite rejection. The display also requires ten seconds of sustained same-side evidence and a matching 4, 7 or 10 second displacement from integrated Core Location course and speed. This is a consistency check on correlated signals. No raw carrier phase or Doppler velocity is available. The observer can neither create nor suppress alarms, and cannot alter stop detection, recording consent or emergency actions.

## Website build

One launcher offers Passenger safety and Drive recorder. An unfinished protected trip opens directly. The [website APK](../README.md#android-website-releases) keeps the signed recorder package so its local archive survives updates. The private recorder runs independently with explicit opt-in.

The website variant sets `LOCAL_ALERTS_ONLY`. It registers an installation without a passenger name and uses [self-hosted Delhi NCR planning](../README.md#delhi-ncr-routing). It saves India’s 112 dialer setting without requesting a contact or camera access. A local protected trip has no server trip ID. The service skips incident capture, event uploads and alert dispatch. The screen and notification omit SOS controls. Local alarms, dialer and authenticated stop remain active.

## Trip initialization and local persistence

[MainActivity](../android/app/src/main/java/com/routeguard/app/MainActivity.kt) and the [Compose entry point](../android/app/src/main/java/com/routeguard/app/ui/RouteGuardApp.kt) show an active trip ahead of setup or permission prompts. In the full configuration, setup saves the passenger and contact together in Room. Planning requires precise location, camera access and notification permission on Android 13+. Starting protection also requires a secure device lock.

The [view model](../android/app/src/main/java/com/routeguard/app/ui/RouteGuardViewModel.kt) refreshes an origin older than 30 seconds. A change of at least 25 metres triggers recalculation and interrupts a pending start so the passenger can review the route. The [Routes proxy](../server/app/api/v1/routes/route.ts) accepts up to ten via waypoints and requests alternatives only without intermediates. The planner filters out invalid or empty polylines. [Planner policy](../android/app/src/main/java/com/routeguard/app/ui/PlannerPolicy.kt)

The successful start path assumes the passenger selected a route. Installation registration usually occurs during destination lookup or route calculation.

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
        Repo->>API: Register installation with saved credential
        API->>DB: Insert device or verify existing hash
        API-->>Repo: Return device bearer token
    end
    Repo->>Room: Save chosen route
    Repo->>API: POST trip with client trip UUID
    API->>DB: Begin transaction
    API->>DB: Insert trip and attach contact preferences
    API->>DB: Commit transaction
    API-->>Repo: Return server trip ID and share token
    Repo->>Room: Persist active trip with server trip ID
    Repo-->>VM: Return active trip
    VM->>Service: Start foreground service
    Service->>Room: Load active trip and selected polyline
    Service->>Service: Start location updates and one-second ticker
```

The [repository](../android/app/src/main/java/com/routeguard/app/repository/AppRepository.kt) serializes starts, checks for an existing active trip and generates a client UUID per invocation. The [trip handler](../server/app/api/v1/trips/route.ts) atomically inserts the trip, upserts contacts and attaches stage preferences. A matching replay returns the existing ID and share token without charging the creation limit. Comparison includes passenger, destination, route, country, emergency number and the final stage preferences per phone number. Contact order and display names are excluded. Conflicting details return 409.

A lost response after commit can leave only the saved route locally. Another start with a new UUID can create a second server trip. If Android throws while launching the foreground service, the view model ends the local row. Failure inside an already launched service follows the recovery path below.

| Android store | Main fields and use |
| --- | --- |
| Private preferences | Installation UUID, reusable registration credential and current bearer token. |
| `settings` and `trusted_contacts` | Passenger details, country and emergency number, contact IDs and phone numbers, per-stage opt-ins and cancellation policy. |
| `saved_routes` and `active_trips` | Selected route, destination and polyline. The active row also has the client ID, server ID, latest accepted coordinates, fix time and speed, safety state, GPS degradation, start/end times, alarm clocks and boot count, manual SOS flag and alert status masks. |
| `manual_sos_status` | One row per request UUID, indexed by trip. The DAO aggregates pending, failed, uncertain and unsupported outcomes across requests without erasing earlier failures. |
| `safety_events` | Per-event UUID, trip ID, event type, capture time, fix metadata, upload flag and retry exhaustion flag. |
| `evidence` and app-private files | Per-photo UUID, trip ID, confidence, capture time, coordinates, encrypted file path, upload state, server ID and last error. |

[Auth store](../android/app/src/main/java/com/routeguard/app/data/AuthStore.kt) · [Room entities](../android/app/src/main/java/com/routeguard/app/data/Entities.kt) · [DAO](../android/app/src/main/java/com/routeguard/app/data/RouteGuardDao.kt) · [Room migrations](../android/app/src/main/java/com/routeguard/app/data/RouteGuardDatabase.kt) · [Room schema v5](../android/app/schemas/com.routeguard.app.data.RouteGuardDatabase/5.json)

## Monitoring and escalation

The [tracking service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) decodes the saved polyline and processes each fused location in a batch. The high-accuracy request targets 3.5 seconds with a two-second minimum interval. Suspicion, an incident, manual SOS or a live sensor burst switches it to one second with a 750 ms minimum. Each usable pair of satellite velocity estimates with recent gyro input extends the burst through 30 seconds after receipt. There is no minimum displacement filter. Actual callbacks depend on Android and GPS availability.

Measurement time comes from the location's elapsed-realtime timestamp. The service calculates age at callback time and subtracts that age from wall time to estimate when the fix was recorded. This preserves spacing within a batch. The alarm starts at confirmation processing time, calculated as measurement time plus age, so buffered fixes cannot retroactively consume the stop window.

```mermaid
stateDiagram-v2
    [*] --> ArmedOnRoute
    ArmedOnRoute --> SuspectedDeviation: First accepted off-route fix
    SuspectedDeviation --> ArmedOnRoute: Accepted on-route fix
    SuspectedDeviation --> SuspectedDeviation: Off-route fix after a gap starts fresh proof
    ArmedOnRoute --> ConfirmedDeviationAlarm: Sustained reverse or parallel travel
    SuspectedDeviation --> ConfirmedDeviationAlarm: Sustained travel evidence or confirmed corridor departure
    ConfirmedDeviationAlarm --> FinalWarning: Alarm age reaches 10 seconds
    FinalWarning --> FinalStopVerification: Alarm age reaches 20 seconds
    FinalStopVerification --> EmergencyEscalation: Alarm age reaches 25 seconds
    ConfirmedDeviationAlarm --> StoppedAfterAlarm: Stop confirmed
    FinalWarning --> StoppedAfterAlarm: Stop confirmed
    FinalStopVerification --> StoppedAfterAlarm: Stop confirmed
    StoppedAfterAlarm --> ConfirmedDeviationAlarm: Speed or displacement confirms movement
```

| Rule | Behavior |
| --- | --- |
| Fix eligibility | Require a positive monotonic measurement time no later than now, age 0–10 seconds, reported accuracy 0–50 metres, valid coordinates and finite nonnegative speed if present. Reject a non-increasing elapsed timestamp or a jump implying speed above 100 m/s from the previous accepted fix. After a gap over five seconds, unusually fast travel or a jump over 350 m to an off-route point requires corroboration. A provisional position cannot replace the trusted fix. |
| Route distance | Use a per-trip [route index](../android/app/src/main/java/com/routeguard/app/core/RouteIndex.kt) to skip blocks beyond the current search radius. Project the remaining segments in a local plane and keep the earliest nearest segment, distance along the route and signed lateral offset. Longitude wraps at the antimeridian. Single points and zero-length segments use Haversine distance. The off-route test is strictly greater than the accuracy-adjusted corridor `min(80, max(35, 1.5 × accuracyMetres))`. |
| Corridor confirmation | At least three fixes must remain outside for at least five seconds. Confirm on repeated large separation or substantial outward motion consistent with the initial displacement and speed. Otherwise allow 12 seconds for accurate offsets or 20 seconds for noisier ones. Identical off-route coordinates alone cannot confirm while speed is absent or below the stop threshold. A stationary start with a modest offset waits for movement. An accepted inside fix clears this suspicion. A gap over five seconds restarts partial evidence. |
| Speed disagreement | Compare distance between consecutive accepted positions with travel estimated from reported speed. Decay accumulated excess over a 20 s timescale, cap each increase at 10 m and reset across gaps or a return from suspicion. Defer confirmation only when excess already exceeded both 10 m and the previous accuracy radius before departure, still exceeds or equals the current corridor based on the worse endpoint accuracy, and speed-derived travel since exit remains below the sum of the two accuracy radii. The discount expires after 20 s outside or two successive separations of at least 160 m. Independent reverse or parallel evidence can still confirm. |
| [Reverse movement](../android/app/src/main/java/com/routeguard/app/core/RouteProgress.kt) | Use samples spaced at least 2.5 seconds apart. Require at least four retreat steps, 12 seconds and 90 m, increasing the requirements for noisier fixes. Cap each step at 30 m. Abstain if a distant leg of the route could plausibly explain the heading. |
| Parallel travel | Require at least 120 m of forward progress and recent movement. With accuracy of 13 m or better throughout the 14-sample window, require 11 same-side readings and a sufficient capped mean offset. Smaller offsets need a change from seven preceding samples. Gaps, stops and implausible jumps between route segments reset the movement history. |
| Moderate accuracy | If a reading in that window exceeds 13 m uncertainty, use 21 samples on an unambiguous route with uncertainty at most 20 m. Compare five initial readings near the route against 11 stable readings on the same side, separated by a transition with an observed intermediate offset. The change must reach at least 15 m and the mean final uncertainty. The capped final offset must also reach 15 m and exceed mean uncertainty by at least 3 m. Each phase needs speed on both ends of at least two thirds of its intervals. Reject a speed discrepancy over 2 m/s, mean absolute discrepancy over 0.5 m/s, or net progress error over 3 m in any phase. |
| Lateral bias | Discount a sudden lateral step followed by a tight cluster within reported uncertainty. A jump over 12 m from near the centre between stopped fixes is also weak evidence. Retain only that conflicting offset until it changes, accuracy rules it out, continuity breaks or a complete moving history replaces it. Stopped samples never establish movement. |
| GPS health | The health monitor emits a loss transition after 10 seconds without accepted fixes and recovery on the first accepted fix afterward. Rejected samples never refresh GPS health, motion detection, evidence location or incident heartbeat location. |
| Escalation clock | A one-second ticker advances the three timed stages from the original alarm timestamp. A delayed tick can catch up through several stages. GPS loss leaves the clock running. Returning to the route after confirmation leaves the alarm state active. |
| Stop confirmation | Before emergency escalation, accepted readings measured at or after alarm start and below 5 km/h must span five seconds. With speed missing, displacement must stay under 10 metres from the stop-window anchor. A long reading gap or movement clears partial confirmation. |
| Movement after stop | A confirmed stop silences the alarm and pauses escalation. An accepted fix re-arms at ≥5 km/h or, without speed, ≥10 metres from the stop anchor. The ticker can also re-arm from a healthy moving speed. The original alarm timestamp still applies, so the next tick can immediately escalate. |

[State machine](../android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) · [Route geometry](../android/app/src/main/java/com/routeguard/app/core/RouteGeometry.kt) · [GPS health](../android/app/src/main/java/com/routeguard/app/core/GpsHealthMonitor.kt)

The service applies the state machine's effects. Confirmation starts camera analysis, vibration, a repeating alarm and a spoken request to stop. At ten seconds it speaks a final warning. At 25 seconds it increases analysis frequency, announces the dialer and requests `ACTION_DIAL`. The passenger must confirm the call. The separate [motion detector](../android/app/src/main/java/com/routeguard/app/core/VehicleMotionDetector.kt) handles ordinary on-route stop announcements. [Alarm controller](../android/app/src/main/java/com/routeguard/app/alerts/SafetyAlertController.kt)

The [trial contact policy](../android/app/src/main/java/com/routeguard/app/core/AutomaticContactPolicy.kt) filters automatic requests independently of the state machine. After an alarm it requires three or more consistent accepted fixes spanning at least five seconds, gaps at most five seconds, age at most three seconds, accuracy at most 25 m, speed at least 5 km/h when available and displacement at least the larger of 12 m and the latest accuracy radius. Qualifying evidence is distance of at least max(60 m, 3 × accuracy), unambiguous backtracking or unambiguous parallel travel with absolute lateral offset at least max(17 m, 1.6 × accuracy). An interruption discards partial support. Room v5 adds `active_trips.automaticContactEvidence` with a false default and retains completed qualification across restarts. Only the current stage can enqueue after qualification. A late emergency skips a missed early warning. Manual SOS remains independent.

[Trip recording](../android/app/src/main/java/com/routeguard/app/field/TripRecording.kt) uses separate private preferences and no-backup folders for protected and silent trips. A serial IO dispatcher appends raw readings and, for protected trips, live decisions. The [archive](../android/app/src/main/java/com/routeguard/app/field/FieldArchive.kt) recovers complete lines after interruption, flags partial trips and replays saved fixes against the encoded plan or a selected reference. Detector effects, corridor margin, distance in accuracy radii, directional evidence and trial eligibility remain distinct. These measurements are uncalibrated. User labels and explicit ZIP export support later analysis. The drive activity, initializer and location-only foreground service run in the private `:field` process in both builds. Only debug adds a launcher shortcut.

The [active screen](../android/app/src/main/java/com/routeguard/app/ui/ActiveTripScreen.kt) derives [status](../android/app/src/main/java/com/routeguard/app/ui/TripStatus.kt) from Room. The [map trace](../android/app/src/main/java/com/routeguard/app/ui/TripMapTrace.kt) holds up to 90 detour points in screen memory. Degraded GPS or tracking failure clears the current marker, trace and speed. [Route drawing](../android/app/src/main/java/com/routeguard/app/ui/TripRoute.kt) can fall back to a line without a street map. These display choices do not change the service's decisions.

### Live sensor confirmation

[LiveFusion](../android/app/src/main/java/com/routeguard/app/field/LiveFusion.kt) starts on protected trips outside an existing incident. It has a separate, in-memory listener set for acceleration, gravity, angular velocity, GNSS measurements and broadcast navigation. Live listeners are skipped before Android 10 because raw receiver timestamps are unavailable. The worker closes all listeners if a required registration fails. The worker reads the packaged model and consumes a bounded 512-event channel. No recording preference or archive is read by this path. Unsupported hardware, absent evidence, failed model loading or overload cannot veto ordinary GPS detection. Faster sampling on capable receivers can change the callback sequence.

The tracking service first accepts or rejects each fix with the original state machine. Only accepted pre-incident snapshots can confirm alarms through [the shared evaluator](../android/app/src/main/java/com/routeguard/app/field/FusionEvaluator.kt). It requires sustained same-side evidence for at least ten seconds. The satellite check compares a measured lateral departure with integrated Doppler and carrier motion over 4, 7 or 10 seconds, ending about two seconds behind the current measurement. Support lasts up to 15 seconds within a continuous same-side run. A failed velocity solution invalidates live satellite support. A usable velocity must be at most two seconds old. The same fix needs a supported rotation above 0.12 radians, fresh gyro coverage, a motion-model margin of at least 3 and no definitive drift rejection. Separate simulated alarm timestamps never qualify as agreement.

The service checks the latest callback identity and GPS health again on the main thread. [The state machine](../android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) rejects stale results older than three seconds from measurement, ambiguous projections, superseded fixes and already active incidents. Confirmation immediately starts the ordinary incident clock. After a parallel alarm the worker may continue in observation-only mode for the two-minute review. It exits when finished or at the next deadline check. The existing contact policy still needs later qualifying fixes. Neither manual SOS nor restored incident deadlines depend on this worker. Protected archives identify the new detector as `route-progress-2+fusion-1+independent-gps-1`. Live incident transitions appear in `live.ndjson`. Local replay is GPS-only.

[Independent GPS](../android/app/src/main/java/com/routeguard/app/core/IndependentGps.kt) keeps a second state machine. It samples accepted updates on an approximately three-second grid with 150 ms early tolerance, follows every fix during suspicion and resets on signal loss. The service still processes the full callback stream with its primary detector first. Supplemental confirmations must pass the same identity, freshness and ambiguity checks. Android supplies one shared location stream, so missing callbacks cannot be reconstructed and offline counts cannot predict actual device outcomes.

### Shadow mode

The [parallel review](../android/app/src/main/java/com/routeguard/app/field/ParallelReview.kt) is read-only. It uses a 61-fix window, the exported motion model with margin above 8 and a separately integrated velocity track. The track must start on route, stay within 6 m, disagree laterally by at least 12 m, finish within 10 m along the route and have no more than two consecutive missing one-second measurements. A hypothetical clearance needs fresh motion evidence and three fixes within 8 m of the route. The two-minute deadline and insufficient evidence retain the hypothetical alarm. Incomplete follow-up is distinct from clearance. Real callback timing, cold GNSS starts, route sampling and phone placement affect coverage. A protected in-memory evaluation requires no recording consent. Only an opted-in archive can save a local comparison, using its own sensor observations.


[Consent and lifetime](../android/app/src/main/java/com/routeguard/app/field/TripRecording.kt) require both recording and the versioned shadow switch in the selected mode. Both default off. The trip opens its own intake gate. Revocation or trip end closes intake immediately and schedules listener cleanup and finalization. Already accepted records can finish writing. A restarted service uses saved preferences and opens a new recording. Interrupted trips recover complete lines. No files are sent automatically.

For a high-fidelity drive, a successful non-wake-up sensor registration allows the [session gate](../android/app/src/main/java/com/routeguard/app/field/ShadowSession.kt) to hold a partial wake lock for the remaining drive time. Acquisition and revocation are synchronized. Closing the gate releases the lock before writer cleanup. If acquisition fails, recording continues on a best-effort basis. Protected trips and standard drives skip this request.

[Sensor callbacks](../android/app/src/main/java/com/routeguard/app/field/ShadowSensors.kt) use a dedicated handler. Requested frequencies are 50 Hz for gyro and acceleration, 25 Hz for gravity and rotation, 10 Hz for magnetic field, linear acceleration and game rotation, and 5 Hz for pressure. Android can supply fewer data. The extra receiver listener is passive during protection. High-fidelity normal drives request one-second receiver GPS alongside the fused stream. Raw GNSS, navigation and satellite callbacks depend on permission and handset support. Shadow recording never changes the fused-location cadence. The separate live detector may request faster updates. A [serial session](../android/app/src/main/java/com/routeguard/app/field/ShadowSession.kt) processes a bounded 768-sample queue and reports drops. At 256 MiB of extra records or less than 128 MiB of free space, shadow recording stops. These are per-trip and free-space safeguards, with no automatic deletion of older recordings.

Version 3 adds the following files to the existing private archive when events are available. Export includes all saved trips in that mode. Deleting a recording removes all its shadow files. The exported ZIP is unencrypted.

| File | Data and clock |
| --- | --- |
| `markers.ndjson` | Passenger event tags and tap times in milliseconds from drive start. |
| `review.ndjson` | Opted-in parallel review events, evidence and margin when available. |
| `fixes.ndjson` | Provider, relative measurement and receipt times in ns and ms, epoch ms, location, speed, altitude and available accuracies. |
| `meta.json` | Placement and drive label, emulator hint, marker and gap counts, shadow version, elapsed-realtime origin in ns, status, coverage, drops and first simulated alarms. An incomplete recording may lack final counts. |
| `sensors.ndjson` | Raw events and status changes. Subtract `shadow.startElapsedNs` from monotonic measurement or receipt ns before comparing with trip-relative ms. When a raw epoch clock is absent the top-level timestamp uses receipt and velocity abstains. |
| `velocity.ndjson` | East, north and up velocity estimates in m/s, counts and agreement or abstention reason. Time is the midpoint for interval estimates. |
| `shadow.ndjson` | Comparison on the original fix stream. Join in order against fixes, using both measured and received ms. Protected trips supply a copy of the live decision. Silent repeats run a separate detector on the reference path. |
| `passive.ndjson` | Independent comparison on receiver GPS fixes with accuracy. A regular stream can support the motion model when fused fixes are sparse. Its history is never combined with production fixes. |

[Scoring](../android/app/src/main/java/com/routeguard/app/field/ShadowScorer.kt) compares sustained GPS displacement, rotation corroboration, motion ML, satellite corroboration and conservative drift review. Each has private alarm and contact clocks. Simulated warning and emergency times use callback evidence, without stop inference or no-fix ticks. They do not indicate dispatch. Reference-only trips have no route to score. User labels remain separate from predictions.

The [motion features](../android/app/src/main/java/com/routeguard/app/field/ShadowScoreMotion.kt) require adequate gyro coverage, speed, bearing and 21 near-one-second fixes for a trained margin. Sparse fixes can support the rotation comparison. [Model export](../android/simulation/shadow/export.py) checks the frozen study inputs and numerical tree parity. The phone averages logit margins across nine folds for each of three models. These field comparisons differ from the original held-out study. A single selected route lacks alternate-road geometry and the retrospective receiver calibration. The [bounded review](../android/app/src/main/java/com/routeguard/app/field/ShadowModels.kt) examines both branches at unknown splits. An inconclusive interval retains the satellite proposal. The recording worker's results cannot drive live actions. The production worker uses its own instance of the same evaluator and requires positive motion and satellite support together.

[Broadcast orbit reconstruction](../android/app/src/main/java/com/routeguard/app/field/ShadowOrbit.kt) follows [IS-GPS-200N](https://www.gps.gov/sites/default/files/2025-07/IS-GPS-200N.pdf) for GPS L1 C/A. [Velocity estimation](../android/app/src/main/java/com/routeguard/app/field/ShadowGnss.kt) fits Doppler and time-differenced accumulated delta range with separate clock drift terms. At least five usable signals, continuous clocks, valid phase and horizontal agreement within 0.8 m/s are required to support a comparison. Missing ephemerides, carrier resets and irregular callbacks can leave this arm unavailable. The estimates share satellite and receiver errors. Agreement does not establish that the passenger is on the correct road.

### Service restart, permission loss and trip end

1. **Restore the clock.** On resume the app checks Room for an unfinished trip and requests monitoring even if the UI has not collected the trip yet. The sticky service serializes startup and reloads the active row. Room v2 added incident clocks, GPS state and alert flags. With a matching, known boot count, recovery uses the elapsed alarm timestamp. Otherwise it reconstructs elapsed time from the saved epoch, clamping negative age to zero. A clock rollback or a missing timestamp cannot move the alarm earlier in its progression than the saved stage. This supports recovery when the service runs again. Android controls restart timing.
2. **Restore effects.** The machine restores confirmed incidents, including a stopped vehicle. It ticks immediately, starts capture and resumes the alarm unless stopped. Already reached alert stages are checked for resubmission. A saved emergency does not itself reopen the dialer, though crossing the deadline during catch-up requests it. The last point can supply evidence metadata, alert coordinates and a stopped vehicle's anchor. Recovery accounts for the saved fix age immediately and ignores incident readings measured before restoration. Partial suspicion, accepted-fix history and incomplete stop windows start over.
3. **Handle failures.** Without precise location, a usable route or a successful foreground start inside the service, it marks GPS degraded, preserves an incident or sets `TrackingFailure`, posts a failure notification and stops itself. Manual SOS is handled before these checks. During monitoring, a failed location subscription marks GPS lost immediately and schedules a retry after five seconds. Camera failures or missing camera access schedule separate five-second retries during incidents. GPS recovery requires an accepted fix.
4. **End locally.** Touch and keyboard use a three-second hold. Accessibility long-click opens a confirmation enabled after the same delay. Android 9 and 10 request the device credential directly. Other supported versions allow strong biometrics or the device credential. Success marks the trip `Ended`, stops the service and cancels the tracking-failure notification. Queued uploads and server records remain.

[Service lifecycle](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) · [Recovery logic](../android/app/src/main/java/com/routeguard/app/core/SafetyStateMachine.kt) · [Authentication](../android/app/src/main/java/com/routeguard/app/MainActivity.kt) · [DAO](../android/app/src/main/java/com/routeguard/app/data/RouteGuardDao.kt)

## Backend interfaces and persistence

Android persists a random 32-byte registration credential before submitting it. The API uses it as the bearer token and stores a peppered hash. If omitted on first registration, the server generates a token. Replaying an installation ID requires a matching credential and an unrevoked device. The interceptor adds authorization only to the configured API origin and versioned path, excluding registration. Trip operations verify ownership. The API validates request payloads with Zod and returns client errors for invalid parameters, missing or invalid authentication, missing owned records and rate limits. Rate limiting uses fixed-window counters in each API process. [Registration](../server/app/api/v1/devices/register/route.ts) · [Authentication](../server/src/lib/auth.ts) · [HTTP errors](../server/src/lib/http.ts) · [Rate limits](../server/src/lib/rate-limit.ts) · [Android interceptor](../android/app/src/main/java/com/routeguard/app/network/DeviceAuthInterceptor.kt)

| Endpoint | Persistence or request contract |
| --- | --- |
| `POST /api/v1/devices/register` | Register or retry by installation UUID. A mismatched credential or revoked installation returns 409. Registration uses an IP-based limit. |
| `GET /api/v1/health` | [Database check](../server/app/api/v1/health/route.ts) returns 200 or 503. Registration and health are the two unauthenticated API operations. |
| `GET /api/v1/places/search` and `POST /api/v1/routes` | Authenticated Google proxies. Return HTTP 503 when the server map key is missing and HTTP 502 for upstream HTTP errors. [Places](../server/app/api/v1/places/search/route.ts) · [Routes](../server/app/api/v1/routes/route.ts) |
| `POST /api/v1/trips` | Create or replay by device and client trip ID. Accept 1–10 contact entries with at least one effective emergency recipient. The last preferences for each phone number win. The API and database enforce the India/112 and United States/911 pairs. [Trip handler](../server/app/api/v1/trips/route.ts) · [Country migration](../server/db/migrations/002_country_emergency_pair.sql) |
| `POST /api/v1/trips/{tripId}/events` | Insert a `safety_events` row unique per trip and client event ID, and conditionally advance the latest position in one SQL statement. Return 202 even for a duplicate. [Event handler](../server/app/api/v1/trips/%5BtripId%5D/events/route.ts) |
| `POST /api/v1/trips/{tripId}/alerts` | Create, deduplicate or reopen a failed job by trip and key. HTTP 202 returns `accepted` and `duplicate`. [Alert handler](../server/app/api/v1/trips/%5BtripId%5D/alerts/route.ts) |
| `GET /api/v1/trips/{tripId}/alerts?idempotencyKey=…` | Return the owned job’s `pending`, `processing`, `sent` or `failed` status with caching disabled. Unknown jobs return 404. |
| `POST /api/v1/trips/{tripId}/evidence/presign` | Upsert `evidence` metadata by trip and client evidence ID. Return its stable storage key, server evidence ID and signed PUT URL. [Presign handler](../server/app/api/v1/trips/%5BtripId%5D/evidence/presign/route.ts) |
| `DELETE /api/v1/evidence/{evidenceId}` | Look up evidence through its owned trip, remove the object and then delete the metadata row. A storage failure leaves the row intact. [Delete handler](../server/app/api/v1/evidence/%5BevidenceId%5D/route.ts) |
| `GET /e/{shareToken}` | Resolve the bearer share token, render trip information and sign reads for up to 100 verified photos. [Incident viewer](../server/app/e/%5BshareToken%5D/page.tsx) |
| `GET /e/{shareToken}/location` | [Position endpoint](../server/app/e/%5BshareToken%5D/location/route.ts) returns coordinates and recording time or 404. Responses use `private, no-store`. |

[SQL schema](../server/db/migrations/001_initial.sql) · [Android API and data models](../android/app/src/main/java/com/routeguard/app/network/)

### Offline queue and location ordering

[WorkManager](../android/app/src/main/java/com/routeguard/app/network/NetworkWork.kt) uses one-time requests with a connected-network constraint and `KEEP` for unfinished work of the same name. Events and photos use individual UUIDs. Alert submissions and status checks have separate identities. Enqueueing and Room writes are separate operations. At process startup, the [application](../android/app/src/main/java/com/routeguard/app/RouteGuardApplication.kt) requeues photo IDs in `pending`, `uploading` and `failed` state across all trips. Existing unfinished jobs keep their previous attempt and backoff. The same startup check schedules unsent events unless their retry budget is exhausted. Room v4 adds an exhaustion flag that defaults to false for older rows. A retry uses the original client event UUID, which the server deduplicates.

The [service](../android/app/src/main/java/com/routeguard/app/tracking/TripTrackingService.kt) records snapshots with effects and a fix. During an incident, including a confirmed stop, or a manual SOS it also records tracking failures with an available fix and heartbeats on accepted fixes at least five seconds apart. The first manual SOS can immediately share a current fix up to ten seconds old. The [event worker](../android/app/src/main/java/com/routeguard/app/tracking/EventUploadWorker.kt) posts the saved measurement time and samples battery at upload. It marks the row uploaded after HTTP success. Event and photo upload errors retry while `runAttemptCount < 8`. Missing server trip IDs count toward the same retry limit. Neither a completed nor an exhausted upload starts over on the next app launch.

The [event handler](../server/app/api/v1/trips/%5BtripId%5D/events/route.ts) defaults omitted speed and battery to null. Only a newly inserted event can update the trip through the same SQL statement. Events use `occurredAt` and alerts use `locationAt` for ordering. A reliable position advances only for a strictly newer measurement no more than two minutes ahead of server time. A missing or excessively future timestamp can seed an empty position with an unknown time. A valid measurement can repair an unknown or excessively future saved time. A winning alert clears the stored speed. [Location migration](../server/db/migrations/003_latest_location_time.sql) · [Alert handler](../server/app/api/v1/trips/%5BtripId%5D/alerts/route.ts)

### Alert request and SMS delivery

```mermaid
sequenceDiagram
    participant Phone as Android worker
    participant API as Alert API
    participant DB as PostgreSQL
    participant Worker as Node worker
    participant Provider as SMS provider

    Phone->>API: POST stage, stable key, time and available fix
    API->>DB: Check recipients and create, reuse or reopen job
    API-->>Phone: 202 accepted with duplicate flag
    Worker->>DB: Recover stale claims and lock ready jobs
    Worker->>DB: Commit processing status and attempt number
    loop Each recipient without recorded acceptance
        Worker->>DB: Renew claim and read latest position
        Worker->>Provider: Submit refreshed message
        alt Accepted
            Provider-->>Worker: Provider result
            Worker->>DB: Append result for this contact
        else Error
            Provider-->>Worker: Failure
            Worker->>Worker: Continue with remaining contacts
        end
    end
    Worker->>DB: Mark sent, retry later or fail
    Phone->>API: GET status by original key
    API-->>Phone: Current job status
```

**Manual and automatic requests.** Automatic keys are `<clientTripId>:<stage>`. The service suppresses automatic resubmission for submitted or unconfirmed stages. **Alert contacts** or **Send alert now** creates a manual emergency with key `<clientTripId>:emergency:manual:<requestId>`. The app checks the active trip and rejects an already recorded request ID under a mutex. Once manual sharing is active, notifications open the controls. **New SOS…** requires **Send SOS** to generate another request. Cancelling leaves the original work untouched. If starting the service throws, the view model can queue the same request directly. Manual SOS alone triggers neither camera capture nor the dialer. [Controls](../android/app/src/main/java/com/routeguard/app/ui/ActiveTripScreen.kt) · [Repository](../android/app/src/main/java/com/routeguard/app/repository/AppRepository.kt) · [Android worker](../android/app/src/main/java/com/routeguard/app/tracking/AlertDeliveryWorker.kt)

**Android status.** Each new manual request chains submission and status work, with Room v3 tracking individual outcomes. Automatic and legacy requests use trip flags and separately scheduled checks. On restart the service requeues checks for those flagged as queued. A POST failure retries while the attempt count is below eight, then becomes `Unconfirmed`. Early warning with no recipients (422) becomes `Skipped`. An accepted submission becomes `Queued`. Status checks never resend the POST. They map `sent` and `failed` to terminal outcomes, treat 404/405/501 as `Unsupported`, and otherwise retry while the count is below five before reporting `Unconfirmed`. Failed and unconfirmed outcomes trigger notifications. [Status persistence](../android/app/src/main/java/com/routeguard/app/data/RouteGuardDao.kt)

**Server acceptance.** Automatic alerts require both coordinates. Manual emergencies can omit both. The API selects the latest usable location, uses the local alert time supplied by Android and includes a viewer link for emergency messages even without a fix. No eligible stage recipient returns 422. A key bound to another stage returns 409. Same-stage duplicates reuse the job unless it failed, in which case the API resets attempts and preserves recorded recipient results. Only new or reopened jobs count toward the per-process limit of 12 per device and stage per hour. [Alert handler](../server/app/api/v1/trips/%5BtripId%5D/alerts/route.ts) · [Templates](../server/src/lib/messages.ts)

**Provider processing.** The [Node worker](../server/src/worker/alert-worker.ts) recovers claims older than two minutes to `pending` or, after five attempts, `failed`. It claims ready jobs in creation order with `FOR UPDATE SKIP LOCKED`, increments attempts and commits before sending. Jobs run concurrently and each job processes recipients sequentially. Before each send the worker checks the current attempt, renews its lock and refreshes the map link. It records each acceptance immediately and skips those contacts on retry. A timeout or crash before that write can still result in duplicate SMS.

Provider errors leave other recipients eligible in the same pass. Retries wait `min(300, 5 × 2^attempts)` seconds, starting at ten seconds. A fifth failed attempt or an empty recipient list ends the job as failed. A sent job records provider success for all selected recipients. The [console provider](../server/src/lib/providers/console-sms.ts) logs phone numbers and bodies. [Twilio](../server/src/lib/providers/twilio-sms.ts) returns acceptance and a message ID. There is no handset delivery callback.

### Evidence capture, upload and viewing

1. Confirmed deviation starts rear-camera analysis if camera permission is available. CameraX requests 640 × 480 frames and keeps the latest frame when the analyzer falls behind. The first frame is eligible immediately, with subsequent analysis gated to three seconds normally and two seconds in emergency mode. MediaPipe EfficientDet Lite0 considers up to five detections at a 0.55 score threshold. The controller keeps frames with a person category and records the highest person score. [Capture controller](../android/app/src/main/java/com/routeguard/app/evidence/IncidentEvidenceController.kt) · [Capture policy](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceCapturePolicy.kt) · [Person detector](../android/app/src/main/java/com/routeguard/app/evidence/PersonDetector.kt)
2. With a last known point available, the controller queues a qualifying JPEG (quality 72), encrypts it with AES-GCM using an Android Keystore key, persists the photo metadata and schedules the worker by evidence UUID. The worker marks the row `uploading`, decrypts the image, requests a signed URL and PUTs the JPEG directly to storage. On success it marks the Room row `uploaded` and stores the server evidence ID. Cancellation leaves the row recoverable. Other failures store an exception class and mark the row `failed` for retry or `exhausted` at the cutoff. A stale job cannot overwrite either a successful or exhausted result. Local encrypted files remain after successful upload. [Evidence cipher](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceCipher.kt) · [Keystore](../android/app/src/main/java/com/routeguard/app/evidence/AndroidEvidenceKeyStore.kt) · [Evidence worker](../android/app/src/main/java/com/routeguard/app/evidence/EvidenceUploadWorker.kt)
3. The presign endpoint checks trip ownership and validates reported JPEG or WebP metadata, including a reported byte size up to 5,000,000. It saves metadata before issuing a five-minute PUT URL signed for content type and byte length. A retry with the same UUID reuses the evidence ID and object key. Changing the type or size returns 409. Presigning reserves the upload without confirming completion. [Presign handler](../server/app/api/v1/trips/%5BtripId%5D/evidence/presign/route.ts) · [Storage adapter](../server/src/lib/storage.ts)
4. The [viewer](../server/app/e/%5BshareToken%5D/page.tsx) uses the share token to render passenger, destination and the latest uploaded position before photo checks complete. [LiveLocation](../server/app/e/%5BshareToken%5D/LiveLocation.tsx) polls every ten seconds while visible and on return to visibility. It prevents overlapping requests and aborts after eight seconds. Failure retains the last position with a warning.
5. The photo section reads metadata in pages of 100, newest capture first, and checks up to 12 objects concurrently using HEAD with a four-second timeout. Only matching byte lengths qualify for five-minute signed GETs. This verifies object availability and length, without validating image content. The viewer skips unavailable entries and continues until 100 qualify or rows run out. The browser loads objects directly. Reloading checks for new photos. Share tokens have no built-in expiry. [Deletion](../server/app/api/v1/evidence/%5BevidenceId%5D/route.ts) removes the object before its database row. Local encrypted copies remain independent.

## Verification coverage

| Area | Existing tests |
| --- | --- |
| GPS and state | Threshold edges, rejected samples, five-second proof windows, timer catch-up, stop and restart transitions, tunnel recovery and a seeded 300-reading jitter stream. [State machine tests](../android/app/src/test/java/com/routeguard/app/core/SafetyStateMachineTest.kt) · [GPS simulations](../android/app/src/test/java/com/routeguard/app/core/GpsFailureSimulationTest.kt) · [Route geometry tests](../android/app/src/test/java/com/routeguard/app/core/RouteGeometryTest.kt) |
| Recovery and manual SOS | Saved incident deadline, failed subscription, missing precise permission, SOS without coordinates, per-request status and exhausted checks. [Service tests](../android/app/src/test/java/com/routeguard/app/tracking/TripTrackingServiceTest.kt) · [Alert tests](../android/app/src/test/java/com/routeguard/app/tracking/AlertDeliveryWorkerTest.kt) · [Display tests](../android/app/src/test/java/com/routeguard/app/ui/TripStatusTest.kt) |
| Android persistence and authentication | Trip registration before local arming, stable alert keys, active-trip queries, Room v3 through v5 migrations, interrupted events and evidence uploads, and same-origin bearer handling. [Repository tests](../android/app/src/test/java/com/routeguard/app/repository/AppRepositoryTest.kt) · [DAO tests](../android/app/src/test/java/com/routeguard/app/data/RouteGuardDaoTest.kt) · [Event worker tests](../android/app/src/test/java/com/routeguard/app/tracking/EventUploadWorkerTest.kt) · [Evidence worker tests](../android/app/src/test/java/com/routeguard/app/evidence/EvidenceUploadWorkerTest.kt) · [Interceptor tests](../android/app/src/test/java/com/routeguard/app/network/DeviceAuthInterceptorTest.kt) |
| Photo policy and storage | Capture cadence, local encryption round trip and tamper rejection, signed URL generation, evidence metadata retries and object-first deletion. [Capture tests](../android/app/src/test/java/com/routeguard/app/evidence/EvidenceCapturePolicyTest.kt) · [Cipher tests](../android/app/src/test/java/com/routeguard/app/evidence/EvidenceCipherTest.kt) · [Storage tests](../server/src/lib/storage.test.ts) · [Presign tests](../server/app/api/v1/trips/%5BtripId%5D/evidence/presign/route.test.ts) · [Deletion tests](../server/app/api/v1/evidence/%5BevidenceId%5D/route.test.ts) |
| Server lifecycle | PostgreSQL-backed registration, authorization, trip/event replay, concurrent photo reservations, metadata conflicts, location ordering, distinct repeat SOS jobs, deduplication and partial recipient retries with the console provider. Worker unit tests exercise lock recovery, polling and retry transitions. [Lifecycle integration test](../server/src/integration/safety-lifecycle.integration.test.ts) · [Worker tests](../server/src/worker/alert-worker.test.ts) |

The database lifecycle test invokes the server handlers with test requests and uses the console provider. It leaves the physical Android service, browser image loading, live Google and object storage calls, and Twilio delivery to separate verification. [Integration runner](../server/scripts/test-integration.sh) · [Test commands](../README.md#tests-and-build-artifacts)
