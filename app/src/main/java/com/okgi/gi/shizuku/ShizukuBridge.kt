package com.okgi.gi.shizuku

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.okgi.gi.BuildConfig
import com.okgi.gi.core.LogBus
import com.okgi.gi.touch.ITouchService
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object ShizukuBridge {

    enum class Mode { NONE, SHIZUKU, ROOT }

    @Volatile
    var mode: Mode = Mode.NONE
        private set

    @Volatile
    private var service: ITouchService? = null

    @Volatile
    var suAvailable: Boolean = false
        private set

    private val bounded = AtomicBoolean(false)
    private val version = AtomicInteger(1)
    private var latch: CountDownLatch = CountDownLatch(1)

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ShellService::class.java.name))
            .daemon(false)
            .processNameSuffix("okgi")
            .debuggable(false)
            .version(version.get())
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            LogBus.i("Shizuku", "user service connected")
            service = binder?.let { ITouchService.Stub.asInterface(it) }
            mode = Mode.SHIZUKU
            latch.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            LogBus.w("Shizuku", "user service disconnected")
            service = null
        }
    }

    fun isShizukuAlive(): Boolean = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

    fun hasShizukuPermission(): Boolean = runCatching {
        if (!isShizukuAlive()) return@runCatching false
        if (Shizuku.isPreV11()) return@runCatching true
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    fun requestShizukuPermission(code: Int = 1001): Boolean = runCatching {
        if (!isShizukuAlive()) return@runCatching false
        if (hasShizukuPermission()) return@runCatching true
        Shizuku.requestPermission(code)
        true
    }.getOrDefault(false)

    fun detectSu(): Boolean {
        val paths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
            "/system/sbin/su", "/vendor/bin/su", "/debug_ramdisk/su"
        )
        for (p in paths) {
            if (java.io.File(p).exists()) {
                suAvailable = true
                return true
            }
        }
        val w = runCatching {
            val proc = ProcessBuilder("sh", "-c", "command -v su").redirectErrorStream(true).start()
            proc.waitFor(2, TimeUnit.SECONDS)
            val out = proc.inputStream.bufferedReader().readText().trim()
            proc.destroy()
            out
        }.getOrDefault("")
        suAvailable = w.isNotEmpty() && w != "su"
        return suAvailable
    }

    /**
     * 绑定 Shizuku 用户服务；失败时尝试 root 直接执行 su（shell 模式）。
     */
    fun connect(timeoutMs: Long = 8000): Mode {
        if (service != null) {
            mode = if (mode == Mode.NONE) Mode.SHIZUKU else mode
            return mode
        }
        if (isShizukuAlive() && hasShizukuPermission()) {
            val l = CountDownLatch(1)
            latch = l
            try {
                Shizuku.bindUserService(userServiceArgs, connection)
                val ok = latch.await(timeoutMs, TimeUnit.MILLISECONDS)
                if (ok && service != null) {
                    mode = Mode.SHIZUKU
                    LogBus.i("Shizuku", "shizuku mode ready")
                    return mode
                }
            } catch (t: Throwable) {
                LogBus.w("Shizuku", "bindUserService failed: ${t.message}")
            }
        }
        if (detectSu()) {
            mode = Mode.ROOT
            LogBus.i("Root", "su detected, root shell mode ready")
            return mode
        }
        mode = Mode.NONE
        LogBus.w("Shizuku", "no shizuku permission and no root")
        return Mode.NONE
    }

    fun touchService(): ITouchService? = service

    fun shell(command: String): String {
        val svc = service
        if (svc != null) return runCatching { svc.shell(command) }.getOrDefault("")
        if (suAvailable) {
            return runCatching {
                val proc = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText()
                proc.waitFor(10, TimeUnit.SECONDS)
                proc.destroy()
                out
            }.getOrDefault("")
        }
        return ""
    }

    fun reset() {
        runCatching {
            if (!Shizuku.isPreV11()) Shizuku.unbindUserService(userServiceArgs, connection, true)
        }
        service = null
        mode = Mode.NONE
    }
}