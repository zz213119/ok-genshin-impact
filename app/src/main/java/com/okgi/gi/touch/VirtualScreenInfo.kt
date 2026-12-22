package com.okgi.gi.touch

import android.os.Parcel
import android.os.Parcelable

/**
 * 虚拟屏信息。通过 AIDL 从 Shizuku 用户服务（uid 0）回传给应用进程。
 * 应用进程拿不到 displayId，只能由拥有 CAPTURE_VIDEO_OUTPUT 的进程创建后告知。
 */
class VirtualScreenInfo : Parcelable {
    var displayId: Int = -1
    var width: Int = 0
    var height: Int = 0
    var densityDpi: Int = 0
    var ok: Boolean = false
    var message: String? = null

    constructor()

    constructor(displayId: Int, width: Int, height: Int, densityDpi: Int, ok: Boolean, message: String?) {
        this.displayId = displayId
        this.width = width
        this.height = height
        this.densityDpi = densityDpi
        this.ok = ok
        this.message = message
    }

    protected constructor(parcel: Parcel) {
        displayId = parcel.readInt()
        width = parcel.readInt()
        height = parcel.readInt()
        densityDpi = parcel.readInt()
        ok = parcel.readInt() != 0
        message = parcel.readString()
    }

    override fun describeContents(): Int = 0

    override fun writeToParcel(dest: Parcel, flags: Int) {
        dest.writeInt(displayId)
        dest.writeInt(width)
        dest.writeInt(height)
        dest.writeInt(densityDpi)
        dest.writeInt(if (ok) 1 else 0)
        dest.writeString(message)
    }

    companion object {
        @JvmField
        val CREATOR: Parcelable.Creator<VirtualScreenInfo> = object : Parcelable.Creator<VirtualScreenInfo> {
            override fun createFromParcel(parcel: Parcel): VirtualScreenInfo = VirtualScreenInfo(parcel)
            override fun newArray(size: Int): Array<VirtualScreenInfo?> = arrayOfNulls(size)
        }
    }
}
