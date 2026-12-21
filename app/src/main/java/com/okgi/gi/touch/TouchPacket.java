package com.okgi.gi.touch;

import android.os.Parcel;
import android.os.Parcelable;

import java.util.ArrayList;
import java.util.List;

public class TouchPacket implements Parcelable {
    public int action;
    public int pointerId;
    public long downTime;
    public long eventTime;
    public int displayId;
    public final List<Point> points = new ArrayList<>();

    public TouchPacket() {
    }

    protected TouchPacket(Parcel in) {
        action = in.readInt();
        pointerId = in.readInt();
        downTime = in.readLong();
        eventTime = in.readLong();
        displayId = in.readInt();
        in.readTypedList(points, Point.CREATOR);
    }

    public static final Creator<TouchPacket> CREATOR = new Creator<TouchPacket>() {
        @Override
        public TouchPacket createFromParcel(Parcel in) {
            return new TouchPacket(in);
        }

        @Override
        public TouchPacket[] newArray(int size) {
            return new TouchPacket[size];
        }
    };

    @Override
    public int describeContents() {
        return 0;
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(action);
        dest.writeInt(pointerId);
        dest.writeLong(downTime);
        dest.writeLong(eventTime);
        dest.writeInt(displayId);
        dest.writeTypedList(points);
    }
}