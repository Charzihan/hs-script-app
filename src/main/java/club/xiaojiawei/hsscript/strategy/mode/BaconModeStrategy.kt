package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.bean.GameRect
import club.xiaojiawei.hsscript.strategy.AbstractModeStrategy
import club.xiaojiawei.hsscriptbase.enums.ModeEnum

/**
 * 酒馆。脚本不打酒馆战棋，进来了就点返回按钮回主界面；按钮被弹窗（每周任务、新赛季公告）挡住时
 * 重启炉石，见 [ScreenExit]。
 * @author 肖嘉威
 * @date 2022/11/25 12:43
 */
object BaconModeStrategy : AbstractModeStrategy<Any?>() {

    val BACK_RECT: GameRect = GameRect(0.3869, 0.4429, 0.4211, 0.4507)

    override fun wantEnter() {
    }

    override fun afterEnter(t: Any?) {
        addEnteredTask(ScreenExit.leave(ModeEnum.BACON, BACK_RECT))
    }

}
