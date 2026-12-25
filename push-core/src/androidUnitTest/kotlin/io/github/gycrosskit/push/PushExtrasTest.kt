package io.github.gycrosskit.push

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PushExtrasTest {
    @Test fun missingOrOverlappingNotificationIdsDoNotCollapseUnrelatedClicks() {
        assertEquals("", interactionId(null, 0))
        assertEquals("", interactionId(" ", -1))
        assertEquals("notification-7", interactionId(null, 7))
        assertEquals("message-notification-7", interactionId("notification-7", 7))
    }

    @Test fun acceptsUnknownStringFieldsAndKeepsTypesOpaque() {
        assertEquals(
            mapOf("key" to "001", "future" to "true"),
            parseExtras("""{"key":"001","future":"true"}"""),
        )
        assertEquals(emptyMap(), parseExtras(null))
    }

    @Test fun rejectsEntirePayloadWhenAFieldIsMalformed() {
        for (invalid in listOf("false", "1", "null", "[]", "{}")) {
            assertNull(parseExtras("""{"target":"detail","policy":$invalid}"""))
        }
        assertNull(parseExtras("not JSON"))
    }
}
