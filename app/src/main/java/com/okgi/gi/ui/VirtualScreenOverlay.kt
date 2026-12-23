package com.okgi.gi.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import com.okgi.gi.core.VirtualScreen

/**
 * 虚拟屏的实时预览悬浮窗。
 *
 * 渲染模型（与 VirtualClicker 一致）：
 *  - 窗口里放一个 SurfaceView，把它自己的 Surface 交给 Shizuku 进程，
 *    虚拟屏的渲染目标直接就是这个 Surface。SurfaceFlinger 直接合成，
 *    零拷贝、无额外 CPU 开销、无抓帧延迟。
 *  - 不再使用 Presentation：Presentation 是把已有 display 再投影一次，
 *    现在画面本来就在这个 Surface 上，不需要第二层。
 *
 * 窗口特性：可拖动标题栏、右上角 X 关闭、FLAG_NOT_FOCUSABLE 不抢主屏焦点。
 */
class VirtualScreenOverlay(private val context: Context) {

    private var windowManager: WindowManager? = null
    private var root: View? = null
    private var surfaceView: SurfaceView? = null
    private var layoutParams: WindowManager.LayoutParams? = null
    private var titleView: TextView? = null

    @Volatile
    private var attached = false

    @Volatile
    private var surfaceReady = false

    @Volatile
    var lastError: String? = null
        private set

    private val main = Handler(Looper.getMainLooper())

    /** Surface 就绪后的回调，在虚拟屏创建时使用 */
    @Volatile
    private var onSurfaceAvailable: ((Surface) -> Unit)? = null

    fun isShowing(): Boolean = attached

    fun isSurfaceReady(): Boolean = surfaceReady

    /**
     * 显示预览窗，Surface 就绪后回调。
     * 必须在主线程调用。
     */
    fun show(
        title: String,
        widthPx: Int,
        heightPx: Int,
        reuseDisplayId: Int,
        onSurface: (Surface) -> Unit
    ): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            lastError = "show() 必须在主线程调用"
            return false
        }
        hide()
        lastError = null
        onSurfaceAvailable = onSurface

        if (!canDrawOverlay()) {
            lastError = "缺少「显示在其他应用上层」权限"
            return false
        }
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        if (wm == null) {
            lastError = "拿不到 WindowManager"
            return false
        }
        windowManager = wm

        return runCatching { doShow(wm, title, widthPx, heightPx, reuseDisplayId) }
            .getOrElse { t ->
                lastError = "${t.javaClass.simpleName}: ${t.message}"
                android.util.Log.w("OKGI/Overlay", "预览窗创建失败: ${t.javaClass.simpleName} ${t.message}")
                false
            }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun doShow(
        wm: WindowManager,
        title: String,
        widthPx: Int,
        heightPx: Int,
        reuseDisplayId: Int
    ): Boolean {
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#14191F"))
        }

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#1F262E"))
            setPadding(dp(10), dp(6), dp(6), dp(6))
        }
        val tvTitle = TextView(context).apply {
            text = title
            setTextColor(Color.parseColor("#9FD3A0"))
            textSize = 10f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleView = tvTitle
        val btnClose = ImageButton(context).apply {
            setImageDrawable(makeCloseIcon())
            background = null
            setPadding(dp(8), dp(8), dp(8), dp(8))
            contentDescription = "关闭虚拟屏"
            setOnClickListener { requestClose() }
        }
        bar.addView(tvTitle)
        bar.addView(btnClose, LinearLayout.LayoutParams(dp(26), dp(26)))

        val previewHolder = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
        }
        val sv = SurfaceView(context).apply {
            holder.setFixedSize(widthPx, heightPx)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        previewHolder.addView(sv)
        surfaceView = sv

        container.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(30)))
        container.addView(previewHolder, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val screenW = context.resources.displayMetrics.widthPixels
        val screenH = context.resources.displayMetrics.heightPixels
        val shortSide = minOf(screenW, screenH)
        val winW = (shortSide * 0.52f).toInt()
        val winH = (winW * heightPx / maxOf(1, widthPx)) + dp(30)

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
            y = dp(70)
        }
        layoutParams = lp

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

        wm.addView(container, lp)
        root = container
        attached = true

        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                android.util.Log.i("OKGI/Overlay", "预览 Surface 已创建 ${holder.surfaceFrame.width()}x${holder.surfaceFrame.height()}")
                val cb = onSurfaceAvailable
                val s = holder.surface
                if (cb != null && s.isValid) {
                    main.post {
                        runCatching { cb(s) }.onFailure { t ->
                            android.util.Log.w("OKGI/Overlay", "挂载 Surface 失败: ${t.message}")
                        }
                    }
                }
                // 已有虚拟屏（重建窗口场景）时只切渲染目标，不重建屏
                if (reuseDisplayId > 0 && VirtualScreen.isReady()) {
                    main.post { VirtualScreen.setSurface(s) }
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                android.util.Log.i("OKGI/Overlay", "预览 Surface 尺寸变化 ${w}x$h")
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                // SurfaceView 销毁时必须把虚拟屏渲染目标切回内部 sink，
                // 否则 VirtualDisplay 没有输出 Surface，屏内 Activity 会被系统杀掉。
                main.post { VirtualScreen.detachSurface() }
            }
        })

        android.util.Log.i("OKGI/Overlay", "预览窗已显示 ${winW}x$winH")
        return true
    }

    /** 更新标题（例如显示当前 displayId 和分辨率） */
    fun updateTitle(text: String) {
        main.post { titleView?.text = text }
    }

    /** 关闭请求：先通知外部清理虚拟屏，再关窗 */
    var onCloseRequested: (() -> Unit)? = null

    private fun requestClose() {
        runCatching { onCloseRequested?.invoke() }
        hide()
    }

    fun hide() {
        attached = false
        surfaceReady = false
        onSurfaceAvailable = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            doHide()
        } else {
            main.post { doHide() }
        }
    }

    private fun doHide() {
        val wm = windowManager
        val v = root
        if (wm != null && v != null) {
            runCatching { wm.removeView(v) }
        }
        root = null
        surfaceView = null
        layoutParams = null
        titleView = null
        android.util.Log.i("OKGI/Overlay", "预览窗已关闭")
    }

    private fun makeCloseIcon(): android.graphics.drawable.Drawable {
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

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    fun canDrawOverlay(): Boolean = android.provider.Settings.canDrawOverlays(context)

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