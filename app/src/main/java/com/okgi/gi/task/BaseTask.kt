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

    /** 按屏幕比例点击，仅用于没有文字的固定图标 */
    protected fun tapRatio(rx: Float, ry: Float, holdMs: Long = 45) {
        if (isCancelled()) return
        // screenWidth/screenHeight 是当前帧尺寸；若还是竖屏说明没同步，用物理横屏尺寸保底
        var w = InputDispatcher.screenWidth
        var h = InputDispatcher.screenHeight
        if (w <= h) {
            val pw = InputDispatcher.physicalWidth
            val ph = InputDispatcher.physicalHeight
            if (pw > ph) {
                w = pw
                h = ph
            }
        }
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
