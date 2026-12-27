#import <UIKit/UIKit.h>
#import <CoreLocation/CoreLocation.h>

// All public methods are called on the main thread. A drive owns its sensor subscriptions.
@interface HSDrive : NSObject
@property (nonatomic, readonly) NSString *identifier;
@property (nonatomic, readonly) NSUInteger fixes, markers;
@property (nonatomic, readonly) NSTimeInterval duration;
@property (nonatomic, readonly) BOOL highFidelity;
@property (atomic, readonly) BOOL failed;
@property (nonatomic, readonly) NSUInteger sensorCount;
- (instancetype)initHighFidelity:(BOOL)high reference:(NSString *)reference;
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
