package io.github.gycrosskit.push

import android.content.Context
import cn.jpush.android.api.CmdMessage
import cn.jpush.android.api.CustomMessage
import cn.jpush.android.api.JPushInterface
import cn.jpush.android.api.NotificationMessage
import cn.jpush.android.service.JCommonService
import cn.jpush.android.service.JPushMessageReceiver
import org.json.JSONException
import org.json.JSONObject

internal class PushService : JCommonService()

/** 清单接收器运行在应用默认进程，与 :pushcore 服务不共享静态状态。 */
internal class PushReceiver : JPushMessageReceiver() {
    override fun onRegister(context: Context, registrationId: String?) {
        if (!registrationId.isNullOrBlank()) AndroidPush.dispatch { it.registered(registrationId) }
    }

    override fun onConnected(context: Context, connected: Boolean) {
        if (connected) AndroidPush.dispatch { refreshRegistration(context, it) }
    }

    override fun onCommandResult(context: Context, command: CmdMessage) {
        if (command.cmd == JPushInterface.TYPE_INIT && command.errorCode != 0) {
            val reason = "JPUSH_INIT_${command.errorCode}"
            AndroidPush.dispatch { it.failed(reason) }
        }
    }

    override fun onNotificationSettingsCheck(context: Context, enabled: Boolean, source: Int) {
        AndroidPush.dispatch { AndroidPush.refreshPermission() }
    }

    override fun onMessage(context: Context, message: CustomMessage) {
        val raw = message.extra
        val body = message.message
        AndroidPush.dispatch { events -> parseExtras(raw)?.let { events.signal(it, body) } }
    }

    override fun onNotifyMessageOpened(context: Context, message: NotificationMessage) {
        val id = interactionId(message.msgId, message.notificationId)
        AndroidPush.opened(context.applicationContext, id, message.notificationExtras, message.notificationContent)
    }
}

// 缺少真实 ID 时不共用默认值，避免误吞两条不同通知的点击。
internal fun interactionId(messageId: String?, notificationId: Int): String = when {
    !messageId.isNullOrBlank() -> "message-$messageId"
    notificationId > 0 -> "notification-$notificationId"
    else -> ""
}

// 只传递平铺扩展。字段结构不合法时整体拒绝，防止丢掉限制字段却保留目标。
internal fun parseExtras(raw: String?): Map<String, String>? {
    if (raw.isNullOrBlank()) return emptyMap()
    val json = try {
        JSONObject(raw)
    } catch (_: JSONException) {
        return null
    }
    return buildMap {
        for (key in json.keys()) {
            val value = json.opt(key) as? String ?: return null
            put(key, value)
        }
    }
}
