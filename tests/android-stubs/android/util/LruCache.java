package android.util;
import java.util.HashMap;
import java.util.Map;
public class LruCache<K,V> {
    private final Map<K,V> values = new HashMap<>();
    public LruCache(int maxSize) { }
    protected int sizeOf(K key, V value) { return 1; }
    public V get(K key) { return values.get(key); }
    public V put(K key, V value) { return values.put(key, value); }
    public void evictAll() { values.clear(); }
}
