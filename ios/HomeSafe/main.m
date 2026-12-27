#import <UIKit/UIKit.h>
#import <UserNotifications/UserNotifications.h>
#import "HSModeController.h"
#import "HSSafetyController.h"

@interface HSAppDelegate : UIResponder <UIApplicationDelegate, UNUserNotificationCenterDelegate>
@end
@implementation HSAppDelegate
- (BOOL)application:(UIApplication *)application didFinishLaunchingWithOptions:(NSDictionary *)options {
    UNUserNotificationCenter.currentNotificationCenter.delegate = self;
    return YES;
}
- (void)userNotificationCenter:(UNUserNotificationCenter *)center willPresentNotification:(UNNotification *)notification
         withCompletionHandler:(void (^)(UNNotificationPresentationOptions))completionHandler {
    // The visible trip screen already explains the alarm. Keep the notification sound.
    completionHandler(UNNotificationPresentationOptionSound);
}
@end

@interface HSNavigationController : UINavigationController
@end
@implementation HSNavigationController
- (UIStatusBarStyle)preferredStatusBarStyle {
    return self.topViewController.preferredStatusBarStyle;
}
@end

@interface HSSceneDelegate : UIResponder <UIWindowSceneDelegate>
@property (nonatomic, strong) UIWindow *window;
@end

@implementation HSSceneDelegate
- (void)scene:(UIScene *)scene willConnectToSession:(UISceneSession *)session options:(UISceneConnectionOptions *)options {
    if (![scene isKindOfClass:UIWindowScene.class]) return;
    self.window = [[UIWindow alloc] initWithWindowScene:(UIWindowScene *)scene];
    self.window.rootViewController = [[HSNavigationController alloc] initWithRootViewController:([HSSafetyController hasPendingTrip] ? (UIViewController *)[HSSafetyController new] : [HSModeController new])];
    [self.window makeKeyAndVisible];
}
@end

int main(int argc, char **argv) {
    @autoreleasepool {
        return UIApplicationMain(argc, argv, nil, NSStringFromClass(HSAppDelegate.class));
    }
}
