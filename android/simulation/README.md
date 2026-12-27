# Offline journey replay

This runner executes the Android debug build’s Kotlin route decoder, distance calculation, GPS health monitor and safety state machine. It records requested effects. It never instantiates the Android service, contacts a provider, opens the dialer or uploads evidence. Traffic and GPS traces are synthetic. The results cannot establish a field false-positive rate.

Use JDK 17 and an Android SDK with this checkout’s debug build dependencies available offline. Pass a private input pack and output path outside version control.

```sh
./android/simulation/run.sh "$PACK" "$RESULT" 6
./android/simulation/run.sh "$PACK" "$SENSITIVITY_RESULT" 6 sensitivity
```

## Input and repeats

Use a gzip-compressed big-endian stream. Begin with the four ASCII bytes `HSJ1` and a 32-bit route count. For each route write a two-byte ASCII label length, label, 32-bit repeat count, selected road path, one byte for alternate-path presence and optionally a second path. A path is a 32-bit count followed by that many latitude/longitude pairs in binary64 degrees. Use anonymous route IDs with P for personal, R for regional and two to five decimal digits. Store identifying mappings, coordinates and generated results privately.

Each repeat uses the same seed and underlying traffic across GPS profiles. Expected geometry is encoded to five decimal places and decoded by the app. The moving centerline follows the input by arc length. Traffic varies every 22–67 seconds and includes 8–61 second stops. Fixes arrive every 3–4 seconds when armed and each second otherwise, with a one-second escalation clock. The simulated passenger ends the ordinary trip 30 seconds after arrival. Direction and offset probes end after 75 seconds of changed travel. We simulate no acknowledgement, so an incident can resume escalation after a traffic stop.

| Scenario | Truth and observations |
| --- | --- |
| clear | Follow the selected path, 6–12 m reported horizontal accuracy and 2 s error correlation time. |
| urban | Follow the same path, 15–25 m reported accuracy and 6 s correlation time. |
| outage | As clear, with a 20 s blackout. Each sample has mutually exclusive 1.6% chances of poor quality, a stale timestamp or a large eastward jump. |
| bias4, bias10 | As clear, with a fixed 55 m measurement error added for 4 or 10 seconds, initially normal to the road. |
| alternative | Follow a second road path while retaining the original plan. |
| departure | Turn away perpendicular to the original direction and continue for 75 s. May intersect another planned segment. |
| parallel, reverse | Approximate a 20 m parallel offset, or backtrack on the selected line. |

The regional preset omits bias4, parallel and reverse. Sensitivity mode pairs independent errors, 3 s and 6 s correlation at 15–25 m accuracy. Its urban rows deliberately duplicate the ordinary urban rows. Do not count them twice. The model treats [Android accuracy](https://developer.android.com/reference/android/location/Location#getAccuracy()) as a 68th-percentile radius for isotropic Gaussian error and adds up to 5 m of fixed east-west offset. These choices are stress assumptions, not estimates of traffic, phone quality or local error prevalence.

## Reading the CSV

Count each row with `alarm_ms >= 0` once. Only rows that follow the selected path measure false alarms. An unconfirmed suspicion or GPS outage is a different event. Negative timestamps denote an absent effect. Warning and emergency columns denote software requests only. The injection timestamp identifies the chosen perturbation point, including a reference point for profiles without a perturbation. For the departure and alternative probes, `sustained80_ms` is the start of the first 15-second sequence sampled once per second more than 80 m from all planned segments. The field is unset for the other profiles. Count geometric departures separately from passenger intent.

Inspect both missed departures and false positives before considering any change to alarm policy. Confirm with consented, independently labelled handset traces in an isolated environment before drawing conclusions about real trips.
