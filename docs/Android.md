# Android 接入

`push-core` 的 Android 库以 API 24 为最低版本。内部使用 JPush 6.3.1 和 JCore 5.6.0，不依赖认证组件。宿主同时接入 JVerification 时，两者共用同一个应用身份和一份 JCore。无需重复添加厂商 AAR。

## 配置和启动

请在宿主主清单的 application 中显式移除自动初始化入口。只依赖库清单时，认证 AAR 的合并优先级可能更高，导致隐私同意前仍有初始化入口。检查各变体的最终合并清单。manifest 根节点需声明 `xmlns:tools="http://schemas.android.com/tools"`。

```xml
<provider android:name="cn.jpush.android.service.InitProvider" tools:node="remove" />
```

在每个变体的 `manifestPlaceholders` 中注入 `JPUSH_APPKEY` 和 `JPUSH_CHANNEL`，均使用字符串。AppKey 来自宿主的构建配置，客户端无需服务端密钥。配置示例使用宿主提供的 `appKey` 和 `channel`。

```kotlin
android {
    defaultConfig {
        manifestPlaceholders["JPUSH_APPKEY"] = appKey
        manifestPlaceholders["JPUSH_CHANNEL"] = channel
    }
}
```

在应用主进程的 `Application.onCreate` 中安装一次。所有宿主入口都在主线程调用。

```kotlin
val push = AndroidPush.install(applicationContext)
if (hasPrivacyConsent) {
    val result = push.start(PushConfig(appKey, channel, production))
    // 处理 result，随后以 push.state 中的注册状态和 Registration ID 为准。
}
```

- `install` 重复调用返回同一客户端，后续可取 `AndroidPush.client`。首次同意后再调用 `start`。运行时配置与清单不一致时返回失败，错误为 `JPUSH_MANIFEST_MISMATCH`。Android 使用打包配置选择应用，`production` 不会切换极光应用。
- 宿主决定通知授权时机，包括 Android 13 及以上版本的运行时权限。授权结果返回或从系统设置恢复时调用 `AndroidPush.refreshPermission()`。授权表示应用通知总开关状态，单个通知渠道仍可能关闭。
- 在撤回或明确拒绝隐私同意时调用 `push.stop()` 清空未移交点击。已启动时组件调用 `stopPush`，返回 `LIMITED`，不卸载共享 JCore，不清除系统通知。宿主分别管理认证授权和后端设备绑定。重新同意后可再次 `start`。同进程停止后再启动会主动请求恢复，避免异步暂停尚未写入缓存导致漏发恢复请求。最终送达仍需实测。

## 隐私与认证共存

- `install` 不调用极光 API。首次隐私同意前，宿主还应阻止一键登录及厂商 SDK 提前初始化。系统通知权限被拒绝时只更新通知授权状态，不能据此推断用户撤回隐私同意。
- 按[极光隐私合规说明](https://docs.jiguang.cn/jpush/practice/compliance)，当前 JCore 5.6.0 在没有显式设置过 `JCollectionAuth.setAuth(context, false)` 时会自行处理授权状态。若宿主曾全局关闭，需在重新获得同意后统一恢复。组件不擅自切换全局授权，以免覆盖认证或其他共用 SDK 的隐私决策。
- 启动时在 `JPushInterface.init` 前通过 `JPushCollectControl` 请求关闭 IMEI、IMSI、MAC、SSID、BSSID、基站和 Wi-Fi 信息采集。开关不移除合并权限，也不能替代审查全应用的实际采集行为。共用 JCore 时应验证认证先启动、推送先启动和暂停推送后三种情况下的运营商登录。

## 消息与点击

自定义消息的 `extra` 转为 `signals`。系统通知点击的 `notificationExtras` 转为 `pendingClicks`。扩展字段使用平铺字符串，包括数字和布尔值的字符串表示。任何非字符串值都会导致整条事件被丢弃。未提供扩展时传递空映射。宿主对字段做白名单和业务准入检查。

按[极光通知点击说明](https://docs.jiguang.cn/jpush/practice/intent)为每条通知选择一条入口。

1. **SDK 点击回调**。不配置目标地址时，组件的 `onNotifyMessageOpened` 处理点击，并以 SDK 消息 ID 或正数通知编号短时去重。两者均不可用时不共用默认编号，交由宿主合并在途导航。接收器可在业务订阅前创建客户端并暂存点击。组件不会从广播中强行启动 Activity，需分别验证各通道是否按预期拉起宿主。
2. **指定目标 Activity**。宿主在 `onCreate` 和 `onNewIntent` 中识别本应用约定的通知格式，提取经过校验的交互标识及扩展后调用 `AndroidPush.captureClick(interactionId, extras, body)`。可选正文 body 只用于诊断。即使 URI 为空也要检查通知扩展。重建时不要重新提交同一个 Intent。不要将任意外部 Intent 的 extras 直接传给业务导航。

宿主收到点击后先检查当前授权与账号，再保存待处理意图或明确拒绝，最后调用 `push.acknowledge(clickId)`。点击缓存只在当前进程内有效。点击时间以 SDK 回调入口为准。转回主线程时会核对所属会话，首次冷启动排队的点击不能跨过停止操作。若厂商在重新启动后才首次交付旧消息，组件无法凭 SDK 回调判断原账号，仍需宿主校验。

## 接入检查

- 检查合并清单中不存在 `cn.jpush.android.service.InitProvider`，包括同时接入认证的变体。该 Provider 为共享入口，认证和推送均应在取得同意后显式初始化。保留 SDK 的 DataProvider，按[极光合规说明](https://docs.jiguang.cn/jpush/practice/compliance)核验同意前的实际行为。
- 组件声明一个默认进程的非导出接收器和一个 `:pushcore` 的非导出 JCommonService 子类。请勿重复声明。SDK 子进程不安装业务订阅，进程之间不共享 Kotlin 状态。
- JPush AAR 还声明位置、设备信息、应用列表、Wi-Fi 和存储等可选权限。宿主结合认证等依赖审查最终清单，按需移除未使用权限。组件不会发起这些授权。
- 检查发布变体的依赖树中仅有 JCore 5.6.0，并在压缩包中验证真实设备注册、权限拒绝、前台消息、冷启动和热启动点击、停止与重启，以及同时接入认证时的运营商登录。

## 压缩构建排查

JPush 6.3.1 的采集配置 Builder 在桌面 JVM 直接加载时可触发 VerifyError。API 24 隔离测试中 D8 和 R8 都保留栈图警告，但 Push 独立压缩 APK 能执行。若同时引入 JVerification 3.4.8，联通认证代码可能依赖 Bouncy Castle。先检查 releaseRuntimeClasspath 和 R8 缺失类报告。独立样例补充 org.bouncycastle:bcprov-jdk18on:1.81 后通过，仅为该样例的验证组合。实际宿主按已有依赖与厂商要求核验，不要全局忽略警告或关闭字节码校验。
