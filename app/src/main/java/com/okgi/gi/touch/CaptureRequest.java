package com.okgi.gi.touch;

import android.os.Parcel;
import android.os.Parcelable;

/** 抓帧请求参数：宽高为 0 时表示按虚拟屏原生尺寸 */
public class CaptureRequest implements Parcelable {
    public int maxWidth;
    public int maxHeight;

    public CaptureRequest() {
    }

    public CaptureRequest(int maxWidth, int maxHeight) {
        this.maxWidth = maxWidth;
        this.maxHeight = maxHeight;
    }

    protected CaptureRequest(Parcel in) {
        maxWidth = in.readInt();
        maxHeight = in.readInt();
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
    }
}