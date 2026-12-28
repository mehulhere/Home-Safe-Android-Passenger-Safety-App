#import "HSSafetyController.h"
#import "HSModeController.h"
#import "HSRecorderUI.h"
#import "HSPlannerClient.h"
#import "HSProtectedTrip.h"
#import <LocalAuthentication/LocalAuthentication.h>
#import <UserNotifications/UserNotifications.h>
#include <math.h>

@interface HSSafetyController () <CLLocationManagerDelegate,UITextFieldDelegate>
@end

@implementation HSSafetyController {
    UIScrollView *_scroll;
    UITextField *_search;
    HSPlannerClient *_api;
    CLLocationManager *_gps;
    CLLocation *_fix, *_routeOrigin;
    NSDictionary *_place;
    NSArray *_results, *_routes;
    NSUInteger _selected;
    BOOL _busy, _waiting, _arming, _record, _high, _unreadable, _permissionLost;
    NSString *_notice, *_shownWarning;
    NSTimer *_timer, *_fixTimer;
    LAContext *_auth;
    HSProtectedTrip *_trip;
    HSRoutePreview *_map;
    UILabel *_status, *_signal, *_advice, *_motionInfo;
    CGSize _size;
    CGFloat _y, _width, _left, _top;
}

+ (BOOL)hasPendingTrip { return HSProtectedTrip.pending; }

- (void)viewDidLoad {
    [super viewDidLoad];
    self.view.backgroundColor = UIColor.systemBackgroundColor;
    _scroll = [[UIScrollView alloc] initWithFrame:self.view.bounds];
    _scroll.autoresizingMask = UIViewAutoresizingFlexibleWidth | UIViewAutoresizingFlexibleHeight;
    _scroll.contentInsetAdjustmentBehavior = UIScrollViewContentInsetAdjustmentNever;
    _scroll.keyboardDismissMode = UIScrollViewKeyboardDismissModeOnDrag;
    [self.view addSubview:_scroll];
    _api = [HSPlannerClient new];
    _search = [UITextField new];
    _search.accessibilityIdentifier = @"destination";
    _search.placeholder = @"Destination in Delhi NCR";
    _search.borderStyle = UITextBorderStyleRoundedRect;
    _search.returnKeyType = UIReturnKeySearch;
    _search.autocorrectionType = UITextAutocorrectionTypeNo;
    _search.delegate = self;
    [_search addTarget:self action:@selector(edited) forControlEvents:UIControlEventEditingChanged];
    _record = [NSUserDefaults.standardUserDefaults boolForKey:@"recordProtectedTrips"];
    _high = _record && [NSUserDefaults.standardUserDefaults boolForKey:@"protectedMotion"];
    [NSNotificationCenter.defaultCenter addObserver:self selector:@selector(resume:) name:UIApplicationDidBecomeActiveNotification object:nil];
    [NSNotificationCenter.defaultCenter addObserver:self selector:@selector(layoutChanged:) name:UIContentSizeCategoryDidChangeNotification object:nil];
    if (HSProtectedTrip.pending) {
        _trip = [HSProtectedTrip restore];
        if (_trip) [self beginTracking];
        else _unreadable = YES;
    }
}

- (void)viewWillAppear:(BOOL)animated {
    [super viewWillAppear:animated];
    [self.navigationController setNavigationBarHidden:YES animated:NO];
    [self render];
}

- (void)viewDidLayoutSubviews {
    [super viewDidLayoutSubviews];
    if (!CGSizeEqualToSize(_size,self.view.bounds.size) || _top!=self.view.safeAreaInsets.top) [self render];
}

- (void)layoutChanged:(NSNotification *)note { [self render]; }

- (void)add:(UIView *)item height:(CGFloat)height {
    item.frame = CGRectMake(_left,_y,_width,height);
    [_scroll addSubview:item]; _y += height+12;
}

- (UILabel *)label:(NSString *)text style:(UIFontTextStyle)style color:(UIColor *)color {
    UILabel *line = HSLabel(text,style,color);
    [self add:line height:ceil([line sizeThatFits:CGSizeMake(_width,1800)].height)+3];
    return line;
}

- (UIButton *)link:(NSString *)title key:(NSString *)key action:(SEL)action {
    UIButton *button = [UIButton buttonWithType:UIButtonTypeSystem];
    [button setTitle:title forState:UIControlStateNormal];
    button.accessibilityIdentifier = key;
    button.tintColor = HSAccent();
    [button addTarget:self action:action forControlEvents:UIControlEventTouchUpInside];
    [self add:button height:44];
    return button;
}

- (void)preview:(NSArray *)points height:(CGFloat)height {
    _map = [HSRoutePreview new];
    _map.points = points; _map.position = _trip ? _trip.position : _routeOrigin;
    _map.layer.cornerRadius = 18; _map.clipsToBounds = YES;
    [self add:_map height:height];
    _y -= 11;
    [self link:@"© OpenStreetMap contributors" key:@"attribution" action:@selector(credit)];
    _y -= 7;
}

- (void)render {
    _size = self.view.bounds.size; _top = self.view.safeAreaInsets.top;
    if (_size.width < 1) return;
    for (UIView *v in _scroll.subviews.copy) if (![v isKindOfClass:UIImageView.class]) [v removeFromSuperview];
    _map = nil; _width = MIN(540,_size.width-40); _left = (_size.width-_width)/2;
    _y = MAX(20,_top)+12;
    if (_trip || _unreadable) [self renderActive];
    else [self renderPlanner];
    _scroll.contentSize = CGSizeMake(_size.width,_y+self.view.safeAreaInsets.bottom+24);
    _scroll.contentOffset = CGPointZero;
}

- (void)renderPlanner {
    [self label:@"Passenger safety" style:UIFontTextStyleLargeTitle color:HSInk()];
    [self label:@"Delhi NCR  ·  Local alarms only  ·  No SMS" style:UIFontTextStyleSubheadline color:HSAccent()];
    _search.enabled = !_arming;
    [self add:_search height:50];
    UIButton *search = HSButton(_waiting ? @"Finding GPS…" : _busy ? @"Loading…" : @"Search",
                               @"magnifyingglass",@"search",self,@selector(search));
    search.enabled = !_busy && !_waiting && !_arming;
    [self add:search height:50];
    if (_notice) [self label:_notice style:UIFontTextStyleSubheadline color:HSError()];
    if (_permissionLost || [_notice containsString:@"Settings"]) [self link:@"Open Settings" key:@"settings" action:@selector(settings)];
    for (NSUInteger i=0;i<_results.count;i++) {
        NSDictionary *place = _results[i];
        UIControl *row = [UIControl new];
        row.backgroundColor = UIColor.secondarySystemBackgroundColor; row.layer.cornerRadius = 14;
        row.tag = i; row.accessibilityIdentifier = [NSString stringWithFormat:@"place-%lu",(unsigned long)i];
        row.isAccessibilityElement = YES; row.accessibilityTraits = UIAccessibilityTraitButton;
        row.accessibilityLabel = [NSString stringWithFormat:@"%@, %@",place[@"name"],place[@"detail"]];
        CGFloat y = 14;
        for (int k=0;k<2;k++) {
            NSString *text = k ? place[@"detail"] : place[@"name"];
            if (!text.length) continue;
            UILabel *line = HSLabel(text,k ? UIFontTextStyleSubheadline : UIFontTextStyleHeadline,k ? HSMuted() : HSInk());
            CGFloat h = ceil([line sizeThatFits:CGSizeMake(_width-36,1000)].height)+3;
            line.frame = CGRectMake(16,y,_width-36,h); [row addSubview:line]; y += h+3;
        }
        [row addTarget:self action:@selector(selectPlace:) forControlEvents:UIControlEventTouchUpInside];
        [self add:row height:MAX(58,y+10)];
    }
    if (_results.count) [self link:@"© OpenStreetMap contributors" key:@"attribution" action:@selector(credit)];
    if (_routes.count) {
        [self preview:_routes[_selected][@"points"] height:MIN(235,MAX(135,_size.height-600))];
        for (NSUInteger i=0;i<_routes.count;i++) {
            NSDictionary *route = _routes[i];
            NSString *title = [NSString stringWithFormat:@"%@%.1f km  ·  %.0f min",i == _selected ? @"✓  " : @"",
                                 [route[@"distance"] doubleValue]/1000,ceil([route[@"duration"] doubleValue]/60)];
            UIButton *button = [self link:title key:[NSString stringWithFormat:@"route-%lu",(unsigned long)i] action:@selector(selectRoute:)];
            button.tag = i; button.enabled = !_arming; button.layer.cornerRadius = 12;
            button.backgroundColor = i == _selected ? [HSAccent() colorWithAlphaComponent:.12] : UIColor.secondarySystemBackgroundColor;
        }
        UIButton *begin = HSButton(_arming ? @"Checking access…" : @"Begin protected trip",@"shield.fill",@"begin",self,@selector(arm));
        begin.enabled = !_arming;
        [self add:begin height:56];
        [self label:@"Motion checks run locally for context. Only GPS can trigger an alarm. Keep sound on and check Focus settings."
              style:UIFontTextStyleFootnote color:HSMuted()];
    } else if (!_results.count && !_busy && !_waiting) {
        _y += 8;
        [self label:@"How this works" style:UIFontTextStyleTitle2 color:HSInk()];
        [self label:@"Search and planning send an installation ID, your query and route endpoints to api.mehulpahuja.dev. Monitoring runs on this iPhone, including while locked."
               style:UIFontTextStyleBody color:HSMuted()];
        [self label:@"A sustained detour can trigger a local alarm. You decide whether to call 112. HomeSafe cannot alert contacts or share photos."
               style:UIFontTextStyleBody color:HSMuted()];
    }
    if (!_results.count && !_waiting && !_busy) {
        [self toggle:@"Record protected trips" key:@"save-protected" on:_record];
        if (_record) [self toggle:@"High fidelity" key:@"high-protected" on:_high];
        [self label:_record ? @"Save GPS locally for review in Drive recorder. High fidelity adds motion and pressure data and uses more battery." :
            @"Only the active route is saved for recovery. Ending the trip requires Face ID, Touch ID or your passcode."
             style:UIFontTextStyleFootnote color:HSMuted()];
    }
    [self link:@"Change mode" key:@"safety-modes" action:@selector(changeMode)].enabled = !_arming;
}

- (void)toggle:(NSString *)text key:(NSString *)key on:(BOOL)on {
    UIView *row = [UIView new];
    UISwitch *toggle = [UISwitch new]; toggle.on = on; toggle.onTintColor = HSBlue();
    toggle.accessibilityIdentifier = key; toggle.accessibilityLabel = text; toggle.enabled = !_arming;
    [toggle addTarget:self action:@selector(toggled:) forControlEvents:UIControlEventValueChanged];
    UILabel *label = HSLabel(text,UIFontTextStyleHeadline,HSInk());
    CGFloat h = MAX(44,ceil([label sizeThatFits:CGSizeMake(_width-65,500)].height)+4);
    toggle.frame = CGRectMake(_width-53,(h-31)/2,51,31);
    label.frame = CGRectMake(0,0,_width-65,h);
    [row addSubview:label]; [row addSubview:toggle]; [self add:row height:h];
}

- (void)toggled:(UISwitch *)sender {
    if ([sender.accessibilityIdentifier isEqual:@"save-protected"]) _record = sender.on;
    else _high = sender.on;
    if (!_record) _high = NO;
    [NSUserDefaults.standardUserDefaults setBool:_record forKey:@"recordProtectedTrips"];
    [NSUserDefaults.standardUserDefaults setBool:_high forKey:@"protectedMotion"];
    [self render];
}

- (CGFloat)heightForStatusLabel:(UILabel *)label {
    return ceil([label sizeThatFits:CGSizeMake(_width,CGFLOAT_MAX)].height)+3;
}

- (void)renderActive {
    if (_trip) {
        _status = HSLabel(@"",UIFontTextStyleLargeTitle,HSInk());
        _status.numberOfLines = 1; _status.adjustsFontSizeToFitWidth = YES;
        [self add:_status height:48];
        [self label:[@"To " stringByAppendingString:_trip.destination] style:UIFontTextStyleHeadline color:HSInk()];
        _signal = HSLabel(@"",UIFontTextStyleSubheadline,HSMuted());
        _motionInfo = HSLabel(@"",UIFontTextStyleFootnote,HSMuted());
        _motionInfo.accessibilityIdentifier = @"motion-check";
        _advice = HSLabel(@"",UIFontTextStyleHeadline,HSInk());
        [self updateStatus];
        [self add:_signal height:[self heightForStatusLabel:_signal]];
        [self add:_motionInfo height:[self heightForStatusLabel:_motionInfo]];
        [self preview:_trip.points height:MAX(130,MIN(275,_size.height-520))];
        [self updateMap];
        [self add:_advice height:[self heightForStatusLabel:_advice]];
    } else {
        [self label:@"Tracking unavailable" style:UIFontTextStyleTitle1 color:HSError()];
        [self label:@"The saved trip could not be restored. Authenticate to clear it and start again." style:UIFontTextStyleBody color:HSInk()];
    }
    [self label:@"Local alarm only. SMS unavailable." style:UIFontTextStyleSubheadline color:HSMuted()];
    if (_notice) [self label:_notice style:UIFontTextStyleSubheadline color:HSError()];
    if (_permissionLost) [self link:@"Restore precise location" key:@"settings" action:@selector(settings)];
    [self add:HSButton(@"Call 112",@"phone.fill",@"dial",self,@selector(call)) height:54];
    [self link:@"End protected trip" key:@"end" action:@selector(authenticate)];
    if (_trip.recording) [self link:@"Stop recording only" key:@"stop-log" action:@selector(stopLog)];
    _shownWarning = _trip.warning;
    if (_shownWarning) [self label:_shownWarning style:UIFontTextStyleFootnote color:HSMuted()];
}

- (void)credit { [UIApplication.sharedApplication openURL:[NSURL URLWithString:@"https://www.openstreetmap.org/copyright"] options:@{} completionHandler:nil]; }
- (void)settings { [UIApplication.sharedApplication openURL:[NSURL URLWithString:UIApplicationOpenSettingsURLString] options:@{} completionHandler:nil]; }

- (void)edited {
    if (_arming) return;
    BOOL reset = _busy || _waiting || _routes.count || _results.count || _notice;
    [_api cancel]; _busy = _waiting = NO; _place = nil; _routes = nil; _results = nil;
    if (_gps) { [_gps stopUpdatingLocation]; _gps.delegate = nil; _gps = nil; }
    // Rebuild only if a selection could otherwise remain actionable under a new query.
    if (reset) {
        _notice = nil; [self render]; [_search becomeFirstResponder];
    }
}

- (BOOL)textFieldShouldReturn:(UITextField *)field { [self search]; return NO; }

- (void)search {
    if (_busy || _waiting || _arming) return;
    [_search resignFirstResponder];
    NSString *q = [_search.text stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
    [_gps stopUpdatingLocation]; _gps.delegate = nil; _gps = nil; _fix = nil;
    [_api cancel]; _place = nil; _routes = nil; _results = nil; _notice = nil;
    if (q.length < 2) { _notice = @"Enter at least two letters."; [self render]; return; }
    _busy = YES; [self render];
    __weak typeof(self) owner = self;
    [_api search:q completion:^(NSArray *places,NSString *error) {
        HSSafetyController *s = owner; if (!s) return;
        s->_busy = NO; s->_results = places;
        s->_notice = error ?: (places.count ? nil : @"No matching places in Delhi NCR.");
        [s render];
    }];
}

- (void)selectPlace:(UIControl *)sender {
    if (sender.tag < 0 || sender.tag >= (NSInteger)_results.count || _busy || _arming) return;
    _place = _results[sender.tag]; _results = nil; _search.text = _place[@"name"];
    _routes = nil; _notice = nil; _waiting = YES; _permissionLost = NO;
    [self render]; [self startGPS];
}

- (void)selectRoute:(UIButton *)button {
    if (_arming || button.tag < 0 || button.tag >= (NSInteger)_routes.count) return;
    _selected = button.tag; [self render];
}

- (void)startGPS {
    [_fixTimer invalidate];
    if (!_gps) {
        _gps = [CLLocationManager new];
        _gps.desiredAccuracy = kCLLocationAccuracyBestForNavigation;
        _gps.activityType = CLActivityTypeAutomotiveNavigation;
        _gps.distanceFilter = kCLDistanceFilterNone;
        _gps.pausesLocationUpdatesAutomatically = NO;
        _gps.delegate = self;
    }
    if (_gps.authorizationStatus == kCLAuthorizationStatusNotDetermined) [_gps requestWhenInUseAuthorization];
    else [self locationManagerDidChangeAuthorization:_gps];
}

- (BOOL)precise {
    CLAuthorizationStatus auth = _gps.authorizationStatus;
    return (auth == kCLAuthorizationStatusAuthorizedAlways || auth == kCLAuthorizationStatusAuthorizedWhenInUse)
        && _gps.accuracyAuthorization == CLAccuracyAuthorizationFullAccuracy;
}

- (void)locationManagerDidChangeAuthorization:(CLLocationManager *)manager {
    if (manager != _gps) return;
    if (![self precise]) {
        if (manager.authorizationStatus == kCLAuthorizationStatusNotDetermined && !_trip) return;
        _permissionLost = YES; _waiting = NO; _fix = nil;
        _notice = @"Enable Precise Location in Settings to monitor your route.";
        [manager stopUpdatingLocation]; [manager stopUpdatingHeading]; [self render]; return;
    }
    if (_permissionLost) { _permissionLost = NO; _notice = nil; [self render]; }
    if (_trip || _waiting || _routes.count || _busy) {
        manager.allowsBackgroundLocationUpdates = _trip != nil;
        manager.showsBackgroundLocationIndicator = _trip != nil;
        [manager startUpdatingLocation];
        if (_trip.recording && _high && CLLocationManager.headingAvailable) {
            manager.headingFilter = kCLHeadingFilterNone;
            [manager startUpdatingHeading];
        }
        if (_waiting && !_fixTimer.valid) {
            __weak typeof(self) owner = self;
            _fixTimer = [NSTimer scheduledTimerWithTimeInterval:15 repeats:NO block:^(NSTimer *timer) {
                HSSafetyController *s = owner;
                if (!s || !s->_waiting || s->_gps != manager) return;
                s->_waiting = NO; [manager stopUpdatingLocation];
                s->_notice = @"No recent precise location. Move near a road and search again."; [s render];
            }];
        }
    }
}

- (void)locationManager:(CLLocationManager *)manager didFailWithError:(NSError *)error {
    if (manager != _gps) return;
    if (error.code == kCLErrorDenied) [self locationManagerDidChangeAuthorization:manager];
}

- (void)locationManager:(CLLocationManager *)manager didUpdateHeading:(CLHeading *)newHeading {
    if (manager == _gps) [_trip heading:newHeading];
}

- (void)locationManager:(CLLocationManager *)manager didUpdateLocations:(NSArray<CLLocation *> *)locations {
    if (manager != _gps || ![self precise]) return;
    if (_trip) {
        BOOL recording = _trip.recording;
        for (CLLocation *location in locations) [_trip receive:location];
        [self refreshTripWasRecording:recording]; return;
    }
    CLLocation *last = locations.lastObject;
    if (!last || last.horizontalAccuracy < 0 || last.horizontalAccuracy > 50 || !CLLocationCoordinate2DIsValid(last.coordinate)
        || last.timestamp.timeIntervalSinceNow > .25 || last.timestamp.timeIntervalSinceNow < -10) return;
    _fix = last;
    if (_waiting) { _notice = nil; [self plan]; }
}

- (void)plan {
    [_fixTimer invalidate];
    _waiting = NO; _busy = YES; _routeOrigin = _fix; _routes = nil; _selected = 0;
    [self render];
    __weak typeof(self) owner = self;
    [_api routesFrom:_routeOrigin to:_place completion:^(NSArray *routes,NSString *error) {
        HSSafetyController *s = owner; if (!s) return;
        s->_busy = NO; s->_routes = routes;
        if (!routes.count) {
            s->_notice = error ?: @"No driving route found. Start near a road in Delhi NCR and try another destination.";
            [s->_gps stopUpdatingLocation];
        }
        [s render];
    }];
}

- (void)arm {
    if (_arming || _busy || _trip || !_routes.count) return;
    if (![[LAContext new] canEvaluatePolicy:LAPolicyDeviceOwnerAuthentication error:NULL]) {
        _notice = @"Set an iPhone passcode before starting protection."; [self render]; return;
    }
    _arming = YES; _notice = nil; [self render];
    UNUserNotificationCenter *center = UNUserNotificationCenter.currentNotificationCenter;
    __weak typeof(self) owner = self;
    [center requestAuthorizationWithOptions:UNAuthorizationOptionAlert|UNAuthorizationOptionSound
        completionHandler:^(BOOL granted,NSError *error) {
        [center getNotificationSettingsWithCompletionHandler:^(UNNotificationSettings *settings) {
            dispatch_async(dispatch_get_main_queue(),^{
                HSSafetyController *s = owner; if (!s || !s->_arming) return;
                s->_arming = NO;
                if (!granted || settings.alertSetting != UNNotificationSettingEnabled || settings.soundSetting != UNNotificationSettingEnabled) {
                    s->_notice = @"Allow notifications with alerts and sound in Settings before starting.";
                    [s render]; return;
                }
                [s startTrip];
            });
        }];
    }];
}

- (void)startTrip {
    if (![self precise] || !_fix || _fix.timestamp.timeIntervalSinceNow < -15 || _fix.timestamp.timeIntervalSinceNow > .25) {
        _notice = @"Waiting for precise GPS. Confirm your route again when ready.";
        _routes = nil; _waiting = YES; [self render]; [self startGPS]; return;
    }
    if ([_fix distanceFromLocation:_routeOrigin] >= 25) {
        _notice = @"Your start changed. Review the updated route."; [self plan]; return;
    }
    HSProtectedTrip *trip = [[HSProtectedTrip alloc] initTo:_place[@"name"] points:_routes[_selected][@"points"]];
    if (![trip armRecording:_record highFidelity:_high]) {
        _notice = @"Could not save the active route. Check available storage and try again."; [self render]; return;
    }
    _trip = trip;
    [_api cancel]; _routes = nil; _place = nil; _results = nil;
    [self beginTracking];
    [self render];
}

- (void)beginTracking {
    [self startGPS];
    _timer = [NSTimer scheduledTimerWithTimeInterval:1 target:self selector:@selector(tick:) userInfo:nil repeats:YES];
}

- (void)resume:(NSNotification *)note {
    if (_gps && (_trip || _routes.count)) [self locationManagerDidChangeAuthorization:_gps];
    if (_trip) [self tick:nil];
}

- (void)tick:(NSTimer *)timer {
    BOOL recording = _trip.recording;
    [_trip tick];
    [self refreshTripWasRecording:recording];
}

- (void)refreshTripWasRecording:(BOOL)wasRecording {
    BOOL ended = wasRecording && !_trip.recording;
    if (ended) [_gps stopUpdatingHeading];
    NSString *warning = _trip.warning;
    if (ended || (warning != _shownWarning && ![warning isEqualToString:_shownWarning])) {
        [self render]; return;
    }
    if (!_signal) return;
    [self updateStatus];
    [self updateMap];
    for (UILabel *label in @[_signal, _motionInfo, _advice]) {
        if (label.frame.size.height == [self heightForStatusLabel:label]) continue;
        CGFloat offset = _scroll.contentOffset.y;
        [self render];
        _scroll.contentOffset = CGPointMake(0,MAX(0,MIN(offset,_scroll.contentSize.height-_scroll.bounds.size.height)));
        break;
    }
}

- (void)updateStatus {
    HSObservation state = _trip.status;
    CLLocation *fix = _permissionLost ? nil : _trip.position;
    BOOL lost = _permissionLost || state.gpsLost;
    _status.text = state.alarm && !state.stopped ? @"Off route" : lost ? @"GPS unavailable" :
        state.stopped ? @"Vehicle stopped" :
        !fix ? @"Finding GPS…" : state.suspect ? @"Checking route" : @"On route";
    _status.textColor = state.alarm || lost ? HSError() : HSAccent();
    _signal.text = fix ? [NSString stringWithFormat:@"GPS ±%.0f m  ·  %@%@",fix.horizontalAccuracy,
        fix.speed < 0 ? @"Speed unknown" : [NSString stringWithFormat:@"%.0f km/h",fix.speed*3.6],_trip.recording ? @"  ·  Recording" : @""] :
        (lost ? @"Route checks paused until GPS returns" : @"Waiting for a reliable fix");
    _advice.text = state.stopped && lost ? @"A stop was confirmed earlier. Current movement is unknown until GPS returns." :
        state.stopped ? @"The trip is still active. Stay aware if the vehicle moves." :
        state.alarm ? (state.alarmSeconds >= 25 ? @"Call 112 if you need emergency help." : @"If safe, ask the driver to stop.") :
        lost ? @"Check location access and move to a clearer GPS signal." :
        !fix ? @"Waiting for GPS before checking your route." :
        state.suspect ? @"Checking a possible detour." : @"Monitoring your route on this iPhone.";
    _motionInfo.text = lost ? @"Motion check paused · GPS unavailable" : _trip.motionSummary;
}

- (void)updateMap {
    _map.alarm = _trip.status.alarm;
    _map.position = _permissionLost ? nil : _trip.position; [_map setNeedsDisplay];
}

- (void)stopLog { [_trip stopRecording]; [_gps stopUpdatingHeading]; [self render]; }

- (void)call {
    UIAlertController *alert = [UIAlertController alertControllerWithTitle:@"Call 112?"
        message:@"Only call for an emergency. Your iPhone will ask you to confirm the call."
        preferredStyle:UIAlertControllerStyleAlert];
    [alert addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
    [alert addAction:[UIAlertAction actionWithTitle:@"Continue" style:UIAlertActionStyleDefault handler:^(UIAlertAction *action) {
        [UIApplication.sharedApplication openURL:[NSURL URLWithString:@"tel:112"] options:@{} completionHandler:^(BOOL opened) {
            if (!opened) { self->_notice = @"Could not open Phone. Dial 112 manually if you need help."; [self render]; }
        }];
    }]];
    [self presentViewController:alert animated:YES completion:nil];
}

- (void)authenticate {
    if (_auth || (!_trip && !_unreadable)) return;
    _auth = [LAContext new];
    [_auth evaluatePolicy:LAPolicyDeviceOwnerAuthentication localizedReason:@"End your protected trip"
        reply:^(BOOL success,NSError *error) {
        dispatch_async(dispatch_get_main_queue(),^{
            self->_auth = nil;
            if (!success) {
                self->_notice = self->_unreadable ? @"Saved trip not cleared. Tracking remains unavailable." :
                    @"Authentication cancelled. Trip still active.";
                [self render]; return;
            }
            BOOL recording = self->_trip.recording;
            NSString *previousWarning = self->_trip.warning;
            BOOL ended = self->_trip ? [self->_trip end] : [HSProtectedTrip discardUnreadable];
            if (!ended) { self->_notice = @"Could not clear the saved trip. Try again."; [self render]; return; }
            [self->_timer invalidate]; self->_timer = nil;
            NSString *warning = self->_trip.warning;
            self->_trip = nil; self->_unreadable = NO;
            UINavigationController *navigation = self.navigationController;
            [self changeMode];
            if (recording && warning && ![warning isEqualToString:previousWarning]) {
                UIAlertController *alert = [UIAlertController alertControllerWithTitle:@"Trip ended"
                    message:warning preferredStyle:UIAlertControllerStyleAlert];
                [alert addAction:[UIAlertAction actionWithTitle:@"OK" style:UIAlertActionStyleDefault handler:nil]];
                [navigation presentViewController:alert animated:YES completion:nil];
            }
        });
    }];
}

- (void)changeMode {
    if (_trip || _unreadable || _arming) return;
    [_api cancel];
    _gps.delegate = nil; [_gps stopUpdatingLocation]; [_gps stopUpdatingHeading]; _gps = nil;
    [self.navigationController setViewControllers:@[[HSModeController new]] animated:NO];
}
@end
