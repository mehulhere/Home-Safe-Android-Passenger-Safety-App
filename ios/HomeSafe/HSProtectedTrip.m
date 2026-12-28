#import "HSProtectedTrip.h"
#import "HSDrive.h"
#import "HSMotionCheck.h"
#import <CoreMotion/CoreMotion.h>
#import <UIKit/UIKit.h>
#import <UserNotifications/UserNotifications.h>
#import <AudioToolbox/AudioToolbox.h>
#import <TargetConditionals.h>
#if !defined(TARGET_OS_ISIM)
#import <AVFoundation/AVFoundation.h>
#endif
#include <math.h>
#include <stdlib.h>

static NSString *sessionPath(void) {
    NSString *support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory,NSUserDomainMask,YES).firstObject;
    return [support stringByAppendingPathComponent:@"Protection/active.json"];
}
static double clockNow(void) { return NSProcessInfo.processInfo.systemUptime; }
static NSString *const alarmID = @"home-safe-deviation";
static NSString *const gapID = @"home-safe-gps";

@implementation HSProtectedTrip {
    HSRouteDetector *_detector;
    HSDrive *_drive;
    CMMotionManager *_motion;
    NSOperationQueue *_motionQueue;
    HSMotionModel *_model;
    HSMotionCheck *_check;
    HSMotionReading _reading;
    double _motionFixTime;
    double _lastAlert, _lastCheckpoint, _lastEpoch, _lastFixTime;
    BOOL _ended, _recordingMotion;
    double _retrySaveAt;
    NSString *_warning;
    NSArray *_coordinates;
#if !defined(TARGET_OS_ISIM)
    AVSpeechSynthesizer *_voice;
#endif
}

+ (BOOL)pending { return [NSFileManager.defaultManager fileExistsAtPath:sessionPath()]; }
+ (BOOL)discardUnreadable { return !self.pending || [NSFileManager.defaultManager removeItemAtPath:sessionPath() error:NULL]; }

- (instancetype)initTo:(NSString *)name points:(NSArray<CLLocation *> *)points {
    if (!(self = [super init]) || !name.length || points.count < 2 || points.count > 100000) return nil;
    HSPoint *line = calloc(points.count,sizeof(*line));
    if (!line) return nil;
    NSMutableArray *saved = [NSMutableArray arrayWithCapacity:points.count];
    NSUInteger i=0;
    for (CLLocation *p in points) {
        line[i++] = (HSPoint){p.coordinate.latitude,p.coordinate.longitude};
        [saved addObject:@[@(p.coordinate.latitude),@(p.coordinate.longitude)]];
    }
    _detector = HSDetectorCreate(line,points.count);
    free(line);
    if (!_detector) return nil;
    _motion = [CMMotionManager new];
    NSString *path = [NSBundle.mainBundle pathForResource:@"witness" ofType:@"bin"];
    NSData *weights = path ? [NSData dataWithContentsOfFile:path] : nil;
    _model = HSModelCreate(weights.bytes,weights.length);
    _check = HSCheckCreate(_model);
    _coordinates = saved;
    _destination = [name copy]; _points = [points copy];
    _lastAlert = -100;
    _status = HSDetectorTick(_detector,clockNow());
    return self;
}

- (void)dealloc {
    [_motion stopDeviceMotionUpdates];
    HSCheckDestroy(_check);
    HSModelDestroy(_model);
    HSDetectorDestroy(_detector);
}

- (void)startMotion {
    if (!_motion.deviceMotionAvailable || (!_check && !_drive.highFidelity)) return;
    _motionQueue = [NSOperationQueue new];
    _motionQueue.maxConcurrentOperationCount = 1;
    _motion.deviceMotionUpdateInterval = .04;
    __weak HSProtectedTrip *owner = self;
    __weak HSDrive *recorder = _drive.highFidelity ? _drive : nil;
    [_motion startDeviceMotionUpdatesToQueue:_motionQueue withHandler:^(CMDeviceMotion *data, NSError *error) {
        HSProtectedTrip *trip = owner;
        if (!trip || !data) return;
        CMRotationRate r = data.rotationRate;
        CMAcceleration g = data.gravity, a = data.userAcceleration;
        @synchronized (trip) {
            HSCheckMotion(trip->_check,data.timestamp,(HSVector){g.x,g.y,g.z},
                          (HSVector){r.x,r.y,r.z},(HSVector){a.x,a.y,a.z});
        }
        [recorder addDeviceMotion:data];
    }];
}

- (NSString *)motionSummary {
    if (!_check || !_motion.deviceMotionAvailable) return @"Motion unavailable · GPS only";
    if (!_position || clockNow()-_motionFixTime > 3) return @"Motion check waiting for GPS";
    if (_reading.handling) return @"Phone moved · motion check paused";
    if (!_reading.covered) return @"Waiting for steady motion and GPS";
    if (!_reading.model.valid) return @"Checking motion · gathering samples";
    if (_reading.confirmed) return @"Motion supports a possible detour";
    return @"Motion check active · no confirmation";
}

- (BOOL)persist {
    NSString *path = sessionPath();
    NSString *folder = path.stringByDeletingLastPathComponent;
    if (![NSFileManager.defaultManager createDirectoryAtPath:folder withIntermediateDirectories:YES
             attributes:@{NSFileProtectionKey:NSFileProtectionCompleteUntilFirstUserAuthentication} error:NULL]) return NO;
    if (![[NSURL fileURLWithPath:folder] setResourceValue:@YES forKey:NSURLIsExcludedFromBackupKey error:NULL]) return NO;
    NSDictionary *state = @{@"name":_destination, @"points":_coordinates, @"alarm":@(_status.alarm),
                            @"savedAt":@(NSDate.date.timeIntervalSince1970),
                            @"seconds":@(_status.alarmSeconds), @"stopped":@(_status.stopped), @"recording":@(_drive!=nil)};
    NSData *data = [NSJSONSerialization dataWithJSONObject:state options:0 error:NULL];
    return [data writeToFile:path options:NSDataWritingAtomic|NSDataWritingFileProtectionCompleteUntilFirstUserAuthentication error:NULL];
}

- (void)saveCheckpoint {
    _retrySaveAt = [self persist] ? 0 : clockNow() + 5;
}

- (NSString *)warning {
    if (_ended || !_retrySaveAt) return _warning;
    NSString *checkpoint = @"Could not save the current trip state. Keep the app running.";
    return _warning ? [checkpoint stringByAppendingFormat:@"\n%@", _warning] : checkpoint;
}

+ (instancetype)restore {
    NSData *data = [NSData dataWithContentsOfFile:sessionPath()];
    NSDictionary *state = data.length ? [NSJSONSerialization JSONObjectWithData:data options:0 error:NULL] : nil;
    if (![state isKindOfClass:NSDictionary.class] || ![state[@"name"] isKindOfClass:NSString.class] ||
        ![state[@"points"] isKindOfClass:NSArray.class] || [state[@"points"] count] > 100000) return nil;
    for (NSString *key in @[@"recording", @"alarm", @"stopped", @"seconds"]) {
        if (![state[key] isKindOfClass:NSNumber.class]) return nil;
    }
    if (state[@"savedAt"] && ![state[@"savedAt"] isKindOfClass:NSNumber.class]) return nil;
    NSMutableArray *points = [NSMutableArray array];
    for (NSArray *pair in state[@"points"]) {
        if (![pair isKindOfClass:NSArray.class] || pair.count!=2 || ![pair[0] isKindOfClass:NSNumber.class] ||
            ![pair[1] isKindOfClass:NSNumber.class]) return nil;
        [points addObject:[[CLLocation alloc] initWithLatitude:[pair[0] doubleValue] longitude:[pair[1] doubleValue]]];
    }
    HSProtectedTrip *trip = [[self alloc] initTo:state[@"name"] points:points];
    if (!trip) return nil;
    trip->_warning = [state[@"recording"] boolValue] ? @"Monitoring resumed after an interruption. Recording ended." :
        @"Monitoring resumed. The route was not checked while the app was closed.";
    if ([state[@"alarm"] boolValue]) {
        double elapsed = [state[@"seconds"] doubleValue];
        if ([state[@"savedAt"] isKindOfClass:NSNumber.class])
            elapsed += fmax(0,NSDate.date.timeIntervalSince1970 - [state[@"savedAt"] doubleValue]);
        HSDetectorRestoreAlarm(trip->_detector,clockNow(),fmin(25,elapsed),[state[@"stopped"] boolValue]);
        [trip tick];
    }
    [trip startMotion];
    return trip;
}

- (BOOL)armRecording:(BOOL)record highFidelity:(BOOL)high {
    if (record) {
        _drive = [[HSDrive alloc] initProtectedHighFidelity:high manager:_motion];
        if (![_drive markProtectedTrip]) {
            [_drive finishInterrupted:YES]; _drive = nil;
            _warning = @"Recording failed. Route monitoring is still active.";
        }
    }
    if (![self persist]) {
        [_drive finishInterrupted:YES]; _drive = nil;
        return NO;
    }
    _recordingMotion = _drive.highFidelity;
    [self startMotion];
    return YES;
}

- (BOOL)recording { return _drive != nil; }
- (void)stopRecording {
    if (!_drive) return;
    BOOL saved = [_drive finishInterrupted:_drive.failed];
    _drive = nil;
    _warning = saved ? @"Recording saved. Route monitoring continues." : @"Recording interrupted. Route monitoring continues.";
    [self saveCheckpoint];
}
- (void)heading:(CLHeading *)heading { if (_drive.highFidelity) [_drive addHeading:heading]; }

- (void)receive:(CLLocation *)fix {
    if (_ended) return;
    [_drive addLocation:fix];
    [self checkRecording];
    double epoch = fix.timestamp.timeIntervalSince1970, age = -fix.timestamp.timeIntervalSinceNow;
    if (!isfinite(epoch) || epoch <= _lastEpoch || age < -.25 || age > 10 || !CLLocationCoordinate2DIsValid(fix.coordinate)) return;
    _lastEpoch = epoch;
    double now = clockNow();
    HSObservation next = HSDetectorUpdateReceived(_detector,(HSPoint){fix.coordinate.latitude,fix.coordinate.longitude},
        fix.horizontalAccuracy,fix.speed,fix.course,now-fmax(0,age),now);
    if (next.accepted) { _position = fix; _lastFixTime = now-fmax(0,age); }
    // Apply all GPS effects before consulting the read-only motion observer.
    [self apply:next];
    _motionFixTime = now-fmax(0,age);
    @synchronized (self) {
        _reading = HSCheckLocation(_check,next,(HSPoint){fix.coordinate.latitude,fix.coordinate.longitude},
            _motionFixTime,now,fix.horizontalAccuracy,fix.speed,fix.speedAccuracy,fix.course,fix.courseAccuracy);
    }
    if (_drive.highFidelity && next.accepted && _check) {
        HSMotionResult m = _reading.model;
        [_drive addMotionReview:@[@(_reading.covered), @(_reading.handling), @(_reading.supported),
            @(_reading.consistent), @(m.valid), @(m.match), @(m.margin), @(m.quiet), @(m.reject),
            @(_reading.confirmed), @(_reading.covered ? _reading.yaw : 0), @(next.lateral),
            @(next.remaining), @(next.ambiguous)] at:_motionFixTime];
    }
}

- (void)tick {
    if (_ended) return;
    [self apply:HSDetectorTick(_detector,clockNow())];
    [self checkRecording];
    if (_retrySaveAt && clockNow() >= _retrySaveAt) [self saveCheckpoint];
}

- (void)checkRecording {
    if (_drive && _recordingMotion && !_drive.highFidelity) {
        _recordingMotion = NO;
        [_drive stopMotion];
    }
    if (_drive && _drive.duration-_lastCheckpoint >= 5) {
        _lastCheckpoint = _drive.duration;
        if (![_drive checkpoint] || _drive.duration >= 8*3600) [self stopRecording];
    }
}

- (void)notify:(NSString *)identifier title:(NSString *)title body:(NSString *)body {
    UNMutableNotificationContent *content = [UNMutableNotificationContent new];
    content.title = title; content.body = body;
    content.sound = UNNotificationSound.defaultSound;
    UNNotificationRequest *request = [UNNotificationRequest requestWithIdentifier:identifier content:content trigger:nil];
    [UNUserNotificationCenter.currentNotificationCenter addNotificationRequest:request withCompletionHandler:nil];
}

- (void)quiet {
#if !defined(TARGET_OS_ISIM)
    [_voice stopSpeakingAtBoundary:AVSpeechBoundaryImmediate];
    if (_voice) [AVAudioSession.sharedInstance setActive:NO withOptions:AVAudioSessionSetActiveOptionNotifyOthersOnDeactivation error:NULL];
    _voice = nil;
#endif
    [UNUserNotificationCenter.currentNotificationCenter removeDeliveredNotificationsWithIdentifiers:@[alarmID]];
}

- (void)apply:(HSObservation)next {
    HSObservation previous = _status;
    _status = next;
    if (next.gpsLost || (_position && clockNow()-_lastFixTime > 10)) _position = nil;
    if (next.alarm != previous.alarm || next.stopped != previous.stopped) {
        [self saveCheckpoint];
        [_drive mark:next.stopped ? @"Stopped" : @"OffRoute"];
    }
    if (next.gpsLost && !previous.gpsLost && !next.alarm) {
        [self notify:gapID title:@"GPS unavailable" body:@"HomeSafe cannot check the route until GPS returns."];
    } else if (previous.gpsLost && !next.gpsLost) {
        [UNUserNotificationCenter.currentNotificationCenter removeDeliveredNotificationsWithIdentifiers:@[gapID]];
    }
    if (!next.alarm || next.stopped) {
        if (previous.alarm && !previous.stopped) [self quiet];
        return;
    }
    if (!previous.stopped && clockNow()-_lastAlert < 5) return;
    _lastAlert = clockNow();
    NSString *text = next.alarmSeconds >= 25 ? @"Off route. Call 112 if you need help." : @"Please stop the car. Stop the car.";
    [self notify:alarmID title:@"HomeSafe · Off route" body:text];
    AudioServicesPlaySystemSound(kSystemSoundID_Vibrate);
#if !defined(TARGET_OS_ISIM)
    if (!_voice) {
        AVAudioSession *audio = AVAudioSession.sharedInstance;
        [audio setCategory:AVAudioSessionCategoryPlayback mode:AVAudioSessionModeSpokenAudio options:AVAudioSessionCategoryOptionDuckOthers error:NULL];
        [audio setActive:YES error:NULL];
        _voice = [AVSpeechSynthesizer new];
    }
    if (!_voice.speaking) {
        AVSpeechUtterance *utterance = [AVSpeechUtterance speechUtteranceWithString:text];
        utterance.voice = [AVSpeechSynthesisVoice voiceWithLanguage:@"en-IN"];
        [_voice speakUtterance:utterance];
    }
#endif
}

- (BOOL)end {
    if ([HSProtectedTrip pending] && ![NSFileManager.defaultManager removeItemAtPath:sessionPath() error:NULL]) return NO;
    _ended = YES;
    [_motion stopDeviceMotionUpdates];
    [_motionQueue cancelAllOperations];
    [self quiet];
    [UNUserNotificationCenter.currentNotificationCenter removeDeliveredNotificationsWithIdentifiers:@[gapID]];
    if (_drive && ![_drive finishInterrupted:NO]) _warning = @"Could not finish saving your recording.";
    _drive = nil;
    return YES;
}
@end
