package io.github.gycrosskit.push

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Clock
import kotlin.time.ExperimentalTime

@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
class PushClientTest {
    private class Driver : PushDriver {
        var stops = 0
        var starts = 0
        var fail = false
        lateinit var events: PushEvents
        override fun start(config: PushConfig, events: PushEvents) {
            this.events = events
            starts++
            if (fail) error("vendor detail")
        }
        override fun stop(): StopResult {
            stops++
            if (fail) error("stop detail")
            return StopResult.LIMITED
        }
    }

    private val config = PushConfig("test-key", "test", false)
    private val driver = Driver()
    private fun TestScope.client() = PushClient(driver, backgroundScope) { testScheduler.currentTime }

    @Test fun startIsExplicitAndChecksAllConfigurationFields() = runTest {
        val client = client()
        assertEquals(StartResult.INVALID_CONFIG, client.start(config.copy(appKey = " ")))
        assertEquals(0, driver.starts)
        assertEquals(StartResult.ACCEPTED, client.start(config))
        assertEquals(StartResult.ALREADY_STARTED, client.start(config.copy()))
        for (other in listOf(config.copy(appKey = "other"), config.copy(channel = "other"), config.copy(production = true))) {
            assertEquals(StartResult.CONFLICT, client.start(other))
        }
        assertEquals(1, driver.starts)
        client.stop()
        assertEquals(StartResult.CONFLICT, client.start(config.copy(production = true)))
        assertFalse(config.toString().contains(config.appKey))
    }

    @Test fun permissionAndRegistrationAreIndependent() = runTest {
        val client = client()
        client.start(config)
        driver.events.authorization("denied")
        driver.events.registered(" ")
        assertEquals(PushStatus.STARTING, client.state.value.status)
        driver.events.registered("secret-id")
        assertEquals(PushState(PushStatus.REGISTERED, "secret-id", PushPermission.DENIED), client.state.value)
        assertFalse(client.state.value.toString().contains("secret-id"))
        driver.events.authorization("granted")
        assertEquals(PushPermission.GRANTED, client.state.value.permission)
        driver.events.authorization("unsupported")
        assertEquals(PushPermission.UNSUPPORTED, client.state.value.permission)
        driver.events.authorization("unexpected")
        assertEquals(PushPermission.UNKNOWN, client.state.value.permission)
    }

    @Test fun vendorExceptionDoesNotLeakAndCanRetry() = runTest {
        val client = client()
        driver.fail = true
        assertEquals(StartResult.FAILED, client.start(config))
        assertEquals("start_failed", client.state.value.error)
        driver.events.registered("stale")
        assertEquals(PushStatus.FAILED, client.state.value.status)
        driver.fail = false
        assertEquals(StartResult.ACCEPTED, client.start(config))
        assertEquals(1, driver.stops)
        driver.events.registered("id")
        assertNull(client.state.value.error)
        driver.fail = true
        assertEquals(StopResult.LIMITED, client.stop())
        assertEquals(PushStatus.STOPPED, client.state.value.status)
    }

    @Test fun nativeDriverForwardsCallbacksAndReportsLimitedStop() = runTest {
        var stopped = false
        val bridge = NativePushDriver({ requested, events ->
            assertEquals(config, requested)
            events.registered("native")
        }, { stopped = true })
        val client = PushClient(bridge, backgroundScope) { testScheduler.currentTime }
        assertEquals(StartResult.ACCEPTED, client.start(config))
        assertEquals("native", client.state.value.registrationId)
        assertEquals(StopResult.LIMITED, client.stop())
        assertTrue(stopped)
    }

    @Test fun retainedClicksAreSnapshotsAndAcknowledgementIsSelective() = runTest {
        val client = client()
        val extras = mutableMapOf("id" to "a")
        client.captureClick("one", extras)
        extras["id"] = "b"
        client.start(config)
        driver.events.clicked("two", extras)
        val (a, b) = client.pendingClicks.value
        assertEquals("a", a.extras["id"])
        client.acknowledge(b.clickId)
        client.acknowledge(b.clickId)
        assertEquals(listOf(a), client.pendingClicks.value)
        assertTrue(client.isPending(a.clickId))
    }

    @Test fun duplicateCallbacksAfterAckDoNotBlockLaterInteractions() = runTest {
        val client = client()
        client.captureClick("same", emptyMap())
        val id = client.pendingClicks.value.single().clickId
        client.acknowledge(id)
        advanceTimeBy(1999)
        client.captureClick("same", emptyMap())
        assertTrue(client.pendingClicks.value.isEmpty())
        advanceTimeBy(1)
        client.captureClick("same", emptyMap())
        assertNotEquals(id, client.pendingClicks.value.single().clickId)
    }

    @Test fun boundedQueueReportsOverflowAndExpiryWithoutNewEvents() = runTest {
        val client = client()
        val losses = mutableListOf<ClickDrop>()
        backgroundScope.launch { client.clickDrops.toList(losses) }
        runCurrent()
        repeat(9) { client.captureClick("tap-$it", mapOf("index" to it.toString())) }
        runCurrent()
        assertEquals((1..8).map(Int::toString), client.pendingClicks.value.map { it.extras.getValue("index") })
        assertEquals(listOf(ClickDrop.OVERFLOW), losses)
        advanceTimeBy(300_000)
        runCurrent()
        assertTrue(client.pendingClicks.value.isEmpty())
        assertEquals(8, losses.count { it == ClickDrop.EXPIRED })
    }

    @Test fun delayedNativeCallbackKeepsOriginalLifetime() = runTest {
        val client = client()
        val now = Clock.System.now().toEpochMilliseconds()
        client.captureClickAt("expired", emptyMap(), now - 300_001)
        assertTrue(client.pendingClicks.value.isEmpty())
        client.captureClick("new", emptyMap())
        client.captureClickAt("old", mapOf("key" to "old"), now - 290_000)
        assertEquals("old", client.pendingClicks.value.first().extras["key"])
        advanceTimeBy(11_000)
        runCurrent()
        assertTrue(client.pendingClicks.value.single().extras.isEmpty())
    }

    @Test fun stopBeforeConsentClearsNativeAndLocalBuffersOnce() = runTest {
        val client = client()
        client.captureClick("tap", emptyMap())
        repeat(2) { assertEquals(StopResult.LIMITED, client.stop()) }
        client.captureClick("late", emptyMap())
        assertEquals(0, driver.starts)
        assertEquals(1, driver.stops)
        assertTrue(client.pendingClicks.value.isEmpty())
    }

    @Test fun oldSessionAndQueuedSignalsAreDiscardedAcrossRestart() = runTest {
        val client = client()
        client.start(config)
        val old = driver.events
        old.signal(emptyMap())
        val received = mutableListOf<PushSignal>()
        backgroundScope.launch { client.signals.toList(received) }
        runCurrent()
        assertTrue(received.isEmpty())
        old.signal(emptyMap())
        client.stop()
        client.start(config)
        old.registered("old")
        old.permission(PushPermission.GRANTED)
        old.clicked("tap", emptyMap())
        old.failed("late")
        old.signal(emptyMap())
        driver.events.signal(mapOf("id" to "new"))
        runCurrent()
        assertEquals("new", received.single().extras["id"])
        assertTrue(client.pendingClicks.value.isEmpty())
        assertEquals(PushState(PushStatus.STARTING), client.state.value)
    }

    @Test fun expiryObserverCanEnqueueWithoutLosingTheNextClick() = runTest {
        val client = client()
        client.captureClick("first", emptyMap())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            client.clickDrops.first()
            client.captureClick("second", mapOf("id" to "second"))
        }
        advanceTimeBy(300_000)
        runCurrent()
        assertEquals("second", client.pendingClicks.value.single().extras["id"])
    }

    @Test fun revokingConsentFromExpiryObserverCannotRestoreClicks() = runTest {
        val client = client()
        client.captureClick("first", emptyMap())
        advanceTimeBy(1000)
        client.captureClick("second", emptyMap())
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            client.clickDrops.first()
            client.stop()
        }
        advanceTimeBy(299_000)
        runCurrent()
        assertEquals(PushStatus.STOPPED, client.state.value.status)
        assertTrue(client.pendingClicks.value.isEmpty())
    }

    @Test fun lateAcknowledgementReportsExpiryBeforeTimerCanRun() = runTest {
        val client = client()
        val losses = mutableListOf<ClickDrop>()
        backgroundScope.launch { client.clickDrops.toList(losses) }
        client.captureClick("tap", emptyMap())
        val id = client.pendingClicks.value.single().clickId
        advanceTimeBy(300_000)
        assertFalse(client.isPending(id))
        client.acknowledge(id)
        runCurrent()
        assertEquals(listOf(ClickDrop.EXPIRED), losses)
    }
}
