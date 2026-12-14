package android.content;

public class Context {
    public Object getSystemService(String name) { return null; }
    public String getString(int id) { return ""; }
    public android.content.SharedPreferences getPreferences(int mode) { return null; }
    public void registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {}
    public void unregisterReceiver(BroadcastReceiver receiver) {}
}
