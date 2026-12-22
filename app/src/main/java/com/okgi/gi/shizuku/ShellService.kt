package com.okgi.gi.shizuku

import android.content.Context
import android.hardware.display.DisplayManager
import android.util.DisplayMetrics
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.Keep
import com.okgi.gi.touch.ITouchService
import com.okgi.gi.touch.ScreenSize
import com.okgi.gi.touch.TouchPacket
import android.os.ParcelFileDescriptor
import java.lang.reflect.Method
import kotlin.concurrent.thread

/**
 * 运行在 Shizuku 用户服务进程（shell uid 2000 或 root uid 0）中的实现。
 * 需要 INJECT_EVENTS / READ_FRAME_BUFFER 的操作全部在这里完成。
 */
class ShellService : ITouchService.Stub {

    constructor() {
        log("constructor")
        initInput()
    }

    @Keep
    constructor(context: Context) {
        log("constructor(ctx)")
        appContext = context
        initInput()
    }

    private var inputManager: Any? = null
    private var injectMethod: Method? = null
    private var appContext: Context? = null

    private fun log(msg: String) {
        android.util.Log.i(
            "OKGI/ShellService",
            "pid=${android.os.Process.myPid()} uid=${android.os.Process.myUid()} $msg"
        )
    }

    private fun initInput() {
        try {
            // Android 14 起注入接口移到了 InputManagerGlobal
            val cls = runCatching { Class.forName("android.hardware.input.InputManagerGlobal") }
                .getOrElse { Class.forName("android.hardware.input.InputManager") }
            inputManager = cls.getDeclaredMethod("getInstance").invoke(null)
            injectMethod = cls.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            log("input manager ready: ${cls.simpleName}")
        } catch (t: Throwable) {
            log("input manager unavailable: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    override fun destroy() {
        log("destroy")
        System.exit(0)
    }

    override fun injectTouch(packet: TouchPacket): Boolean {
        val m = injectMethod ?: return false
        val im = inputManager ?: return false
        val points = packet.points
        if (points.isEmpty()) return false
        var event: MotionEvent? = null
        return try {
            val props = Array(points.size) {
                MotionEvent.PointerProperties().apply {
                    id = it
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coords = Array(points.size) {
                MotionEvent.PointerCoords().apply {
                    x = points[it].x
                    y = points[it].y
                    pressure = 1.0f
                    size = 1.0f
                }
            }
            val downTime = if (packet.downTime > 0L) packet.downTime else packet.eventTime
            event = MotionEvent.obtain(
                downTime,
                packet.eventTime,
                packet.action,
                points.size,
                props,
                coords,
                0,
                0,
                1.0f,
                1.0f,
                0,
                0,
                InputDevice.SOURCE_TOUCHSCREEN,
                0
            )
            m.invoke(im, event, 0) as Boolean
        } catch (t: Throwable) {
            log("injectTouch failed: ${t.javaClass.simpleName} ${t.message}")
            false
        } finally {
            event?.recycle()
        }
    }

    override fun getScreenSize(): ScreenSize {
        return try {
            val dm = appContext?.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
            val d = dm?.getDisplay(Display.DEFAULT_DISPLAY)
            val p = DisplayMetrics()
            @Suppress("DEPRECATION")
            d?.getRealMetrics(p)
            val rot = d?.rotation ?: Surface.ROTATION_0
            if (p.widthPixels > 0) {
                // getRealMetrics 给的是自然方向尺寸，横屏时要交换宽高
                val rotated = rot == Surface.ROTATION_90 || rot == Surface.ROTATION_270
                val w = if (rotated) p.heightPixels else p.widthPixels
                val h = if (rotated) p.widthPixels else p.heightPixels
                ScreenSize(w, h, rot)
            } else {
                fromShell()
            }
        } catch (t: Throwable) {
            fromShell()
        }
    }

    private fun fromShell(): ScreenSize {
        val out = shell("wm size")
        val m = Regex("(\\d+)x(\\d+)").find(out)
        return if (m != null) {
            ScreenSize(m.groupValues[1].toInt(), m.groupValues[2].toInt(), 1)
        } else {
            ScreenSize(0, 0, 0)
        }
    }

    override fun capture(): ParcelFileDescriptor? {
        // 用临时文件而不是管道：ParcelFileDescriptor 管道跨进程序列化时读端容易阻塞，
        // screencap 未写完时调用方会一直卡在 read 上，表现为抓帧静默返回 null。
        val tmp = java.io.File("/data/local/tmp/okgi_cap.raw")
        return try {
            tmp.delete()
            val proc = ProcessBuilder("sh", "-c", "screencap > " + tmp.absolutePath)
                .redirectErrorStream(true).start()
            proc.waitFor()
            val len = if (tmp.exists()) tmp.length() else 0L
            if (len < 16L) {
                log("capture empty: exit=" + proc.exitValue() + " len=" + len)
                return null
            }
            ParcelFileDescriptor.open(tmp, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (t: Throwable) {
            log("capture failed: ${t.javaClass.simpleName} ${t.message}")
            null
        }
    }

    override fun shell(command: String): String {
        return try {
            val p = ProcessBuilder("sh", "-c", command).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out
        } catch (t: Throwable) {
            "err: ${t.message}"
        }
    }
}