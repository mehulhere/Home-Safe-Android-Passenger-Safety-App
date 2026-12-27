#include "HSRouteDetector.h"
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

// GPS-only counterpart of Android RouteGeometry, RouteProgress and SafetyStateMachine.
static const double Radians = 0.017453292519943295;
static const double Earth = 6371000;
static const double StopSpeed = 5.0 / 3.6;
static const double MaxGap = 5;
enum { Window = 14, LeadIn = 7, Capacity = Window + LeadIn, SideReadings = 11 };

typedef struct {
    HSPoint point;
    double accuracy, speed, time;
} Fix;

typedef struct {
    double distance, along, lateral;
    bool ambiguous;
} Projection;

typedef struct {
    HSPoint point;
    double cumulative;
    double distance, along; // Per-segment scratch for the ambiguity check.
} Vertex;

typedef struct {
    Fix fix;
    Projection projection;
} Sample;

typedef struct {
    Sample samples[Capacity];
    int count;
    bool wasStopped, biased;
    double stoppedLateral, bias;
} Progress;

typedef struct {
    Progress progress;
    bool hasLast, hasCandidate;
    Fix last, candidate, firstOutside;
    unsigned outside;
    double lastDistance, firstDistance, excess, travelSinceExit;
    bool inconsistentApproach, stationaryStart, abruptOffset, positionChanged;
} History;

struct HSRouteDetector {
    History live, sparse;
    double nextSparse;
    bool started, gpsLost, alarm, stopped, hasAnchor, emergency;
    double now, lastReceipt, alarmStart, stopStart, restoredAt;
    HSPoint anchor;
    size_t count;
    Vertex route[];
};

static bool valid(HSPoint p) {
    return fabs(p.latitude) <= 90 && fabs(p.longitude) <= 180;
}

static double metres(HSPoint a, HSPoint b) {
    double x = sin((b.longitude - a.longitude) * Radians / 2);
    double y = sin((b.latitude - a.latitude) * Radians / 2);
    double h = y*y + cos(a.latitude * Radians) * cos(b.latitude * Radians) * x*x;
    h = fmin(1, fmax(0, h));
    return 2 * Earth * atan2(sqrt(h), sqrt(1 - h));
}

static double wrap(double degrees) {
    return fmod(degrees + 540, 360) - 180;
}

static Projection nearest(HSRouteDetector *d, Fix fix) {
    HSPoint p = fix.point;
    if (d->count == 1) return (Projection){.distance = metres(p, d->route[0].point)};
    Projection best = {.distance = INFINITY};
    for (size_t i = 1; i < d->count; i++) {
        Vertex *v = &d->route[i];
        HSPoint a = d->route[i-1].point, b = v->point;
        double scale = Earth * Radians * cos((a.latitude + b.latitude + p.latitude) * Radians / 3);
        double dx = wrap(b.longitude - a.longitude);
        double x = dx * scale, y = (b.latitude - a.latitude) * Radians * Earth;
        double px = (dx/2 + wrap(p.longitude - a.longitude - dx/2)) * scale;
        double py = (p.latitude - a.latitude) * Radians * Earth;
        double squared = x*x + y*y, fraction = 0, lateral = 0;
        if (squared > 0) {
            fraction = fmin(1, fmax(0, (x*px + y*py) / squared));
            px -= fraction * x;
            py -= fraction * y;
            v->distance = sqrt(px*px + py*py);
            lateral = (x*py - y*px) / sqrt(squared);
        } else {
            v->distance = metres(p, a);
        }
        double start = d->route[i-1].cumulative;
        v->along = start + fraction * (v->cumulative - start);
        if (v->distance < best.distance)
            best = (Projection){v->distance, v->along, lateral, false};
    }
    double limit = best.distance + fmax(12, 2 * fix.accuracy);
    for (size_t i = 1; i < d->count; i++) {
        if (d->route[i].distance <= limit && fabs(d->route[i].along - best.along) > 60) {
            best.ambiguous = true;
            break;
        }
    }
    return best;
}

HSRouteDetector *HSDetectorCreate(const HSPoint *points, size_t count) {
    if (!points || !count || count > (SIZE_MAX - sizeof(HSRouteDetector)) / sizeof(Vertex))
        return NULL;
    HSRouteDetector *d = calloc(1, sizeof(*d) + count * sizeof(Vertex));
    if (!d) return NULL;
    d->count = count;
    for (size_t i = 0; i < count; i++) {
        if (!valid(points[i])) {
            free(d);
            return NULL;
        }
        d->route[i].point = points[i];
        if (i) d->route[i].cumulative = d->route[i-1].cumulative + metres(points[i-1], points[i]);
    }
    return d;
}

void HSDetectorDestroy(HSRouteDetector *d) {
    free(d);
}

static bool backtracking(const Sample *s, int n) {
    double retreat = 0, worst = s[n-1].fix.accuracy;
    int steps = 0;
    for (int i = n-1; i > 0; i--) {
        if (s[i].projection.ambiguous || s[i-1].projection.ambiguous) return false;
        worst = fmax(worst, s[i-1].fix.accuracy);
        double step = s[i-1].projection.along - s[i].projection.along;
        if (step < -fmax(12, worst)) return false;
        if (step > 3) steps++;
        retreat += fmin(30, step);
        bool noisy = worst > 13;
        if (steps >= (noisy ? 6 : 4) && s[n-1].fix.time - s[i-1].fix.time >= (noisy ? 20 : 12)
            && retreat >= fmax(90, worst * 7)) return true;
    }
    return false;
}

static bool consistentProgress(const Sample *s, int first, int last) {
    int checks = 0;
    double error = 0, drift = 0;
    for (int i = first+1; i <= last; i++) {
        const Sample *a = &s[i-1], *b = &s[i];
        double dt = b->fix.time - a->fix.time;
        if (fabs(b->projection.lateral - a->projection.lateral) > fmin(12, 3.5 * dt)) return false;
        if (a->fix.speed < 0 || b->fix.speed < 0) continue;
        double residual = b->projection.along - a->projection.along
                          - (a->fix.speed + b->fix.speed) * 0.5 * dt;
        double mismatch = fabs(residual) / dt;
        if (mismatch > 2) return false;
        checks++;
        drift += residual;
        error += mismatch;
    }
    return checks * 3 >= 2 * (last - first) && error <= 0.5 * checks && fabs(drift) <= 3;
}

// Noisier parallel travel needs a measured transition between stable positions,
// with speed corroborating progress independently in all three phases.
static bool sustainedSideChange(const Sample *s, int n, int side) {
    const int baseline = 5, start = n - SideReadings;
    if (n < Capacity || s[n-1].projection.along - s[start].projection.along < 120) return false;
    double before = 0, after = 0, radius = 0;
    for (int i = 0; i < n; i++) {
        if (s[i].projection.ambiguous || s[i].fix.accuracy > 20) return false;
        double offset = side * s[i].projection.lateral;
        if (i < baseline) before += offset;
        if (i >= start) {
            if (offset < 8) return false;
            after += fmin(24, offset);
            radius += s[i].fix.accuracy;
        }
    }
    before /= baseline;
    after /= SideReadings;
    radius /= SideReadings;
    double delta = after - before;
    if (fabs(before) > 6 || after < fmax(15, radius + 3) || delta < fmax(15, radius)) return false;
    bool transition = false;
    for (int i = 0; i < n; i++) {
        double offset = side * s[i].projection.lateral;
        if (i >= baseline && i < start) {
            if (offset - before >= delta * 0.25 && offset - before <= delta * 0.75) transition = true;
        } else if (fabs(offset - (i < baseline ? before : after)) > 6) {
            return false;
        }
    }
    return transition && consistentProgress(s, 0, baseline-1)
           && consistentProgress(s, baseline-1, start) && consistentProgress(s, start, n-1);
}

static bool sidewaysBias(const Sample *s, int n, int side) {
    double latest = side * s[n-1].projection.lateral;
    for (int i = n-1; i > 0; i--) {
        double offset = side * s[i].projection.lateral, radius = s[i].fix.accuracy;
        if (fabs(offset - latest) > fmin(3, radius/3) || offset > 2.25 * radius) return false;
        double prior = side * s[i-1].projection.lateral;
        if (fabs(prior) <= 6)
            return n-i >= SideReadings && offset - prior > fmax(12, 3.5 * (s[i].fix.time - s[i-1].fix.time));
    }
    return false;
}

static bool parallelTravel(Progress *p) {
    const Sample *s = p->samples;
    int n = p->count, start = n - Window;
    if (n < Window || (p->biased && n < Capacity)) return false;
    p->biased = false;
    Projection last = s[n-1].projection;
    if (fabs(last.lateral) < 8 || last.along - s[start].projection.along < 120
        || last.along - s[n-5].projection.along < 30) return false;
    int side = last.lateral > 0 ? 1 : -1, same = 0;
    double offset = 0, accuracy = 0;
    for (int i = start; i < n; i++) {
        if (s[i].fix.accuracy > 13) return sustainedSideChange(s, n, side);
        double lateral = side * s[i].projection.lateral;
        if (lateral >= 8) same++;
        offset += fmax(-24, fmin(24, lateral));
        accuracy += s[i].fix.accuracy;
    }
    if (same < SideReadings || sidewaysBias(s, n, side)) return false;
    double mean = offset / Window;
    if (mean >= 17) return true;
    if (start < LeadIn || mean < fmax(13.5, accuracy / Window + 3)) return false;
    double prior = 0;
    for (int i = 0; i < start; i++) {
        if (s[i].fix.accuracy > 13) return false;
        prior += side * s[i].projection.lateral;
    }
    return mean - prior / start >= 13;
}

static bool observeProgress(Progress *p, Fix f, Projection proj, bool gap) {
    if (gap) *p = (Progress){0};
    bool stopped = f.speed >= 0 && f.speed < StopSpeed;
    bool poor = f.accuracy > 30 || proj.distance > 40;
    if (proj.ambiguous || poor || fabs(proj.lateral) > 2.25 * f.accuracy) {
        p->biased = false;
    } else {
        if (stopped && p->wasStopped && fabs(p->stoppedLateral) <= 6
            && fabs(proj.lateral - p->stoppedLateral) > 12) {
            p->biased = true;
            p->bias = proj.lateral;
        }
        if (fabs(proj.lateral - p->bias) > 3) p->biased = false;
    }
    p->wasStopped = stopped && !proj.ambiguous && f.accuracy <= 30;
    p->stoppedLateral = proj.lateral;
    if (poor || stopped) {
        p->count = 0;
        return false;
    }
    if (p->count) {
        Sample prev = p->samples[p->count-1];
        if (f.time - prev.fix.time < 2.5) return false;
        if (fabs(proj.along - prev.projection.along) > 2 * metres(prev.fix.point, f.point) + 30)
            p->count = 0;
    }
    if (p->count == Capacity) {
        memmove(p->samples, p->samples+1, (Capacity-1) * sizeof(Sample));
        p->count--;
    }
    p->samples[p->count++] = (Sample){f, proj};
    return backtracking(p->samples, p->count) || parallelTravel(p);
}

static double corridor(double accuracy) {
    return fmin(80, fmax(35, 1.5 * accuracy));
}

// Keep an uncorroborated recovery fix separate from the trusted jump anchor.
static bool plausible(History *h, Fix f, bool offRoute) {
    if (!h->hasLast) return true;
    Fix last = h->last;
    double dt = f.time - last.time, travel = metres(last.point, f.point);
    if (dt <= 0 || travel > 100 * dt) return false;
    double speed = fmax(45, fmax(last.speed, f.speed));
    if (dt > MaxGap && (travel > speed * dt + last.accuracy + f.accuracy
                        || (offRoute && travel > 350))) {
        Fix candidate = h->candidate;
        if (h->hasCandidate && f.time <= candidate.time) return false;
        h->candidate = f;
        if (!h->hasCandidate) {
            h->hasCandidate = true;
            return false;
        }
        if (metres(candidate.point, f.point) > speed * (f.time - candidate.time)
            + candidate.accuracy + f.accuracy) return false;
    }
    h->hasCandidate = false;
    return true;
}

static bool confirmsDeparture(History *h, Fix f, double distance) {
    Fix first = h->firstOutside;
    double elapsed = f.time - first.time, displacement = metres(first.point, f.point);
    if (displacement >= fmax(15, 2 * first.accuracy) || f.speed >= StopSpeed) h->stationaryStart = false;
    if (first.point.latitude != f.point.latitude || first.point.longitude != f.point.longitude)
        h->positionChanged = true;
    if ((!h->positionChanged && f.speed < StopSpeed) || elapsed < 5 || h->outside < 3) return false;

    double accuracy = fmax(first.accuracy, f.accuracy);
    double separation = fmin(h->lastDistance, distance);
    if (h->inconsistentApproach && h->travelSinceExit < first.accuracy + f.accuracy
        && h->excess >= corridor(accuracy) && elapsed < 20 && separation < 160) return false;
    if (separation >= fmax(80, 4 * accuracy)) return true;
    if (h->stationaryStart) return false;
    double growth = distance - h->firstDistance;
    if (!h->abruptOffset && distance >= fmax(60, 3.5 * accuracy)
        && growth >= fmax(16, 1.5 * accuracy) && growth >= displacement * 0.83
        && (f.speed < 0 || f.speed >= StopSpeed)) return true;
    return elapsed >= (accuracy <= 13 ? 12 : 20);
}

static bool deviation(History *h, Fix f, Projection proj) {
    bool offRoute = proj.distance > corridor(f.accuracy);
    Fix last = h->last;
    double dt = f.time - last.time;
    bool gap = !h->hasLast || dt > MaxGap;
    if (gap) {
        h->outside = 0;
        h->excess = 0;
    }
    bool entering = offRoute && !h->outside;
    double travel = gap ? 0 : metres(last.point, f.point);
    if (entering) h->inconsistentApproach = !gap && h->excess > fmax(10, last.accuracy);

    // A speed conflict can discount low-motion drift only if it predates the exit.
    if (!gap) {
        h->excess *= 1 - dt / 20;
        double speed = last.speed >= 0 && f.speed >= 0 ? (last.speed + f.speed)/2 : fmax(last.speed, f.speed);
        if (speed >= 0) {
            if (h->outside) h->travelSinceExit += speed * dt;
            h->excess = fmax(0, h->excess + fmin(10, travel - speed * dt));
        }
    }
    if (!offRoute) {
        if (h->outside) h->excess = 0;
        h->outside = 0;
    } else if (entering) {
        h->outside = 1;
        h->firstOutside = f;
        h->firstDistance = proj.distance;
        h->travelSinceExit = 0;
        h->positionChanged = false;
        h->stationaryStart = !h->hasLast && f.speed >= 0 && f.speed < StopSpeed;
        double speed = fmax(last.speed, f.speed);
        h->abruptOffset = !gap && speed >= 0 && travel > speed * dt + 1.5 * fmax(last.accuracy, f.accuracy);
    } else if (h->outside < 3) {
        h->outside++;
    }
    return observeProgress(&h->progress, f, proj, gap)
           || (offRoute && confirmsDeparture(h, f, proj.distance));
}

static void remember(History *h, Fix f, Projection proj) {
    h->last = f;
    h->hasLast = true;
    h->lastDistance = proj.distance;
}

// Android IndependentGps follows a second three-second grid on the same trusted stream.
static bool sparseDeviation(HSRouteDetector *d, Fix f, Projection proj) {
    History *h = &d->sparse;
    if (!h->outside && f.time < d->nextSparse - 0.15) return false;
    if (!plausible(h, f, proj.distance > corridor(f.accuracy))) return false;
    bool confirmed = deviation(h, f, proj);
    remember(h, f, proj);
    if (!d->nextSparse || f.time - d->nextSparse > 0.75) d->nextSparse = f.time + 3;
    else if (f.time >= d->nextSparse - 0.15) d->nextSparse += 3;
    if (confirmed && (proj.ambiguous || d->now - f.time > 3)) {
        d->sparse = (History){0};
        d->nextSparse = 0;
        return false;
    }
    return confirmed;
}

static void observeStop(HSRouteDetector *d, Fix f) {
    if (d->emergency || f.time < d->alarmStart) return;
    if (!d->stopped && d->live.hasLast && f.time - d->live.last.time > MaxGap)
        d->hasAnchor = false;
    if (!d->hasAnchor) {
        d->anchor = f.point;
        d->stopStart = f.time;
        d->hasAnchor = true;
    }
    bool moving = f.speed >= 0 ? f.speed >= StopSpeed : metres(d->anchor, f.point) >= 10;
    if (moving) {
        d->hasAnchor = false;
        d->stopped = false;
    } else if (f.time - d->stopStart >= 5) {
        d->stopped = true;
    }
}

static void advance(HSRouteDetector *d, double now) {
    if (!isfinite(now) || now < d->now) return;
    if (!d->started) {
        d->lastReceipt = now;
        d->started = true;
    }
    d->now = now;
    if (!d->gpsLost && now - d->lastReceipt >= 10) {
        d->gpsLost = true;
        d->sparse = (History){0};
        d->nextSparse = 0;
    }
    if (d->alarm && !d->stopped && now - d->alarmStart >= 25) d->emergency = true;
}

static HSObservation snapshot(const HSRouteDetector *d, bool accepted) {
    if (!d) return (HSObservation){.gpsLost = true};
    return (HSObservation){
        .alarm = d->alarm,
        .suspect = !d->alarm && d->live.outside > 0,
        .gpsLost = d->gpsLost,
        .stopped = d->stopped,
        .accepted = accepted,
        .distance = d->live.lastDistance,
        .alarmSeconds = d->alarm ? d->now - d->alarmStart : 0
    };
}

HSObservation HSDetectorTick(HSRouteDetector *d, double now) {
    if (d) advance(d, now);
    return snapshot(d, false);
}

void HSDetectorRestoreAlarm(HSRouteDetector *d, double now, double elapsed, bool stopped) {
    if (!d || d->alarm || !isfinite(now) || now < d->now || !isfinite(elapsed) || elapsed < 0) return;
    d->alarm = true;
    d->alarmStart = now - elapsed;
    d->restoredAt = now;
    d->stopped = stopped;
    advance(d, now);
}

HSObservation HSDetectorUpdateReceived(HSRouteDetector *d, HSPoint point, double accuracy,
                                       double speed, double course, double measured, double received) {
    (void)course; // Android's GPS-only detector uses projected movement, not reported heading.
    if (!d || !isfinite(received) || received < d->now) return snapshot(d, false);
    advance(d, received);
    if (!valid(point) || !isfinite(measured) || measured < d->restoredAt || measured > received
        || received - measured > 10 || !(accuracy >= 0 && accuracy <= 50)
        || !isfinite(speed) || (speed < 0 && speed != -1)) return snapshot(d, false);
    Fix f = {point, accuracy, speed, measured};
    Projection proj = nearest(d, f);
    if (!plausible(&d->live, f, proj.distance > corridor(accuracy))) return snapshot(d, false);
    d->lastReceipt = received;
    d->gpsLost = false;
    if (d->alarm) {
        observeStop(d, f);
    } else if (deviation(&d->live, f, proj) || sparseDeviation(d, f, proj)) {
        d->alarm = true;
        d->alarmStart = received;
    }
    remember(&d->live, f, proj);
    HSObservation result = snapshot(d, true);
    result.lateral = proj.lateral;
    result.remaining = d->route[d->count-1].cumulative - proj.along;
    result.ambiguous = proj.ambiguous;
    return result;
}

HSObservation HSDetectorUpdate(HSRouteDetector *d, HSPoint point, double accuracy,
                               double speed, double course, double now) {
    return HSDetectorUpdateReceived(d, point, accuracy, speed, course, now, now);
}
