package club.xiaojiawei.hsscript.bean

import kotlin.test.Test
import kotlin.test.assertEquals

class GameRectTest {

    private fun sample(start: Double, length: Double): Set<Int> =
        (1..20_000).mapTo(HashSet()) { GameRect.randomWithin(start, length) }

    @Test
    fun `random pixel stays inside the interval`() {
        // A card in hand, in a 384 px high window: GameRect(top = 0.3675, bottom = 0.5) covers
        // 192 + 0.3675 * 384 = 333.12 down to the bottom edge of the window (384).
        val hand = sample(333.12, 50.88)
        assertEquals(333, hand.min())
        assertEquals(383, hand.max(), "384 is the first pixel row below the window")
        assertEquals(51, hand.size, "every pixel of the interval can be picked")
        // An end that is not a whole pixel: 383 is still (partly) inside.
        assertEquals(383, sample(333.12, 50.68).max())
        assertEquals((10..19).toSet(), sample(10.0, 10.0))
        // Degenerate and reversed intervals.
        assertEquals(setOf(192), sample(192.0, 0.0))
        assertEquals(setOf(192), sample(192.4, 0.3))
        assertEquals((10..19).toSet(), sample(20.0, -10.0))
    }
}
