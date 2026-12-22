package com.okgi.gi.shizuku

import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.okgi.gi.touch.VirtualScreenInfo
import java.io.File
import java.io.FileOutputStream

/**
 * 运行在 Shizuku 用户服务进程（uid 0）内的虚拟屏 + 抓帧器。
 *
 * 为什么放在这个进程：
 *  - createVirtualDisplay 需要 CAPTURE_VIDEO_OUTPUT，应用进程没有，uid 0 有。
 *  - ImageReader 的帧在同一进程内可直接读，不必跨进程搬 13MB 像素。
 *  - 抓帧结果写到 /data/local/tmp，应用进程再 open 成 FD 读走。
 *
 * 输出格式与 screencap 一致：4 字节宽 + 4 字节高 + 4 字节 format + RGBA 像素，
 * 这样应用侧 RawScreencap.decode 可直接复用，无需第二套解码。
 */
class VirtualScreenDriver {

    private var displayManager: DisplayManager? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    @Volatile
    private var lastImage: Image? = null

    @Volatile
    private var width: Int = 0

    @Volatile
    private var height: Int = 0

    @Volatile
    private var displayId: Int = -1

    fun isReady(): Boolean = virtualDisplay != null && imageReader != null

    fun currentDisplayId(): Int = displayId

    /**
     * 创建虚拟屏。w/h 建议直接用参考系 1600x720，模板匹配就不用再缩放。
     * @return 创建结果，含 displayId
     */
    fun create(dm: DisplayManager, w: Int, h: Int, dpi: Int, name: String): VirtualScreenInfo {
        destroy()
        if (w <= 0 || h <= 0) {
            return VirtualScreenInfo(-1, 0, 0, 0, false, "尺寸非法 ${w}x$h")
        }
        return try {
            displayManager = dm
            thread = HandlerThread("okgi-vdisplay").also { it.start() }
            handler = Handler(thread!!.looper)

            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            imageReader = reader

            reader.setOnImageAvailableListener({ r ->
                val img = try {
                    r.acquireLatestImage()
                } catch (t: Throwable) {
                    null
                }
                if (img != null) {
                    val old = lastImage
                    lastImage = img
                    runCatching { old?.close() }
                }
            }, handler)

            // PUBLIC=1, OWN_CONTENT_ONLY=16, SUPPORTS_TOUCH=128（后者是隐藏常量，直接写字面值）
            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                128

            val vd = dm.createVirtualDisplay(
                name,
                w,
                h,
                dpi,
                reader.surface,
                flags
            )
            if (vd == null) {
                destroy()
                return VirtualScreenInfo(-1, w, h, dpi, false, "createVirtualDisplay 返回 null")
            }
            virtualDisplay = vd
            width = w
            height = h
            displayId = vd.display.displayId
            VirtualScreenInfo(displayId, w, h, dpi, true, "ok")
        } catch (t: Throwable) {
            val msg = "${t.javaClass.simpleName}: ${t.message}"
            destroy()
            VirtualScreenInfo(-1, w, h, dpi, false, msg)
        }
    }

    /** 是否有可读的新帧 */
    fun hasFrame(): Boolean = lastImage != null

    /**
     * 抓一帧写成 screencap 原始格式到 path。
     * @return 写入字节数，<=0 表示失败
     */
    fun grabTo(path: String, timeoutMs: Long = 1200): Long {
        val reader = imageReader ?: return -1
        var img = lastImage
        if (img == null) {
            // 等一帧
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                img = try {
                    reader.acquireLatestImage()
                } catch (t: Throwable) {
                    null
                }
                if (img != null) break
                Thread.sleep(20)
            }
        }
        if (img == null) return -1
        return try {
            writeImage(img, path)
        } finally {
            // lastImage 由监听器持有并复用；acquireLatestImage 拿到的需自己关
            if (lastImage !== img) runCatching { img.close() }
        }
    }

    private fun writeImage(img: Image, path: String): Long {
        val plane = img.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val imgW = img.width
        val imgH = img.height
        // 行跨距可能大于 width*4（对齐填充），必须按行拷贝
        val packedRow = imgW * pixelStride
        val out = File(path)
        out.parentFile?.mkdirs()
        FileOutputStream(out).use { fos ->
            val header = java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            header.putInt(imgW)
            header.putInt(imgH)
            header.putInt(1) // PixelFormat.TRANSLUCENT/RGBA_8888
            fos.write(header.array())

            val row = ByteArray(packedRow)
            for (y in 0 until imgH) {
                buffer.position(y * rowStride)
                buffer.get(row, 0, minOf(packedRow, buffer.remaining()))
                fos.write(row)
            }
            fos.flush()
        }
        return out.length()
    }

    fun destroy() {
        runCatching { lastImage?.close() }
        lastImage = null
        runCatching { imageReader?.close() }
        imageReader = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
        displayId = -1
        width = 0
        height = 0
    }

    fun surfaceOrNull(): Surface? = imageReader?.surface
}
