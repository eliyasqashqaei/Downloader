package android.os;

import java.io.File;

public class Environment {
    public static final String DIRECTORY_DOWNLOADS = "downloads";
    public static File getExternalStorageDirectory() { return new File("/sdcard"); }
}
