package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.core.Frame
import com.okgi.gi.core.LogBus
import com.okgi.gi.shizuku.ShizukuBridge

/**
 * 自动拾取：对应 OK-GI 的 AutoPickTask。
 * 逻辑：识别屏幕交互区内的可拾取物（晶蝶/宝箱/圣遗物），逐一点击；命中后等待动画结束。
 * 关键素材来自 assets/templates：pick_w_butterfly / pick_w_chest / pick_up_b_gear / f。
 * 石化古树用 YOLO 定位后直接点击树体。
 */
class AutoPickTask(device: DeviceController, private val durationMs: Long = 120_000) : BaseTask(device) {

    override val name: String = "自动拾取"

    private val pickTargets = listOf(
        "pick_w_butterfly",
        "pick_w_chest",
        "pick_up_b_gear",
        "pick_w_m_glass",
        "f"
    )

    override fun run() {
        if (!requirePrivileged()) return
        update(0, "开始自动拾取")
        val deadline = System.currentTimeMillis() + durationMs
        var picks = 0
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            val f = frame()
            if (f == null) {
                sleep(400)
                continue
            }
            var acted = false
            for (t in pickTargets) {
                val m = find(f, t, threshold.coerceAtLeast(0.75))
                if (m != null) {
                    click(m)
                    picks++
                    statusText = "已拾取 $picks 次（$t ${"%.2f".format(m.score)}）"
                    acted = true
                    sleep(500)
                    break
                }
            }
            if (!acted) {
                val trees = runCatching { device.detectTree(f) }.getOrDefault(emptyList())
                val tree = trees.maxByOrNull { it.score }
                if (tree != null) {
                    val sx = tree.centerX().toFloat()
                    val sy = tree.centerY().toFloat()
                    if (sx > 0 && sy > 0 && sx < f.width && sy < f.height) {
                        com.okgi.gi.input.InputDispatcher.tap(sx, sy, 45)
                        picks++
                        acted = true
                        statusText = "古树交互 $picks 次（${"%.2f".format(tree.score)}）"
                        sleep(600)
                    }
                }
            }
            f.release()
            if (!acted) sleep(300)
        }
        update(100, "自动拾取结束，共 $picks 次")
    }
}