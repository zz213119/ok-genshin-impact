package com.okgi.gi.task

import com.okgi.gi.core.DeviceController
import com.okgi.gi.input.InputDispatcher
import com.okgi.gi.vision.TemplateLibrary

/**
 * 任务调度器：顺序执行，对应 OK-GI 的「一条龙」。
 * 与桌面版一致：AutoLogin → AutoDialog(可跳过) → AutoPick → Daily → Dungeon。
 */
object TaskRunner {

    interface Callback {
        fun onProgress(taskName: String, progress: Int, text: String)
        fun onLog(msg: String)
        fun onFinish(success: Boolean, summary: String)
    }

    @Volatile
    private var current: BaseTask? = null

    @Volatile
    var running: Boolean = false
        private set

    fun stop() {
        current?.cancel()
    }

    fun runChain(device: DeviceController, cb: Callback) {
        if (running) {
            cb.onFinish(false, "已有任务在运行")
            return
        }
        running = true
        var success = true
        val summary = StringBuilder()
        try {
            TemplateLibrary.load()
            val cfg = com.okgi.gi.core.GiConfig.get()
            val chain = ArrayList<Pair<String, BaseTask>>()

            if (cfg.enableAutoDialog) chain.add("自动剧情" to AutoDialogTask(device, 120_000))
            if (cfg.enableAutoPick) chain.add("自动拾取" to AutoPickTask(device, 90_000))
            chain.add("每日一条龙" to DailyTask(device))
            chain.add("秘境一条龙" to DungeonTask(device, cfg.dungeonRuns, cfg.doubleResin))

            for ((label, task) in chain) {
                if (!running) break
                current = task
                cb.onLog("===== 开始 $label =====")
                task.run()
                summary.append(label).append("：").append(task.statusText).append('\n')
                cb.onLog("===== 结束 $label：${task.statusText} =====")
            }
        } catch (t: Throwable) {
            success = false
            cb.onLog("任务异常：${t.javaClass.simpleName} ${t.message}")
        } finally {
            current = null
            running = false
            cb.onFinish(success, summary.toString().trim())
        }
    }

    fun runSingle(device: DeviceController, task: BaseTask, cb: Callback) {
        if (running) {
            cb.onFinish(false, "已有任务在运行")
            return
        }
        running = true
        var success = true
        try {
            TemplateLibrary.load()
            current = task
            cb.onLog("===== 开始 ${task.name} =====")
            task.run()
        } catch (t: Throwable) {
            success = false
            cb.onLog("任务异常：${t.javaClass.simpleName} ${t.message}")
        } finally {
            current = null
            running = false
            cb.onFinish(success, task.statusText)
        }
    }
}