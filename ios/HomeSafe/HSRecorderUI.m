#import "HSRecorderUI.h"
#import <CoreGraphics/CoreGraphics.h>
#include <math.h>

static UIColor *rgb(unsigned v) {
    return [UIColor colorWithRed:(v >> 16)/255. green:((v >> 8)&255)/255. blue:(v&255)/255. alpha:1];
}
static UIColor *adaptive(unsigned light, unsigned dark) {
    return [UIColor colorWithDynamicProvider:^UIColor *(UITraitCollection *traits) {
        return rgb(traits.userInterfaceStyle == UIUserInterfaceStyleDark ? dark : light);
    }];
}

// Home Safe's Signal palette from RouteGuardTheme.kt.
UIColor *HSBlue(void) { return rgb(0x164EC9); }
UIColor *HSAccent(void) { return adaptive(0x164EC9, 0xADC7FF); }
UIColor *HSInk(void) { return adaptive(0x101E38, 0xF5F8FF); }
UIColor *HSMuted(void) { return adaptive(0x455773, 0xB7C9EA); }
UIColor *HSError(void) { return adaptive(0xB42038, 0xFFB2BB); }

UILabel *HSLabel(NSString *text, UIFontTextStyle style, UIColor *color) {
    UILabel *label = [UILabel new];
    label.font = [UIFont preferredFontForTextStyle:style];
    label.adjustsFontForContentSizeCategory = YES;
    label.textColor = color;
    label.numberOfLines = 0;
    label.text = text;
    return label;
}

UIButton *HSButton(NSString *title, NSString *symbol, NSString *key, id target, SEL action) {
    UIButtonConfiguration *config = [UIButtonConfiguration filledButtonConfiguration];
    config.title = title;
    config.image = [UIImage systemImageNamed:symbol];
    config.imagePadding = 9;
    config.baseForegroundColor = UIColor.whiteColor;
    config.baseBackgroundColor = [key isEqual:@"stop"] ? rgb(0xB42038) : HSBlue();
    config.cornerStyle = UIButtonConfigurationCornerStyleLarge;
    config.buttonSize = UIButtonConfigurationSizeLarge;
    UIButton *button = [UIButton buttonWithConfiguration:config primaryAction:nil];
    button.accessibilityIdentifier = key;
    [button addTarget:target action:action forControlEvents:UIControlEventTouchUpInside];
    return button;
}

UITableViewCell *HSRow(UITableView *table, NSString *title, NSString *detail, NSString *symbol, NSString *key) {
    NSString *reuseID = detail ? @"details" : @"action";
    UITableViewCell *cell = [table dequeueReusableCellWithIdentifier:reuseID];
    if (!cell) cell = [[UITableViewCell alloc] initWithStyle:detail ? UITableViewCellStyleSubtitle : UITableViewCellStyleDefault reuseIdentifier:reuseID];
    UIListContentConfiguration *config = detail ? [UIListContentConfiguration subtitleCellConfiguration] : [UIListContentConfiguration cellConfiguration];
    config.text = title;
    config.secondaryText = detail;
    config.textProperties.color = HSInk();
    config.textProperties.font = [UIFont preferredFontForTextStyle:UIFontTextStyleHeadline];
    config.secondaryTextProperties.color = HSMuted();
    config.secondaryTextProperties.font = [UIFont preferredFontForTextStyle:UIFontTextStyleSubheadline];
    config.secondaryTextProperties.numberOfLines = 0;
    config.textToSecondaryTextVerticalPadding = 4;
    config.image = symbol ? [UIImage systemImageNamed:symbol] : nil;
    config.imageProperties.tintColor = HSAccent();
    if (symbol) config.imageProperties.reservedLayoutSize = CGSizeMake(26, 26);
    cell.contentConfiguration = config;
    cell.accessoryView = nil;
    cell.accessoryType = UITableViewCellAccessoryDisclosureIndicator;
    cell.selectionStyle = UITableViewCellSelectionStyleDefault;
    cell.accessibilityIdentifier = key;
    cell.tintColor = HSAccent();
    return cell;
}

static void circle(CGPoint center, CGFloat radius, UIColor *color) {
    [color setFill];
    [[UIBezierPath bezierPathWithOvalInRect:CGRectMake(center.x-radius, center.y-radius, 2*radius, 2*radius)] fill];
}

static void line(UIBezierPath *path, CGFloat width, UIColor *color) {
    path.lineJoinStyle = kCGLineJoinRound;
    path.lineCapStyle = kCGLineCapRound;
    path.lineWidth = width;
    [color setStroke];
    [path stroke];
}

// Same 24-point shield and house as Android's ic_home_mark.xml.
static void shield(CGFloat x, CGFloat y) {
    UIBezierPath *p = [UIBezierPath bezierPath];
    [p moveToPoint:CGPointMake(12,1)]; [p addLineToPoint:CGPointMake(22,4.7)]; [p addLineToPoint:CGPointMake(22,10.1)];
    [p addCurveToPoint:CGPointMake(12,23.25) controlPoint1:CGPointMake(22,16) controlPoint2:CGPointMake(17.5,20.65)];
    [p addCurveToPoint:CGPointMake(2,10.1) controlPoint1:CGPointMake(6.5,20.65) controlPoint2:CGPointMake(2,16)];
    [p addLineToPoint:CGPointMake(2,4.7)]; [p closePath];
    [p moveToPoint:CGPointMake(6.3,10.3)];
    CGPoint roof[] = {{12,5.6},{17.7,10.3},{16.5,10.3},{16.5,16.1},{13.5,16.1},{13.5,12.3},{10.5,12.3},{10.5,16.1},{7.5,16.1},{7.5,10.3}};
    for (int i=0; i<10; i++) [p addLineToPoint:roof[i]];
    [p closePath];
    [p applyTransform:CGAffineTransformMakeTranslation(x,y)];
    p.usesEvenOddFillRule = YES;
    [UIColor.whiteColor setFill]; [p fill];
}

static void passenger(CGPoint at, double angle) {
    circle(at,32,[HSBlue() colorWithAlphaComponent:.14]);
    circle(at,20,UIColor.whiteColor);
    circle(at,17,HSBlue());
    if (angle < 0) { circle(at,5,UIColor.whiteColor); return; }
    UIBezierPath *p = [UIBezierPath bezierPath];
    [p moveToPoint:CGPointMake(0,-11)];
    [p addLineToPoint:CGPointMake(8,9)]; [p addLineToPoint:CGPointMake(0,5)];
    [p addLineToPoint:CGPointMake(-8,9)]; [p closePath];
    [p applyTransform:CGAffineTransformMakeRotation(angle*M_PI/180)];
    [p applyTransform:CGAffineTransformMakeTranslation(at.x,at.y)];
    [UIColor.whiteColor setFill]; [p fill];
}

// A decorative street illustration on setup only. No permission, tiles or saved GPS data needed.
static void drawIllustration(CGFloat w, CGFloat h) {
    CGContextRef context = UIGraphicsGetCurrentContext();
    CGContextSaveGState(context);
    CGFloat scale = w/390.;
    CGContextTranslateCTM(context, 0, (h-156*scale)/2);
    CGContextScaleCTM(context, scale, scale);
    [adaptive(0xE8EEF7,0x192C49) setFill]; UIRectFill(CGRectMake(0,-100,390,356));
    CGContextSaveGState(context);
    CGContextTranslateCTM(context, 195,78);
    CGContextRotateCTM(context,-.24);
    for (int i=-5; i<=4; i++) for (int j=-5; j<=4; j++) {
        CGFloat x = i*54, y = j*35;
        BOOL park = (i==-3 && j==-3) || (i==1 && j==1) || (i==2 && j==1) || (i==-1 && j==0);
        [adaptive(park ? 0xCDE9DA : ((i+j)%2 ? 0xE0E8F3 : 0xDCE5F1),park ? 0x19443F : 0x1D3455) setFill];
        [[UIBezierPath bezierPathWithRoundedRect:CGRectMake(x+2,y+2,50,31) cornerRadius:4] fill];
        if (!park) {
            [adaptive(0xCBD8EA,0x263F62) setFill];
            for (int n=0; n<3; n++) UIRectFill(CGRectMake(x+7+n*14,y+7,9,8+(n%2)*5));
        }
    }
    for (int i=-5; i<=5; i++) {
        [adaptive(0xFFFFFF,0x384E70) setFill];
        UIRectFill(CGRectMake(i*54-1.5,-190,3,380));
        UIRectFill(CGRectMake(-270,i*35-1.5,540,3));
    }
    CGContextRestoreGState(context);
    UIBezierPath *river = [UIBezierPath bezierPath];
    [river moveToPoint:CGPointMake(315,-70)];
    [river addCurveToPoint:CGPointMake(432,210) controlPoint1:CGPointMake(403,75) controlPoint2:CGPointMake(297,76)];
    line(river,32,adaptive(0xC7E6DC,0x26504F)); line(river,21,adaptive(0xA9D6F5,0x214C76));
    UIBezierPath *cross = [UIBezierPath bezierPath];
    [cross moveToPoint:CGPointMake(-10,24)]; [cross addLineToPoint:CGPointMake(111,64)];
    [cross addLineToPoint:CGPointMake(147,121)]; [cross addLineToPoint:CGPointMake(300,100)];
    [cross addLineToPoint:CGPointMake(401,73)];
    line(cross,11,adaptive(0xD1DCEB,0x203355)); line(cross,8,adaptive(0xFFFFFF,0x425E7F));
    UIBezierPath *route = [UIBezierPath bezierPath];
    [route moveToPoint:CGPointMake(-5,137)]; [route addLineToPoint:CGPointMake(66,120)];
    [route addLineToPoint:CGPointMake(60,89)]; [route addLineToPoint:CGPointMake(119,75)];
    [route addLineToPoint:CGPointMake(130,95)]; [route addLineToPoint:CGPointMake(216,74)];
    [route addLineToPoint:CGPointMake(234,32)]; [route addLineToPoint:CGPointMake(286,19)];
    [route addLineToPoint:CGPointMake(311,46)]; [route addLineToPoint:CGPointMake(319,85)];
    line(route,10,UIColor.whiteColor); line(route,5,HSBlue());
    passenger(CGPointMake(186,81),76);
    circle(CGPointMake(319,85),8,UIColor.whiteColor); circle(CGPointMake(319,85),5,rgb(0x101E38));
    CGContextRestoreGState(context);
}

// Use the same offline projection as the Android saved-route view. Fit the trace, with north up.
static void drawTrack(NSArray<CLLocation *> *fixes, CGFloat w, CGFloat h) {
    [adaptive(0xE9EDF4,0x142541) setFill]; UIRectFill(CGRectMake(0,0,w,h));
    for (int x=0; x<w; x+=17) for (int y=0; y<h; y+=17)
        circle(CGPointMake(x,y),1,[HSMuted() colorWithAlphaComponent:.22]);
    if (!fixes.count) return;
    CLLocationCoordinate2D origin = fixes.firstObject.coordinate;
    double k = cos(origin.latitude * M_PI / 180);
    CGPoint (^project)(CLLocation *) = ^CGPoint(CLLocation *p) {
        return CGPointMake(remainder(p.coordinate.longitude-origin.longitude,360)*k, origin.latitude-p.coordinate.latitude);
    };
    CGRect box = CGRectZero;
    for (CLLocation *fix in fixes) {
        CGPoint p = project(fix);
        box = CGRectUnion(box, CGRectMake(p.x,p.y,0,0));
    }
    CGFloat scale = MIN((w-72)/MAX(.00025,box.size.width), (h-72)/MAX(.00025,box.size.height));
    UIBezierPath *route = [UIBezierPath bezierPath];
    CGPoint last = CGPointZero;
    CLLocation *previous = nil;
    for (CLLocation *fix in fixes) {
        CGPoint p = project(fix);
        last = CGPointMake(w/2+(p.x-CGRectGetMidX(box))*scale,h/2+(p.y-CGRectGetMidY(box))*scale);
        if (!previous || [fix.timestamp timeIntervalSinceDate:previous.timestamp] > 8) [route moveToPoint:last];
        else [route addLineToPoint:last];
        if (!previous) { circle(last,9,UIColor.whiteColor); circle(last,6,HSBlue()); }
        previous = fix;
    }
    line(route,9,UIColor.whiteColor); line(route,5,HSBlue());
    passenger(last, fixes.lastObject.course);
}

@implementation HSRecorderHeader {
    CGFloat _top, _mapY;
    BOOL _recording;
    NSArray<CLLocation *> *_fixes;
}

- (instancetype)initWithWidth:(CGFloat)w top:(CGFloat)top height:(CGFloat)screenHeight recording:(BOOL)recording {
    BOOL compact = screenHeight < 760;
    CGFloat y = top + (compact ? 46 : 52);
    CGFloat mapY = y + (compact ? 80 : 98);
    CGFloat h = mapY + (compact ? 119 : MIN(262,MAX(158,screenHeight-645)));
    if (!(self = [super initWithFrame:CGRectMake(0,0,w,h)])) return nil;
    _recording = recording;
    _top = top; _mapY = mapY;
    self.backgroundColor = rgb(0x103893);
    UILabel *brand = HSLabel(@"Home Safe", UIFontTextStyleHeadline, UIColor.whiteColor);
    brand.frame = CGRectMake(50,top,w*.46,y-top);
    [self addSubview:brand];
    _status = HSLabel(recording ? @"Finding GPS" : @"Offline", UIFontTextStyleFootnote, UIColor.whiteColor);
    _status.textAlignment = NSTextAlignmentRight;
    _status.frame = CGRectMake(w-145,top,124,y-top);
    [self addSubview:_status];
    _clock = HSLabel(recording ? @"00:00:00" : @"Drive recorder", UIFontTextStyleLargeTitle, UIColor.whiteColor);
    CGFloat fontSize = MIN(compact ? 31 : 36, _clock.font.pointSize);
    _clock.font = recording ? [UIFont monospacedDigitSystemFontOfSize:fontSize weight:UIFontWeightBold] :
                              [UIFont systemFontOfSize:fontSize weight:UIFontWeightBold];
    _clock.frame = CGRectMake(20,y+(compact?6:11),w-(recording ? 118:40),43);
    [self addSubview:_clock];
    _subtitle = HSLabel(recording ? @"Recording drive" : @"Recording only · No safety alerts", UIFontTextStyleSubheadline, UIColor.whiteColor);
    _subtitle.frame = CGRectMake(21,y+(compact?46:55),w-(recording?106:42),25);
    [self addSubview:_subtitle];
    if (recording) {
        CGFloat mid = (mapY+y)/2;
        _speed = HSLabel(@"—",UIFontTextStyleTitle2,UIColor.whiteColor);
        _speed.font = [UIFont monospacedDigitSystemFontOfSize:24 weight:UIFontWeightBold];
        _speed.textAlignment = NSTextAlignmentCenter;
        _speed.frame = CGRectMake(w-81,mid-23,60,29);
        [self addSubview:_speed];
        UILabel *unit = HSLabel(@"km/h",UIFontTextStyleCaption1,UIColor.whiteColor);
        unit.frame = CGRectMake(w-81,mid+5,60,17);
        unit.textAlignment = NSTextAlignmentCenter;
        [self addSubview:unit];
    }
    for (UILabel *label in self.subviews) {
        label.numberOfLines = 1;
        label.adjustsFontSizeToFitWidth = YES;
        label.minimumScaleFactor = .65;
    }
    if (!recording) {
        UILabel *example = HSLabel(@"Sample route", UIFontTextStyleCaption2, HSMuted());
        example.frame = CGRectMake(14,mapY+12,94,24);
        example.textAlignment = NSTextAlignmentCenter;
        example.backgroundColor = UIColor.systemBackgroundColor;
        example.clipsToBounds = YES;
        example.layer.cornerRadius = 8;
        example.adjustsFontSizeToFitWidth = YES;
        example.numberOfLines = 1;
        [self addSubview:example];
    }
    return self;
}

- (void)plot:(NSArray<CLLocation *> *)fixes {
    _fixes = [fixes copy];
    [self setNeedsDisplay];
}

- (void)drawRect:(CGRect)rect {
    CGFloat w = self.bounds.size.width, h = self.bounds.size.height;
    CGContextRef c = UIGraphicsGetCurrentContext();
    CGContextSaveGState(c);
    CGContextClipToRect(c,self.bounds);
    CGColorSpaceRef space = CGColorSpaceCreateDeviceRGB();
    CGFloat colors[] = {16./255,56./255,147./255,1, 21./255,84./255,206./255,1};
    CGGradientRef gradient = CGGradientCreateWithColorComponents(space,colors,NULL,2);
    CGContextDrawLinearGradient(c,gradient,CGPointZero,CGPointMake(w,_mapY),kCGGradientDrawsAfterEndLocation);
    CGGradientRelease(gradient); CGColorSpaceRelease(space);
    UIBezierPath *lines = [UIBezierPath bezierPath];
    for (int i=0; i<16; i++) for (int n=0; n<=88; n++) {
        double a = 2*M_PI*n/88, r = (52+i*11)*(1+.04*sin(4*a+i*.09)+.126*cos(3*a));
        CGPoint p = CGPointMake(.94*w+1.14*r*cos(a),1.25*_mapY+r*sin(a));
        if (n == 0) [lines moveToPoint:p]; else [lines addLineToPoint:p];
    }
    line(lines,.8,[UIColor.whiteColor colorWithAlphaComponent:.09]);
    CGFloat border = CGRectGetMaxY(_status.frame);
    shield(20,(_top+border)/2-12);
    [[UIColor.whiteColor colorWithAlphaComponent:.22] setFill];
    UIRectFill(CGRectMake(20,border,w-40,1));
    if (_recording) {
        CGPoint center = CGPointMake(w-51,(border+_mapY)/2);
        circle(center,32,[UIColor.whiteColor colorWithAlphaComponent:.12]);
        line([UIBezierPath bezierPathWithOvalInRect:CGRectMake(center.x-32,center.y-32,64,64)],1,[UIColor.whiteColor colorWithAlphaComponent:.38]);
    }
    CGContextTranslateCTM(c,0,_mapY);
    [[UIBezierPath bezierPathWithRoundedRect:CGRectMake(0,0,w,h-_mapY)
                           byRoundingCorners:UIRectCornerTopLeft|UIRectCornerTopRight cornerRadii:CGSizeMake(22,22)] addClip];
    if (_recording) drawTrack(_fixes,w,h-_mapY);
    else drawIllustration(w,h-_mapY);
    CGContextRestoreGState(c);
}
@end

@implementation HSRoutePreview
- (void)drawRect:(CGRect)rect {
    CGFloat w = self.bounds.size.width, h = self.bounds.size.height;
    [adaptive(0xE9EFF9,0x142541) setFill]; UIRectFill(self.bounds);
    for (int x=0; x<w; x+=16) for (int y=0; y<h; y+=16)
        circle(CGPointMake(x,y),1,[HSMuted() colorWithAlphaComponent:.20]);
    if (_points.count < 2) return;
    CLLocationCoordinate2D center = _points.firstObject.coordinate;
    double k = cos(center.latitude * M_PI / 180.);
    CGPoint (^project)(CLLocation *) = ^CGPoint(CLLocation *p) {
        return CGPointMake((p.coordinate.longitude-center.longitude)*k, center.latitude-p.coordinate.latitude);
    };
    CGRect bounds = CGRectZero;
    for (CLLocation *p in _points) {
        CGPoint q = project(p);
        bounds = CGRectUnion(bounds,CGRectMake(q.x,q.y,0,0));
    }
    if (_position) {
        CGPoint q = project(_position);
        bounds = CGRectUnion(bounds,CGRectMake(q.x,q.y,0,0));
    }
    CGFloat scale = MIN((w-66)/MAX(.00025,bounds.size.width),(h-66)/MAX(.00025,bounds.size.height));
    CGPoint (^pixel)(CLLocation *) = ^CGPoint(CLLocation *p) {
        CGPoint q = project(p);
        return CGPointMake(w/2+(q.x-CGRectGetMidX(bounds))*scale,h/2+(q.y-CGRectGetMidY(bounds))*scale);
    };
    UIBezierPath *route = [UIBezierPath bezierPath];
    [route moveToPoint:pixel(_points.firstObject)];
    for (CLLocation *p in _points) [route addLineToPoint:pixel(p)];
    line(route,9,UIColor.whiteColor); line(route,5,HSBlue());
    CGPoint finish = pixel(_points.lastObject);
    circle(finish,10,UIColor.whiteColor); circle(finish,7,rgb(0x101E38));
    if (_position) {
        CGPoint here = pixel(_position);
        UIColor *color = _alarm ? HSError() : HSBlue();
        circle(here,19,[color colorWithAlphaComponent:.15]);
        circle(here,11,UIColor.whiteColor); circle(here,8,color); circle(here,3,UIColor.whiteColor);
    }
}
@end
