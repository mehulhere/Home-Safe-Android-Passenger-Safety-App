#import <CoreLocation/CoreLocation.h>
#import <Foundation/Foundation.h>

typedef void (^HSPlannerCompletion)(NSArray<NSDictionary *> *results, NSString *errorMessage);

// Call on the main queue. A new request supersedes the previous one.
// Cancelled requests do not deliver a completion.
@interface HSPlannerClient : NSObject
- (void)search:(NSString *)query completion:(HSPlannerCompletion)completion;
- (void)routesFrom:(CLLocation *)origin to:(NSDictionary *)place completion:(HSPlannerCompletion)completion;
- (void)cancel;
@end
