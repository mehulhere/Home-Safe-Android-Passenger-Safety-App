#import "HSModeController.h"
#import "HSSafetyController.h"
#import "HSRecorderViewController.h"
#import "HSRecorderUI.h"

@implementation HSModeController {
    UIScrollView *_scroll;
    CGSize _size;
    CGFloat _top;
}

- (void)viewDidLoad {
    [super viewDidLoad];
    self.view.backgroundColor = UIColor.systemGroupedBackgroundColor;
    _scroll = [[UIScrollView alloc] initWithFrame:self.view.bounds];
    _scroll.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
    _scroll.contentInsetAdjustmentBehavior = UIScrollViewContentInsetAdjustmentNever;
    [self.view addSubview:_scroll];
    [NSNotificationCenter.defaultCenter addObserver:self selector:@selector(refresh:) name:UIContentSizeCategoryDidChangeNotification object:nil];
}

- (void)viewWillAppear:(BOOL)animated {
    [super viewWillAppear:animated];
    [self.navigationController setNavigationBarHidden:YES animated:NO];
}

- (void)refresh:(NSNotification *)note { _size = CGSizeZero; [self.view setNeedsLayout]; }

- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    CGSize size = self.view.bounds.size;
    CGFloat top = self.view.safeAreaInsets.top;
    if (CGSizeEqualToSize(_size,size) && _top == top) return;
    _size = size; _top = top;
    for (UIView *item in _scroll.subviews.copy) if (item.tag == 10) [item removeFromSuperview];
    CGFloat w = MIN(530, size.width - 40), x = (size.width - w)/2;
    CGFloat y = MAX(22,top) + (size.height < 700 ? 16 : 38);
    UIImageView *icon = [[UIImageView alloc] initWithImage:[UIImage systemImageNamed:@"house.fill"]];
    icon.tintColor = HSAccent(); icon.contentMode = UIViewContentModeScaleAspectFit;
    icon.frame = CGRectMake(x,y,30,30); icon.tag = 10; [_scroll addSubview:icon];
    UILabel *brand = HSLabel(@"HomeSafe",UIFontTextStyleTitle2,HSInk());
    brand.font = [UIFont boldSystemFontOfSize:23];
    brand.frame = CGRectMake(x+39,y-2,w-39,34); brand.tag = 10; [_scroll addSubview:brand];
    y += size.height < 700 ? 48 : 66;
    UILabel *heading = HSLabel(@"Choose a mode",UIFontTextStyleLargeTitle,HSInk());
    heading.font = [UIFont boldSystemFontOfSize:MIN(35,w/8.3)];
    heading.frame = CGRectMake(x,y,w,46); heading.tag = 10; [_scroll addSubview:heading];
    y += 62;
    for (int i=0;i<2;i++) {
        UIControl *card = [UIControl new];
        card.tag = 10;
        card.backgroundColor = i ? UIColor.secondarySystemGroupedBackgroundColor : HSBlue();
        card.layer.cornerRadius = 22;
        NSString *title = i ? @"Drive recorder" : @"Passenger safety";
        NSString *body = i ? @"Save GPS and optional motion data on this iPhone. No alarms or contact alerts." :
            @"Plan a Delhi NCR trip and get a local alarm for a sustained detour. SMS is unavailable.";
        NSString *action = i ? @"Record a drive" : @"Plan a trip";
        card.accessibilityIdentifier = i ? @"recorder-mode" : @"safety-mode";
        card.isAccessibilityElement = YES;
        card.accessibilityLabel = [NSString stringWithFormat:@"%@. %@ %@",title,body,action];
        card.accessibilityTraits = UIAccessibilityTraitButton;
        [card addTarget:self action:@selector(choose:) forControlEvents:UIControlEventTouchUpInside];
        UIColor *ink = i ? HSInk() : UIColor.whiteColor;
        UIColor *tint = i ? HSAccent() : UIColor.whiteColor;
        UIImageView *symbol = [[UIImageView alloc] initWithImage:[UIImage systemImageNamed:i ? @"car.fill" : @"shield"]];
        symbol.contentMode = UIViewContentModeScaleAspectFit; symbol.tintColor = tint;
        symbol.frame = CGRectMake(20,21,26,28); [card addSubview:symbol];
        UILabel *name = HSLabel(title,UIFontTextStyleTitle2,ink);
        name.font = [UIFont boldSystemFontOfSize:MIN(24,w/13.)];
        name.frame = CGRectMake(56,18,w-70,34); name.adjustsFontSizeToFitWidth = YES; name.numberOfLines = 1;
        [card addSubview:name];
        UILabel *detail = HSLabel(body,UIFontTextStyleBody,ink);
        CGFloat h = ceil([detail sizeThatFits:CGSizeMake(w-40,1500)].height)+3;
        detail.frame = CGRectMake(20,61,w-40,h); [card addSubview:detail];
        UILabel *cta = HSLabel(action,UIFontTextStyleHeadline,tint);
        CGFloat line = MAX(28,ceil([cta sizeThatFits:CGSizeMake(w-76,500)].height)+2);
        cta.frame = CGRectMake(20,79+h,w-76,line); [card addSubview:cta];
        UIImageView *arrow = [[UIImageView alloc] initWithImage:[UIImage systemImageNamed:@"arrow.right"]];
        arrow.contentMode = UIViewContentModeScaleAspectFit; arrow.tintColor = tint;
        arrow.frame = CGRectMake(w-44,79+h,24,line); [card addSubview:arrow];
        card.frame = CGRectMake(x,y,w,98+h+line);
        [_scroll addSubview:card]; y += card.frame.size.height + 16;
    }
    _scroll.contentSize = CGSizeMake(size.width,y+24+self.view.safeAreaInsets.bottom);
}

- (void)choose:(UIControl *)sender {
    BOOL safety = [sender.accessibilityIdentifier isEqual:@"safety-mode"] || [HSSafetyController hasPendingTrip];
    UIViewController *next = safety ? (UIViewController *)[HSSafetyController new] : [HSRecorderViewController new];
    [self.navigationController setViewControllers:@[next] animated:NO];
}
@end
