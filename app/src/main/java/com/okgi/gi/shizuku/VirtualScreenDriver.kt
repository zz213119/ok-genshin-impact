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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 运行在 Shizuku 用户服务进程（uid 0）内的虚拟屏 + 抓帧器。
 *
 * 渲染模型（与 VirtualClicker 一致）：
 *  - 始终持有一个常驻 ImageReader 作为「抓帧缓冲」（sink），永不销毁。
 *  - 默认渲染目标 = 常驻 sink，此时画面被丢弃，只有抓帧能拿到。
 *  - 若调用方传入预览 Surface（预览窗里 SurfaceView 的 Surface），渲染目标直接
 *    切到它，SurfaceFlinger 直接合成到那个 SurfaceView 上 —— 零拷贝、实时预览。
 *  - 抓帧时临时把渲染目标切到 sink，读到一帧后立刻切回预览 Surface。
 *
 * 输出格式与 screencap 一致：4 字节宽 + 4 字节高 + 4 字节 format + RGBA 像素，
 * 应用侧 RawScreencap.decode 可直接复用。
 */
class VirtualScreenDriver {

    private var virtualDisplay: VirtualDisplay? = null
    private var sink: ImageReader? = null

    /**
     * 第二个抓帧缓冲。
     *
     * 为什么需要两个：VirtualDisplay.setSurface() 挂上同一个 Surface 时，
     * SurfaceFlinger 不认为"消费者换了"，不会立刻产出新帧，
     * 于是 acquireLatestImage() 返回 null —— 表现就是 captureVirtual 无可用帧。
     * 抓帧时在两个 reader 间交替挂载，每次都是"换了一个有效 Surface"，
     * 系统才会重新渲染一帧。
     */
    private var sinkAlt: ImageReader? = null

    /** 下次抓帧用备用 reader（交替） */
    private var useAlt = false

    /** 已抓到过帧，说明渲染链路是通的 */
    @Volatile
    private var everCaptured = false
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val captureLock = Any()

    @Volatile
    private var previewSurface: Surface? = null

    @Volatile
    private var width: Int = 0

    @Volatile
    private var height: Int = 0

    @Volatile
    private var displayId: Int = -1

    fun isReady(): Boolean = virtualDisplay != null && sink != null

    fun currentDisplayId(): Int = displayId

    fun hasPreview(): Boolean = previewSurface?.isValid == true

    fun currentWidth(): Int = width

    fun currentHeight(): Int = height

    /**
     * 建屏。
     * @param target 预览 Surface；为 null 时渲染到内部 sink（纯后台）
     */
    fun create(
        dm: DisplayManager,
        w: Int,
        h: Int,
        dpi: Int,
        name: String,
        target: Surface? = null
    ): VirtualScreenInfo {
        destroy()
        if (w <= 0 || h <= 0) {
            return VirtualScreenInfo(-1, 0, 0, 0, false, "尺寸非法 ${w}x$h")
        }
        return try {
            val t = HandlerThread("okgi-vdisplay").also { it.start() }
            thread = t
            val hd = Handler(t.looper)
            handler = hd

            val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            sink = reader
            // 备用缓冲，抓帧时交替使用（见 sinkAlt 注释）
            sinkAlt = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)

            // 隐藏常量直接用字面值（编译期不可见）：
            //   1<<6  SUPPORTS_TOUCH            触摸屏类型
            //   1<<8  DESTROY_CONTENT_ON_REMOVAL 移除时销毁内容
            //   1<<10 TRUSTED                   允许 display 承载 Activity Task（关键！缺了就 canHostTasks=false）
            //   1<<11 OWN_DISPLAY_GROUP         独立 display group
            //   1<<12 ALWAYS_UNLOCKED           不跟随锁屏
            //   1<<13 TOUCH_FEEDBACK_DISABLED   关掉触摸反馈圈
            //   1<<14 OWN_FOCUS                 自带焦点（14+）
            //   1<<15 DEVICE_DISPLAY_GROUP      与物理屏同组（14+）
            //   1<<16 STEAL_TOP_FOCUS_DISABLED  不抢主屏焦点（14+）
            var flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                (1 shl 6) or
                (1 shl 8) or
                (1 shl 10) or
                (1 shl 11) or
                (1 shl 12) or
                (1 shl 13)
            if (android.os.Build.VERSION.SDK_INT >= 34) {
                flags = flags or (1 shl 14) or (1 shl 15) or (1 shl 16)
            }
            android.util.Log.i("OKGI/VScreen", "createVirtualDisplay flags=0x${flags.toString(16)}")

            val validTarget = target?.takeIf { it.isValid }
            val vd = dm.createVirtualDisplay(
                name,
                w,
                h,
                dpi,
                validTarget ?: reader.surface,
                flags
            )
            if (vd == null) {
                destroyInternal()
                return VirtualScreenInfo(-1, w, h, dpi, false, "createVirtualDisplay 返回 null")
            }
            virtualDisplay = vd
            previewSurface = validTarget
            width = w
            height = h
            displayId = vd.display.displayId
            VirtualScreenInfo(
                displayId, w, h, dpi, true,
                if (validTarget != null) "ok-preview" else "ok-headless"
            )
        } catch (t: Throwable) {
            val msg = "${t.javaClass.simpleName}: ${t.message}"
            destroyInternal()
            VirtualScreenInfo(-1, w, h, dpi, false, msg)
        }
    }

    /**
     * 切换渲染目标。surface 为 null 表示切回内部 sink。
     */
    fun setRenderTarget(surface: Surface?): Boolean {
        val vd = virtualDisplay ?: return false
        val reader = sink ?: return false
        if (surface != null && !surface.isValid) return false
        return runCatching {
            synchronized(captureLock) {
                // 同一个 Surface 重复挂载会让画面闪黑，先比较再决定
                val cur = previewSurface
                if (surface != null && cur === surface && surface.isValid) {
                    return@synchronized true
                }
                vd.setSurface(surface ?: reader.surface)
                previewSurface = surface
            }
            true
        }.getOrDefault(false)
    }

    /**
     * 抓一帧，写成 screencap 原始格式到 path。
     *
     * 有预览 Surface 时：把渲染目标切到「本次选中的 reader」读一帧，读完切回预览。
     * 每次换另一个 reader，保证挂上的是不同 Surface，系统才会重新渲染。
     */
    fun grabTo(path: String, timeoutMs: Long = 700): Long {
        val vd = virtualDisplay ?: return -1
        val r1 = sink ?: return -1
        val r2 = sinkAlt
        val hd = handler ?: return -1

        synchronized(captureLock) {
            val preview = previewSurface?.takeIf { it.isValid }
            var switched = false
            try {
                // 交替选择 reader
                var cap: ImageReader = if (useAlt && r2 != null) r2 else r1
                useAlt = !useAlt

                drain(cap)
                if (preview != null) {
                    vd.setSurface(cap.surface)
                    switched = true
                }

                var image: Image? = null
                var attempt = 0
                while (image == null && attempt < 4) {
                    attempt++
                    if (attempt > 1 && r2 != null) {
                        // 换另一个 reader 再踢一次
                        runCatching { cap.setOnImageAvailableListener(null, null) }
                        cap = if (cap === r1) r2 else r1
                        drain(cap)
                        runCatching { vd.setSurface(cap.surface) }
                    }

                    val latch = CountDownLatch(1)
                    runCatching {
                        cap.setOnImageAvailableListener({ latch.countDown() }, hd)
                    }
                    runCatching { latch.await(timeoutMs, TimeUnit.MILLISECONDS) }

                    var cand: Image? = null
                    runCatching { cand = cap.acquireLatestImage() }
                    val img = cand
                    if (img == null) {
                        runCatching { Thread.sleep(50) }
                        continue
                    }
                    // 切 Surface 后首帧常见全黑，丢弃重试；最后一轮不再挑
                    if (attempt < 4 && isBlank(img)) {
                        runCatching { img.close() }
                        continue
                    }
                    image = img
                }

                if (image == null) {
                    if (!everCaptured) {
                        android.util.Log.w("OKGI/Capture", "抓帧失败：4 次尝试均无帧")
                    }
                    return -1
                }
                everCaptured = true
                return try {
                    writeImage(image, path)
                } finally {
                    runCatching { image.close() }
                }
            } catch (t: Throwable) {
                android.util.Log.w("OKGI/Capture", "抓帧异常: ${t.javaClass.simpleName} ${t.message}")
                return -1
            } finally {
                if (switched && preview != null && preview.isValid) {
                    runCatching { vd.setSurface(preview) }
                }
            }
        }
    }

    /** 清空 sink 里堆积的旧帧 */
    private fun drain(r: ImageReader) {
        var guard = 0
        while (guard++ < 8) {
            val old = try {
                r.acquireLatestImage()
            } catch (t: Throwable) {
                null
            } ?: break
            runCatching { old.close() }
        }
    }

    /** 抽样判断是否全黑 */
    private fun isBlank(img: Image): Boolean = try {
        val plane = img.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val w = img.width
        val h = img.height
        if (w <= 0 || h <= 0) {
            true
        } else {
            val step = maxOf(1, h / 16)
            var sum = 0L
            var count = 0
            var y = step
            while (y < h) {
                val off = y * rowStride + (w / 2) * pixelStride
                if (off >= 0 && off + 2 < buf.limit()) {
                    sum += (buf.get(off).toInt() and 0xFF) +
                        (buf.get(off + 1).toInt() and 0xFF) +
                        (buf.get(off + 2).toInt() and 0xFF)
                    count++
                }
                y += step
            }
            count == 0 || sum / (count * 3) < 3
        }
    } catch (t: Throwable) {
        false
    }

    private fun writeImage(img: Image, path: String): Long {
        val plane = img.planes[0]
        val buffer = plane.buffer
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride
        val imgW = img.width
        val imgH = img.height
        val packedRow = imgW * pixelStride

        val out = File(path)
        out.parentFile?.mkdirs()
        val row = ByteArray(packedRow)

        FileOutputStream(out).use { fos ->
            val header = java.nio.ByteBuffer.allocate(12).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            header.putInt(imgW)
            header.putInt(imgH)
            header.putInt(1)
            fos.write(header.array())

            for (y in 0 until imgH) {
                val base = y * rowStride
                if (base >= buffer.limit()) break
                buffer.position(base)
                val n = minOf(packedRow, buffer.remaining())
                buffer.get(row, 0, n)
                if (n < packedRow) java.util.Arrays.fill(row, n, packedRow, 0.toByte())
                fos.write(row)
            }
            fos.flush()
        }
        return out.length()
    }

    fun destroy() {
        synchronized(captureLock) {
            destroyInternal()
        }
    }

    private fun destroyInternal() {
        previewSurface = null
        runCatching { sink?.close() }
        sink = null
        runCatching { sinkAlt?.close() }
        sinkAlt = null
        useAlt = false
        everCaptured = false
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { thread?.quitSafely() }
        thread = null
        handler = null
        displayId = -1
        width = 0
        height = 0
    }
}
