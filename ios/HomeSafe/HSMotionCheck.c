#include "HSMotionCheck.h"
#include <math.h>
#include <stdlib.h>
#include <string.h>

enum { MotionCapacity = 256, Window = 21 };
static const double rad = 0.017453292519943295;

typedef struct { double t, rate; bool handling; } Motion;

struct HSMotionCheck {
    const HSMotionModel *model;
    Motion motion[MotionCapacity];
    HSVector smoothRate, smoothAcceleration;
    size_t head, size;
    HSMotionFix fixes[Window];
    HSPoint points[Window];
    int n, count, side;
    double since, evidence, consistentUntil;
};

HSMotionCheck *HSCheckCreate(const HSMotionModel *model) {
    if (!model) return NULL;
    HSMotionCheck *c = calloc(1, sizeof(*c));
    if (c) c->model = model;
    return c;
}

void HSCheckDestroy(HSMotionCheck *c) { free(c); }

static double dot(HSVector a, HSVector b) { return a.x*b.x + a.y*b.y + a.z*b.z; }

static HSVector lowPass(HSVector last, HSVector current, double weight) {
    return (HSVector){last.x + weight*(current.x-last.x), last.y + weight*(current.y-last.y),
                      last.z + weight*(current.z-last.z)};
}

void HSCheckMotion(HSMotionCheck *c, double t, HSVector g, HSVector rate, HSVector a) {
    if (!c || !isfinite(t) || t < 0) return;
    if (c->size && t <= c->motion[(c->head + MotionCapacity - 1) % MotionCapacity].t) return;
    double length = sqrt(dot(g,g)), spin = dot(rate,rate), acceleration = dot(a,a);
    if (!(length >= .85 && length <= 1.15) || !isfinite(spin) || !isfinite(acceleration)) {
        c->size = 0;
        return;
    }
    // Gravity points down. Project on world up so the sign is independent of mounting.
    double yaw = -dot(g,rate)/length;
    // A single bump on a mounted phone should not invalidate the next 20 s.
    // Smooth only the handling test (80 ms time constant). Preserve unsmoothed yaw
    // for integration and reject fast axial spins immediately, even if brief.
    double dt = c->size ? t - c->motion[(c->head+MotionCapacity-1)%MotionCapacity].t : 1;
    double weight = dt > .12 ? 1 : -expm1(-dt/.08);
    c->smoothRate = lowPass(c->smoothRate,rate,weight);
    c->smoothAcceleration = lowPass(c->smoothAcceleration,a,weight);
    double vertical = dot(g,c->smoothRate)/length;
    double tilt2 = dot(c->smoothRate,c->smoothRate) - vertical*vertical;
    bool handling = tilt2 > .8*.8 || fabs(yaw) > 1.1 ||
                    dot(c->smoothAcceleration,c->smoothAcceleration) > .65*.65;
    c->motion[c->head] = (Motion){t,yaw,handling};
    c->head = (c->head + 1) % MotionCapacity;
    if (c->size < MotionCapacity) c->size++;
}

// Integrate only data already measured at the fix. Permit one short missing
// boundary interval, never fill a missing interior interval or reuse an old turn.
static double integrate(HSMotionCheck *c, double start, double end, bool *handling) {
    double area = 0;
    Motion previous = {0};
    int samples = 0;
    for (size_t i = 0; i < c->size; i++) {
        Motion m = c->motion[(c->head + MotionCapacity - c->size + i) % MotionCapacity];
        if (m.t < start || m.t > end) continue;
        if (m.handling) { *handling = true; return NAN; }
        if (!samples) {
            if (m.t - start > .1) return NAN;
            area = (m.t-start)*m.rate;
        } else {
            if (m.t - previous.t > .12) return NAN;
            area += .5*(m.rate+previous.rate)*(m.t-previous.t);
        }
        previous = m;
        samples++;
    }
    if (samples < 6 || end-previous.t > .1) return NAN;
    return area + (end-previous.t)*previous.rate;
}

static void reset(HSMotionCheck *c) {
    c->n = c->count = c->side = 0;
    c->evidence = c->consistentUntil = 0;
}

// Like Android's 4/7/10 second displacement check, but these velocities
// come from Core Location too. This cannot independently rule out shared drift.
static bool consistent(const HSMotionCheck *c) {
    int last = c->n-1, end = last-2;
    const HSMotionFix *s = c->fixes;
    if (end < 4 || s[end].lateral*s[last].lateral <= 0 || s[end].accuracy > 10 ||
        s[end].remaining <= 30 || fabs(s[last].time-s[end].time-2) > .75) return false;
    for (int n = 4; n <= 10 && end >= n; n += 3) {
        int start = end-n;
        double rise = fabs(s[end].lateral)-fabs(s[start].lateral);
        if (fabs(s[start].lateral) >= 6 || s[start].accuracy > 10 ||
            rise < fmax(8,1.5*fmax(s[start].accuracy,s[end].accuracy)) ||
            fabs(s[end].time-s[start].time-n) > .75) continue;
        double east = 0, north = 0;
        bool ok = true;
        for (int i=start+1; i<=end; i++) {
            HSMotionFix a=s[i-1], b=s[i];
            double dt = b.time-a.time;
            if (dt > 1.5 || a.speed < 1.4 || b.speed < 1.4 || !isfinite(b.yaw)) { ok=false; break; }
            east += .5*dt*(a.speed*sin(rad*a.course)+b.speed*sin(rad*b.course));
            north += .5*dt*(a.speed*cos(rad*a.course)+b.speed*cos(rad*b.course));
        }
        HSPoint a=c->points[start], b=c->points[end];
        double x = remainder(b.longitude-a.longitude,360)*rad*6371000*cos(rad*(a.latitude+b.latitude)*.5);
        double y = (b.latitude-a.latitude)*rad*6371000;
        if (ok && hypot(east-x,north-y) < fmin(2.5,.2*rise)) return true;
    }
    return false;
}

HSMotionReading HSCheckLocation(HSMotionCheck *c, HSObservation gps, HSPoint point,
                                double t, double received, double accuracy, double speed,
                                double speedAccuracy, double course, double courseAccuracy) {
    HSMotionReading out = {.yaw=NAN};
    if (!c) return out;
    if (!gps.accepted || gps.gpsLost || gps.ambiguous || !(gps.remaining > 15) ||
        !isfinite(gps.lateral) || !isfinite(t) || t < 0 || !isfinite(received) ||
        received < t || received-t > 3 || !(accuracy > 0 && accuracy <= 25) ||
        !(speed >= 1.4 && speed <= 100) || !(speedAccuracy >= 0 && speedAccuracy <= 2) ||
        !(course >= 0 && course < 360) || !(courseAccuracy >= 0 && courseAccuracy <= 20) ||
        !(fabs(point.latitude) <= 90 && fabs(point.longitude) <= 180)) {
        reset(c);
        return out;
    }
    if (c->n) {
        double prev = c->fixes[c->n-1].time;
        if (t-prev >= .6 && t-prev <= 1.4)
            out.yaw = integrate(c,prev,t,&out.handling);
        out.covered = isfinite(out.yaw);
        if (!out.covered) reset(c);
    }
    if (c->n == Window) {
        memmove(c->fixes,c->fixes+1,(Window-1)*sizeof(*c->fixes));
        memmove(c->points,c->points+1,(Window-1)*sizeof(*c->points));
        c->n--;
    }
    c->points[c->n] = point;
    c->fixes[c->n++] = (HSMotionFix){.time=t,.lateral=gps.lateral,.yaw=out.yaw,.speed=speed,
                                    .course=course,.accuracy=accuracy,.remaining=gps.remaining};
    double d = fabs(gps.lateral);
    int side = gps.lateral > 0 ? 1 : -1;
    if (accuracy <= 20 && d >= fmax(8,1.15*accuracy)) {
        if (!c->count || side != c->side) {
            c->since=t; c->side=side; c->count=0; c->evidence=0; c->consistentUntil=0;
        }
        if (c->count < Window) c->count++;
        c->evidence = fmin(25,.94*c->evidence+fmin(2.5,d/fmax(6,accuracy)-.35));
        out.supported = t-c->since >= 10 && c->count >= 4 && c->evidence >= 8 && d >= fmax(12,1.6*accuracy);
        if (consistent(c)) c->consistentUntil=t+15;
        out.consistent = c->consistentUntil > 0 && t <= c->consistentUntil;
    } else {
        c->count=0;
        c->consistentUntil=0;
    }
    if (c->n == Window) out.model = HSModelEvaluate(c->model,c->fixes,Window);
    out.confirmed = out.covered && out.supported && out.consistent && out.model.valid &&
                    !out.model.reject && out.model.match > .12 && out.model.margin >= 3;
    return out;
}
