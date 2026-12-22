package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 每日领取：纪行 → 冒险之证委托页。每一步都确认文字，对不上就停。
 * 邮件（图标无文字）和派遣（需要走到凯瑟琳处）尚未实现。
 */
class DailyTask(device: DeviceController) : BaseTask(device) {

    override val name: String = "每日领取"

    /** 打开派蒙菜单；手动先打开菜单也可以 */
    private fun openMenu(): Boolean {
        if (findText("冒险之证", "纪行") != null) return true
        device.grabFrame()?.release()
        tapRatio(0.055f, 0.042f)
        return waitText("冒险之证", "纪行", timeoutMs = 4000) != null
    }

    private fun back() {
        if (isCancelled()) return
        InputDispatcher.keyEvent(4)
        sleep(1200)
    }

    private fun dismissReward() {
        tapText("点击空白", "点击任意", timeoutMs = 2000)
        sleep(500)
    }

    override fun run() {
        if (!requirePrivileged()) return
        device.grabFrame()?.release()
        if (!device.gameInForeground()) {
            update(100, "游戏不在前台，已停止")
            return
        }
        val result = ArrayList<String>()

        update(10, "打开派蒙菜单")
        if (!openMenu()) {
            update(100, "打不开派蒙菜单，已停止（可先手动打开菜单再启动）")
            return
        }

        update(30, "纪行")
        if (tapText("纪行")) {
            sleep(1500)
            if (tapText("一键领取", timeoutMs = 3000)) {
                result.add("纪行已领取")
                dismissReward()
            } else {
                result.add("纪行无可领取")
            }
            back()
        } else {
            result.add("没找到纪行")
        }

        update(60, "每日委托")
        if (openMenu() && tapText("冒险之证")) {
            sleep(1500)
            if (tapText("委托")) {
                sleep(1200)
                if (tapText("领取", exclude = listOf("已领取"), timeoutMs = 3000)) {
                    result.add("委托页已点领取")
                    dismissReward()
                } else {
                    result.add("委托页无可领取")
                }
            } else {
                result.add("没找到委托页")
            }
            back()
        } else {
            result.add("没打开冒险之证")
        }

        update(100, result.joinToString("，"))
    }
}
