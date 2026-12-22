package com.okgi.gi.touch;

import android.os.Parcel;
import android.os.Parcelable;

/**
 * 抓帧请求。path 为空时用默认路径；预览窗与任务用不同路径，避免互相覆盖。
 */
public class CaptureRequest implements Parcelable {
    public int maxWidth;
    public int maxHeight;
    public String path;

    public CaptureRequest() {
    }

    public CaptureRequest(int maxWidth, int maxHeight, String path) {
        this.maxWidth = maxWidth;
        this.maxHeight = maxHeight;
        this.path = path;
    }

    protected CaptureRequest(Parcel in) {
        maxWidth = in.readInt();
        maxHeight = in.readInt();
        path = in.readString();
    }

    public static final Creator<CaptureRequest> CREATOR = new Creator<CaptureRequest>() {
        @Override
        public CaptureRequest createFromParcel(Parcel in) {
            return new CaptureRequest(in);
        }

        @Override
        public CaptureRequest[] newArray(int size) {
            return new CaptureRequest[size];
        }
    };

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(maxWidth);
        dest.writeInt(maxHeight);
        dest.writeString(path);
    }
}