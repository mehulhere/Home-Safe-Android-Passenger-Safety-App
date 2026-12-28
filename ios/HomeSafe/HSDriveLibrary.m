#import "HSDriveLibrary.h"
#import "HSDrive.h"
#import "HSRecorderUI.h"
#import <dispatch/dispatch.h>

static NSString *dateTitle(NSDictionary *drive) {
    NSDate *date = [NSDate dateWithTimeIntervalSince1970:[drive[@"startedAtEpochMs"] doubleValue]/1000];
    return [NSDateFormatter localizedStringFromDate:date dateStyle:NSDateFormatterMediumStyle timeStyle:NSDateFormatterShortStyle];
}
static NSString *duration(NSDictionary *drive) {
    NSInteger seconds = [drive[@"durationMs"] integerValue]/1000;
    return [NSString stringWithFormat:@"%02ld:%02ld:%02ld", (long)seconds/3600,(long)(seconds/60)%60,(long)seconds%60];
}

static NSArray *placements(void) {
    return @[@[@"Hand",@"In hand"],@[@"Mount",@"Mounted"],@[@"Pocket",@"Pocket or bag"],@[@"Mixed",@"Changed"],@[@"Unknown",@"Unknown"]];
}

static NSArray *routes(void) {
    return @[@[@"FollowedRoute",@"Followed route"],@[@"PlannedDetour",@"Planned detour"],@[@"UnplannedDeparture",@"Unplanned exit"],
             @[@"BadGps",@"Bad GPS"],@[@"Invalid",@"Exclude from training"],@[@"Unknown",@"Unknown"]];
}

static NSString *descriptionFor(NSArray *options, NSString *key) {
    for (NSArray *option in options) if ([option.firstObject isEqual:key]) return option.lastObject;
    return @"Unknown";
}

@interface HSChoices : UITableViewController
@property (nonatomic, copy) NSArray *options;
@property (nonatomic, copy) NSString *current;
@property (nonatomic, copy) void (^selectValue)(NSString *value);
@end
@implementation HSChoices
- (NSInteger)tableView:(UITableView *)table numberOfRowsInSection:(NSInteger)section { return self.options.count; }
- (UITableViewCell *)tableView:(UITableView *)table cellForRowAtIndexPath:(NSIndexPath *)index {
    NSArray *item = self.options[index.row];
    UITableViewCell *cell = HSRow(table,item.lastObject,nil,nil,item.firstObject);
    cell.accessoryType = [self.current isEqual:item.firstObject] ? UITableViewCellAccessoryCheckmark : UITableViewCellAccessoryNone;
    return cell;
}
- (void)tableView:(UITableView *)table didSelectRowAtIndexPath:(NSIndexPath *)index {
    self.selectValue([self.options[index.row] firstObject]);
    [self.navigationController popViewControllerAnimated:YES];
}
@end

@interface HSDriveLibrary () <UIDocumentPickerDelegate>
@property (nonatomic, copy) NSString *selected;
@property (nonatomic, copy) NSString *notice;
@end

@implementation HSDriveLibrary {
    NSArray *_saved;
    NSDictionary *_entry;
    BOOL _exporting;
}

- (void)viewWillAppear:(BOOL)animated {
    [super viewWillAppear:animated];
    [self.navigationController setNavigationBarHidden:NO animated:animated];
    self.navigationController.navigationBar.tintColor = HSAccent();
    self.title = _selected ? @"Review drive" : @"Saved drives";
    [self refresh];
}

- (void)refresh {
    _saved = HSDrive.recordings;
    _entry = nil;
    for (NSDictionary *item in _saved) if ([item[@"id"] isEqual:_selected]) _entry = item;
    self.tableView.tintColor = HSAccent();
    self.tableView.rowHeight = MAX(72, 24 + [UIFont preferredFontForTextStyle:UIFontTextStyleHeadline].lineHeight +
                                    2*[UIFont preferredFontForTextStyle:UIFontTextStyleSubheadline].lineHeight);
    if (!_saved.count) {
        UIContentUnavailableConfiguration *empty = [UIContentUnavailableConfiguration emptyConfiguration];
        empty.image = [UIImage systemImageNamed:@"car.fill"];
        empty.text = @"No saved drives";
        empty.secondaryText = @"Start a drive and tap Stop and save to see it here.";
        self.contentUnavailableConfiguration = empty;
    } else self.contentUnavailableConfiguration = nil;
    [self.tableView reloadData];
}

- (void)review:(NSString *)identifier notice:(NSString *)notice {
    HSDriveLibrary *review = [[HSDriveLibrary alloc] initWithStyle:UITableViewStyleInsetGrouped];
    review.selected = identifier;
    review.notice = notice;
    review.repeatDrive = self.repeatDrive;
    [self.navigationController pushViewController:review animated:YES];
}

- (BOOL)canRepeat {
    return ![_entry[@"interrupted"] boolValue] && [_entry[@"report"][@"samples"] integerValue] >= 2 &&
        _entry[@"referenceId"] == NSNull.null && [_entry[@"label"] isEqual:@"FollowedRoute"];
}

- (NSInteger)numberOfSectionsInTableView:(UITableView *)table {
    return _entry ? 3 : (_saved.count ? 2 : 0);
}

- (NSInteger)tableView:(UITableView *)table numberOfRowsInSection:(NSInteger)section {
    if (!_entry) return section == 0 ? _saved.count : 1;
    if (section == 0) return _entry[@"shadow"] ? 2 : 1;
    if (section == 1) return 2;
    return self.canRepeat ? 2 : 1;
}

- (NSString *)tableView:(UITableView *)table titleForHeaderInSection:(NSInteger)section {
    if (!_entry) return section == 0 && _saved.count ? @"On this iPhone" : nil;
    if (section == 0) return dateTitle(_entry);
    if (section == 1) return @"Drive details";
    return nil;
}
- (NSString *)tableView:(UITableView *)table titleForFooterInSection:(NSInteger)section {
    if (_notice && section == 0) return _notice;
    if (!_entry && section == 1) return @"The unencrypted ZIP includes precise locations, times and sensor data. Choose a private folder in Files.";
    if (_entry && section == 0 && [_entry[@"interrupted"] boolValue]) return @"Interrupted recording. Counts reflect the last checkpoint. Exclude from training.";
    if (_entry && section == 1 && self.canRepeat) return @"For a repeat, start near the same point and travel in the same direction.";
    return nil;
}

- (UITableViewCell *)tableView:(UITableView *)table cellForRowAtIndexPath:(NSIndexPath *)index {
    if (!_entry && index.section == 0) {
        NSDictionary *drive = _saved[index.row];
        NSString *type = [drive[@"interrupted"] boolValue] ? @"Interrupted" :
            [drive[@"highFidelity"] boolValue] ? @"High fidelity" : @"Standard GPS";
        NSString *status = drive[@"shadow"][@"status"];
        if (![drive[@"interrupted"] boolValue] && ([status isEqual:@"opted_out"] || [status isEqual:@"size_limit"]))
            type = @"Partial high fidelity";
        NSString *summary = [NSString stringWithFormat:@"%@ · %@ · %@ fixes", duration(drive),type,drive[@"report"][@"samples"]];
        if ([drive[@"protectedTrip"] boolValue]) summary = [@"Protected · " stringByAppendingString:summary];
        return HSRow(table,dateTitle(drive),summary,@"car.fill",[@"view-" stringByAppendingString:drive[@"id"]]);
    }
    if (_entry && index.section == 0) {
        NSString *summary = [NSString stringWithFormat:@"%@ fixes · %@ markers · %@ GPS gaps", _entry[@"report"][@"samples"],
                             _entry[@"markerCount"],_entry[@"gpsGaps"]];
        NSString *title = duration(_entry);
        if (index.row) {
            NSDictionary *counts = _entry[@"shadow"][@"counts"];
            title = @"Sensor samples";
            summary = [NSString stringWithFormat:@"%@ gyro · %@ acceleration · %@ dropped",counts[@"gyro"] ?: @0,
                       counts[@"accelerometer"] ?: @0, _entry[@"shadow"][@"dropped"]];
        }
        UITableViewCell *cell = HSRow(table,title,summary,index.row ? @"waveform" : @"clock",nil);
        cell.accessoryType = UITableViewCellAccessoryNone;
        cell.selectionStyle = UITableViewCellSelectionStyleNone;
        return cell;
    }
    if (_entry && index.section == 1) {
        return index.row ? HSRow(table,@"Route taken",descriptionFor(routes(), _entry[@"label"]),@"location.fill",@"route") :
            HSRow(table,@"Phone placement",descriptionFor(placements(), _entry[@"placement"]),@"iphone",@"placement");
    }
    BOOL remove = _entry && (!self.canRepeat || index.row);
    NSString *title = remove ? @"Delete drive" : _entry ? @"Use as reference" : _exporting ? @"Preparing ZIP…" : @"Export recordings";
    NSString *key = remove ? @"delete" : _entry ? @"reference" : @"export";
    UITableViewCell *cell = HSRow(table,title,nil,remove ? @"trash" : _entry ? @"repeat" : @"square.and.arrow.up",key);
    cell.accessoryType = UITableViewCellAccessoryNone;
    UIListContentConfiguration *config = (UIListContentConfiguration *)cell.contentConfiguration;
    config.textProperties.color = remove ? HSError() : HSAccent();
    config.imageProperties.tintColor = config.textProperties.color;
    cell.contentConfiguration = config;
    return cell;
}

- (void)tableView:(UITableView *)table didSelectRowAtIndexPath:(NSIndexPath *)index {
    [table deselectRowAtIndexPath:index animated:YES];
    if (_exporting) return;
    if (!_entry) {
        if (index.section == 0) [self review:_saved[index.row][@"id"] notice:nil];
        else [self exportFiles];
    } else if (index.section == 1) {
        HSChoices *choices = [[HSChoices alloc] initWithStyle:UITableViewStyleInsetGrouped];
        choices.title = index.row ? @"Route taken" : @"Phone placement";
        choices.options = index.row ? routes() : placements();
        NSString *field = index.row ? @"label" : @"placement";
        choices.current = _entry[field];
        __weak HSDriveLibrary *owner = self;
        choices.selectValue = ^(NSString *value) {
            HSDriveLibrary *library = owner;
            if (!library) return;
            NSMutableDictionary *edit = [library->_entry mutableCopy];
            edit[field] = value;
            library.notice = [HSDrive save:edit] ? nil : @"Changes could not be saved.";
        };
        [self.navigationController pushViewController:choices animated:YES];
    } else if (index.section == 2 && index.row == 0 && self.canRepeat) {
        self.repeatDrive(_selected);
        [self.navigationController popToRootViewControllerAnimated:YES];
    } else if (index.section == 2) {
        UIAlertController *dialog = [UIAlertController alertControllerWithTitle:@"Delete this drive?"
            message:@"Its route, markers and sensor data will be removed from this iPhone. Exported copies will remain."
            preferredStyle:UIAlertControllerStyleAlert];
        [dialog addAction:[UIAlertAction actionWithTitle:@"Cancel" style:UIAlertActionStyleCancel handler:nil]];
        [dialog addAction:[UIAlertAction actionWithTitle:@"Delete" style:UIAlertActionStyleDestructive handler:^(UIAlertAction *action) {
            if ([HSDrive deleteDrive:self.selected]) [self.navigationController popViewControllerAnimated:YES];
            else { self.notice = @"Could not delete. Remove linked repeats first."; [self refresh]; }
        }]];
        [self presentViewController:dialog animated:YES completion:nil];
    }
}

- (void)exportFiles {
    _notice = nil;
    _exporting = YES;
    self.navigationItem.hidesBackButton = YES;
    [self refresh];
    dispatch_async(dispatch_get_global_queue(DISPATCH_QUEUE_PRIORITY_DEFAULT, 0), ^{
        [HSDrive removeTemporaryExports];
        NSURL *url = [HSDrive exportRecordings];
        dispatch_async(dispatch_get_main_queue(), ^{
            self->_exporting = NO;
            self.navigationItem.hidesBackButton = NO;
            if (self.navigationController.topViewController != self) { [HSDrive removeTemporaryExports]; return; }
            if (!url) self->_notice = @"Could not prepare ZIP. Check free space and keep exports under 4 GB.";
            [self refresh];
            if (!url) return;
            UIDocumentPickerViewController *picker = [[UIDocumentPickerViewController alloc] initForExportingURLs:@[url] asCopy:YES];
            picker.delegate = self;
            [self presentViewController:picker animated:YES completion:nil];
        });
    });
}
- (void)documentPickerWasCancelled:(UIDocumentPickerViewController *)controller {
    [HSDrive removeTemporaryExports];
}
- (void)documentPicker:(UIDocumentPickerViewController *)controller didPickDocumentsAtURLs:(NSArray<NSURL *> *)urls {
    [HSDrive removeTemporaryExports]; _notice = @"Export saved."; [self refresh];
}
@end
