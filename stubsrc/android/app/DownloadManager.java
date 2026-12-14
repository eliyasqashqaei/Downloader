package android.app;

import android.content.Context;
import android.net.Uri;

public class DownloadManager extends Context {
    public static final String ACTION_DOWNLOAD_COMPLETE = "android.intent.action.DOWNLOAD_COMPLETE";
    public static final String EXTRA_DOWNLOAD_ID = "android.intent.extra.DOWNLOAD_ID";

    public static class Request {
        public static final int VISIBILITY_VISIBLE_NOTIFY_COMPLETED = 2;

        public Request(Uri uri) {}

        public Request setTitle(String title) { return this; }
        public Request setDescription(String description) { return this; }
        public Request setMimeType(String mimeType) { return this; }
        public Request setNotificationVisibility(int visibility) { return this; }
        public Request allowScanningByMediaScanner() { return this; }
        public Request setDestinationUri(Uri uri) { return this; }
    }

    public long enqueue(Request request) { return 0; }
}
