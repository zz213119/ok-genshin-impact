package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 自动战斗。序列语法与桌面版一致：数字=切角色，E=元素战技，L=长按战技，Q=元素爆发，A=普通攻击。
 * 按钮坐标已在真机 2800x1260 横屏上逐键点击验证（小地图/普攻/战技/派蒙头像四组全部命中）。
 */
class AutoCombatTask(
    device: DeviceController,
    private val durationMs: Long = 90_000,
    private val combatSequence: String = "1EQ2EQ3EQ4EQ",
    private val stopWhen: (() -> Boolean)? = null
) : BaseTask(device) {

    override val name: String = "自动战斗"

    private fun buttonRatio(token: Char): Pair<Float, Float>? = when (token) {
        'A' -> 0.780f to 0.728f
        'E', 'L' -> 0.730f to 0.633f
        'Q' -> 0.623f to 0.617f
        'F' -> 0.915f to 0.711f
        '1', '2', '3', '4' -> 0.895f to (0.189f + (token - '1') * 0.111f)
        else -> null
    }

    override fun run() {
        if (!requirePrivileged()) return
        update(0, "开始自动战斗：$combatSequence")
        val deadline = System.currentTimeMillis() + durationMs
        val holdMs = cfg.combatHoldMs.toLong()
        val seq = combatSequence.uppercase().filter { !it.isWhitespace() }
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            // 先抓帧：grabFrame 会把真实帧尺寸同步到 InputDispatcher，横竖屏判断依赖它
            val probe = device.grabFrame()
            val portrait = InputDispatcher.screenWidth <= InputDispatcher.screenHeight
            val fg = device.gameInForeground()
            probe?.release()
            if (portrait || !fg) {
                if (portrait) update(0, "等待横屏（当前 ${InputDispatcher.screenWidth}x${InputDispatcher.screenHeight}）")
                else update(0, "等待游戏回到前台")
                sleep(800)
                continue
            }
            for (ch in seq) {
                if (System.currentTimeMillis() >= deadline || isCancelled()) break
                val (rx, ry) = buttonRatio(ch) ?: continue
                tapRatio(rx, ry, if (ch == 'L') 600L else holdMs.coerceAtLeast(30))
                sleep(cfg.clickDelayMs.toLong())
            }
            if (stopWhen?.invoke() == true) break
            sleep(150)
        }
        update(100, "自动战斗结束")
    }
}
