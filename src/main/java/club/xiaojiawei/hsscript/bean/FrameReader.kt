package club.xiaojiawei.hsscript.bean

import club.xiaojiawei.hsscript.consts.GAME_CN_NAME
import club.xiaojiawei.hsscript.dll.CaptureReader
import club.xiaojiawei.hsscript.dll.MacNativeLib
import club.xiaojiawei.hsscript.dll.windowId
import club.xiaojiawei.hsscript.platform.OS
import club.xiaojiawei.hsscript.status.ScriptStatus
import club.xiaojiawei.hsscript.utils.toBufferedImage
import club.xiaojiawei.hsscriptbase.config.log
import java.awt.image.BufferedImage
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.sun.jna.ptr.IntByReference
import kotlin.math.log

/**
 * @author 肖嘉威
 * @date 2025/8/20 11:54
 */
class FrameReader : Closeable {
    private var nativeHandle: Long = 0
    private var frameBuffer: ByteBuffer? = null
    private var isInitialized = false

    /** macOS：没有注入的写入端，每次读取时直接截取游戏窗口 */
    private var macFrameCounter = 0

    private fun ensureBuffer(size: Int): ByteBuffer {
        val current = frameBuffer
        if (current != null && current.capacity() >= size) return current
        return ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder()).also { frameBuffer = it }
    }

    private fun captureMac(): FrameData? {
        val window = ScriptStatus.gameHWND.windowId()
        if (window == 0L) return null
        val lib = MacNativeLib.INSTANCE
        val width = IntByReference()
        val height = IntByReference()
        var buffer = frameBuffer
        var written = lib.hs_capture_window(window, buffer?.clear(), buffer?.capacity()?.toLong() ?: 0L, width, height)
        if (written < 0) {
            // 缓冲区不足，返回值为所需字节数的相反数
            buffer = ensureBuffer((-written).toInt())
            written = lib.hs_capture_window(window, buffer.clear(), buffer.capacity().toLong(), width, height)
        }
        if (written <= 0 || buffer == null) {
            log.debug { "截取${GAME_CN_NAME}画面失败：${MacNativeLib.lastError()}" }
            return null
        }
        return FrameData(
            buffer = buffer,
            width = width.value,
            height = height.value,
            frameCounter = ++macFrameCounter,
            format = 0,
        )
    }

    fun initialize(): Boolean {
        if (OS.isMac) {
            if (!MacNativeLib.INSTANCE.hs_screen_capture_trusted(false)) {
                log.warn { "未获得【屏幕录制】权限，无法截取${GAME_CN_NAME}画面" }
            }
            isInitialized = true
            return true
        }
        nativeHandle = CaptureReader.nativeInit()
        if (nativeHandle != 0L) {
            isInitialized = true
            return true
        }
        return false
    }

    fun tryReadFrame(): FrameData? {
        if (!isInitialized) return null
        if (OS.isMac) return captureMac()

        val frameInfo = CaptureReader.nativeGetFrameInfo(nativeHandle) ?: return null
        val width = frameInfo[0]
        val height = frameInfo[1]
        val frameCounter = frameInfo[2]

        if (width <= 0 || height <= 0) return null

        val bufferSize = width * height * 4

        // 复用或创建缓冲区
        if (frameBuffer == null || frameBuffer!!.capacity() < bufferSize) {
            frameBuffer = ByteBuffer.allocateDirect(bufferSize).apply {
                order(ByteOrder.nativeOrder())
            }
        }

        frameBuffer?.clear()

        if (CaptureReader.nativeTryRead(nativeHandle, frameBuffer!!)) {
            return FrameData(
                buffer = frameBuffer!!,
                width = width,
                height = height,
                frameCounter = frameCounter,
                format = frameInfo[3]
            )
        }

        return null
    }

    fun waitForFrame(timeoutMs: Int = 1000): FrameData? {
        if (!isInitialized) return null
        if (OS.isMac) return captureMac()

        val frameInfo = CaptureReader.nativeGetFrameInfo(nativeHandle) ?: return null
        val width = frameInfo[0]
        val height = frameInfo[1]

        if (width <= 0 || height <= 0) return null

        val bufferSize = width * height * 4

        if (frameBuffer == null || frameBuffer!!.capacity() < bufferSize) {
            frameBuffer = ByteBuffer.allocateDirect(bufferSize).apply {
                order(ByteOrder.nativeOrder())
            }
        }

        frameBuffer?.clear()

        if (CaptureReader.nativeWaitAndRead(nativeHandle, frameBuffer!!, timeoutMs)) {
            val updatedInfo = CaptureReader.nativeGetFrameInfo(nativeHandle) ?: return null
            return FrameData(
                buffer = frameBuffer!!,
                width = updatedInfo[0],
                height = updatedInfo[1],
                frameCounter = updatedInfo[2],
                format = updatedInfo[3]
            )
        }

        return null
    }

    fun waitForNewFrame(timeoutMs: Int = 1000): FrameData? {
        if (!isInitialized) return null
        if (OS.isMac) return captureMac()

        try {
            val frameInfo = CaptureReader.nativeGetFrameInfo(nativeHandle) ?: return null
            val width = frameInfo[0]
            val height = frameInfo[1]

            if (width <= 0 || height <= 0) return null

            val bufferSize = width * height * 4

            if (frameBuffer == null || frameBuffer!!.capacity() < bufferSize) {
                frameBuffer = ByteBuffer.allocateDirect(bufferSize).apply {
                    order(ByteOrder.nativeOrder())
                }
            }

            frameBuffer?.clear()

            if (CaptureReader.nativeWaitForNewFrame(nativeHandle, frameBuffer!!, timeoutMs)) {
                val updatedInfo = CaptureReader.nativeGetFrameInfo(nativeHandle) ?: return null
                return FrameData(
                    buffer = frameBuffer!!,
                    width = updatedInfo[0],
                    height = updatedInfo[1],
                    frameCounter = updatedInfo[2],
                    format = updatedInfo[3]
                )
            }

            return null

        } catch (e: Exception) {
            log.info (e){ "Exception in waitForNewFrame" }
            return null
        }
    }

    /**
     * 获取读取器统计信息
     */
    fun getStats(): ReaderStats? {
        if (!isInitialized) return null
        if (OS.isMac) return ReaderStats(macFrameCounter, 0, 1, MacNativeLib.ABI_VERSION)

        val stats = CaptureReader.nativeGetStats(nativeHandle) ?: return null
        return ReaderStats(
            framesWritten = stats[0],
            framesDropped = stats[1],
            readerCount = stats[2],
            version = stats[3]
        )
    }

    /**
     * 检查写入端是否活跃
     */
    fun isWriterActive(): Boolean {
        if (!isInitialized) return false
        if (OS.isMac) return MacNativeLib.INSTANCE.hs_window_exists(ScriptStatus.gameHWND.windowId())
        val frameInfo = CaptureReader.nativeGetFrameInfo(nativeHandle) ?: return false
        return frameInfo[5] > 0 // dataReady flag
    }

    override fun close() {
        destroy()
    }

    fun destroy() {
        if (isInitialized) {
            if (!OS.isMac) CaptureReader.nativeDestroy(nativeHandle)
            isInitialized = false
            nativeHandle = 0
            frameBuffer = null
        }
    }
}

// 帧数据类
data class FrameData(
    val buffer: ByteBuffer, // BGRA排列的图片数据
    val width: Int,
    val height: Int,
    val frameCounter: Int, // 帧计数器
    val format: Int // 写入端的像素格式(0=ARGB, 1=ABGR)
) {

    fun toBufferedImage(): BufferedImage {
        return buffer.toBufferedImage(width, height)
    }

    fun toArgbArray(): IntArray? {
        if (format == 0) {
            val pixels = IntArray(width * height)
            buffer.rewind()
            buffer.asIntBuffer().get(pixels)
            return pixels
        } else if (format == 1) {
            val pixels = IntArray(width * height)
            buffer.rewind()
            buffer.asIntBuffer().get(pixels)

            // ABGR -> ARGB 转换
            for (i in pixels.indices) {
                val abgr = pixels[i]
                pixels[i] = (abgr and 0xFF00FF00.toInt()) or
                        ((abgr and 0x00FF0000) ushr 16) or
                        ((abgr and 0x000000FF) shl 16)
            }

            return pixels
        }
        return null
    }

    fun toAbgrArray(): IntArray? {
        if (format == 1) {
            val pixels = IntArray(width * height)
            buffer.rewind()
            buffer.asIntBuffer().get(pixels)
            return pixels
        } else if (format == 0) {
            val pixels = IntArray(width * height)
            buffer.rewind()
            buffer.asIntBuffer().get(pixels)

            // ABGR -> ARGB 转换
            for (i in pixels.indices) {
                val abgr = pixels[i]
                pixels[i] = (abgr and 0xFF00FF00.toInt()) or
                        ((abgr and 0x00FF0000) ushr 16) or
                        ((abgr and 0x000000FF) shl 16)
            }

            return pixels
        }
        return null
    }
}

// 统计信息类
data class ReaderStats(
    val framesWritten: Int, // 已写入帧数
    val framesDropped: Int, // 丢弃帧数
    val readerCount: Int, // 当前读取进程数量
    val version: Int, // 版本号
)