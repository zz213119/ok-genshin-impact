package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 秘境一条龙：对应 OK-GI 的 CraftResinTask + DailyTask 中的秘境流程。
 * 步骤与桌面版一致：
 * 1 开背包/地图 → 2 传送秘境 → 3 进入 → 4 挑战（含战斗） → 5 领取（双倍树脂可选） → 6 再次挑战 / 退出
 */
class DungeonTask(
    device: DeviceController,
    private val runs: Int = 4,
    private val doubleResin: Boolean = true
) : BaseTask(device) {

    override val name: String = "秘境一条龙"

    override fun run() {
        if (!requirePrivileged()) return
        val total = runs.coerceIn(1, 20)
        update(0, "秘境开始，共 $total 轮")
        for (i in 1..total) {
            if (isCancelled()) break
            val base = ((i - 1) * 100 / total)
            update(base + 2, "第 $i/$total 轮：打开地图")
            InputDispatcher.keyEvent(4)
            sleep(700)

            if (!clickTemplate("map_option_waypoint", 3000)) {
                warn("未找到传送点入口，尝试直接点击地图中心传送按钮")
            }
            sleep(1200)

            update(base + 10, "选择秘境并传送")
            if (!clickTemplate("btn_teleport", 4000)) {
                warn("未找到传送按钮")
            }
            sleep(4000)

            update(base + 25, "进入秘境")
            if (!clickTemplate("btn_ok", 5000)) {
                log("无需确认，尝试世界入口")
            }
            sleep(3500)

            update(base + 40, "开始挑战")
            if (!clickTemplate("dungeon_rechallenge", 2000)) {
                if (!clickTemplate("btn_ok", 3000)) {
                    warn("未找到开始挑战按钮，直接点屏幕中央")
                    InputDispatcher.tap(InputDispatcher.screenWidth * 0.5f, InputDispatcher.screenHeight * 0.5f, 45)
                }
            }
            sleep(2500)

            update(base + 55, "战斗中")
            val combat = AutoCombatTask(device, 45_000, cfg.combatSequence)
            combat.run()

            update(base + 75, "结算领取")
            var claimed = false
            val deadline = System.currentTimeMillis() + 30_000
            while (System.currentTimeMillis() < deadline && !isCancelled()) {
                if (doubleResin && clickTemplate("dungeon_use_double", 1200)) {
                    claimed = true
                    sleep(2500)
                    break
                }
                if (clickTemplate("dungeon_use_stamina", 1200)) {
                    claimed = true
                    sleep(2500)
                    break
                }
                if (clickTemplate("claim_all", 900)) {
                    claimed = true
                    sleep(1500)
                    break
                }
                sleep(1200)
            }
            if (!claimed) warn("本轮未确认领取动作")

            update(base + 90, "退出秘境")
            if (!clickTemplate("dungeon_exit", 5000)) {
                clickTemplate("map_close", 1500)
            }
            sleep(3000)
        }
        update(100, "秘境完成")
    }
}