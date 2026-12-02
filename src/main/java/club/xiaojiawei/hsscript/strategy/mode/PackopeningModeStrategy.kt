package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.bean.GameRect
import club.xiaojiawei.hsscript.strategy.AbstractModeStrategy
import club.xiaojiawei.hsscriptbase.enums.ModeEnum

/**
 * 开包界面
 * @author 肖嘉威
 * @date 2022/11/25 12:40
 */
object PackopeningModeStrategy : AbstractModeStrategy<Any?>() {

    val BACK_RECT: GameRect = GameRect(0.4040, 0.4558, 0.4058, 0.4376)

    override fun wantEnter() {
    }

    override fun afterEnter(t: Any?) {
        addEnteredTask(ScreenExit.leave(ModeEnum.PACKOPENING, BACK_RECT))
    }

}
