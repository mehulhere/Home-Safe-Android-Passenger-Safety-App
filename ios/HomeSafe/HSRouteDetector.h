#ifndef HS_ROUTE_DETECTOR_H
#define HS_ROUTE_DETECTOR_H

#include <stdbool.h>
#include <stddef.h>

typedef struct { double latitude, longitude; } HSPoint;
typedef struct HSRouteDetector HSRouteDetector;

typedef struct {
    bool alarm;       // Latched until destruction, including while stopped.
    bool suspect;
    bool gpsLost;
    bool stopped;     // Pause the alarm while true. Movement resumes its original clock.
    bool accepted;    // True only on an update with a newly trusted fix.
    double distance;  // Metres to route at the last trusted fix, zero before the first.
    double alarmSeconds;
    // Read-only evidence for the optional motion observer, only valid when accepted.
    double lateral, remaining;
    bool ambiguous;
} HSObservation;

// Copies the route. Returns NULL for invalid input or allocation failure.
// Serialize access to each detector. Tick once at arming to start the GPS timer.
HSRouteDetector *HSDetectorCreate(const HSPoint *points, size_t count);
void HSDetectorDestroy(HSRouteDetector *d);

// Times are seconds on one monotonic clock. Accuracy is in metres, speed in m/s,
// course in degrees. Use -1 for missing speed or course. For batched readings,
// pass both timestamps so the alarm starts at receipt rather than measurement.
HSObservation HSDetectorUpdate(HSRouteDetector *d, HSPoint point, double accuracy,
                               double speed, double course, double monotonicSeconds);
HSObservation HSDetectorUpdateReceived(HSRouteDetector *d, HSPoint point, double accuracy,
                                       double speed, double course, double measuredSeconds,
                                       double receivedSeconds);
HSObservation HSDetectorTick(HSRouteDetector *d, double monotonicSeconds);

// On a newly created detector, resume a previously confirmed incident.
void HSDetectorRestoreAlarm(HSRouteDetector *d, double monotonicSeconds,
                            double alarmSeconds, bool stopped);

#endif
