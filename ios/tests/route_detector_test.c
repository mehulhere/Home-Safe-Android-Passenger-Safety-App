// From ios/: cc -std=c11 HomeSafe/HSRouteDetector.c tests/route_detector_test.c -lm -o /tmp/hs-test && /tmp/hs-test
#include "../HomeSafe/HSRouteDetector.h"
#include <assert.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>

static HSPoint point(double east, double north) {
    const double scale = 6371000 * 0.017453292519943295;
    return (HSPoint){north / scale, east / scale};
}

static HSRouteDetector *line(void) {
    HSPoint route[] = {point(0, 0), point(2000, 0)};
    HSRouteDetector *d = HSDetectorCreate(route, 2);
    assert(d);
    return d;
}

static HSObservation fix(HSRouteDetector *d, double t, double x, double y, double accuracy, double speed) {
    return HSDetectorUpdate(d, point(x, y), accuracy, speed, -1, t);
}

static void geometry(void) {
    HSPoint p = {0, 0}, bad = {91, 0};
    assert(!HSDetectorCreate(NULL, 1) && !HSDetectorCreate(&bad, 1));
    assert(!HSDetectorCreate(&p, 0) && !HSDetectorCreate(&p, SIZE_MAX));
    HSRouteDetector *d = HSDetectorCreate(&p, 1);
    assert(fabs(fix(d, 0, 30, 40, 8, -1).distance - 50) < 0.01);
    HSDetectorDestroy(d);
    HSPoint crossing[] = {{0, 179.9}, {0, 179.9}, {0, -179.9}};
    d = HSDetectorCreate(crossing, 3);
    HSObservation o = HSDetectorUpdate(d, (HSPoint){0, 180}, 5, 8, 90, 0);
    assert(o.accepted && o.distance < 0.01 && !o.suspect);
    HSDetectorDestroy(d);
}

static void healthAndRecovery(void) {
    HSRouteDetector *d = line();
    assert(!HSDetectorTick(d, 0).gpsLost);
    assert(!fix(d, 1, 100, 0, 51, 8).accepted);
    assert(!fix(d, 2, 100, 0, -1, 8).accepted);
    assert(!fix(d, 3, NAN, 0, 8, 8).accepted);
    assert(!fix(d, 4, 100, 0, 8, INFINITY).accepted);
    assert(!fix(d, 5, 100, 0, 8, -2).accepted);
    assert(!HSDetectorTick(d, 9.999).gpsLost);
    assert(HSDetectorTick(d, 10).gpsLost);
    assert(!HSDetectorUpdateReceived(d, point(100, 0), 5, 8, 0, 0, 10.1).accepted);
    assert(!HSDetectorUpdateReceived(d, point(100, 0), 5, 8, 0, 12, 11).accepted);
    HSObservation o = fix(d, 12, 100, 0, 50, 8);
    assert(o.accepted && !o.gpsLost && !o.alarm);
    assert(!fix(d, 12, 110, 100, 8, 8).accepted);
    assert(!fix(d, 13, 100, 110, 8, 8).accepted);
    assert(HSDetectorTick(d, 22).gpsLost);
    o = fix(d, 23, 100, 500, 8, 8);
    assert(!o.accepted && o.gpsLost && !o.suspect && o.distance < 0.01);
    o = fix(d, 24, 108, 500, 8, 8);
    assert(o.accepted && !o.gpsLost && o.suspect && !o.alarm);
    assert(!fix(d, 27, 132, 500, 8, 8).alarm);
    assert(fix(d, 29, 148, 500, 8, 8).alarm);
    HSDetectorDestroy(d);
}

static void corridorAndContinuity(void) {
    HSRouteDetector *d = line();
    assert(!fix(d, 0, 100, 34.99, 5, 8).suspect);
    assert(fix(d, 1, 100, 35.01, 5, 8).suspect);
    assert(!fix(d, 2, 100, 59, 40, 8).suspect);
    assert(fix(d, 3, 100, 61, 40, 8).suspect);
    assert(!fix(d, 4, 100, 0, 5, 8).suspect);
    assert(!fix(d, 6, 100, 100, 5, 8).alarm);
    assert(!fix(d, 11, 100, 100, 5, 8).alarm); // Two readings.
    assert(!fix(d, 16.1, 100, 100, 5, 8).alarm); // Gap resets partial evidence.
    assert(!fix(d, 19, 100, 100, 5, 8).alarm);
    assert(fix(d, 22, 100, 100, 5, 8).alarm);
    HSDetectorDestroy(d);
    for (int i = 0; i < 2; i++) {
        d = line();
        int end = i ? 20 : 12;
        for (int t = 0; t <= end; t++)
            assert(fix(d, t, 100+8*t, 45, i ? 16 : 8, 8).alarm == (t == end));
        HSDetectorDestroy(d);
        d = line();
        for (int t = 0; t < 30; t++) assert(!fix(d, t, 100, 110, 8, i ? -1 : 0).alarm);
        HSDetectorDestroy(d);
    }
    d = line();
    assert(!fix(d, 0, 100, 40, 5, 8).alarm);
    assert(!fix(d, 2, 100, 55, 5, 8).alarm);
    assert(fix(d, 5, 100, 65, 5, 8).alarm);
    HSDetectorDestroy(d);
}

static void speedDisagreement(void) {
    for (int scenario = 0; scenario < 3; scenario++) {
        HSRouteDetector *d = line();
        // Positions advance 34 m while the reported speed supports only 24 m.
        for (int i = 0; i <= 6; i++) assert(!fix(d, 3*i, 34*i, 0, 15, 8).alarm);
        int start = scenario == 1 ? 30 : 21;
        double speed = scenario == 2 ? 8 : 2;
        HSObservation o = {0};
        for (int i = 0; i <= 5; i++) o = fix(d, start+i, 204, 45+10*i, 15, speed);
        // A gap clears the earlier conflict. Enough measured travel also overrides it.
        assert(o.alarm == (scenario != 0));
        for (int i = 6; i <= 20; i++) o = fix(d, start+i, 204+8*(i-5), 95, 15, 8);
        assert(o.alarm);
        HSDetectorDestroy(d);
    }
}

static void alarmAndStop(void) {
    HSRouteDetector *d = line();
    for (int t = 0; t <= 5; t++) {
        HSObservation o = HSDetectorUpdateReceived(d, point(100, 100), 5, 8, 90, t, t+8);
        assert(o.accepted && o.alarm == (t == 5) && o.alarmSeconds == 0);
    }
    assert(!HSDetectorUpdateReceived(d, point(100, 100), 5, 0, 90, 10, 13).stopped);
    assert(!fix(d, 15, 100, 0, 5, 0).stopped);
    assert(!fix(d, 21, 100, 0, 5, 0).stopped);
    HSObservation o = fix(d, 26, 100, 0, 5, 0);
    assert(o.alarm && o.stopped && o.alarmSeconds == 13);
    o = fix(d, 27, 100, 0, 5, 5.0/3.6);
    assert(o.alarm && !o.stopped && o.alarmSeconds == 14);
    o = HSDetectorTick(d, 38);
    assert(o.gpsLost && o.alarm && !o.stopped && o.alarmSeconds == 25);
    assert(!fix(d, 39, 100, 0, 5, 0).stopped);
    assert(!fix(d, 44, 100, 0, 5, 0).stopped);
    HSDetectorDestroy(d);

    d = line();
    HSDetectorRestoreAlarm(d, 10, 1, false);
    assert(!fix(d, 11, 100, 0, 5, -1).stopped);
    assert(!fix(d, 14, 106, 0, 5, -1).stopped);
    assert(!fix(d, 16, 112, 0, 5, -1).stopped);
    assert(!fix(d, 17, 112, 0, 5, -1).stopped);
    assert(fix(d, 22, 116, 0, 5, -1).stopped);
    assert(!fix(d, 23, 123, 0, 5, -1).stopped);
    HSDetectorDestroy(d);

    d = line();
    HSDetectorRestoreAlarm(d, 10, 31, true);
    assert(!HSDetectorUpdateReceived(d, point(100, 0), 5, 8, 90, 9, 11).accepted);
    assert(fix(d, 12, 100, 0, 5, -1).stopped);
    o = fix(d, 13, 111, 0, 5, -1);
    assert(o.alarm && !o.stopped && o.alarmSeconds == 34);
    HSDetectorDestroy(d);
}

static void progress(void) {
    HSRouteDetector *d = line();
    for (int i = 0; i <= 12; i++)
        assert(fix(d, i, 1500 - 8*i, 0, 8, -1).alarm == (i == 12));
    HSDetectorDestroy(d);
    HSPoint loop[] = {point(0, 0), point(600, 0), point(600, 6), point(0, 6)};
    d = HSDetectorCreate(loop, 4);
    for (int i = 0; i <= 20; i++) assert(!fix(d, 3*i, 600-30*i, 2, 8, 10).alarm);
    HSDetectorDestroy(d);

    for (int side = -1; side <= 1; side += 2) {
        d = line();
        for (int i = 0; i <= 13; i++) {
            // Dense callbacks just before the grid change only the primary history.
            if (i) assert(!fix(d, 3*i - 0.4, 100+24*i - 3.2, 0, 4, 8).alarm);
            assert(fix(d, 3*i, 100+24*i, side*20, 4, 8).alarm == (i == 13));
        }
        HSDetectorDestroy(d);
        for (int mode = 0; mode < 3; mode++) {
            d = line();
            HSObservation o = {0};
            for (int i = 0; i < 30; i++) {
                double offset = i < 10 ? 0 : mode == 1 ? 22 : fmin(22, (i-9)*4.5);
                o = fix(d, 3.5*i, 28*i, side*offset, 16, mode == 2 ? -1 : 8);
            }
            assert(o.alarm == (mode == 0));
            HSDetectorDestroy(d);
        }
    }
}

int main(void) {
    geometry();
    healthAndRecovery();
    corridorAndContinuity();
    speedDisagreement();
    alarmAndStop();
    progress();
    puts("Home Safe GPS detector tests passed");
    return 0;
}
