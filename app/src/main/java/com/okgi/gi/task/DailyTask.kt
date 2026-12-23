package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 每日领取：纪行 → 冒险之证委托页。每一步都确认文字，对不上就停。
 * 邮件（图标无文字）和派遣（需要走到凯瑟琳处）尚未实现。
 */
class DailyTask(device: DeviceController) : BaseTask(device) {

    override val name: String = "每日领取"

    /**
     * 打开派蒙菜单；若用户已手动打开也直接返回 true。
     *
     * 坐标基准随分辨率变化：派蒙头像在原神 UI 里是固定比例位置，
     * tapRatio 会用当前注入目标坐标系换算，所以 480p/720p/1080p 都适用。
     * 旧实现只点一次就等文字，虚拟屏刚建好时画面可能还没渲染出来，
     * 第一帧是黑的，点击和识别都会失败 —— 这里加「先抓一帧确认画面非黑」。
     */
    private fun openMenu(): Boolean {
        if (findText("冒险之证", "纪行") != null) return true

        // 先确认能抓到非黑画面；黑屏时点击没有意义
        var tries = 0
        var ready = false
        while (tries < 6) {
            tries++
            val f = device.grabFrame()
            if (f == null) {
                sleep(600)
                continue
            }
            val mean = runCatching {
                val m = org.opencv.core.Core.mean(f.mat)
                (m.`val`[0] + m.`val`[1] + m.`val`[2]) / 3.0
            }.getOrDefault(0.0)
            f.release()
            if (mean > 6.0) {
                ready = true
                break
            }
            log("画面还是黑的（均值 %.1f），等虚拟屏渲染".format(mean))
            sleep(800)
        }
        if (!ready) {
            warn("虚拟屏画面始终为黑，无法操作")
            return false
        }

        // 点派蒙头像，最多重试 2 次
        var attempt = 0
        while (attempt < 2) {
            attempt++
            tapRatio(0.055f, 0.042f)
            if (waitText("冒险之证", "纪行", timeoutMs = 4500) != null) return true
            log("第 $attempt 次点派蒙头像没打开菜单，重试")
            sleep(600)
        }
        return false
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
