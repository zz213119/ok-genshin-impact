package com.okgi.gi.core

/** 相对屏幕宽高的矩形区域（0~1） */
data class Region(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    companion object {
        val FULL = Region(0f, 0f, 1f, 1f)
    }
}
