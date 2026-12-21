package com.okgi.gi.core

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

class GiConfig private constructor(private val sp: SharedPreferences) {

    var templateThreshold: Double
        get() = sp.getFloat(KEY_THRESHOLD, 0.80f).toDouble()
        set(v) = sp.edit().putFloat(KEY_THRESHOLD, v.toFloat()).apply()

    var uiScaleFactor: Double
        get() = sp.getFloat(KEY_UI_SCALE, 0f).toDouble()
        set(v) = sp.edit().putFloat(KEY_UI_SCALE, v.toFloat()).apply()

    var clickDelayMs: Int
        get() = sp.getInt(KEY_CLICK_DELAY, 120)
        set(v) = sp.edit().putInt(KEY_CLICK_DELAY, v).apply()

    var actionTimeoutMs: Int
        get() = sp.getInt(KEY_ACTION_TIMEOUT, 3000)
        set(v) = sp.edit().putInt(KEY_ACTION_TIMEOUT, v).apply()

    var loopIntervalMs: Int
        get() = sp.getInt(KEY_LOOP_INTERVAL, 400)
        set(v) = sp.edit().putInt(KEY_LOOP_INTERVAL, v).apply()

    var captureMode: String
        get() = sp.getString(KEY_CAPTURE, CAPTURE_AUTO) ?: CAPTURE_AUTO
        set(v) = sp.edit().putString(KEY_CAPTURE, v).apply()

    var inputMode: String
        get() = sp.getString(KEY_INPUT, INPUT_AUTO) ?: INPUT_AUTO
        set(v) = sp.edit().putString(KEY_INPUT, v).apply()

    var combatSequence: String
        get() = sp.getString(KEY_COMBAT, "1EQ2EQ3EQ4EQ") ?: "1EQ2EQ3EQ4EQ"
        set(v) = sp.edit().putString(KEY_COMBAT, v).apply()

    var combatHoldMs: Int
        get() = sp.getInt(KEY_COMBAT_HOLD, 60)
        set(v) = sp.edit().putInt(KEY_COMBAT_HOLD, v).apply()

    var dungeonName: String
        get() = sp.getString(KEY_DUNGEON, "圣遗物秘境") ?: "圣遗物秘境"
        set(v) = sp.edit().putString(KEY_DUNGEON, v).apply()

    var dungeonRuns: Int
        get() = sp.getInt(KEY_DUNGEON_RUNS, 4)
        set(v) = sp.edit().putInt(KEY_DUNGEON_RUNS, v).apply()

    var doubleResin: Boolean
        get() = sp.getBoolean(KEY_DOUBLE_RESIN, true)
        set(v) = sp.edit().putBoolean(KEY_DOUBLE_RESIN, v).apply()

    var enableAutoPick: Boolean
        get() = sp.getBoolean(KEY_AUTO_PICK, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_PICK, v).apply()

    var enableAutoDialog: Boolean
        get() = sp.getBoolean(KEY_AUTO_DIALOG, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_DIALOG, v).apply()

    var enableAutoCombat: Boolean
        get() = sp.getBoolean(KEY_AUTO_COMBAT, true)
        set(v) = sp.edit().putBoolean(KEY_AUTO_COMBAT, v).apply()

    var useYolo: Boolean
        get() = sp.getBoolean(KEY_YOLO, true)
        set(v) = sp.edit().putBoolean(KEY_YOLO, v).apply()

    var gamePackage: String
        get() = sp.getString(KEY_GAME_PKG, "com.miHoYo.Yuanshen") ?: "com.miHoYo.Yuanshen"
        set(v) = sp.edit().putString(KEY_GAME_PKG, v).apply()

    var normalAttackX: Float
        get() = sp.getFloat(KEY_ATTACK_X, 0.865f)
        set(v) = sp.edit().putFloat(KEY_ATTACK_X, v).apply()

    var normalAttackY: Float
        get() = sp.getFloat(KEY_ATTACK_Y, 0.815f)
        set(v) = sp.edit().putFloat(KEY_ATTACK_Y, v).apply()

    var dashX: Float
        get() = sp.getFloat(KEY_DASH_X, 0.775f)
        set(v) = sp.edit().putFloat(KEY_DASH_X, v).apply()

    var dashY: Float
        get() = sp.edit().putFloat(KEY_DASH_Y, 0.855f)
        set(v) = sp.edit().putFloat(KEY_DASH_Y, v).apply()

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
                        instance = GiConfig(context.applicationContext.getSharedPreferences(SP_NAME, Context.MODE_PRIVATE))
                    }
                }
            }
        }

        fun get(): GiConfig = instance ?: error("GiConfig not initialized")
    }
}