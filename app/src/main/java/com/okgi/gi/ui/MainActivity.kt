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
            if (ShizukuBridge.isShizukuAlive()) {
                if (ShizukuBridge.hasShizukuPermission()) {
                    connectBackend()
                } else {
                    ShizukuBridge.requestShizukuPermission(1001)
                }
            } else if (ShizukuBridge.detectSu()) {
                connectBackend()
            } else {
                toast("请先启动 Shizuku 服务，或用 root 授权")
            }
            refreshState()
        }

        binding.btnProjection.setOnClickListener {
            val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(mgr.createScreenCaptureIntent())
        }

        binding.btnStart.setOnClickListener {
            val d = device
            if (d == null) {
                toast("设备层未就绪")
                return@setOnClickListener
            }
            if (!d.yoloReady()) d.prepareYolo()
            if (!d.ocrReady()) d.prepareOcr()
            if (!TemplateLibrary.isLoaded()) d.prepareTemplates()
            if (!d.usePrivilegedShell() && !d.useProjection()) {
                toast("需要 Shizuku / root，或先授权录屏")
                return@setOnClickListener
            }
            val intent = Intent(this, AutomationService::class.java)
            ContextCompat.startForegroundService(this, intent)
            appendLog("一条龙已启动")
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
            val path = "${getExternalFilesDir("shots")?.absolutePath ?: cacheDir.absolutePath}/shot_${System.currentTimeMillis()}.png"
            val ok = d.grabToFile(path)
            appendLog(if (ok) "截图已保存：$path" else "截图失败（需 Shizuku/root 或录屏授权）")
        }

        binding.btnSettings.setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        binding.btnTest.setOnClickListener {
            val d = device ?: return@setOnClickListener
            Thread({
                appendLog("=== 自检开始 ===")

                appendLog("[1/4] 抓帧")
                val f = d.grabFrame()
                if (f == null) {
                    appendLog("  失败：无法抓帧")
                    return@Thread
                }
                appendLog("  帧 ${f.width}x${f.height}")

                appendLog("[2/4] 模板库")
                if (!TemplateLibrary.isLoaded()) d.prepareTemplates()
                val names = TemplateLibrary.names()
                appendLog("  已加载 ${names.size} 个，参考系 ${TemplateLibrary.refWidth}x${TemplateLibrary.refHeight}")
                if (names.isEmpty()) {
                    appendLog("  模板为空，终止")
                    f.release()
                    return@Thread
                }

                appendLog("[3/4] 全模板匹配（阈值取自交叉验证）")
                var hit = 0
                val matched = ArrayList<String>()
                for (n in names) {
                    val th = TemplateLibrary.thresholdOf(n)
                    val m = TemplateLibrary.match(f, n, th)
                    if (m != null) {
                        hit++
                        matched.add(n)
                        val sc = "%.3f".format(m.score)
                        val t2 = "%.2f".format(th)
                        appendLog("  命中 $n score=$sc th=$t2 ref=(${m.x},${m.y}) real=(${m.realCenterX()},${m.realCenterY()})")
                    }
                }
                if (hit == 0) {
                    appendLog("  无模板命中：画面不在已知界面")
                } else {
                    appendLog("  命中 $hit / ${names.size}")
                    val multi = ArrayList<String>()
                    for (n in matched) {
                        val all = TemplateLibrary.matchAll(f, n, TemplateLibrary.thresholdOf(n))
                        if (all.size > 1) multi.add("$n x${all.size}")
                    }
                    if (multi.isNotEmpty()) appendLog("  同帧多命中：${multi.joinToString(", ")}")
                }

                appendLog("[4/4] OCR")
                if (!d.ocrReady()) d.prepareOcr()
                val texts = d.recognize(f)
                appendLog("  识别到 ${texts.size} 行")
                texts.take(12).forEach {
                    val s2 = "%.2f".format(it.score)
                    appendLog("    [$s2] ${it.text}")
                }

                appendLog("--- 触控自检（点击画面中心）---")
                val cx = f.width / 2f
                val cy = f.height / 2f
                val ok = InputDispatcher.tap(cx, cy, 40)
                appendLog("  tap 返回 $ok @(${cx.toInt()},${cy.toInt()})")

                f.release()
                appendLog("=== 自检结束 ===")
            }, "okgi-selftest").start()
        }
    }

    private fun runSingle(label: String, factory: (DeviceController) -> com.okgi.gi.task.BaseTask) {
        val d = device
        if (d == null) {
            toast("设备层未就绪")
            return
        }
        if (!d.yoloReady()) d.prepareYolo()
        if (!TemplateLibrary.isLoaded()) d.prepareTemplates()
        if (!d.usePrivilegedShell() && !d.useProjection()) {
            toast("需要 Shizuku / root，或先授权录屏")
            return
        }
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

    private fun connectBackend() {
        val d = device ?: DeviceController(this).also { device = it }
        if (!d.yoloReady()) d.prepareYolo()
        val ok = d.usePrivilegedShell()
        appendLog(if (ok) "后端已连接：${d.backend} 屏幕 ${InputDispatcher.screenWidth}x${InputDispatcher.screenHeight}" else "后端连接失败")
    }

    private fun refreshState() {
        if (device == null) {
            device = DeviceController(this)
            device!!.prepareTemplates()
        }
        val d = device!!
        val alive = ShizukuBridge.isShizukuAlive()
        val perm = ShizukuBridge.hasShizukuPermission()
        val su = ShizukuBridge.detectSu()
        val sb = StringBuilder()
        sb.appendLine("Shizuku 服务：${if (alive) "已连接" else "未运行"}")
        sb.appendLine("Shizuku 授权：${if (perm) "已授权" else "未授权"}")
        sb.appendLine("root su：${if (su) "可用" else "不可用"}")
        sb.appendLine("后端：${d.backend}")
        sb.appendLine("录屏：${if (d.projection.isReady()) "已就绪" else "未授权"}")
        sb.appendLine("模板：${TemplateLibrary.names().size} 个 / YOLO：${if (d.yoloReady()) "已加载" else "未加载"}")
        sb.appendLine("OCR：${if (d.ocrReady()) "已加载" else "未加载"}")
        sb.appendLine("屏幕：${InputDispatcher.screenWidth}x${InputDispatcher.screenHeight}")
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
        runCatching {
            Shizuku.removeRequestPermissionResultListener(shizukuPermissionListener)
            Shizuku.removeBinderReceivedListener(shizukuBinderListener)
            Shizuku.removeBinderDeadListener(shizukuDeadListener)
        }
        super.onDestroy()
    }
}