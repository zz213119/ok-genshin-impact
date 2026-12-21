package com.okgi.gi.capture

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import com.okgi.gi.core.Frame
import com.okgi.gi.core.LogBus
import java.io.File
import java.nio.ByteBuffer

/**
 * MediaProjection 抓屏：无 root / 无 shizuku 也可用，需要用户点一次系统授权。
 * 内部用 ImageReader(VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR) 拿 RGBA_8888 帧，转 BGR。
 */
class ProjectionCapture(private val context: Context) {

    @Volatile
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    var screenWidth: Int = 0
        private set
    var screenHeight: Int = 0
        private set
    var screenDpi: Int = 0
        private set

    private val latest = Object()
    private var hasFrame = false

    fun initMetrics() {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenWidth = dm.widthPixels
        screenHeight = dm.heightPixels
        screenDpi = dm.densityDpi
    }

    fun start(mp: MediaProjection): Boolean {
        stop()
        projection = mp
        initMetrics()
        if (screenWidth <= 0 || screenHeight <= 0) {
            LogBus.e("Capture", "invalid screen metrics")
            return false
        }
        thread = HandlerThread("okgi-capture").also { it.start() }
        handler = Handler(thread!!.looper)
        reader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 3)
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        virtualDisplay = projection!!.createVirtualDisplay(
            "okgi-cap",
            screenWidth,
            screenHeight,
            screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader!!.surface,
            null,
            handler
        )
        LogBus.i("Capture", "projection started ${screenWidth}x${screenHeight} dpi=$screenDpi")
        return true
    }

    fun stop() {
        runCatching { virtualDisplay?.release() }
        runCatching { reader?.close() }
        runCatching { projection?.stop() }
        runCatching { thread?.quitSafely() }
        virtualDisplay = null
        reader = null
        projection = null
        thread = null
        handler = null
        synchronized(latest) {
            hasFrame = false
        }
    }

    fun isReady(): Boolean = virtualDisplay != null && reader != null

    fun grabFrame(timeoutMs: Long = 1200): Frame? {
        val r = reader ?: return null
        var image: Image? = null
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            image = r.acquireLatestImage()
            if (image != null) break
            try {
                Thread.sleep(12)
            } catch (e: InterruptedException) {
                return null
            }
        }
        if (image == null) return null
        return try {
            val plane = image.planes[0]
            val buffer: ByteBuffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bmpW = image.width + rowPadding / pixelStride
            val bmp = Bitmap.createBitmap(bmpW, image.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(buffer)
            val cropped = if (bmpW != image.width) {
                Bitmap.createBitmap(bmp, 0, 0, image.width, image.height).also { bmp.recycle() }
            } else {
                bmp
            }
            val frame = Frame.fromBitmap(cropped)
            cropped.recycle()
            synchronized(latest) { hasFrame = true }
            frame
        } catch (t: Throwable) {
            LogBus.w("Capture", "grabFrame failed: ${t.javaClass.simpleName} ${t.message}")
            null
        } finally {
            runCatching { image.close() }
        }
    }

    fun grabToFile(path: String): Boolean {
        val f = File(path)
        f.parentFile?.mkdirs()
        val r = reader ?: return false
        var image: Image? = null
        val deadline = System.currentTimeMillis() + 1500
        while (System.currentTimeMillis() < deadline) {
            image = r.acquireLatestImage()
            if (image != null) break
            Thread.sleep(12)
        }
        if (image == null) return false
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * image.width
            val bmpW = image.width + rowPadding / pixelStride
            val bmp = Bitmap.createBitmap(bmpW, image.height, Bitmap.Config.ARGB_8888)
            bmp.copyPixelsFromBuffer(buffer)
            val out = if (bmpW != image.width) Bitmap.createBitmap(bmp, 0, 0, image.width, image.height) else bmp
            f.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
            out.recycle()
            if (out !== bmp) bmp.recycle()
            true
        } catch (t: Throwable) {
            LogBus.w("Capture", "grabToFile failed: ${t.message}")
            false
        } finally {
            runCatching { image.close() }
        }
    }
}