package com.okgi.gi.core

import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import com.okgi.gi.capture.ProjectionCapture
import com.okgi.gi.input.InputDispatcher
import com.okgi.gi.shizuku.ShizukuBridge
import com.okgi.gi.vision.TemplateLibrary
import com.okgi.gi.vision.OcrEngine
import com.okgi.gi.vision.OcrResult
import com.okgi.gi.vision.YoloDetector
import org.opencv.core.Rect
import org.opencv.imgcodecs.Imgcodecs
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

    /**
     * 同步当前帧尺寸到注入坐标系。
     *
     * 关键：这里只改 screenWidth/screenHeight（注入目标坐标系），
     * 绝不再去改 physicalWidth/physicalHeight。旧实现在这里做 maxOf()，
     * 虚拟屏 1600x720 一帧就把物理尺寸污染成 1600x2800（短边被拉到 1600），
     * 之后 tapRatio 的比例换算全部错乱，点击落到屏幕外。
     */
    private fun syncSize(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w == lastFrameWidth && h == lastFrameHeight) return
        lastFrameWidth = w
        lastFrameHeight = h
        InputDispatcher.screenWidth = w
        InputDispatcher.screenHeight = h
        LogBus.i(
            "Device",
            "frame size synced -> ${w}x$h targetDisplay=${InputDispatcher.targetDisplayId} " +
                "physical=${InputDispatcher.physicalWidth}x${InputDispatcher.physicalHeight}"
        )
    }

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
        // 用 wm size 的物理尺寸校正：getScreenSize 给的是当前窗口尺寸，横竖屏切换后会不对
        runCatching {
            val out = ShizukuBridge.shell("wm size")
            val m = Regex("(\\d+)x(\\d+)").find(out.substringAfter("Override", out))
                ?: Regex("(\\d+)x(\\d+)").find(out)
            if (m != null) {
                val a = m.groupValues[1].toInt()
                val b = m.groupValues[2].toInt()
                if (a > 0 && b > 0) {
                    // physicalWidth/Height 语义是「物理屏长边/短边」，与旋转无关
                    InputDispatcher.physicalWidth = maxOf(a, b)
                    InputDispatcher.physicalHeight = minOf(a, b)
                    if (InputDispatcher.screenWidth <= 0 || InputDispatcher.screenHeight <= 0) {
                        InputDispatcher.screenWidth = maxOf(a, b)
                        InputDispatcher.screenHeight = minOf(a, b)
                    }
                }
            }
        }
        LogBus.i("Device", "privileged backend=$backend screen=${InputDispatcher.screenWidth}x${InputDispatcher.screenHeight}")
        return true
    }

    private fun privilegedCapture(): Frame? = runCatching {
        val svc = ShizukuBridge.touchService()
        val bytes = when {
            svc != null -> svc.capture()?.let { fd ->
                ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
            }
            backend == Backend.ROOT_SHELL -> {
                val proc = ProcessBuilder("su", "-c", "screencap").start()
                val data = proc.inputStream.use { it.readBytes() }
                proc.waitFor()
                data
            }
            else -> null
        }
        bytes?.let { RawScreencap.decode(it) }
    }.onFailure { LogBus.w("Device", "截图失败: ${it.message}") }.getOrNull()

    fun grabFrame(): Frame? {
        // 优先虚拟屏：分辨率固定为参考系，且不受主屏前台影响
        val vs = VirtualScreen.grabRawBytes()
        if (vs != null) {
            val f = RawScreencap.decode(vs)
            if (f != null) {
                syncSize(f.width, f.height)
                return f
            }
            LogBus.w("Device", "虚拟屏帧解码失败，回退主屏")
        }
        var frame = privilegedCapture()
        if (frame == null) {
            if (projection.isReady()) frame = projection.grabFrame()
            if (frame == null) LogBus.w("Device", "抓帧失败：虚拟屏/privileged/projection 都为空")
        }
        if (frame != null) syncSize(frame.width, frame.height)
        return frame
    }

    fun grabToFile(path: String): Boolean {
        val frame = grabFrame() ?: return false
        val ok = Imgcodecs.imwrite(path, frame.mat)
        frame.release()
        return ok
    }

    /** OCR 读屏；region 为相对屏幕的比例区域 */
    fun readText(region: Region = Region.FULL): List<OcrResult> {
        val frame = grabFrame() ?: return emptyList()
        return try {
            if (region == Region.FULL) {
                ocr.recognize(frame)
            } else {
                val x = (frame.width * region.left).toInt().coerceIn(0, frame.width - 1)
                val y = (frame.height * region.top).toInt().coerceIn(0, frame.height - 1)
                val w = (frame.width * (region.right - region.left)).toInt().coerceIn(1, frame.width - x)
                val h = (frame.height * (region.bottom - region.top)).toInt().coerceIn(1, frame.height - y)
                ocr.recognizeRegion(frame, Rect(x, y, w, h))
            }
        } finally {
            frame.release()
        }
    }

    private val gamePackages: List<String>
        get() = listOf(GiConfig.get().gamePackage, "com.miHoYo.Yuanshen", "com.miHoYo.ys").distinct()

    /** 当前配置的游戏包名列表（供 UI 层把游戏移入虚拟屏使用） */
    fun gamePackageList(): List<String> = gamePackages

    /** 把游戏切到前台 */
    fun launchGame(): Boolean {
        for (pkg in gamePackages) {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: continue
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return runCatching { context.startActivity(intent) }.isSuccess
        }
        LogBus.w("Device", "没找到已安装的游戏")
        return false
    }

    /** 建立虚拟屏，并把游戏启动到该 display。返回是否成功 */
    fun setupVirtualScreen(
        width: Int = VirtualScreen.DEFAULT_WIDTH,
        height: Int = VirtualScreen.DEFAULT_HEIGHT,
        dpi: Int = VirtualScreen.DEFAULT_DPI
    ): Boolean {
        val info = VirtualScreen.create(width, height, dpi)
        if (!info.ok) {
            LogBus.w("Device", "虚拟屏建立失败: ${info.message}")
            return false
        }
        val moved = VirtualScreen.launchGameToVirtual(gamePackages)
        if (!moved) LogBus.w("Device", "虚拟屏已建但游戏未能移入，将截到空屏")
        return moved
    }

    /** 读不到焦点窗口时按“在前台”处理 */
    fun gameInForeground(): Boolean {
        // 虚拟屏模式下游戏不在主屏前台，只要虚拟屏里抓到帧就算在运行
        if (VirtualScreen.isReady()) return true
        // vivo 上 mCurrentFocus 常为 null，优先用 topResumedActivity 判断
        val out = ShizukuBridge.shell("dumpsys activity activities | grep topResumedActivity")
        val line = out.lines().firstOrNull { it.contains("topResumedActivity") }
        if (line != null) {
            return gamePackages.any { line.contains(it) }
        }
        val focus = ShizukuBridge.shell("dumpsys window | grep mCurrentFocus")
        if (focus.isBlank()) return true
        return gamePackages.any { focus.contains(it) }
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