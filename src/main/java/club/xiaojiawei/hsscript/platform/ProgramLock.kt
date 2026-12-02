package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.consts.PROGRAM_NAME
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinError
import java.io.File
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption

/**
 * 单实例锁：保证同一用户只运行一个脚本。
 */
object ProgramLock {

    /** 进程存活期间一直持有，进程退出时由系统释放 */
    @Volatile
    private var fileLock: FileLock? = null

    /**
     * @return true 表示获取成功（当前没有其他实例在运行）
     */
    fun acquire(): Boolean = if (OS.isWindows) acquireWindowsMutex() else acquireFileLock()

    private fun acquireWindowsMutex(): Boolean {
        Kernel32.INSTANCE.CreateMutex(null, true, "$PROGRAM_NAME.lock")
        return Kernel32.INSTANCE.GetLastError() != WinError.ERROR_ALREADY_EXISTS
    }

    private fun acquireFileLock(): Boolean {
        val file = File(System.getProperty("java.io.tmpdir"), "$PROGRAM_NAME.lock")
        return runCatching {
            val channel = FileChannel.open(file.toPath(), StandardOpenOption.CREATE, StandardOpenOption.WRITE)
            val lock = channel.tryLock()
            if (lock == null) {
                channel.close()
                false
            } else {
                fileLock = lock
                true
            }
        }.getOrDefault(true)
    }
}
