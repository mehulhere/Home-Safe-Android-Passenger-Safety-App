#import <UIKit/UIKit.h>

@interface HSDriveLibrary : UITableViewController
@property (nonatomic, copy) void (^repeatDrive)(NSString *identifier);
- (void)review:(NSString *)identifier notice:(NSString *)notice;
@end
