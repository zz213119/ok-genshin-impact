package com.okgi.gi.touch;

import android.os.ParcelFileDescriptor;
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

    /** 创建虚拟屏，需 CAPTURE_VIDEO_OUTPUT（uid 0 可用） */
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
}
