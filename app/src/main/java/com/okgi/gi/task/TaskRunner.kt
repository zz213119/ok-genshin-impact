package com.okgi.gi.task

import com.okgi.gi.core.DeviceController

/** 任务调度器：同一时间只跑一个任务，停止对整条链生效 */
object TaskRunner {

    interface Callback {
        fun onProgress(taskName: String, progress: Int, text: String)
        fun onLog(msg: String)
        fun onFinish(success: Boolean, summary: String)
    }

    @Volatile
    private var current: BaseTask? = null

    @Volatile
    private var stopRequested = false

    @Volatile
    var running: Boolean = false
        private set

    fun stop() {
        stopRequested = true
        current?.cancel()
    }

    /** 一条龙目前只含无需走路的每日领取 */
    fun runChain(device: DeviceController, cb: Callback) {
        execute(device, listOf<BaseTask>(DailyTask(device)), cb)
    }

    fun runSingle(device: DeviceController, task: BaseTask, cb: Callback) {
        execute(device, listOf(task), cb)
    }

    @Synchronized
    private fun claim(): Boolean {
        if (running) return false
        running = true
        stopRequested = false
        return true
    }

    private fun execute(device: DeviceController, tasks: List<BaseTask>, cb: Callback) {
        if (!claim()) {
            cb.onFinish(false, "已有任务在运行")
            return
        }
        var success = true
        val summary = ArrayList<String>()
        try {
            if (!device.prepareOcr()) {
                success = false
                summary.add("OCR 加载失败")
                return
            }
            device.launchGame()
            cb.onLog("5 秒后开始")
            var waited = 0
            while (waited < 5000 && !stopRequested) {
                Thread.sleep(100)
                waited += 100
            }
            for (task in tasks) {
                if (stopRequested) break
                current = task
                if (stopRequested) break
                cb.onLog("===== 开始 ${task.name} =====")
                task.run()
                summary.add("${task.name}：${task.statusText}")
                cb.onLog("===== 结束 ${task.name}：${task.statusText} =====")
            }
        } catch (t: Throwable) {
            success = false
            cb.onLog("任务异常：${t.javaClass.simpleName} ${t.message}")
        } finally {
            current = null
            running = false
            cb.onFinish(success, summary.joinToString("\n"))
        }
    }
}
