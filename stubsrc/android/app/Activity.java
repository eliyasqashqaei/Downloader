package android.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.IntentFilter;
import android.os.Bundle;
import android.view.View;

public class Activity extends Context {
    public static final String DOWNLOAD_SERVICE = "download";
    public static final int MODE_PRIVATE = 0;

    protected void onCreate(Bundle state) {}
    protected void onDestroy() {}
    public void setContentView(int layoutResId) {}
    public void setContentView(View view) {}
    public View findViewById(int id) { return null; }
    public void registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {}
    public void unregisterReceiver(BroadcastReceiver receiver) {}
    public android.content.SharedPreferences getPreferences(int mode) { return null; }
    public java.io.File getExternalFilesDir(String type) {
        return new java.io.File(android.os.Environment.getExternalStorageDirectory(),
                "Android/data/com.app.universaldownloader/files/" + type);
    }
}
