package com.okgi.gi.vision

import android.content.Context
import android.graphics.BitmapFactory
import com.okgi.gi.core.Frame
import com.okgi.gi.core.LogBus
import org.json.JSONObject
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

class Template(val name: String, val mat: Mat, val colorChannels: Int) {
    val width: Int get() = mat.cols()
    val height: Int get() = mat.rows()
    fun release() {
        if (!mat.empty()) mat.release()
    }
}

data class TemplateMatch(
    val name: String,
    val score: Double,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int,
    val frameWidth: Int = 0,
    val frameHeight: Int = 0
) {
    fun centerX(): Int = x + w / 2
    fun centerY(): Int = y + h / 2

    /** 把匹配框换算回原始帧坐标 */
    fun realX(): Int = if (frameWidth > 0) (x.toLong() * frameWidth / REF_W).toInt() else centerX()
    fun realY(): Int = if (frameHeight > 0) (y.toLong() * frameHeight / REF_H).toInt() else centerY()
    fun realCenterX(): Int =
        if (frameWidth > 0) ((x + w / 2).toLong() * frameWidth / REF_W).toInt() else centerX()

    fun realCenterY(): Int =
        if (frameHeight > 0) ((y + h / 2).toLong() * frameHeight / REF_H).toInt() else centerY()

    companion object {
        const val REF_W = 1600
        const val REF_H = 720
    }
}

/**
 * 模板库。
 *
 * 所有模板统一裁自 1600x720 参考系，索引里带 reference 字段。
 * 匹配前把真实帧缩放到参考系，匹配后再把坐标按比例还原，
 * 因此同一套模板可跨分辨率使用（1260x2800 / 1080x2400 / 平板等）。
 */
object TemplateLibrary {

    private var appContext: Context? = null
    private val templates = LinkedHashMap<String, Template>()
    private val grayTemplates = LinkedHashMap<String, Template>()
    private val thresholds = HashMap<String, Double>()
    private val lock = Any()

    @Volatile
    private var loaded = false

    @Volatile
    var refWidth: Int = TemplateMatch.REF_W
        private set

    @Volatile
    var refHeight: Int = TemplateMatch.REF_H
        private set

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun ctx(): Context? {
        appContext?.let { return it }
        val c = runCatching { com.okgi.gi.App.instance.applicationContext }.getOrNull()
        if (c != null) appContext = c
        return c
    }

    fun isLoaded(): Boolean = loaded

    fun load() {
        val c = ctx()
        if (c == null) {
            LogBus.e("Template", "上下文未就绪，无法加载模板")
            return
        }
        synchronized(lock) {
            if (loaded) return
            var indexText: String? = null
            runCatching {
                indexText = c.assets.open("templates/index.json").bufferedReader().use { it.readText() }
            }.onFailure { LogBus.e("Template", "index.json 读取失败: ${it.message}") }
            val text = indexText ?: return

            val root = runCatching { JSONObject(text) }.getOrNull() ?: run {
                LogBus.e("Template", "index.json 解析失败")
                return
            }
            runCatching {
                val ref = root.optJSONObject("reference")
                if (ref != null) {
                    refWidth = ref.optInt("width", TemplateMatch.REF_W)
                    refHeight = ref.optInt("height", TemplateMatch.REF_H)
                }
            }

            val entries = root.optJSONObject("templates") ?: run {
                LogBus.e("Template", "index.json 缺少 templates")
                return
            }
            val names = ArrayList<String>()
            entries.keys().forEach { names.add(it) }

            for (n in names) {
                runCatching {
                    val meta = entries.optJSONObject(n)
                    val file = meta?.optString("file", "$n.png") ?: "$n.png"
                    val bmp = c.assets.open("templates/$file").use { BitmapFactory.decodeStream(it) }
                        ?: throw IllegalStateException("decode null")
                    val rgba = Mat()
                    Utils.bitmapToMat(bmp, rgba)
                    val bgr = Mat()
                    Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
                    rgba.release()
                    bmp.recycle()
                    templates[n] = Template(n, bgr, bgr.channels())
                    val gray = Mat()
                    Imgproc.cvtColor(bgr, gray, Imgproc.COLOR_BGR2GRAY)
                    grayTemplates[n] = Template(n, gray, 1)
                    val th = meta?.optDouble("threshold", 0.80) ?: 0.80
                    thresholds[n] = if (th.isNaN()) 0.80 else th
                }.onFailure { LogBus.w("Template", "模板 $n 加载失败: ${it.message}") }
            }
            loaded = templates.isNotEmpty()
            LogBus.i("Template", "已加载模板 ${templates.size} 个，参考系 ${refWidth}x$refHeight")
        }
    }

    fun names(): List<String> = templates.keys.toList()

    /** 该模板经交叉验证得出的推荐阈值 */
    fun thresholdOf(name: String, fallback: Double = 0.80): Double = thresholds[name] ?: fallback

    fun get(name: String, gray: Boolean = false): Template? =
        if (gray) grayTemplates[name] else templates[name]

    /** 把帧缩放到参考系，返回新 Mat（调用方负责 release） */
    private fun normalize(src: Mat): Mat {
        if (src.cols() == refWidth && src.rows() == refHeight) return src.clone()
        val out = Mat()
        Imgproc.resize(
            src, out, Size(refWidth.toDouble(), refHeight.toDouble()),
            0.0, 0.0, Imgproc.INTER_AREA
        )
        return out
    }

    fun match(
        frame: Frame,
        name: String,
        threshold: Double = -1.0,
        variance: Double = 0.0,
        gray: Boolean = false
    ): TemplateMatch? = matchAll(frame, name, threshold, variance, gray).maxByOrNull { it.score }

    fun matchAll(
        frame: Frame,
        name: String,
        threshold: Double = -1.0,
        variance: Double = 0.0,
        gray: Boolean = false
    ): List<TemplateMatch> {
        val tpl = get(name, gray) ?: return emptyList()
        val th = if (threshold < 0) thresholdOf(name) else threshold
        val fw = frame.mat.cols()
        val fh = frame.mat.rows()

        val base = normalize(frame.mat)
        val source: Mat
        if (gray) {
            source = Mat()
            if (base.channels() == 3) {
                Imgproc.cvtColor(base, source, Imgproc.COLOR_BGR2GRAY)
            } else {
                base.copyTo(source)
            }
            if (base !== frame.mat) base.release()
        } else {
            source = base
        }

        val results = ArrayList<TemplateMatch>()
        val scales = ArrayList<Double>()
        scales.add(1.0)
        if (variance > 0.0) {
            val step = maxOf(variance, 0.04)
            var k = 1
            while (k <= 2) {
                val up = 1.0 + step * k
                val down = 1.0 - step * k
                if (down > 0.5) scales.add(down)
                if (up < 1.6) scales.add(up)
                k++
            }
        }

        try {
            for (scale in scales) {
                val tw = (tpl.width * scale).toInt()
                val thh = (tpl.height * scale).toInt()
                if (tw < 8 || thh < 8 || tw > source.cols() || thh > source.rows()) continue
                val scaled = Mat()
                Imgproc.resize(
                    tpl.mat, scaled, Size(tw.toDouble(), thh.toDouble()),
                    0.0, 0.0, Imgproc.INTER_AREA
                )
                val res = Mat()
                Imgproc.matchTemplate(source, scaled, res, Imgproc.TM_CCOEFF_NORMED)
                val mm = Core.minMaxLoc(res)
                if (mm.maxVal >= th) {
                    results.add(
                        TemplateMatch(
                            name, mm.maxVal,
                            mm.maxLoc.x.toInt(), mm.maxLoc.y.toInt(),
                            tw, thh, fw, fh
                        )
                    )
                }
                res.release()
                scaled.release()
            }
        } finally {
            if (source !== base || gray) {
                if (!source.empty()) source.release()
            }
            if (base !== frame.mat && !base.empty()) base.release()
        }
        return results.sortedByDescending { it.score }
    }

    fun has(frame: Frame, name: String, threshold: Double = -1.0, gray: Boolean = false): Boolean =
        match(frame, name, threshold, 0.0, gray) != null

    /** 在 [names] 中找出第一个命中的模板 */
    fun firstHit(frame: Frame, names: List<String>, gray: Boolean = false): TemplateMatch? {
        for (n in names) {
            val m = match(frame, n, -1.0, 0.0, gray)
            if (m != null) return m
        }
        return null
    }

    fun waitFor(
        frameProvider: () -> Frame?,
        name: String,
        threshold: Double = -1.0,
        timeoutMs: Long,
        intervalMs: Long = 200
    ): TemplateMatch? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val f = frameProvider()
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
            thresholds.clear()
            loaded = false
        }
    }
}