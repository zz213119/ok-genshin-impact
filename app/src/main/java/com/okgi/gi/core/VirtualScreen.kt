package com.okgi.gi.core

import android.os.ParcelFileDescriptor
import android.view.Surface
import com.okgi.gi.shizuku.ShizukuBridge
import com.okgi.gi.touch.CaptureRequest
import com.okgi.gi.touch.VirtualScreenInfo

/**
 * 应用进程侧的虚拟屏门面。
 *
 * 真实对象活在 Shizuku 用户服务进程（uid 0），这里只发 AIDL 调用。
 * 关键收益：原神跑在独立 display，主屏空出来，前台切换不受影响；
 * 且虚拟屏尺寸可指定为模板参考系（1600x720），模板匹配不用缩放。
 *
 * 渲染目标有两态：
 *  - headless：渲染到 Shizuku 进程内部 ImageReader，画面只有抓帧能拿到（纯后台）。
 *  - preview：渲染到预览悬浮窗里 SurfaceView 的 Surface，实时可见（带预览窗）。
 * 两态可随时切换，抓帧时会临时切到内部 sink，读完自动切回。
 */
object VirtualScreen {

    /** 兜底尺寸：模板参考系 1600x720（也就是 720p 预设） */
    const val DEFAULT_WIDTH = 1600
    const val DEFAULT_HEIGHT = 720
    const val DEFAULT_DPI = 240

    /** 当前配置对应的虚拟屏尺寸。模板匹配会自动缩放到 1600x720 参考系，所以任意分辨率都可用。 */
    fun configuredSize(): Pair<Int, Int> = runCatching {
        GiConfig.get().vscreenSize()
    }.getOrDefault(Pair(DEFAULT_WIDTH, DEFAULT_HEIGHT))

    fun configuredWidth(): Int = configuredSize().first
    fun configuredHeight(): Int = configuredSize().second

    @Volatile
    private var cachedId: Int = -1

    @Volatile
    private var cachedWidth: Int = 0

    @Volatile
    private var cachedHeight: Int = 0

    @Volatile
    private var previewAttached: Boolean = false

    fun isReady(): Boolean = runCatching {
        ShizukuBridge.touchService()?.virtualScreenReady() == true
    }.getOrDefault(false)

    fun displayId(): Int {
        if (cachedId > 0) return cachedId
        val id = runCatching {
            ShizukuBridge.touchService()?.virtualScreenDisplayId() ?: -1
        }.getOrDefault(-1)
        if (id > 0) cachedId = id
        return id
    }

    fun width(): Int = if (cachedWidth > 0) cachedWidth else DEFAULT_WIDTH
    fun height(): Int = if (cachedHeight > 0) cachedHeight else DEFAULT_HEIGHT

    /** 是否已把渲染目标挂到预览 Surface 上 */
    fun hasPreview(): Boolean = previewAttached

    /**
     * 建屏（无预览），渲染到 Shizuku 进程内部抓帧缓冲。
     * 失败会保留 message 供界面显示。
     */
    fun create(
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        dpi: Int = DEFAULT_DPI,
        name: String = "okgi-1"
    ): VirtualScreenInfo {
        val svc = ShizukuBridge.touchService()
            ?: return VirtualScreenInfo(-1, width, height, dpi, false, "后端未连接")
        val info = runCatching {
            svc.createVirtualScreen(width, height, dpi, name)
        }.getOrElse { t ->
            VirtualScreenInfo(-1, width, height, dpi, false, "${t.javaClass.simpleName}: ${t.message}")
        }
        applyInfo(info)
        return info
    }

    /**
     * 建屏并把渲染目标直接设为预览 Surface。
     * Surface 来自预览悬浮窗里 SurfaceView 的 SurfaceHolder.getSurface()。
     */
    fun createWithSurface(
        surface: Surface,
        width: Int = DEFAULT_WIDTH,
        height: Int = DEFAULT_HEIGHT,
        dpi: Int = DEFAULT_DPI,
        name: String = "okgi-1"
    ): VirtualScreenInfo {
        val svc = ShizukuBridge.touchService()
            ?: return VirtualScreenInfo(-1, width, height, dpi, false, "后端未连接")
        if (!surface.isValid) {
            return VirtualScreenInfo(-1, width, height, dpi, false, "Surface 已失效")
        }
        val info = runCatching {
            svc.createVirtualScreenWithSurface(width, height, dpi, name, surface)
        }.getOrElse { t ->
            VirtualScreenInfo(-1, width, height, dpi, false, "${t.javaClass.simpleName}: ${t.message}")
        }
        applyInfo(info)
        if (info.ok) previewAttached = true
        return info
    }

    private fun applyInfo(info: VirtualScreenInfo) {
        if (info.ok) {
            cachedId = info.displayId
            cachedWidth = info.width
            cachedHeight = info.height
            LogBus.i(
                "VScreen",
                "虚拟屏就绪 id=${info.displayId} ${info.width}x${info.height} mode=${info.message}"
            )
        } else {
            cachedId = -1
            previewAttached = false
            LogBus.w("VScreen", "创建失败: ${info.message}")
        }
    }

    /** 运行中切换渲染目标到预览 Surface */
    fun setSurface(surface: Surface): Boolean {
        val svc = ShizukuBridge.touchService() ?: return false
        val ok = runCatching { svc.setVirtualScreenSurface(surface) }.getOrDefault(false)
        if (ok) {
            previewAttached = true
            LogBus.i("VScreen", "渲染目标已切到预览 Surface")
        } else {
            LogBus.w("VScreen", "切换预览 Surface 失败")
        }
        return ok
    }

    /** 预览 Surface 即将失效时调用，切回内部抓帧缓冲，避免 display 被系统回收 */
    fun detachSurface() {
        val svc = ShizukuBridge.touchService() ?: return
        runCatching { svc.setVirtualScreenSurface(null) }
        previewAttached = false
        LogBus.i("VScreen", "渲染目标已切回内部缓存")
    }

    fun destroy() {
        runCatching { ShizukuBridge.touchService()?.destroyVirtualScreen() }
        cachedId = -1
        cachedWidth = 0
        cachedHeight = 0
        previewAttached = false
        LogBus.i("VScreen", "虚拟屏已销毁")
    }

    /**
     * 抓一帧。返回 screencap 原始格式字节，交给 RawScreencap.decode 解析。
     * 失败返回 null（不抛异常，调用方回退到主屏抓帧）。
     */
    fun grabRawBytes(path: String? = null): ByteArray? {
        val svc = ShizukuBridge.touchService() ?: return null
        if (runCatching { svc.virtualScreenReady() }.getOrDefault(false) != true) return null
        val req = CaptureRequest(width(), height(), path ?: "")
        val fd: ParcelFileDescriptor = runCatching { svc.captureVirtual(req) }.getOrNull() ?: return null
        return try {
            ParcelFileDescriptor.AutoCloseInputStream(fd).use { it.readBytes() }
        } catch (t: Throwable) {
            LogBus.w("VScreen", "读帧失败: ${t.javaClass.simpleName} ${t.message}")
            null
        }
    }

    /**
     * 把游戏启动到虚拟屏。
     *
     * 必须用 --activity-multiple-task 而不是 --activity-single-top：
     * 游戏若已在主屏有 task，single-top 会把那个旧 task 拉到前台，而不会在
     * 虚拟屏上新建 task，结果就是「进程在跑、虚拟屏全黑」。
     * 启动前先 force-stop，确保是全新冷启动，避免旧 task 抢前台。
     */
    fun launchGameToVirtual(gamePackages: List<String>): Boolean {
        val id = displayId()
        if (id <= 0) {
            LogBus.w("VScreen", "没有 displayId，无法把游戏移到虚拟屏")
            return false
        }
        for (pkg in gamePackages) {
            val comp = ShizukuBridge.shell(
                "cmd package resolve-activity --brief $pkg | tail -1"
            ).trim()
            if (comp.isBlank() || !comp.contains("/")) {
                LogBus.w("VScreen", "$pkg 未安装或解析不到入口 Activity")
                continue
            }

            ShizukuBridge.shell("am force-stop $pkg")
            // 等旧进程真正退出，避免新进程与正在退出的旧进程撞车
            var waited = 0
            while (waited < 3000) {
                val alive = ShizukuBridge.shell("pidof $pkg").trim()
                if (alive.isEmpty()) break
                Thread.sleep(150)
                waited += 150
            }
            Thread.sleep(400)

            val out = ShizukuBridge.shell(
                "am start --display $id " +
                    "--activity-multiple-task --activity-exclude-from-recents -W -n $comp"
            )
            if (out.contains("Starting") || out.contains("Warning") || out.contains("Status: ok")) {
                LogBus.i("VScreen", "已把 $pkg 启动到 display $id ($comp)")
                return true
            }
            LogBus.w("VScreen", "启动 $pkg 到 display $id 失败: ${out.take(200)}")
        }
        return false
    }
}
