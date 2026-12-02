package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.strategy.AbstractModeStrategy
import club.xiaojiawei.hsscriptbase.enums.ModeEnum

/**
 * 佣兵战纪。脚本不打佣兵战纪，进来了就回主界面：这个界面的布局没有量过，直接重启炉石，见 [ScreenExit]。
 * @author 肖嘉威
 * @date 2022/11/25 12:42
 */
object LettuceMapModeStrategy : AbstractModeStrategy<Any?>() {

    override fun wantEnter() {
    }

    override fun afterEnter(t: Any?) {
        addEnteredTask(ScreenExit.leave(ModeEnum.LETTUCE_MAP, null))
    }

}
