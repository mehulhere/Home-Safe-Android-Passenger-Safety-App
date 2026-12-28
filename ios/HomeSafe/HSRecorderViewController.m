#import "HSRecorderViewController.h"
#import "HSDriveLibrary.h"
#import "HSModeController.h"
#import "HSDrive.h"
#import "HSRecorderUI.h"
#import <TargetConditionals.h>

@interface HSRecorderViewController () <CLLocationManagerDelegate, UITableViewDelegate, UITableViewDataSource>
@end

@implementation HSRecorderViewController {
    UITableView *_table;
    HSRecorderHeader *_header;
    UILabel *_stats, *_marked;
    CLLocationManager *_gps;
    HSDrive *_drive;
    NSTimer *_timer;
    NSString *_notice, *_reference;
    NSArray *_saved;
    NSMutableArray<CLLocation *> *_trace;
    BOOL _consent, _high, _pending, _sensorLimitReached;
    NSInteger _lastCheckpoint;
    NSTimeInterval _latestFix;
    CGFloat _top;
    CGSize _size;
}

- (UIStatusBarStyle)preferredStatusBarStyle { return UIStatusBarStyleLightContent; }

- (void)viewDidLoad {
    [super viewDidLoad];
    self.title = @"Recorder";
    self.view.backgroundColor = UIColor.systemBackgroundColor;
    _table = [[UITableView alloc] initWithFrame:self.view.bounds style:UITableViewStylePlain];
    _table.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
    _table.contentInsetAdjustmentBehavior = UIScrollViewContentInsetAdjustmentNever;
    _table.dataSource = self;
    _table.delegate = self;
    _table.backgroundColor = UIColor.systemBackgroundColor;
    _table.tintColor = HSAccent();
    _table.separatorInset = UIEdgeInsetsMake(0,60,0,20);
    _table.sectionHeaderTopPadding = 0;
    [self.view addSubview:_table];
    _consent = [NSUserDefaults.standardUserDefaults boolForKey:@"allowDrives"];
    _high = _consent && [NSUserDefaults.standardUserDefaults boolForKey:@"allowMotion"];
    [HSDrive removeTemporaryExports];
    NSNotificationCenter *center = NSNotificationCenter.defaultCenter;
    [center addObserver:self selector:@selector(checkpoint:) name:UIApplicationDidEnterBackgroundNotification object:nil];
    [center addObserver:self selector:@selector(checkpoint:) name:UIApplicationWillTerminateNotification object:nil];
    [center addObserver:self selector:@selector(resume:) name:UIApplicationDidBecomeActiveNotification object:nil];
    [center addObserver:self selector:@selector(resize:) name:UIContentSizeCategoryDidChangeNotification object:nil];
}

- (void)viewWillAppear:(BOOL)animated {
    [super viewWillAppear:animated];
    [self.navigationController setNavigationBarHidden:YES animated:animated];
    [self render];
}

- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    if (!CGSizeEqualToSize(_size,self.view.bounds.size) || _top != self.view.safeAreaInsets.top) [self render];
}

- (void)resize:(NSNotification *)note { [self render]; }

- (void)render {
    _top = self.view.safeAreaInsets.top;
    _size = self.view.bounds.size;
    if (_size.width < 1) return;
    if (!_drive) {
        _saved = HSDrive.recordings;
        if (_reference) {
            NSString *valid = nil;
            for (NSDictionary *entry in _saved) {
                if ([entry[@"id"] isEqual:_reference] && [entry[@"label"] isEqual:@"FollowedRoute"]) valid = _reference;
            }
            _reference = valid;
        }
    }
    _header = [[HSRecorderHeader alloc] initWithWidth:_size.width top:MAX(20,_top)
                                            height:_size.height recording:_drive != nil];
    if (_drive) {
        _header.subtitle.text = _drive.highFidelity ? @"Recording · High fidelity" : @"Recording · Standard GPS";
        [_header plot:_trace];
    }
    _table.tableHeaderView = _header;
    _table.tableFooterView = [self controls];
    [_table reloadData];
    _table.contentOffset = CGPointZero;
    if (_drive) [self updateStats];
}

- (NSInteger)tableView:(UITableView *)table numberOfRowsInSection:(NSInteger)section {
    return _drive ? (_drive.highFidelity ? 1 : 0) : (_reference ? 4 : 3);
}

- (CGFloat)tableView:(UITableView *)table heightForRowAtIndexPath:(NSIndexPath *)index {
    CGFloat font = [UIFont preferredFontForTextStyle:UIFontTextStyleSubheadline].lineHeight;
    return 24 + [UIFont preferredFontForTextStyle:UIFontTextStyleHeadline].lineHeight +
        (index.row == 2 || _drive ? 1 : (font > 21 ? 3 : 2))*font;
}

- (UITableViewCell *)tableView:(UITableView *)table cellForRowAtIndexPath:(NSIndexPath *)index {
    if (index.row == 2) {
        NSString *detail = _saved.count ? [NSString stringWithFormat:@"%lu recorded · Review or export",(unsigned long)_saved.count] : @"Review and export your drives";
        return HSRow(table,@"Saved drives",detail,@"clock.arrow.circlepath",@"library");
    }
    if (index.row == 3) return HSRow(table,@"Repeat selected route",@"Tap to clear the reference",@"repeat",@"clear");
    BOOL motion = _drive || index.row == 1;
    NSString *title = motion ? (_consent ? @"High fidelity" : @"Optional high fidelity") :
                                (_consent ? @"Allow trip recording" : @"Private GPS log");
    NSString *detail = motion ? (_drive ? @"Turn off to keep GPS only" : @"Add motion, compass and pressure data when available.") :
        @"Save your route, time and speed, even while locked.";
    UITableViewCell *cell = HSRow(table,title,detail,motion ? @"waveform" : @"location.fill",nil);
    if (!_consent) {
        cell.accessoryType = UITableViewCellAccessoryNone;
        cell.selectionStyle = UITableViewCellSelectionStyleNone;
        return cell;
    }
    UISwitch *toggle = [UISwitch new];
    toggle.accessibilityIdentifier = _drive ? @"standard" : motion ? @"high" : @"consent";
    toggle.accessibilityLabel = title;
    toggle.accessibilityHint = detail;
    toggle.onTintColor = HSBlue();
    toggle.on = motion ? _high : _consent;
    toggle.enabled = !_pending && (!motion || _consent);
    [toggle addTarget:self action:@selector(toggle:) forControlEvents:UIControlEventValueChanged];
    cell.accessoryType = UITableViewCellAccessoryNone;
    cell.accessoryView = toggle;
    cell.selectionStyle = UITableViewCellSelectionStyleNone;
    return cell;
}

- (void)tableView:(UITableView *)table didSelectRowAtIndexPath:(NSIndexPath *)index {
    [table deselectRowAtIndexPath:index animated:YES];
    if (_pending || _drive) return;
    if (index.row == 2) [self showLibrary:nil];
    if (index.row == 3) { _reference = nil; [self render]; }
}

- (void)toggle:(UISwitch *)sender {
    if (_pending) return;
    if ([sender.accessibilityIdentifier isEqual:@"consent"]) {
        _consent = sender.on;
        if (!_consent) _high = NO;
    } else {
        _high = _consent && sender.on;
        if (_drive && !_high) {
            [_drive stopMotion];
            [_gps stopUpdatingHeading];
            _notice = @"Motion stopped. GPS recording continues.";
        }
    }
    [NSUserDefaults.standardUserDefaults setBool:_consent forKey:@"allowDrives"];
    [NSUserDefaults.standardUserDefaults setBool:_high forKey:@"allowMotion"];
    [self render];
}

- (UIView *)controls {
    CGFloat w = _size.width - 40, y = 14;
    UIView *footer = [UIView new];
    footer.backgroundColor = UIColor.systemBackgroundColor;
    if (_notice) {
        UILabel *notice = HSLabel(_notice,UIFontTextStyleSubheadline,_drive ? HSMuted() : HSError());
        CGFloat height = ceil([notice sizeThatFits:CGSizeMake(w,1000)].height);
        notice.frame = CGRectMake(20,y,w,height);
        [footer addSubview:notice]; y += height + 12;
    }
    if (_drive) {
        _stats = HSLabel(@"",UIFontTextStyleSubheadline,HSInk());
        _stats.frame = CGRectMake(20,y,w,25);
        _stats.numberOfLines = 1;
        _stats.adjustsFontSizeToFitWidth = YES;
        [footer addSubview:_stats]; y += 34;
    }
    NSString *title = _drive ? @"Stop and save" : _pending ? @"Cancel location request" :
                      !_consent ? @"Allow trip recording" : _reference ? @"Start repeat" : @"Start drive";
    NSString *symbol = _drive ? @"stop.fill" : _pending ? @"xmark" : _consent ? @"play.fill" : @"lock.fill";
    NSString *key = _drive ? @"stop" : _pending ? @"cancel" : _consent ? @"start" : @"consent";
    UIButton *primary = HSButton(title, symbol, key, self, @selector(primary:));
    primary.frame = CGRectMake(20,y,w,56);
    [footer addSubview:primary]; y += 69;
    if (_drive) {
        _marked = HSLabel(@"Mark an event",UIFontTextStyleHeadline,HSInk());
        _marked.frame = CGRectMake(20,y,w,27);
        [footer addSubview:_marked]; y += 34;
        NSArray *titles = @[@"Moved phone", @"Vehicle turned", @"Left route", @"Rejoined", @"GPS jumped", @"Stopped"];
        NSArray *keys = @[@"PhoneMoved", @"Turn", @"OffRoute", @"Rejoined", @"GpsJump", @"Stopped"];
        NSArray *icons = @[@"iphone", @"arrow.uturn.right", @"arrow.up.right", @"arrow.uturn.left", @"location.slash", @"stop.circle"];
        BOOL large = [UIFont preferredFontForTextStyle:UIFontTextStyleBody].pointSize > 19;
        for (NSInteger i=0; i<6; i+=large ? 1 : 2) {
            UIStackView *row = [UIStackView new];
            row.axis = UILayoutConstraintAxisHorizontal;
            row.spacing = 9;
            row.distribution = UIStackViewDistributionFillEqually;
            row.frame = CGRectMake(20,y,w,46);
            for (NSInteger j=i; j<i+(large?1:2); j++) {
                UIButtonConfiguration *config = [UIButtonConfiguration tintedButtonConfiguration];
                config.title = titles[j];
                config.image = [UIImage systemImageNamed:icons[j]];
                config.imagePadding = 5;
                config.baseForegroundColor = HSAccent();
                config.buttonSize = UIButtonConfigurationSizeSmall;
                config.cornerStyle = UIButtonConfigurationCornerStyleMedium;
                UIButton *button = [UIButton buttonWithConfiguration:config primaryAction:nil];
                button.accessibilityIdentifier = keys[j];
                [button addTarget:self action:@selector(mark:) forControlEvents:UIControlEventTouchUpInside];
                [row addArrangedSubview:button];
            }
            [footer addSubview:row]; y += 54;
        }
    }
    NSString *hint = _drive ? @"Passengers only. No safety alerts." :
        _high ? @"Uses more battery and up to 256 MB extra per drive. No automatic uploads." :
        @"Only drives you start are saved. Nothing uploads automatically.";
#if TARGET_OS_SIMULATOR
    if (!_drive) hint = [hint stringByAppendingString:@" Simulator data is excluded from training."];
#endif
    UILabel *note = HSLabel(hint,UIFontTextStyleFootnote,HSMuted());
    note.textAlignment = NSTextAlignmentCenter;
    CGFloat noteHeight = ceil([note sizeThatFits:CGSizeMake(w,1000)].height)+2;
    note.frame = CGRectMake(20,y,w,noteHeight);
    [footer addSubview:note];
    y += noteHeight + 8;
    if (!_drive && !_pending) {
        UIButton *modes = [UIButton buttonWithType:UIButtonTypeSystem];
        [modes setTitle:@"Change mode" forState:UIControlStateNormal];
        modes.accessibilityIdentifier = @"recorder-modes";
        modes.frame = CGRectMake(20,y,w,46);
        [modes addTarget:self action:@selector(changeMode) forControlEvents:UIControlEventTouchUpInside];
        [footer addSubview:modes];
        y += 46;
    }
    footer.frame = CGRectMake(0,0,_size.width,y+12+self.view.safeAreaInsets.bottom);
    return footer;
}

- (void)changeMode {
    if (!_drive && !_pending) [self.navigationController setViewControllers:@[[HSModeController new]] animated:NO];
}

- (void)mark:(UIButton *)button {
    if (!_drive) return;
    NSUInteger before = _drive.markers;
    [_drive mark:button.accessibilityIdentifier];
    if (_drive.markers == before) {
        _marked.text = @"Could not save marker.";
        return;
    }
    _marked.text = [NSString stringWithFormat:@"Marked %lu · %@", (unsigned long)_drive.markers, button.configuration.title];
}

- (void)primary:(UIButton *)sender {
    if (!_consent) {
        _consent = YES;
        _high = NO;
        [NSUserDefaults.standardUserDefaults setBool:YES forKey:@"allowDrives"];
        [NSUserDefaults.standardUserDefaults setBool:NO forKey:@"allowMotion"];
        [self render];
        return;
    }
    if (_drive) { _notice = nil; [self finish:NO]; return; }
    if (_pending) {
        _pending = NO;
        _gps.delegate = nil; _gps = nil;
    } else {
        _notice = nil;
        _pending = YES;
        _gps = [CLLocationManager new];
        _gps.delegate = self;
        if (_gps.authorizationStatus == kCLAuthorizationStatusNotDetermined) [_gps requestWhenInUseAuthorization];
        else [self locationManagerDidChangeAuthorization:_gps];
    }
    [self render];
}

- (void)showLibrary:(NSString *)identifier {
    HSDriveLibrary *library = [[HSDriveLibrary alloc] initWithStyle:UITableViewStyleInsetGrouped];
    __weak HSRecorderViewController *owner = self;
    library.repeatDrive = ^(NSString *key) {
        HSRecorderViewController *recorder = owner;
        if (recorder) recorder->_reference = key;
    };
    UINavigationController *nav = self.navigationController;
    [nav pushViewController:library animated:identifier == nil];
    if (identifier) [library review:identifier notice:_notice];
    _notice = nil;
}

- (void)locationManagerDidChangeAuthorization:(CLLocationManager *)manager {
    if (manager != _gps || !_consent || (!_pending && !_drive)) return;
    CLAuthorizationStatus status = manager.authorizationStatus;
    if (status == kCLAuthorizationStatusNotDetermined && !_drive) return;
    if ((status != kCLAuthorizationStatusAuthorizedAlways && status != kCLAuthorizationStatusAuthorizedWhenInUse)
            || manager.accuracyAuthorization != CLAccuracyAuthorizationFullAccuracy) {
        _pending = NO;
        _notice = @"Enable Precise Location for Home Safe in Settings to record a drive.";
        if (_drive) [self finish:YES];
        else { _gps.delegate = nil; _gps = nil; [self render]; }
        return;
    }
    if (!_pending || _drive) return;
    _pending = NO;
    _drive = [[HSDrive alloc] initHighFidelity:_high reference:_reference];
    if (!_drive) {
        _notice = @"Could not create a private recording. Check available space.";
        _gps.delegate = nil; _gps = nil; [self render]; return;
    }
    _reference = nil;
    _trace = [NSMutableArray array];
    _sensorLimitReached = NO;
    _lastCheckpoint = 0;
    _latestFix = -1;
    manager.desiredAccuracy = kCLLocationAccuracyBestForNavigation;
    manager.distanceFilter = kCLDistanceFilterNone;
    manager.activityType = CLActivityTypeAutomotiveNavigation;
    manager.pausesLocationUpdatesAutomatically = NO;
    manager.allowsBackgroundLocationUpdates = YES;
    manager.showsBackgroundLocationIndicator = YES;
    [manager startUpdatingLocation];
    if (_high && CLLocationManager.headingAvailable) {
        manager.headingFilter = kCLHeadingFilterNone;
        [manager startUpdatingHeading];
    }
    _timer = [NSTimer scheduledTimerWithTimeInterval:1 target:self selector:@selector(tick:) userInfo:nil repeats:YES];
    [self render];
}

- (void)locationManager:(CLLocationManager *)manager didUpdateLocations:(NSArray<CLLocation *> *)locations {
    if (manager != _gps || !_drive) return;
    NSUInteger oldCount = _drive.fixes;
    for (CLLocation *location in locations) {
        NSUInteger before = _drive.fixes;
        [_drive addLocation:location];
        if (_drive.fixes > before) {
            [_trace addObject:location];
            if (_trace.count > 512) [_trace removeObjectAtIndex:0];
            _latestFix = _drive.duration + location.timestamp.timeIntervalSinceNow;
        }
    }
    if (_drive.fixes != oldCount) [_header plot:_trace];
    [self updateStats];
}
- (void)locationManager:(CLLocationManager *)manager didUpdateHeading:(CLHeading *)heading {
    if (manager == _gps) [_drive addHeading:heading];
}
- (void)locationManager:(CLLocationManager *)manager didFailWithError:(NSError *)error {
    if (manager != _gps || !_drive) return;
    if (error.code == kCLErrorDenied) { _notice = @"Location access lost. Recording stopped."; [self finish:YES]; }
    else _header.status.text = @"GPS unavailable";
}
- (void)updateStats {
    NSInteger seconds = (NSInteger)_drive.duration;
    _header.clock.text = [NSString stringWithFormat:@"%02ld:%02ld:%02ld",(long)(seconds/3600),(long)((seconds/60)%60),(long)(seconds%60)];
    _stats.text = [NSString stringWithFormat:@"%lu GPS fixes   ·   %lu samples",(unsigned long)_drive.fixes,(unsigned long)_drive.sensorCount];
    CLLocation *fix = _trace.lastObject;
    BOOL fresh = fix && _drive.duration - _latestFix <= 8;
    _header.status.text = fresh ? [NSString stringWithFormat:@"GPS · ±%.0f m",fix.horizontalAccuracy] : fix ? @"GPS gap" : @"Finding GPS";
    _header.speed.text = fresh && fix.speed >= 0 ? [NSString stringWithFormat:@"%.0f",fix.speed*3.6] : @"—";
}
- (void)tick:(NSTimer *)timer {
    if (!_drive) return;
    if (_drive.failed) { [self finish:YES]; return; }
    if (_drive.duration >= 8*3600) { _notice = @"Saved at the eight-hour limit."; [self finish:NO]; return; }
    if (_high && !_sensorLimitReached && !_drive.highFidelity) {
        [_drive stopMotion]; [_gps stopUpdatingHeading];
        _sensorLimitReached = YES;
        _notice = @"Sensor limit reached. GPS recording continues.";
        [self render];
    }
    if (_drive.duration-_lastCheckpoint >= 5) [self checkpoint:nil];
    if (_drive) [self updateStats];
}
- (void)checkpoint:(NSNotification *)notification {
    if (!_drive) return;
    _lastCheckpoint = (NSInteger)_drive.duration;
    if (![_drive checkpoint]) [self finish:YES];
}
- (void)resume:(NSNotification *)notification {
    if (_drive) { [self locationManagerDidChangeAuthorization:_gps]; [self tick:nil]; }
}
- (void)finish:(BOOL)interrupted {
    [_timer invalidate]; _timer = nil;
    _gps.delegate = nil;
    [_gps stopUpdatingLocation]; [_gps stopUpdatingHeading]; _gps = nil;
    BOOL saved = [_drive finishInterrupted:interrupted];
    NSString *identifier = _drive.identifier;
    _drive = nil;
    _trace = nil;
    if (!saved) _notice = @"Storage error. Recording may be incomplete.";
    [self render];
    [self showLibrary:identifier];
}
@end
