package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.consts.ROOT_PATH
import club.xiaojiawei.hsscriptbase.config.log
import java.io.File
import java.nio.file.Files
import java.nio.file.Path

/**
 * macOS 开机自启：在 ~/Library/LaunchAgents 写入 launchd 配置（相当于 Windows 的计划任务）。
 * 登录后由 launchd 延迟启动脚本的启动器 [MAC_LAUNCHER_NAME]。
 */
object MacLaunchAgent {

    const val LABEL = "club.xiaojiawei.hs-script"

    /** macOS 发行包中的启动脚本 */
    const val MAC_LAUNCHER_NAME = "hs-script.command"

    val plistFile: File
        get() = Path.of(System.getProperty("user.home"), "Library", "LaunchAgents", "$LABEL.plist").toFile()

    fun launcherFile(): File? = File(ROOT_PATH, MAC_LAUNCHER_NAME).takeIf { it.isFile }

    fun isEnabled(): Boolean = plistFile.isFile

    fun setEnabled(enable: Boolean, programPath: String, delaySec: Int, arguments: String?): Boolean {
        return runCatching {
            if (!enable) {
                Files.deleteIfExists(plistFile.toPath())
                return@runCatching true
            }
            plistFile.parentFile.mkdirs()
            plistFile.writeText(buildPlist(programPath, delaySec, arguments, ROOT_PATH))
            true
        }.onFailure {
            log.error(it) { "写入开机自启配置失败: $plistFile" }
        }.getOrDefault(false)
    }

    private fun shellQuote(s: String): String = "'" + s.replace("'", "'\\''") + "'"

    private fun xmlEscape(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun buildPlist(programPath: String, delaySec: Int, arguments: String?, workingDirectory: String): String {
        val command = buildString {
            if (delaySec > 0) append("sleep ").append(delaySec).append("; ")
            append("exec ").append(shellQuote(programPath))
            arguments?.takeIf { it.isNotBlank() }?.let { append(' ').append(shellQuote(it)) }
        }
        return """
            |<?xml version="1.0" encoding="UTF-8"?>
            |<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            |<plist version="1.0">
            |<dict>
            |    <key>Label</key>
            |    <string>$LABEL</string>
            |    <key>ProgramArguments</key>
            |    <array>
            |        <string>/bin/sh</string>
            |        <string>-c</string>
            |        <string>${xmlEscape(command)}</string>
            |    </array>
            |    <key>WorkingDirectory</key>
            |    <string>${xmlEscape(workingDirectory)}</string>
            |    <key>RunAtLoad</key>
            |    <true/>
            |    <key>ProcessType</key>
            |    <string>Interactive</string>
            |</dict>
            |</plist>
            |""".trimMargin()
    }
}
