#import <UIKit/UIKit.h>
#import <UserNotifications/UserNotifications.h>

NS_ASSUME_NONNULL_BEGIN

/// One owner per process. All entries and callbacks run on the main thread.
NS_SWIFT_UI_ACTOR
@interface GYCPushBridge : NSObject
@property(class, nonatomic, readonly) GYCPushBridge *shared;
- (instancetype)init NS_UNAVAILABLE;
+ (instancetype)new NS_UNAVAILABLE;

/// Install before Scene connection. Capturing a response never starts the SDK.
@property(nonatomic, copy, nullable) void (^onClick)(NSString *interactionId, NSDictionary<NSString *, NSString *> *extras, NSString *body);
- (void)captureResponse:(UNNotificationResponse *)response NS_SWIFT_NAME(capture(_:));

/// Call after privacy consent. Does not request notification authorization.
- (void)startWithAppKey:(NSString *)appKey
                channel:(NSString *)channel
             production:(BOOL)production
          launchOptions:(nullable NSDictionary<UIApplicationLaunchOptionsKey, id> *)options
         onRegistration:(void (^)(NSString *registrationID))registration
               onSignal:(void (^)(NSDictionary<NSString *, NSString *> *extras, NSString *body))signal
        onAuthorization:(void (^)(NSString *status))authorization
                onError:(void (^)(NSString *reason))error
    NS_SWIFT_NAME(start(appKey:channel:production:launchOptions:onRegistration:onSignal:onAuthorization:onError:));

- (void)registerDeviceToken:(NSData *)token NS_SWIFT_NAME(registerDeviceToken(_:));
- (void)refreshAuthorization;
/// Removes observers and requests asynchronous suspension. Does not revoke OS permission.
- (void)stop;
@end

NS_ASSUME_NONNULL_END
