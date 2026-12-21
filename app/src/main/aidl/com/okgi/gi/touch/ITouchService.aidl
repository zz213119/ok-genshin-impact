package com.okgi.gi.touch;

import com.okgi.gi.touch.Point;
import com.okgi.gi.touch.ScreenSize;
import com.okgi.gi.touch.TouchPacket;

interface ITouchService {
    void destroy();

    boolean injectTouch(in TouchPacket packet);

    ScreenSize getScreenSize();

    boolean captureFrame(String path);

    String shell(String command);

    int getDisplayId();
}