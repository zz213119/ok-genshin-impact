package com.okgi.gi.vision

import android.content.Context
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.okgi.gi.core.Frame
import com.okgi.gi.core.LogBus
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.nio.FloatBuffer

data class YoloBox(val label: String, val score: Float, val x: Float, val y: Float, val w: Float, val h: Float) {
    fun centerX(): Float = x + w / 2f
    fun centerY(): Float = y + h / 2f
}

/**
 * big_tree.onnx：Ultralytics YOLOv8 导出的 1x3x640x640 → 1x5x8400 单类检测器。
 * 只负责「石化古树」定位，其余识别走模板匹配。
 * 输入采用 letterbox 等比缩放 + 114 填充，输出坐标反算回原图。
 */
class YoloDetector(private val context: Context) {

    companion object {
        private const val MODEL = "yolo/big_tree.onnx"
        private const val INPUT_SIZE = 640
        private const val CONF = 0.35f
        private const val IOU = 0.45f
    }

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputName: String = "images"

    val isReady: Boolean get() = session != null

    fun load(): Boolean {
        if (session != null) return true
        return try {
            env = OrtEnvironment.getEnvironment()
            val bytes = context.assets.open(MODEL).use { it.readBytes() }
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            session = env!!.createSession(bytes, opts)
            session!!.inputNames.firstOrNull()?.let { inputName = it }
            LogBus.i("Yolo", "模型已加载 input=$inputName out=${session!!.outputNames}")
            true
        } catch (t: Throwable) {
            LogBus.e("Yolo", "模型加载失败: ${t.javaClass.simpleName} ${t.message}")
            session = null
            false
        }
    }

    fun close() {
        runCatching { session?.close() }
        session = null
    }

    fun detect(frame: Frame): List<YoloBox> {
        val sess = session ?: return emptyList()
        val e = env ?: return emptyList()
        val w = frame.width
        val h = frame.height
        if (w <= 0 || h <= 0) return emptyList()

        val scale = minOf(INPUT_SIZE.toFloat() / w, INPUT_SIZE.toFloat() / h)
        val nw = (w * scale).toInt().coerceAtLeast(1)
        val nh = (h * scale).toInt().coerceAtLeast(1)
        val resized = Mat()
        Imgproc.resize(frame.mat, resized, Size(nw.toDouble(), nh.toDouble()), 0.0, 0.0, Imgproc.INTER_LINEAR)
        val canvas = Mat(INPUT_SIZE, INPUT_SIZE, resized.type(), org.opencv.core.Scalar(114.0, 114.0, 114.0))
        val ox = (INPUT_SIZE - nw) / 2
        val oy = (INPUT_SIZE - nh) / 2
        resized.copyTo(canvas.submat(oy, oy + nh, ox, ox + nw))

        val chw = FloatArray(3 * INPUT_SIZE * INPUT_SIZE)
        val idx = resized.channels()
        val data = ByteArray(INPUT_SIZE * INPUT_SIZE * idx)
        canvas.get(0, 0, data)
        for (i in 0 until INPUT_SIZE * INPUT_SIZE) {
            val b = (data[i * 3].toInt() and 0xFF) / 255f
            val g = (data[i * 3 + 1].toInt() and 0xFF) / 255f
            val r = (data[i * 3 + 2].toInt() and 0xFF) / 255f
            chw[i] = r
            chw[INPUT_SIZE * INPUT_SIZE + i] = g
            chw[2 * INPUT_SIZE * INPUT_SIZE + i] = b
        }
        resized.release()
        canvas.release()

        var tensor: OnnxTensor? = null
        var output: OrtSession.Result? = null
        return try {
            tensor = OnnxTensor.createTensor(
                e,
                FloatBuffer.wrap(chw),
                longArrayOf(1, 3, INPUT_SIZE.toLong(), INPUT_SIZE.toLong())
            )
            output = sess.run(mapOf(inputName to tensor))
            val first = output.get(0).value
            val batch = first as? Array<*> ?: return emptyList()
            if (batch.isEmpty()) return emptyList()
            val plane = batch[0] as? Array<*> ?: return emptyList()
            if (plane.size < 5) return emptyList()
            val ch = Array(5) { (plane[it] as FloatArray) }
            decode(ch, nw, nh, ox, oy, scale)
        } catch (t: Throwable) {
            LogBus.w("Yolo", "推理失败: ${t.javaClass.simpleName} ${t.message}")
            emptyList()
        } finally {
            tensor?.close()
            output?.close()
        }
    }

    private fun decode(ch: Array<FloatArray>, nw: Int, nh: Int, ox: Int, oy: Int, scale: Float): List<YoloBox> {
        // 1x5x8400 → 通道优先：cx, cy, w, h, score
        val n = ch[0].size
        val boxes = ArrayList<YoloBox>()
        val scores = ch[4]
        for (i in 0 until n) {
            val score = scores[i]
            if (score < CONF) continue
            val cx = ch[0][i]
            val cy = ch[1][i]
            val bw = ch[2][i]
            val bh = ch[3][i]
            val x0 = (cx - bw / 2f - ox) / scale
            val y0 = (cy - bh / 2f - oy) / scale
            val ww = bw / scale
            val hh = bh / scale
            if (ww <= 1f || hh <= 1f) continue
            boxes.add(YoloBox("petrified tree", score, x0, y0, ww, hh))
        }
        return nms(boxes)
    }

    private fun nms(boxes: List<YoloBox>): List<YoloBox> {
        val sorted = boxes.sortedByDescending { it.score }
        val keep = ArrayList<YoloBox>()
        val suppressed = BooleanArray(sorted.size)
        for (i in sorted.indices) {
            if (suppressed[i]) continue
            keep.add(sorted[i])
            for (j in i + 1 until sorted.size) {
                if (suppressed[j]) continue
                if (iou(sorted[i], sorted[j]) > IOU) suppressed[j] = true
            }
        }
        return keep
    }

    private fun iou(a: YoloBox, b: YoloBox): Float {
        val ax1 = a.x
        val ay1 = a.y
        val ax2 = a.x + a.w
        val ay2 = a.y + a.h
        val bx1 = b.x
        val by1 = b.y
        val bx2 = b.x + b.w
        val by2 = b.y + b.h
        val ix1 = maxOf(ax1, bx1)
        val iy1 = maxOf(ay1, by1)
        val ix2 = minOf(ax2, bx2)
        val iy2 = minOf(ay2, by2)
        val iw = maxOf(0f, ix2 - ix1)
        val ih = maxOf(0f, iy2 - iy1)
        val inter = iw * ih
        val union = a.w * a.h + b.w * b.h - inter
        return if (union <= 0f) 0f else inter / union
    }
}