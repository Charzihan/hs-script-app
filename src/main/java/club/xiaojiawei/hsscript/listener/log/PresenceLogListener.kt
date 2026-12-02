package club.xiaojiawei.hsscript.listener.log

import club.xiaojiawei.hsscript.consts.GAME_PRESENCE_LOG_NAME
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.strategy.mode.HubModeStrategy
import java.util.concurrent.TimeUnit

/**
 * 游戏的“在线状态”日志：记录玩家当前为什么不能接受好友邀请。脚本只关心其中一个原因——商店开着。
 *
 * 商店是盖在主界面上的一层，[ScreenLogListener] 读的界面日志里没有它，脚本会以为自己还在主界面。
 * 这个日志里商店加载完时有一行 `GetAvailabilityBlockerReason: STORE_IS_SHOWN`，
 * 关闭后有一行 `UpdateMyAvailability: Available=True`。
 *
 * 需要游戏的 log.config 里开启了 `[Presence]`（见 GameLogInitializer，改完要重启游戏才生效）；
 * 没开启时这个文件是空的，[logging] 为 false，由主界面卡住时的盲点兜底。
 */
object PresenceLogListener : AbstractLogListener(GAME_PRESENCE_LOG_NAME, 0, 200L, TimeUnit.MILLISECONDS) {

    private const val BLOCKER_STR = "GetAvailabilityBlockerReason: "

    private const val AVAILABLE_STR = "UpdateMyAvailability: Available=True"

    private const val SHOP_BLOCKER = "STORE_IS_SHOWN"

    /** 商店现在开着 */
    @Volatile
    var shopShown = false
        private set

    /** 游戏在写这个日志（本次游戏启动后至少读到过一行），[shopShown] 可信 */
    @Volatile
    var logging = false
        private set

    override fun dealOldLog() {
        var shown = false
        var any = false
        logFile?.let { file ->
            while (true) {
                val line = file.readLine() ?: break
                any = true
                shown = shopShownAfter(line, shown)
            }
        }
        logging = any
        update(shown)
    }

    override fun dealNewLog() {
        logFile?.let { file ->
            while (!PauseStatus.isPause && WorkTimeListener.working) {
                val line = file.readLine() ?: break
                logging = true
                update(shopShownAfter(line, shopShown))
            }
        }
    }

    private fun update(shown: Boolean) {
        if (shown == shopShown) return
        shopShown = shown
        if (shown) HubModeStrategy.closeShopWhileShown()
    }

    /** 读到 [line] 之后商店是否开着；[shownBefore] 是读到它之前的状态 */
    internal fun shopShownAfter(line: String, shownBefore: Boolean): Boolean {
        val index = line.indexOf(BLOCKER_STR)
        return when {
            index >= 0 -> line.substring(index + BLOCKER_STR.length).trim() == SHOP_BLOCKER
            line.contains(AVAILABLE_STR) -> false
            else -> shownBefore
        }
    }

}
