# Home Safe for iPhone

The iOS 17+ app uses UIKit. Choose **Passenger safety** or **Drive recorder** at launch. The same TestFlight bundle updates the existing recorder and retains its local library. Use **Change mode** while idle.

## Passenger safety

1. Search for a destination in Delhi NCR. Selecting a result requests precise location and calculates driving routes on the [same server as Android](https://api.mehulpahuja.dev/api/v1/health). Check the destination and route outline. Data © [OpenStreetMap contributors](https://www.openstreetmap.org/copyright). Times are estimates. A road near a campus may not be its entrance.
2. Optionally enable **Record protected trips** and **High fidelity**. These choices persist separately from recorder preferences. **Stop recording only** leaves monitoring running. Review completed recordings in **Drive recorder → Saved drives**.
3. Choose **Begin protected trip** with a device passcode and notification alerts and sound enabled. A sustained deviation triggers local notifications, vibration and spoken warnings. GPS loss pauses route checks and preserves an existing alarm. Stopping can quiet an alarm without ending the trip. **Call 112** requires confirmation and never dials automatically. Ending a protected trip uses Face ID, Touch ID or the device passcode.

**No SMS, contact updates or photo sharing.** Do not rely on the app as your only safety measure. TestFlight behavior depends on the phone, volume, Focus and background scheduling. An interrupted trip reopens on launch. Monitoring does not run while the process is terminated. Recording interrupted by termination stays marked incomplete.

Planning uses HTTPS for registration, search and routes. The server retains a random installation identifier and token hash. The credential stays in the device Keychain. Search text and route endpoints are processed for the request. Monitoring and recordings never stream to the server. The app keeps an active route in backup-excluded Application Support for recovery and removes it after authenticated stop.

[HSRouteDetector](HomeSafe/HSRouteDetector.c) implements GPS corridor, progressive departure, reverse and parallel travel, sparse sampling, stop checks and GPS gaps. Only this GPS path controls alarms. Android simulation metrics do not establish iPhone accuracy.

### Motion check

On protected trips, [the observer](HomeSafe/HSMotionCheck.c) compares changes in travel direction with rotation about gravity. Rapid phone handling, poor location quality and gaps interrupt the comparison. The [Android motion model](HomeSafe/HSMotionModel.c) needs 21 regular fixes with motion coverage. “Motion supports a possible detour” means rotation, the model, sustained lateral movement and integrated speed and course agreed. A missing confirmation gives no assurance the route is safe. This check never triggers or cancels an alarm.

Core Location does not supply Android’s raw satellite measurements. Its speed, course and coordinates may drift together. Compass heading can follow the passenger’s hand and pressure can change for reasons unrelated to driving. Both remain optional recording channels.

The observer runs in memory without saving motion unless **Record protected trips** and **High fidelity** are both on. Stopping the recording leaves the observer running. Drive recorder mode has no planned route and performs no detour checks.

## Run from Linux

[isim](https://github.com/kolabs-dev/isim) 0.36.0 provides its own iOS-compatible runtime. Tests use synthetic location and motion data. For a local install, put the extracted release in `~/.local/share/home-safe/ios-test` or set `HOME_SAFE_ISIM`. The script also works with `isim`, Clang, LLD and LLVM tools on PATH. Tested with LLVM 21.1.8 and Python 3.

From the repository root, run the following commands individually.

```sh
# Interactive iPhone simulator
./ios/run-isim.sh

# Build and exercise the app with disposable devices and a moving test route
./ios/run-isim.sh test
```

For standalone detector tests, run `cc -std=c11 ios/HomeSafe/HSRouteDetector.c ios/tests/route_detector_test.c -lm -o /tmp/hs-detector && /tmp/hs-detector`.

The interactive device uses a dedicated data directory. Set `ISIM_LOCATION` to a simulated route for a moving drive. The tests set this automatically, grant or deny permission, and check the ZIP against the [existing inspector](../android/simulation/inspect_drives.py). Use Xcode on macOS with the iOS 17 or newer SDK and your own signing team to build for an actual iPhone. The Linux simulator product cannot be installed on a phone. The GitHub Actions workflow builds the device app on macOS when iOS files or the workflow change on `codex/ios`. Only that branch can use the signing environment. The `HOME_SAFE_TESTFLIGHT` setting controls signing verification (`verify`) and upload (`enabled`). Updates to `main` do not trigger a TestFlight upload.

## Record and export

1. Select **Drive recorder**. Tap **Allow trip recording**, optionally turn on **High fidelity**, then tap **Start drive**. The default is standard GPS. Grant precise location while using the app. The preferences persist. Each drive starts manually.
2. As a passenger, mark events such as moving the phone, taking a turn, or leaving and rejoining the route. Turning off the **High fidelity** switch stops the extra streams immediately. Location continues until you stop, permission is lost, space runs low or the eight-hour limit is reached.
3. **Stop and save**, select the phone placement, and label the actual route. Choose **Use as reference** on a completed drive with at least two fixes labeled **Followed route**. A repeat links to its reference for later analysis.
4. In **Saved drives**, choose **Export recordings**. Choose a private destination in Files. The ZIP contains precise locations and times, is unencrypted, and must be under 4 GiB. Deleting local recordings leaves exports intact. Delete linked repeats before their reference.
5. Check the ZIP locally with `python3 android/simulation/inspect_drives.py /path/to/home-safe-trips.zip`. Exclude simulated, interrupted, incomplete or mislabeled drives from training.

Start the drive while Home Safe is open. Core Location background updates are enabled and automatic pausing is off. Switching apps or locking the phone leaves the location and optional motion subscriptions running. iOS controls actual delivery and may suspend the app. Force-quitting ends recording. Check the exported timestamps and gaps before relying on coverage from a particular phone.

The setup illustration is a sample route. During a drive, the north-up trace shows up to 512 recent recorded fixes without loading street tiles. It leaves breaks across GPS gaps longer than eight seconds. The archive keeps the full drive.

## Data contract

Recordings live in backup-excluded Application Support storage. A checkpoint marks a drive interrupted until an explicit stop completes. The last checkpoint can predate the final rows after unexpected termination. Silent auto-resume is disabled.

Each ZIP directory has a drive ID, `meta.json`, `fixes.ndjson`, `markers.ndjson` and, for high fidelity, `sensors.ndjson`. iOS exports use `platform=iOS` and trip-relative monotonic nanoseconds with a zero origin. Each GPS fix also includes its original wall-clock timestamp. Core Location chooses the update cadence. Its measurement times are mapped onto the motion clock using the measured age at callback. Simulator archives always mark the device and the fixes as simulated.

| Stream | Request and units |
| --- | --- |
| Location | Best navigation accuracy, no distance filter. Coordinates, accuracy, speed, course and altitude when available |
| Accelerometer and gyroscope | 50 Hz requested. Acceleration converted to m/s² with gravity sign aligned to Android, rotation rate in rad/s |
| Gravity and rotation | 25 Hz requested. Gravity in m/s² and Core Motion quaternion x, y, z, w in its native reference frame |
| Protected high fidelity only | `deviceMotion` contains calibrated angular rate (x, y, z in rad/s) and user acceleration (x, y, z in g) at the same time as gravity. `motionReview` records the advisory outcome for each accepted fix. |
| Magnetic field | 10 Hz requested in µT |
| Heading and pressure | Available compass headings with accuracy in degrees and pressure in hPa |

The `motionReview` values are interval covered, handling flag, sustained offset, displacement agreement, valid model, turn agreement, raw model margin, unmatched turn, drift rejection, advisory confirmation, interval yaw in radians, signed lateral metres, remaining metres and projection ambiguity. Ignore yaw without coverage and model fields without a valid score. The margin is uncalibrated. A zero placeholder for an unavailable measurement is not evidence.

Actual rates depend on hardware and system scheduling. The extra log is capped at 256 MiB. This target does not record raw GNSS carrier phase, Doppler or navigation messages. The inspector flags missing satellite pairs. The Linux simulator supplies a stationary motion model, so route playback cannot validate real vehicle and passenger movement.
