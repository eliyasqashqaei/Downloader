package android.net;

import java.io.File;

public class Uri {
    public static Uri parse(String uri) { return null; }
    public static Uri fromFile(File file) { return parse("file://" + file.getAbsolutePath()); }
}
