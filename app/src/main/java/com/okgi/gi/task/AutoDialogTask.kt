package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.core.Region

/** 只在识别到剧情界面时点击，认不出来就什么都不做 */
class AutoDialogTask(device: DeviceController, private val durationMs: Long = 300_000) : BaseTask(device) {

    override val name: String = "自动剧情"

    private val topLeft = Region(0f, 0f, 0.35f, 0.18f)
    private val options = Region(0.60f, 0.30f, 0.97f, 0.80f)

    override fun run() {
        if (!requirePrivileged()) return
        update(0, "开始自动剧情")
        val deadline = System.currentTimeMillis() + durationMs
        var clicks = 0
        var idle = 0
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            val inDialog = device.gameInForeground() &&
                findText("自动", "播放中", "隐藏", region = topLeft) != null
            if (inDialog) {
                val choice = device.readText(options).firstOrNull { it.text.length >= 2 }
                if (choice != null) tap(choice) else tapRatio(0.5f, 0.86f)
                clicks++
                statusText = "剧情推进 $clicks 次"
            } else if (idle++ % 20 == 0) {
                val seen = device.readText(topLeft).joinToString(" ") { it.text }
                log("未识别到剧情界面，左上角文字：$seen")
            }
            sleep(cfg.loopIntervalMs.toLong().coerceAtLeast(250))
        }
        update(100, "自动剧情结束，共推进 $clicks 次")
    }
}
