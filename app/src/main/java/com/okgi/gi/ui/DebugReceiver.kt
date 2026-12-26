package com.okgi.gi.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.okgi.gi.core.DeviceController
import com.okgi.gi.core.LogBus
import com.okgi.gi.core.RawScreencap
import com.okgi.gi.core.VirtualScreen
import com.okgi.gi.input.InputDispatcher
import com.okgi.gi.shizuku.ShizukuBridge
import java.io.File

/**
 * 调试用广播入口，让外部（adb / shell）无需操作界面即可驱动虚拟屏。
 *
 *   adb shell am broadcast -a com.okgi.gi.DEBUG --es cmd on      启动虚拟屏
 *   adb shell am broadcast -a com.okgi.gi.DEBUG --es cmd cap     抓一帧并报告亮度/尺寸
 *   adb shell am broadcast -a com.okgi.gi.DEBUG --es cmd off     关闭虚拟屏（含杀游戏）
 *   adb shell am broadcast -a com.okgi.gi.DEBUG --es cmd tap --ei x 100 --ei y 100
 *
 * 不受 exported=false 限制：用 dynamically registered receiver 由 App 自己注册，
 * 只有 shell/root（同 uid 或 root）能发，普通第三方应用发不进来。
 */
/**
 * 由 MainActivity 实现的宿主接口。
 *
 * 必须放在类顶层，不能放进 companion object：
 * 放进 companion 里会变成 DebugReceiver.Companion.Host，
 * 外部写 DebugReceiver.Host 无法解析（Kotlin 不会穿透 companion 找嵌套类型）。
 */
interface DebugHost {
    fun debugStartVirtualScreen()
    fun debugCloseVirtualScreen()
    fun debugContext(): Context
}

class DebugReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION = "com.okgi.gi.DEBUG"
        const val TAG = "OKGI/Debug"

        /** 由 MainActivity 在 onResume 时注入 */
        @Volatile
        var host: DebugHost? = null
    }

    override fun onReceive(context: Context, intent: Intent) {
        val cmd = intent.getStringExtra("cmd") ?: return
        LogBus.i(TAG, "收到调试命令: $cmd")

        when (cmd) {
            "on" -> {
                val h = host
                if (h == null) {
                    LogBus.w(TAG, "on: App 界面未在前台，无法挂载预览 Surface")
                    return
                }
                h.debugStartVirtualScreen()
            }

            "off" -> {
                host?.debugCloseVirtualScreen()
                LogBus.i(TAG, "off: 已请求关闭")
            }

            "cap" -> capOnce(context)

            "tap" -> {
                val x = intent.getIntExtra("x", -1)
                val y = intent.getIntExtra("y", -1)
                if (x < 0 || y < 0) {
                    LogBus.w(TAG, "tap: 缺少 x/y")
                    return
                }
                val d = VirtualScreen.displayId()
                LogBus.i(TAG, "tap ($x,$y) targetDisplay=$d")
                InputDispatcher.tap(x.toFloat(), y.toFloat())
            }

            "info" -> LogBus.i(
                TAG,
                "ready=${VirtualScreen.isReady()} id=${VirtualScreen.displayId()} " +
                    "${VirtualScreen.width()}x${VirtualScreen.height()} " +
                    "preview=${VirtualScreen.hasPreview()} targetDisplay=${InputDispatcher.targetDisplayId}"
            )

            else -> LogBus.w(TAG, "未知命令: $cmd")
        }
    }

    /**
     * 抓一帧，报告尺寸与亮度均值，并落盘 PNG 供外部检查。
     * 这是「渲染链 + 抓帧链是否通」的判定依据：
     *  - 抓到帧且亮度 > 6：链路正常
     *  - 抓到帧但亮度 <= 6：抓帧函数返回了数据但画面是黑的（虚拟屏未合成）
     *  - 抓不到帧：ImageReader 无输出
     */
    private fun capOnce(context: Context) {
        if (!VirtualScreen.isReady()) {
            LogBus.w(TAG, "cap: 虚拟屏未启动")
            return
        }
        val t0 = System.currentTimeMillis()
        val bytes = VirtualScreen.grabRawBytes()
        val cost = System.currentTimeMillis() - t0
        if (bytes == null) {
            LogBus.w(TAG, "cap: 抓帧失败（无数据）耗时 ${cost}ms")
            return
        }
        val frame = RawScreencap.decode(bytes)
        if (frame == null) {
            LogBus.w(TAG, "cap: 解码失败，${bytes.size} 字节")
            return
        }
        val mean = runCatching {
            val m = org.opencv.core.Core.mean(frame.mat)
            (m.`val`[0] + m.`val`[1] + m.`val`[2]) / 3.0
        }.getOrDefault(-1.0)

        val dir = context.getExternalFilesDir("shots")?.absolutePath ?: context.cacheDir.absolutePath
        File(dir).mkdirs()
        val path = "$dir/vcap_${System.currentTimeMillis()}.png"
        val saved = runCatching { org.opencv.imgcodecs.Imgcodecs.imwrite(path, frame.mat) }
            .getOrDefault(false)

        LogBus.i(
            TAG,
            "cap: OK ${frame.width}x${frame.height} 亮度=%.1f 耗时=${cost}ms 保存=$saved $path".format(mean)
        )
        frame.release()
    }
}
