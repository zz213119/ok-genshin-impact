package com.okgi.gi.touch;

import android.os.Parcel;
import android.os.Parcelable;

public class ScreenSize implements Parcelable {
    public int width;
    public int height;
    public int rotation;

    public ScreenSize() {
    }

    public ScreenSize(int width, int height, int rotation) {
        this.width = width;
        this.height = height;
        this.rotation = rotation;
    }

    protected ScreenSize(Parcel in) {
        width = in.readInt();
        height = in.readInt();
        rotation = in.readInt();
    }

    public static final Creator<ScreenSize> CREATOR = new Creator<ScreenSize>() {
        @Override
        public ScreenSize createFromParcel(Parcel in) {
            return new ScreenSize(in);
        }

        @Override
        public ScreenSize[] newArray(int size) {
            return new ScreenSize[size];
        }
    };

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(width);
        dest.writeInt(height);
        dest.writeInt(rotation);
    }

    public int getWidth() {
        return width;
    }

    public int getHeight() {
        return height;
    }

    public int getRotation() {
        return rotation;
    }
}