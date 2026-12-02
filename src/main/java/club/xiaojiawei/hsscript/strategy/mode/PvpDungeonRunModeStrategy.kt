package club.xiaojiawei.hsscript.strategy.mode

import club.xiaojiawei.hsscript.strategy.AbstractModeStrategy
import club.xiaojiawei.hsscriptbase.enums.ModeEnum

/**
 * 对决模式（已从游戏中移除）。进来了就回主界面：这个界面的布局没有量过，直接重启炉石，见 [ScreenExit]。
 * @author 肖嘉威
 * @date 2023/7/6 21:15
 */
object PvpDungeonRunModeStrategy : AbstractModeStrategy<Any?>() {

    override fun wantEnter() {
    }

    override fun afterEnter(t: Any?) {
        addEnteredTask(ScreenExit.leave(ModeEnum.PVP_DUNGEON_RUN, null))
    }

}
