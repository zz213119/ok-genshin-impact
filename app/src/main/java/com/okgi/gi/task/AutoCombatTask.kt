package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher

/**
 * 自动战斗：对应 OK-GI 的 AutoCombatTask。
 * 手游强制横屏，按钮坐标以长边/短边归一，横竖屏都不会错位。
 * 序列语法与桌面版一致：数字=切角色，E=元素战技（L=长按），Q=元素爆发，A=普通攻击。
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
        val longSide = maxOf(w, h)
        val shortSide = minOf(w, h)
        val landscape = w > h
        return when (token) {
            'A' -> Triple(longSide * 0.885f, shortSide * 0.815f, false)
            'E' -> Triple(longSide * 0.800f, shortSide * 0.870f, false)
            'L' -> Triple(longSide * 0.800f, shortSide * 0.870f, true)
            'Q' -> Triple(longSide * 0.930f, shortSide * 0.560f, false)
            'F' -> Triple(longSide * 0.620f, shortSide * 0.900f, false)
            '1', '2', '3', '4' -> {
                val idx = token - '1'
                if (landscape) {
                    Triple(shortSide * 0.085f, longSide * (0.585f + idx * 0.080f), false)
                } else {
                    Triple(longSide * (0.060f + idx * 0.075f), shortSide * 0.560f, false)
                }
            }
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