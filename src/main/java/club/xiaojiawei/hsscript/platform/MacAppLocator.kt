package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.dll.MacNativeLib
import java.io.File

/**
 * 在 macOS 上定位炉石传说和战网（Windows 上从注册表读取）。
 *
 * macOS 目录结构：
 * - 炉石：/Applications/Hearthstone/Hearthstone.app，日志在 /Applications/Hearthstone/Logs
 * - 战网：/Applications/Battle.net.app
 */
object MacAppLocator {

    const val GAME_BUNDLE_ID = "unity.Blizzard Entertainment.Hearthstone"

    const val GAME_APP_NAME = "Hearthstone.app"

    const val PLATFORM_APP_NAME = "Battle.net.app"

    private val PLATFORM_BUNDLE_IDS = listOf("net.battle.app", "net.battle.bootstrapper")

    private fun bundlePath(bundleId: String): File? =
        MacNativeLib.readString { buf, cap -> MacNativeLib.INSTANCE.hs_app_path_for_bundle_id(bundleId, buf, cap) }
            ?.let(::File)
            ?.takeIf { it.exists() }

    private fun applicationDirs(): List<File> =
        listOf(File("/Applications"), File(System.getProperty("user.home"), "Applications"))

    /** 炉石安装目录（包含 Hearthstone.app、Logs、client.config 的目录） */
    fun findGameInstallDir(): File? {
        bundlePath(GAME_BUNDLE_ID)?.parentFile?.let { return it }
        return applicationDirs().map { File(it, "Hearthstone") }.firstOrNull { File(it, GAME_APP_NAME).exists() }
    }

    /** Battle.net.app 的路径 */
    fun findPlatformApp(): File? {
        PLATFORM_BUNDLE_IDS.firstNotNullOfOrNull(::bundlePath)?.let { return it }
        return applicationDirs().map { File(it, PLATFORM_APP_NAME) }.firstOrNull { it.exists() }
    }

    /** .app 包内的可执行文件 */
    fun bundleExecutable(app: File): File? =
        MacNativeLib.readString { buf, cap -> MacNativeLib.INSTANCE.hs_bundle_executable(app.absolutePath, buf, cap) }
            ?.let(::File)
            ?.takeIf { it.canExecute() }

    /**
     * 规范化用户选择的战网路径：可以是 Battle.net.app 本身、其所在目录或包内的可执行文件。
     */
    fun normalizePlatformApp(path: String): File? {
        val file = File(path.trim())
        val app = when {
            file.name.endsWith(".app") -> file
            File(file, PLATFORM_APP_NAME).exists() -> File(file, PLATFORM_APP_NAME)
            else -> generateSequence(file) { it.parentFile }.firstOrNull { it.name.endsWith(".app") }
        }
        return app?.takeIf { it.isDirectory }
    }
}
