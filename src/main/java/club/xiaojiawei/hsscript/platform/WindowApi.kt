package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.dll.MacNativeLib
import club.xiaojiawei.hsscript.dll.User32ExDll
import club.xiaojiawei.hsscript.dll.windowId
import com.sun.jna.WString
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.WinUser
import kotlin.math.roundToInt

/**
 * 窗口操作的跨平台封装，替代代码中直接调用的 User32 函数。
 *
 * Windows 实现与原先的 User32 调用完全一致；macOS 实现基于 libhs_macos.dylib，
 * 其中 [HWND] 里装的是 CGWindowID，坐标单位为屏幕点。
 */
interface WindowApi {

    fun isWindow(hwnd: HWND?): Boolean

    fun isMinimized(hwnd: HWND?): Boolean

    /** 还原最小化的窗口 */
    fun restore(hwnd: HWND?): Boolean

    fun minimize(hwnd: HWND?): Boolean

    /** 客户区：left = top = 0，right/bottom 为宽高（同 GetClientRect） */
    fun getClientRect(hwnd: HWND?, rect: WinDef.RECT): Boolean

    /** 窗口外框的屏幕坐标（同 GetWindowRect） */
    fun getWindowRect(hwnd: HWND?, rect: WinDef.RECT): Boolean

    /**
     * 同 SetWindowPos(hwnd, null, ...)。macOS 上只识别 SWP_NOMOVE / SWP_NOSIZE，宽高为窗口外框尺寸。
     */
    fun setWindowPos(hwnd: HWND?, x: Int, y: Int, width: Int, height: Int, flags: Int): Boolean

    /** 把窗口放到最底层且不激活 */
    fun sendToBottom(hwnd: HWND?): Boolean

    /** 同 FindWindow。macOS 没有窗口类名，只按标题查找（需要屏幕录制权限才能读到其他程序的窗口标题） */
    fun findWindow(className: String?, title: String?): HWND?

    /** 上一次失败的原因，用于日志 */
    fun lastError(): String

    companion object {
        val INSTANCE: WindowApi by lazy { if (OS.isMac) MacWindowApi else Win32WindowApi }
    }
}

private object Win32WindowApi : WindowApi {

    override fun isWindow(hwnd: HWND?): Boolean = User32.INSTANCE.IsWindow(hwnd)

    override fun isMinimized(hwnd: HWND?): Boolean = User32ExDll.INSTANCE.IsIconic(hwnd)

    override fun restore(hwnd: HWND?): Boolean = User32.INSTANCE.ShowWindow(hwnd, WinUser.SW_RESTORE)

    override fun minimize(hwnd: HWND?): Boolean = User32.INSTANCE.ShowWindow(hwnd, WinUser.SW_MINIMIZE)

    override fun getClientRect(hwnd: HWND?, rect: WinDef.RECT): Boolean = User32.INSTANCE.GetClientRect(hwnd, rect)

    override fun getWindowRect(hwnd: HWND?, rect: WinDef.RECT): Boolean = User32.INSTANCE.GetWindowRect(hwnd, rect)

    override fun setWindowPos(hwnd: HWND?, x: Int, y: Int, width: Int, height: Int, flags: Int): Boolean =
        User32.INSTANCE.SetWindowPos(hwnd, null, x, y, width, height, flags)

    override fun sendToBottom(hwnd: HWND?): Boolean = User32ExDll.INSTANCE.SetWindowPos(
        hwnd, User32ExDll.HWND_BOTTOM, 0, 0, 0, 0,
        WinUser.SWP_NOACTIVATE xor WinUser.SWP_NOMOVE xor WinUser.SWP_NOSIZE,
    )

    override fun findWindow(className: String?, title: String?): HWND? =
        User32ExDll.INSTANCE.FindWindowW(className?.let(::WString), title?.let(::WString))

    override fun lastError(): String = "错误代码：" + Kernel32.INSTANCE.GetLastError()
}

private object MacWindowApi : WindowApi {

    private val lib: MacNativeLib get() = MacNativeLib.INSTANCE

    override fun isWindow(hwnd: HWND?): Boolean = hwnd != null && lib.hs_window_exists(hwnd.windowId())

    override fun isMinimized(hwnd: HWND?): Boolean = hwnd != null && lib.hs_window_is_minimized(hwnd.windowId())

    override fun restore(hwnd: HWND?): Boolean = lib.hs_window_set_minimized(hwnd.windowId(), false)

    override fun minimize(hwnd: HWND?): Boolean = lib.hs_window_set_minimized(hwnd.windowId(), true)

    override fun getClientRect(hwnd: HWND?, rect: WinDef.RECT): Boolean {
        val content = MacNativeLib.HsRect()
        if (!lib.hs_window_content_frame(hwnd.windowId(), content)) return false
        rect.left = 0
        rect.top = 0
        rect.right = content.width.roundToInt()
        rect.bottom = content.height.roundToInt()
        return true
    }

    override fun getWindowRect(hwnd: HWND?, rect: WinDef.RECT): Boolean {
        val frame = MacNativeLib.HsRect()
        if (!lib.hs_window_frame(hwnd.windowId(), frame)) return false
        rect.left = frame.x.roundToInt()
        rect.top = frame.y.roundToInt()
        rect.right = (frame.x + frame.width).roundToInt()
        rect.bottom = (frame.y + frame.height).roundToInt()
        return true
    }

    override fun setWindowPos(hwnd: HWND?, x: Int, y: Int, width: Int, height: Int, flags: Int): Boolean {
        var macFlags = 0
        if (flags and WinUser.SWP_NOMOVE != 0) macFlags = macFlags or MacNativeLib.KEEP_POSITION
        if (flags and WinUser.SWP_NOSIZE != 0) macFlags = macFlags or MacNativeLib.KEEP_SIZE
        return lib.hs_window_set_frame(
            hwnd.windowId(), x.toDouble(), y.toDouble(), width.toDouble(), height.toDouble(), macFlags,
        )
    }

    /** macOS 不能调整其他程序窗口的层级 */
    override fun sendToBottom(hwnd: HWND?): Boolean = false

    override fun findWindow(className: String?, title: String?): HWND? {
        if (title.isNullOrBlank()) return null
        val id = lib.hs_find_window_by_title(null, title)
        return if (id > 0) HWND(com.sun.jna.Pointer(id)) else null
    }

    override fun lastError(): String = MacNativeLib.lastError()
}
