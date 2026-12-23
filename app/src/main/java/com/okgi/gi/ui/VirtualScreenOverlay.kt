package com.okgi.gi.ui

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 虚拟屏的实时预览悬浮窗。
 *
 * 用 Presentation 而不是「定时抓帧贴 Bitmap」：
 *  - Presentation 是系统级的 display 投影，直接由 SurfaceFlinger 合成，真正实时；
 *  - 不会因为反复抓帧把 CPU 拉满，也不会有抓帧延迟。
 *
 * 窗口本身：可拖动、可关闭、不抢焦点（FLAG_NOT_FOCUSABLE），
 * 所以主屏照常操作，游戏在虚拟屏里跑，你在这里看。
 */
class VirtualScreenOverlay(private val context: Context) {

    private var windowManager: WindowManager? = null
    private var root: android.view.View? = null
    private var presentation: Presentation? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var displayId: Int = -1

    @Volatile
    private var attached = false

    /** 最近一次失败原因，供界面显示 */
    @Volatile
    var lastError: String? = null
        private set

    private val main = Handler(Looper.getMainLooper())

    fun isShowing(): Boolean = attached

    fun currentDisplayId(): Int = displayId

    /**
     * 显示预览窗。
     * @param display 虚拟屏对应的 Display（由 DisplayManager.getDisplay(displayId) 取）
     * @param title 标题文字，例如 "虚拟屏 2 · 1600x720"
     */
    fun show(display: Display, title: String): Boolean {
        if (attached) hide()
        // TYPE_APPLICATION_OVERLAY 必须有「显示在其他应用上层」，否则 BadTokenException(2038)
        if (!canDrawOverlay()) {
            lastError = "缺少「显示在其他应用上层」权限"
            android.util.Log.w("OKGI/Overlay", "没有悬浮窗权限，跳过预览窗")
            return false
        }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return false
        windowManager = wm
        displayId = display.displayId

        var ok = false
        main.post {
            ok = runCatching { doShow(display, title) }.getOrElse { t ->
                android.util.Log.w("OKGI/Overlay", "预览窗创建失败: ${t.javaClass.simpleName} ${t.message}")
                false
            }
        }
        // 等主线程完成，最多 2 秒
        val deadline = System.currentTimeMillis() + 2000
        while (!attached && System.currentTimeMillis() < deadline) {
            Thread.sleep(30)
        }
        return attached
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun doShow(display: Display, title: String): Boolean {
        val wm = windowManager ?: return false

        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#14191F"))
        }

        // 标题栏：左侧标题，右侧关闭
        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1F262E"))
            setPadding(16, 8, 8, 8)
        }
        val tvTitle = TextView(context).apply {
            text = title
            setTextColor(Color.parseColor("#9FD3A0"))
            textSize = 11f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val btnClose = ImageButton(context).apply {
            setImageDrawable(makeCloseIcon())
            background = null
            setPadding(12, 12, 12, 12)
            contentDescription = "关闭虚拟屏"
            setOnClickListener { hide() }
        }
        bar.addView(tvTitle)
        bar.addView(btnClose, LinearLayout.LayoutParams(dp(30), dp(30)))

        // 预览容器：Presentation 会把自己的窗口挂进来
        val previewHolder = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
        }

        container.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)))
        container.addView(previewHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        // 窗口参数：靠右上角，宽度为屏幕 45%，16:9
        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels
        val shortSide = minOf(screenW, screenH)
        val winW = (shortSide * 0.52f).toInt()
        val winH = (winW * 9f / 16f).toInt() + dp(34)

        val lp = WindowManager.LayoutParams(
            winW,
            winH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(80)
        }
        layoutParams = lp

        // 拖动标题栏移动窗口
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        bar.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.rawX
                    downY = ev.rawY
                    startX = layoutParams?.x ?: 0
                    startY = layoutParams?.y ?: 0
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val p = layoutParams ?: return@setOnTouchListener false
                    p.x = startX - (ev.rawX - downX).toInt()
                    p.y = startY + (ev.rawY - downY).toInt()
                    runCatching { wm.updateViewLayout(container, p) }
                    true
                }
                else -> false
            }
        }

        runCatching { wm.addView(container, lp) }.getOrElse { t ->
            android.util.Log.w("OKGI/Overlay", "addView 失败: ${t.javaClass.simpleName} ${t.message}")
            return false
        }

        root = container
        attached = true

        // Presentation 把 display 内容渲染到 previewHolder
        val pres = Presentation(context, display)
        pres.setContentView(previewHolder)
        runCatching { pres.show() }.onFailure { t ->
            android.util.Log.w("OKGI/Overlay", "Presentation.show 失败: ${t.javaClass.simpleName} ${t.message}")
        }
        presentation = pres

        android.util.Log.i("OKGI/Overlay", "预览窗已显示 display=$displayId ${winW}x$winH")
        return true
    }

    fun hide() {
        attached = false
        main.post {
            runCatching { presentation?.dismiss() }
            presentation = null
            root?.let { v ->
                runCatching { windowManager?.removeView(v) }
            }
            root = null
            layoutParams = null
            android.util.Log.i("OKGI/Overlay", "预览窗已关闭")
        }
    }

    private fun makeCloseIcon(): android.graphics.drawable.Drawable {
        // 画一个 X，避免依赖矢量资源
        val size = dp(20)
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E8837A")
            strokeWidth = dp(2).toFloat()
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
        }
        val pad = size * 0.25f
        c.drawLine(pad, pad, size - pad, size - pad, paint)
        c.drawLine(size - pad, pad, pad, size - pad, paint)
        return android.graphics.drawable.BitmapDrawable(context.resources, bmp)
    }

    private fun dp(v: Int): Int =
        (v * context.resources.displayMetrics.density).toInt()

    /** 是否已有悬浮窗权限 */
    fun canDrawOverlay(): Boolean = android.provider.Settings.canDrawOverlays(context)

    /** 跳到系统的「显示在其他应用上层」授权页 */
    fun requestOverlayPermission() {
        runCatching {
            val intent = android.content.Intent(
                android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                android.net.Uri.parse("package:" + context.packageName)
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.onFailure {
            android.util.Log.w("OKGI/Overlay", "跳授权页失败: ${it.message}")
        }
    }
}
