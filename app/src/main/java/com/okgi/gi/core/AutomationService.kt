package com.okgi.gi.core

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.okgi.gi.task.TaskRunner
import com.okgi.gi.ui.MainActivity

class AutomationService : Service() {

    companion object {
        const val CHANNEL = "okgi_run"
        const val NOTIF_ID = 4711
        const val ACTION_START = "com.okgi.gi.START"
        const val ACTION_STOP = "com.okgi.gi.STOP"

        @Volatile
        var instance: AutomationService? = null
            private set
    }

    private var device: DeviceController? = null

    private val runnerCallback = object : TaskRunner.Callback {
        override fun onProgress(taskName: String, progress: Int, text: String) {
            LogBus.i(taskName, "[$progress] $text")
            updateNotification("$taskName $progress%", text)
        }

        override fun onLog(msg: String) {
            LogBus.i("Runner", msg)
        }

        override fun onFinish(success: Boolean, summary: String) {
            LogBus.i("Runner", "完成 success=$success $summary")
            updateNotification(if (success) "任务完成" else "任务结束", summary.take(80))
            runCatching { stopSelf() }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel()
        startForegroundCompat("初始化中", "正在准备识别环境")
        device = DeviceController(this).also {
            it.prepareTemplates()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                TaskRunner.stop()
                if (TaskRunner.running) {
                    updateNotification("正在停止", "等待当前动作结束")
                } else {
                    stopSelf()
                }
                return START_NOT_STICKY
            }
            else -> {
                val d = device
                if (d == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }
                updateNotification("运行中", "识别模板与模型")
                Thread({
                    if (!d.yoloReady()) d.prepareYolo()
                    val ok = d.usePrivilegedShell() || d.useProjection()
                    if (!ok) {
                        LogBus.e("Service", "没有可用后端（Shizuku / root / MediaProjection）")
                        updateNotification("缺少权限", "请在主页授权 Shizuku 或 root")
                        runCatching { stopSelf() }
                        return@Thread
                    }
                    TaskRunner.runChain(d, runnerCallback)
                }, "okgi-runner").start()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        TaskRunner.stop()
        device?.shutdown()
        device = null
        instance = null
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL) == null) {
            val ch = NotificationChannel(CHANNEL, "自动化运行", NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotification(title: String, text: String): Notification {
        val intent = Intent(this, MainActivity::class.java)
        val pi = PendingIntent.getActivity(
            this, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, AutomationService::class.java).setAction(ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_menu_compass)
            .setOngoing(true)
            .setContentIntent(pi)
            .addAction(
                Notification.Action.Builder(
                    null, "停止", stopPi
                ).build()
            )
            .build()
    }

    private fun startForegroundCompat(title: String, text: String) {
        val n = buildNotification(title, text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    private fun updateNotification(title: String, text: String) {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIF_ID, buildNotification(title, text))
        }
    }
}