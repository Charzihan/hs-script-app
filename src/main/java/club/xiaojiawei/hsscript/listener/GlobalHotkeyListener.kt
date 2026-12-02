package club.xiaojiawei.hsscript.listener

import club.xiaojiawei.hsscript.bean.HotKey
import club.xiaojiawei.hsscript.dll.CSystemDll
import club.xiaojiawei.hsscript.dll.MacNativeLib
import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.platform.OS
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.utils.ConfigExUtil
import club.xiaojiawei.hsscript.utils.ConfigUtil
import club.xiaojiawei.hsscript.utils.SystemUtil
import com.melloware.jintellitype.HotkeyListener
import com.melloware.jintellitype.JIntellitype
import com.melloware.jintellitype.JIntellitypeConstants

/**
 * 热键监听器
 *
 * Windows 使用 JIntellitype（RegisterHotKey）；macOS 使用 libhs_macos 中基于 Carbon RegisterEventHotKey 的实现，
 * 两者使用相同的 [HotKey] 编码（AWT 键码 + JIntellitype 修饰键掩码）。
 * @author 肖嘉威
 * @date 2022/12/11 11:23
 */
object GlobalHotkeyListener : HotkeyListener {

    private const val HOT_KEY_EXIT = 111

    private const val HOT_KEY_PAUSE = 222

    private const val HOT_KEY_CONSOLE = 333

    /** 热键注册后端 */
    private interface Backend {
        val isSupported: Boolean
        fun register(id: Int, hotKey: HotKey): Boolean
        fun unregister(id: Int)
    }

    private object JIntellitypeBackend : Backend {
        init {
            JIntellitype.getInstance().addHotKeyListener(GlobalHotkeyListener)
        }

        override val isSupported: Boolean get() = JIntellitype.isJIntellitypeSupported()

        override fun register(id: Int, hotKey: HotKey): Boolean {
            JIntellitype.getInstance().registerHotKey(id, hotKey.modifier, hotKey.keyCode)
            return true
        }

        override fun unregister(id: Int) = JIntellitype.getInstance().unregisterHotKey(id)
    }

    private object MacBackend : Backend {
        /** 必须保持强引用，否则回调对象被 GC 后原生层会调用到已释放的内存 */
        private val callback = object : MacNativeLib.HotkeyCallback {
            override fun invoke(id: Int) {
                // 回调发生在主线程（AppKit），耗时操作交给虚拟线程
                Thread.ofVirtual().name("Hotkey VThread").start { onHotKey(id) }
            }
        }

        init {
            MacNativeLib.INSTANCE.hs_hotkey_set_callback(callback)
        }

        override val isSupported: Boolean get() = true

        override fun register(id: Int, hotKey: HotKey): Boolean {
            val ok = MacNativeLib.INSTANCE.hs_hotkey_register(id, hotKey.keyCode, hotKey.modifier)
            if (!ok) log.warn { "注册热键[$hotKey]失败：${MacNativeLib.lastError()}" }
            return ok
        }

        override fun unregister(id: Int) {
            MacNativeLib.INSTANCE.hs_hotkey_unregister(id)
        }
    }

    private val backend: Backend by lazy { if (OS.isMac) MacBackend else JIntellitypeBackend }

    fun reload() {
        unregister()
        register()
    }

    private fun register() {
        if (backend.isSupported) {
            ConfigExUtil.getExitHotKey()?.let {
                if (it.keyCode != 0 && backend.register(HOT_KEY_EXIT, it)) {
                    log.info { "退出热键：$it" }
                }
            }
            ConfigExUtil.getPauseHotKey()?.let {
                if (it.keyCode != 0 && backend.register(HOT_KEY_PAUSE, it)) {
                    log.info { "开始/暂停热键：$it" }
                }
            }
            if (ConfigUtil.getBoolean(ConfigEnum.ENABLE_CONSOLE_HOTKEY)){
                val hotKey = HotKey(JIntellitypeConstants.MOD_ALT, 'A'.code)
                if (backend.register(HOT_KEY_CONSOLE, hotKey)) {
                    log.info { "控制台热键：${hotKey}" }
                }
            }
        } else {
            log.warn { "当前系统不支持设置热键" }
        }
    }

    private fun unregister() {
        if (backend.isSupported) {
            backend.unregister(HOT_KEY_PAUSE)
            backend.unregister(HOT_KEY_EXIT)
        }
    }

    /**
     * 快捷键组合键按键事件
     * @param i
     */
    override fun onHotKey(i: Int) {
        when (i) {
            HOT_KEY_EXIT -> {
                SystemUtil.notice("捕捉到热键，关闭程序")
                log.info { "捕捉到热键，关闭程序" }
                unregister()
                SystemUtil.shutdownSoft()
            }

            HOT_KEY_PAUSE -> {
                if (!PauseStatus.isPause) {
                    log.info { "捕捉到热键,停止脚本" }
                    Thread.ofVirtual().name("Pause VThread").start {
                        PauseStatus.isPause = true
                    }
                } else {
                    log.info { "捕捉到热键,开始脚本" }
                    Thread.ofVirtual().name("Start VThread").start {
                        PauseStatus.isPause = false
                    }
                }
            }

            HOT_KEY_CONSOLE -> {
                CSystemDll.INSTANCE.developer(true)
            }
        }
    }

    val launch: Unit by lazy {
        register()
    }

}
