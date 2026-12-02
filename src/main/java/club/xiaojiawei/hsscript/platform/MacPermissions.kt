package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.dll.MacNativeLib
import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.utils.ConfigUtil
import club.xiaojiawei.hsscript.utils.SystemUtil
import club.xiaojiawei.hsscriptbase.config.log

/**
 * macOS 隐私权限检查。
 *
 * 权限授予的是"启动 JVM 的程序"：从终端运行时是"终端"，开机自启（launchd）时是 java 本身。
 */
object MacPermissions {

    /** 辅助功能：发送鼠标事件、移动/前置窗口所必需 */
    fun hasAccessibility(prompt: Boolean = false): Boolean = MacNativeLib.INSTANCE.hs_accessibility_trusted(prompt)

    /** 屏幕录制：截取游戏画面（自动识别任务、开发者画面捕获）所必需 */
    fun hasScreenRecording(prompt: Boolean = false): Boolean = MacNativeLib.INSTANCE.hs_screen_capture_trusted(prompt)

    /**
     * 启动时检查权限；缺少辅助功能权限时弹出系统授权对话框。
     */
    fun checkOnStartup() {
        if (!hasAccessibility(prompt = true)) {
            val text = "未获得【辅助功能】权限，脚本无法控制鼠标。" +
                    "请在 系统设置 > 隐私与安全性 > 辅助功能 中允许启动本脚本的程序（如“终端”），然后重启脚本"
            log.warn { text }
            SystemUtil.notice(text, forceNotify = true)
        } else {
            log.info { "已获得【辅助功能】权限" }
        }
        if (ConfigUtil.getBoolean(ConfigEnum.AUTO_REFRESH_GAME_TASK) && !hasScreenRecording(prompt = true)) {
            log.warn {
                "已开启自动识别任务，但未获得【屏幕录制】权限，无法截取游戏画面。" +
                        "请在 系统设置 > 隐私与安全性 > 屏幕录制 中允许启动本脚本的程序"
            }
        }
    }
}
