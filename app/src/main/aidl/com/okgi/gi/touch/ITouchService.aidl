package com.okgi.gi.touch;

import com.okgi.gi.touch.Point;
import com.okgi.gi.touch.ScreenSize;
import com.okgi.gi.touch.TouchPacket;

interface ITouchService {
    void destroy() = 16777114;

    boolean injectTouch(in TouchPacket packet) = 16777115;

    ScreenSize getScreenSize() = 16777116;

    boolean captureFrame(String path) = 16777117;

    String shell(String command) = 16777118;

    int getDisplayId() = 16777119;
}