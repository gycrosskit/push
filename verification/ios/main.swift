import GycPushNative
import UIKit

#if PUSH_KMP
import PushConsumer

// 编译真实的 KMP 导出类型和 ObjC 回调签名。消费检查不启动 SDK 或请求授权。
@MainActor
func makeClient() -> PushClient {
    let bridge = GYCPushBridge.shared
    let driver = NativePushDriver(startNative: { config, events in
        bridge.start(
            appKey: config.appKey, channel: config.channel, production: config.production,
            launchOptions: nil,
            onRegistration: { events.registered(registrationId: $0) },
            onSignal: { events.signal(extras: $0, body: $1) },
            onAuthorization: { events.authorization(status: $0) },
            onError: { events.failed(reason: $0) }
        )
    }, stopNative: {
        bridge.stop()
    })
    let client = PushClient(driver: driver)
    client.logger = { line in NSLog("%@", line) }
    bridge.onClick = { [weak client] id, fields, body in
        client?.captureClick(interactionId: id, extras: fields, body: body)
    }
    return client
}
Task { @MainActor in _ = makeClient() }
#else
Task { @MainActor in _ = GYCPushBridge.shared }
#endif
