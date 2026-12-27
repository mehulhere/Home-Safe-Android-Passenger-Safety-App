#ifndef HS_MOTION_CHECK_H
#define HS_MOTION_CHECK_H
#include "HSRouteDetector.h"
#include "HSMotionModel.h"

// The observer has no reference to a detector, alarm controller or recording.
typedef struct HSMotionCheck HSMotionCheck;
typedef struct { double x, y, z; } HSVector;
typedef struct {
    bool covered, handling, supported, consistent, confirmed;
    double yaw;
    HSMotionResult model;
} HSMotionReading;
HSMotionCheck *HSCheckCreate(const HSMotionModel *model);
void HSCheckDestroy(HSMotionCheck *check);
// Serialize calls. Use seconds since boot, gravity and user acceleration in g,
// rotation rate in rad/s, and the same device axes for all three vectors.
void HSCheckMotion(HSMotionCheck *check, double time, HSVector gravity, HSVector rate, HSVector acceleration);
HSMotionReading HSCheckLocation(HSMotionCheck *check, HSObservation gps, HSPoint point,
                                double time, double received, double accuracy, double speed,
                                double speedAccuracy, double course, double courseAccuracy);
#endif
