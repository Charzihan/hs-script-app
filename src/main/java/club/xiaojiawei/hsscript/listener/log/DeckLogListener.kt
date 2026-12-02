package club.xiaojiawei.hsscript.listener.log

import club.xiaojiawei.hsscript.bean.Deck
import club.xiaojiawei.hsscript.consts.GAME_DECKS_LOG_NAME
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.utils.PowerLogUtil
import java.util.*
import java.util.concurrent.TimeUnit

/**
 * 套牌日志监听器
 * @author 肖嘉威
 * @date 2023/9/20 16:43
 */

object DeckLogListener : AbstractLogListener(GAME_DECKS_LOG_NAME, 0, 1500L, TimeUnit.MILLISECONDS) {

    val DECKS = LinkedList<Deck>()

    var dealing = false

    override fun dealOldLog() {
        if (dealing) return
        dealing = true
        logFile?.let { file ->
            var line: String?
            while (!PauseStatus.isPause && WorkTimeListener.working) {
                val lineStart = file.getPosition()
                line = file.readLine()
                if (line == null || line.isEmpty()) break
                val complete = if (line.contains("Deck Contents Received")) {
                    dealReceived()
                } else if (line.contains("Finished Editing Deck")) {
                    dealEditing()
                } else true
                if (!complete) {
                    // 游戏还没写完这一段，下次从段首重新解析
                    file.seek(lineStart)
                    break
                }
            }
        }
        dealing = false
    }

    /**
     * @return false 表示套牌信息尚未写完整
     */
    private fun dealReceived(): Boolean {
        val decks = LinkedList<Deck>()
        var line: String?
        var filePointer = logFile!!.getPosition()
        while (true) {
            line = logFile!!.readLine()
            if (line == null) {
                // 可能还有套牌未写入，等待下次读取
                if (logFile!!.getPosition() < logFile!!.length()) return false
                break
            }
            if (!line.contains("#")) {
                logFile!!.seek(filePointer)
                break
            }
            decks.addFirst(createDeck(line) ?: return false)
            filePointer = logFile!!.getPosition()
        }
        DECKS.clear()
        DECKS.addAll(decks)
        return true
    }

    /**
     * @return false 表示套牌信息尚未写完整
     */
    private fun dealEditing(): Boolean {
        val line = logFile?.readLine() ?: return false
        val deck = createDeck(line) ?: return false
        var exist = false
        for (d in DECKS) {
            if (d.id == deck.id) {
                d.apply {
                    name = deck.name
                    code = deck.code
                }
                exist = true
                break
            }
        }
        if (!exist) {
            DECKS.addFirst(deck)
        }
        return true
    }

    /**
     * 解析：### 名称 / # Deck ID: id / 卡组代码，后面的行尚未写入时返回 null。
     * 套牌名可以包含换行，此时名称会延续到后面不带时间戳的行，直到 Deck ID 行。
     */
    private fun createDeck(line: String): Deck? {
        val name = StringBuilder(line.substring(line.indexOf("#") + 4))
        var idLine = logFile!!.readLine() ?: return null
        var continuation = 0
        while (!idLine.contains(DECK_ID_MARK)) {
            // 格式异常：抛出而不是返回 null，否则会被当作未写完而反复重试
            check(++continuation <= MAX_NAME_LINES) { "无法解析套牌【$name】" }
            name.append('\n').append(idLine)
            idLine = logFile!!.readLine() ?: return null
        }
        val codeLine = logFile!!.readLine() ?: return null
        return Deck(
            name.toString().trimEnd(),
            idLine.substring(idLine.indexOf(DECK_ID_MARK) + DECK_ID_MARK.length).trim(),
            codeLine.substring(codeLine.lastIndexOf(" ") + 1)
        )
    }

    private const val DECK_ID_MARK = "# Deck ID:"

    private const val MAX_NAME_LINES = 5

    override fun dealNewLog() {
        dealOldLog()
    }

}
