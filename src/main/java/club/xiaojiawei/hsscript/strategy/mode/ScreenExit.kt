package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.bean.GameRect
import club.xiaojiawei.hsscript.consts.GAME_CN_NAME
import club.xiaojiawei.hsscript.core.Core
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.Mode
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscriptbase.bean.LRunnable
import club.xiaojiawei.hsscriptbase.config.EXTRA_THREAD_POOL
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.ModeEnum
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 离开脚本不该停留的界面（误点进去的酒馆战棋、竞技场、日志……），回到主界面。
 *
 * 先点该界面的返回按钮；点了几次还停在原地就重启炉石——炉石启动后总是停在主界面。返回按钮点不动的情况
 * 实际见过：酒馆战棋的新赛季公告弹窗挡住了整个界面，竞技场有未领取的奖励时整个界面只有一个宝箱。
 * 没有这一步时脚本会一直停在原地（或者每半秒点一次返回按钮），直到空闲超时（默认 10 分钟）才重启炉石。
 */
object ScreenExit {

    /**
     * 多数界面右下角的返回按钮：取各界面已有的返回按钮区域（传统对战、酒馆战棋、收藏、开包、乱斗、其他模式）的
     * 交集，所以在其中每一个界面里都落在按钮上。用于布局没有量过的界面。
     */
    val COMMON_BACK_RECT = GameRect(0.4041, 0.4429, 0.4211, 0.4376)

    /** 点这么多次返回按钮还停在原地就重启炉石 */
    const val MAX_BACK_CLICKS = 5

    /** 两次因为停在某个界面而重启炉石的最小间隔；更频繁时不再重启，交给空闲超时处理 */
    const val RESTART_INTERVAL_MS = 10 * 60_000L

    /** 没有可点的返回按钮时，在该界面停留这么久才重启炉石（有的界面只是路过） */
    const val NO_BUTTON_GRACE_MS = 20_000L

    internal enum class Step { CLICK_BACK, RESTART, GIVE_UP, DONE }

    @Volatile
    private var lastRestartAt = 0L

    /** 当前所在的脚本不认识的界面（日志里的名字），不在这样的界面时为 null */
    @Volatile
    private var unknownScreen: String? = null

    private var unknownScreenTask: ScheduledFuture<*>? = null

    /**
     * 开始离开 [mode]：每隔 [clickIntervalMs] 点一次 [backRect]，共 [MAX_BACK_CLICKS] 次，之后重启炉石。
     * [backRect] 为 null 表示不知道这个界面的返回按钮在哪，停留 [NO_BUTTON_GRACE_MS] 后直接重启。
     * 返回的任务要交给 addEnteredTask，离开该界面时由它取消。
     *
     * [clickIntervalMs] 要比切回主界面所需的时间（实测 1.6～1.8 秒）长，否则下一下会点在主界面上。
     */
    fun leave(
        mode: ModeEnum,
        backRect: GameRect?,
        firstClickDelayMs: Long = 1_000L,
        clickIntervalMs: Long = 2_500L,
    ): ScheduledFuture<*> {
        val attempts = AtomicInteger()
        val maxClicks = if (backRect == null) 0 else MAX_BACK_CLICKS
        return EXTRA_THREAD_POOL.scheduleWithFixedDelay(
            LRunnable {
                if (PauseStatus.isPause || !WorkTimeListener.working || Mode.currMode !== mode) return@LRunnable
                if (isLeaving(mode, Mode.nextMode)) return@LRunnable
                val attempt = attempts.getAndIncrement()
                val now = System.currentTimeMillis()
                when (nextStep(attempt, maxClicks, lastRestartAt, now)) {
                    Step.CLICK_BACK -> {
                        if (attempt == 0) log.info { "点击返回按钮离开${mode.comment}" }
                        backRect?.lClick(false)
                    }

                    Step.RESTART -> {
                        val reason =
                            if (maxClicks == 0) "停在${mode.comment}" else "点了${maxClicks}次返回按钮仍停在${mode.comment}"
                        restart(reason, now)
                    }

                    Step.GIVE_UP -> log.warn { "又停在${mode.comment}，刚刚因为停在某个界面重启过${GAME_CN_NAME}，这次等空闲超时处理" }
                    Step.DONE -> {}
                }
            },
            if (backRect == null) NO_BUTTON_GRACE_MS else firstClickDelayMs,
            clickIntervalMs,
            TimeUnit.MILLISECONDS,
        )
    }

    /**
     * 界面日志里出现了新的界面：[name] 是日志里的名字，[mode] 是脚本认识的界面（不认识时为 null）。
     * 不认识的界面没有对应的策略（日志界面刚加入游戏时就是这样），停留 [NO_BUTTON_GRACE_MS] 后重启炉石。
     */
    @Synchronized
    fun onScreenLoaded(name: String, mode: ModeEnum?) {
        unknownScreenTask?.cancel(false)
        unknownScreenTask = null
        unknownScreen = if (mode == null) name else null
        if (mode != null) return
        unknownScreenTask = EXTRA_THREAD_POOL.schedule(
            LRunnable {
                if (unknownScreen != name || Mode.currMode != null) return@LRunnable
                if (PauseStatus.isPause || !WorkTimeListener.working) return@LRunnable
                val now = System.currentTimeMillis()
                if (mayRestart(lastRestartAt, now)) {
                    restart("停在脚本不认识的界面【$name】", now)
                } else {
                    log.warn { "又停在脚本不认识的界面【$name】，刚刚因为停在某个界面重启过${GAME_CN_NAME}，这次等空闲超时处理" }
                }
            },
            NO_BUTTON_GRACE_MS,
            TimeUnit.MILLISECONDS,
        )
    }

    private fun restart(reason: String, now: Long) {
        lastRestartAt = now
        log.warn { "${reason}，重启${GAME_CN_NAME}回到主界面" }
        Core.restart()
    }

    /** 游戏已经在切换到别的界面（日志里先出现 nextMode，界面加载完才出现 currMode），这时不要再点 */
    internal fun isLeaving(mode: ModeEnum, nextMode: ModeEnum?): Boolean = nextMode != null && nextMode !== mode

    /** 第 [attempt] 次（从 0 开始）发现还停在原地时做什么；[maxClicks] 为 0 表示没有返回按钮可点 */
    internal fun nextStep(attempt: Int, maxClicks: Int, lastRestartAt: Long, now: Long): Step =
        when {
            attempt < maxClicks -> Step.CLICK_BACK
            attempt > maxClicks -> Step.DONE
            mayRestart(lastRestartAt, now) -> Step.RESTART
            else -> Step.GIVE_UP
        }

    /** 上次因此重启是在 [intervalMs] 之前（或还没有过）才再次重启，避免每次回到主界面又进同一个界面时反复重启 */
    internal fun mayRestart(lastRestartAt: Long, now: Long, intervalMs: Long = RESTART_INTERVAL_MS): Boolean =
        lastRestartAt == 0L || now - lastRestartAt >= intervalMs || now < lastRestartAt

}
