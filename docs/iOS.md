# iOS 接入

iOS 15+，宿主在 CocoaPods 中添加 `pod 'GycPushNative', :path => '../push'`，按实际路径调整。该静态 Pod 固定 JPush 6.3.0 与 JCore 5.6.0。与极光认证共用同一套 JCore，不再手动链接另一份。确认每个 Target 的 Push Notifications、签名中的 aps-environment、极光后台证书和 production 参数相符。KMP 宿主从共享 framework 导出 push-core，或在共享模块中包装以下 Kotlin 接口。

## Swift 接线示例

将以下代码放在宿主，按实际名称导入共享 framework。所有桥接操作都在主线程。全进程只创建一个 PushOwner，AppDelegate 和 SceneDelegate 复用它。

```swift
import UIKit
import UserNotifications
import GycPushNative
import Shared

@MainActor
final class PushOwner {
    static let shared = PushOwner()
    let client: PushClient
    private init() {
        let bridge = GYCPushBridge.shared
        let driver = NativePushDriver(startNative: { config, events in
            bridge.start(
                appKey: config.appKey, channel: config.channel,
                production: config.production, launchOptions: nil,
                onRegistration: { events.registered(registrationId: $0) },
                onSignal: { events.signal(extras: $0, body: $1) },
                onAuthorization: { events.authorization(status: $0) },
                onError: { events.failed(reason: $0) }
            )
        }, stopNative: {
            bridge.stop()
        })
        client = PushClient(driver: driver)
        bridge.onClick = { [weak self] id, fields, body in
            self?.client.captureClick(interactionId: id, extras: fields, body: body)
        }
    }

    func startAfterConsent(appKey: String, channel: String, production: Bool) {
        let config = PushConfig(appKey: appKey, channel: channel, production: production)
        _ = client.start(config: config)
    }
}
```

在 didFinishLaunching 中提前执行 `_ = PushOwner.shared` 安装点击入口。已有隐私同意时尽早调用 startAfterConsent，首次同意则等用户选择后再启动。示例通过 Scene 处理冷启动，SDK 的 launchOptions 传 nil；如宿主需传启动参数，可在启动时传入原始 options。业务层检查 start 结果并订阅 state、signals、pendingClicks，撤回同意时调用 client.stop()。

## 系统回调

宿主保留通知中心代理。以下方法按注释分别合入现有代理，对多推送来源先由宿主判断归属；已有 completion 时应沿用唯一的完成路径。

```swift
// AppDelegate
func application(_ application: UIApplication,
                 didRegisterForRemoteNotificationsWithDeviceToken deviceToken: Data) {
    GYCPushBridge.shared.registerDeviceToken(deviceToken)
}

// SceneDelegate 的 willConnectTo 内
if let response = connectionOptions.notificationResponse {
    GYCPushBridge.shared.capture(response)
}

// UNUserNotificationCenterDelegate
func userNotificationCenter(_ center: UNUserNotificationCenter,
                            didReceive response: UNNotificationResponse,
                            withCompletionHandler done: @escaping () -> Void) {
    DispatchQueue.main.async {
        GYCPushBridge.shared.capture(response)
        done()
    }
}

func userNotificationCenter(_ center: UNUserNotificationCenter,
                            willPresent notification: UNNotification,
                            withCompletionHandler done: @escaping (UNNotificationPresentationOptions) -> Void) {
    done([.list])
}
```

- 宿主决定授权时机，调用系统 requestAuthorization，启动后在主线程调用 UIApplication.shared.registerForRemoteNotifications()。授权结果及 App 恢复前台时调用 GYCPushBridge.shared.refreshAuthorization()。宿主自行处理 APNs 注册失败。认证组件与 APNs deviceToken 都不能替代极光 Registration ID。
- 仅接收远程通知默认点击。Scene 和代理使用同一个系统通知标识及投递时间，交由同一 PushClient 短时去重。关闭通知和自定义操作由宿主处理。前台是否播放声音、展示横幅由宿主决定，在线信号由极光自定义消息的 extras 提供。
- [极光通知与自定义消息](https://docs.jiguang.cn/jpush/practice/intent_ios) 的扩展位置不同。APNs 根级忽略 aps 与 _j_ 前缀的保留字段，支持平铺字段或嵌套 extras 字典。两处同时出现业务字段时整条拒收，防止目标和校验条件分离。自定义消息的 userInfo.content 和通知正文只用于诊断，业务只取自定义消息的 extras 字典，无扩展也发出空信号。扩展值均须为字符串，包含非字符串的载荷整条拒收。宿主校验身份、有效期及目标，空字段不能直接导航。
- 同一轮注册的首次异步查询和登录通知只转交一次相同的 Registration ID。后续登录改变标识时重新转交。查询失败后仍可通过登录事件恢复。
- stop 立即撤销两个观察者，隔离旧异步回调并请求极光异步暂停。不能保证服务端解绑成功、清除通知中心记录或停止共用 JCore。重启需保持相同配置，切换应用身份必须重新启动进程。首次初始化前关闭极光提供的 SSID、BSSID、基站和 GPS 采集开关。若共用 JCore，宿主还需在认证组件首次初始化前核对其独立的隐私同意与采集设置。两者应使用相同的应用身份。

## 本地回归

在 macOS 的组件根目录执行下列命令。使用 Foundation 运行真实字段解析逻辑，覆盖 APNs 平铺、嵌套、混合输入和自定义消息缺失及异常扩展。

```sh
out="$(mktemp -d)"
xcrun --sdk macosx clang -Wall -Werror -fobjc-arc -framework Foundation ios/Tests/PushFields.m -o "$out/test" && "$out/test"
```

首次评审使用 JPush 6.3.0、JCore 5.5.1、JVerification 3.4.7 和运营商库将 Objective-C 桥链接到独立 arm64 设备与模拟器目标。实际宿主仍需验证 KMP framework、冷启动双回调、APNs 注册和真实投递、推送与认证的初始化顺序及暂停后的取号行为。

旧版 GycJVerificationNative 固定 JCore 5.5.1，与本组件不能直接共装。需同时使用约束为 5.6.0 的认证组件，并检查 Podfile.lock。
