package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.consts.PROGRAM_NAME
import club.xiaojiawei.hsscript.enums.WindowEnum
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.utils.SystemUtil
import club.xiaojiawei.hsscript.utils.WindowUtil
import club.xiaojiawei.hsscriptbase.config.log
import java.awt.EventQueue
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.Taskbar
import java.awt.TrayIcon
import javax.imageio.ImageIO

/**
 * macOS 菜单栏图标（Windows 上对应 CSystemDll.addSystemTray 的原生托盘）。
 * macOS 的 AWT 托盘就是原生 NSStatusItem，不存在 Windows 上 AWT 托盘的显示和编码问题。
 */
object MacTray {

    @Volatile
    private var trayIcon: TrayIcon? = null

    fun install(): Boolean {
        if (trayIcon != null) return true
        if (!SystemTray.isSupported()) {
            log.warn { "当前系统不支持菜单栏图标" }
            return false
        }
        val image = runCatching { ImageIO.read(SystemUtil.getProgramIconFile()) }.getOrNull() ?: run {
            log.warn { "读取图标失败: ${SystemUtil.getProgramIconFile()}" }
            return false
        }
        var ok = false
        // AWT 必须在其事件线程上操作，不能在 JavaFX 线程上调用
        EventQueue.invokeAndWait {
            runCatching {
                if (Taskbar.isTaskbarSupported() && Taskbar.getTaskbar().isSupported(Taskbar.Feature.ICON_IMAGE)) {
                    Taskbar.getTaskbar().iconImage = image
                }
                val pauseItem = MenuItem(if (PauseStatus.isPause) "开始" else "暂停")
                pauseItem.addActionListener { PauseStatus.asyncSetPause(!PauseStatus.isPause) }
                PauseStatus.addChangeListener { _, _, isPause: Boolean ->
                    EventQueue.invokeLater { pauseItem.label = if (isPause) "开始" else "暂停" }
                }
                val menu = PopupMenu().apply {
                    add(MenuItem("显示/隐藏主界面").apply { addActionListener { toggleMainWindow() } })
                    addSeparator()
                    add(pauseItem)
                    add(MenuItem("设置").apply {
                        addActionListener {
                            WindowUtil.showStage(WindowEnum.SETTINGS, WindowUtil.getStage(WindowEnum.MAIN))
                        }
                    })
                    add(MenuItem("统计").apply {
                        addActionListener {
                            WindowUtil.showStage(WindowEnum.STATISTICS, WindowUtil.getStage(WindowEnum.MAIN))
                        }
                    })
                    addSeparator()
                    add(MenuItem("退出").apply { addActionListener { SystemUtil.shutdownSoft() } })
                }
                val icon = TrayIcon(image, PROGRAM_NAME, menu).apply { isImageAutoSize = true }
                SystemTray.getSystemTray().add(icon)
                trayIcon = icon
                ok = true
            }.onFailure { log.error(it) { "创建菜单栏图标失败" } }
        }
        return ok
    }

    private fun toggleMainWindow() {
        val mainStage = WindowUtil.getStage(WindowEnum.MAIN)
        if (mainStage == null || !mainStage.isShowing || mainStage.isIconified) {
            WindowUtil.showStage(WindowEnum.MAIN)
        } else {
            WindowUtil.hideAllStage()
        }
    }

    fun remove(): Boolean {
        val icon = trayIcon ?: return true
        trayIcon = null
        EventQueue.invokeLater { runCatching { SystemTray.getSystemTray().remove(icon) } }
        return true
    }
}
