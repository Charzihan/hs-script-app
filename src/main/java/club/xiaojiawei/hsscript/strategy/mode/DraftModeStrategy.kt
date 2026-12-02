package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.strategy.AbstractModeStrategy
import club.xiaojiawei.hsscriptbase.enums.ModeEnum

/**
 * 竞技场。脚本不打竞技场，进来了就回主界面，见 [ScreenExit]。
 *
 * 返回按钮的位置没有在这个界面量过，用的是其他界面右下角返回按钮的公共区域。有未领取的奖励时整个界面
 * 只有一个宝箱、没有返回按钮，这时靠重启炉石离开。
 * @author 肖嘉威
 * @date 2022/11/25 13:00
 */
object DraftModeStrategy : AbstractModeStrategy<Any?>() {

    override fun wantEnter() {
    }

    override fun afterEnter(t: Any?) {
        addEnteredTask(ScreenExit.leave(ModeEnum.DRAFT, ScreenExit.COMMON_BACK_RECT))
    }

}
