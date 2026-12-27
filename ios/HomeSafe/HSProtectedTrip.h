#import <CoreLocation/CoreLocation.h>
#import "HSRouteDetector.h"

// Main-thread trip state, independent of view layout and network reachability.
@interface HSProtectedTrip : NSObject
@property (nonatomic, readonly) NSString *destination;
@property (nonatomic, readonly) NSArray<CLLocation *> *points;
@property (nonatomic, readonly) CLLocation *position;
@property (nonatomic, readonly) HSObservation status;
@property (nonatomic, readonly) NSString *warning;
@property (nonatomic, readonly) BOOL recording;
@property (nonatomic, readonly) NSString *motionSummary;
+ (BOOL)pending;
+ (BOOL)discardUnreadable;
+ (instancetype)restore;
- (instancetype)initTo:(NSString *)name points:(NSArray<CLLocation *> *)points;
- (BOOL)armRecording:(BOOL)record highFidelity:(BOOL)high;
- (void)receive:(CLLocation *)fix;
- (void)heading:(CLHeading *)heading;
- (void)tick;
- (void)stopRecording;
- (BOOL)end;
@end
