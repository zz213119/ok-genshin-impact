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
import java.io.File
import java.lang.reflect.Method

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

    private var displayId = Display.DEFAULT_DISPLAY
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
            val imClass = Class.forName("android.hardware.input.InputManager")
            inputManager = runCatching { imClass.getMethod("getInstance").invoke(null) }.getOrNull()
            injectMethod = imClass.getMethod(
                "injectInputEvent",
                InputEvent::class.java,
                Int::class.javaPrimitiveType
            )
            log("input manager ready")
        } catch (t: Throwable) {
            log("input manager unavailable: ${t.javaClass.simpleName} ${t.message}")
        }
    }

    override fun destroy() {
        log("destroy")
        System.exit(0)
    }

    override fun getDisplayId(): Int = displayId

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
            if (p.widthPixels > 0) {
                ScreenSize(p.widthPixels, p.heightPixels, d?.rotation ?: Surface.ROTATION_0)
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

    override fun captureFrame(path: String): Boolean {
        return try {
            val f = File(path)
            f.parentFile?.mkdirs()
            val code = exec("screencap -p '$path'")
            if (code != 0 || !f.exists() || f.length() < 1024L) {
                val code2 = exec("su -c 'screencap -p $path'")
                if (code2 != 0 || !f.exists() || f.length() < 1024L) {
                    log("captureFrame failed code=$code")
                    return false
                }
            }
            true
        } catch (t: Throwable) {
            log("captureFrame exception: ${t.javaClass.simpleName} ${t.message}")
            false
        }
    }

    private fun exec(cmd: String): Int {
        return try {
            val p = ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start()
            p.inputStream.bufferedReader().readText()
            p.waitFor()
            p.exitValue()
        } catch (t: Throwable) {
            -1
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