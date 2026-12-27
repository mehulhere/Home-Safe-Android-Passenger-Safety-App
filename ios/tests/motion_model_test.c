// From repo root: cc -std=c11 ios/HomeSafe/HSMotionModel.c ios/tests/motion_model_test.c -lm -o /tmp/hs-model && /tmp/hs-model
#include "../HomeSafe/HSMotionModel.h"

#include <assert.h>
#include <math.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static HSMotionModel *load(const char *path) {
    FILE *file = fopen(path, "rb");
    assert(file && fseek(file, 0, SEEK_END) == 0);
    long size = ftell(file);
    assert(size > 24 && size < 1000000);
    rewind(file);
    size_t n = (size_t)size;
    uint8_t *bytes = malloc(n + 1);
    assert(bytes && fread(bytes, 1, n, file) == n);
    fclose(file);
    bytes[n] = 0;
    HSMotionModel *model = HSModelCreate(bytes, n);
    assert(model);
    assert(!HSModelCreate(NULL, n) && !HSModelCreate(bytes, SIZE_MAX));
    assert(!HSModelCreate(bytes, n - 1) && !HSModelCreate(bytes, n + 1));
    // Corrupt the magic, count, feature and child indices of the first tree.
    const uint8_t changes[][2] = {{3, '1'}, {12, 0}, {12, 24}, {13, 76}, {14, 0}, {15, 23}};
    for (size_t i = 0; i < sizeof changes / sizeof *changes; ++i) {
        uint8_t *p = bytes + changes[i][0], saved = *p;
        *p = changes[i][1];
        assert(!HSModelCreate(bytes, n));
        *p = saved;
    }
    memset(bytes + 4, 0xff, 8); // NaN baseline
    assert(!HSModelCreate(bytes, n));
    free(bytes);
    return model;
}

static void trace(HSMotionFix *s, int id) {
    const double rad = 0.017453292519943295;
    for (int t = 0; t < 21; ++t) {
        s[t] = (HSMotionFix){t, 2.0 * t, 0, 8, 0, 4, 500};
        if (id == 0) {
            s[t].lateral = 10 + t * t * .2;
            s[t].yaw = -(1.53 + (2 * t - 1) * .5) * rad;
            s[t].speed = 7 + sin(.35 * t);
            s[t].course = fmod(350 + 1.7 * t + .51 * t * t, 360);
        } else if (id == 2) {
            s[t].course = 6 * fmin(5, fmax(0, t - 8));
            if (t >= 9 && t <= 13) s[t].yaw = -6 * rad;
        } else if (id == 3 && t >= 8 && t <= 12) {
            s[t].course = 30;
        }
    }
    s[0].yaw = NAN;
}

static void parity(const HSMotionModel *model) {
    // ShadowScorerTest.wrappedCourseAndGyroMatchWitnessAndSklearn, then
    // ShadowScoreMotion.kt + ShadowModels.kt on straight, matched and quiet turns.
    const double expected[][3] = {
        {1.0814452495297002, 5.280824527129462, 0},
        {0, 1.8647550266387936, 0},
        {.5235987755982977, 5.0812003480837085, 0},
        {0, -3.7017510005435494, .5235987755982987},
    };
    HSMotionFix s[21];
    for (int i = 0; i < 4; ++i) {
        trace(s, i);
        HSMotionResult r = HSModelEvaluate(model, s, 21);
        assert(r.valid && !r.reject);
        assert(fabs(r.match - expected[i][0]) < 1e-12);
        assert(fabs(r.margin - expected[i][1]) < 1e-12);
        assert(fabs(r.quiet - expected[i][2]) < 1e-12);
    }
}

static void coverage(const HSMotionModel *model) {
    HSMotionFix s[21];
    trace(s, 0);
    assert(!HSModelEvaluate(NULL, s, 21).valid && !HSModelEvaluate(model, NULL, 21).valid);
    assert(!HSModelEvaluate(model, s, 20).valid && !HSModelEvaluate(model, s, SIZE_MAX).valid);
    s[10].time += .4;
    assert(HSModelEvaluate(model, s, 21).valid);
    s[10].time += .001;
    assert(!HSModelEvaluate(model, s, 21).valid);
    for (int i = 0; i < 21; ++i) s[i].time = i * 1.05;
    assert(!HSModelEvaluate(model, s, 21).valid);
    trace(s, 0);
    HSMotionFix original = s[10];
    double *fields[] = {&s[10].time, &s[10].lateral, &s[10].speed, &s[10].course, &s[10].accuracy};
    for (int i = 0; i < 5; ++i) {
        *fields[i] = NAN;
        assert(!HSModelEvaluate(model, s, 21).valid);
        s[10] = original;
    }
    s[10].yaw = INFINITY;
    assert(!HSModelEvaluate(model, s, 21).valid);
    trace(s, 0);
    for (int i = 1; i <= 20; ++i) {
        s[i].remaining = NAN;
        if (i > 8) s[i].yaw = NAN;
    }
    assert(HSModelEvaluate(model, s, 21).valid);
    s[8].remaining = 15;
    assert(!HSModelEvaluate(model, s, 21).valid);
    trace(s, 0);
    for (int i = 3; i <= 20; i += 3) s[i].yaw = NAN;
    assert(!HSModelEvaluate(model, s, 21).valid); // No complete four-second pairs.
}

static void number(uint8_t **out, double value) {
    uint64_t bits;
    memcpy(&bits, &value, sizeof bits);
    for (int i = 7; i >= 0; --i) *(*out)++ = (uint8_t)(bits >> (8 * i));
}

// Small synthetic forests put an unknown column at the root of the protection
// trees. Only a rejection on both branches can veto an otherwise usable window.
static void review(double upper, double joint, bool reject) {
    uint8_t data[35000], *p = data;
    memcpy(p, "HSW2", 4);
    p += 4;
    for (int i = 0; i < 9; ++i) {
        for (int k = 0; k < 3; ++k) {
            number(&p, k == 0 ? -6 : k == 1 ? joint : 0);
            for (int j = 0; j < (k == 2 ? 180 : 96); ++j) {
                bool split = k == 2 && j == 0;
                *p++ = split ? 3 : 1;
                if (split) {
                    *p++ = 0;
                    *p++ = 1;
                    *p++ = 2;
                    number(&p, 100);
                    *p++ = 255;
                    number(&p, -10);
                }
                *p++ = 255;
                number(&p, split ? upper : 0);
            }
        }
    }
    HSMotionModel *m = HSModelCreate(data, (size_t)(p - data));
    assert(m);
    HSMotionFix s[21];
    trace(s, 3);
    HSMotionResult r = HSModelEvaluate(m, s, 21);
    assert(r.valid && r.reject == reject);
    trace(s, 2);
    r = HSModelEvaluate(m, s, 21);
    assert(r.valid && !r.reject); // The quiet threshold still gates both vetoes.
    HSModelDestroy(m);
}

int main(int argc, char **argv) {
    HSMotionModel *model = load(argc > 1 ? argv[1] : "android/app/src/main/assets/shadow/witness.bin");
    parity(model);
    coverage(model);
    HSModelDestroy(model);
    HSModelDestroy(NULL);
    review(-6, -5, false);
    review(-6.001, -5, true);
    review(-6, -5.001, true);
    puts("Motion model tests passed");
    return 0;
}
