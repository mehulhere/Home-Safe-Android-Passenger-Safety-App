#import "HSPlannerClient.h"
#import <Security/Security.h>
#import <dispatch/dispatch.h>
#include <math.h>
#include <stdlib.h>

static NSString *const api = @"https://api.mehulpahuja.dev/api/v1/";
static NSString *const invalidResponse = @"Home Safe couldn’t read the map data. Please try again.";

static NSDictionary *dictionary(id value) {
    return [value isKindOfClass:NSDictionary.class] ? value : nil;
}

static NSString *string(id value) {
    return [value isKindOfClass:NSString.class] ? value : nil;
}

static BOOL number(id value) {
    if (![value isKindOfClass:NSNumber.class]) return NO;
    char type = [value objCType][0];
    return type != 'c' && type != 'B' && isfinite([value doubleValue]);
}

static BOOL validCoordinate(NSDictionary *point) {
    NSNumber *lat = point[@"latitude"], *lon = point[@"longitude"];
    return number(lat) && number(lon) && fabs(lat.doubleValue) <= 90 && fabs(lon.doubleValue) <= 180;
}

static NSDictionary *parsePlace(NSDictionary *item) {
    NSString *name = string(dictionary(item[@"displayName"])[@"text"]);
    NSDictionary *point = dictionary(item[@"location"]);
    if (!name.length || !validCoordinate(point)) return nil;
    return @{@"name": name, @"detail": string(item[@"formattedAddress"]) ?: @"",
             @"latitude": point[@"latitude"], @"longitude": point[@"longitude"]};
}

// Encoded polyline uses signed deltas in hundred-thousandths of a degree.
// Crossing the whole longitude range still takes at most six 5-bit groups.
static BOOL readDelta(NSString *line, NSUInteger *index, int *coordinate) {
    unsigned int value = 0;
    for (int shift = 0; shift < 30 && *index < line.length; shift += 5) {
        int group = [line characterAtIndex:(*index)++] - 63;
        if (group < 0 || group > 63) return NO;
        value |= (unsigned)(group & 31) << shift;
        if (group < 32) {
            int delta = (int)(value >> 1);
            *coordinate += (value & 1) ? -delta - 1 : delta;
            return YES;
        }
    }
    return NO;
}

static NSDictionary *parseRoute(NSDictionary *item) {
    NSNumber *distance = item[@"distanceMeters"];
    NSString *duration = string(item[@"duration"]);
    NSString *line = string(dictionary(item[@"polyline"])[@"encodedPolyline"]);
    if (!number(distance) || distance.doubleValue <= 0 || distance.doubleValue > INT32_MAX ||
        duration.length < 2 || duration.length > 20 ||
        ![duration hasSuffix:@"s"] || !line.length) return nil;
    NSString *seconds = [duration substringToIndex:duration.length - 1];
    BOOL decimal = NO;
    for (NSUInteger i = 0; i < seconds.length; i++) {
        unichar c = [seconds characterAtIndex:i];
        if (c == '.' && i && i + 1 < seconds.length && !decimal) decimal = YES;
        else if (c < '0' || c > '9') return nil;
    }
    double time = seconds.doubleValue;
    if (time <= 0 || time > INT32_MAX) return nil;

    NSMutableArray *points = [NSMutableArray array];
    int lat = 0, lon = 0;
    NSUInteger index = 0;
    while (index < line.length) {
        int previousLat = lat, previousLon = lon;
        if (!readDelta(line, &index, &lat) || !readDelta(line, &index, &lon) ||
            abs(lat) > 9000000 || abs(lon) > 18000000 || points.count >= 100000) return nil;
        if (points.count && previousLat == lat && previousLon == lon) continue;
        [points addObject:[[CLLocation alloc] initWithLatitude:lat / 1e5 longitude:lon / 1e5]];
    }
    if (points.count < 2) return nil;
    return @{@"distance": distance, @"duration": @(time), @"points": points};
}

static NSArray *parseResults(NSDictionary *payload, BOOL routes) {
    NSArray *items = payload[routes ? @"routes" : @"places"];
    if (![items isKindOfClass:NSArray.class]) return nil;
    NSMutableArray *results = [NSMutableArray array];
    for (id item in items) {
        NSDictionary *result = routes ? parseRoute(dictionary(item)) : parsePlace(dictionary(item));
        if (result) [results addObject:result];
    }
    return items.count && !results.count ? nil : results;
}

static NSData *json(NSDictionary *object) {
    return [NSJSONSerialization dataWithJSONObject:object options:0 error:NULL];
}

// Save the credential before POST so a timeout can be retried with the same installation.
static NSDictionary *installation(BOOL *created) {
    NSMutableDictionary *query = [@{
        (__bridge id)kSecClass: (__bridge id)kSecClassGenericPassword,
        (__bridge id)kSecAttrService: @"dev.mehulpahuja.homesafe.planning",
        (__bridge id)kSecAttrAccount: @"installation",
        (__bridge id)kSecReturnData: @YES
    } mutableCopy];
    CFTypeRef result = NULL;
    OSStatus status = SecItemCopyMatching((__bridge CFDictionaryRef)query, &result);
    if (status == errSecSuccess) {
        NSData *data = (__bridge_transfer NSData *)result;
        NSDictionary *saved = dictionary([NSJSONSerialization JSONObjectWithData:data options:0 error:NULL]);
        if (!string(saved[@"installationId"]).length || string(saved[@"registrationToken"]).length != 43) return nil;
        return saved;
    }
    if (status != errSecItemNotFound) return nil;
    unsigned char bytes[32];
    if (SecRandomCopyBytes(kSecRandomDefault, sizeof bytes, bytes) != errSecSuccess) return nil;
    NSString *token = [[NSData dataWithBytes:bytes length:sizeof bytes] base64EncodedStringWithOptions:0];
    token = [token stringByReplacingOccurrencesOfString:@"+" withString:@"-"];
    token = [token stringByReplacingOccurrencesOfString:@"/" withString:@"_"];
    token = [token stringByReplacingOccurrencesOfString:@"=" withString:@""];
    NSDictionary *identity = @{@"installationId": NSUUID.UUID.UUIDString, @"registrationToken": token};
    [query removeObjectForKey:(__bridge id)kSecReturnData];
    query[(__bridge id)kSecAttrAccessible] = (__bridge id)kSecAttrAccessibleWhenUnlockedThisDeviceOnly;
    query[(__bridge id)kSecValueData] = json(identity);
    if (SecItemAdd((__bridge CFDictionaryRef)query, NULL) != errSecSuccess) return nil;
    *created = YES;
    return identity;
}

// Never forward registration credentials, departure or destination to a redirect.
@interface HSPlannerTransport : NSObject <NSURLSessionTaskDelegate>
@end
@implementation HSPlannerTransport
- (void)URLSession:(NSURLSession *)session task:(NSURLSessionTask *)task
    willPerformHTTPRedirection:(NSHTTPURLResponse *)response newRequest:(NSURLRequest *)request
    completionHandler:(void (^)(NSURLRequest *))completionHandler {
    completionHandler(nil);
}
@end

@implementation HSPlannerClient {
    NSURLSession *_session;
    NSURLSessionDataTask *_task;
    NSOperationQueue *_worker;
    NSUInteger _generation;
}

- (instancetype)init {
    if ((self = [super init])) {
        _worker = [NSOperationQueue new];
        _worker.maxConcurrentOperationCount = 1;
        NSURLSessionConfiguration *config = NSURLSessionConfiguration.ephemeralSessionConfiguration;
        config.URLCache = nil;
        config.HTTPShouldSetCookies = NO;
        config.timeoutIntervalForRequest = 15;
        config.timeoutIntervalForResource = 25;
        _session = [NSURLSession sessionWithConfiguration:config delegate:[HSPlannerTransport new] delegateQueue:_worker];
    }
    return self;
}

- (void)dealloc {
    [_session invalidateAndCancel];
}

- (void)cancel {
    _generation++;
    [_task cancel];
    _task = nil;
}

- (void)search:(NSString *)query completion:(HSPlannerCompletion)completion {
    [self cancel];
    NSString *term = [query stringByTrimmingCharactersInSet:NSCharacterSet.whitespaceAndNewlineCharacterSet];
    if (term.length < 2 || term.length > 200) {
        completion(@[], @"Enter a place name between 2 and 200 characters.");
        return;
    }
    NSString *escaped = [term stringByAddingPercentEncodingWithAllowedCharacters:NSCharacterSet.alphanumericCharacterSet];
    [self plan:[@"places/search?q=" stringByAppendingString:escaped] body:nil completion:completion];
}

- (void)routesFrom:(CLLocation *)origin to:(NSDictionary *)place completion:(HSPlannerCompletion)completion {
    [self cancel];
    if (!origin || !CLLocationCoordinate2DIsValid(origin.coordinate) || !validCoordinate(place)) {
        completion(@[], @"Check your location and choose a destination.");
        return;
    }
    NSDictionary *body = @{
        @"origin": @{@"latitude": @(origin.coordinate.latitude), @"longitude": @(origin.coordinate.longitude)},
        @"destination": @{@"latitude": place[@"latitude"], @"longitude": place[@"longitude"]}
    };
    [self plan:@"routes" body:body completion:completion];
}

- (void)plan:(NSString *)path body:(NSDictionary *)body completion:(HSPlannerCompletion)completion {
    NSUInteger generation = _generation;
    [_worker addOperationWithBlock:^{
        BOOL created = NO;
        NSDictionary *identity = installation(&created);
        dispatch_async(dispatch_get_main_queue(), ^{
            if (generation != self->_generation) return;
            if (!identity) {
                completion(@[], @"Unlock your phone and try planning again.");
                return;
            }
            [self send:path body:body identity:identity registerFirst:created canRetry:!created completion:completion];
        });
    }];
}

- (void)send:(NSString *)path body:(NSDictionary *)body identity:(NSDictionary *)identity
    registerFirst:(BOOL)registerFirst canRetry:(BOOL)canRetry completion:(HSPlannerCompletion)completion {
    NSUInteger generation = _generation;
    NSString *url = [api stringByAppendingString:registerFirst ? @"devices/register" : path];
    NSMutableURLRequest *request = [NSMutableURLRequest requestWithURL:[NSURL URLWithString:url]];
    if (registerFirst || body) {
        request.HTTPMethod = @"POST";
        request.HTTPBody = json(registerFirst ? identity : body);
        [request setValue:@"application/json" forHTTPHeaderField:@"Content-Type"];
    }
    if (!registerFirst) {
        NSString *auth = [@"Bearer " stringByAppendingString:identity[@"registrationToken"]];
        [request setValue:auth forHTTPHeaderField:@"Authorization"];
    }
    _task = [_session dataTaskWithRequest:request completionHandler:^(NSData *data, NSURLResponse *response, NSError *error) {
        NSInteger status = [response isKindOfClass:NSHTTPURLResponse.class] ? [(NSHTTPURLResponse *)response statusCode] : 0;
        NSString *message = nil;
        NSArray *results = nil;
        if (error || !status) message = @"Couldn’t connect to Home Safe. Check your internet and try again.";
        else if (status == 429) message = @"Too many requests. Try again later.";
        else if (status == 401 || status == 409) message = @"Home Safe couldn’t verify this phone.";
        else if (status == 400) message = body ? @"Check your start and destination." : @"Enter at least two letters of a place name.";
        else if (status < 200 || status >= 300) message = @"Route planning is temporarily unavailable. Try again later.";
        else {
            NSDictionary *payload = data.length && data.length <= 4000000
                ? dictionary([NSJSONSerialization JSONObjectWithData:data options:0 error:NULL]) : nil;
            if (registerFirst) {
                if (![identity[@"registrationToken"] isEqual:payload[@"token"]]) message = invalidResponse;
            } else {
                results = parseResults(payload, body != nil);
                if (!results) message = invalidResponse;
            }
        }
        dispatch_async(dispatch_get_main_queue(), ^{
            if (generation != self->_generation) return;
            self->_task = nil;
            // An interrupted first registration leaves a saved identity but no server record.
            if (status == 401 && canRetry && !error) {
                [self send:path body:body identity:identity registerFirst:YES canRetry:NO completion:completion];
            } else if (registerFirst && !message) {
                [self send:path body:body identity:identity registerFirst:NO canRetry:NO completion:completion];
            } else {
                completion(results ?: @[], message);
            }
        });
    }];
    [_task resume];
}

@end
