package com.okgi.gi.touch;

import android.os.ParcelFileDescriptor;
import android.view.Surface;
import com.okgi.gi.touch.Point;
import com.okgi.gi.touch.ScreenSize;
import com.okgi.gi.touch.TouchPacket;
import com.okgi.gi.touch.VirtualScreenInfo;
import com.okgi.gi.touch.CaptureRequest;

interface ITouchService {
    // Shizuku 约定的销毁事务号
    void destroy() = 16777114;
    boolean injectTouch(in TouchPacket packet) = 1;
    ScreenSize getScreenSize() = 2;
    /** 主屏 screencap 原始数据（回退路径） */
    ParcelFileDescriptor capture() = 3;
    String shell(String command) = 4;
    /** 创建虚拟屏（无预览），渲染到内部抓帧缓冲 */
    VirtualScreenInfo createVirtualScreen(int width, int height, int dpi, String name) = 5;
    /** 销毁虚拟屏 */
    void destroyVirtualScreen() = 6;
    /** 虚拟屏是否就绪 */
    boolean virtualScreenReady() = 7;
    /** 虚拟屏当前 displayId，-1 表示未创建 */
    int virtualScreenDisplayId() = 8;
    /** 从虚拟屏抓一帧，写成 screencap 原始格式 */
    ParcelFileDescriptor captureVirtual(in CaptureRequest req) = 9;
    /** 向指定 display 注入触摸（0 = 主屏） */
    boolean injectTouchToDisplay(in TouchPacket packet, int displayId) = 10;
    /** 创建虚拟屏并把渲染目标直接设为调用方提供的 Surface（预览用） */
    VirtualScreenInfo createVirtualScreenWithSurface(int width, int height, int dpi, String name, in Surface surface) = 11;
    /** 运行中切换渲染目标；surface 传 null 表示切回内部抓帧缓冲 */
    boolean setVirtualScreenSurface(in Surface surface) = 12;
    /** 当前是否有预览 Surface 附着 */
    boolean virtualScreenHasPreview() = 13;
}
