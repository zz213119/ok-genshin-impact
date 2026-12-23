package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.core.GiConfig
import com.okgi.gi.core.LogBus
import com.okgi.gi.core.Region
import com.okgi.gi.input.InputDispatcher
import com.okgi.gi.shizuku.ShizukuBridge
import com.okgi.gi.vision.OcrResult
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 任务基类。原则：按钮一律 OCR 找到文字再点，找不到就不点。
 */
abstract class BaseTask(protected val device: DeviceController) {

    open val name: String = javaClass.simpleName

    @Volatile
    var progress: Int = 0
        protected set

    @Volatile
    var statusText: String = ""

    /** 嵌套任务跟随父任务一起取消 */
    var parent: BaseTask? = null

    private val cancelled = AtomicBoolean(false)

    protected val cfg: GiConfig get() = GiConfig.get()

    fun cancel() {
        cancelled.set(true)
    }

    fun isCancelled(): Boolean = cancelled.get() || parent?.isCancelled() == true

    abstract fun run()

    protected fun log(msg: String) = LogBus.i(name, msg)

    protected fun warn(msg: String) = LogBus.w(name, msg)

    protected fun sleep(ms: Long) {
        val deadline = System.currentTimeMillis() + ms
        while (!isCancelled()) {
            val left = deadline - System.currentTimeMillis()
            if (left <= 0) return
            Thread.sleep(minOf(50L, left))
        }
    }

    /** 当前画面里第一个包含任一关键字、且不含排除词的文本 */
    protected fun findText(
        vararg keys: String,
        region: Region = Region.FULL,
        exclude: List<String> = emptyList()
    ): OcrResult? {
        val lines = device.readText(region)
        for (key in keys) {
            val hit = lines.firstOrNull { line ->
                val text = line.text.filterNot { it.isWhitespace() }
                text.contains(key) && exclude.none { text.contains(it) }
            }
            if (hit != null) return hit
        }
        return null
    }

    protected fun waitText(
        vararg keys: String,
        region: Region = Region.FULL,
        exclude: List<String> = emptyList(),
        timeoutMs: Long = 4000
    ): OcrResult? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!isCancelled()) {
            val hit = findText(*keys, region = region, exclude = exclude)
            if (hit != null) return hit
            if (System.currentTimeMillis() >= deadline) break
            sleep(300)
        }
        return null
    }

    protected fun tap(hit: OcrResult) {
        if (isCancelled()) return
        InputDispatcher.tap(hit.centerX().toFloat(), hit.centerY().toFloat(), 45)
        sleep(cfg.clickDelayMs.toLong())
    }

    protected fun tapText(
        vararg keys: String,
        region: Region = Region.FULL,
        exclude: List<String> = emptyList(),
        timeoutMs: Long = 4000
    ): Boolean {
        val hit = waitText(*keys, region = region, exclude = exclude, timeoutMs = timeoutMs) ?: return false
        tap(hit)
        return !isCancelled()
    }

    /**
     * 按屏幕比例点击，仅用于没有文字的固定图标。
     *
     * 坐标基准必须是「当前注入目标」的坐标系：
     *  - 虚拟屏（targetDisplayId > 0）：用虚拟屏帧尺寸，例如 1600x720
     *  - 主屏（targetDisplayId == 0）：用主屏帧尺寸；若拿到的是竖屏尺寸说明
     *    还没同步到横屏，退回物理屏长边/短边
     * 旧实现无条件在 w<=h 时用物理尺寸兜底，虚拟屏 1280x576（也是 w>h）虽然能过，
     * 但一旦物理尺寸被污染成 1600x2800，比例就会算错。
     */
    protected fun tapRatio(rx: Float, ry: Float, holdMs: Long = 45) {
        if (isCancelled()) return
        var w = InputDispatcher.screenWidth
        var h = InputDispatcher.screenHeight
        val onVirtual = InputDispatcher.targetDisplayId > 0
        if (!onVirtual && w <= h) {
            val pw = InputDispatcher.physicalWidth
            val ph = InputDispatcher.physicalHeight
            if (pw > ph) {
                w = pw
                h = ph
            }
        }
        if (w <= 0 || h <= 0) {
            warn("屏幕尺寸未知，跳过点击 ($rx,$ry)")
            return
        }
        log("tapRatio ${"%.3f".format(rx)},${"%.3f".format(ry)} -> ${(w * rx).toInt()},${(h * ry).toInt()}")
        InputDispatcher.tap(w * rx, h * ry, holdMs)
    }

    protected fun update(progress: Int, text: String) {
        this.progress = progress
        this.statusText = text
        log("[$progress] $text")
    }

    protected fun requirePrivileged(): Boolean {
        if (ShizukuBridge.touchService() != null || ShizukuBridge.suAvailable) return true
        warn("需要 Shizuku 或 root 才能注入点击")
        statusText = "缺少 Shizuku / root"
        return false
    }
}
