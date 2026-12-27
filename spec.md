# RouteGuard Android App Specification

Status: Approved and implemented as the Version 1 foundation  
Primary platform: Native Android  
Future companion: Limited PWA  

## 1. Product Summary

RouteGuard is a personal travel-safety application for passengers. Before a trip, the passenger selects the exact expected driving route. While the trip is armed, the application continues monitoring location when the screen is locked or the passenger falls asleep.

When sustained travel away from, backward along or alongside the selected route is confirmed, RouteGuard starts a loud local alarm, strong vibration, and spoken instructions asking the driver to stop. If the vehicle remains in motion, the application escalates through timed warnings, alerts emergency contacts, and opens the appropriate emergency number in Android's system dialer.

The initial release supports:

- India: emergency number `112`.
- United States: emergency number `911`.
- Automatic country suggestion with mandatory visible confirmation and manual override.
- Google Maps route selection.
- Background trip monitoring through an Android location foreground service.
- Emergency-contact SMS through a server-side SMS provider.
- Optional direct-from-device SMS fallback if `SEND_SMS` is granted and Google Play approves the physical-safety permission declaration.

## 2. Safety Boundary

RouteGuard is an assistive safety tool, not a guaranteed emergency-response system.

- GPS can be delayed or inaccurate, especially in tunnels, parking structures, urban canyons, and areas with weak signals.
- Mobile data, cellular service, battery state, device settings, OEM background restrictions, and provider outages can delay alerts.
- A normal third-party Android application cannot silently call emergency services. RouteGuard must open the system emergency dialer and require the user to complete or confirm the call.
- The app must never claim that police or emergency contacts were reached unless delivery or call state can actually be verified.
- The alarm includes immediate `I'm safe`, `False alarm`, `Call now`, and `Send alert now` controls.

## 3. Goals

1. Let a passenger select and visibly confirm the exact expected route before departure.
2. Continue monitoring during screen lock and ordinary app backgrounding.
3. Detect meaningful route deviation while resisting false alarms caused by GPS drift.
4. Wake the passenger and make the driver aware of the safety alarm.
5. Detect whether the vehicle has stopped and clearly notify the passenger.
6. Escalate predictably when the vehicle remains in motion.
7. Notify trusted contacts with actionable trip and location information.
8. Prepare an emergency call using the correct country-specific number.
9. Minimize collection and retention of sensitive location information.

## 4. Non-Goals for Android Version 1

- Silent or automatic emergency-service calling.
- Recording the driver or vehicle occupants.
- Identifying criminal intent from route deviation.
- Replacing Uber, Lyft, taxi, or emergency-service safety features.
- Continuous remote tracking before the trip is armed or after it ends.
- Supporting every country's emergency number in the first release.
- A full navigation application with turn-by-turn voice directions.
- A production PWA in the first Android implementation phase.

## 5. User Experience

### 5.1 First Launch

The app explains why it needs:

- Precise location.
- Notification permission.
- Foreground-service access.
- Vibration and audio output.
- Optional background location if required by the final Android target behavior.
- Optional SMS permission only if direct-device fallback is enabled.

The app must request permissions contextually rather than requesting all permissions immediately.

### 5.2 Safety Setup

The passenger configures:

- Name and optional profile label.
- At least one trusted emergency contact.
- Preferred message language.
- Country and emergency number.
- Whether trusted contacts receive an early warning, final emergency alert, or both.
- Biometric or Android device-PIN confirmation; RouteGuard never stores the credential.

The app sends a test message only after explicit confirmation.

### 5.3 Route Selection

1. The passenger chooses the current location or another origin.
2. The passenger searches for a destination using Google Places.
3. Google Routes API returns the default route and available alternatives.
4. Each route is displayed as a selectable polyline with distance and estimated duration.
5. The passenger may long-press the map to add intermediate `must-pass` waypoints and recalculate the route.
6. The selected route is highlighted and all alternatives are visually de-emphasized.
7. The passenger confirms the route, emergency number, and trusted contacts.
8. The passenger presses and holds `Begin protected trip`.

The app stores the selected encoded polyline, route metadata, waypoints, destination, and start time locally.

### 5.4 Armed Trip Screen

The armed screen displays:

- Large `Protection active` status.
- Current position and selected route.
- Distance to destination.
- Current GPS accuracy.
- Current speed when available.
- Emergency number and contact count.
- Persistent foreground-service notification.
- `Call now`, `Send alert now`, and hold-to-end controls.

### 5.5 Vehicle Stopped Alert

When the vehicle becomes stationary during an active trip, the app:

- Produces a distinct strong vibration pattern.
- Announces `The vehicle has stopped` once.
- Shows a prominent stopped state.
- Keeps route monitoring armed unless the passenger explicitly ends the trip.

This alert is informational and must not trigger emergency escalation by itself.

### 5.6 Arrival

When the passenger remains within the destination radius and the vehicle is stopped:

- Announce arrival.
- Ask the passenger to end the trip.
- Automatically end only after explicit user confirmation or a configurable safe-arrival timeout with a visible countdown.

## 6. Route-Deviation Detection

### 6.1 Valid Location Reading

A location reading is eligible for route decisions when:

- It is no older than 10 seconds.
- Reported horizontal accuracy is 50 meters or better.
- It is not an obvious impossible jump relative to the previous accepted reading.
- The device's location setting remains enabled.

Unreliable readings do not update the latest trusted location, motion detector, evidence metadata, or route state. If no reliable reading is accepted for 10 seconds, the app vibrates, speaks a degraded-GPS warning, and updates the foreground notification. The warning is emitted once per outage, and a spoken recovery confirmation follows the first reliable reading.

### 6.2 Route Corridor

For every eligible point, calculate the shortest distance from the point to the selected route polyline.

The allowed route corridor is:

`clamp(max(35 metres, locationAccuracy * 1.5), 35 metres, 80 metres)`

The exact constants must remain configurable so field testing can tune them without rewriting the state machine.

### 6.3 Confirming a deviation

The trip enters `Suspected deviation` when an eligible point is outside the corridor.

Confirmation of a corridor departure requires all of the following.

- The trip remains outside the corridor for at least five continuous seconds.
- At least three eligible off-route readings were received.
- No eligible on-route reading reset the timer.

If the location provider cannot deliver three reliable readings in five seconds, confirmation waits rather than treating missing data as proof of deviation. A gap longer than five seconds expires the partial proof; after GPS recovery, the app requires a new five-second window and three fresh eligible off-route readings.

A sustained large separation or a credible outward heading can confirm at the minimum duration. Ambiguous offsets require further observation. A stationary startup fix repeated at a modest offset is insufficient. Reissued identical coordinates without measured movement cannot independently confirm a departure, even for a large offset. After an outage, corroborate a questionable jump before changing the trusted location.

The phone also detects sustained backtracking and persistent parallel travel inside the corridor. Both require multiple moving fixes over longer windows. An isolated side jump followed by an unusually tight cluster within GPS uncertainty temporarily weakens parallel-road evidence while that jump remains in the sample history. Ambiguous overlapping legs must not count as evidence of reverse travel. A different road to the same destination remains a change from the selected plan.

### 6.4 Return to Route

One eligible on-route reading clears an unconfirmed corridor departure.

After the alarm begins, returning to the route does not silently dismiss the alarm. The passenger must acknowledge the event.

## 7. Motion and Stop Detection

The vehicle is considered stopped when either condition remains true for five seconds:

1. Reported speed is below 5 km/h; or
2. Speed is unavailable and accepted displacement is below 10 metres across the same five-second window.

An isolated zero-speed reading is insufficient.

A gap longer than five seconds between reliable low-speed readings resets partial stop confirmation. GPS loss is never treated as proof that the vehicle stopped.

The vehicle is considered moving when reliable speed is at least 5 km/h or accepted displacement demonstrates continued movement.

## 8. Escalation Timeline

The timings below begin after route deviation has already been confirmed.

### Stage A: Immediate Alarm, `T+0`

- Play the bundled safety alarm using the alarm audio stream where permitted.
- Start a repeating strong vibration pattern.
- Announce `Please stop the car. Stop the car.`
- Display a full-screen alarm activity when Android permits it and a high-priority notification otherwise.
- Present `I'm safe`, `Call now`, and `Send alert now` actions.

### Stage B: Continued Movement, `T+10 seconds`

If the vehicle has not been stopped for five continuous seconds:

- Ask the driver to stop now and explain that the emergency dialer will open if movement continues.
- Request an enabled early warning once the trial contact rule is met during Stage B or C.
- Continue alarm and vibration.
- Start a visible and spoken 10-second countdown.

### Stage C: Final Stop Verification, `T+20 to T+25 seconds`

- Continue checking the five-second stopped condition.
- If the vehicle stops, announce `The vehicle has stopped`, keep the alarm screen visible, and require passenger acknowledgement.
- If movement continues through the final five-second verification, proceed to Stage D.

### Stage D: Emergency Escalation, `T+25 seconds`

- Announce `Calling emergency services.`
- Request the emergency alert for opted-in contacts once the trial contact rule is met.
- Include current location, selected destination, deviation point, time, speed, battery level, and a live tracking link when available.
- Open Android's system dialer with `112` or `911` prefilled.
- Keep alarm, vibration, tracking, and contact-location updates active until the passenger ends the trip.

## 9. Emergency Contact Messaging

**Trial behavior.** Require sustained corroboration after a local alarm for both automatic contact messages. If it arrives late, request only the current stage. Keep manual SOS, local alarms and dialer behavior independent. Preserve the original detector measurements and effects for tuning. See the [implementation thresholds](docs/LLD.md).

**Recording consent.** Offer separate, initially off settings for protected journeys and silent tests. Each opt-in covers every subsequent trip started in its mode until disabled. Retain precise trip data privately on the device with explicit labeling, export and deletion controls. Silent recording never dispatches safety effects.

### 9.1 Recommended Delivery Architecture

Use a provider-neutral backend interface with Twilio as the initial implementation.

Android app -> authenticated HTTPS alert request -> Next.js Node API -> PostgreSQL job queue -> Node worker -> SMS provider -> trusted contacts

Provider credentials must never be embedded in the Android application.

### 9.2 Provider Strategy

- Start with Twilio because it has mature APIs, status callbacks, and broad India/US delivery support.
- Keep the SMS adapter interface provider-neutral so AWS End User Messaging, Vonage, Plivo, MSG91, or another compliant provider can replace Twilio.
- Select the production provider after testing delivery time, sender registration requirements, failure reporting, and actual India/US pricing.

### 9.3 Direct-Device SMS Fallback

Android technically supports sending SMS from the passenger's SIM using `SEND_SMS`.

This application may qualify for Google Play's `Physical safety/emergency alerts to send SMS` exception because emergency SMS is core functionality. Approval is not guaranteed and requires a Play Console declaration and review.

If enabled and approved:

- The passenger explicitly grants SMS permission during safety setup.
- The app clearly states that messages may consume the passenger's carrier plan.
- The app asks the passenger to select the sending SIM on dual-SIM devices.
- Direct SMS is attempted when the backend is unreachable.
- Delivery result is shown as `sent`, `failed`, or `unknown`; never assume delivery.

If permission is unavailable, the backend remains the automatic path.

### 9.4 Message Templates

Early warning:

`ROUTEGUARD WARNING: {name}'s vehicle has remained off the selected route and is still moving. Current location: {mapLink}. Trip destination: {destination}. Time: {localTime}.`

Final emergency:

`ROUTEGUARD EMERGENCY: {name}'s vehicle did not stop after an off-route safety alarm. Emergency calling has been opened on their phone. Current location: {mapLink}. Live trip: {trackingLink}. Time: {localTime}.`

Messages must avoid stating that police were called unless the app can verify that an emergency call was actually connected.

## 10. Emergency Calling

- Country suggestion uses network country ISO when available, with locale as fallback.
- The passenger must visibly confirm the emergency number before arming each trip.
- The only initial valid values are `112` and `911`.
- Stage D launches `Intent.ACTION_DIAL` for the selected number.
- The app must not request or claim access to `CALL_PRIVILEGED`.
- `Call now` is available at every stage.

## 11. Android Technical Architecture

### 11.1 Stack

- Kotlin.
- Jetpack Compose and Material 3.
- Maps Compose with Google Maps SDK for Android.
- Google Places SDK for destination search.
- Google Routes API through a backend proxy so unrestricted web-service credentials are not shipped in the APK.
- Fused Location Provider for device location.
- Kotlin coroutines and `StateFlow`.
- Room for route, trip, contact, and event persistence.
- Room for settings, contacts, routes, trips, events, and evidence metadata.
- A small application container for dependency wiring, avoiding a larger dependency-injection runtime.
- A lightweight self-hosted Next.js application using the Node.js runtime for authenticated API routes.
- PostgreSQL for durable records, idempotency, and a lightweight job queue.
- A separate Node.js worker process for SMS delivery so API requests remain fast.
- S3-compatible object storage for encrypted evidence uploads.

### 11.2 Suggested Packages

- `app`: application startup and dependency wiring.
- `ui`: Compose screens and navigation.
- `routing`: route requests, polyline decoding, and route-distance calculations.
- `tracking`: foreground service, location quality, motion detection, and trip restoration.
- `escalation`: deterministic safety state machine and countdowns.
- `alerts`: audio, vibration, text-to-speech, notifications, and dialer intents.
- `contacts`: contact configuration and alert delivery.
- `data`: Room entities, repositories, and local authentication settings.
- `backend`: authenticated API client and provider status models.

### 11.3 Persistent Trip Recovery

- Persist every safety-state transition and latest accepted location.
- The tracking service uses appropriate restart behavior while a trip remains armed.
- If Android restarts the process, restore the active trip, selected route, timers, and persistent notification.
- Never restore directly into a later emergency stage from stale wall-clock time without validating current location and movement.
- Display a clear failure notification if tracking cannot resume.

### 11.4 Security

- Restrict Android Maps keys by package name and signing certificate.
- Keep Routes and SMS secrets only on the backend.
- Authenticate every alert request with a revocable per-installation credential.
- Use per-device, per-IP, and per-trip rate limits to reduce SMS abuse.
- Encrypt sensitive local database fields where practical.
- Never upload continuous trip history unless live sharing or emergency escalation is active and disclosed.

## 12. Data Model

### TrustedContact

- `id`
- `displayName`
- `phoneNumberE164`
- `receivesEarlyWarning`
- `receivesEmergencyAlert`
- `verifiedAt`

### SavedRoute

- `id`
- `origin`
- `destination`
- `waypoints`
- `encodedPolyline`
- `distanceMetres`
- `estimatedDurationSeconds`
- `createdAt`

### ActiveTrip

- `id`
- `routeId`
- `countryCode`
- `emergencyNumber`
- `state`
- `startedAt`
- `deviationStartedAt`
- `alarmStartedAt`
- `latestAcceptedLocation`
- `latestSpeedMetresPerSecond`
- `contactAlertStatus`

### SafetyEvent

- `id`
- `tripId`
- `type`
- `occurredAt`
- `location`
- `accuracyMetres`
- `speedMetresPerSecond`
- `metadata`

## 13. State Machine

States:

- `Idle`
- `Preparing`
- `ArmedOnRoute`
- `SuspectedDeviation`
- `ConfirmedDeviationAlarm`
- `FinalWarning`
- `FinalStopVerification`
- `EmergencyEscalation`
- `StoppedAfterAlarm`
- `Arrived`
- `Ended`
- `TrackingFailure`

All transitions are deterministic and driven by timestamped inputs. UI components must observe state rather than implementing independent timers.

## 14. User Stories and Acceptance Criteria

### US-01: Configure Country

As a passenger, I want the app to suggest my country and emergency number so that escalation uses the correct number.

Acceptance criteria:

- India suggests `112`.
- United States suggests `911`.
- The user can override the suggestion.
- The selected number is shown again before arming.

### US-02: Configure Emergency Contacts

As a passenger, I want to configure trusted contacts so they can receive safety alerts.

Acceptance criteria:

- At least one contact is required for automatic contact alerts.
- Numbers are normalized to E.164 format.
- The user chooses early-warning and final-alert behavior per contact.
- Test messages require explicit confirmation.

### US-03: Select Exact Route

As a passenger, I want to select the expected route so the app does not treat another suggested route as approved.

Acceptance criteria:

- Default and alternative Google routes are individually selectable.
- The selected route is visually distinct.
- Intermediate must-pass waypoints can refine the route.
- The final polyline is stored before the trip starts.

### US-04: Start Protected Trip

As a passenger, I want to arm protection before departure so tracking continues if I lock the phone or sleep.

Acceptance criteria:

- Arming requires valid route, location permission, notifications, emergency number, and battery warning acknowledgement.
- A persistent notification appears.
- Screen lock does not end the trip.
- The app visibly reports when tracking degrades or stops.

### US-05: Confirm Route Deviation

As a passenger, I want GPS noise filtered so the alarm does not fire on one inaccurate reading.

Acceptance criteria:

- One off-route reading cannot trigger the alarm.
- Confirmation requires five continuous seconds and at least three eligible readings.
- An eligible on-route reading resets the suspected timer.
- Missing readings do not count as off-route proof.

### US-06: Wake Passenger and Warn Driver

As a passenger, I want a loud, physical alarm when deviation is confirmed.

Acceptance criteria:

- Alarm audio, strong repeating vibration, and spoken warning begin together.
- The warning remains active while the app is backgrounded or screen-locked, subject to Android limits.
- Immediate safe, manual-alert, and call controls are available.

### US-07: Detect Vehicle Stop

As a passenger, I want a strong stopped notification so I know the driver's response even if I am disoriented.

Acceptance criteria:

- A single zero-speed point does not count as stopped.
- Speed below 5 km/h for five seconds counts as stopped.
- Low displacement can be used when speed is unavailable.
- A distinct vibration and spoken stopped message are produced.

### US-08: Escalate Continued Movement

As a passenger, I want predictable escalation if the vehicle keeps moving.

Acceptance criteria:

- Stage B begins 10 seconds after confirmed deviation if no five-second stop occurred.
- A spoken 10-second warning and countdown occur.
- Stage C verifies stopping for five additional seconds.
- Continued movement enters Stage D.

### US-09: Notify Contacts

As a trusted contact, I want an actionable alert so I can assess and respond quickly.

Acceptance criteria:

- Alert includes passenger name, timestamp, current map location, and destination.
- Final alert includes a live tracking link when internet access is available.
- The app reports provider delivery status without inventing success.
- Duplicate alerts are prevented by a trip-stage idempotency key.

### US-10: Prepare Emergency Call

As a passenger, I want the correct emergency number ready so I can complete the call quickly.

Acceptance criteria:

- The app announces that emergency calling is being opened.
- Android's system dialer opens with the confirmed number.
- The app never claims the call connected without verified evidence.

### US-11: Cancel a False Alarm

As a passenger, I want to stop a false alarm without accidental cancellation.

Acceptance criteria:

- Cancellation requires a deliberate hold plus biometric or Android device-PIN confirmation.
- Manual emergency contact alerts that were already sent cannot be hidden.
- Contacts receive a follow-up safe message only with explicit passenger confirmation.

### US-12: Preserve Privacy

As a passenger, I want my route and location protected because they are highly sensitive.

Acceptance criteria:

- Continuous location remains local during normal trips.
- Backend location sharing begins only for configured live sharing, early warning, or emergency escalation.
- Retention duration is disclosed. Version 1 performs no automatic evidence deletion; the passenger can explicitly delete evidence.
- The user can delete stored routes, trips, and contacts.

## 15. Test Strategy

### 15.1 Unit Tests

- Route-point distance calculations for straight, curved, and multi-segment polylines.
- Accuracy-adjusted corridor boundaries.
- Minimum five seconds and three readings for corridor departures, with longer observation for uncertain offsets.
- Backtracking, planned return legs, sustained parallel movement, stationary drift and recovery from a bad fix.
- Timer reset when an on-route reading arrives.
- Stop detection using speed.
- Stop detection using displacement fallback.
- Exact escalation transitions at 10, 20, and 25 seconds.
- No duplicate contact alerts after service restart.
- India/US emergency-number resolution and manual override.
- Message-template correctness and claims.
- State restoration from every non-terminal state.

### 15.2 Integration Tests

- Room persistence and active-trip recovery.
- Foreground service start and stop behavior.
- Simulated location stream through the real state machine.
- GPS stutter simulations covering stale fixes, poor accuracy, impossible jumps, long outages, recovery, and randomized urban-canyon jitter.
- Confirmed-deviation escalation during GPS loss without assuming that the vehicle stopped.
- Backend route proxy responses and error handling.
- SMS provider success, failure, timeout, and retry handling.
- Direct-device SMS fallback behind a test implementation.
- Text-to-speech, vibration, notification, and dialer commands through injectable gateways.

### 15.3 Android Instrumentation Tests

- Permission onboarding paths.
- Route selection and waypoint editing.
- Begin-trip validation.
- Alarm controls while the app is backgrounded.
- Rotation and process recreation during active trip.
- Locked-screen notification actions where test infrastructure permits.
- Accessibility labels, large text, and high-contrast behavior.

### 15.4 Field and Device Tests

- Urban road with parallel roads close together.
- Highway route with sparse location updates.
- Tunnel or temporary GPS loss.
- Intentional off-route turn followed by return.
- Stop-and-go traffic near the 5 km/h threshold.
- Screen locked for at least 30 minutes.
- Battery saver enabled.
- No mobile data but cellular SMS available.
- Dual-SIM device.
- India and US carrier/device configurations.
- Alarm audibility with common media-volume and Do Not Disturb configurations.

## 16. Definition of Done for Android Version 1

- All acceptance criteria have automated coverage where technically practical.
- Core state-machine unit tests pass.
- A release build succeeds without embedded provider secrets.
- Google Maps route selection works with configured development credentials.
- A simulated route deviation completes the full alarm and contact-alert flow.
- The foreground service survives screen lock during representative device testing.
- Emergency escalation opens the correct system dialer number in India and US configurations.
- SMS delivery failures are visible and retry behavior is bounded.
- Privacy disclosures, permission explanations, and Play Console declarations are prepared.
- At least two physical Android devices from different manufacturers complete field validation before calling the app production-ready.

## 17. Future PWA Companion

The PWA may support:

- Account and trusted-contact setup.
- Route planning and sharing.
- Viewing an active emergency tracking link.
- Foreground-only trip monitoring as a clearly labelled limited mode.

The PWA must not claim reliable locked-screen or background route monitoring because mobile browsers can suspend location updates and application execution.

## 18. Open Implementation Decisions

1. Final application name and package identifier.
2. Twilio versus a cheaper India/US provider after delivery and compliance testing.
3. Whether to submit `SEND_SMS` in a later Play Store release after the backend path is proven.
4. Whether early warning contacts are enabled by default.

## 19. Incident Evidence Capture

Evidence Mode begins only after route deviation has been confirmed for five seconds. It is not active during normal on-route travel.

- Use the rear camera through a camera foreground service started from the already-visible protected-trip flow.
- Keep Android's camera privacy indicator and persistent notification visible.
- Analyze one frame approximately every three seconds using an on-device person detector.
- Do not upload frames when no person is detected.
- When a person is detected above the configured confidence threshold, capture a compressed still, encrypt it locally, and enqueue it for upload.
- Retry queued uploads when connectivity returns.
- During emergency escalation, continue capturing person-positive stills approximately every two seconds, subject to thermal and battery safeguards.
- Do not perform face recognition, identity matching, audio recording, or hidden capture.
- Store uploaded evidence in S3-compatible object storage and provide contacts with a short-lived authenticated gallery link.
- Perform no automatic evidence deletion in Version 1. Provide explicit passenger-controlled deletion and storage-usage warnings.
- Video recording and delayed video upload remain a future phase.

### Evidence User Story

As a passenger, I want incident photos captured and transmitted when a person is visible so trusted contacts have context without requiring a stable video connection.

Acceptance criteria:

- Camera analysis starts only after confirmed deviation.
- A visible system camera indicator and persistent notification remain present.
- Person detection occurs on-device.
- Only person-positive frames are retained or uploaded.
- Offline evidence remains encrypted and queued locally.
- Upload resumes when network connectivity returns.
- No evidence is automatically deleted.
- The passenger can explicitly delete selected evidence.

## 20. External Platform References

- Android foreground-service location requirements: https://developer.android.com/develop/background-work/services/fgs/service-types
- Android privileged calling permission: https://developer.android.com/reference/android/Manifest.permission
- Google Play SMS permission permitted uses and exceptions: https://support.google.com/googleplay/android-developer/answer/10208820
- Google Maps Android setup: https://developers.google.com/maps/documentation/android-sdk/config
- Google Routes alternative routes: https://developers.google.com/maps/documentation/routes/alternative-routes
- Twilio India SMS pricing: https://www.twilio.com/en-us/sms/pricing/in
