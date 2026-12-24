package io.github.gycrosskit.push

import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import cn.jpush.android.api.JPushInterface
import cn.jpush.android.data.JPushCollectControl

/** 主进程唯一入口。install 不启动 SDK，也不发起系统授权。 */
object AndroidPush {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var driver: AndroidPushDriver? = null

    val client: PushClient
        get() = checkNotNull(driver) { "Call AndroidPush.install(context) first" }.client

    fun install(context: Context): PushClient {
        check(Looper.myLooper() == Looper.getMainLooper())
        driver?.let { return it.client }
        return AndroidPushDriver(context.applicationContext).also { driver = it }.client
    }

    /** 宿主从系统设置返回或收到通知权限结果后调用。 */
    fun refreshPermission() {
        driver?.refreshPermission()
    }

    // 极光 6.3.1 将清单广播转给 JCore executor。回到主线程前先固定会话，
    // 避免排队中的旧回调投递到 stop 后重新启动的 client。
    internal fun dispatch(callback: (PushEvents) -> Unit) {
        val owner = driver?.events ?: return
        main.post { if (owner === driver?.events) callback(owner) }
    }

    internal fun opened(context: Context, interactionId: String, rawExtras: String?, body: String?) {
        val owner = driver?.events
        val receivedAt = System.currentTimeMillis()
        val extras = parseExtras(rawExtras) ?: return
        main.post {
            val platform = driver
            // 只有首次冷启动允许无主点击。撤回前排队的回调不能跨过 stop。
            if (owner == null && platform?.hasStopped == true) return@post
            if (owner != null && owner !== platform?.events) return@post
            install(context).captureClickAt(interactionId, extras, receivedAt, body)
        }
    }

    /** 仅用于选择显式目标 Activity 的宿主。不要同时转交 SDK 默认点击。 */
    fun captureClick(interactionId: String, extras: Map<String, String>, body: String? = null) {
        client.captureClick(interactionId, extras, body)
    }
}

private class AndroidPushDriver(private val context: Context) : PushDriver {
    val client = PushClient(this)
    private var resumeRequested = false
    var hasStopped = false
        private set
    @Volatile var events: PushEvents? = null
        private set

    override fun start(config: PushConfig, events: PushEvents) {
        // Android 的 appKey 和渠道在打包时确定，拒绝把其他品牌的配置绑定到本安装。
        val metadata = context.packageManager
            .getApplicationInfo(context.packageName, PackageManager.GET_META_DATA).metaData
        if (metadata?.getString("JPUSH_APPKEY") != config.appKey ||
            metadata.getString("JPUSH_CHANNEL") != config.channel
        ) {
            events.failed("JPUSH_MANIFEST_MISMATCH")
            return
        }

        this.events = events
        val control = JPushCollectControl.Builder()
            .imei(false).imsi(false).mac(false).ssid(false).bssid(false).cell(false).wifi(false)
            .build()
        JPushInterface.setCollectControl(context, control)
        JPushInterface.init(context)
        // stopPush 异步下发到服务。快速重启时本地 isPushStopped 可能尚未变为 true。
        if (resumeRequested || JPushInterface.isPushStopped(context)) {
            JPushInterface.resumePush(context)
            resumeRequested = false
        }
        refreshPermission()
        if (this.events === events) refreshRegistration(context, events)
    }

    fun refreshPermission() {
        val active = events ?: return
        val enabled = context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled()
        active.permission(when (enabled) {
            true -> PushPermission.GRANTED
            false -> PushPermission.DENIED
            null -> PushPermission.UNKNOWN
        })
    }

    override fun stop(): StopResult {
        hasStopped = true
        if (events == null) return StopResult.STOPPED
        events = null
        resumeRequested = true
        JPushInterface.stopPush(context)
        // stopPush 不卸载共享 JCore，也不保证撤销既有系统通知。
        return StopResult.LIMITED
    }
}

internal fun refreshRegistration(context: Context, events: PushEvents) {
    JPushInterface.getRegistrationID(context)?.takeIf { it.isNotBlank() }?.let(events::registered)
}
