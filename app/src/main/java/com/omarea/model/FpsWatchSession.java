package com.omarea.model;

import android.graphics.drawable.Drawable;

public class FpsWatchSession {
    public Long sessionId;
    public String packageName;
    public Long beginTime;
    public Long endTime = -1L;
    public String uperfStatus = "";
    public String asoptStatus = "";
    public int sampleCount = 0;
    public float avgFps = 0f;
    public String appName;
    public Drawable appIcon;
}
