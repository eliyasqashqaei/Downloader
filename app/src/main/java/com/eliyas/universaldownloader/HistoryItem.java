package com.eliyas.universaldownloader;

/** One saved download. */
public class HistoryItem {
    public String title;
    public String uri;      // content:// (MediaStore) or file:// (Android 7-9)
    public String mime;
    public boolean audio;
    public long size;
    public long time;
}
