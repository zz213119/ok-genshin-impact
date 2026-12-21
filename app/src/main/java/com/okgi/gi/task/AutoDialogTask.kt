package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 自动跳过剧情对话：对应 OK-GI 的 AutoDialogTask。
 * 手游对话框位于屏幕底部中间，安全点按区域避开选项列表：
 * 连续点击右下角「继续」区域 + 出现选项时点第一项。
 */
class AutoDialogTask(device: DeviceController, private val durationMs: Long = 300_000) : BaseTask(device) {

    override val name: String = "自动剧情"

    private val optionMarkers = listOf("chat_3_dots", "dialog_black_screen", "claim_all", "btn_ok")

    override fun run() {
        if (!requirePrivileged()) return
        update(0, "开始自动剧情")
        val deadline = System.currentTimeMillis() + durationMs
        val w = InputDispatcher.screenWidth.toFloat()
        val h = InputDispatcher.screenHeight.toFloat()
        var clicks = 0
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            var acted = false
            val f = device.grabFrame()
            if (f != null) {
                for (m in optionMarkers) {
                    val hit = find(f, m, threshold.coerceAtLeast(0.8))
                    if (hit != null) {
                        click(hit)
                        clicks++
                        acted = true
                        break
                    }
                }
                f.release()
            }
            if (!acted) {
                InputDispatcher.tap(w * 0.5f, h * 0.86f, 40)
                clicks++
            }
            statusText = "剧情推进 $clicks 次"
            sleep(cfg.loopIntervalMs.toLong().coerceAtLeast(250))
        }
        update(100, "自动剧情结束，共推进 $clicks 次")
    }
}