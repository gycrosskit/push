#import "../Sources/GYCPushFields.h"

int main(void) {
    @autoreleasepool {
        NSDictionary *target = @{@"id":@"001", @"policy":@"true"};
        NSDictionary *flat = @{@"aps":@{}, @"_j_msgid":@11, @"id":@"001", @"policy":@"true"};
        NSCAssert([GYCNotificationFields(flat) isEqual:target], @"flat APNs");
        NSCAssert([GYCNotificationFields(@{@"extras":target}) isEqual:target], @"nested APNs");
        NSCAssert(!GYCNotificationFields((@{@"extras":target, @"policy":@"other"})), @"mixed APNs");
        NSCAssert(!GYCNotificationFields((@{@"id":@"a", @"policy":@1})), @"non-string");
        NSCAssert([GYCSignalFields(nil) isEqual:@{}], @"signal without extras");
        NSCAssert(!GYCSignalFields(@"bad"), @"invalid signal");
        NSCAssert(!GYCSignalFields(NSNull.null), @"null signal");
        NSCAssert([GYCSignalFields(@{@"extras":@"opaque"}) isEqual:@{@"extras":@"opaque"}], @"opaque field");
        puts("8 payload assertions passed");
    }
}
