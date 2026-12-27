# Home Safe for iPhone

This native Objective-C and UIKit target records offline drives. It has no protected trips, deviation detector, emergency calls, contact alerts, network client or automatic uploads. It is separate from the Android APK.

## Run from Linux

[isim](https://github.com/kolabs-dev/isim) 0.36.0 provides its own iOS-compatible runtime. Tests use synthetic location and motion data. For a local install, put the extracted release in `~/.local/share/home-safe/ios-test` or set `HOME_SAFE_ISIM`. The script also works with `isim`, Clang, LLD and LLVM tools on PATH. Tested with LLVM 21.1.8 and Python 3.

From the repository root, run the following commands individually.

```sh
# Interactive iPhone simulator
./ios/run-isim.sh

# Build and exercise the app with disposable devices and a moving test route
./ios/run-isim.sh test
```

The interactive device uses a dedicated data directory. Set `ISIM_LOCATION` to a simulated route for a moving drive. The tests set this automatically, grant or deny permission, and check the ZIP against the [existing inspector](../android/simulation/inspect_drives.py). Use Xcode on macOS with the iOS 17 or newer SDK and your own signing team to build for an actual iPhone. The Linux simulator product cannot be installed on a phone. The GitHub Actions workflow builds the device app on macOS when iOS files or the workflow change on `codex/ios`. Only that branch can use the signing environment. The `HOME_SAFE_TESTFLIGHT` setting controls signing verification (`verify`) and upload (`enabled`). Updates to `main` do not trigger a TestFlight upload.

## Record and export

1. Tap **Allow trip recording**, optionally turn on **High fidelity**, then tap **Start drive**. The default is standard GPS. Grant precise location while using the app. The preferences persist. Each drive starts manually.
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
| Magnetic field | 10 Hz requested in µT |
| Heading and pressure | Available compass headings with accuracy in degrees and pressure in hPa |

Actual rates depend on hardware and system scheduling. The extra log is capped at 256 MiB. This target does not record raw GNSS carrier phase, Doppler or navigation messages. The inspector flags missing satellite pairs. The Linux simulator supplies a stationary motion model, so route playback cannot validate real vehicle and passenger movement.
