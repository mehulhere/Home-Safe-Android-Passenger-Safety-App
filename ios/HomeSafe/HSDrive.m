#import "HSDrive.h"
#import "HSZip.h"
#import <CoreMotion/CoreMotion.h>
#import <TargetConditionals.h>
#include <stdio.h>
#include <stdlib.h>
#include <math.h>

static NSString *root(void) {
    NSString *support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, YES).firstObject;
    return [support stringByAppendingPathComponent:@"Drives"];
}
static NSString *path(NSString *identifier, NSString *name) {
    return [[root() stringByAppendingPathComponent:identifier] stringByAppendingPathComponent:name];
}
static NSTimeInterval uptime(void) { return NSProcessInfo.processInfo.systemUptime; }
static long long ns(double seconds) { return llround(seconds * 1e9); }
static long long ms(double seconds) { return (long long)(seconds * 1000); }
static NSData *json(NSDictionary *object) {
    return [NSJSONSerialization dataWithJSONObject:object options:0 error:NULL];
}
static BOOL writeRow(FILE *file, NSDictionary *row) {
    NSData *data = json(row);
    return file && data.length && fwrite(data.bytes, 1, data.length, file) == data.length && fputc('\n', file) != EOF;
}
static BOOL roomAvailable(void) {
    NSDictionary *fs = [NSFileManager.defaultManager attributesOfFileSystemForPath:root() error:NULL];
    return !fs[NSFileSystemFreeSize] || [fs[NSFileSystemFreeSize] unsignedLongLongValue] > 64ULL * 1024 * 1024;
}

@interface HSDrive ()
@property (atomic, readwrite) BOOL failed;
@end

@implementation HSDrive {
    NSTimeInterval _start, _wall, _lastFix;
    NSUInteger _gpsGaps, _sensorCount, _dropped;
    FILE *_fixLog, *_markerLog, *_sensorLog;
    NSMutableDictionary *_meta, *_counts, *_gaps, *_last;
    NSString *_motionStatus;
    CMMotionManager *_motion;
    BOOL _sharedMotion;
    CMAltimeter *_altimeter;
    NSOperationQueue *_queue;
}

+ (BOOL)save:(NSDictionary *)meta {
    return [json(meta) writeToFile:path(meta[@"id"], @"meta.json") atomically:YES];
}

+ (NSArray<NSDictionary *> *)recordings {
    NSMutableArray *result = [NSMutableArray array];
    for (NSString *folder in [NSFileManager.defaultManager contentsOfDirectoryAtPath:root() error:NULL]) {
        NSData *data = [NSData dataWithContentsOfFile:path(folder, @"meta.json")];
        NSDictionary *meta = data ? [NSJSONSerialization JSONObjectWithData:data options:0 error:NULL] : nil;
        if ([meta isKindOfClass:NSDictionary.class] && [folder isEqual:meta[@"id"]]) [result addObject:meta];
    }
    return [result sortedArrayUsingComparator:^NSComparisonResult(NSDictionary *a, NSDictionary *b) {
        return [b[@"startedAtEpochMs"] compare:a[@"startedAtEpochMs"]];
    }];
}

+ (BOOL)deleteDrive:(NSString *)identifier {
    if (![[NSUUID alloc] initWithUUIDString:identifier]) return NO;
    for (NSDictionary *entry in self.recordings) if ([entry[@"referenceId"] isEqual:identifier]) return NO;
    return [NSFileManager.defaultManager removeItemAtPath:[root() stringByAppendingPathComponent:identifier] error:NULL];
}

+ (void)removeTemporaryExports {
    [NSFileManager.defaultManager removeItemAtPath:[NSTemporaryDirectory() stringByAppendingPathComponent:@"HomeSafeExport"] error:NULL];
}

+ (NSURL *)exportRecordings {
    NSString *dir = [NSTemporaryDirectory() stringByAppendingPathComponent:@"HomeSafeExport"];
    NSFileManager *files = NSFileManager.defaultManager;
    if (![files createDirectoryAtPath:dir withIntermediateDirectories:YES attributes:nil error:NULL]) return nil;
    NSString *target = [dir stringByAppendingPathComponent:@"home-safe-trips.zip"];
    NSMutableArray<NSString *> *entries = [NSMutableArray array];
    for (NSDictionary *meta in self.recordings) {
        for (NSString *name in @[@"meta.json", @"fixes.ndjson", @"markers.ndjson", @"sensors.ndjson"]) {
            NSString *relative = [meta[@"id"] stringByAppendingPathComponent:name];
            if ([files fileExistsAtPath:[root() stringByAppendingPathComponent:relative]]) [entries addObject:relative];
        }
    }
    if (!entries.count) return nil;
    const char **paths = calloc(entries.count, sizeof(*paths));
    if (!paths) return nil;
    for (NSUInteger i = 0; i < entries.count; i++) paths[i] = entries[i].fileSystemRepresentation;
    int error = HSWriteZip(target.fileSystemRepresentation, root().fileSystemRepresentation, paths, entries.count);
    free(paths);
    return error ? nil : [NSURL fileURLWithPath:target];
}

- (instancetype)initHighFidelity:(BOOL)high reference:(NSString *)reference {
    return [self initHighFidelity:high reference:reference manager:nil];
}

- (instancetype)initProtectedHighFidelity:(BOOL)high manager:(CMMotionManager *)manager {
    return [self initHighFidelity:high reference:nil manager:manager];
}

- (instancetype)initHighFidelity:(BOOL)high reference:(NSString *)reference manager:(CMMotionManager *)manager {
    if (!(self = [super init])) return nil;
    _sharedMotion = manager != nil;
    _motion = manager;
    NSFileManager *files = NSFileManager.defaultManager;
    NSDictionary *protection = @{NSFileProtectionKey:NSFileProtectionCompleteUntilFirstUserAuthentication};
    if (![files createDirectoryAtPath:root() withIntermediateDirectories:YES attributes:protection error:NULL]) return nil;
    NSURL *library = [NSURL fileURLWithPath:root()];
    if (![library setResourceValue:@YES forKey:NSURLIsExcludedFromBackupKey error:NULL] || !roomAvailable()) return nil;
    _identifier = NSUUID.UUID.UUIDString.lowercaseString;
    NSString *folder = [root() stringByAppendingPathComponent:_identifier];
    if (![files createDirectoryAtPath:folder withIntermediateDirectories:NO attributes:protection error:NULL]) return nil;
    _start = uptime();
    _wall = NSDate.date.timeIntervalSince1970;
    _meta = [@{@"id":_identifier, @"platform":@"iOS", @"formatVersion":@2,
               @"phoneModel":UIDevice.currentDevice.model, @"systemVersion":UIDevice.currentDevice.systemVersion,
               @"emulatorHint":@(TARGET_OS_SIMULATOR), @"startedAtEpochMs":@(ms(_wall)),
               @"startElapsedNs":@0, @"label":@"Unknown", @"placement":@"Unknown",
               @"protectedTrip":@NO, @"interrupted":@YES, @"highFidelity":@(high),
               @"referenceId":reference ?: NSNull.null} mutableCopy];
    _fixLog = fopen(path(_identifier, @"fixes.ndjson").fileSystemRepresentation, "wb");
    _markerLog = fopen(path(_identifier, @"markers.ndjson").fileSystemRepresentation, "wb");
    if (high) {
        _sensorLog = fopen(path(_identifier, @"sensors.ndjson").fileSystemRepresentation, "wb");
        _counts = [NSMutableDictionary dictionary];
        _gaps = [NSMutableDictionary dictionary];
        _last = [NSMutableDictionary dictionary];
        _motionStatus = @"incomplete";
    }
    if (!_fixLog || !_markerLog || (high && !_sensorLog) || ![self checkpoint]) {
        [self closeLogs];
        [files removeItemAtPath:folder error:NULL];
        return nil;
    }
    if (high) [self startMotion];
    return self;
}

- (NSTimeInterval)duration { return uptime() - _start; }
- (NSUInteger)sensorCount { @synchronized (self) { return _sensorCount; } }
- (BOOL)highFidelity { @synchronized (self) { return _sensorLog && [_motionStatus isEqual:@"incomplete"]; } }

- (BOOL)markProtectedTrip {
    _meta[@"protectedTrip"] = @YES;
    return [self checkpoint];
}

- (void)addLocation:(CLLocation *)fix {
    NSTimeInterval now = uptime(), epoch = fix.timestamp.timeIntervalSince1970;
    // Core Location stamps wall time. Convert each batch member separately to the motion clock.
    double age = NSDate.date.timeIntervalSince1970 - epoch;
    if (epoch < _wall || age < -0.25 || age > now - _start + .001 || fix.horizontalAccuracy < 0 ||
        !CLLocationCoordinate2DIsValid(fix.coordinate) || !isfinite(fix.horizontalAccuracy)) return;
    double t = fmax(_start, now - fmax(0, age));
    if (_fixes && epoch <= _lastFix) return;
    BOOL mock = TARGET_OS_SIMULATOR;
#if !defined(TARGET_OS_ISIM)
    mock = mock || fix.sourceInformation.isSimulatedBySoftware;
#endif
    NSMutableDictionary *row = [@{@"latitude":@(fix.coordinate.latitude), @"longitude":@(fix.coordinate.longitude),
        @"accuracyMetres":@(fix.horizontalAccuracy), @"measuredMs":@(ms(t-_start)), @"receivedMs":@(ms(now-_start)),
        @"measuredNs":@(ns(t-_start)), @"receivedNs":@(ns(now-_start)), @"epochMs":@(ms(epoch)), @"mock":@(mock),
        @"provider":@"CoreLocation", @"speedMetresPerSecond":fix.speed >= 0 ? @(fix.speed) : NSNull.null} mutableCopy];
    if (fix.course >= 0) row[@"bearingDegrees"] = @(fix.course);
    if (fix.courseAccuracy >= 0) row[@"bearingAccuracyDegrees"] = @(fix.courseAccuracy);
    if (fix.speedAccuracy >= 0) row[@"speedAccuracyMps"] = @(fix.speedAccuracy);
    if (fix.verticalAccuracy >= 0) {
        row[@"altitudeMetres"] = @(fix.altitude);
        row[@"verticalAccuracyMetres"] = @(fix.verticalAccuracy);
    }
    if (!writeRow(_fixLog, row)) { self.failed = YES; return; }
    if (_fixes && epoch - _lastFix > 2.5) _gpsGaps++;
    _lastFix = epoch;
    _fixes++;
}

- (void)mark:(NSString *)event {
    if (writeRow(_markerLog, @{@"elapsedMs":@(ms(self.duration)), @"event":event}) && !fflush(_markerLog)) _markers++;
    else self.failed = YES;
}

- (void)sample:(NSString *)kind at:(double)time values:(NSArray *)values {
    double now = uptime();
    @synchronized (self) {
        if (!self.highFidelity || self.failed) return;
        NSNumber *last = _last[kind];
        if (!isfinite(time) || time < _start || time > now || (last && time <= last.doubleValue)) { _dropped++; return; }
        for (NSNumber *value in values) if (!isfinite(value.doubleValue)) { _dropped++; return; }
        if (ftell(_sensorLog) >= 256L*1024*1024 - 1024) { _motionStatus = @"size_limit"; return; }
        if (!writeRow(_sensorLog, @{@"kind":kind, @"elapsedNs":@(ns(time-_start)), @"receivedNs":@(ns(now-_start)), @"values":values})) {
            self.failed = YES;
            return;
        }
        if (last && time - last.doubleValue > (([kind isEqual:@"heading"] || [kind isEqual:@"motionReview"]) ? 2.5 : .5)) {
            _gaps[kind] = @([_gaps[kind] integerValue]+1);
        }
        _last[kind] = @(time);
        _counts[kind] = @([_counts[kind] integerValue]+1);
        _sensorCount++;
    }
}

- (void)addHeading:(CLHeading *)heading {
    if (heading.headingAccuracy < 0 || heading.timestamp.timeIntervalSince1970 < _wall) return;
    [self sample:@"heading" at:uptime()-fmax(0,-heading.timestamp.timeIntervalSinceNow)
          values:@[@(heading.magneticHeading), @(heading.trueHeading), @(heading.headingAccuracy)]];
}

- (void)startMotion {
    if (!_motion) _motion = [CMMotionManager new];
    _queue = [NSOperationQueue new];
    _queue.maxConcurrentOperationCount = 1;
    _motion.accelerometerUpdateInterval = _motion.gyroUpdateInterval = .02;
    if (!_sharedMotion) _motion.deviceMotionUpdateInterval = .04;
    _motion.magnetometerUpdateInterval = .1;
    __weak HSDrive *owner = self;
    // Core Motion reports acceleration in g with gravity pointing down. Use Android's sign and SI units.
    if (_motion.accelerometerAvailable) [_motion startAccelerometerUpdatesToQueue:_queue withHandler:^(CMAccelerometerData *data, NSError *error) {
        if (!data) return;
        CMAcceleration a = data.acceleration;
        [owner sample:@"accelerometer" at:data.timestamp values:@[@(-a.x*9.80665), @(-a.y*9.80665), @(-a.z*9.80665)]];
    }];
    if (_motion.gyroAvailable) [_motion startGyroUpdatesToQueue:_queue withHandler:^(CMGyroData *data, NSError *error) {
        if (!data) return;
        CMRotationRate r = data.rotationRate;
        [owner sample:@"gyro" at:data.timestamp values:@[@(r.x), @(r.y), @(r.z)]];
    }];
    if (_motion.magnetometerAvailable) [_motion startMagnetometerUpdatesToQueue:_queue withHandler:^(CMMagnetometerData *data, NSError *error) {
        if (!data) return;
        CMMagneticField m = data.magneticField;
        [owner sample:@"magnetic" at:data.timestamp values:@[@(m.x), @(m.y), @(m.z)]];
    }];
    if (!_sharedMotion && _motion.deviceMotionAvailable)
        [_motion startDeviceMotionUpdatesToQueue:_queue withHandler:^(CMDeviceMotion *data, NSError *error) {
            if (data) [owner addDeviceMotion:data];
        }];
    if (CMAltimeter.isRelativeAltitudeAvailable) {
        _altimeter = [CMAltimeter new];
        [_altimeter startRelativeAltitudeUpdatesToQueue:_queue withHandler:^(CMAltitudeData *data, NSError *error) {
            if (data) [owner sample:@"pressure" at:data.timestamp values:@[@(data.pressure.doubleValue*10)]];
        }];
    }
}

- (void)addDeviceMotion:(CMDeviceMotion *)data {
    if (!self.highFidelity) return;
    CMAcceleration g = data.gravity;
    CMQuaternion q = data.attitude.quaternion;
    [self sample:@"gravity" at:data.timestamp values:@[@(-g.x*9.80665), @(-g.y*9.80665), @(-g.z*9.80665)]];
    [self sample:@"rotation" at:data.timestamp values:@[@(q.x), @(q.y), @(q.z), @(q.w)]];
    if (_sharedMotion) {
        CMRotationRate r = data.rotationRate;
        CMAcceleration a = data.userAcceleration;
        [self sample:@"deviceMotion" at:data.timestamp values:@[@(r.x), @(r.y), @(r.z), @(a.x), @(a.y), @(a.z)]];
    }
}

- (void)addMotionReview:(NSArray<NSNumber *> *)values at:(double)time {
    [self sample:@"motionReview" at:time values:values];
}

- (void)stopMotion {
    @synchronized (self) { if (self.highFidelity) _motionStatus = @"opted_out"; }
    [_motion stopGyroUpdates];
    [_motion stopAccelerometerUpdates];
    if (!_sharedMotion) [_motion stopDeviceMotionUpdates];
    [_motion stopMagnetometerUpdates];
    [_altimeter stopRelativeAltitudeUpdates];
    [_queue cancelAllOperations];
    _motion = nil;
    _altimeter = nil;
    _queue = nil;
}

- (BOOL)checkpoint {
    @synchronized (self) {
        if ((_fixLog && fflush(_fixLog)) || (_markerLog && fflush(_markerLog)) ||
            (_sensorLog && fflush(_sensorLog)) || !roomAvailable()) self.failed = YES;
        _meta[@"durationMs"] = @(ms(self.duration));
        _meta[@"gpsGaps"] = @(_gpsGaps);
        _meta[@"markerCount"] = @(_markers);
        _meta[@"report"] = @{@"samples":@(_fixes)};
        if (_motionStatus) _meta[@"shadow"] = @{@"counts":_counts, @"status":_motionStatus, @"streamGaps":_gaps,
             @"startElapsedNs":@0, @"dropped":@(_dropped), @"velocityPairs":@0};
        if (self.failed) _meta[@"interrupted"] = @YES;
        if (![HSDrive save:_meta]) self.failed = YES;
        return !self.failed;
    }
}

- (void)closeLogs {
    if (_fixLog && fclose(_fixLog)) self.failed = YES;
    if (_markerLog && fclose(_markerLog)) self.failed = YES;
    if (_sensorLog && fclose(_sensorLog)) self.failed = YES;
    _fixLog = _markerLog = _sensorLog = NULL;
}

- (BOOL)finishInterrupted:(BOOL)interrupted {
    @synchronized (self) {
        if (self.highFidelity) _motionStatus = interrupted ? @"interrupted" : @"finished";
    }
    [self stopMotion];
    [self closeLogs];
    _meta[@"interrupted"] = @(interrupted || self.failed);
    return [self checkpoint];
}
@end
