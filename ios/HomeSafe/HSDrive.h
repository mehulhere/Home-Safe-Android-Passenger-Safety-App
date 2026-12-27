#import <UIKit/UIKit.h>
#import <CoreLocation/CoreLocation.h>

@class CMMotionManager, CMDeviceMotion;
// Calls on the main thread except for recording device-motion samples.
@interface HSDrive : NSObject
@property (nonatomic, readonly) NSString *identifier;
@property (nonatomic, readonly) NSUInteger fixes, markers;
@property (nonatomic, readonly) NSTimeInterval duration;
@property (nonatomic, readonly) BOOL highFidelity;
@property (atomic, readonly) BOOL failed;
@property (nonatomic, readonly) NSUInteger sensorCount;
- (instancetype)initHighFidelity:(BOOL)high reference:(NSString *)reference;
// Protected monitoring owns device motion even after recording is switched off.
- (instancetype)initProtectedHighFidelity:(BOOL)high manager:(CMMotionManager *)manager;
- (void)addDeviceMotion:(CMDeviceMotion *)motion;
- (void)addMotionReview:(NSArray<NSNumber *> *)values at:(double)time;
- (BOOL)markProtectedTrip;
- (void)addLocation:(CLLocation *)location;
- (void)addHeading:(CLHeading *)heading;
- (void)mark:(NSString *)event;
- (void)stopMotion;
- (BOOL)checkpoint;
- (BOOL)finishInterrupted:(BOOL)interrupted;
+ (NSArray<NSDictionary *> *)recordings;
+ (BOOL)save:(NSDictionary *)meta;
+ (BOOL)deleteDrive:(NSString *)identifier;
+ (NSURL *)exportRecordings;
+ (void)removeTemporaryExports;
@end
