package com.okgi.gi.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.okgi.gi.core.Frame
import com.okgi.gi.core.LogBus
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Point as CvPoint
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

class Template(val name: String, val mat: Mat, val colorChannels: Int) {

    val width: Int get() = mat.cols()
    val height: Int get() = mat.rows()

    fun release() {
        if (!mat.empty()) mat.release()
    }
}

data class TemplateMatch(val name: String, val score: Double, val x: Int, val y: Int, val w: Int, val h: Int) {
    fun centerX(): Int = x + w / 2
    fun centerY(): Int = y + h / 2
}

object TemplateLibrary {

    private lateinit var appContext: Context
    private val templates = LinkedHashMap<String, Template>()
    private val grayTemplates = LinkedHashMap<String, Template>()
    private val lock = Any()

    @Volatile
    private var loaded = false

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun ensureContext(): Boolean {
        if (::appContext.isInitialized) return true
        return runCatching {
            appContext = com.okgi.gi.App.instance.applicationContext
            true
        }.getOrDefault(false)
    }

    fun isLoaded(): Boolean = loaded

    fun load() {
        if (!ensureContext()) {
            LogBus.e("Template", "上下文未就绪，无法加载模板")
            return
        }
        synchronized(lock) {
            if (loaded) return
            val names = ArrayList<String>()
            runCatching {
                val indexText = appContext.assets.open("templates/index.json").bufferedReader().use { it.readText() }
                val root = JSONObject(indexText).getJSONObject("templates")
                root.keys().forEach { names.add(it) }
            }.onFailure {
                LogBus.e("Template", "index.json 读取失败: ${it.message}")
            }
            for (n in names) {
                runCatching {
                    val bmp = appContext.assets.open("templates/$n.png").use { BitmapFactory.decodeStream(it) }
                        ?: throw IllegalStateException("decode null")
                    val bgr = Mat()
                    val rgba = Mat()
                    Utils.bitmapToMat(bmp, rgba)
                    Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
                    rgba.release()
                    bmp.recycle()
                    templates[n] = Template(n, bgr, bgr.channels())
                    val gray = Mat()
                    Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
                    grayTemplates[n] = Template(n, gray, 1)
                }.onFailure { LogBus.w("Template", "模板 $n 加载失败: ${it.message}") }
            }
            loaded = templates.isNotEmpty()
            LogBus.i("Template", "已加载模板 ${templates.size} 个")
        }
    }

    fun names(): List<String> = templates.keys.toList()

    fun get(name: String, gray: Boolean = false): Template? =
        if (gray) grayTemplates[name] else templates[name]

    /**
     * 多尺度模板匹配：模板按 templateScale 还原到目标 DPI，随后在 ±variance 范围内缩放回退，
     * 返回最高分的匹配框。
     */
    fun match(frame: Frame, name: String, threshold: Double, variance: Double = 0.02, gray: Boolean = false): TemplateMatch? {
        return matchAll(frame, name, threshold, variance, gray).maxByOrNull { it.score }
    }

    fun matchAll(
        frame: Frame,
        name: String,
        threshold: Double,
        variance: Double = 0.02,
        gray: Boolean = false
    ): List<TemplateMatch> {
        val tpl = get(name, gray) ?: return emptyList()
        val source = if (gray) {
            val g = Mat()
            if (frame.mat.channels() == 3) {
                Imgproc.cvtColor(frame.mat, g, Imgproc.COLOR_BGR2GRAY)
            } else {
                frame.mat.clone()
            }
            g
        } else {
            frame.mat
        }
        val results = ArrayList<TemplateMatch>()
        val scales = ArrayList<Double>()
        scales.add(1.0)
        // 控制尺度数量：手机端 matchTemplate 成本高，最多 9 个尺度
        val step = maxOf(variance, 0.04)
        var k = 1
        while (k <= 4) {
            val up = 1.0 + step * k
            val down = 1.0 - step * k
            if (down > 0.35) scales.add(down)
            if (up < 2.0) scales.add(up)
            k++
        }
        try {
            for (scale in scales) {
                val tw = (tpl.width * scale).toInt()
                val th = (tpl.height * scale).toInt()
                if (tw < 8 || th < 8 || tw > source.cols() || th > source.rows()) continue
                val scaled = Mat()
                Imgproc.resize(tpl.mat, scaled, Size(tw.toDouble(), th.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
                val out = Mat()
                Imgproc.matchTemplate(source, scaled, out, Imgproc.TM_CCOEFF_NORMED)
                val mm = Core.minMaxLoc(out)
                if (mm.maxVal >= threshold) {
                    results.add(
                        TemplateMatch(
                            name,
                            mm.maxVal,
                            mm.maxLoc.x.toInt(),
                            mm.maxLoc.y.toInt(),
                            tw,
                            th
                        )
                    )
                }
                out.release()
                scaled.release()
            }
        } finally {
            if (gray && frame.mat.channels() == 3) source.release()
        }
        return results.sortedByDescending { it.score }
    }

    fun has(frame: Frame, name: String, threshold: Double, gray: Boolean = false): Boolean =
        match(frame, name, threshold, 0.02, gray) != null

    fun waitFor(
        frameProvider: () -> Frame?,
        name: String,
        threshold: Double,
        timeoutMs: Long,
        intervalMs: Long = 200
    ): TemplateMatch? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val f = frameProvider() ?: run {
                Thread.sleep(intervalMs)
                null
            }
            if (f != null) {
                val r = match(f, name, threshold)
                f.release()
                if (r != null) return r
            }
            Thread.sleep(intervalMs)
        }
        return null
    }

    fun releaseAll() {
        synchronized(lock) {
            templates.values.forEach { it.release() }
            grayTemplates.values.forEach { it.release() }
            templates.clear()
            grayTemplates.clear()
            loaded = false
        }
    }
}