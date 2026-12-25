# GY CrossKit Push

面向需要接收推送的 Android、iOS 和鸿蒙宿主。

- `push-core` 提供 KMP 注册状态、在线信号、通知点击暂存与确认。共同 API 位于 `io.github.gycrosskit.push`。
- 原生层接入极光。Android 随 core 提供，iOS 使用 Git Pod，鸿蒙使用独立 HAR 模块。安装和回调由进程级原生入口负责。
- 无 UI、Kuikly 或 InAppMessage 依赖。宿主决定权限申请、账号关联、内容校验、页面跳转和弹窗展示。

参见[功能与平台差异](docs/功能与平台差异.md)、[Android](docs/Android.md)、[iOS](docs/iOS.md)、[鸿蒙](docs/鸿蒙.md)。

## 配套版本

- Maven 使用 `com.github.gycrosskit.push:push-core:0.1.1`。Android 和 JVM 输出 Java 11 字节码。Maven `0.1.0` 未通过发布检查，请勿使用。
- iOS 使用 `pod 'GycPushNative', :git => 'https://github.com/gycrosskit/push.git', :tag => 'native-0.1.0'`。
- 鸿蒙在受信私仓执行 `ohpm install @gycrosskit/push-native@0.1.0`。

## 最小接入

先按对应平台说明安装入口。Android 在主进程调用 `AndroidPush.install(applicationContext)` 即可取得客户端。iOS、鸿蒙用 `NativePushDriver` 将宿主已有的原生通道接到同一个 `PushClient`。每进程只创建一次，所有入口和订阅在主线程串行运行，页面重建时不重复安装。

在取得隐私同意后启动。下面的 `scope` 由宿主持有，`storeOrReject` 在待处理意图已保存或明确拒收时返回。宿主应在会话可用后才消费，与注销时的取消和解绑配套。

```kotlin
import io.github.gycrosskit.push.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

fun connectAfterConsent(
    scope: CoroutineScope,
    push: PushClient,
    config: PushConfig,
    onState: (PushState) -> Unit,
    refresh: (PushSignal) -> Unit,
    storeOrReject: suspend (PushClick) -> Unit,
): StartResult {
    scope.launch { push.state.collect { onState(it) } }
    // 先完成在线信号订阅，再允许 SDK 同步回调。
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
        push.signals.collect { refresh(it) }
    }
    scope.launch {
        push.pendingClicks.collect { queue ->
            for (click in queue) {
                if (!push.isPending(click.clickId)) continue
                storeOrReject(click)
                push.acknowledge(click.clickId)
            }
        }
    }
    return push.start(config)
}
```

仅安装一次上述订阅。初始化失败时只重试 `push.start(config)`。同意撤回时取消宿主消费任务，调用 `push.stop()` 并处理后端解绑。冷启动已明确拒绝授权时也调用 stop 清空待处理点击。系统通知开关与隐私同意分别管理。

## 排查推送问题

在取得隐私同意后、调用 start 前设置 `push.logger = { line -> appLogger.info(line) }`，其中 appLogger 由宿主提供。默认关闭，无持久化及网络上报。使用主线程非阻塞日志接口，勿在日志回调内控制生命周期。stop 后自动解除，重新同意时重新设置。

- `start result` 与 `registered` 区分启动受理和拿到注册标识。失败仅记录已知类别或受限的厂商数字错误码。
- `signal received subscribed=false` 表示信号到达时没有在线订阅者。检查订阅时机，宿主在恢复前台时补查。
- `click queued` 与 `click acknowledged` 通过进程内自增序号关联。重复、过期和容量淘汰分别记录。过早到达的冷启动点击可以从启动日志的 pending 数量排查。
- 启用后输出 AppKey、注册 ID、消息正文及扩展参数，包含消息携带的手机号和跳转地址。组件不读取账号。仅按键名排除部分凭据，正文和 URL 中的嵌套值仍会原样输出。请勿下发密钥，宿主应控制访问、转发及留存。日志仅覆盖进入共同层的事件。宿主仍需核对原生入口、通道和权限，无需开启厂商调试日志。

## 扩展

扩展字段约定为平铺字符串。新增消息时由宿主解释字段，SDK 层不维护业务类型枚举。通知内容视为外部输入，宿主先校验身份、权限、有效期和目标白名单。在线信号可丢失，宿主在启动和恢复时独立补查。

替换推送服务时实现 `PushDriver`，每次启动只向本次收到的 `PushEvents` 回报。需要彻底移除 Android 极光依赖的宿主目前仍需调整 Android 构建与清单。当前版本只交付极光实现。

本项目代码采用 Apache-2.0，厂商 SDK 适用各自许可。仓库不包含厂商二进制、应用身份配置或服务端密钥。

## 构建和独立消费

使用 JDK 21，配置 Android SDK 36、Xcode、CocoaPods 和 HarmonyOS 命令行工具。CI 分平台调用 `bash scripts/build.sh compile --platform android`，iOS 和鸿蒙将平台参数分别换为 `ios`、`harmony`。本地验证在干净检出中执行下列命令，候选只写入本地构建目录。

```bash
export VERSION=0.1.1
bash scripts/build.sh package --platform maven
bash gradlew :push-core:jvmTest :push-core:testDebugUnitTest
bash gradlew -p verification-consumer -PlocalArtifacts=true -PpushVersion="$VERSION" compileDebugKotlinAndroid compileKotlinIosArm64 compileKotlinIosX64 linkDebugFrameworkIosSimulatorArm64 compileKotlinOhosArm64
bash verification/verify-ios.sh
bash scripts/build.sh compile --platform harmony
bash verification-ohos/verify.sh
node --test ohos/tests/push.test.cjs
```

消费工程从本地 Maven 读取 Push，Android 校验三个 SDK 的实际运行时版本。独立 Swift 工程链接导出的 KMP framework 和本地 Pod。鸿蒙独立工程安装本轮 HAR 并检查内容。使用官方解压包离线验证时，可设置 GYC_JPUSH_POD_DIR 和 GYC_JCORE_POD_DIR 指向对应 Podspec 目录。
