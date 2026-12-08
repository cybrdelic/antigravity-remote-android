package android.content;
import android.net.ConnectivityManager;
import java.io.File;
public final class Context {
    public static final int MODE_PRIVATE = 0;
    private final SharedPreferences prefs = new SharedPreferences();
    private final ConnectivityManager connectivity = new ConnectivityManager();
    public SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
    public String getString(int id) { return ""; }
    public <T> T getSystemService(Class<T> serviceClass) { return serviceClass.cast(connectivity); }
    public File getCacheDir() { throw new UnsupportedOperationException(); }
}
