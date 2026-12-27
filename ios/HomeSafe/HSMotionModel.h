#ifndef HS_MOTION_MODEL_H
#define HS_MOTION_MODEL_H

#include <stdbool.h>
#include <stddef.h>

typedef struct HSMotionModel HSMotionModel;

// Decodes a complete HSW2 witness.bin. The caller may release the bytes afterwards.
HSMotionModel *HSModelCreate(const void *bytes, size_t length);
void HSModelDestroy(HSMotionModel *model);

typedef struct {
    double time;       // Monotonic measurement time, seconds.
    double lateral;    // Signed displacement from the route, metres.
    double yaw;        // World-up rotation since previous fix, radians CCW, or NAN.
    double speed;      // Metres per second.
    double course;     // Compass degrees [0, 360).
    double accuracy;   // Horizontal accuracy, metres.
    double remaining;  // Metres to route end, or NAN.
} HSMotionFix;

typedef struct {
    bool valid;        // All other fields are meaningful only for a scored window.
    double match;      // Strongest supported course change, radians.
    double margin;     // Mean raw motion margin across nine folds.
    double quiet;      // Strongest unsupported course change, radians.
    bool reject;       // Android's bounded drift review found a definite rejection.
} HSMotionResult;

// Supply the last 21 trusted fixes in time order. Incomplete, irregular or
// insufficiently covered windows abstain. No history is kept by the model.
HSMotionResult HSModelEvaluate(const HSMotionModel *model, const HSMotionFix *samples, size_t count);

#endif
