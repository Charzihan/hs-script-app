package club.xiaojiawei.hsscript.dll

import club.xiaojiawei.hsscript.consts.PROGRAM_NAME
import club.xiaojiawei.hsscript.platform.MacLaunchAgent
import club.xiaojiawei.hsscriptbase.config.log
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.WinDef.HWND
import java.util.concurrent.ConcurrentHashMap

/**
 * [CSystemDll] 的 macOS 实现，基于 libhs_macos.dylib（见 [MacNativeLib]）。
 *
 * 让现有调用 `CSystemDll.INSTANCE.xxx(...)` 的代码无需修改即可在 macOS 上运行。
 * 依赖向游戏注入 DLL 的功能（消息钩子、反作弊拦截、游戏内绘制、内存日志等）在 macOS 上不可用：
 * 炉石是启用了 hardened runtime 的签名应用，无法注入。这些方法为空实现，并只记录一次日志。
 */
object MacCSystemDll : CSystemDll {

    private val lib: MacNativeLib get() = MacNativeLib.INSTANCE

    private val reportedUnsupported = ConcurrentHashMap.newKeySet<String>()

    private fun unsupported(feature: String) {
        if (reportedUnsupported.add(feature)) {
            log.info { "macOS不支持【$feature】（需要注入游戏），已忽略" }
        }
    }

    private fun failed(action: String) {
        val reason = MacNativeLib.lastError()
        log.warn { "$action 失败${if (reason.isBlank()) "" else "：$reason"}" }
    }

    private fun Boolean.orReport(action: String): Boolean {
        if (!this) failed(action)
        return this
    }

    // ===================================mouse===================================

    override fun leftClick(x: Long, y: Long, hwnd: HWND?, mouseMode: Int) {
        lib.hs_mouse_click(hwnd.windowId(), x.toDouble(), y.toDouble(), 0, mouseMode).orReport("鼠标左键点击")
    }

    override fun rightClick(x: Long, y: Long, hwnd: HWND?, mouseMode: Int) {
        lib.hs_mouse_click(hwnd.windowId(), x.toDouble(), y.toDouble(), 1, mouseMode).orReport("鼠标右键点击")
    }

    override fun simulateHumanMoveMouse(
        startX: Int, startY: Int, endX: Int, endY: Int, hwnd: HWND?, pauseStep: Int, mouseMode: Int,
    ) {
        lib.hs_mouse_human_move(
            hwnd.windowId(), startX.toDouble(), startY.toDouble(), endX.toDouble(), endY.toDouble(), pauseStep, mouseMode,
        ).orReport("移动鼠标")
    }

    override fun clickPlatformLoginBtn(loginPlatformHWND: HWND?) = unsupported("自动登录战网")

    override fun sendText(hwnd: HWND?, text: String?, append: Boolean) {
        text ?: return
        val pid = lib.hs_window_pid(hwnd.windowId())
        if (pid <= 0) return
        if (!append) {
            // ⌘A 全选后输入，相当于替换原有内容
            lib.hs_key_tap(pid, MAC_KEY_A, CG_FLAG_COMMAND)
        }
        lib.hs_send_text(pid, text).orReport("输入文字")
    }

    /** 驱动模式在 macOS 上不存在，返回 0 表示"未执行" */
    override fun refreshDriver(): Int = 0

    override fun loadDriver(): Int = 0

    override fun releaseDriver(): Int = 0

    // ===================================system===================================

    /** 相当于向窗口发送 WM_CLOSE：请求窗口所属程序正常退出 */
    override fun quitWindow(hwnd: HWND?) {
        val pid = lib.hs_window_pid(hwnd.windowId())
        if (pid > 0) {
            lib.hs_terminate_pid(pid, false, 0)
        }
    }

    override fun frontWindow(hwnd: HWND?) {
        lib.hs_window_raise(hwnd.windowId()).orReport("前置窗口")
    }

    override fun calmFrontWindow(hwnd: HWND?) = frontWindow(hwnd)

    /** macOS 不允许修改其他程序窗口的层级 */
    override fun topWindow(hwnd: HWND?, isTop: Boolean): Boolean {
        if (isTop) unsupported("置顶其他程序的窗口")
        return false
    }

    override fun topWindowForTitle(title: String?, isTop: Boolean): Boolean = topWindow(null, isTop)

    override fun moveWindow(hwnd: HWND?, x: Int, y: Int, w: Int, h: Int, ignoreSize: Boolean): Boolean =
        lib.hs_window_set_frame(
            hwnd.windowId(), x.toDouble(), y.toDouble(), w.toDouble(), h.toDouble(),
            if (ignoreSize) MacNativeLib.KEEP_SIZE else 0,
        ).orReport("移动窗口")

    override fun moveWindowForTitle(title: String?, x: Int, y: Int, w: Int, h: Int, ignoreSize: Boolean): Boolean =
        moveWindow(lib.hs_find_window_by_title(null, title).toHwnd(), x, y, w, h, ignoreSize)

    override fun isRunAsAdministrator(): Boolean = lib.hs_is_root()

    override fun messageBox(hwnd: HWND?, text: String?, title: String?, type: Int) {
        val style = when {
            type and CSystemDll.MB_ICONERROR != 0 -> MacNativeLib.ALERT_CRITICAL
            type and MB_ICONWARNING != 0 -> MacNativeLib.ALERT_WARNING
            else -> MacNativeLib.ALERT_INFO
        }
        lib.hs_alert(title ?: PROGRAM_NAME, text.orEmpty(), style)
    }

    override fun findWindowsByProcessName(processName: String?): HWND? =
        processName?.let { lib.hs_find_window_by_owner(it).toHwnd() }

    override fun findProcessId(processName: String?, isTerminatable: Boolean): Long =
        processName?.let { lib.hs_find_pid(it).toLong() } ?: 0L

    override fun getWindowsProxy(proxyUrl: Pointer, length: Int) {
        if (length <= 0) return
        val buf = ByteArray(length)
        lib.hs_system_proxy(buf, length)
        proxyUrl.write(0, buf, 0, length)
    }

    override fun checkS3Support(): Boolean = true

    /** macOS 没有"允许唤醒定时器"开关，能否定时唤醒取决于是否有权限调度电源事件 */
    override fun enableWakeUpTimer(): Boolean = true

    override fun setWakeUpTimer(seconds: Int): Boolean {
        val ok = lib.hs_schedule_wake(seconds)
        if (!ok && seconds > 0) {
            log.warn {
                "macOS只允许root设置定时唤醒。可用 sudo pmset repeat wakeorpoweron MTWRFSU HH:MM:SS " +
                        "设置每日固定唤醒时间，或以root身份运行脚本"
            }
        }
        return ok
    }

    override fun sleepSystem() {
        lib.hs_sleep_system().orReport("系统睡眠")
    }

    override fun killProcessByName(processName: String) {
        lib.hs_kill_process_by_name(processName, true)
    }

    override fun isProcessRunning(processName: String): Boolean = lib.hs_is_process_running(processName)

    override fun enablePowerBoot(
        enable: Boolean, processName: WString, programPath: WString, delaySec: Int, arguments: WString?,
    ): Boolean = MacLaunchAgent.setEnabled(enable, programPath.toString(), delaySec, arguments?.toString())

    override fun isTaskExists(processName: WString): Boolean = MacLaunchAgent.isEnabled()

    override fun isDllLoadedInProcess(processId: Long, dllName: String): Boolean = false

    override fun activeWindowMove(hwnd: HWND?) = unsupported("窗口拖动")

    override fun enableBlur(hwnd: HWND?) = Unit

    override fun isDebug(): Boolean = false

    /** 目录保护依赖 Windows ACL，macOS 上不提供 */
    override fun protectDirectory(directoryPath: WString, strongProtection: Boolean): Boolean {
        unsupported("软件目录保护")
        return false
    }

    override fun unprotectDirectory(directoryPath: WString): Boolean = true

    override fun isDirectoryProtected(directoryPath: WString): Boolean = false

    override fun isProcessElevated(pid: Long): Boolean = lib.hs_is_pid_root(pid.toInt())

    override fun getProcessId(processName: String): Long = lib.hs_find_pid(processName).toLong()

    override fun launchAsNormalUser(cmdLine: WString): Boolean {
        unsupported("以普通用户权限启动")
        return false
    }

    // ===================================message（注入功能）===================================

    override fun limitWindowResize(gameHWND: HWND?, enable: Boolean) {
        if (enable) unsupported("限制游戏窗口大小")
    }

    override fun uninstall() = Unit

    override fun mouseHook(enable: Boolean) {
        if (enable) unsupported("鼠标钩子")
    }

    override fun logHook(enable: Boolean) {
        if (enable) unsupported("内存日志")
    }

    override fun acHook(enable: Boolean) {
        if (enable) unsupported("阻止游戏反作弊")
    }

    override fun resizeGameWindow(enable: Boolean) {
        if (enable) unsupported("缩放游戏窗口")
    }

    override fun limitMouseRange(enable: Boolean) {
        if (enable) unsupported("限制鼠标范围")
    }

    /** macOS 的画面捕获不需要注入，由 FrameReader 直接截取窗口 */
    override fun capture(enable: Boolean) = Unit

    override fun writeCapture() = Unit

    override fun saveCapture() = Unit

    override fun developer(enable: Boolean) {
        if (enable) unsupported("游戏内控制台")
    }

    override fun showMouseTrack(enable: Boolean) {
        if (enable) unsupported("显示鼠标轨迹")
    }

    override fun presentDraw(enable: Boolean) {
        if (enable) unsupported("游戏内绘制")
    }

    override fun clearPresentDraw() = Unit

    override fun drawPresentRect(
        x: Float, y: Float, width: Float, height: Float, thickness: Float, filled: Boolean,
        r: Float, g: Float, b: Float, a: Float,
    ) = Unit

    override fun isConnected(): Boolean = false

    // ===================================tray===================================

    /** macOS 的菜单栏图标由 [club.xiaojiawei.hsscript.platform.MacTray] 实现 */
    override fun addSystemTray(trayMenu: CSystemDll.TrayMenu.Reference?): Boolean = false

    override fun removeSystemTray(): Boolean = club.xiaojiawei.hsscript.platform.MacTray.remove()

    private const val MB_ICONWARNING = 0x00000030

    /** kVK_ANSI_A */
    private const val MAC_KEY_A = 0x00

    /** kCGEventFlagMaskCommand */
    private const val CG_FLAG_COMMAND = 0x00100000L
}
