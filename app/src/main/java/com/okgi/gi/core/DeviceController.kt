package com.okgi.gi.core

import android.content.Context
import com.okgi.gi.capture.ProjectionCapture
import com.okgi.gi.input.InputDispatcher
import com.okgi.gi.shizuku.ShizukuBridge
import com.okgi.gi.vision.TemplateLibrary
import com.okgi.gi.vision.OcrEngine
import com.okgi.gi.vision.YoloDetector
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 采集 + 输入 + 识别的聚合层，对应 ok-script 的 OK/Task 组合。
 */
class DeviceController(private val context: Context) {

    val projection = ProjectionCapture(context)
    private val yolo = YoloDetector(context)
    val ocr = OcrEngine(context)

    @Volatile
    var backend = Backend.NONE
        private set

    enum class Backend { NONE, PROJECTION, SHIZUKU_SHELL, ROOT_SHELL }

    private val started = AtomicBoolean(false)
    @Volatile
    private var lastFrameWidth: Int = 0
    @Volatile
    private var lastFrameHeight: Int = 0

    val screenWidth: Int
        get() = lastFrameWidth.takeIf { it > 0 }
            ?: projection.screenWidth.takeIf { it > 0 }
            ?: InputDispatcher.screenWidth

    val screenHeight: Int
        get() = lastFrameHeight.takeIf { it > 0 }
            ?: projection.screenHeight.takeIf { it > 0 }
            ?: InputDispatcher.screenHeight

    private fun syncSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w == lastFrameWidth && h == lastFrameHeight) return
        lastFrameWidth = w
        lastFrameHeight = h
        InputDispatcher.screenWidth = w
        InputDispatcher.screenHeight = h
        LogBus.i("Device", "frame size synced -> ${w}x${h}")
    }

    private val cacheDir: File by lazy { File(context.cacheDir, "frames").also { it.mkdirs() } }

    fun prepareTemplates() {
        TemplateLibrary.load()
    }

    fun prepareYolo(): Boolean = yolo.load()

    fun prepareOcr(): Boolean = ocr.load()

    fun ocrReady(): Boolean = ocr.isReady

    fun yoloReady(): Boolean = yolo.isReady

    fun attachProjection() {
        backend = if (projection.isReady()) Backend.PROJECTION else backend
    }

    fun useProjection(): Boolean {
        if (!projection.isReady()) return false
        backend = Backend.PROJECTION
        InputDispatcher.screenWidth = projection.screenWidth
        InputDispatcher.screenHeight = projection.screenHeight
        return true
    }

    fun usePrivilegedShell(): Boolean {
        val mode = ShizukuBridge.connect()
        if (mode == ShizukuBridge.Mode.NONE) return false
        backend = if (mode == ShizukuBridge.Mode.ROOT) Backend.ROOT_SHELL else Backend.SHIZUKU_SHELL
        val svc = ShizukuBridge.touchService()
        if (svc != null) {
            runCatching {
                val size = svc.getScreenSize()
                if (size.width > 0 && size.height > 0) {
                    InputDispatcher.screenWidth = size.width
                    InputDispatcher.screenHeight = size.height
                }
            }
        }
        if (InputDispatcher.screenWidth <= 0) {
            val out = ShizukuBridge.shell("wm size")
            val m = Regex("(\\d+)x(\\d+)").find(out)
            if (m != null) {
                InputDispatcher.screenWidth = m.groupValues[1].toInt()
                InputDispatcher.screenHeight = m.groupValues[2].toInt()
            }
        }
        LogBus.i("Device", "privileged backend=$backend screen=${InputDispatcher.screenWidth}x${InputDispatcher.screenHeight}")
        return true
    }

    fun grabFrame(): Frame? {
        val svc = ShizukuBridge.touchService()
        if ((backend == Backend.SHIZUKU_SHELL || backend == Backend.ROOT_SHELL) && svc != null) {
            val f = File(cacheDir, "cap.png")
            if (f.exists()) f.delete()
            val ok = runCatching { svc.captureFrame(f.absolutePath) }.getOrDefault(false)
            if (ok && f.exists() && f.length() > 1024) {
                val bmp = android.graphics.BitmapFactory.decodeFile(f.absolutePath)
                if (bmp != null) {
                    syncSize(bmp.width, bmp.height)
                    val frame = Frame.fromBitmap(bmp)
                    bmp.recycle()
                    return frame
                }
            }
        }
        if (projection.isReady()) {
            val pf = projection.grabFrame()
            if (pf != null) syncSize(pf.width, pf.height)
            return pf
        }
        return null
    }

    fun grabToFile(path: String): Boolean {
        val svc = ShizukuBridge.touchService()
        if ((backend == Backend.SHIZUKU_SHELL || backend == Backend.ROOT_SHELL) && svc != null) {
            val ok = runCatching { svc.captureFrame(path) }.getOrDefault(false)
            if (ok && File(path).length() > 1024) return true
        }
        if (projection.isReady()) return projection.grabToFile(path)
        return false
    }

    fun detectTree(frame: Frame) = if (yolo.isReady) yolo.detect(frame) else emptyList()

    fun recognize(frame: Frame) = ocr.recognize(frame)

    fun shutdown() {
        projection.stop()
        yolo.close()
        ocr.close()
        started.set(false)
    }
}