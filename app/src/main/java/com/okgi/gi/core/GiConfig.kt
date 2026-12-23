package com.okgi.gi.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

class GiConfig private constructor(private val sp: SharedPreferences) {

    private fun f(key: String, def: Float) = sp.getFloat(key, def)
    private fun putF(key: String, v: Float) {
        sp.edit().putFloat(key, v).apply()
    }

    private fun i(key: String, def: Int) = sp.getInt(key, def)
    private fun putI(key: String, v: Int) {
        sp.edit().putInt(key, v).apply()
    }

    private fun b(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun putB(key: String, v: Boolean) {
        sp.edit().putBoolean(key, v).apply()
    }

    private fun s(key: String, def: String) = sp.getString(key, def) ?: def
    private fun putS(key: String, v: String) {
        sp.edit().putString(key, v).apply()
    }

    var templateThreshold: Double
        get() = f(KEY_THRESHOLD, 0.80f).toDouble()
        set(v) {
            putF(KEY_THRESHOLD, v.toFloat())
        }

    var uiScaleFactor: Double
        get() = f(KEY_UI_SCALE, 0f).toDouble()
        set(v) {
            putF(KEY_UI_SCALE, v.toFloat())
        }

    var clickDelayMs: Int
        get() = i(KEY_CLICK_DELAY, 120)
        set(v) {
            putI(KEY_CLICK_DELAY, v)
        }

    var actionTimeoutMs: Int
        get() = i(KEY_ACTION_TIMEOUT, 3000)
        set(v) {
            putI(KEY_ACTION_TIMEOUT, v)
        }

    var loopIntervalMs: Int
        get() = i(KEY_LOOP_INTERVAL, 400)
        set(v) {
            putI(KEY_LOOP_INTERVAL, v)
        }

    var captureMode: String
        get() = s(KEY_CAPTURE, CAPTURE_AUTO)
        set(v) {
            putS(KEY_CAPTURE, v)
        }

    var inputMode: String
        get() = s(KEY_INPUT, INPUT_AUTO)
        set(v) {
            putS(KEY_INPUT, v)
        }

    var combatSequence: String
        get() = s(KEY_COMBAT, "1EQ2EQ3EQ4EQ")
        set(v) {
            putS(KEY_COMBAT, v)
        }

    var combatHoldMs: Int
        get() = i(KEY_COMBAT_HOLD, 60)
        set(v) {
            putI(KEY_COMBAT_HOLD, v)
        }

    var dungeonName: String
        get() = s(KEY_DUNGEON, "圣遗物秘境")
        set(v) {
            putS(KEY_DUNGEON, v)
        }

    var dungeonRuns: Int
        get() = i(KEY_DUNGEON_RUNS, 4)
        set(v) {
            putI(KEY_DUNGEON_RUNS, v)
        }

    var doubleResin: Boolean
        get() = b(KEY_DOUBLE_RESIN, false)
        set(v) {
            putB(KEY_DOUBLE_RESIN, v)
        }

    var enableAutoPick: Boolean
        get() = b(KEY_AUTO_PICK, true)
        set(v) {
            putB(KEY_AUTO_PICK, v)
        }

    var enableAutoDialog: Boolean
        get() = b(KEY_AUTO_DIALOG, true)
        set(v) {
            putB(KEY_AUTO_DIALOG, v)
        }

    var enableAutoCombat: Boolean
        get() = b(KEY_AUTO_COMBAT, true)
        set(v) {
            putB(KEY_AUTO_COMBAT, v)
        }

    var useYolo: Boolean
        get() = b(KEY_YOLO, true)
        set(v) {
            putB(KEY_YOLO, v)
        }

    var gamePackage: String
        get() = s(KEY_GAME_PKG, "com.miHoYo.Yuanshen")
        set(v) {
            putS(KEY_GAME_PKG, v)
        }

    /**
     * 虚拟屏分辨率预设。默认 720p。
     * 取值 480 / 720 / 1080，对应高 480/720/1080，宽按 20:9 计算并向下对齐到偶数。
     * 手机端 1080p 虚拟屏意义有限（原神本身转译开销大），但给到用户选择权。
     */
    var vscreenHeight: Int
        get() = i(KEY_VSCREEN_H, 720)
        set(v) {
            putI(KEY_VSCREEN_H, v)
        }

    /** 按预设算出虚拟屏宽高（保持 20:9，宽高均对齐到偶数，避免行跨距异常） */
    fun vscreenSize(): Pair<Int, Int> {
        val h = when (vscreenHeight) {
            480 -> 480
            1080 -> 1080
            else -> 720
        }
        var w = (h * 20 / 9)
        w = w - (w % 2)
        return Pair(w, h)
    }

    var normalAttackX: Float
        get() = f(KEY_ATTACK_X, 0.865f)
        set(v) {
            putF(KEY_ATTACK_X, v)
        }

    var normalAttackY: Float
        get() = f(KEY_ATTACK_Y, 0.815f)
        set(v) {
            putF(KEY_ATTACK_Y, v)
        }

    var dashX: Float
        get() = f(KEY_DASH_X, 0.775f)
        set(v) {
            putF(KEY_DASH_X, v)
        }

    var dashY: Float
        get() = f(KEY_DASH_Y, 0.855f)
        set(v) {
            putF(KEY_DASH_Y, v)
        }

    fun exportJson(): String {
        val o = JSONObject()
        o.put("templateThreshold", templateThreshold)
        o.put("uiScaleFactor", uiScaleFactor)
        o.put("clickDelayMs", clickDelayMs)
        o.put("captureMode", captureMode)
        o.put("inputMode", inputMode)
        o.put("combatSequence", combatSequence)
        o.put("dungeonName", dungeonName)
        o.put("dungeonRuns", dungeonRuns)
        o.put("doubleResin", doubleResin)
        o.put("useYolo", useYolo)
        o.put("vscreenHeight", vscreenHeight)
        return o.toString(2)
    }

    companion object {
        private const val SP_NAME = "okgi_config"
        const val CAPTURE_AUTO = "auto"
        const val CAPTURE_PROJECTION = "projection"
        const val CAPTURE_SHIZUKU = "shizuku"
        const val CAPTURE_ROOT = "root"
        const val INPUT_AUTO = "auto"
        const val INPUT_SHIZUKU = "shizuku"
        const val INPUT_ROOT_BINDER = "root_binder"
        const val INPUT_ROOT_SHELL = "root_shell"

        private const val KEY_THRESHOLD = "threshold"
        private const val KEY_UI_SCALE = "ui_scale"
        private const val KEY_CLICK_DELAY = "click_delay"
        private const val KEY_ACTION_TIMEOUT = "action_timeout"
        private const val KEY_LOOP_INTERVAL = "loop_interval"
        private const val KEY_CAPTURE = "capture_mode"
        private const val KEY_INPUT = "input_mode"
        private const val KEY_COMBAT = "combat_seq"
        private const val KEY_COMBAT_HOLD = "combat_hold"
        private const val KEY_DUNGEON = "dungeon_name"
        private const val KEY_DUNGEON_RUNS = "dungeon_runs"
        private const val KEY_DOUBLE_RESIN = "double_resin"
        private const val KEY_AUTO_PICK = "auto_pick"
        private const val KEY_AUTO_DIALOG = "auto_dialog"
        private const val KEY_AUTO_COMBAT = "auto_combat"
        private const val KEY_YOLO = "use_yolo"
        private const val KEY_GAME_PKG = "game_package"
        private const val KEY_VSCREEN_H = "vscreen_height"
        private const val KEY_ATTACK_X = "attack_x"
        private const val KEY_ATTACK_Y = "attack_y"
        private const val KEY_DASH_X = "dash_x"
        private const val KEY_DASH_Y = "dash_y"

        @Volatile
        private var instance: GiConfig? = null

        fun init(context: Context) {
            if (instance == null) {
                synchronized(GiConfig::class.java) {
                    if (instance == null) {
                        instance = GiConfig(
                            context.applicationContext.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)
                        )
                    }
                }
            }
        }

        fun get(): GiConfig = instance ?: error("GiConfig not initialized")
    }
}