package android.content;
import java.util.HashMap;
import java.util.Map;
public final class SharedPreferences {
    private final Map<String, String> prefs = new HashMap<>();
    public String getString(String key, String def) { return prefs.getOrDefault(key, def); }
    public Editor edit() { return new Editor(); }
    public final class Editor {
        public Editor putString(String key, String value) { prefs.put(key, value); return this; }
        public void apply() { }
    }
}
