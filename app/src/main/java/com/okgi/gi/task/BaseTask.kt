package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.core.Frame
import com.okgi.gi.core.GiConfig
import com.okgi.gi.core.LogBus
import com.okgi.gi.input.InputDispatcher
import com.okgi.gi.vision.TemplateAlias
import com.okgi.gi.vision.TemplateLibrary
import com.okgi.gi.vision.TemplateMatch
import java.util.concurrent.atomic.AtomicBoolean

abstract class BaseTask(protected val device: DeviceController) {

    open val name: String = javaClass.simpleName
    open val steps: Int = 0

    @Volatile
    var progress: Int = 0
        protected set

    @Volatile
    var statusText: String = ""

    private val cancelled = AtomicBoolean(false)

    protected val cfg: GiConfig get() = GiConfig.get()
    protected val threshold: Double get() = cfg.templateThreshold
    protected val clickDelay: Long get() = cfg.clickDelayMs.toLong()

    fun cancel() {
        cancelled.set(true)
    }

    fun isCancelled(): Boolean = cancelled.get()

    abstract fun run()

    protected fun log(msg: String) = LogBus.i(name, msg)

    protected fun warn(msg: String) = LogBus.w(name, msg)

    protected fun sleep(ms: Long) {
        val deadline = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < deadline) {
            if (cancelled.get()) return
            Thread.sleep(minOf(50L, deadline - System.currentTimeMillis()).coerceAtLeast(1))
        }
    }

    protected fun frame(): Frame? {
        var f: Frame? = null
        repeat(3) {
            f = device.grabFrame()
            if (f != null) return f!!
            Thread.sleep(120)
        }
        return f
    }

    /** 把旧模板名解析到当前模板集；无对应物时返回 null（调用方跳过）。 */
    protected fun resolveName(template: String): String? = TemplateAlias.resolve(template)

    protected fun find(frame: Frame, template: String, th: Double = -1.0): TemplateMatch? {
        val real = resolveName(template) ?: return null
        return TemplateLibrary.match(frame, real, th)
    }

    /** 点击匹配框中心。match 内部带帧尺寸，会自动换算回真实分辨率。 */
    protected fun click(match: TemplateMatch): Boolean {
        return InputDispatcher.tap(match.realCenterX().toFloat(), match.realCenterY().toFloat(), 45)
    }

    protected fun clickTemplate(template: String, timeoutMs: Long = 2000, th: Double = -1.0): Boolean {
        if (!TemplateAlias.has(template)) return false
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cancelled.get()) return false
            val f = device.grabFrame() ?: continue
            val m = find(f, template, th)
            f.release()
            if (m != null) {
                click(m)
                sleep(clickDelay)
                return true
            }
            Thread.sleep(150)
        }
        return false
    }

    protected fun exists(template: String, th: Double = -1.0): Boolean {
        if (!TemplateAlias.has(template)) return false
        val f = device.grabFrame() ?: return false
        val r = find(f, template, th)
        f.release()
        return r != null
    }

    protected fun waitGone(template: String, timeoutMs: Long, th: Double = -1.0): Boolean {
        if (!TemplateAlias.has(template)) return true
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (cancelled.get()) return false
            if (!exists(template, th)) return true
            sleep(200)
        }
        return false
    }

    protected fun update(progress: Int, text: String) {
        this.progress = progress
        this.statusText = text
        log("[$progress] $text")
    }

    protected fun requirePrivileged(): Boolean {
        if (com.okgi.gi.shizuku.ShizukuBridge.touchService() != null) return true
        if (com.okgi.gi.shizuku.ShizukuBridge.suAvailable) return true
        warn("需要 Shizuku 或 root 才能注入点击")
        return false
    }
}