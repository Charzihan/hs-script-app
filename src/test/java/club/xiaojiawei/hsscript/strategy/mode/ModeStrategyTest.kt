package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.bean.GameRect
import club.xiaojiawei.hsscript.consts.GameRationConst
import club.xiaojiawei.hsscript.strategy.mode.ScreenExit.Step
import club.xiaojiawei.hsscriptbase.enums.ModeEnum
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ModeStrategyTest {

    /** BaseInitializer looks every screen's strategy up by name and fails the start-up if one is missing. */
    @Test
    fun `every screen has a strategy class under the name the initializer derives`() {
        for (mode in ModeEnum.entries) {
            val name = mode.name.split("_").joinToString("") { it.lowercase().replaceFirstChar(Char::uppercase) }
            // Not initialised: some strategies read the configuration when they load.
            Class.forName("club.xiaojiawei.hsscript.strategy.mode.${name}ModeStrategy", false, javaClass.classLoader)
        }
    }

    @Test
    fun `the journal's back button is where a click by hand left the journal`() {
        // Measured in a 512 x 384 window: a click at (39, 332) went back to the main menu.
        val rect = JournalModeStrategy.BACK_RECT
        val contentWidth = (384 * GameRationConst.GAME_WINDOW_CONTENT_WIDTH_HEIGHT_RATIO).toInt()
        val x = 256 + rect.left * contentWidth..256 + rect.right * contentWidth
        val y = 192 + rect.top * 384..192 + rect.bottom * 384
        assertTrue(39.0 in x, "x range $x")
        assertTrue(332.0 in y, "y range $y")
        // Small enough to stay on a button whose real extent is not known: with 12 x 9 px around
        // that point, one of the script's first two clicks missed.
        assertTrue(x.endInclusive - x.start <= 7 && y.endInclusive - y.start <= 6, "$x $y")
    }

    @Test
    fun `the shop's back button is where a click by hand closed the shop`() {
        // Measured in a 512 x 384 window: a click at (480.6, 349.2) closed the shop, and neither that
        // point nor (486.5, 356.7) did anything on the main menu without the shop.
        val rect = HubModeStrategy.SHOP_BACK_RECT
        val contentWidth = (384 * GameRationConst.GAME_WINDOW_CONTENT_WIDTH_HEIGHT_RATIO).toInt()
        val x = 256 + rect.left * contentWidth..256 + rect.right * contentWidth
        val y = 192 + rect.top * 384..192 + rect.bottom * 384
        assertTrue(480.6 in x && 349.2 in y, "$x $y")
        assertTrue(x.endInclusive <= 486.6 && y.endInclusive <= 356.8, "stays inside the area that was tried: $x $y")
        // It is the Back button the other screens have in that corner.
        val back = TournamentModeStrategy.BACK_RECT
        assertTrue(rect.left >= back.left && rect.right <= back.right && rect.top >= back.top && rect.bottom <= back.bottom)
    }

    @Test
    fun `battlegrounds' back button is where a click by hand left battlegrounds`() {
        // Measured in a 512 x 384 window: the button is drawn at (471.5, 358), and a click at (470.9, 359.4)
        // went back to the main menu.
        val (x, y) = points(BaconModeStrategy.BACK_RECT)
        assertTrue(470.9 in x && 359.4 in y, "$x $y")
        assertTrue(471.5 in x && 358.0 in y, "$x $y")
    }

    @Test
    fun `the lucky draw's back arrow is where a click by hand left that screen`() {
        // Measured in a 512 x 384 window: the arrow's gold face spans x 13.3..55.0, y 322.8..346.2, and a
        // click at its centre (34, 334.5) went back to the main menu.
        val (x, y) = points(LuckyDrawModeStrategy.BACK_RECT)
        assertTrue(34.0 in x && 334.5 in y, "$x $y")
        assertTrue(x.start >= 13.3 && x.endInclusive <= 55.0 && y.start >= 322.8 && y.endInclusive <= 346.2, "$x $y")
        // The friends button below it (y 367..378.5) opens a list that covers the arrow: two clicks inside
        // the rectangle used before, at (14.8, 361) and (20, 370), ended with that list open.
        assertTrue(y.endInclusive < 361.0, "$y")
    }

    @Test
    fun `the common back button lies inside the back button of every screen that has one in that corner`() {
        val common = ScreenExit.COMMON_BACK_RECT
        assertTrue(common.left < common.right && common.top < common.bottom)
        val known = listOf(
            TournamentModeStrategy.BACK_RECT,
            BaconModeStrategy.BACK_RECT,
            CollectionmanagerModeStrategy.BACK_RECT,
            PackopeningModeStrategy.BACK_RECT,
            TavernBrawlModeStrategy.BACK_RECT,
            GameModeModeStrategy.BACK_RECT,
        )
        for (back in known) {
            assertTrue(
                common.left >= back.left && common.right <= back.right &&
                    common.top >= back.top && common.bottom <= back.bottom,
                "outside $back",
            )
        }
    }

    @Test
    fun `a screen is left by clicking back, and by a restart only when that keeps failing`() {
        val now = 1_800_000_000_000L
        val max = ScreenExit.MAX_BACK_CLICKS
        for (attempt in 0 until max) {
            assertEquals(Step.CLICK_BACK, ScreenExit.nextStep(attempt, max, 0, now))
        }
        assertEquals(Step.RESTART, ScreenExit.nextStep(max, max, 0, now))
        // Restarted for this a minute ago: leave it to the idle timeout instead of looping.
        assertEquals(Step.GIVE_UP, ScreenExit.nextStep(max, max, now - 60_000, now))
        assertEquals(Step.DONE, ScreenExit.nextStep(max + 1, max, 0, now))
        assertEquals(Step.DONE, ScreenExit.nextStep(max + 1, max, now - 60_000, now))
    }

    @Test
    fun `a screen without a known back button is left by a restart, without any click`() {
        val now = 1_800_000_000_000L
        assertEquals(Step.RESTART, ScreenExit.nextStep(0, 0, 0, now))
        assertEquals(Step.GIVE_UP, ScreenExit.nextStep(0, 0, now - 60_000, now))
        assertEquals(Step.DONE, ScreenExit.nextStep(1, 0, 0, now))
    }

    @Test
    fun `no click once the game is already switching to another screen`() {
        // Script started with the game in the journal: no screen change has been seen yet.
        assertFalse(ScreenExit.isLeaving(ModeEnum.JOURNAL, null))
        assertFalse(ScreenExit.isLeaving(ModeEnum.JOURNAL, ModeEnum.JOURNAL))
        assertTrue(ScreenExit.isLeaving(ModeEnum.JOURNAL, ModeEnum.HUB))
        assertFalse(ScreenExit.isLeaving(ModeEnum.DRAFT, ModeEnum.DRAFT))
    }

    @Test
    fun `being stuck in a screen restarts the game at most once per interval`() {
        val interval = ScreenExit.RESTART_INTERVAL_MS
        val now = 1_800_000_000_000L
        // First time since the script started.
        assertTrue(ScreenExit.mayRestart(0, now))
        // The main menu led straight back into the same screen: restarting again would loop.
        assertFalse(ScreenExit.mayRestart(now - 60_000, now))
        assertFalse(ScreenExit.mayRestart(now - interval + 1, now))
        assertTrue(ScreenExit.mayRestart(now - interval, now))
        // The clock was set back.
        assertTrue(ScreenExit.mayRestart(now + 60_000, now))
    }

    /** The x and y ranges of [rect] in points of a 512 x 384 game window. */
    private fun points(rect: GameRect): Pair<ClosedFloatingPointRange<Double>, ClosedFloatingPointRange<Double>> {
        val contentWidth = (384 * GameRationConst.GAME_WINDOW_CONTENT_WIDTH_HEIGHT_RATIO).toInt()
        return (256 + rect.left * contentWidth..256 + rect.right * contentWidth) to
            (192 + rect.top * 384..192 + rect.bottom * 384)
    }
}
