#import "GYCPushBridge.h"
#import <JPUSHService.h>

#import "GYCPushFields.h"

@implementation GYCPushBridge {
    NSArray *_configuration;
    id _messageObserver;
    id _loginObserver;
    NSUInteger _generation;
    NSUInteger _settingsRequest;
    void (^_authorization)(NSString *);
    BOOL _stopped;
}

+ (instancetype)shared {
    static GYCPushBridge *bridge;
    static dispatch_once_t once;
    dispatch_once(&once, ^{ bridge = [[self alloc] initPrivate]; });
    return bridge;
}

- (instancetype)initPrivate {
    return [super init];
}

- (void)captureResponse:(UNNotificationResponse *)response {
    UNNotification *note = response.notification;
    if (_stopped || !self.onClick ||
        ![response.actionIdentifier isEqualToString:UNNotificationDefaultActionIdentifier] ||
        ![note.request.trigger isKindOfClass:UNPushNotificationTrigger.class]) return;
    NSDictionary *fields = GYCNotificationFields(note.request.content.userInfo);
    if (!fields) return;
    // Scene and the notification delegate can report one tap in either order.
    NSString *interaction = [NSString stringWithFormat:@"%@/%.3f", note.request.identifier,
                             note.date.timeIntervalSince1970];
    self.onClick(interaction, fields, note.request.content.body ?: @"");
}

- (void)startWithAppKey:(NSString *)appKey
                channel:(NSString *)channel
             production:(BOOL)production
          launchOptions:(NSDictionary *)options
         onRegistration:(void (^)(NSString *))registration
               onSignal:(void (^)(NSDictionary<NSString *, NSString *> *, NSString *))signal
        onAuthorization:(void (^)(NSString *))authorization
                onError:(void (^)(NSString *))error {
    NSArray *configuration = @[appKey, channel, @(production)];
    if (!appKey.length || !channel.length || (_configuration && ![_configuration isEqual:configuration])) {
        error(@"invalid_configuration");
        return;
    }
    if (_messageObserver) return;
    _stopped = NO;
    NSUInteger generation = ++_generation;
    _authorization = [authorization copy];
    NSNotificationCenter *center = NSNotificationCenter.defaultCenter;
    _messageObserver = [center addObserverForName:kJPFNetworkDidReceiveMessageNotification
                                         object:nil queue:NSOperationQueue.mainQueue
                                     usingBlock:^(NSNotification *notification) {
        if (self->_generation != generation) return;
        NSDictionary *fields = GYCSignalFields(notification.userInfo[@"extras"]);
        id content = notification.userInfo[@"content"];
        if (fields) signal(fields, [content isKindOfClass:NSString.class] ? content : @"");
    }];
    __block NSString *reportedID = nil;
    _loginObserver = [center addObserverForName:kJPFNetworkDidLoginNotification
                                       object:nil queue:NSOperationQueue.mainQueue
                                   usingBlock:^(NSNotification *notification) {
        if (self->_generation != generation) return;
        NSString *rid = JPUSHService.registrationID;
        if (rid.length && ![reportedID isEqualToString:rid]) {
            reportedID = [rid copy];
            registration(rid);
        }
    }];

    if (!_configuration) {
        _configuration = configuration;
        JPushCollectControl *control = [JPushCollectControl new];
        control.ssid = control.bssid = control.cell = control.gps = NO;
        [JPUSHService setCollectControl:control];
        [JPUSHService setupWithOption:options appKey:appKey channel:channel apsForProduction:production];
    }
    // A synchronous SDK observer may re-enter stop() or start a new session.
    if (_generation != generation) return;
    [JPUSHService turnOnPush];
    if (_generation != generation) return;
    [JPUSHService registrationIDCompletionHandler:^(int code, NSString *rid) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (self->_generation != generation || reportedID) return;
            if (!code && rid.length) {
                reportedID = [rid copy];
                registration(rid);
            } else {
                error(code ? [NSString stringWithFormat:@"registration_%d", code] : @"empty_registration_id");
            }
        });
    }];
    [self refreshAuthorization];
}

- (void)registerDeviceToken:(NSData *)token {
    if (_messageObserver && token.length) [JPUSHService registerDeviceToken:token];
}

- (void)refreshAuthorization {
    if (!_authorization) return;
    NSUInteger request = ++_settingsRequest;
    [UNUserNotificationCenter.currentNotificationCenter getNotificationSettingsWithCompletionHandler:^(UNNotificationSettings *settings) {
        dispatch_async(dispatch_get_main_queue(), ^{
            if (request != self->_settingsRequest || !self->_authorization) return;
            switch (settings.authorizationStatus) {
                case UNAuthorizationStatusDenied: self->_authorization(@"denied"); break;
                case UNAuthorizationStatusAuthorized:
                case UNAuthorizationStatusProvisional:
                case UNAuthorizationStatusEphemeral: self->_authorization(@"granted"); break;
                default: self->_authorization(@"unknown"); break;
            }
        });
    }];
}

- (void)stop {
    _stopped = YES;
    ++_generation;
    ++_settingsRequest;
    _authorization = nil;
    if (!_messageObserver) return;
    [NSNotificationCenter.defaultCenter removeObserver:_messageObserver];
    [NSNotificationCenter.defaultCenter removeObserver:_loginObserver];
    _messageObserver = nil;
    _loginObserver = nil;
    [JPUSHService turnOffPush:nil];
}
@end
