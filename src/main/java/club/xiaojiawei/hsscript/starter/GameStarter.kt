package club.xiaojiawei.hsscript.starter

import club.xiaojiawei.hsscript.config.StarterConfig
import club.xiaojiawei.hsscript.consts.GAME_CN_NAME
import club.xiaojiawei.hsscript.consts.PLATFORM_CN_NAME
import club.xiaojiawei.hsscript.dll.CSystemDll
import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.enums.GameStartupModeEnum
import club.xiaojiawei.hsscript.platform.MacBattleNet
import club.xiaojiawei.hsscript.platform.OS
import club.xiaojiawei.hsscript.platform.WindowApi
import club.xiaojiawei.hsscript.status.Mode
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.status.ScriptStatus
import club.xiaojiawei.hsscript.utils.*
import club.xiaojiawei.hsscriptbase.config.EXTRA_THREAD_POOL
import club.xiaojiawei.hsscriptbase.config.LAUNCH_PROGRAM_THREAD_POOL
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.ModeEnum
import club.xiaojiawei.hsscriptbase.util.isFalse
import com.sun.jna.platform.win32.WinDef.HWND
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger


/**
 * 启动游戏
 * @author 肖嘉威
 * @date 2023/7/5 14:38
 */
class GameStarter : AbstractStarter() {

    public override fun execStart() {
        log.info { "开始检查$GAME_CN_NAME" }
        val gameHWND = ScriptStatus.gameHWND
        if (gameHWND != null && WindowApi.INSTANCE.isWindow(gameHWND)) {
            next(gameHWND)
            return
        }
        var startTime = System.currentTimeMillis()
        var nextMacLaunch = 0L
        var firstLogLaunch = true
        var firstLogSecondaryLaunch = true
        var firstLogMacWait = true
        addTask(
            LAUNCH_PROGRAM_THREAD_POOL.scheduleWithFixedDelay(
                {
                    do {
                        if (startTime == -1L) break
                        if (OS.isMac && !GameUtil.isAliveOfGame() && MacBattleNet.waitingForLogin()) {
                            // 战网停在登录页：重启战网解决不了，等待自动登录或用户手动登录，期间不计超时
                            startTime = System.currentTimeMillis()
                            // 刚登录完的战网还不处理启动命令
                            nextMacLaunch = startTime + MAC_AFTER_LOGIN_DELAY_MS
                            break
                        }
                        val diffTime = System.currentTimeMillis() - startTime
                        if (diffTime > LAUNCH_TIMEOUT_MS) {
                            log.warn { "启动${GAME_CN_NAME}失败次数过多，重新执行启动器链" }
                            startTime = -1L
                            scheduleRestart()
                            stopTask()
                            break
                        }
                        if (GameUtil.isAliveOfGame()) {
//                    游戏刚启动时可能找不到窗口句柄
                            GameUtil.findGameHWND()?.let {
                                next(it)
                            } ?: let {
                                if (diffTime > 10_000) {
                                    log.info { "${GAME_CN_NAME}已在运行，但未找到对应窗口句柄" }
                                }
                            }
                        } else if (OS.isMac) {
                            // 每次执行都会运行一个新的战网进程把命令转交给已运行的战网，
                            // 每秒执行一次会让战网崩溃，所以间隔执行；战网消息方式（点击按钮）在 macOS 上无效
                            val now = System.currentTimeMillis()
                            if (now >= nextMacLaunch) {
                                // 上一次转交如果变成了第二个战网，先只留下最新的那个
                                MacBattleNet.closeRedundantInstances()
                                // 战网刚启动时不处理启动命令，此时转交还可能多出一个战网
                                val startupWait = MacBattleNet.handOffWaitMs()
                                // 炉石刚退出时战网还以为它在运行，启动命令会被忽略
                                val exitWait =
                                    MacBattleNet.gameExitWaitMs(GameUtil.gameLastAliveAt, System.currentTimeMillis())
                                val wait = maxOf(startupWait, exitWait)
                                if (wait > 0) {
                                    nextMacLaunch = System.currentTimeMillis() + minOf(wait, MAC_RECHECK_INTERVAL_MS)
                                    if (firstLogMacWait) {
                                        firstLogMacWait = false
                                        val what = if (startupWait >= exitWait) "启动完成" else "发现${GAME_CN_NAME}已退出"
                                        log.info { "等待${PLATFORM_CN_NAME}$what（约${(wait + 999) / 1000}秒）后再启动$GAME_CN_NAME" }
                                    }
                                } else {
                                    nextMacLaunch = System.currentTimeMillis() + MAC_LAUNCH_INTERVAL_MS
                                    if (firstLogLaunch) {
                                        firstLogLaunch = false
                                        log.info { "以${GameStartupModeEnum.PLATFORM_ARG.name}方式启动$GAME_CN_NAME" }
                                    }
                                    GameStartupModeEnum.PLATFORM_ARG.exec()
                                }
                            }
                        } else {
                            if (diffTime > 10_000) {
                                val startupModeEnum = ConfigExUtil.getGameStartupMode().last()
                                if (firstLogSecondaryLaunch) {
                                    firstLogSecondaryLaunch = false
                                    log.info { "以${startupModeEnum.name}方式启动$GAME_CN_NAME" }
                                }
                                startupModeEnum.exec()
                            } else {
                                val startupModeEnum = ConfigExUtil.getGameStartupMode().first()
                                if (firstLogLaunch) {
                                    firstLogLaunch = false
                                    log.info { "以${startupModeEnum.name}方式启动$GAME_CN_NAME" }
                                }
                                startupModeEnum.exec()
                            }
                            Thread.sleep(500)
                        }
                    } while (false)
                },
                100,
                500,
                TimeUnit.MILLISECONDS,
            ),
        )
    }


    private fun next(gameHWND: HWND) {
        consecutiveFailures.set(0)
        updateGameMsg(gameHWND)
        if (ConfigEnum.PREVENT_ADMIN_LAUNCH_GAME.getBoolean() && GameUtil.getGameProgramPermission()
                .isAdministration()
        ) {
            log.warn { "${GAME_CN_NAME}正在以管理员权限运行" }
        } else {
            log.info { GAME_CN_NAME + "正在运行" }
        }
        if (ConfigEnum.CLOSE_PLATFORM_AFTER_START_GAME.getBoolean()) {
            go {
                var count = 0
                while (Mode.currMode === ModeEnum.STARTUP || Mode.currMode === ModeEnum.LOGIN) {
                    if (count++ > 15) {
                        return@go
                    }
                    Thread.sleep(1000)
                }
                GameUtil.killPlatform()
            }
        } else if (ConfigEnum.BOTTOM_PLACEMENT_PLATFORM_AFTER_START_GAME.getBoolean()) {
//        将战网窗口置底
            WindowApi.INSTANCE.sendToBottom(ScriptStatus.platformHWND)
        }
        if (OS.isMac && !ConfigEnum.CLOSE_PLATFORM_AFTER_START_GAME.getBoolean()) {
            go {
                // 最后一次转交如果变成了第二个战网，要等它运行一会儿才分辨得出来
                Thread.sleep(MacBattleNet.HAND_OFF_SETTLE_MS + 5_000)
                if (MacBattleNet.closeRedundantInstances() > 0) {
                    ScriptStatus.platformHWND = GameUtil.findPlatformHWND()
                }
            }
        }

        startNextStarter()
    }

    companion object {

        /** macOS（尤其是虚拟机中 Rosetta 运行的战网）冷启动较慢 */
        private val LAUNCH_TIMEOUT_MS = if (OS.isMac) 120_000L else 30_000L

        private const val MAC_LAUNCH_INTERVAL_MS = 15_000L

        /** 等待战网启动完成期间重新检查的间隔 */
        private const val MAC_RECHECK_INTERVAL_MS = 2_000L

        /** 登录完成 4 秒时转交的启动命令被战网忽略，19 秒时的生效 */
        private const val MAC_AFTER_LOGIN_DELAY_MS = 15_000L

        private val consecutiveFailures = AtomicInteger()

        @Volatile
        private var pendingRestart: ScheduledFuture<*>? = null

        /**
         * 连续失败后等待的秒数。Windows 保持原来的 1 秒；macOS 逐渐拉长，
         * 避免在无法恢复的情况下（如战网未登录、需要更新）整夜每半分钟重启一次战网。
         */
        fun restartDelaySeconds(failures: Int): Long = if (!OS.isMac) 1 else when (failures) {
            in Int.MIN_VALUE..1 -> 5
            2 -> 60
            3 -> 180
            else -> 600
        }

        private fun scheduleRestart() {
            val failures = consecutiveFailures.incrementAndGet()
            val delay = restartDelaySeconds(failures)
            if (delay > 5) log.warn { "${GAME_CN_NAME}已连续${failures}次启动失败，${delay}秒后重试" }
            pendingRestart = EXTRA_THREAD_POOL.schedule({
                pendingRestart = null
                if (PauseStatus.isPause) return@schedule
                // 等待期间游戏可能已自行启动完成
                if (!(GameUtil.isAliveOfGame() && GameUtil.findGameHWND() != null)) {
                    GameUtil.killGame(true)
                    // macOS：第一次失败通常是炉石卡在启动中（虚拟机里偶尔卡在初始化 Metal 设备），只重启炉石；
                    // 重启战网要冷启动近一分钟，还可能掉线
                    if (!OS.isMac || failures >= 2) {
                        GameUtil.killLoginPlatform()
                        GameUtil.killPlatform()
                    }
                }
                StarterConfig.starter.start()
            }, delay, TimeUnit.SECONDS)
        }

        /** 新的启动器链开始（例如用户暂停后又继续）时取消尚未执行的重启 */
        fun cancelPendingRestart() {
            pendingRestart?.cancel(false)
            pendingRestart = null
        }
    }

    private fun updateGameMsg(gameHWND: HWND) {
        ScriptStatus.gameHWND = gameHWND
        ScriptStatus.platformHWND = GameUtil.findPlatformHWND()
        GameUtil.updateGameRect()
        go {
            Thread.sleep(3000)
            GameUtil.updateGameRect()
            ConfigUtil.getBoolean(ConfigEnum.UPDATE_GAME_WINDOW).isFalse {
                CSystemDll.INSTANCE.limitWindowResize(gameHWND, true)
            }
        }
    }
}
