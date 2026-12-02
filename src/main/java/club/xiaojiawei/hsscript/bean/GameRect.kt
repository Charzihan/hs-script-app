package club.xiaojiawei.hsscript.bean

import club.xiaojiawei.hsscript.consts.GameRationConst
import club.xiaojiawei.hsscript.service.DisplayGameRectPosService
import club.xiaojiawei.hsscript.status.ScriptStatus
import club.xiaojiawei.hsscript.status.ScriptStatus.GAME_RECT
import club.xiaojiawei.hsscript.utils.GameUtil
import club.xiaojiawei.hsscript.utils.SystemUtil
import club.xiaojiawei.hsscriptbase.util.RandomUtil
import java.awt.Point
import java.util.function.Consumer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * @author 肖嘉威 xjw580@qq.com
 * @date 2024/8/28 15:15
 */
data class GameRect(
    val left: Double,// [-0.5,0.5]
    val right: Double,// [-0.5,0.5]
    val top: Double,// [-0.5,0.5]
    val bottom: Double,// [-0.5,0.5]
) {

    fun getClickPos(): Point {
        val (x, y, width, height) = getRelativeRect()
        return Point(randomWithin(x, width), randomWithin(y, height))
    }

    fun getRelativeRect(): Rect {
        val realH: Int = GAME_RECT.bottom - GAME_RECT.top
        val usableH = realH
        val realW: Int = GAME_RECT.right - GAME_RECT.left
        val usableW = (realH * GameRationConst.GAME_WINDOW_CONTENT_WIDTH_HEIGHT_RATIO).toInt()
        val middleX = realW shr 1
        val middleY = realH shr 1
        return Rect(
            middleX + left * usableW,
            middleY + top * usableH,
            (right - left) * usableW,
            (bottom - top) * usableH
        )
    }


    private fun cancel() {
        GameUtil.cancelAction()
        SystemUtil.delayTiny()
    }

    fun isValid(): Boolean = this != INVALID

    fun isInvalid(): Boolean = this == INVALID

    fun showControlPos(gameRect: GameRect = this) {
        if (ScriptStatus.testMode) return
        DisplayGameRectPosService.show(gameRect)
    }

    /**
     * @param isCancel 执行前先右键取消
     */
    fun lClick(isCancel: Boolean = true) {
        if (isCancel) cancel()
        showControlPos()
        GameUtil.leftButtonClick(getClickPos())
    }

    fun rClick() {
        showControlPos()
        GameUtil.rightButtonClick(getClickPos())
    }

    fun lClickMoveLClick(
        endRect: GameRect?,
        isCancel: Boolean = true,
    ) {
        if (endRect == null) {
            return
        }
        if (isCancel) cancel()
        val startPos = getClickPos()
        val endPos = endRect.getClickPos()
        showControlPos()
        GameUtil.leftButtonClick(startPos)
        SystemUtil.delay(80, 140)
        GameUtil.moveMouse(startPos, endPos)
        SystemUtil.delay(60, 120)
        showControlPos(endRect)
        GameUtil.leftButtonClick(endPos)
    }

    fun move() {
        GameUtil.moveMouse(getClickPos())
    }

    fun move(endRect: GameRect?) {
        if (endRect == null) {
            move()
        } else {
            GameUtil.moveMouse(getClickPos(), endRect.getClickPos())
        }
    }

    fun buildAction(): GameRectAction = GameRectAction(this)

    class GameRectAction(
        private val rect: GameRect,
    ) {
        private val runnableList: MutableList<Runnable?> = mutableListOf()

        private var lastRect: GameRect? = null

        fun clear(): GameRectAction {
            runnableList.clear()
            lastRect = null
            return this
        }

        fun exec(): GameRectAction {
            runnableList.forEach(Consumer { obj: Runnable? -> obj!!.run() })
            return this
        }

        fun lClick(): GameRectAction {
            runnableList.add(Runnable { rect.lClick() })
            return this
        }

        fun lClick(rect: GameRect?): GameRectAction {
            runnableList.add(
                Runnable {
                    if (rect == null) {
                        if (lastRect != null) {
                            lastRect!!.lClick()
                        }
                    } else {
                        rect.lClick()
                        lastRect = rect
                    }
                },
            )
            return this
        }

        fun rClick(): GameRectAction {
            runnableList.add(Runnable { rect.rClick() })
            return this
        }

        fun rClick(rect: GameRect?): GameRectAction {
            runnableList.add(
                Runnable {
                    if (rect == null) {
                        if (lastRect != null) {
                            lastRect!!.rClick()
                        }
                    } else {
                        rect.rClick()
                        lastRect = rect
                    }
                },
            )
            return this
        }

        fun move(): GameRectAction {
            runnableList.add(Runnable { rect.move() })
            return this
        }

        fun move(endRect: GameRect?): GameRectAction {
            runnableList.add(Runnable { rect.move(endRect) })
            return this
        }
    }

    companion object {
        val INVALID: GameRect = GameRect(0.0, 0.0, 0.0, 0.0)

        /**
         * 区间 `[start, start + length)` 内的随机像素。
         *
         * 终点不属于矩形：手牌的矩形一直延伸到窗口底边（bottom = 0.5），取到终点就是窗口下方的第一行像素，
         * 点击落在游戏窗口之外（macOS 上这次点击会因为“被其他窗口遮挡”而放弃，约每 50 次出牌一次）。
         */
        internal fun randomWithin(start: Double, length: Double): Int {
            val from = min(start, start + length)
            val to = max(start, start + length)
            val first = from.toInt()
            val last = max(first, ceil(to).toInt() - 1)
            return RandomUtil.getRandom(first, last)
        }
    }
}

data class Rect(val x: Double, val y: Double, val width: Double, val height: Double)