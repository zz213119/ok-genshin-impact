package com.okgi.gi.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.okgi.gi.core.AutomationService
import com.okgi.gi.core.DeviceController
import com.okgi.gi.core.GiConfig
import com.okgi.gi.core.LogBus
import com.okgi.gi.core.VirtualScreen
import com.okgi.gi.databinding.ActivityMainBinding
import com.okgi.gi.input.InputDispatcher
import com.okgi.gi.shizuku.ShizukuBridge
import com.okgi.gi.task.AutoCombatTask
import com.okgi.gi.task.AutoDialogTask
import com.okgi.gi.task.AutoPickTask
import com.okgi.gi.task.DailyTask
import com.okgi.gi.task.DungeonTask
import com.okgi.gi.task.TaskRunner
import com.okgi.gi.vision.TemplateLibrary
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity(), LogBus.Listener {

    private lateinit var binding: ActivityMainBinding
    private var device: DeviceController? = null
    /** 虚拟屏预览悬浮窗 */
    private var vsOverlay: VirtualScreenOverlay? = null
    private val logLines = ArrayList<String>()

    private val projectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK && result.data != null) {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mp: MediaProjection? = mgr.getMediaProjection(result.resultCode, result.data!!)
            if (mp != null) {
                val d = device
                if (d != null) {
                    val ok = d.projection.start(mp)
                    d.useProjection()
                    if (ok) {
                        InputDispatcher.screenWidth = d.projection.screenWidth
                        InputDispatcher.screenHeight = d.projection.screenHeight
                    }
                    appendLog(if (ok) "录屏抓屏已启动" else "录屏抓屏启动失败")
                    refreshState()
                }
            }
        } else {
            appendLog("用户取消录屏授权")
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        appendLog("通知权限: $granted")
    }

    private val shizukuPermissionListener = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        appendLog("Shizuku 授权结果 code=$requestCode grant=$grantResult")
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            connectBackend()
        }
        refreshState()
    }

    private val shizukuBinderListener = Shizuku.OnBinderReceivedListener {
        appendLog("Shizuku 服务已就绪")
        refreshState()
    }

    private val shizukuDeadListener = Shizuku.OnBinderDeadListener {
        appendLog("Shizuku 服务断开")
        refreshState()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        registerShizukuListeners()
        setupButtons()
        appendLog("启动完成；模板数=${TemplateLibrary.names().size}")
        binding.btnRefresh.performClick()
    }

    private fun registerShizukuListeners() {
        runCatching {
            Shizuku.addRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.addBinderReceivedListenerSticky(shizukuBinderListener)
            Shizuku.addBinderDeadListener(shizukuDeadListener)
        }.onFailure { appendLog("Shizuku 监听注册失败: ${it.message}") }
    }

    private fun setupButtons() {
        binding.btnRefresh.setOnClickListener { refreshState() }

        binding.btnGrant.setOnClickListener {
            if (ShizukuBridge.isShizukuAlive() && !ShizukuBridge.hasShizukuPermission()) {
                ShizukuBridge.requestShizukuPermission(1001)
            } else {
                connectBackend()
            }
        }

        // 录屏路径缺少 mediaProjection 前台服务，Android 14+ 会崩溃，先隐藏
        if (Build.VERSION.SDK_INT >= 34) {
            binding.btnProjection.visibility = android.view.View.GONE
        }

        binding.btnProjection.setOnClickListener {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mgr.createScreenCaptureIntent())
        }

        binding.btnStart.setOnClickListener {
            withBackend {
                val intent = Intent(this, AutomationService::class.java)
                ContextCompat.startForegroundService(this, intent)
                appendLog("一条龙已启动")
            }
        }

        binding.btnStop.setOnClickListener {
            val intent = Intent(this, AutomationService::class.java).setAction(AutomationService.ACTION_STOP)
            startService(intent)
            appendLog("已请求停止")
        }

        binding.btnPick.setOnClickListener { runSingle("自动拾取") { d -> AutoPickTask(d, 120_000) } }
        binding.btnDialog.setOnClickListener { runSingle("自动剧情") { d -> AutoDialogTask(d, 300_000) } }
        binding.btnCombat.setOnClickListener { runSingle("自动战斗") { d -> AutoCombatTask(d) } }
        binding.btnDaily.setOnClickListener { runSingle("每日一条龙") { d -> DailyTask(d) } }
        binding.btnDungeon.setOnClickListener {
            runSingle("秘境一条龙") { d ->
                DungeonTask(d, GiConfig.get().dungeonRuns, GiConfig.get().doubleResin)
            }
        }

        binding.btnShot.setOnClickListener {
            val d = device
            if (d == null) {
                toast("设备层未就绪")
                return@setOnClickListener
            }
            Thread({
                d.launchGame()
                Thread.sleep(5000)
                val path = shotPath()
                val ok = d.grabToFile(path)
                appendLog(if (ok) "截图已保存：$path" else "截图失败（需 Shizuku/root）")
            }, "okgi-shot").start()
        }

        binding.btnVscreen.setOnClickListener { toggleVirtualScreen() }
        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnTest.setOnClickListener {
            val d = device ?: return@setOnClickListener
            Thread({
                appendLog("=== 自检开始 ===")
                if (ShizukuBridge.connect() == ShizukuBridge.Mode.NONE) {
                    appendLog("  失败：没有 Shizuku / root")
                    return@Thread
                }
                d.usePrivilegedShell()
                val vsOk = VirtualScreen.isReady()
                appendLog("  虚拟屏：${if (vsOk) "就绪 display=${VirtualScreen.displayId()}" else "未启动"}")
                if (!vsOk) {
                    d.launchGame()
                    Thread.sleep(6000)
                } else {
                    InputDispatcher.targetDisplayId = VirtualScreen.displayId()
                    Thread.sleep(800)
                }

                val path = shotPath()
                val f = d.grabFrame()
                if (f == null) {
                    appendLog("  失败：无法抓帧")
                    return@Thread
                }
                appendLog("  帧 ${f.width}x${f.height}")
                runCatching {
                    val mean = org.opencv.core.Core.mean(f.mat)
                    val avg = (mean.`val`[0] + mean.`val`[1] + mean.`val`[2]) / 3.0
                    appendLog("  帧均值 %.1f %s".format(avg, if (avg < 6.0) "（疑似黑屏，虚拟屏可能未成功合成）" else ""))
                }
                if (org.opencv.imgcodecs.Imgcodecs.imwrite(path, f.mat)) appendLog("  截图：$path")

                if (!d.prepareOcr()) {
                    appendLog("  OCR 加载失败")
                    f.release()
                    return@Thread
                }
                val texts = d.recognize(f)
                appendLog("  识别到 ${texts.size} 行（文字 @ 屏幕比例）")
                texts.forEach {
                    val rx = "%.3f".format(it.centerX().toFloat() / f.width)
                    val ry = "%.3f".format(it.centerY().toFloat() / f.height)
                    appendLog("    ${it.text} @ $rx,$ry")
                }
                f.release()
                appendLog("=== 自检结束 ===")
            }, "okgi-selftest").start()
        }
    }

    private fun shotPath(): String {
        val dir = getExternalFilesDir("shots")?.absolutePath ?: cacheDir.absolutePath
        return "$dir/shot_${System.currentTimeMillis()}.png"
    }

    /**
     * 虚拟屏开关。
     *
     * 启动顺序（关键）：
     *  1. 先建预览悬浮窗。SurfaceView 必须在窗口挂上之后才会回调 surfaceCreated，
     *     所以不能「先建虚拟屏再去拿 Surface」。
     *  2. surfaceCreated 回调里拿到 Surface，用它作为渲染目标建虚拟屏
     *     （createWithSurface）。这样画面一出现就在预览窗里，不存在"建了屏却没画面"。
     *  3. 若用户没给悬浮窗权限，退化为 headless 模式：不建预览窗，直接建屏到内部缓冲，
     *     只抓帧、看不见。日志会写清楚当前是哪种模式。
     */
    private fun toggleVirtualScreen() {
        val d = device ?: DeviceController(this).also { device = it }
        val overlay = vsOverlay ?: VirtualScreenOverlay(this).also {
            it.onCloseRequested = { closeVirtualScreen() }
            vsOverlay = it
        }

        if (VirtualScreen.isReady() || overlay.isShowing()) {
            closeVirtualScreen()
            return
        }

        appendLog("=== 启动虚拟屏 ===")
        setVscreenUiRunning(true)

        val dpi = VirtualScreen.DEFAULT_DPI
        val w = VirtualScreen.DEFAULT_WIDTH
        val h = VirtualScreen.DEFAULT_HEIGHT

        // 无悬浮窗权限 -> 纯后台 headless
        if (!overlay.canDrawOverlay()) {
            appendLog("  未授予「显示在其他应用上层」，改用纯后台模式（可抓帧，但看不见画面）")
            appendLog("  需要看画面请授权后再点一次")
            Thread({ startHeadless(d, w, h, dpi) }, "okgi-vscreen").start()
            return
        }

        val shown = overlay.show(
            title = "虚拟屏启动中…",
            widthPx = w,
            heightPx = h,
            reuseDisplayId = -1
        ) { surface ->
            // surfaceCreated 回调：拿到 Surface 才开始建屏
            Thread({ startWithSurface(d, surface, w, h, dpi) }, "okgi-vscreen").start()
        }

        if (!shown) {
            appendLog("  预览窗创建失败：${overlay.lastError ?: "未知原因"}")
            appendLog("  改用纯后台模式")
            Thread({ startHeadless(d, w, h, dpi) }, "okgi-vscreen").start()
        }
    }

    /** 有预览 Surface：虚拟屏直接渲染到这个 Surface */
    private fun startWithSurface(
        d: DeviceController,
        surface: android.view.Surface,
        w: Int,
        h: Int,
        dpi: Int
    ) {
        if (ShizukuBridge.connect() == ShizukuBridge.Mode.NONE) {
            appendLog("  失败：没有 Shizuku / root")
            runOnUiThread { setVscreenUiRunning(false) }
            return
        }
        d.usePrivilegedShell()

        val info = VirtualScreen.createWithSurface(surface, w, h, dpi)
        if (!info.ok) {
            appendLog("  虚拟屏创建失败: ${info.message}")
            runOnUiThread {
                setVscreenUiRunning(false)
                vsOverlay?.hide()
            }
            return
        }

        val id = info.displayId
        InputDispatcher.targetDisplayId = id
        InputDispatcher.screenWidth = w
        InputDispatcher.screenHeight = h
        appendLog("  虚拟屏 display=$id ${w}x$h（预览模式）")

        runOnUiThread {
            vsOverlay?.updateTitle("虚拟屏 $id · ${w}x$h")
        }

        val moved = VirtualScreen.launchGameToVirtual(d.gamePackageList())
        appendLog(if (moved) "  游戏已移入虚拟屏，等加载" else "  游戏未能移入，虚拟屏里会是空屏")

        Thread.sleep(3000)
        runOnUiThread { refreshState() }
    }

    /** 无预览：渲染到内部缓冲，只能抓帧 */
    private fun startHeadless(d: DeviceController, w: Int, h: Int, dpi: Int) {
        if (ShizukuBridge.connect() == ShizukuBridge.Mode.NONE) {
            appendLog("  失败：没有 Shizuku / root")
            runOnUiThread { setVscreenUiRunning(false) }
            return
        }
        d.usePrivilegedShell()

        val info = VirtualScreen.create(w, h, dpi)
        if (!info.ok) {
            appendLog("  虚拟屏创建失败: ${info.message}")
            runOnUiThread { setVscreenUiRunning(false) }
            return
        }

        val id = info.displayId
        InputDispatcher.targetDisplayId = id
        InputDispatcher.screenWidth = w
        InputDispatcher.screenHeight = h
        appendLog("  虚拟屏 display=$id ${w}x$h（后台模式，无画面）")

        val moved = VirtualScreen.launchGameToVirtual(d.gamePackageList())
        appendLog(if (moved) "  游戏已移入虚拟屏，等加载" else "  游戏未能移入，虚拟屏里会是空屏")

        Thread.sleep(3000)
        runOnUiThread { refreshState() }
    }

    /** 关闭虚拟屏：先收预览窗，再销毁虚拟屏，注入目标切回主屏 */
    private fun closeVirtualScreen() {
        appendLog("=== 关闭虚拟屏 ===")
        runCatching { vsOverlay?.hide() }
        InputDispatcher.targetDisplayId = 0
        Thread({
            VirtualScreen.destroy()
            val (sw, sh) = mainScreenSize()
            InputDispatcher.screenWidth = sw
            InputDispatcher.screenHeight = sh
            runOnUiThread {
                setVscreenUiRunning(false)
                refreshState()
            }
            appendLog("  已关闭，注入目标切回主屏 ${sw}x$sh")
        }, "okgi-vscreen-close").start()
    }

    /** 主屏当前尺寸（按 rotation 交换宽高） */
    private fun mainScreenSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val wm = getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val rot = runCatching { wm.defaultDisplay.rotation }.getOrDefault(0)
        val w = dm.widthPixels
        val h = dm.heightPixels
        val rotated = rot == android.view.Surface.ROTATION_90 || rot == android.view.Surface.ROTATION_270
        return if (rotated) Pair(maxOf(w, h), minOf(w, h)) else Pair(minOf(w, h), maxOf(w, h))
    }

    private fun setVscreenUiRunning(running: Boolean) {
        runOnUiThread {
            binding.btnVscreen.text = if (running) "关闭虚拟屏" else "启动虚拟屏"
            binding.btnVscreen.backgroundTintList = android.content.res.ColorStateList.valueOf(
                android.graphics.Color.parseColor(if (running) "#C62828" else "#2E7D32")
            )
        }
    }

    /** 在后台线程连接后端（主线程等待会死锁），成功后回到主线程执行 */
    private fun withBackend(onReady: (DeviceController) -> Unit) {
        val d = device
        if (d == null) {
            toast("设备层未就绪")
            return
        }
        Thread({
            val ok = d.usePrivilegedShell()
            runOnUiThread {
                refreshState()
                if (ok) onReady(d) else toast("需要 Shizuku 或 root")
            }
        }, "okgi-connect").start()
    }

    private fun runSingle(label: String, factory: (DeviceController) -> com.okgi.gi.task.BaseTask) {
        withBackend { d ->
            appendLog("单任务启动：$label")
            Thread({
                TaskRunner.runSingle(d, factory(d), object : TaskRunner.Callback {
                    override fun onProgress(taskName: String, progress: Int, text: String) {
                        runOnUiThread { binding.tvStatus.text = "$taskName $progress% $text" }
                    }

                    override fun onLog(msg: String) {
                        appendLog(msg)
                    }

                    override fun onFinish(success: Boolean, summary: String) {
                        appendLog("[$label] 结束 success=$success $summary")
                        runOnUiThread { binding.tvStatus.text = summary }
                    }
                })
            }, "okgi-single").start()
        }
    }

    private fun connectBackend() {
        val d = device ?: DeviceController(this).also { device = it }
        Thread({
            val ok = d.usePrivilegedShell()
            appendLog(if (ok) "后端已连接：${d.backend} 屏幕 ${InputDispatcher.screenWidth}x${InputDispatcher.screenHeight}" else "后端连接失败")
            runOnUiThread { refreshState() }
        }, "okgi-connect").start()
    }

    private fun refreshState() {
        if (device == null) {
            device = DeviceController(this)
            device!!.prepareTemplates()
        }
        val d = device!!
        val alive = ShizukuBridge.isShizukuAlive()
        val perm = ShizukuBridge.hasShizukuPermission()
        val su = ShizukuBridge.suAvailable
        val sb = StringBuilder()
        sb.appendLine("Shizuku 服务：${if (alive) "已连接" else "未运行"}")
        sb.appendLine("Shizuku 授权：${if (perm) "已授权" else "未授权"}")
        sb.appendLine("root su：${if (su) "可用" else "未启用"}")
        sb.appendLine("后端：${d.backend}")
        sb.appendLine("录屏：${if (d.projection.isReady()) "已就绪" else "未授权"}")
        sb.appendLine("模板：${TemplateLibrary.names().size} 个 / YOLO：${if (d.yoloReady()) "已加载" else "未加载"}")
        sb.appendLine("OCR：${if (d.ocrReady()) "已加载" else "未加载"}")
        sb.appendLine("屏幕：${InputDispatcher.screenWidth}x${InputDispatcher.screenHeight}")
        sb.appendLine("虚拟屏：${if (VirtualScreen.isReady()) "运行中 display=${VirtualScreen.displayId()} ${VirtualScreen.width()}x${VirtualScreen.height()} ${if (VirtualScreen.hasPreview()) "预览中" else "后台"}" else "未启动"}")
        sb.appendLine("注入目标：${if (InputDispatcher.targetDisplayId > 0) "display ${InputDispatcher.targetDisplayId}" else "主屏"}")
        sb.appendLine("预览窗：${if (vsOverlay?.isShowing() == true) "显示中" else "未显示"}")
        sb.appendLine("渲染目标：${if (VirtualScreen.hasPreview()) "预览 Surface（实时可见）" else "内部缓冲（仅抓帧）"}")
        val overlayOk = vsOverlay?.canDrawOverlay()
            ?: android.provider.Settings.canDrawOverlays(this)
        sb.appendLine("悬浮窗权限：${if (overlayOk) "已授予" else "未授予（预览窗需要）"}")
        binding.tvState.text = sb.toString()
    }

    private fun appendLog(msg: String) {
        runOnUiThread {
            logLines.add(msg)
            while (logLines.size > 400) logLines.removeAt(0)
            binding.tvLog.text = logLines.joinToString("\n")
            binding.scrollLog.post { binding.scrollLog.fullScroll(android.view.View.FOCUS_DOWN) }
        }
        LogBus.i("UI", msg)
    }

    private fun toast(msg: String) = runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() }

    override fun onLog(line: LogBus.Line) {
        runOnUiThread {
            logLines.add(line.format())
            while (logLines.size > 400) logLines.removeAt(0)
            binding.tvLog.text = logLines.joinToString("\n")
        }
    }

    override fun onResume() {
        super.onResume()
        LogBus.addListener(this)
        refreshState()
    }

    override fun onPause() {
        LogBus.removeListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        runCatching { vsOverlay?.hide() }
        vsOverlay = null
        runCatching {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeBinderDeadListener(shizukuDeadListener)
        }
        super.onDestroy()
    }
}