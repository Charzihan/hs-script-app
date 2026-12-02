package club.xiaojiawei.hsscript.listener.log

import club.xiaojiawei.hsscript.consts.GAME_MODE_LOG_NAME
import club.xiaojiawei.hsscript.core.Core
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.Mode
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.strategy.mode.ScreenExit
import club.xiaojiawei.hsscript.utils.GameUtil
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.ModeEnum
import club.xiaojiawei.hsscriptbase.util.isFalse
import java.time.Duration
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

/**
 * 游戏界面监听器
 * @author 肖嘉威
 * @date 2023/7/5 14:55
 */
object ScreenLogListener :
    AbstractLogListener(GAME_MODE_LOG_NAME, 0, 50L, TimeUnit.MILLISECONDS) {

    private const val CURR_MODE_STR = "currMode="

    private const val CURR_MODE_STR_LEN = CURR_MODE_STR.length

    private const val NEXT_MODE_STR = "nextMode="

    private const val NEXT_MODE_STR_LEN = NEXT_MODE_STR.length

    private val formatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSSSSSS")

    override fun dealOldLog() {
        var line: String?
        var index = 0
        var finalCurrMode: ModeEnum? = null
        var finalNextMode: ModeEnum? = null
        var finalScreenName: String? = null
        while (true) {
            line = logFile!!.readLine()
            if (line == null) break
            if ((line.indexOf(CURR_MODE_STR).also { index = it }) != -1) {
                finalScreenName = line.substring(index + CURR_MODE_STR_LEN).trim()
                finalCurrMode = ModeEnum.fromString(finalScreenName)
                finalNextMode = null
            } else if ((line.indexOf(NEXT_MODE_STR).also { index = it }) != -1) {
                val blankIndex = line.indexOf(" ", index)
                finalNextMode = ModeEnum.fromString(line.substring(index + NEXT_MODE_STR_LEN, blankIndex))
                finalCurrMode = null
            }
        }
        finalScreenName?.let { ScreenExit.onScreenLoaded(it, finalCurrMode) }
        finalCurrMode?.let {
            Mode.currMode = finalCurrMode
        } ?: let {
            finalNextMode?.let {
                Mode.nextMode = it
            }
        }

    }

    private var dealing = false

    fun resetDealing() {
        dealing = false
    }


    override fun dealNewLog() {
        if (dealing) return
        dealing = true
        logFile?.let {
            var line: String?
            while (!PauseStatus.isPause && WorkTimeListener.working) {
                line = it.readLine()
                if (line.isNullOrEmpty()) {
                    break
                }
                resolveLog(line)
            }
        }
        dealing = false
    }

    private fun resolveLog(line: String?) {
        line?.let { l ->
            var index: Int
            if ((l.indexOf(CURR_MODE_STR).also { index = it }) != -1) {
                runCatching {
                    val logTime = LocalTime.parse(l.substring(2, 18), formatter)
                    val nowTime = LocalTime.now()
                    val logDiffTime =
                        Duration.between(logTime, nowTime).toMillis()
                    if (logDiffTime > 1500) {
                        log.warn { "${GAME_MODE_LOG_NAME}日志实际打印时间与输出时间相差过大，diff:${logDiffTime}，log:${l}，logTime:${logTime}，nowTime:${nowTime}" }
                    }
                }.onFailure {
                    log.warn { "日志打印时间解析出错" }
                }
                val screenName = l.substring(index + CURR_MODE_STR_LEN).trim()
                val mode = ModeEnum.fromString(screenName)
                Mode.currMode = mode
                // 脚本不认识的界面没有对应的策略，停留太久时由 ScreenExit 重启游戏
                ScreenExit.onScreenLoaded(screenName, mode)
            } else if ((l.indexOf(NEXT_MODE_STR).also { index = it }) != -1) {
                val blankIndex = l.indexOf(" ", index)
                Mode.nextMode = ModeEnum.fromString(l.substring(index + NEXT_MODE_STR_LEN, blankIndex))
            } else if (l.contains("OnDestroy()")) {
                // 炉石自己退出时没有人查询过它的进程，这行日志就是它最后还在运行的证据
                GameUtil.noteGameAlive()
                Thread.sleep(2000)
                GameUtil.isAliveOfGame().isFalse {
                    log.info { "检测到游戏关闭，准备重启游戏" }
                    Core.restart()
                }
            }
        }
    }
}
