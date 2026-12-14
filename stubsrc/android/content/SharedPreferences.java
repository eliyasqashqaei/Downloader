package android.content;

public class SharedPreferences {
    public String getString(String key, String def) { return def; }
    public Editor edit() { return null; }

    public interface Editor {
        Editor putString(String key, String value);
        void apply();
    }
}
