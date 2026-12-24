package io.github.gycrosskit.push

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.TimeSource

/**
 * 一个进程持有一个实例。生命周期方法和平台入口由宿主在主线程串行调用。
 * 仅缓存进程内点击。订阅者保存或拒收后确认，业务重试由宿主负责。
 */
@OptIn(kotlin.time.ExperimentalTime::class)
class PushClient internal constructor(
    private val driver: PushDriver,
    private val scope: CoroutineScope,
    private val elapsed: () -> Long,
) {
    constructor(driver: PushDriver) : this(driver, CoroutineScope(Dispatchers.Main), monotonicMillis())

    private val current = MutableStateFlow(PushState())
    private val online = MutableSharedFlow<Pair<Session, PushSignal>>(
        extraBufferCapacity = 16, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val clicks = MutableStateFlow<List<PushClick>>(emptyList())
    private val drops = MutableSharedFlow<ClickDrop>(
        extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val state = current.asStateFlow()
    val signals = online.mapNotNull { (owner, signal) -> signal.takeIf { owner === active } }
    val pendingClicks = clicks.asStateFlow()
    val clickDrops = drops.asSharedFlow()

    /** 主线程、默认关闭。包含注册信息、消息原文及业务参数，stop 后需重新安装。 */
    var logger: ((String) -> Unit)? = null
    private var logging = false

    private fun log(message: String) {
        val sink = logger ?: return
        if (logging) return
        logging = true
        try {
            sink("Push $message".replace("\r", "\\r").replace("\n", "\\n"))
        } catch (_: Exception) {
            // 宿主日志故障不能打断 SDK 回调或改变点击确认。
        } finally {
            logging = false
        }
    }

    private fun logMessage(event: String, body: String?, extras: Map<String, String>) {
        if (logger == null) return
        val fields = extras.filterKeys { !credential.containsMatchIn(it) }
        log("$event body=${body.orEmpty()} extras=$fields")
    }

    private var installed: PushConfig? = null
    private var active: Session? = null
    private var stopping = false
    private var lastStop = StopResult.STOPPED
    private val recent = linkedMapOf<String, Long>()
    private var sequence = 0L
    private var expiry: Job? = null

    fun start(config: PushConfig): StartResult {
        val sink = logger
        val result = startSession(config)
        if (sink != null && sink === logger) {
            log("start result=$result status=${current.value.status} appKey=${config.appKey} pending=${clicks.value.size}")
        }
        return result
    }

    private fun startSession(config: PushConfig): StartResult {
        if (stopping) return StartResult.FAILED
        if (config.appKey.isBlank() || config.channel.isBlank()) return StartResult.INVALID_CONFIG
        // 原生 SDK 的应用身份属于进程。stop 不能保证解除底层绑定。
        if (installed != null && installed != config) return StartResult.CONFLICT
        if (active != null) {
            if (current.value.status != PushStatus.FAILED) return StartResult.ALREADY_STARTED
            active = null
            releaseDriver()
        }
        // 首次有效启动时交接冷点击，注册失败重试不重复输出。
        val cold = if (installed == null) clicks.value else emptyList()
        installed = config
        val session = Session()
        active = session
        current.value = PushState(PushStatus.STARTING)
        try {
            for (click in cold) {
                if (active !== session) return StartResult.FAILED
                if (isPending(click.clickId)) logMessage("click cold id=${click.clickId}", click.body, click.extras)
            }
            if (active === session) driver.start(config, session)
        } catch (_: Exception) {
            if (active === session) {
                active = null
                lastStop = releaseDriver()
                current.value = PushState(PushStatus.FAILED, error = "start_failed")
                return StartResult.FAILED
            }
        }
        return if (active !== session || current.value.status == PushStatus.FAILED) {
            StartResult.FAILED
        } else StartResult.ACCEPTED
    }

    fun stop(): StopResult {
        if (stopping || current.value.status == PushStatus.STOPPED) {
            logger = null
            return lastStop
        }
        stopping = true
        active = null
        lastStop = releaseDriver()
        expiry?.cancel()
        expiry = null
        recent.clear()
        clicks.value = emptyList()
        log("stop result=$lastStop")
        logger = null
        stopping = false
        current.value = PushState(PushStatus.STOPPED)
        return lastStop
    }

    private fun releaseDriver() = try {
        driver.stop()
    } catch (_: Exception) {
        StopResult.LIMITED
    }

    /** 系统冷启动入口可早于 SDK 初始化。interactionId 只在短窗口内去重。 */
    fun captureClick(interactionId: String, extras: Map<String, String>, body: String? = null) {
        val now = Clock.System.now().toEpochMilliseconds()
        enqueue(interactionId, extras, now, now, body)
    }

    /** 原生入口需异步解析时传入入口采集的时间，不采用消息载荷提供的时间。 */
    fun captureClickAt(interactionId: String, extras: Map<String, String>, receivedAtMillis: Long, body: String? = null) {
        enqueue(interactionId, extras, receivedAtMillis, Clock.System.now().toEpochMilliseconds(), body)
    }

    private fun enqueue(interactionId: String, extras: Map<String, String>, receivedAtMillis: Long, wall: Long, body: String?) {
        if (stopping || current.value.status == PushStatus.STOPPED) return
        if (receivedAtMillis <= wall - TTL_MS) {
            reportDrop(ClickDrop.EXPIRED)
            return
        }
        val now = elapsed()
        recent.entries.removeAll { it.value <= now }
        if (interactionId.isNotBlank()) {
            if (interactionId in recent) return log("click duplicate")
            if (recent.size >= MAX_RECENT) recent.remove(recent.keys.first())
            recent[interactionId] = now + DUPLICATE_MS
        }
        val received = receivedAtMillis.coerceAtMost(wall)
        val deadline = now + TTL_MS - (wall - received)
        val click = PushClick((++sequence).toString(), received, deadline, extras.toMap(), if (installed == null) body else null)
        val owner = active
        publish((clicks.value + click).sortedBy { it.deadline })
        if (owner != null && active === owner) logMessage("click queued id=${click.clickId} pending=${clicks.value.size}", body, click.extras)
    }

    fun acknowledge(clickId: String) {
        val current = clicks.value
        if (current.any { it.clickId == clickId }) publish(current, acknowledged = clickId)
    }

    /** 进程挂起后恢复时，主线程的计时任务可能还没有执行。 */
    fun isPending(clickId: String): Boolean = clicks.value.any { it.clickId == clickId && it.deadline > elapsed() }

    private fun publish(ordered: List<PushClick>, acknowledged: String? = null) {
        val now = elapsed()
        val valid = ordered.dropWhile { it.deadline <= now }
        val next = if (acknowledged == null) valid.takeLast(MAX_PENDING) else valid.filterNot { it.clickId == acknowledged }
        expiry?.cancel()
        expiry = next.firstOrNull()?.let { first ->
            scope.launch {
                delay((first.deadline - elapsed()).coerceAtLeast(1))
                publish(clicks.value)
            }
        }
        // 主线程订阅者可能立即 stop 或提交下一次点击。回调前必须完成队列写入。
        clicks.value = next
        if (acknowledged != null && valid.any { it.clickId == acknowledged }) {
            log("click acknowledged id=$acknowledged pending=${next.size}")
        }
        repeat(ordered.size - valid.size) { reportDrop(ClickDrop.EXPIRED) }
        if (valid.size > MAX_PENDING) reportDrop(ClickDrop.OVERFLOW)
    }

    private fun reportDrop(reason: ClickDrop) {
        drops.tryEmit(reason)
        log("click dropped reason=$reason")
    }

    private inner class Session : PushEvents {
        override fun registered(registrationId: String) {
            if (active !== this || registrationId.isBlank()) return
            if (registrationId == current.value.registrationId) return
            current.value = current.value.copy(
                status = PushStatus.REGISTERED, registrationId = registrationId, error = null,
            )
            if (active === this) log("registered registrationId=$registrationId")
        }

        override fun permission(value: PushPermission) {
            if (active !== this || current.value.permission == value) return
            current.value = current.value.copy(permission = value)
            if (active === this) log("permission status=$value")
        }

        override fun failed(reason: String) {
            if (active !== this) return
            current.value = current.value.copy(status = PushStatus.FAILED, registrationId = null, error = reason)
            // 自定义 driver 的 reason 可能含厂商原文，不能直接写入日志。
            val code = when (reason) {
                "JPUSH_MANIFEST_MISMATCH", "invalid_configuration", "empty_registration_id",
                "push_privacy_failed", "push_init_failed" -> reason
                else -> if (reason.matches(Regex("(JPUSH_INIT_|registration_)-?[0-9]{1,6}"))) reason else "unknown"
            }
            if (active === this) log("failure code=$code")
        }

        override fun signal(extras: Map<String, String>, body: String?) {
            if (active !== this) return
            val subscribed = online.subscriptionCount.value > 0
            online.tryEmit(this to PushSignal(extras.toMap()))
            if (active === this) logMessage("signal received subscribed=$subscribed", body, extras)
        }

        override fun clicked(interactionId: String, extras: Map<String, String>) {
            if (active === this) captureClick(interactionId, extras)
        }
    }

    private companion object {
        val credential = Regex("token|secret|password|authorization|cookie|signature|credential", RegexOption.IGNORE_CASE)
        const val MAX_PENDING = 8
        const val MAX_RECENT = 32
        const val TTL_MS = 300_000L
        const val DUPLICATE_MS = 2_000L

        fun monotonicMillis(): () -> Long {
            val origin = TimeSource.Monotonic.markNow()
            return { origin.elapsedNow().inWholeMilliseconds }
        }
    }
}
