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

    /**
     * 真实物理屏尺寸（来自 wm size，横屏取 max/min）。
     * 绝不能拿虚拟屏的尺寸覆盖它，否则比例换算会把虚拟屏坐标当成主屏坐标。
     */
    @Volatile
    var physicalWidth: Int = 2800

    @Volatile
    var physicalHeight: Int = 1260

    /**
     * 当前注入目标的坐标系尺寸。
     *  - targetDisplayId == 0：主屏尺寸
     *  - targetDisplayId > 0：虚拟屏尺寸
     */
    @Volatile
    var screenWidth: Int = 1080

    @Volatile
    var screenHeight: Int = 2400

    /** 注入目标 display：0 = 主屏，>0 = 虚拟屏 displayId */
    @Volatile
    var targetDisplayId: Int = 0

    private var lastDownTime = 0L

    fun tap(x: Float, y: Float, holdMs: Long = 40): Boolean {
        // 虚拟屏：一次 input -d 完成点击，不能拆成 down/up（会变两次点击）
        if (targetDisplayId > 0) {
            val px = x.toInt()
            val py = y.toInt()
            return runShell("input -d $targetDisplayId swipe $px $py $px $py ${holdMs.coerceAtLeast(30)}")
        }
        if (ShizukuBridge.touchService() == null) {
            // 纯 root 模式：没有原始触摸注入，用原地 swipe 模拟点击
            val px = x.toInt()
            val py = y.toInt()
            return runShell("input swipe $px $py $px $py ${holdMs.coerceAtLeast(10)}")
        }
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
                p.displayId = targetDisplayId
                p.points.add(Point(x, y))
                if (targetDisplayId > 0) svc.injectTouchToDisplay(p, targetDisplayId)
                else svc.injectTouch(p)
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
        if (targetDisplayId > 0) {
            return runShell(
                "input -d $targetDisplayId swipe ${x1.toInt()} ${y1.toInt()} " +
                    "${x2.toInt()} ${y2.toInt()} ${durationMs.toInt()}"
            )
        }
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
                    p.displayId = targetDisplayId
                    p.points.add(Point(x, y))
                    if (targetDisplayId > 0) svc.injectTouchToDisplay(p, targetDisplayId)
                    else svc.injectTouch(p)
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
        if (targetDisplayId > 0) {
            val px = x.toInt()
            val py = y.toInt()
            return runShell("input -d $targetDisplayId swipe $px $py $px $py ${durationMs.toInt()}")
        }
        val svc = ShizukuBridge.touchService()
        if (svc != null) {
            return try {
                val downTime = SystemClock.uptimeMillis()
                fun emit(action: Int) {
                    val p = TouchPacket()
                    p.action = action
                    p.downTime = downTime
                    p.eventTime = SystemClock.uptimeMillis()
                    p.displayId = targetDisplayId
                    p.points.add(Point(x, y))
                    if (targetDisplayId > 0) svc.injectTouchToDisplay(p, targetDisplayId)
                    else svc.injectTouch(p)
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

    /** 应用进程没有 INJECT_EVENTS 权限，按键一律走特权 shell */
    fun keyEvent(keyCode: Int): Boolean = runShell("input keyevent $keyCode")

    private fun runShell(cmd: String): Boolean {
        if (ShizukuBridge.touchService() == null && !ShizukuBridge.suAvailable) {
            LogBus.w("Input", "no injection backend available")
            return false
        }
        val out = ShizukuBridge.shell(cmd)
        if (out.isNotBlank()) LogBus.d("Input", "shell: $cmd -> ${out.take(120)}")
        return true
    }
}
