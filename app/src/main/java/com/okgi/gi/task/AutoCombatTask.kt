package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 自动战斗。序列语法与桌面版一致：数字=切角色，E=元素战技，L=长按战技，Q=元素爆发，A=普通攻击。
 * 按钮坐标是横屏下的估计值（比例），需按真机战斗截图校准。
 */
class AutoCombatTask(
    device: DeviceController,
    private val durationMs: Long = 90_000,
    private val combatSequence: String = "1EQ2EQ3EQ4EQ",
    private val stopWhen: (() -> Boolean)? = null
) : BaseTask(device) {

    override val name: String = "自动战斗"

    private fun buttonRatio(token: Char): Pair<Float, Float>? = when (token) {
        'A' -> 0.885f to 0.815f
        'E', 'L' -> 0.800f to 0.870f
        'Q' -> 0.930f to 0.700f
        'F' -> 0.620f to 0.550f
        '1', '2', '3', '4' -> 0.915f to (0.255f + (token - '1') * 0.105f)
        else -> null
    }

    override fun run() {
        if (!requirePrivileged()) return
        update(0, "开始自动战斗：$combatSequence")
        val deadline = System.currentTimeMillis() + durationMs
        val holdMs = cfg.combatHoldMs.toLong()
        val seq = combatSequence.uppercase().filter { !it.isWhitespace() }
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            if (InputDispatcher.screenWidth <= InputDispatcher.screenHeight || !device.gameInForeground()) {
                sleep(1000)
                device.grabFrame()?.release()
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
