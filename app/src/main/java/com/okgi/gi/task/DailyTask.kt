package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 每日委托一条龙：对应 OK-GI 的 DailyTask。
 * 顺序：邮件 → 每日奖励 → 派遣 → 委托 → 树脂 → 战斗通行证。
 */
class DailyTask(device: DeviceController) : BaseTask(device) {

    override val name: String = "每日一条龙"

    private fun openBook() {
        val f = device.grabFrame()
        if (f != null) {
            val hit = find(f, "top_right_book", threshold.coerceAtLeast(0.8))
            f.release()
            if (hit != null) {
                click(hit)
                sleep(1200)
                return
            }
        }
        InputDispatcher.keyEvent(4)
        sleep(600)
    }

    override fun run() {
        if (!requirePrivileged()) return
        update(0, "开始每日")

        update(5, "打开冒险之证")
        openBook()

        update(15, "领取每日奖励")
        if (clickTemplate("pick_daily_reward", 2500)) {
            sleep(900)
            clickTemplate("claim_all", 1500)
            sleep(900)
            clickTemplate("btn_ok", 1200)
        } else {
            log("未发现每日奖励入口")
        }

        update(30, "派遣")
        if (clickTemplate("pick_daily_expedition", 2500)) {
            sleep(900)
            if (!clickTemplate("dispatch_again", 2500)) {
                warn("未发现「再次派遣」")
            }
            sleep(900)
            clickTemplate("claim_all", 1500)
            InputDispatcher.keyEvent(4)
            sleep(500)
        }

        update(50, "邮件领取")
        openBook()
        if (clickTemplate("box_mail", 2500)) {
            sleep(900)
            clickTemplate("claim_all", 1500)
            clickTemplate("claim_all", 1500)
            InputDispatcher.keyEvent(4)
            sleep(500)
        }

        update(70, "战斗通行证")
        openBook()
        if (clickTemplate("box_top_right_battle_pass", 2500)) {
            sleep(900)
            if (clickTemplate("battle_pass_claim_all", 2000)) {
                sleep(900)
                clickTemplate("btn_ok", 1200)
            }
            InputDispatcher.keyEvent(4)
            sleep(500)
        }

        update(85, "树脂清理")
        openBook()
        if (clickTemplate("box_resin_left", 2500)) {
            sleep(800)
            if (clickTemplate("dungeon_use_stamina", 1500)) {
                sleep(1800)
                clickTemplate("btn_ok", 1500)
            }
            InputDispatcher.keyEvent(4)
            sleep(500)
        }

        update(100, "每日完成")
    }
}