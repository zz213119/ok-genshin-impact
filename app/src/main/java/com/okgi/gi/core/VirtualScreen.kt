package com.okgi.gi.core

import android.os.ParcelFileDescriptor
import com.okgi.gi.shizuku.ShizukuBridge
import com.okgi.gi.touch.CaptureRequest
import com.okgi.gi.touch.VirtualScreenInfo

/**
 * 应用进程侧的虚拟屏门面。
 *
 * 真实对象活在 Shizuku 用户服务进程（uid 0），这里只发 AIDL 调用。
 * 关键收益：原神跑在独立 display，主屏空出来，前台切换不受影响；
 * 且虚拟屏尺寸可指定为模板参考系（1600x720），模板匹配不用缩放。
 */
object VirtualScreen {

    /** 创建/抓帧都按这个尺寸；与 TemplateLibrary 的参考系一致 */
    const val DEFAULT_WIDTH = 1600
    const val DEFAULT_HEIGHT = 720
    const val DEFAULT_DPI = 240

    @Volatile
    private var cachedId: Int = -1

    @Volatile
    private var cachedWidth: Int = 0

    @Volatile
    private var cachedHeight: Int = 0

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

    /**
     * 建屏。失败会保留 message 供界面显示。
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
        if (info.ok) {
            cachedId = info.displayId
            cachedWidth = info.width
            cachedHeight = info.height
            LogBus.i("VScreen", "虚拟屏就绪 id=${info.displayId} ${info.width}x${info.height}")
        } else {
            cachedId = -1
            LogBus.w("VScreen", "创建失败: ${info.message}")
        }
        return info
    }

    fun destroy() {
        runCatching { ShizukuBridge.touchService()?.destroyVirtualScreen() }
        cachedId = -1
        cachedWidth = 0
        cachedHeight = 0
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

    /** 把原神启动到虚拟屏。失败返回 false，调用方回退到普通启动 */
    fun launchGameToVirtual(gamePackages: List<String>): Boolean {
        val id = displayId()
        if (id <= 0) {
            LogBus.w("VScreen", "没有 displayId，无法把游戏移到虚拟屏")
            return false
        }
        for (pkg in gamePackages) {
            val out = ShizukuBridge.shell(
                "am start --display $id --activity-single-top " +
                    "\$(cmd package resolve-activity --brief $pkg | tail -1)"
            )
            if (out.contains("Starting") || out.contains("Warning")) {
                LogBus.i("VScreen", "已把 $pkg 启动到 display $id")
                return true
            }
            LogBus.w("VScreen", "启动 $pkg 到 display $id 失败: ${out.take(160)}")
        }
        return false
    }

    /** 取虚拟屏对应的 Display 对象，供 Presentation 预览使用 */
    fun resolveDisplay(context: android.content.Context): android.view.Display? {
        val id = displayId()
        if (id <= 0) return null
        val dm = context.getSystemService(android.content.Context.DISPLAY_SERVICE)
            as? android.hardware.display.DisplayManager ?: return null
        return runCatching { dm.getDisplay(id) }.getOrNull()
    }
}
