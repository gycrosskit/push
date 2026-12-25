package consumer

import android.content.Context
import cn.jiguang.verifysdk.api.JVerificationInterface
import io.github.gycrosskit.push.AndroidPush
import io.github.gycrosskit.push.PushClient

fun install(context: Context): PushClient = AndroidPush.install(context)
fun verificationReady(): Boolean = JVerificationInterface.isInitSuccess()
fun refreshPermission() = AndroidPush.refreshPermission()
