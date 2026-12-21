package com.okgi.gi.core

import android.graphics.Bitmap
import org.opencv.android.Utils
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/**
 * 与 ok-script 一致的帧抽象：BGR 三通道 Mat。
 * 所有识别/模板匹配都在 BGR 空间做，避免与 Python 端色彩顺序不一致。
 */
class Frame private constructor(val mat: Mat) {

    val width: Int get() = mat.cols()
    val height: Int get() = mat.rows()

    fun crop(x: Int, y: Int, w: Int, h: Int): Frame {
        val cx = x.coerceIn(0, maxOf(0, width - 1))
        val cy = y.coerceIn(0, maxOf(0, height - 1))
        val cw = w.coerceIn(1, width - cx)
        val ch = h.coerceIn(1, height - cy)
        return Frame(Mat(mat, Rect(cx, cy, cw, ch)).clone())
    }

    fun resize(nw: Int, nh: Int): Frame {
        val out = Mat()
        Imgproc.resize(mat, out, Size(nw.toDouble(), nh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
        return Frame(out)
    }

    fun release() {
        if (!mat.empty()) mat.release()
    }

    companion object {
        fun fromBitmap(bmp: Bitmap): Frame {
            val rgba = Mat()
            Utils.bitmapToMat(bmp, rgba)
            val bgr = Mat()
            Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
            rgba.release()
            return Frame(bgr)
        }

        fun fromBgrBytes(bytes: ByteArray, w: Int, h: Int): Frame {
            val m = Mat(h, w, CvType.CV_8UC3)
            m.put(0, 0, bytes)
            return Frame(m)
        }

        fun wrap(m: Mat): Frame = Frame(m)
    }
}