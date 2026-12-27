#import <UIKit/UIKit.h>
#import <CoreLocation/CoreLocation.h>

UIColor *HSBlue(void);
UIColor *HSAccent(void);
UIColor *HSInk(void);
UIColor *HSMuted(void);
UIColor *HSError(void);
UILabel *HSLabel(NSString *text, UIFontTextStyle style, UIColor *color);
UIButton *HSButton(NSString *title, NSString *symbol, NSString *key, id target, SEL action);
UITableViewCell *HSRow(UITableView *table, NSString *title, NSString *detail, NSString *symbol, NSString *key);

@interface HSRecorderHeader : UIView
@property (nonatomic, readonly) UILabel *clock, *status, *subtitle, *speed;
- (instancetype)initWithWidth:(CGFloat)width top:(CGFloat)top height:(CGFloat)screenHeight recording:(BOOL)recording;
- (void)plot:(NSArray<CLLocation *> *)fixes;
@end

@interface HSRoutePreview : UIView
@property (nonatomic, copy) NSArray<CLLocation *> *points;
@property (nonatomic, strong) CLLocation *position;
@property (nonatomic) BOOL alarm;
@end
