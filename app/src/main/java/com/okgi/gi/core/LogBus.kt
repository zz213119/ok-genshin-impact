package com.okgi.gi.core

import android.os.Handler
import android.os.Looper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

object LogBus {

    data class Line(val time: Long, val level: String, val tag: String, val msg: String) {
        fun format(): String {
            val ts = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(time))
            return "$ts $level/$tag: $msg"
        }
    }

    interface Listener {
        fun onLog(line: Line)
    }

    private const val MAX = 600
    private val lines = ArrayList<Line>(MAX)
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())

    @Synchronized
    fun add(level: String, tag: String, msg: String) {
        val line = Line(System.currentTimeMillis(), level, tag, msg)
        lines.add(line)
        while (lines.size > MAX) lines.removeAt(0)
        android.util.Log.println(
            when (level) {
                "E" -> android.util.Log.ERROR
                "W" -> android.util.Log.WARN
                "D" -> android.util.Log.DEBUG
                else -> android.util.Log.INFO
            },
            "OKGI/$tag", msg
        )
        main.post {
            for (l in listeners) runCatching { l.onLog(line) }
        }
    }

    fun d(tag: String, msg: String) = add("D", tag, msg)
    fun i(tag: String, msg: String) = add("I", tag, msg)
    fun w(tag: String, msg: String) = add("W", tag, msg)
    fun e(tag: String, msg: String) = add("E", tag, msg)

    @Synchronized
    fun snapshot(): List<Line> = ArrayList(lines)

    fun addListener(l: Listener) {
        listeners.add(l)
    }

    fun removeListener(l: Listener) {
        listeners.remove(l)
    }

    @Synchronized
    fun clear() {
        lines.clear()
    }
}