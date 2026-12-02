package club.xiaojiawei.hsscript.config

import club.xiaojiawei.hsscript.listener.log.AbstractLogListener
import club.xiaojiawei.hsscript.listener.log.DeckLogListener
import club.xiaojiawei.hsscript.listener.log.PowerLogListener
import club.xiaojiawei.hsscript.listener.log.PresenceLogListener
import club.xiaojiawei.hsscript.listener.log.ScreenLogListener
import club.xiaojiawei.hsscript.platform.OS

/**
 * @author 肖嘉威
 * @date 2024/10/14 10:00
 */
object LogListenerConfig {

    val logListener: AbstractLogListener = DeckLogListener

    init {
        val last = DeckLogListener
            .setNextLogListener(PowerLogListener)
            .setNextLogListener(ScreenLogListener)
        // 只在 macOS 上读（那里一定是磁盘日志，文件不存在时会得到一个空文件）；
        // Windows 的内存日志模式下没有这个日志的缓冲区时，监听器会把脚本暂停
        if (OS.isMac) last.setNextLogListener(PresenceLogListener)
    }

}