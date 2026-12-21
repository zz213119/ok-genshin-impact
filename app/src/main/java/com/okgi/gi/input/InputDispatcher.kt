package com.okgi.gi.input

import android.os.SystemClock
import android.view.MotionEvent
import com.okgi.gi.core.LogBus
import com.okgi.gi.shizuku.ShizukuBridge
import com.okgi.gi.touch.Point
import com.okgi.gi.touch.TouchPacket

/**
 * 输入注入统一入口。三档实现按可用性降级：
 * 1) Shizuku 用户服务（uid 2000/0，InputManager.injectInputEvent，精确且低延迟）
 * 2) root 下经 su 调 input tap / swipe（每次 fork 进程，~100ms）
 * 3) 前台无障碍不可用时的空操作（仅记录日志）
 */
object InputDispatcher {

    @Volatile
    var screenWidth: Int = 1080
    @Volatile
    var screenHeight: Int = 2400

    private var lastDownTime = 0L

    fun tap(x: Float, y: Float, holdMs: Long = 40): Boolean {
        val ok = down(x, y)
        if (!ok) return false
        Thread.sleep(holdMs.coerceAtLeast(10))
        return up(x, y)
    }

    fun down(x: Float, y: Float): Boolean {
        lastDownTime = SystemClock.uptimeMillis()
        return send(MotionEvent.ACTION_DOWN, x, y, lastDownTime)
    }

    fun up(x: Float, y: Float): Boolean {
        val r = send(MotionEvent.ACTION_UP, x, y, lastDownTime)
        lastDownTime = 0L
        return r
    }

    fun move(x: Float, y: Float): Boolean = send(MotionEvent.ACTION_MOVE, x, y, lastDownTime)

    private fun send(action: Int, x: Float, y: Float, downTime: Long): Boolean {
        val svc = ShizukuBridge.touchService()
        if (svc != null) {
            return try {
                val p = TouchPacket()
                p.action = action
                p.pointerId = 0
                p.downTime = downTime
                p.eventTime = SystemClock.uptimeMillis()
                p.points.add(Point(x, y))
                svc.injectTouch(p)
            } catch (t: Throwable) {
                LogBus.w("Input", "shizuku inject failed: ${t.javaClass.simpleName}")
                false
            }
        }
        if (ShizukuBridge.suAvailable) {
            val act = when (action) {
                MotionEvent.ACTION_DOWN -> "DOWN"
                MotionEvent.ACTION_UP -> "UP"
                else -> "MOVE"
            }
            LogBus.w("Input", "su fallback cannot do raw $act at ($x,$y); use swipe emulation")
            return false
        }
        LogBus.w("Input", "no injection backend available")
        return false
    }

    /**
     * 滑动/拖拽。Shizuku 走原生多点事件序列；root 兜底用 input swipe。
     */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 300): Boolean {
        val svc = ShizukuBridge.touchService()
        if (svc != null) {
            return try {
                val downTime = SystemClock.uptimeMillis()
                val steps = (durationMs / 16).coerceIn(2, 40).toInt()

                fun emit(action: Int, x: Float, y: Float) {
                    val p = TouchPacket()
                    p.action = action
                    p.downTime = downTime
                    p.eventTime = SystemClock.uptimeMillis()
                    p.points.add(Point(x, y))
                    svc.injectTouch(p)
                }

                emit(MotionEvent.ACTION_DOWN, x1, y1)
                for (i in 1..steps) {
                    val f = i.toFloat() / steps
                    emit(MotionEvent.ACTION_MOVE, x1 + (x2 - x1) * f, y1 + (y2 - y1) * f)
                    Thread.sleep(durationMs / steps)
                }
                emit(MotionEvent.ACTION_UP, x2, y2)
                true
            } catch (t: Throwable) {
                LogBus.w("Input", "swipe failed: ${t.javaClass.simpleName}")
                false
            }
        }
        val cmd = "input swipe ${x1.toInt()} ${y1.toInt()} ${x2.toInt()} ${y2.toInt()} ${durationMs.toInt()}"
        return runShell(cmd)
    }

    /**
     * 按住拖动（视角旋转/行走）。用持续 DOWN+MOVE+UP。
     */
    fun drag(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long = 600): Boolean =
        swipe(x1, y1, x2, y2, durationMs)

    fun longPress(x: Float, y: Float, durationMs: Long = 800): Boolean {
        val svc = ShizukuBridge.touchService()
        if (svc != null) {
            return try {
                val downTime = SystemClock.uptimeMillis()
                fun emit(action: Int) {
                    val p = TouchPacket()
                    p.action = action
                    p.downTime = downTime
                    p.eventTime = SystemClock.uptimeMillis()
                    p.points.add(Point(x, y))
                    svc.injectTouch(p)
                }
                emit(MotionEvent.ACTION_DOWN)
                Thread.sleep(durationMs)
                emit(MotionEvent.ACTION_UP)
                true
            } catch (t: Throwable) {
                false
            }
        }
        return runShell("input swipe ${x.toInt()} ${y.toInt()} ${x.toInt()} ${y.toInt()} $durationMs")
    }

    fun keyEvent(keyCode: Int): Boolean {
        val svc = ShizukuBridge.touchService()
        if (svc != null) {
            return try {
                val imClass = Class.forName("android.hardware.input.InputManager")
                val im = imClass.getMethod("getInstance").invoke(null)
                val keyDownClass = Class.forName("android.view.KeyEvent")
                val ctor = keyDownClass.getConstructor(
                    Long::class.javaPrimitiveType,
                    Long::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType
                )
                val now = SystemClock.uptimeMillis()
                val down = ctor.newInstance(now, now, 0, keyCode)
                val up = ctor.newInstance(now, now + 10, 1, keyCode)
                val m = imClass.getMethod(
                    "injectInputEvent",
                    Class.forName("android.view.InputEvent"),
                    Int::class.javaPrimitiveType
                )
                m.invoke(im, down, 0)
                m.invoke(im, up, 0)
                true
            } catch (t: Throwable) {
                LogBus.w("Input", "keyEvent via shizuku failed: ${t.javaClass.simpleName}")
                false
            }
        }
        return runShell("input keyevent $keyCode")
    }

    private fun runShell(cmd: String): Boolean {
        val out = ShizukuBridge.shell(cmd)
        LogBus.d("Input", "shell: $cmd -> ${out.take(120)}")
        return out.isNotEmpty() || ShizukuBridge.mode != ShizukuBridge.Mode.NONE
    }
}