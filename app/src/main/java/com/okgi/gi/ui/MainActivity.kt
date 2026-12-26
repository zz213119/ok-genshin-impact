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

class MainActivity : AppCompatActivity(), LogBus.Listener, DebugHost {

    private lateinit var binding: ActivityMainBinding
    private var device: DeviceController? = null
    /** 内嵌预览是否已展开（SurfaceView 可见） */
    private var previewExpanded = true

    /** SurfaceHolder 回调只注册一次，避免重复建屏 */
    private var surfaceCallbackBound = false

    /** 当前虚拟屏尺寸（建屏时记录，供重挂载与状态显示用） */
    private var vsWidth = VirtualScreen.DEFAULT_WIDTH
    private var vsHeight = VirtualScreen.DEFAULT_HEIGHT
    private val logLines = ArrayList<String>()

    /** 日志是否自动跟随最新一行；用户手动上滑后暂停跟随，滑回底部自动恢复 */
    private var logAutoScroll = true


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

        attachDebugHost()
        registerShizukuListeners()
        setupResolution()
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

    /**
     * 分辨率选择。默认 720p。
     * 改动会存进 GiConfig，下次点「启动虚拟屏」时按新值建屏。
     * 虚拟屏正在运行时改分辨率，提示用户需重启虚拟屏才生效。
     */
    private fun setupResolution() {
        val cur = GiConfig.get().vscreenHeight
        val id = when (cur) {
            480 -> com.okgi.gi.R.id.rb_480p
            1080 -> com.okgi.gi.R.id.rb_1080p
            else -> com.okgi.gi.R.id.rb_720p
        }
        binding.rgResolution.check(id)

        binding.rgResolution.setOnCheckedChangeListener { _, checkedId ->
            val h = when (checkedId) {
                com.okgi.gi.R.id.rb_480p -> 480
                com.okgi.gi.R.id.rb_1080p -> 1080
                else -> 720
            }
            GiConfig.get().vscreenHeight = h
            val (w, hh) = GiConfig.get().vscreenSize()
            appendLog("分辨率设为 ${h}P（${w}x$hh）")
            if (VirtualScreen.isReady()) {
                appendLog("  虚拟屏正在运行，需关闭后重新启动才生效")
            }
        }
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

        // 日志区滚动监听：用户上滑就暂停自动跟随，滑到底自动恢复。
        // 旧实现只在追加日志时 fullScroll 到底，用户上滑想看历史，
        // 下一条日志立刻把视图强行拉回底部，表现为「日志无法滑动」。
        binding.scrollLog.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            val child = binding.scrollLog.getChildAt(0)
            if (child == null) return@setOnScrollChangeListener
            val viewport = binding.scrollLog.height - binding.scrollLog.paddingTop -
                binding.scrollLog.paddingBottom
            val contentHeight = child.height
            val distanceToBottom = contentHeight - (scrollY + viewport)
            logAutoScroll = distanceToBottom <= dpToPx(24)
        }
        binding.btnPreviewToggle.setOnClickListener { togglePreviewCard() }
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
     * 预览走 App 页面内嵌的 SurfaceView（card_preview / preview_surface），
     * 不用系统悬浮窗：
     *  - SurfaceView 属于本 Activity 的视图树，Surface 直接交给 Shizuku 进程
     *    作为虚拟屏渲染目标，SurfaceFlinger 直接合成，零拷贝实时。
     *  - 因此不需要「显示在其他应用上层」权限。
     *  - 切后台时 SurfaceView 随 Activity 不可见，不会残留任何浮窗。
     */
    private fun toggleVirtualScreen() {
        if (VirtualScreen.isReady()) {
            closeVirtualScreen()
            return
        }

        appendLog("=== 启动虚拟屏 ===")
        setVscreenUiRunning(true)

        val (w, h) = VirtualScreen.configuredSize()
        vsWidth = w
        vsHeight = h
        val dpi = VirtualScreen.DEFAULT_DPI

        // 先让卡片可见，SurfaceView 才会创建 Surface
        binding.cardPreview.visibility = android.view.View.VISIBLE
        binding.previewHolder.visibility = android.view.View.VISIBLE
        binding.btnPreviewToggle.text = "收起"
        previewExpanded = true
        binding.tvPreviewTitle.text = "游戏画面 · 启动中…"

        bindSurfaceCallback(w, h)
    }

    /**
     * 注册（且只注册一次）预览 SurfaceView 的 SurfaceHolder 回调。
     *
     * 这里是「切后台再切回黑屏」的修复核心：
     *  - 旧实现每次点启动都 addCallback，且 surfaceCreated 里无条件重建虚拟屏。
     *    切后台时 Surface 被销毁，切回前台 surfaceCreated 再触发，于是把正在跑的
     *    虚拟屏销毁重建 —— displayId 变了，游戏 task 还挂在已销毁的旧 display 上，
     *    表现就是回前台后一片黑。
     *  - 新实现：回调只绑一次。surfaceCreated 时若虚拟屏已存在，只做 setSurface
     *    重新挂载（改渲染目标），绝不重建；只有虚拟屏不存在时才真正建屏。
     */
    private fun bindSurfaceCallback(w: Int, h: Int) {
        if (surfaceCallbackBound) {
            // 已绑定：Surface 若已就绪直接建屏，否则等 surfaceCreated 回调
            val cur = binding.previewSurface.holder.surface
            if (cur != null && cur.isValid) {
                binding.previewSurface.holder.setFixedSize(w, h)
                startOrReattach(cur, w, h)
            }
            return
        }
        surfaceCallbackBound = true

        val holder = binding.previewSurface.holder
        holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(h2: android.view.SurfaceHolder) {
                h2.setFixedSize(vsWidth, vsHeight)
                val surf = h2.surface
                if (surf == null || !surf.isValid) return
                LogBus.i("VScreen", "预览 Surface 就绪 ${vsWidth}x${vsHeight}")
                startOrReattach(surf, vsWidth, vsHeight)
            }

            override fun surfaceChanged(h2: android.view.SurfaceHolder, format: Int, ww: Int, hh: Int) {
                LogBus.i("VScreen", "预览 Surface 尺寸 ${ww}x$hh")
            }

            override fun surfaceDestroyed(h2: android.view.SurfaceHolder) {
                // Surface 失效必须把渲染目标切回内部缓冲，
                // 否则 VirtualDisplay 没有输出 Surface，屏内游戏会被系统杀掉
                if (VirtualScreen.isReady()) {
                    Thread({ VirtualScreen.detachSurface() }, "okgi-vs-detach").start()
                }
            }
        })
    }

    /**
     * 虚拟屏已存在 -> 只重挂载 Surface；不存在 -> 建屏。
     * 这样切前后台不会重建 display。
     */
    private fun startOrReattach(surface: android.view.Surface, w: Int, h: Int) {
        if (VirtualScreen.isReady()) {
            Thread({
                val ok = VirtualScreen.setSurface(surface)
                LogBus.i("VScreen", if (ok) "预览已重新挂载（未重建虚拟屏）" else "重新挂载失败")
                runOnUiThread {
                    if (ok) {
                        binding.tvPreviewTitle.text =
                            "游戏画面 · display ${VirtualScreen.displayId()} · ${w}x$h"
                    }
                    refreshState()
                }
            }, "okgi-vs-reattach").start()
            return
        }
        val d = device ?: DeviceController(this).also { device = it }
        Thread({ startWithSurface(d, surface, w, h, VirtualScreen.DEFAULT_DPI) }, "okgi-vscreen").start()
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
            runOnUiThread { setVscreenUiRunning(false) }
            return
        }

        val id = info.displayId
        InputDispatcher.targetDisplayId = id
        InputDispatcher.screenWidth = w
        InputDispatcher.screenHeight = h
        appendLog("  虚拟屏 display=$id ${w}x$h（内嵌预览）")

        runOnUiThread {
            binding.tvPreviewTitle.text = "游戏画面 · display $id · ${w}x$h"
        }

        val moved = VirtualScreen.launchGameToVirtual(d.gamePackageList())
        appendLog(if (moved) "  游戏已移入虚拟屏，等加载" else "  游戏未能移入，虚拟屏里会是空屏")

        Thread.sleep(3000)
        runOnUiThread { refreshState() }
    }

    /** 关闭虚拟屏：销毁虚拟屏，注入目标切回主屏，隐藏预览卡片 */
    /**
     * 关闭虚拟屏。
     *
     * 顺序很重要：先杀游戏，再销毁虚拟屏。
     * 反过来的话，VirtualDisplay 先被 release，游戏的 Activity 失去输出 Surface，
     * 系统会把它迁回主屏或直接崩，留下残留进程。
     * 直接把游戏 force-stop 掉最干净 —— 虚拟屏一关，游戏也结束，不占内存和电量。
     */
    private fun closeVirtualScreen() {
        appendLog("=== 关闭虚拟屏 ===")
        InputDispatcher.targetDisplayId = 0
        val pkgs = device?.gamePackageList() ?: listOf(GiConfig.get().gamePackage)

        Thread({
            // 1) 先杀掉虚拟屏里的游戏
            for (pkg in pkgs) {
                val alive = ShizukuBridge.shell("pidof $pkg").trim()
                if (alive.isEmpty()) continue
                ShizukuBridge.shell("am force-stop $pkg")
                var waited = 0
                while (waited < 3000) {
                    if (ShizukuBridge.shell("pidof $pkg").trim().isEmpty()) break
                    Thread.sleep(150)
                    waited += 150
                }
                appendLog("  已停止 $pkg")
            }

            // 2) 再销毁虚拟屏
            VirtualScreen.destroy()

            val (sw, sh) = mainScreenSize()
            InputDispatcher.screenWidth = sw
            InputDispatcher.screenHeight = sh
            runOnUiThread {
                setVscreenUiRunning(false)
                binding.cardPreview.visibility = android.view.View.GONE
                binding.tvPreviewTitle.text = "游戏画面"
                refreshState()
            }
            appendLog("  虚拟屏已销毁，注入目标切回主屏 ${sw}x$sh")
        }, "okgi-vscreen-close").start()
    }

    /**
     * 收起/展开预览画面。
     * 收起只是把 SurfaceView 设为 INVISIBLE（不销毁 Surface），
     * 虚拟屏继续运行、抓帧照常，避免因 Surface 销毁导致游戏被系统回收。
     */
    private fun togglePreviewCard() {
        previewExpanded = !previewExpanded
        binding.previewHolder.visibility =
            if (previewExpanded) android.view.View.VISIBLE else android.view.View.INVISIBLE
        binding.btnPreviewToggle.text = if (previewExpanded) "收起" else "展开"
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
        sb.appendLine("预览画面：${if (VirtualScreen.hasPreview()) "页内实时显示" else "未挂载"}")
        sb.appendLine("悬浮窗权限：不需要（预览内嵌在页面里）")
        binding.tvState.text = sb.toString()
    }

    private fun appendLog(msg: String) {
        runOnUiThread {
            logLines.add(msg)
            while (logLines.size > 400) logLines.removeAt(0)
            binding.tvLog.text = logLines.joinToString("\n")
            if (logAutoScroll) {
                binding.scrollLog.post { binding.scrollLog.fullScroll(android.view.View.FOCUS_DOWN) }
            }
        }
        LogBus.i("UI", msg)
    }

    // ==================== DebugHost ====================

    override fun debugStartVirtualScreen() {
        runOnUiThread {
            if (VirtualScreen.isReady()) {
                appendLog("调试命令 on：虚拟屏已在运行")
                return@runOnUiThread
            }
            toggleVirtualScreen()
        }
    }

    override fun debugCloseVirtualScreen() {
        runOnUiThread {
            if (VirtualScreen.isReady()) closeVirtualScreen()
        }
    }

    override fun debugContext(): Context = this

    /**
     * 调试广播改为 AndroidManifest 静态注册（见 AndroidManifest.xml 的
     * <receiver android:name=".ui.DebugReceiver" android:exported="true">）。
     *
     * 原来用动态 registerReceiver 在 Android 13+ 会直接抛：
     *   callerPackage:com.okgi.gi,action:{com.okgi.gi.DEBUG}:
     *   One of RECEIVER_EXPORTED or RECEIVER_NOT_EXPORTED should be specified
     * 导致接收器根本没注册成功，所有 am broadcast 都无人接收。
     * 而且动态注册挂在 Activity 上，onPause 后收不到广播，无法在后台验证抓帧。
     *
     * 静态注册的 receiver 由系统在 App 进程启动时创建，这里只负责注入 host。
     */
    private fun attachDebugHost() {
        DebugReceiver.host = this
        appendLog("调试广播已就绪：am broadcast -a com.okgi.gi.DEBUG --es cmd on|off|cap|info|tap")
    }

    private fun detachDebugHost() {
        DebugReceiver.host = null
    }

    private fun dpToPx(v: Int): Int =
        (v * resources.displayMetrics.density).toInt()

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

        // 切回前台：SurfaceView 的 Surface 可能是新建的，需要把虚拟屏渲染目标重挂回去。
        // 只重挂、不重建，否则 displayId 变化会导致游戏落到已销毁的旧 display 上（黑屏）。
        if (VirtualScreen.isReady() && !VirtualScreen.hasPreview()) {
            val surf = binding.previewSurface.holder.surface
            if (surf != null && surf.isValid) {
                binding.previewSurface.holder.setFixedSize(vsWidth, vsHeight)
                Thread({
                    val ok = VirtualScreen.setSurface(surf)
                    LogBus.i("VScreen", if (ok) "回前台：预览已重挂" else "回前台：重挂失败")
                    runOnUiThread { refreshState() }
                }, "okgi-vs-resume").start()
            }
        }
    }

    override fun onPause() {
        LogBus.removeListener(this)
        // 注意：这里不能清 DebugReceiver.host。
        // 静态注册的 receiver 在后台仍需通过 host 驱动虚拟屏，
        // 只有 onDestroy（Activity 真正销毁）才断开。
        super.onPause()
    }

    override fun onDestroy() {
        detachDebugHost()
        // 预览 SurfaceView 随 Activity 销毁，先把虚拟屏渲染目标切回内部缓冲
        runCatching { if (VirtualScreen.isReady()) VirtualScreen.detachSurface() }
        runCatching {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeBinderDeadListener(shizukuDeadListener)
        }
        super.onDestroy()
    }
}