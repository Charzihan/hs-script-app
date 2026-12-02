package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.platform.MacBattleNet.LoginPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 从战网日志判断登录页状态。日志行取自虚拟机中 Battle.net 2.53.8 的真实日志。
 */
class MacBattleNetTest {

    private fun parse(vararg lines: String) = MacBattleNet.parseLoginState(lines.asSequence())

    private val emailPage = arrayOf(
        "I 2026-11-29 03:49:15.740747 [UnifiedAuth] {Main} UAuth: setting url: resources://client/images/icon_error.png reason: missing tassadar url",
        "E 2026-11-29 03:49:15.740770 [UnifiedAuth] {Main} UAuth: tassadar Login URL is empty!",
        "I 2026-11-29 03:49:15.741286 [UnifiedAuth] {Main} UAuth: setting url: https://account.battle.net/login/en/login.app?app=app reason: reset",
        "D 2026-11-29 03:49:17.176857 [UnifiedAuth] {} UAuth: browser state changed: LoginCredential",
    )

    private val passwordPage = arrayOf(
        "D 2026-11-29 03:49:45.181302 [UnifiedAuth] {Main} UAuth: begin loading: https://account.battle.net/login/en/password?app=app",
        "D 2026-11-29 03:49:45.181422 [UnifiedAuth] {Main} UAuth: set size from headers: 400x300 popup=0",
        "D 2026-11-29 03:49:46.645793 [UnifiedAuth] {Main} UAuth: finished loading. statusCode=200 state=LoginCredential",
    )

    @Test
    fun `no login lines means unknown`() {
        assertNull(parse("I 2026-11-29 03:44:44.219552 [Main] {Main} Command line arguments: {[0]=--exec=launch WTCG}"))
    }

    @Test
    fun `login screen shows the email page first`() {
        val state = parse(*emailPage)!!
        assertTrue(state.needsLogin)
        assertEquals(LoginPage.EMAIL, state.page)
        assertEquals("https://account.battle.net/login/en/login.app?app=app", state.url)
        assertFalse(state.loaded)
    }

    @Test
    fun `password page is recognised once loaded`() {
        val loading = parse(*emailPage, passwordPage[0])!!
        assertEquals(LoginPage.PASSWORD, loading.page)
        assertFalse(loading.loaded)

        val loaded = parse(*emailPage, *passwordPage)!!
        assertTrue(loaded.needsLogin)
        assertEquals(LoginPage.PASSWORD, loaded.page)
        assertTrue(loaded.loaded)
        assertTrue(loaded.events > parse(*emailPage)!!.events)
    }

    @Test
    fun `other pages and states`() {
        val other = parse(*emailPage, *passwordPage,
            "D 2026-11-29 03:50:01.000000 [UnifiedAuth] {Main} UAuth: begin loading: https://account.battle.net/login/en/authenticator?app=app")!!
        assertEquals(LoginPage.OTHER, other.page)
        assertTrue(other.needsLogin)

        val done = parse(*emailPage, *passwordPage,
            "D 2026-11-29 03:50:05.000000 [UnifiedAuth] {} UAuth: browser state changed: LoginSuccess")!!
        assertFalse(done.needsLogin)
    }

    @Test
    fun `a security challenge is reported only once it has stayed`() {
        // Cold start with a saved login on 2026-12-02: the challenge page showed for 1.3 s and passed by itself.
        val since = 1_800_000_000_000L
        assertFalse(MacBattleNet.challengeNeedsUser(0, since), "not at the challenge page")
        assertFalse(MacBattleNet.challengeNeedsUser(since, since))
        assertFalse(MacBattleNet.challengeNeedsUser(since, since + 3_000))
        assertFalse(MacBattleNet.challengeNeedsUser(since, since + MacBattleNet.CHALLENGE_GRACE_MS - 1))
        assertTrue(MacBattleNet.challengeNeedsUser(since, since + MacBattleNet.CHALLENGE_GRACE_MS))
        // The clock was set back.
        assertTrue(MacBattleNet.challengeNeedsUser(since, since - 60_000))
    }

    @Test
    fun `security challenge waits for the user`() {
        val head = arrayOf(
            "I 2026-12-02 00:30:47.064142 [UnifiedAuth] {Main} UAuth: setting url: resources://client/images/icon_error.png reason: missing tassadar url",
            "E 2026-12-02 00:30:47.064206 [UnifiedAuth] {Main} UAuth: tassadar Login URL is empty!",
            "I 2026-12-02 00:30:54.554696 [LoginController] {Main} External Challenge URL: https://us.account.battle.net/login/challenge/1817dcb4?challengeType=token-security-checkpoint",
            "I 2026-12-02 00:30:54.554799 [UnifiedAuth] {Main} UAuth: setting url: https://account.battle.net/login/en/login.app?app=app reason: reset from external challenge",
        )
        val urlLine = "I 2026-12-02 00:30:54.880891 [UnifiedAuth] {Main} UAuth: setting url: https://us.account.battle.net/login/challenge/1817dcb4?challengeType=token-security-checkpoint reason: external challenge"
        val stateLine = "D 2026-12-02 00:31:20.187701 [UnifiedAuth] {} UAuth: browser state changed: Challenge"

        assertFalse(parse(*head)!!.needsChallenge)
        // 状态写入日志前就按网页地址识别
        assertTrue(parse(*head, urlLine)!!.needsChallenge)
        val challenge = parse(*head, urlLine, stateLine)!!
        assertTrue(challenge.needsChallenge)
        assertFalse(challenge.needsLogin)
        assertEquals(LoginPage.OTHER, challenge.page)

        assertFalse(parse(*emailPage)!!.needsChallenge)
        assertFalse(parse(*head, urlLine, stateLine,
            "D 2026-12-02 00:33:00.000000 [UnifiedAuth] {} UAuth: browser state changed: LoginSuccess")!!.needsChallenge)
        assertTrue(parse(*head, urlLine, stateLine,
            "D 2026-12-02 00:33:00.000000 [UnifiedAuth] {} UAuth: browser state changed: LoginCredential")!!.needsLogin)
    }

    @Test
    fun `log file names carry the start time`() {
        val t = MacBattleNet.logStartTime("battle.net-20261129T034910.762344.log")!!
        assertEquals(
            java.time.LocalDateTime.of(2026, 11, 29, 3, 49, 10),
            java.time.LocalDateTime.ofInstant(t, java.time.ZoneId.systemDefault()),
        )
        assertNull(MacBattleNet.logStartTime("libcef-20261129T034912.736284.log"))
    }

    // ------------------------------------------------------------------ 单实例

    private val now = 1_800_000_000_000L

    private fun instance(pid: Long, age: Long, full: Boolean = true, byScript: Boolean = true) =
        MacBattleNet.Instance(pid, now - age, full, byScript)

    private fun redundant(vararg instances: MacBattleNet.Instance) =
        MacBattleNet.redundantInstances(instances.toList(), now).map { it.pid }

    @Test
    fun `the newest of several launcher instances is kept`() {
        // 2026-12-02 in the VM: pid 774 was started through `open`; pid 799, run 15 s later to hand
        // "launch WTCG" over, did not find it and became a second Battle.net.
        val first = instance(774, age = 3_600_000)
        val second = instance(799, age = 3_585_000)
        assertEquals(emptyList(), redundant(first))
        assertEquals(listOf(774L), redundant(first, second))
        assertEquals(listOf(774L), redundant(second, first))
        assertEquals(listOf(774L, 799L), redundant(first, second, instance(900, age = 20_000)))
        // Same start time: the higher pid is the later one.
        assertEquals(listOf(774L), redundant(instance(774, age = 60_000), instance(775, age = 60_000)))
    }

    @Test
    fun `hand-off processes and instances that just started are left alone`() {
        val main = instance(774, age = 600_000)
        // May still hand its command over and exit.
        assertEquals(emptyList(), redundant(main, instance(800, age = 2_000)))
        assertEquals(listOf(774L), redundant(main, instance(800, age = MacBattleNet.HAND_OFF_SETTLE_MS)))
        // No helper processes: a hand-off process that hangs does not own the single-instance channel,
        // so the real Battle.net must survive it...
        assertEquals(emptyList(), redundant(main, instance(800, age = 60_000, full = false)))
        // ...and it does not hide a real duplicate either.
        assertEquals(listOf(774L), redundant(main, instance(799, age = 90_000), instance(800, age = 60_000, full = false)))
    }

    @Test
    fun `a second launcher opened by the user is not touched`() {
        val scripted = instance(774, age = 600_000)
        assertEquals(emptyList(), redundant(scripted, instance(800, age = 60_000, byScript = false)))
        // The other way round the user's instance has lost the channel to the script's hand-off run.
        assertEquals(listOf(700L), redundant(instance(700, age = 900_000, byScript = false), scripted))
    }

    @Test
    fun `the launch command waits for a starting launcher`() {
        fun wait(requestedAt: Long, vararg instances: MacBattleNet.Instance) =
            MacBattleNet.handOffWaitMs(instances.toList(), requestedAt, now)
        // Nothing is running: go ahead, this starts Battle.net.
        assertEquals(0, wait(0))
        // Asked the system to start it, the process is not listed yet.
        assertEquals(MacBattleNet.STARTUP_GRACE_MS, wait(now))
        // ...and once it is, its own start time (slightly later than the request) is what counts.
        assertEquals(20_000, wait(now - 10_200, instance(774, age = 10_000)))
        assertEquals(0, wait(now - 30_200, instance(774, age = 30_000)))
        assertEquals(0, wait(0, instance(774, age = 3_600_000)))
        // The newest process counts: here a hand-off run that became Battle.net 15 s ago.
        assertEquals(15_000, wait(0, instance(774, age = 3_600_000), instance(799, age = 15_000)))
        // The clock was set back.
        assertEquals(MacBattleNet.STARTUP_GRACE_MS, wait(0, instance(774, age = -5_000)))
    }

    @Test
    fun `the launch command waits until the launcher has noticed that the game is gone`() {
        fun wait(goneFor: Long) = MacBattleNet.gameExitWaitMs(now - goneFor, now)
        // Never seen running since the script started: nothing to wait for.
        assertEquals(0, MacBattleNet.gameExitWaitMs(0, now))
        assertEquals(MacBattleNet.GAME_EXIT_SETTLE_MS, wait(0))
        // Where a restart stands when the launcher's turn comes: the game was closed about 2 s ago.
        assertEquals(3_800, wait(2_200))
        assertEquals(0, wait(MacBattleNet.GAME_EXIT_SETTLE_MS))
        assertEquals(0, wait(600_000))
        // The clock was set back.
        assertEquals(MacBattleNet.GAME_EXIT_SETTLE_MS, wait(-5_000))
    }

    @Test
    fun `only the main executable counts as the launcher`() {
        assertTrue(MacBattleNet.isMainExecutable("/Applications/Battle.net.app/Contents/MacOS/Battle.net"))
        val versions = "/Users/admin/Library/Application Support/Battle.net/Versions/Battle.net.17986"
        assertFalse(MacBattleNet.isMainExecutable(
            "$versions/battle.net-core.framework/Frameworks/Battle.net Helper.app/Contents/MacOS/Battle.net Helper"))
        assertFalse(MacBattleNet.isMainExecutable("/Users/Shared/Battle.net/Agent/Agent.9886/Agent.app/Contents/MacOS/Agent"))
        assertFalse(MacBattleNet.isMainExecutable("/Applications/Hearthstone/Hearthstone.app/Contents/MacOS/Hearthstone"))
    }

    @Test
    fun `restart delay grows on macOS only`() {
        val delays = (1..6).map(club.xiaojiawei.hsscript.starter.GameStarter::restartDelaySeconds)
        if (OS.isMac) {
            assertEquals(listOf(5L, 60L, 180L, 600L, 600L, 600L), delays)
        } else {
            assertTrue(delays.all { it == 1L })
        }
    }
}
