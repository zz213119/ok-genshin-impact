package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.core.Region

/**
 * 秘境半自动：走路部分手动（走到启动点、走到古树），按钮和战斗自动。
 * 启动前请站在秘境门口或停在挑战界面。任何一步对不上就停。
 */
class DungeonTask(
    device: DeviceController,
    private val runs: Int = 4,
    private val useCondensed: Boolean = false
) : BaseTask(device) {

    override val name: String = "秘境半自动"

    private val leftPanel = Region(0f, 0.10f, 0.45f, 0.55f)

    override fun run() {
        if (!requirePrivileged()) return
        val total = runs.coerceIn(1, 20)

        update(0, "进入秘境")
        tapText("单人挑战", timeoutMs = 5000)
        if (!tapText("开始挑战", timeoutMs = 8000)) {
            update(100, "没看到「开始挑战」，已停止")
            return
        }

        var done = 0
        for (i in 1..total) {
            if (isCancelled()) break
            val base = (i - 1) * 100 / total

            update(base, "第 $i/$total 轮：请手动走到启动点开启挑战")
            if (waitText("击败", region = leftPanel, timeoutMs = 120_000) == null) break

            update(base, "第 $i/$total 轮：战斗中")
            var success = false
            val combat = AutoCombatTask(device, 180_000, cfg.combatSequence) {
                success = findText("挑战达成", "挑战成功", "石化古树") != null
                success
            }
            combat.parent = this
            combat.run()
            if (!success) break

            update(base, "第 $i/$total 轮：请手动走到古树并打开领奖")
            val resin = if (useCondensed) "使用浓缩树脂" else "使用原粹树脂"
            if (!tapText(resin, timeoutMs = 120_000)) break
            done++

            if (i < total && !tapText("继续挑战", timeoutMs = 15_000)) break
        }
        update(100, "秘境结束，完成领奖 $done/$total 轮")
    }
}
