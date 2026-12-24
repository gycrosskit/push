#import <Foundation/Foundation.h>

// Custom signals may carry no extras. Reject malformed dictionaries as a unit.
static NSDictionary<NSString *, NSString *> *GYCSignalFields(id fields) {
    if (!fields) return @{};
    if (![fields isKindOfClass:NSDictionary.class]) return nil;
    for (id key in fields) {
        if (![key isKindOfClass:NSString.class] || ![fields[key] isKindOfClass:NSString.class]) return nil;
    }
    return [fields copy];
}

static NSDictionary<NSString *, NSString *> *GYCNotificationFields(NSDictionary *payload) {
    NSMutableDictionary *flat = [NSMutableDictionary dictionary];
    NSDictionary *nested = nil;
    for (id key in payload) {
        if (![key isKindOfClass:NSString.class]) return nil;
        if ([key isEqualToString:@"aps"] || [key hasPrefix:@"_j_"]) continue;
        id value = payload[key];
        if ([key isEqualToString:@"extras"] && [value isKindOfClass:NSDictionary.class]) nested = value;
        else flat[key] = value;
    }
    // An outer policy must never disappear when a nested target is present.
    if (nested && flat.count) return nil;
    return GYCSignalFields(nested ?: flat);
}
