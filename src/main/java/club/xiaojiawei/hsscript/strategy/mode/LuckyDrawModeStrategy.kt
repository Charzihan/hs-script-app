package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.bean.GameRect
import club.xiaojiawei.hsscript.strategy.AbstractModeStrategy
import club.xiaojiawei.hsscriptbase.enums.ModeEnum

/**
 * 抽奖界面
 * @author 肖嘉威
 * @date 2022/11/25 12:27
 */
object LuckyDrawModeStrategy : AbstractModeStrategy<Any?>() {

    /**
     * 左下角的返回箭头。512x384 的窗口里按钮的金色部分是 x 13～55、y 323～346，点它的中心 (34, 334.5) 回到了主界面；
     * 这里取中心周围 ±12 x ±6.5 像素。
     *
     * 原来的区域 (-0.5000, -0.4313, 0.4113, 0.4694) 在按钮下方：在这个窗口里点到的是左下角的好友按钮，
     * 好友列表展开后还会盖住返回箭头。
     */
    val BACK_RECT = GameRect(-0.4517, -0.4054, 0.3542, 0.3880)


    override fun wantEnter() {
    }

    override fun afterEnter(t: Any?) {
        addEnteredTask(ScreenExit.leave(ModeEnum.LUCKY_DRAW, BACK_RECT, DELAY_TIME, 4000))
    }

}
