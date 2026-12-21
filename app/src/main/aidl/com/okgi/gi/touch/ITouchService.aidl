package com.okgi.gi.touch;

import android.os.ParcelFileDescriptor;
import com.okgi.gi.touch.Point;
import com.okgi.gi.touch.ScreenSize;
import com.okgi.gi.touch.TouchPacket;

interface ITouchService {
    // Shizuku 约定的销毁事务号
    void destroy() = 16777114;

    boolean injectTouch(in TouchPacket packet) = 1;

    ScreenSize getScreenSize() = 2;

    /** screencap 原始数据，经管道返回，避免跨 uid 写应用私有目录 */
    ParcelFileDescriptor capture() = 3;

    String shell(String command) = 4;
}
