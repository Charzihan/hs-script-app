package club.xiaojiawei.hsscript.platform

/**
 * 当前运行的操作系统
 *
 * Windows 下沿用原有的 DLL 实现；macOS 下由 hs-script-macos（Rust）提供的 libhs_macos.dylib 实现。
 */
object OS {

    private val osName: String = System.getProperty("os.name").orEmpty().lowercase()

    val isWindows: Boolean = osName.startsWith("windows")

    val isMac: Boolean = osName.startsWith("mac") || osName.contains("darwin")

    val displayName: String = System.getProperty("os.name").orEmpty()

}
