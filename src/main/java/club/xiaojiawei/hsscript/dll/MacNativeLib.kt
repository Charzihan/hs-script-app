package club.xiaojiawei.hsscript.dll

import club.xiaojiawei.hsscript.consts.LIB_MACOS_FILE
import club.xiaojiawei.hsscript.consts.LIBRARY_PATH
import club.xiaojiawei.hsscript.consts.ROOT_PATH
import club.xiaojiawei.hsscriptbase.config.log
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.ptr.IntByReference
import java.io.File
import java.nio.Buffer
import java.nio.file.Path

/**
 * macOS 原生层（hs-script-macos/include/hs_macos.h）的 JNA 绑定。
 *
 * 约定：窗口用 CGWindowID 表示（在 Kotlin 侧包装进 [HWND]，见 [toHwnd]/[windowId]），
 * 坐标单位为屏幕点（point），"客户区"坐标相对于窗口内容区（不含标题栏）左上角。
 * 修改此接口时必须同步修改头文件并递增 [ABI_VERSION]。
 */
@Suppress("FunctionName")
interface MacNativeLib : Library {

    @Structure.FieldOrder("x", "y", "width", "height")
    class HsRect : Structure() {
        @JvmField
        var x: Double = 0.0

        @JvmField
        var y: Double = 0.0

        @JvmField
        var width: Double = 0.0

        @JvmField
        var height: Double = 0.0
    }

    @Structure.FieldOrder("x", "y")
    class HsPoint : Structure() {
        @JvmField
        var x: Double = 0.0

        @JvmField
        var y: Double = 0.0
    }

    interface HotkeyCallback : Callback {
        fun invoke(id: Int)
    }

    fun hs_abi_version(): Int
    fun hs_last_error(buf: ByteArray, cap: Int): Int

    fun hs_accessibility_trusted(prompt: Boolean): Boolean
    fun hs_screen_capture_trusted(prompt: Boolean): Boolean

    fun hs_find_pid(name: String): Int
    fun hs_is_process_running(name: String): Boolean
    fun hs_kill_process_by_name(name: String, force: Boolean): Int
    fun hs_terminate_pid(pid: Int, force: Boolean, timeoutMs: Int): Boolean
    fun hs_is_pid_alive(pid: Int): Boolean

    /** 请求应用退出（与在程序坞中选“退出”相同，不需要任何权限）；只表示请求已发出，退出要另行等待 */
    fun hs_request_quit(pid: Int): Boolean

    /** 在独立的会话中启动程序（不随脚本所在的终端退出），返回 pid，失败返回 0 */
    fun hs_spawn_detached(path: String, args: Array<String>, argc: Int): Int
    fun hs_is_root(): Boolean
    fun hs_is_pid_root(pid: Int): Boolean
    fun hs_is_file_open(path: String, pid: Int): Boolean
    fun hs_is_app_responsive(pid: Int, timeoutSeconds: Double): Int

    fun hs_find_main_window(pid: Int): Long
    fun hs_find_window_by_owner(owner: String): Long
    fun hs_find_window_by_title(owner: String?, title: String?): Long
    fun hs_window_exists(window: Long): Boolean
    fun hs_window_pid(window: Long): Int
    fun hs_window_frame(window: Long, out: HsRect): Boolean
    fun hs_window_content_frame(window: Long, out: HsRect): Boolean
    fun hs_window_web_view_frame(window: Long, out: HsRect): Boolean
    fun hs_window_is_minimized(window: Long): Boolean
    fun hs_window_set_minimized(window: Long, minimized: Boolean): Boolean
    fun hs_window_set_frame(window: Long, x: Double, y: Double, width: Double, height: Double, flags: Int): Boolean
    fun hs_window_raise(window: Long): Boolean
    fun hs_window_close(window: Long): Boolean
    fun hs_frontmost_pid(): Int
    fun hs_window_at_point(x: Double, y: Double): Long

    fun hs_mouse_click(window: Long, x: Double, y: Double, button: Int, mode: Int): Boolean
    fun hs_mouse_move(window: Long, x: Double, y: Double, mode: Int): Boolean
    fun hs_mouse_human_move(
        window: Long, fromX: Double, fromY: Double, toX: Double, toY: Double, speed: Int, mode: Int,
    ): Boolean

    fun hs_cursor_position(out: HsPoint): Boolean
    fun hs_send_text(pid: Int, text: String): Boolean
    fun hs_key_tap(pid: Int, macKeycode: Int, cgEventFlags: Long): Boolean

    fun hs_hotkey_set_callback(callback: HotkeyCallback?)
    fun hs_hotkey_register(id: Int, awtVkCode: Int, modifiers: Int): Boolean
    fun hs_hotkey_unregister(id: Int): Boolean
    fun hs_hotkey_unregister_all()

    fun hs_capture_window(window: Long, buffer: Buffer?, capacity: Long, outWidth: IntByReference, outHeight: IntByReference): Long

    fun hs_sleep_system(): Boolean
    fun hs_sleep_display(): Boolean
    fun hs_schedule_wake(secondsFromNow: Int): Boolean

    fun hs_system_proxy(buf: ByteArray, cap: Int): Int
    fun hs_notify(title: String, subtitle: String, message: String): Boolean
    fun hs_alert(title: String, message: String, style: Int): Boolean
    fun hs_app_path_for_bundle_id(bundleId: String, buf: ByteArray, cap: Int): Int
    fun hs_bundle_executable(bundlePath: String, buf: ByteArray, cap: Int): Int

    companion object {

        const val ABI_VERSION = 3

        /** hs_window_set_frame flags */
        const val KEEP_POSITION = 1
        const val KEEP_SIZE = 2

        const val ALERT_INFO = 0
        const val ALERT_WARNING = 1
        const val ALERT_CRITICAL = 2

        /** 指定 dylib 路径（调试用），例如 -Dhs.macos.lib=/path/to/libhs_macos.dylib */
        const val LIB_PATH_PROPERTY = "hs.macos.lib"

        private const val STRING_BUFFER_SIZE = 4096

        val INSTANCE: MacNativeLib by lazy { load() }

        private fun candidates(): List<File> {
            val name = LIB_MACOS_FILE.name
            val root = Path.of(ROOT_PATH)
            return listOfNotNull(
                System.getProperty(LIB_PATH_PROPERTY)?.let { File(it) },
                Path.of(LIBRARY_PATH, name).toFile(),
                Path.of(LIBRARY_PATH, "dll", name).toFile(),
                // 开发环境：直接使用 cargo 的构建产物
                root.resolve("hs-script-macos/target/release/$name").toFile(),
                root.resolve("../hs-script-macos/target/release/$name").toFile(),
                root.resolve("hs-script-macos/target/debug/$name").toFile(),
                root.resolve("../hs-script-macos/target/debug/$name").toFile(),
            )
        }

        private fun load(): MacNativeLib {
            val file = candidates().firstOrNull { it.isFile }
                ?: throw UnsatisfiedLinkError(
                    "找不到${LIB_MACOS_FILE.name}，已查找: ${candidates().joinToString { it.absolutePath }}。" +
                            "请先在 hs-script-macos 目录执行 cargo build --release"
                )
            log.info { "加载macOS原生库: ${file.canonicalPath}" }
            val lib = Native.load(
                file.canonicalPath,
                MacNativeLib::class.java,
                mapOf(Library.OPTION_STRING_ENCODING to "UTF-8"),
            )
            val abi = lib.hs_abi_version()
            if (abi != ABI_VERSION) {
                log.warn { "macOS原生库ABI版本不匹配：期望$ABI_VERSION，实际$abi，请重新构建hs-script-macos" }
            }
            return lib
        }

        /** 当前线程上一次失败调用的原因 */
        fun lastError(): String = readString { buf, cap -> INSTANCE.hs_last_error(buf, cap) }.orEmpty()

        fun readString(call: (ByteArray, Int) -> Int): String? {
            val buf = ByteArray(STRING_BUFFER_SIZE)
            val n = call(buf, buf.size)
            if (n <= 0) return null
            return String(buf, 0, minOf(n, buf.size - 1), Charsets.UTF_8)
        }
    }
}

/** macOS 下 [HWND] 里装的是 CGWindowID */
fun HWND?.windowId(): Long = this?.pointer?.let { Pointer.nativeValue(it) } ?: 0L

fun Long.toHwnd(): HWND? = if (this > 0) HWND(Pointer(this)) else null
