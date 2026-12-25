package consumer

import io.github.gycrosskit.push.NativePushDriver
import io.github.gycrosskit.push.PushClient
import io.github.gycrosskit.push.PushConfig
import io.github.gycrosskit.push.PushEvents
import io.github.gycrosskit.push.PushState
import io.github.gycrosskit.push.StartResult

fun nativeClient(start: (PushConfig, PushEvents) -> Unit, stop: () -> Unit) =
    PushClient(NativePushDriver(start, stop))

fun startWithConsent(client: PushClient, config: PushConfig): StartResult = client.start(config)

fun snapshot(client: PushClient): PushState = client.state.value

suspend fun receive(client: PushClient, signal: (Map<String, String>) -> Unit) =
    client.signals.collect { signal(it.extras) }

fun transfer(client: PushClient, accept: (Map<String, String>) -> Boolean) {
    for (click in client.pendingClicks.value) {
        if (client.isPending(click.clickId) && accept(click.extras)) client.acknowledge(click.clickId)
    }
}

fun revoke(client: PushClient) = client.stop()
