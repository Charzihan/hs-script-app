package club.xiaojiawei.hsscript.listener.log

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shop is an overlay on the main menu: the game's presence log is the only place that says it is open.
 */
class PresenceLogListenerTest {

    private fun shopShownAfter(vararg lines: String, before: Boolean = false): Boolean =
        lines.fold(before) { shown, line -> PresenceLogListener.shopShownAfter(line, shown) }

    /** What the game wrote on 2026-12-02 when the shop was opened from the main menu. */
    private val opening = arrayOf(
        "D 17:28:56.1141580 UpdateMyAvailability: Available=True",
        "D 17:28:56.1451750 UpdateMyAvailabilityScheduledCallback: Available=True",
        "D 17:28:56.9610280 GetAvailabilityBlockerReason: STORE_IS_SHOWN",
        "D 17:28:56.9610280 UpdateMyAvailability: Available=False",
        "D 17:28:57.0893660 UpdateMyAvailabilityScheduledCallback: Available=False",
    )

    @Test
    fun `the shop is open from the game's STORE_IS_SHOWN line until the player is available again`() {
        assertFalse(shopShownAfter(*opening.take(2).toTypedArray()))
        assertTrue(shopShownAfter(*opening.take(3).toTypedArray()))
        assertTrue(shopShownAfter(*opening))
        // Closed 8 seconds later.
        assertFalse(shopShownAfter(*opening, "D 17:29:04.2803240 UpdateMyAvailability: Available=True"))
        assertFalse(
            shopShownAfter(
                *opening,
                "D 17:29:04.2803240 UpdateMyAvailability: Available=True",
                "D 17:29:04.3177020 UpdateMyAvailabilityScheduledCallback: Available=True",
            )
        )
    }

    @Test
    fun `other reasons for being unavailable are not the shop`() {
        // Written while the game starts up.
        assertFalse(
            shopShownAfter(
                "D 17:28:20.6938940 GetAvailabilityBlockerReason: MY_PLAYER_NOT_READY",
                "D 17:28:20.6938940 UpdateMyAvailability: Available=False",
                "D 17:28:21.1139830 GetAvailabilityBlockerReason: LOGGING_IN",
                "D 17:28:21.1139830 UpdateMyAvailability: Available=False",
            )
        )
        // A different reason replaces the shop.
        assertFalse(shopShownAfter(*opening, "D 17:30:00.0000000 GetAvailabilityBlockerReason: LOGGING_IN"))
        // Lines that say nothing about it keep the state.
        assertTrue(shopShownAfter("D 17:28:57.0893660 UpdateMyAvailabilityScheduledCallback: Available=False", before = true))
        assertFalse(shopShownAfter("", before = false))
    }
}
