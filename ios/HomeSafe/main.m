#import <UIKit/UIKit.h>
#import "HSRecorderViewController.h"

@interface HSAppDelegate : UIResponder <UIApplicationDelegate>
@end
@implementation HSAppDelegate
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
    self.window.rootViewController = [[HSNavigationController alloc] initWithRootViewController:[HSRecorderViewController new]];
    [self.window makeKeyAndVisible];
}
@end

int main(int argc, char **argv) {
    @autoreleasepool {
        return UIApplicationMain(argc, argv, nil, NSStringFromClass(HSAppDelegate.class));
    }
}
