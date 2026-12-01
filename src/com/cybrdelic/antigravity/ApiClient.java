package com.cybrdelic.antigravity;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.util.LruCache;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Pure HttpURLConnection client for the Antigravity PC Bridge with automatic LAN -> Tailscale failover,
 * LRU-cached image downsampling, file upload/download, and full-feature REST helpers.
 */
final class ApiClient {
    private static final String PREF_LAN_URL = "bridgeLanUrl";
    private static final String PREF_TS_URL = "bridgeTailscaleUrl";
    private static final String PREF_TOKEN = "bridgeToken";
    private static final int MAX_DOWNLOAD_BYTES = 18 * 1024 * 1024;

    static final class FilesListing {
        final List<String> workspaces = new ArrayList<>();
        final List<Models.FileEntry> files = new ArrayList<>();
    }

    private final SharedPreferences prefs;
    private final LruCache<String, Bitmap> bitmapCache;
    private String lanUrl;
    private String tailscaleUrl;
    private String token;

    private volatile String activeLabel = "Offline";
    private volatile String activeBaseUrl = "";
    private volatile long lastLatencyMs = -1L;
    private volatile boolean lastLsConnected = false;
    private volatile boolean lastAgyInstalled = false;
    private volatile boolean lastAgyReady = false;

    ApiClient(Context ctx) {
        this.prefs = ctx.getSharedPreferences("antigravity-native", Context.MODE_PRIVATE);
        String defLan = ctx.getString(R.string.default_lan_url);
        String defTs = ctx.getString(R.string.default_tailscale_url);
        String defTok = ctx.getString(R.string.default_bridge_token);

        this.lanUrl = cleanBase(prefs.getString(PREF_LAN_URL, defLan));
        this.tailscaleUrl = cleanBase(prefs.getString(PREF_TS_URL, defTs));
        String savedTok = prefs.getString(PREF_TOKEN, "");
        this.token = (savedTok == null || savedTok.isEmpty()) ? defTok : savedTok;
        if (savedTok == null || savedTok.isEmpty()) {
            prefs.edit().putString(PREF_TOKEN, this.token).apply();
        }

        long maxKb = Math.min(24 * 1024L, (Runtime.getRuntime().maxMemory() / 1024L) / 10L);
        int cacheSizeKb = (int) Math.max(4096L, maxKb);
        this.bitmapCache = new LruCache<String, Bitmap>(cacheSizeKb) {
            @Override
            protected int sizeOf(String key, Bitmap bmp) {
                return Math.max(1, bmp.getAllocationByteCount() / 1024);
            }
        };
    }

    String getLanUrl() { return lanUrl; }
    String getTailscaleUrl() { return tailscaleUrl; }
    String getToken() { return token; }
    String getActiveLabel() { return activeLabel; }
    String getActiveBaseUrl() { return activeBaseUrl; }
    long getLastLatencyMs() { return lastLatencyMs; }
    boolean isLastLsConnected() { return lastLsConnected; }
    boolean isLastAgyInstalled() { return lastAgyInstalled; }
    boolean isLastAgyReady() { return lastAgyReady; }

    void clearBitmapCache() {
        bitmapCache.evictAll();
    }

    String resolveUrl(String urlPath) {
        if (urlPath == null || urlPath.isEmpty()) return "";
        if (urlPath.startsWith("http://") || urlPath.startsWith("https://")) return urlPath;
        String base = activeBaseUrl;
        if (base == null || base.isEmpty()) {
            String[] urls = orderedUrls();
            for (String u : urls) {
                if (u != null && !u.isEmpty()) {
                    base = u;
                    break;
                }
            }
        }
        if (base == null || base.isEmpty()) return urlPath;
        return urlPath.startsWith("/") ? (base + urlPath) : (base + "/" + urlPath);
    }

    void saveConfig(String newLan, String newTs, String newToken) {
        this.lanUrl = cleanBase(newLan);
        this.tailscaleUrl = cleanBase(newTs);
        this.token = newToken != null ? newToken.trim() : "";
        this.activeBaseUrl = "";
        this.activeLabel = "Connecting";
        clearBitmapCache();
        prefs.edit()
            .putString(PREF_LAN_URL, lanUrl)
            .putString(PREF_TS_URL, tailscaleUrl)
            .putString(PREF_TOKEN, token)
            .apply();
    }

    private static String cleanBase(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        while (t.endsWith("/")) t = t.substring(0, t.length() - 1);
        if (!t.isEmpty() && !t.startsWith("http://") && !t.startsWith("https://")) {
            t = "http://" + t;
        }
        return t;
    }

    Models.HealthInfo checkHealth() {
        Models.HealthInfo info = new Models.HealthInfo();
        String[] urls = orderedUrls();
        String[] labels = orderedLabels();
        Exception lastErr = null;
        for (int i = 0; i < urls.length; i++) {
            String base = urls[i];
            if (base.isEmpty()) continue;
            long t0 = System.currentTimeMillis();
            try {
                JSONObject res = rawRequest(base + "/health", "GET", null, i == 0 ? 1500 : 2800, 3500);
                long dt = System.currentTimeMillis() - t0;
                info.ok = res.optBoolean("ok", false);
                info.lsConnected = res.optBoolean("lsConnected", false);
                info.agyInstalled = res.optBoolean("agyInstalled", false);
                info.agyReady = res.optBoolean("agyReady", false);
                info.endpointLabel = labels[i];
                info.baseUrl = base;
                info.latencyMs = dt;
                activeLabel = labels[i];
                activeBaseUrl = base;
                lastLatencyMs = dt;
                lastLsConnected = info.lsConnected;
                lastAgyInstalled = info.agyInstalled;
                lastAgyReady = info.agyReady;
                return info;
            } catch (Exception e) {
                lastErr = e;
            }
        }
        activeLabel = "Offline";
        lastLatencyMs = -1L;
        info.ok = false;
        info.endpointLabel = "Offline";
        info.error = lastErr != null ? lastErr.getMessage() : "Bridge unreachable";
        return info;
    }

    List<Models.ConversationItem> listConversations(boolean includeArchived) throws Exception {
        JSONObject obj = requestApi("/api/conversations?pageSize=40&includeArchived=" + includeArchived, "GET", null);
        return parseConversationArray(obj.optJSONArray("conversations"));
    }

    List<Models.ConversationItem> searchConversations(String query) throws Exception {
        String q = URLEncoder.encode(query != null ? query : "", "UTF-8");
        JSONObject obj = requestApi("/api/search?q=" + q, "GET", null);
        return parseConversationArray(obj.optJSONArray("results"));
    }

    Models.UsageSummary getUsage() throws Exception {
        JSONObject obj = requestApi("/api/usage", "GET", null, 20000);
        return Models.parseUsageSummary(obj);
    }

    Models.TranscriptPayload getTranscript(String id, int afterStep) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(id, "UTF-8") + "/transcript?afterStep=" + afterStep;
        JSONObject obj = requestApi(path, "GET", null);
        return Models.parseTranscript(obj);
    }

    String getArtifactContent(String convId, String filename) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/artifacts/" + URLEncoder.encode(filename, "UTF-8");
        JSONObject obj = requestApi(path, "GET", null);
        return obj.optString("content", "");
    }

    FilesListing listFiles(String convId, String query) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/files?q=" + URLEncoder.encode(query != null ? query : "", "UTF-8");
        JSONObject obj = requestApi(path, "GET", null);
        FilesListing out = new FilesListing();
        JSONArray ws = obj.optJSONArray("workspaces");
        if (ws != null) {
            for (int i = 0; i < ws.length(); i++) {
                String w = ws.optString(i, "");
                if (!w.isEmpty()) out.workspaces.add(w);
            }
        }
        JSONArray fs = obj.optJSONArray("files");
        if (fs != null) {
            for (int i = 0; i < fs.length(); i++) {
                JSONObject fo = fs.optJSONObject(i);
                if (fo == null) continue;
                Models.FileEntry e = new Models.FileEntry();
                e.name = fo.optString("name", "");
                e.relPath = fo.optString("relPath", e.name);
                e.path = fo.optString("path", "");
                e.root = fo.optString("root", "");
                e.kind = fo.optString("kind", "file");
                e.sizeBytes = fo.optLong("sizeBytes", 0L);
                if (!e.path.isEmpty()) out.files.add(e);
            }
        }
        return out;
    }

    Models.FilePreview getFilePreview(String convId, String filePath) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/file?path=" + URLEncoder.encode(filePath != null ? filePath : "", "UTF-8");
        JSONObject obj = requestApi(path, "GET", null);
        Models.FilePreview fp = new Models.FilePreview();
        fp.name = obj.optString("name", "");
        fp.path = obj.optString("path", "");
        fp.mimeType = obj.optString("mimeType", "text/plain");
        fp.sizeBytes = obj.optLong("sizeBytes", 0L);
        fp.isImage = obj.optBoolean("isImage", false);
        fp.isPdf = obj.optBoolean("isPdf", false);
        fp.isBinary = obj.optBoolean("isBinary", false);
        fp.truncated = obj.optBoolean("truncated", false);
        fp.urlPath = obj.optString("urlPath", "");
        fp.content = obj.optString("content", "");
        return fp;
    }

    List<Models.GitRepoChanges> getGitDiff(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/git";
        JSONObject obj = requestApi(path, "GET", null);
        List<Models.GitRepoChanges> out = new ArrayList<>();
        JSONArray repos = obj.optJSONArray("repos");
        if (repos != null) {
            for (int i = 0; i < repos.length(); i++) {
                JSONObject ro = repos.optJSONObject(i);
                if (ro == null) continue;
                Models.GitRepoChanges rc = new Models.GitRepoChanges();
                rc.workspace = ro.optString("workspace", "");
                rc.workspaceName = ro.optString("workspaceName", "");
                rc.branch = ro.optString("branch", "");
                JSONArray fs = ro.optJSONArray("files");
                if (fs != null) {
                    for (int j = 0; j < fs.length(); j++) {
                        JSONObject fo = fs.optJSONObject(j);
                        if (fo == null) continue;
                        Models.GitFileChange gf = new Models.GitFileChange();
                        gf.status = fo.optString("status", "M");
                        gf.name = fo.optString("name", "");
                        gf.path = fo.optString("path", "");
                        gf.relPath = fo.optString("relPath", gf.name);
                        gf.added = fo.optInt("added", 0);
                        gf.removed = fo.optInt("removed", 0);
                        gf.diff = fo.optString("diff", "");
                        rc.files.add(gf);
                    }
                }
                out.add(rc);
            }
        }
        return out;
    }

    List<Models.ConversationItem> getSubagents(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/subagents";
        JSONObject obj = requestApi(path, "GET", null);
        return parseConversationArray(obj.optJSONArray("subagents"));
    }

    Models.AttachmentDraft uploadAttachment(String convIdOrNull, String filename, String mimeType, byte[] data) throws Exception {
        JSONObject body = new JSONObject();
        body.put("filename", filename != null && !filename.isEmpty() ? filename : "upload.bin");
        body.put("mimeType", mimeType != null && !mimeType.isEmpty() ? mimeType : "application/octet-stream");
        body.put("base64Data", Base64.encodeToString(data, Base64.NO_WRAP));
        String endpoint = (convIdOrNull != null && !convIdOrNull.isEmpty())
            ? ("/api/conversations/" + URLEncoder.encode(convIdOrNull, "UTF-8") + "/upload")
            : "/api/uploads";
        JSONObject res = requestApi(endpoint, "POST", body, 35000);
        Models.AttachmentDraft d = new Models.AttachmentDraft();
        d.name = res.optString("name", filename);
        d.path = res.optString("path", "");
        d.mimeType = res.optString("mimeType", mimeType);
        d.sizeBytes = res.optLong("sizeBytes", data.length);
        d.urlPath = res.optString("urlPath", "");
        d.isQuote = false;
        return d;
    }

    Models.ConversationItem createConversation(String title, String projectId, String model, String prompt) throws Exception {
        return createConversation(title, projectId, model, prompt, null, "");
    }

    Models.ConversationItem createConversation(String title, String projectId, String model, String prompt, List<Models.AttachmentDraft> attachments) throws Exception {
        return createConversation(title, projectId, model, prompt, attachments, "");
    }

    Models.ConversationItem createConversation(String title, String projectId, String model, String prompt, List<Models.AttachmentDraft> attachments, String mode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt);
        body.put("model", model != null ? model : "pro");
        if (mode != null && !mode.trim().isEmpty()) body.put("mode", mode.trim());
        if (title != null && !title.trim().isEmpty()) body.put("title", title.trim());
        if (projectId != null && !projectId.trim().isEmpty() && !"outside-of-project".equals(projectId)) {
            body.put("projectId", projectId.trim());
        }
        putAttachmentsJson(body, attachments);
        JSONObject res = requestApi("/api/conversations", "POST", body, 35000);
        return Models.parseConversation(res.optJSONObject("conversation"));
    }

    Models.BtwResult sendBtw(String convIdOrNull, String question) throws Exception {
        JSONObject body = new JSONObject();
        body.put("question", question != null ? question : "");
        String path = (convIdOrNull != null && !convIdOrNull.isEmpty())
            ? ("/api/conversations/" + URLEncoder.encode(convIdOrNull, "UTF-8") + "/btw")
            : "/api/btw";
        JSONObject res = requestApi(path, "POST", body, 95000);
        Models.BtwResult out = new Models.BtwResult();
        out.ok = res.optBoolean("ok", false);
        out.needsAgyLogin = res.optBoolean("needsAgyLogin", false);
        out.response = res.optString("response", "");
        out.error = res.optString("error", "");
        out.durationSeconds = res.optDouble("durationSeconds", 0.0);
        out.totalTokens = res.optLong("totalTokens", 0L);
        return out;
    }

    void resolvePermission(String convId, String requestId, String optionId, boolean cancelled) throws Exception {
        JSONObject body = new JSONObject();
        body.put("requestId", requestId);
        if (optionId != null && !optionId.isEmpty()) body.put("optionId", optionId);
        body.put("cancelled", cancelled);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/permission";
        requestApi(path, "POST", body, 15000);
    }

    Models.ConversationItem sendFollowup(String convId, String prompt, String model) throws Exception {
        return sendFollowup(convId, prompt, model, null);
    }

    Models.ConversationItem sendFollowup(String convId, String prompt, String model, List<Models.AttachmentDraft> attachments) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt);
        body.put("model", model != null ? model : "pro");
        putAttachmentsJson(body, attachments);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/followup";
        JSONObject res = requestApi(path, "POST", body, 25000);
        return Models.parseConversation(res.optJSONObject("conversation"));
    }

    void sendMessageInChat(String convId, String prompt, List<Models.AttachmentDraft> attachments) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt);
        putAttachmentsJson(body, attachments);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/message";
        requestApi(path, "POST", body, 25000);
    }

    void stopConversation(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/stop";
        requestApi(path, "POST", new JSONObject(), 18000);
    }

    Models.ConversationItem updateConversation(String convId, JSONObject annotations) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8");
        JSONObject res = requestApi(path, "PATCH", annotations);
        JSONObject conv = res.optJSONObject("conversation");
        return Models.parseConversation(conv != null ? conv : res);
    }

    void deleteConversation(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8");
        requestApi(path, "DELETE", null);
    }

    static Bitmap decodeSampledBitmap(byte[] bytes, int maxDimPx) throws Exception {
        if (bytes == null || bytes.length == 0) {
            throw new Exception("Empty image payload");
        }
        int targetMax = Math.max(200, maxDimPx);
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw new Exception("Unsupported or invalid image data");
        }
        int sample = 1;
        int w = bounds.outWidth;
        int h = bounds.outHeight;
        while ((w / sample) > targetMax * 1.35 || (h / sample) > targetMax * 1.35) {
            sample *= 2;
        }
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = Math.max(1, sample);
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        if (decoded == null) {
            throw new Exception("Failed to decode image");
        }
        return decoded;
    }

    Bitmap fetchBitmap(String urlPathOrUrl, int maxDimPx) throws Exception {
        if (urlPathOrUrl == null || urlPathOrUrl.trim().isEmpty()) {
            throw new Exception("Empty image URL");
        }
        int targetMax = Math.max(200, maxDimPx);
        String cacheKey = urlPathOrUrl + "#" + targetMax;
        Bitmap cached = bitmapCache.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        byte[] bytes = fetchRawBytes(urlPathOrUrl);
        Bitmap decoded = decodeSampledBitmap(bytes, targetMax);
        bitmapCache.put(cacheKey, decoded);
        return decoded;
    }

    byte[] fetchRawBytes(String urlPathOrUrl) throws Exception {
        if (urlPathOrUrl == null || urlPathOrUrl.trim().isEmpty()) {
            throw new Exception("Empty URL");
        }
        String clean = urlPathOrUrl.trim();
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            return rawBytes(clean, isOwnBridgeUrl(clean), 5000, 20000);
        }
        String rel = clean.startsWith("/") ? clean : ("/" + clean);
        String[] urls = orderedUrls();
        String[] labels = orderedLabels();
        Exception lastErr = null;
        for (int i = 0; i < urls.length; i++) {
            String base = urls[i];
            if (base.isEmpty()) continue;
            try {
                int cTimeout = (i == 0 && "LAN".equals(labels[i])) ? 1800 : 3800;
                byte[] bytes = rawBytes(base + rel, true, cTimeout, 20000);
                activeBaseUrl = base;
                activeLabel = labels[i];
                return bytes;
            } catch (Exception e) {
                lastErr = e;
                if (e instanceof HttpStatusException && ((HttpStatusException) e).status >= 400) {
                    throw e;
                }
            }
        }
        throw (lastErr != null ? lastErr : new Exception("Bridge unreachable"));
    }

    File downloadToCacheFile(Context ctx, String urlPathOrUrl, String preferredName) throws Exception {
        byte[] bytes = fetchRawBytes(urlPathOrUrl);
        File dir = new File(ctx.getCacheDir(), "ag_media");
        if (!dir.exists()) dir.mkdirs();
        String safe = (preferredName != null ? preferredName : "file.bin").replaceAll("[^a-zA-Z0-9._-]", "_");
        if (safe.isEmpty()) safe = "file.bin";
        File out = new File(dir, safe);
        try (FileOutputStream fos = new FileOutputStream(out)) {
            fos.write(bytes);
        }
        return out;
    }

    private boolean isOwnBridgeUrl(String fullUrl) {
        if (fullUrl == null) return false;
        if (!lanUrl.isEmpty() && fullUrl.startsWith(lanUrl)) return true;
        return !tailscaleUrl.isEmpty() && fullUrl.startsWith(tailscaleUrl);
    }

    private static void putAttachmentsJson(JSONObject body, List<Models.AttachmentDraft> attachments) {
        if (attachments == null || attachments.isEmpty()) return;
        JSONArray arr = new JSONArray();
        for (Models.AttachmentDraft a : attachments) {
            if (a == null || a.isQuote || a.path == null || a.path.isEmpty()) continue;
            JSONObject ao = new JSONObject();
            try {
                ao.put("name", a.name != null ? a.name : "file");
                ao.put("path", a.path);
                arr.put(ao);
            } catch (Exception ignored) {}
        }
        if (arr.length() > 0) {
            try { body.put("attachments", arr); } catch (Exception ignored) {}
        }
    }

    private static List<Models.ConversationItem> parseConversationArray(JSONArray arr) {
        List<Models.ConversationItem> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                out.add(Models.parseConversation(arr.optJSONObject(i)));
            }
        }
        return out;
    }

    private String[] orderedUrls() {
        if (!activeBaseUrl.isEmpty() && activeBaseUrl.equals(tailscaleUrl) && !lanUrl.isEmpty()) {
            return new String[]{tailscaleUrl, lanUrl};
        }
        return new String[]{lanUrl, tailscaleUrl};
    }

    private String[] orderedLabels() {
        if (!activeBaseUrl.isEmpty() && activeBaseUrl.equals(tailscaleUrl) && !lanUrl.isEmpty()) {
            return new String[]{"Tailscale", "LAN"};
        }
        return new String[]{"LAN", "Tailscale"};
    }

    private JSONObject requestApi(String path, String method, JSONObject body) throws Exception {
        return requestApi(path, method, body, 16000);
    }

    private JSONObject requestApi(String path, String method, JSONObject body, int readTimeoutMs) throws Exception {
        String[] urls = orderedUrls();
        String[] labels = orderedLabels();
        Exception lastErr = null;
        for (int i = 0; i < urls.length; i++) {
            String base = urls[i];
            if (base.isEmpty()) continue;
            long t0 = System.currentTimeMillis();
            try {
                int cTimeout = (i == 0 && "LAN".equals(labels[i])) ? 1600 : 3500;
                JSONObject res = rawRequest(base + path, method, body, cTimeout, readTimeoutMs);
                long dt = System.currentTimeMillis() - t0;
                activeBaseUrl = base;
                activeLabel = labels[i];
                lastLatencyMs = dt;
                lastLsConnected = true;
                return res;
            } catch (Exception e) {
                lastErr = e;
                if (e instanceof HttpStatusException && ((HttpStatusException) e).status >= 400) {
                    throw e;
                }
            }
        }
        activeLabel = "Offline";
        lastLatencyMs = -1L;
        throw (lastErr != null ? lastErr : new Exception("Bridge unreachable"));
    }

    private static final class HttpStatusException extends Exception {
        final int status;
        HttpStatusException(int status, String msg) {
            super(msg);
            this.status = status;
        }
    }

    private JSONObject rawRequest(String fullUrl, String method, JSONObject body, int connectTimeoutMs, int readTimeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(fullUrl).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("Accept", "application/json");
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(bytes);
                }
            }
            int code = conn.getResponseCode();
            InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line).append('\n');
                }
            }
            String respText = sb.toString().trim();
            if (code < 200 || code >= 300) {
                String msg = "HTTP " + code;
                try {
                    JSONObject errObj = new JSONObject(respText);
                    if (errObj.has("error")) msg = errObj.optString("error", msg);
                } catch (Exception ignored) {}
                throw new HttpStatusException(code, msg);
            }
            return respText.isEmpty() ? new JSONObject() : new JSONObject(respText);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private byte[] rawBytes(String fullUrl, boolean sendAuth, int connectTimeoutMs, int readTimeoutMs) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(fullUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            if (sendAuth && token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                throw new HttpStatusException(code, "HTTP " + code);
            }
            try (InputStream is = conn.getInputStream();
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[16384];
                int n;
                int total = 0;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (total > MAX_DOWNLOAD_BYTES) {
                        throw new Exception("File exceeds 18 MB preview limit");
                    }
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
