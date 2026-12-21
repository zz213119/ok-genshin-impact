package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.core.Region

/** 交互列表里出现白名单文字才点 */
class AutoPickTask(device: DeviceController, private val durationMs: Long = 120_000) : BaseTask(device) {

    override val name: String = "自动拾取"

    private val interactArea = Region(0.55f, 0.35f, 0.85f, 0.70f)

    override fun run() {
        if (!requirePrivileged()) return
        update(0, "开始自动拾取")
        val deadline = System.currentTimeMillis() + durationMs
        var picks = 0
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            val hit = if (device.gameInForeground()) {
                findText("晶蝶", "调查", "拾取", "宝箱", region = interactArea)
            } else {
                null
            }
            if (hit != null) {
                tap(hit)
                picks++
                statusText = "已拾取 $picks 次（${hit.text}）"
                sleep(500)
            } else {
                sleep(300)
            }
        }
        update(100, "自动拾取结束，共 $picks 次")
    }
}
