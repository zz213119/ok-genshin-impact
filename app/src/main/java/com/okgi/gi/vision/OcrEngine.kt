package com.okgi.gi.vision

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.okgi.gi.core.Frame
import com.okgi.gi.core.LogBus
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point as CvPoint
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.nio.FloatBuffer

/** OCR 识别结果：文本 + 原图坐标框 */
data class OcrResult(
    val text: String,
    val score: Float,
    val x: Int,
    val y: Int,
    val w: Int,
    val h: Int
) {
    fun centerX(): Int = x + w / 2
    fun centerY(): Int = y + h / 2
    fun contains(t: String): Boolean = text.contains(t, ignoreCase = true)
}

/**
 * PP-OCRv5 mobile 中文识别，纯 onnxruntime 实现，与 YOLO 共用同一运行时。
 *
 * 管线：
 *  1. DB 检测：resize 到 32 倍数 → 归一化 → det.onnx → 概率图 → 二值化 → 轮廓 → 最小外接矩形 → unclip
 *  2. 逐框裁切：高度归一到 48，宽度等比（上限 640）
 *  3. CTC 识别：rec.onnx → argmax → 去重去 blank → 查字典
 *
 * 字典 18383 字，输出通道 18385 = [blank] + dict + [space]，标准 PaddleOCR 布局。
 */
class OcrEngine(private val context: Context) {

    companion object {
        private const val DET_MODEL = "ocr/det.onnx"
        private const val REC_MODEL = "ocr/rec.onnx"
        private const val DICT_FILE = "ocr/dict.txt"

        private const val DET_LIMIT_SIDE = 960
        private const val DET_MEAN_R = 0.485f
        private const val DET_MEAN_G = 0.456f
        private const val DET_MEAN_B = 0.406f
        private const val DET_STD_R = 0.229f
        private const val DET_STD_G = 0.224f
        private const val DET_STD_B = 0.225f

        private const val BIN_THRESH = 0.3f
        private const val BOX_THRESH = 0.5f
        private const val UNCLIP_RATIO = 1.6f
        private const val MIN_BOX_SIDE = 3

        private const val REC_HEIGHT = 48
        private const val REC_MAX_WIDTH = 640
    }

    private var env: OrtEnvironment? = null
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var detInput = "x"
    private var recInput = "x"
    private var dict: Array<String> = emptyArray()

    @Volatile
    private var ready = false

    val isReady: Boolean get() = ready

    fun load(): Boolean {
        if (ready) return true
        return try {
            env = OrtEnvironment.getEnvironment()
            dict = loadDict()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val detBytes = context.assets.open(DET_MODEL).use { it.readBytes() }
            detSession = env!!.createSession(detBytes, opts)
            detSession!!.inputNames.firstOrNull()?.let { detInput = it }

            val recBytes = context.assets.open(REC_MODEL).use { it.readBytes() }
            recSession = env!!.createSession(recBytes, opts)
            recSession!!.inputNames.firstOrNull()?.let { recInput = it }

            ready = true
            LogBus.i("OCR", "已加载 det/rec，字典 ${dict.size} 字")
            true
        } catch (t: Throwable) {
            LogBus.e("OCR", "加载失败: ${t.javaClass.simpleName} ${t.message}")
            ready = false
            false
        }
    }

    private fun loadDict(): Array<String> {
        val lines = context.assets.open(DICT_FILE).bufferedReader().use { it.readLines() }
        // PaddleOCR: index 0 = blank，最后追加空格
        val list = ArrayList<String>(lines.size + 2)
        list.add("")
        list.addAll(lines)
        list.add(" ")
        return list.toTypedArray()
    }

    fun close() {
        runCatching { detSession?.close() }
        runCatching { recSession?.close() }
        detSession = null
        recSession = null
        ready = false
    }

    /**
     * 对整帧做 OCR。返回按 y 再按 x 排序的文本行。
     */
    fun recognize(frame: Frame): List<OcrResult> {
        if (!ready && !load()) return emptyList()
        val boxes = detectBoxes(frame)
        if (boxes.isEmpty()) return emptyList()
        val out = ArrayList<OcrResult>(boxes.size)
        for (r in boxes) {
            val text = recognizeBox(frame, r)
            if (text != null && text.first.isNotBlank() && text.second > 0.3f) {
                out.add(OcrResult(text.first, text.second, r.x, r.y, r.width, r.height))
            }
        }
        out.sortWith(compareBy({ it.y / 20 }, { it.x }))
        return out
    }

    /** 只识别指定区域，减少耗时 */
    fun recognizeRegion(frame: Frame, roi: Rect): List<OcrResult> {
        if (!ready && !load()) return emptyList()
        val sub = Frame.wrap(Mat(frame.mat, roi).clone())
        val boxes = detectBoxes(sub)
        val out = ArrayList<OcrResult>(boxes.size)
        for (r in boxes) {
            val text = recognizeBox(sub, r)
            if (text != null && text.first.isNotBlank() && text.second > 0.3f) {
                out.add(OcrResult(text.first, text.second, roi.x + r.x, roi.y + r.y, r.width, r.height))
            }
        }
        sub.release()
        out.sortWith(compareBy({ it.y / 20 }, { it.x }))
        return out
    }

    // ---------- DB 检测 ----------

    private fun detectBoxes(frame: Frame): List<Rect> {
        val sess = detSession ?: return emptyList()
        val e = env ?: return emptyList()
        val src = frame.mat
        if (src.empty()) return emptyList()

        val w = src.cols()
        val h = src.rows()
        val ratio = if (maxOf(w, h) > DET_LIMIT_SIDE) {
            DET_LIMIT_SIDE.toFloat() / maxOf(w, h)
        } else {
            1f
        }
        var nw = (w * ratio).toInt().coerceAtLeast(32)
        var nh = (h * ratio).toInt().coerceAtLeast(32)
        nw = (nw / 32) * 32
        nh = (nh / 32) * 32
        if (nw < 32) nw = 32
        if (nh < 32) nh = 32

        val resized = Mat()
        Imgproc.resize(src, resized, Size(nw.toDouble(), nh.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)

        val chw = FloatArray(3 * nw * nh)
        val bgr = ByteArray(nw * nh * 3)
        resized.get(0, 0, bgr)
        resized.release()
        val plane = nw * nh
        for (i in 0 until plane) {
            val b = (bgr[i * 3].toInt() and 0xFF) / 255f
            val g = (bgr[i * 3 + 1].toInt() and 0xFF) / 255f
            val r = (bgr[i * 3 + 2].toInt() and 0xFF) / 255f
            chw[i] = (r - DET_MEAN_R) / DET_STD_R
            chw[plane + i] = (g - DET_MEAN_G) / DET_STD_G
            chw[2 * plane + i] = (b - DET_MEAN_B) / DET_STD_B
        }

        var tensor: OnnxTensor? = null
        var result: OrtSession.Result? = null
        return try {
            tensor = OnnxTensor.createTensor(
                e, FloatBuffer.wrap(chw),
                longArrayOf(1, 3, nh.toLong(), nw.toLong())
            )
            result = sess.run(mapOf(detInput to tensor))
            val value = result.get(0).value
            val prob = extractProbMap(value, nh, nw) ?: return emptyList()
            boxesFromProb(prob, nw, nh, w, h)
        } catch (t: Throwable) {
            LogBus.w("OCR", "检测失败: ${t.javaClass.simpleName} ${t.message}")
            emptyList()
        } finally {
            tensor?.close()
            result?.close()
        }
    }

    private fun extractProbMap(value: Any?, nh: Int, nw: Int): FloatArray? {
        // 期望 shape [1,1,nh,nw]
        val a1 = value as? Array<*> ?: return null
        val a2 = a1.getOrNull(0) as? Array<*> ?: return null
        val a3 = a2.getOrNull(0) ?: return null
        if (a3 is Array<*>) {
            val flat = FloatArray(nh * nw)
            var k = 0
            for (row in a3) {
                val rf = row as? FloatArray ?: continue
                for (v in rf) {
                    if (k < flat.size) flat[k++] = v
                }
            }
            return if (k == flat.size) flat else null
        }
        return null
    }

    private fun boxesFromProb(prob: FloatArray, pw: Int, ph: Int, origW: Int, origH: Int): List<Rect> {
        val mask = Mat(ph, pw, org.opencv.core.CvType.CV_8UC1)
        val bytes = ByteArray(pw * ph)
        for (i in 0 until pw * ph) {
            bytes[i] = if (prob[i] > BIN_THRESH) 255.toByte() else 0
        }
        mask.put(0, 0, bytes)

        val contours = ArrayList<MatOfPoint>()
        val hierarchy = Mat()
        Imgproc.findContours(mask, contours, hierarchy, Imgproc.RETR_LIST, Imgproc.CHAIN_APPROX_SIMPLE)

        val sx = origW.toFloat() / pw
        val sy = origH.toFloat() / ph
        val out = ArrayList<Rect>()
        for (c in contours) {
            if (c.total() < 4) continue
            val rect = Imgproc.minAreaRect(MatOfPoint2f(*c.toArray()))
            val cw = rect.size.width
            val ch = rect.size.height
            if (minOf(cw, ch) < MIN_BOX_SIDE) continue

            // unclip：面积按比例放大，近似 offset 膨胀
            val area = cw * ch
            val perimeter = 2 * (cw + ch)
            if (perimeter <= 0f) continue
            val distance = area * UNCLIP_RATIO / perimeter
            val ex = (cw + 2 * distance) * sx
            val ey = (ch + 2 * distance) * sy
            val cx = rect.center.x * sx
            val cy = rect.center.y * sy

            var x0 = (cx - ex / 2).toInt()
            var y0 = (cy - ey / 2).toInt()
            var x1 = (cx + ex / 2).toInt()
            var y1 = (cy + ey / 2).toInt()
            x0 = x0.coerceIn(0, origW - 1)
            y0 = y0.coerceIn(0, origH - 1)
            x1 = x1.coerceIn(x0 + 1, origW)
            y1 = y1.coerceIn(y0 + 1, origH)
            val rw = x1 - x0
            val rh = y1 - y0
            if (rw < 6 || rh < 6) continue
            out.add(Rect(x0, y0, rw, rh))
        }
        mask.release()
        hierarchy.release()
        contours.forEach { it.release() }
        // 去掉大面积误检（整屏）
        val areaLimit = (origW.toLong() * origH * 0.6).toLong()
        return out.filter { it.width.toLong() * it.height < areaLimit }.take(48)
    }

    // ---------- CTC 识别 ----------

    private fun recognizeBox(frame: Frame, box: Rect): Pair<String, Float>? {
        val sess = recSession ?: return null
        val e = env ?: return null
        val crop = Mat(frame.mat, box).clone()
        return try {
            val scale = REC_HEIGHT.toFloat() / crop.rows()
            var tw = (crop.cols() * scale).toInt().coerceAtLeast(8)
            if (tw > REC_MAX_WIDTH) tw = REC_MAX_WIDTH
            val resized = Mat()
            Imgproc.resize(crop, resized, Size(tw.toDouble(), REC_HEIGHT.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)

            val plane = REC_HEIGHT * tw
            val chw = FloatArray(3 * plane)
            val bgr = ByteArray(plane * 3)
            resized.get(0, 0, bgr)
            resized.release()
            for (i in 0 until plane) {
                val b = (bgr[i * 3].toInt() and 0xFF) / 255f
                val g = (bgr[i * 3 + 1].toInt() and 0xFF) / 255f
                val r = (bgr[i * 3 + 2].toInt() and 0xFF) / 255f
                chw[i] = (r - 0.5f) / 0.5f
                chw[plane + i] = (g - 0.5f) / 0.5f
                chw[2 * plane + i] = (b - 0.5f) / 0.5f
            }

            var tensor: OnnxTensor? = null
            var result: OrtSession.Result? = null
            try {
                tensor = OnnxTensor.createTensor(
                    e, FloatBuffer.wrap(chw),
                    longArrayOf(1, 3, REC_HEIGHT.toLong(), tw.toLong())
                )
                result = sess.run(mapOf(recInput to tensor))
                val value = result.get(0).value
                decodeCtc(value)
            } finally {
                tensor?.close()
                result?.close()
            }
        } catch (t: Throwable) {
            LogBus.w("OCR", "识别失败: ${t.javaClass.simpleName} ${t.message}")
            null
        } finally {
            crop.release()
        }
    }

    private fun decodeCtc(value: Any?): Pair<String, Float> {
        val b1 = value as? Array<*> ?: return "" to 0f
        val seq = b1.getOrNull(0) as? Array<*> ?: return "" to 0f
        val sb = StringBuilder()
        var lastIdx = -1
        var scoreSum = 0f
        var scoreCnt = 0
        for (step in seq) {
            val probs = step as? FloatArray ?: continue
            var best = 0
            var bestV = probs[0]
            for (i in 1 until probs.size) {
                if (probs[i] > bestV) {
                    bestV = probs[i]
                    best = i
                }
            }
            if (best != 0 && best != lastIdx) {
                if (best < dict.size) {
                    sb.append(dict[best])
                    scoreSum += bestV
                    scoreCnt++
                }
            }
            lastIdx = best
        }
        val score = if (scoreCnt > 0) scoreSum / scoreCnt else 0f
        return sb.toString() to score
    }
}