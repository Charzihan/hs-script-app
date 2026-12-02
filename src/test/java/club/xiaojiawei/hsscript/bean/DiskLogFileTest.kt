package club.xiaojiawei.hsscript.bean

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * 磁盘日志是游戏边写、脚本边读的：读到文件末尾的半行时不能返回它（macOS 上只能读磁盘日志）。
 */
class DiskLogFileTest {

    private val file: File = File.createTempFile("hs-disk-log", ".log")

    @AfterTest
    fun cleanup() {
        file.delete()
    }

    @Test
    fun `a line still being written is returned only once it is complete`() {
        file.writeText("D 10:00:00.0000000 first\nD 10")
        DiskLogFile(file.absolutePath).use { log ->
            assertEquals("D 10:00:00.0000000 first", log.readLine())
            assertNull(log.readLine(), "half a line must not be consumed")
            val mark = log.getPosition()
            assertEquals(25L, mark)

            file.appendText(":00:01.0000000 second\n")
            assertEquals("D 10:00:01.0000000 second", log.readLine())
            assertNull(log.readLine())

            // Position stays exact after hitting EOF, so seeking back re-reads the whole line.
            log.seek(mark)
            assertEquals("D 10:00:01.0000000 second", log.readLine())
        }
    }

    @Test
    fun `position after reaching the end is not off by one`() {
        file.writeText("a\nb\n")
        DiskLogFile(file.absolutePath).use { log ->
            assertEquals(listOf("a", "b"), log.readAll())
            assertNull(log.readLine())
            assertEquals(file.length(), log.getPosition())
            file.appendText("c\n")
            log.seek(log.getPosition())
            assertEquals("c", log.readLine())
        }
    }

    @Test
    fun `windows line endings`() {
        file.writeText("a\r\nb\r\n")
        DiskLogFile(file.absolutePath).use { log ->
            assertEquals("a", log.readLine())
            assertEquals("b", log.readLine())
            assertNull(log.readLine())
        }
    }
}
