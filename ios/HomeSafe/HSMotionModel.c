#include "HSMotionModel.h"

#include <float.h>
#include <math.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>

// Android simulation/shadow/export.py writes nine folds, each containing the
// motion, joint and protection forests in that order. HSW2 numbers are big-endian.
enum { fixes = 21, features = 76, folds = 9, maxNodes = 23, leaf = 255,
       motion = 0, joint, protect, forests,
       motionTrees = 96, jointTrees = 96, protectTrees = 180,
       treeCount = folds * (motionTrees + jointTrees + protectTrees) };
static const int iterations[forests] = {motionTrees, jointTrees, protectTrees};

typedef struct {
    double value;
    uint8_t feature, left, right;
} Node;

typedef struct {
    Node nodes[maxNodes];
    uint8_t count;
} Tree;

struct HSMotionModel {
    double baseline[folds][forests];
    Tree trees[treeCount];
};

typedef struct {
    const uint8_t *next;
    size_t left;
} Reader;

static bool readNumber(Reader *r, double *value) {
    _Static_assert(sizeof(double) == 8 && DBL_MANT_DIG == 53, "HSW2 requires binary64");
    if (r->left < 8) return false;
    uint64_t bits = 0;
    for (int i = 0; i < 8; ++i) bits = (bits << 8) | *r->next++;
    r->left -= 8;
    memcpy(value, &bits, sizeof bits);
    return isfinite(*value);
}

static bool readTree(Reader *r, Tree *tree, int offset) {
    if (!r->left) return false;
    tree->count = *r->next++;
    --r->left;
    if (!tree->count || tree->count > maxNodes) return false;
    bool reachable[maxNodes] = {true};
    for (int i = 0; i < tree->count; ++i) {
        if (!reachable[i] || !r->left) return false;
        Node *n = &tree->nodes[i];
        n->feature = *r->next++;
        --r->left;
        if (n->feature != leaf) {
            if (n->feature >= features + offset || r->left < 2) return false;
            n->left = *r->next++;
            n->right = *r->next++;
            r->left -= 2;
            if (n->left <= i || n->left >= tree->count || n->right <= i || n->right >= tree->count ||
                n->left == n->right || reachable[n->left] || reachable[n->right]) return false;
            reachable[n->left] = reachable[n->right] = true;
        }
        if (!readNumber(r, &n->value)) return false;
    }
    return true;
}

HSMotionModel *HSModelCreate(const void *bytes, size_t length) {
    // Every tree has a count and 1..23 nodes, each taking 9 or 11 bytes.
    const size_t header = 4 + folds * forests * 8;
    if (!bytes || length < header + 10 * treeCount ||
        length > header + (1 + 11 * maxNodes) * treeCount || memcmp(bytes, "HSW2", 4)) return NULL;
    Reader r = {(const uint8_t *)bytes + 4, length - 4};
    HSMotionModel *model = malloc(sizeof *model);
    if (!model) return NULL;
    Tree *tree = model->trees;
    for (int fold = 0; fold < folds; ++fold) {
        for (int kind = 0; kind < forests; ++kind) {
            if (!readNumber(&r, &model->baseline[fold][kind])) goto invalid;
            for (int i = 0; i < iterations[kind]; ++i) {
                if (!readTree(&r, tree++, kind == motion ? 0 : 16)) goto invalid;
            }
        }
    }
    if (!r.left) return model;
invalid:
    free(model);
    return NULL;
}

void HSModelDestroy(HSMotionModel *model) {
    free(model);
}

// Only upper bounds enter the reject decision. Unknown non-motion splits
// take the larger child. Forward-only child indices allow one reverse pass.
static double upperBound(const Tree *tree, const float *x, int offset) {
    double score[maxNodes];
    for (int i = tree->count - 1; i >= 0; --i) {
        const Node *n = &tree->nodes[i];
        if (n->feature == leaf) score[i] = n->value;
        else if (n->feature < offset) score[i] = fmax(score[n->left], score[n->right]);
        else score[i] = score[x[n->feature - offset] <= n->value ? n->left : n->right];
    }
    return score[0];
}

static double wrap(double angle) {
    return atan2(sin(angle), cos(angle));
}

static bool prepare(const HSMotionFix *s, double *course) {
    int covered = 0;
    double last = round(s[fixes - 1].time * 1000), previous = 0;
    for (int i = 0; i < fixes; ++i) {
        double ms = round(s[i].time * 1000);
        if (!isfinite(ms) || s[i].time < 0 || fabs(last - ms - (fixes - 1 - i) * 1000) > 400 ||
            (i && (ms - previous < 600 || ms - previous > 1400)) ||
            !isfinite(s[i].lateral) || isinf(s[i].yaw) ||
            !isfinite(s[i].speed) || s[i].speed < 0 ||
            !isfinite(s[i].course) || s[i].course < 0 || s[i].course >= 360 ||
            !isfinite(s[i].accuracy) || s[i].accuracy <= 0 ||
            isinf(s[i].remaining) || s[i].remaining < 0) return false;
        previous = ms;
        course[i] = -s[i].course * 0.017453292519943295;
        if (i && isfinite(s[i].yaw) && s[i].accuracy <= 25 && s[i].speed >= 2 &&
            (isnan(s[i].remaining) || s[i].remaining > 15)) ++covered;
    }
    return covered >= 8;
}

// One 19-column block from ShadowScoreMotion.kt. Anchor the velocity integral
// at the starting heading, then apply half weight to the final observation.
static bool block(const HSMotionFix *s, const double *course, int seconds,
                  float *x, HSMotionResult *result) {
    double f[19] = {0};
    double maxCourse = -1, maxRise = -INFINITY;
    for (int end = seconds; end < fixes; ++end) {
        int start = end - seconds;
        if (s[start].speed <= 2 || s[end].speed <= 2) continue;
        double yaw = 0, dx = 0, dy = 0;
        for (int i = start + 1; i <= end; ++i) {
            if (isnan(s[i].yaw)) { yaw = NAN; break; }
            yaw += s[i].yaw;
            if (!isfinite(yaw)) return false;
            double v = s[i].speed * (i == end ? 0.5 : 1.0);
            dx += v * (cos(course[start] + yaw) - cos(course[i]));
            dy += v * (sin(course[start] + yaw) - sin(course[i]));
        }
        if (isnan(yaw)) continue;
        double change = wrap(course[end] - course[start]);
        yaw = wrap(yaw);
        double amplitude = fabs(change), turn = fabs(yaw), error = fabs(wrap(change - yaw));
        double agreement = fmin(amplitude, turn) * fmax(0, 1 - error / 0.12);
        double unmatched = amplitude * fmax(0, 1 - turn / 0.06);
        double diff = hypot(dx, dy);
        ++f[0];
        f[1] = fmax(f[1], amplitude);
        f[2] = fmax(f[2], turn);
        f[3] = fmax(f[3], error);
        f[4] += error;
        f[5] = fmax(f[5], agreement);
        f[6] = fmax(f[6], unmatched);
        f[7] = fmax(f[7], diff);
        f[8] += diff;
        if (amplitude > maxCourse) {
            maxCourse = amplitude;
            f[9] = error;
            f[10] = yaw * ((change > 0) - (change < 0));
            f[11] = diff;
        }
        double rise = fabs(s[end].lateral) - fabs(s[start].lateral);
        if (rise > maxRise) {
            maxRise = rise;
            f[12] = rise;
            f[13] = diff;
            f[14] = error;
            f[15] = turn;
        }
        f[16] += agreement;
        if (amplitude > 0.10 && error < 0.055) ++f[17];
        if (amplitude > 0.12 && turn < 0.045) ++f[18];
    }
    result->match = fmax(result->match, f[5]);
    result->quiet = fmax(result->quiet, f[6]);
    for (int i = 0; i < 19; ++i) {
        if (i == 4 || i == 8 || i >= 16) f[i] /= fmax(1, f[0]);
        if (!isfinite(f[i]) || fabs(f[i]) > FLT_MAX) return false;
        x[i] = (float)f[i];  // The trained trees consume float32 features.
    }
    return true;
}

HSMotionResult HSModelEvaluate(const HSMotionModel *model, const HSMotionFix *s, size_t count) {
    const HSMotionResult invalid = {0};
    double course[fixes];
    if (!model || !s || count != fixes || !prepare(s, course)) return invalid;
    static const int seconds[] = {2, 4, 7, 10};
    HSMotionResult result = {0};
    float x[features];
    for (int i = 0; i < 4; ++i) {
        if (!block(s, course, seconds[i], x + i * 19, &result)) return invalid;
    }
    if (x[19] < 4) return invalid;  // At least four usable four-second pairs.

    const Tree *tree = model->trees;
    double scores[forests] = {0};
    for (int fold = 0; fold < folds; ++fold) {
        for (int kind = 0; kind < forests; ++kind) {
            double sum = model->baseline[fold][kind];
            for (int i = 0; i < iterations[kind]; ++i) {
                sum += upperBound(tree++, x, kind == motion ? 0 : 16);
            }
            scores[kind] += sum;
            if (!isfinite(scores[kind])) return invalid;
        }
    }
    for (int kind = 0; kind < forests; ++kind) scores[kind] /= (double)folds;
    result.margin = scores[motion];
    result.reject = result.quiet > 0.12 &&
        (scores[protect] < -6 || (result.margin < -5 && scores[joint] < -5));
    result.valid = true;
    return result;
}
