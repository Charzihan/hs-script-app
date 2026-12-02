package club.xiaojiawei.hsscript.service

import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.remote.RemoteControlServer
import club.xiaojiawei.hsscript.utils.ConfigUtil
import club.xiaojiawei.hsscriptbase.config.log

/**
 * 远程控制服务：按配置启动/停止 [RemoteControlServer]
 */
object RemoteControlService : Service<Boolean>() {

    override fun execStart(): Boolean {
        // 精简过的 Java 运行时可能不包含 jdk.httpserver 模块
        val available = runCatching { Class.forName("com.sun.net.httpserver.HttpServer") }.isSuccess
        if (!available) {
            log.warn { "当前 Java 运行时缺少 jdk.httpserver 模块，无法启动远程控制" }
            return false
        }
        return RemoteControlServer.start(ConfigUtil.getInt(ConfigEnum.REMOTE_CONTROL_PORT))
    }

    override fun execStop(): Boolean {
        RemoteControlServer.stop()
        return true
    }

    override fun getStatus(value: Boolean?): Boolean =
        value ?: ConfigUtil.getBoolean(ConfigEnum.REMOTE_CONTROL_ENABLE)
}
