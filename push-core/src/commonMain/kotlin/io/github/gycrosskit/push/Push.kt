package io.github.gycrosskit.push

/** 由宿主在取得隐私同意后传入。不得传入服务端密钥。 */
data class PushConfig(val appKey: String, val channel: String, val production: Boolean) {
    override fun toString() = "PushConfig(production=$production)"
}

enum class PushPermission { UNKNOWN, GRANTED, DENIED, UNSUPPORTED }
enum class PushStatus { IDLE, STARTING, REGISTERED, FAILED, STOPPED }

data class PushState(
    val status: PushStatus = PushStatus.IDLE,
    val registrationId: String? = null,
    val permission: PushPermission = PushPermission.UNKNOWN,
    val error: String? = null,
) {
    override fun toString() = "PushState(status=$status, permission=$permission)"
}

/** ACCEPTED 只表示受理。注册完成以 PushState 为准。 */
enum class StartResult { ACCEPTED, ALREADY_STARTED, CONFLICT, INVALID_CONFIG, FAILED }
enum class StopResult { STOPPED, LIMITED }
enum class ClickDrop { EXPIRED, OVERFLOW }

class PushSignal internal constructor(val extras: Map<String, String>)

class PushClick internal constructor(
    val clickId: String,
    val receivedAtMillis: Long,
    internal val deadline: Long,
    val extras: Map<String, String>,
    internal val body: String?,
)

/** 生命周期与事件均在主线程串行执行。每次 start 使用独立的 events，不缓存跨会话回调。 */
interface PushDriver {
    fun start(config: PushConfig, events: PushEvents)
    fun stop(): StopResult
}

interface PushEvents {
    fun registered(registrationId: String)
    fun permission(value: PushPermission)
    fun failed(reason: String)
    fun signal(extras: Map<String, String>, body: String? = null)
    fun clicked(interactionId: String, extras: Map<String, String>)

    fun authorization(status: String) = permission(
        when (status) {
            "granted" -> PushPermission.GRANTED
            "denied" -> PushPermission.DENIED
            "unsupported" -> PushPermission.UNSUPPORTED
            else -> PushPermission.UNKNOWN
        }
    )
}

/** 由 Swift 或鸿蒙宿主接入原生 SDK。系统仍可能投递已下发的通知。 */
class NativePushDriver(
    private val startNative: (PushConfig, PushEvents) -> Unit,
    private val stopNative: () -> Unit,
) : PushDriver {
    override fun start(config: PushConfig, events: PushEvents) = startNative(config, events)
    override fun stop(): StopResult {
        stopNative()
        return StopResult.LIMITED
    }
}
