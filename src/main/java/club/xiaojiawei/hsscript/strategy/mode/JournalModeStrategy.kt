package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.bean.GameRect
import club.xiaojiawei.hsscript.strategy.AbstractModeStrategy
import club.xiaojiawei.hsscriptbase.enums.ModeEnum

/**
 * 日志（任务、奖励路线、成就等）。
 *
 * 脚本不会主动进入这里：主界面进不了对战模式时，脚本 5 秒后会去点“广告弹窗”等位置，其中一下会把游戏带进日志
 * （见过一次：炉石重启后的主界面）。以前这个界面没有对应的策略，脚本会停在这里直到空闲超时（默认 10 分钟）
 * 才重启炉石。
 *
 * 现在点左下角的返回按钮回到主界面。按钮位置只在 4:3 的窗口里量过，所以点了几次还停在这里时
 * （比如别的窗口比例下按钮不在这个位置）改为重启炉石，见 [ScreenExit]。
 */
object JournalModeStrategy : AbstractModeStrategy<Any?>() {

    /**
     * 返回按钮。位置来自手动点击：512x384 的窗口里点 (39, 332) 每次都回到了主界面。按钮的实际范围不清楚
     * （它左下方 6 像素外的点击没有反应；取这一点周围 ±6 x ±4.5 像素时两次里有一次没点中），
     * 所以只取这一点周围 ±3 x ±2.5 像素。
     */
    val BACK_RECT = GameRect(-0.4247, -0.4131, 0.3586, 0.3716)

    /** 进入日志界面后过这么久才点第一下（界面刚加载完时点击会被忽略） */
    private const val FIRST_CLICK_DELAY_MS = 3_000L

    /** 两次点击的间隔，要比切回主界面所需的时间（实测约 1.6 秒）长，否则第二下会点在主界面上 */
    private const val CLICK_INTERVAL_MS = 3_000L

    override fun wantEnter() {
    }

    override fun afterEnter(t: Any?) {
        addEnteredTask(ScreenExit.leave(ModeEnum.JOURNAL, BACK_RECT, FIRST_CLICK_DELAY_MS, CLICK_INTERVAL_MS))
    }

}
