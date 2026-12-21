package com.okgi.gi.core

import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 解析 `screencap`（不带 -p）的输出：12 或 16 字节头 + RGBA 像素 */
object RawScreencap {

    fun decode(bytes: ByteArray): Frame? {
        if (bytes.size < 16) return null
        val head = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val w = head.getInt(0)
        val h = head.getInt(4)
        val format = head.getInt(8)
        if (w !in 1..10000 || h !in 1..10000 || format !in 1..2) {
            LogBus.w("Capture", "不支持的截图格式 ${w}x$h format=$format")
            return null
        }
        val pixels = w.toLong() * h * 4
        val header = bytes.size - pixels
        if (header != 12L && header != 16L) {
            LogBus.w("Capture", "截图长度异常: ${bytes.size}")
            return null
        }
        val rgba = Mat(h, w, CvType.CV_8UC4)
        rgba.put(0, 0, bytes.copyOfRange(header.toInt(), bytes.size))
        val bgr = Mat()
        Imgproc.cvtColor(rgba, bgr, Imgproc.COLOR_RGBA2BGR)
        rgba.release()
        return Frame.wrap(bgr)
    }
}
