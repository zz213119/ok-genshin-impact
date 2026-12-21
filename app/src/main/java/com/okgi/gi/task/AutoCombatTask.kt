package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 自动战斗：对应 OK-GI 的 AutoCombatTask。
 * 手游端没有键盘，改为点击屏幕右侧的技能/攻击按钮序列。
 * 序列语法与桌面版一致：数字=切角色，E=元素战技（L=长按），Q=元素爆发，A=普通攻击。
 * 手机端映射：每一次「技能」= 点按对应按钮坐标。
 */
class AutoCombatTask(
    device: DeviceController,
    private val durationMs: Long = 90_000,
    private val combatSequence: String = "1EQ2EQ3EQ4EQ"
) : BaseTask(device) {

    override val name: String = "自动战斗"

    private fun buttonPoint(token: Char): Triple<Float, Float, Boolean> {
        val w = InputDispatcher.screenWidth.toFloat()
        val h = InputDispatcher.screenHeight.toFloat()
        return when (token) {
            'A' -> Triple(w * 0.865f, h * 0.815f, false)
            'E' -> Triple(w * 0.775f, h * 0.855f, false)
            'L' -> Triple(w * 0.775f, h * 0.855f, true)
            'Q' -> Triple(w * 0.925f, h * 0.905f, false)
            'F' -> Triple(w * 0.585f, h * 0.900f, false)
            '1', '2', '3', '4' -> {
                val idx = token - '1'
                Triple(w * (0.055f + idx * 0.075f), h * 0.055f, false)
            }
            ' ' -> Triple(0f, 0f, false)
            else -> Triple(0f, 0f, false)
        }
    }

    override fun run() {
        if (!requirePrivileged()) return
        update(0, "开始自动战斗：$combatSequence")
        val deadline = System.currentTimeMillis() + durationMs
        val holdMs = cfg.combatHoldMs.toLong()
        val seq = combatSequence.filter { !it.isWhitespace() }
        while (System.currentTimeMillis() < deadline && !isCancelled()) {
            for (ch in seq) {
                if (System.currentTimeMillis() >= deadline || isCancelled()) break
                val (x, y, long) = buttonPoint(ch)
                if (x <= 0f || y <= 0f) continue
                if (long) {
                    InputDispatcher.longPress(x, y, holdMs.coerceAtLeast(300))
                } else {
                    InputDispatcher.tap(x, y, holdMs.coerceAtLeast(30))
                }
                sleep(cfg.clickDelayMs.toLong())
            }
            sleep(150)
        }
        update(100, "自动战斗结束")
    }
}