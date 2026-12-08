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
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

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

    static final class WorkspacesListing {
        String defaultWorkspace = "";
        final List<Models.WorkspaceInfo> workspaces = new ArrayList<>();
    }

    private final SharedPreferences prefs;
    private final LruCache<String, Bitmap> bitmapCache;
    private final LruCache<String, Models.TranscriptPayload> transcriptCache = new LruCache<>(24);
    private final ConcurrentHashMap<String, String> transcriptEtags = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> listEtags = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Integer> bitmapEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, List<Models.ConversationItem>> listCache = new ConcurrentHashMap<>();
    private volatile List<Models.ProviderModelCatalog> cachedProviderCatalogs = null;
    private volatile List<ProviderLimits.BankedReset> lastGeminiBankedResets = Collections.emptyList();
    private String lanUrl;
    private String tailscaleUrl;
    private String token;

    private volatile String activeLabel = "Offline";
    private volatile String activeBaseUrl = "";
    private volatile long lastLatencyMs = -1L;
    private volatile boolean lastLsConnected = false;
    private volatile boolean lastAgyInstalled = false;
    private volatile boolean lastAgyReady = false;
    private volatile boolean lastCodexEnabled = false;
    private volatile boolean lastClaudeEnabled = false;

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

    Map<String, String> getAuthHeaders() {
        Map<String, String> headers = new HashMap<>();
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        return headers;
    }
    String getActiveLabel() { return activeLabel; }
    String getActiveBaseUrl() { return activeBaseUrl; }
    long getLastLatencyMs() { return lastLatencyMs; }
    boolean isLastLsConnected() { return lastLsConnected; }
    boolean isLastAgyInstalled() { return lastAgyInstalled; }
    boolean isLastAgyReady() { return lastAgyReady; }
    boolean isLastCodexEnabled() { return lastCodexEnabled; }
    boolean isLastClaudeEnabled() { return lastClaudeEnabled; }

    void clearBitmapCache() {
        bitmapCache.evictAll();
    }

    void reloadFromPrefs() {
        String l = prefs.getString(PREF_LAN_URL, lanUrl);
        String t = prefs.getString(PREF_TS_URL, tailscaleUrl);
        String tk = prefs.getString(PREF_TOKEN, token);
        this.lanUrl = cleanBase(l);
        this.tailscaleUrl = cleanBase(t);
        if (tk != null && !tk.isEmpty()) this.token = tk;
    }

    void invalidateBitmapUrl(String urlPrefix) {
        if (urlPrefix == null || urlPrefix.isEmpty()) return;
        Integer prev = bitmapEpochs.get(urlPrefix);
        bitmapEpochs.put(urlPrefix, (prev != null ? prev : 0) + 1);
    }

    Models.TranscriptPayload getCachedTranscript(String convId) {
        if (convId == null || convId.isEmpty()) return null;
        synchronized (transcriptCache) {
            return transcriptCache.get(convId);
        }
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
        synchronized (transcriptCache) {
            transcriptCache.evictAll();
        }
        transcriptEtags.clear();
        listEtags.clear();
        listCache.clear();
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
                info.codexEnabled = res.optBoolean("codexEnabled", false);
                info.claudeEnabled = res.optBoolean("claudeEnabled", false);
                info.codexRunningCount = res.optInt("codexRunningCount", 0);
                info.claudeRunningCount = res.optInt("claudeRunningCount", 0);
                info.endpointLabel = labels[i];
                info.baseUrl = base;
                info.latencyMs = dt;
                activeLabel = labels[i];
                activeBaseUrl = base;
                lastLatencyMs = dt;
                lastLsConnected = info.lsConnected;
                lastAgyInstalled = info.agyInstalled;
                lastAgyReady = info.agyReady;
                lastCodexEnabled = info.codexEnabled;
                lastClaudeEnabled = info.claudeEnabled;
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
        String key = "list:" + includeArchived;
        String cachedEtag = listCache.containsKey(key) ? listEtags.get(key) : null;
        RawHttpResp resp = requestApiWithEtag(
            "/api/conversations?pageSize=40&includeArchived=" + includeArchived,
            "GET", null, 16000, cachedEtag);
        if (resp.notModified) {
            List<Models.ConversationItem> cached = listCache.get(key);
            if (cached != null) return new ArrayList<>(cached);
        }
        JSONObject obj = resp.json();
        List<Models.ConversationItem> items = parseConversationArray(obj.optJSONArray("conversations"));
        listCache.put(key, new ArrayList<>(items));
        if (resp.etag != null && !resp.etag.isEmpty()) {
            listEtags.put(key, resp.etag);
        }
        return items;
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

    List<ProviderLimits.BankedReset> getLastGeminiBankedResets() {
        return lastGeminiBankedResets;
    }

    List<ProviderLimits.Account> getProviderLimits() throws Exception {
        JSONObject obj = requestApi("/api/usage/providers", "GET", null, 15000);
        lastGeminiBankedResets = ProviderLimits.parseGeminiBankedResets(obj);
        return ProviderLimits.parse(obj);
    }

    List<ProviderLimits.Account> probeProviderLimits() throws Exception {
        JSONObject obj = requestApi("/api/usage/providers/probe", "POST", new JSONObject(), 22000);
        lastGeminiBankedResets = ProviderLimits.parseGeminiBankedResets(obj);
        return ProviderLimits.parse(obj);
    }

    List<ProviderLimits.Account> claimAntigravityReset(String resetId, String project) throws Exception {
        JSONObject body = new JSONObject();
        body.put("resetId", resetId != null ? resetId : "");
        if (project != null && !project.isEmpty()) body.put("project", project);
        JSONObject obj = requestApi("/api/usage/antigravity/claim-reset", "POST", body, 15000);
        lastGeminiBankedResets = ProviderLimits.parseGeminiBankedResets(obj);
        return ProviderLimits.parse(obj);
    }

    List<Models.ProviderModelCatalog> getProviderModels(boolean forceRefresh) throws Exception {
        if (!forceRefresh && cachedProviderCatalogs != null && !cachedProviderCatalogs.isEmpty()) {
            return cachedProviderCatalogs;
        }
        String path = forceRefresh ? "/api/models/providers?refresh=1" : "/api/models/providers";
        JSONObject obj = requestApi(path, "GET", null, 18000);
        List<Models.ProviderModelCatalog> cats = Models.parseProviderModelsResponse(obj);
        if (!cats.isEmpty()) cachedProviderCatalogs = cats;
        return cats;
    }

    List<Models.ProviderModelCatalog> getCachedProviderModels() {
        return cachedProviderCatalogs;
    }

    WorkspacesListing getWorkspaces() throws Exception {
        JSONObject obj = requestApi("/api/workspaces", "GET", null, 12000);
        WorkspacesListing out = new WorkspacesListing();
        String[] defOut = new String[1];
        out.workspaces.addAll(Models.parseWorkspacesResponse(obj, defOut));
        out.defaultWorkspace = defOut[0] != null ? defOut[0] : "";
        return out;
    }

    Models.TranscriptPayload getTranscriptPage(String id, String cursor, int limit) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(id, "UTF-8")
            + "/transcript?limit=" + Math.max(10, limit)
            + (cursor != null && !cursor.isEmpty() ? ("&cursor=" + URLEncoder.encode(cursor, "UTF-8")) : "");
        JSONObject obj = requestApi(path, "GET", null, 18000);
        return Models.parseTranscript(obj);
    }

    Models.TranscriptPayload getTranscript(String id, int afterStep) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(id, "UTF-8") + "/transcript?afterStep=" + afterStep;
        String cachedEtag = null;
        Models.TranscriptPayload cached = null;
        if (afterStep == -1) {
            cached = getCachedTranscript(id);
            if (cached != null) cachedEtag = transcriptEtags.get(id);
        }
        RawHttpResp resp = requestApiWithEtag(path, "GET", null, 16000, cachedEtag);
        if (resp.notModified && cached != null) {
            return cached;
        }
        Models.TranscriptPayload payload = Models.parseTranscript(resp.json());
        if (afterStep == -1 && payload != null) {
            synchronized (transcriptCache) {
                transcriptCache.put(id, payload);
            }
            if (resp.etag != null && !resp.etag.isEmpty()) {
                transcriptEtags.put(id, resp.etag);
            } else {
                transcriptEtags.remove(id);
            }
        }
        return payload;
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
        fp.isVideo = obj.optBoolean("isVideo", false);
        fp.isAudio = obj.optBoolean("isAudio", false);
        fp.isBinary = obj.optBoolean("isBinary", false);
        fp.truncated = obj.optBoolean("truncated", false);
        fp.urlPath = obj.optString("urlPath", "");
        fp.thumbUrlPath = obj.optString("thumbUrlPath", "");
        fp.content = obj.optString("content", "");
        return fp;
    }

    private static List<Models.GitRepoChanges> parseGitReposArray(JSONArray repos) {
        List<Models.GitRepoChanges> out = new ArrayList<>();
        if (repos == null) return out;
        for (int i = 0; i < repos.length(); i++) {
            JSONObject ro = repos.optJSONObject(i);
            if (ro == null) continue;
            Models.GitRepoChanges rc = new Models.GitRepoChanges();
            rc.workspace = ro.optString("workspace", "");
            rc.workspaceName = ro.optString("workspaceName", "");
            rc.branch = ro.optString("branch", "");
            rc.ahead = ro.optInt("ahead", 0);
            rc.behind = ro.optInt("behind", 0);
            rc.stashCount = ro.optInt("stashCount", 0);
            JSONArray brs = ro.optJSONArray("branches");
            if (brs != null) {
                for (int b = 0; b < brs.length(); b++) {
                    String bn = brs.optString(b, "").trim();
                    if (!bn.isEmpty()) rc.branches.add(bn);
                }
            }
            rc.stagedCount = ro.optInt("stagedCount", 0);
            rc.unstagedCount = ro.optInt("unstagedCount", 0);
            JSONArray fs = ro.optJSONArray("files");
            if (fs != null) {
                for (int j = 0; j < fs.length(); j++) {
                    JSONObject fo = fs.optJSONObject(j);
                    if (fo == null) continue;
                    Models.GitFileChange gf = new Models.GitFileChange();
                    gf.status = fo.optString("status", "M");
                    gf.staged = fo.optBoolean("staged", false);
                    gf.unstaged = fo.optBoolean("unstaged", true);
                    gf.name = fo.optString("name", "");
                    gf.path = fo.optString("path", "");
                    gf.relPath = fo.optString("relPath", gf.name);
                    gf.added = fo.optInt("added", 0);
                    gf.removed = fo.optInt("removed", 0);
                    gf.diff = fo.optString("diff", "");
                    rc.files.add(gf);
                }
            }
            JSONArray commits = ro.optJSONArray("recentCommits");
            if (commits != null) {
                for (int k = 0; k < commits.length(); k++) {
                    JSONObject co = commits.optJSONObject(k);
                    if (co == null) continue;
                    Models.GitCommitItem ci = new Models.GitCommitItem();
                    ci.hash = co.optString("hash", "");
                    ci.message = co.optString("message", "");
                    ci.author = co.optString("author", "");
                    ci.relativeTime = co.optString("relativeTime", "");
                    if (!ci.hash.isEmpty() || !ci.message.isEmpty()) rc.recentCommits.add(ci);
                }
            }
            out.add(rc);
        }
        return out;
    }

    List<Models.GitRepoChanges> getGitDiff(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/git";
        JSONObject obj = requestApi(path, "GET", null);
        return parseGitReposArray(obj.optJSONArray("repos"));
    }

    List<Models.GitRepoChanges> runGitAction(String convId, String workspace, String action,
                                             String filePath, String message, boolean stageAll) throws Exception {
        return runGitAction(convId, workspace, action, filePath, message, stageAll, "", false);
    }

    List<Models.GitRepoChanges> runGitAction(String convId, String workspace, String action,
                                             String filePath, String message, boolean stageAll,
                                             String branch, boolean confirm) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/git/action";
        JSONObject body = new JSONObject();
        if (workspace != null && !workspace.isEmpty()) body.put("workspace", workspace);
        body.put("action", action != null ? action : "");
        if (filePath != null && !filePath.isEmpty()) body.put("filePath", filePath);
        if (message != null && !message.isEmpty()) body.put("message", message);
        if (branch != null && !branch.isEmpty()) body.put("branch", branch);
        if (confirm) body.put("confirm", true);
        body.put("stageAll", stageAll);
        JSONObject res = requestApi(path, "POST", body, 20000);
        return parseGitReposArray(res.optJSONArray("repos"));
    }

    Models.TranscriptPayload getSubagentTranscript(String convId, String subagentId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/subagents/" + URLEncoder.encode(subagentId, "UTF-8") + "/transcript";
        JSONObject obj = requestApi(path, "GET", null, 20000);
        return Models.parseTranscript(obj);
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
        return createConversation(title, projectId, "", "", model, "", "", prompt, attachments, mode);
    }

    Models.ConversationItem createConversation(String title, String projectId, String cwd, String provider,
                                               String model, String effort, String approvalMode,
                                               String prompt, List<Models.AttachmentDraft> attachments, String mode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt != null ? prompt : "");
        if (provider != null && !provider.trim().isEmpty()) body.put("provider", provider.trim());
        body.put("model", model != null && !model.trim().isEmpty() ? model.trim() : "pro");
        if (effort != null && !effort.trim().isEmpty()) body.put("effort", effort.trim());
        if (approvalMode != null && !approvalMode.trim().isEmpty()) body.put("approvalMode", approvalMode.trim());
        if (mode != null && !mode.trim().isEmpty()) body.put("mode", mode.trim());
        if (title != null && !title.trim().isEmpty()) body.put("title", title.trim());
        if (cwd != null && !cwd.trim().isEmpty()) body.put("cwd", cwd.trim());
        if (projectId != null && !projectId.trim().isEmpty() && !"outside-of-project".equals(projectId)) {
            body.put("projectId", projectId.trim());
        }
        putAttachmentsJson(body, attachments);
        JSONObject res = requestApi("/api/conversations", "POST", body, 45000);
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
        resolvePermission(convId, requestId, optionId, cancelled, null);
    }

    void resolvePermission(String convId, String requestId, String optionId, boolean cancelled, Map<String, String> answers) throws Exception {
        JSONObject body = new JSONObject();
        body.put("requestId", requestId);
        if (optionId != null && !optionId.isEmpty()) body.put("optionId", optionId);
        body.put("cancelled", cancelled);
        if (answers != null && !answers.isEmpty()) {
            JSONObject aObj = new JSONObject();
            for (Map.Entry<String, String> e : answers.entrySet()) {
                aObj.put(e.getKey(), e.getValue());
            }
            body.put("answers", aObj);
        }
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/permission";
        requestApi(path, "POST", body, 15000);
    }

    Models.ConversationItem sendFollowup(String convId, String prompt, String model) throws Exception {
        return sendFollowup(convId, prompt, model, "", "", null);
    }

    Models.ConversationItem sendFollowup(String convId, String prompt, String model, List<Models.AttachmentDraft> attachments) throws Exception {
        return sendFollowup(convId, prompt, model, "", "", attachments);
    }

    Models.ConversationItem sendFollowup(String convId, String prompt, String model, String effort, String approvalMode, List<Models.AttachmentDraft> attachments) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt != null ? prompt : "");
        body.put("model", model != null && !model.trim().isEmpty() ? model.trim() : "pro");
        if (effort != null && !effort.trim().isEmpty()) body.put("effort", effort.trim());
        if (approvalMode != null && !approvalMode.trim().isEmpty()) body.put("approvalMode", approvalMode.trim());
        putAttachmentsJson(body, attachments);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/followup";
        JSONObject res = requestApi(path, "POST", body, 35000);
        return Models.parseConversation(res.optJSONObject("conversation"));
    }

    void sendMessageInChat(String convId, String prompt, List<Models.AttachmentDraft> attachments) throws Exception {
        sendMessageInChat(convId, prompt, "", "", "", attachments, "send");
    }

    void sendMessageInChat(String convId, String prompt, String model, String effort, String approvalMode,
                           List<Models.AttachmentDraft> attachments, String mode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt != null ? prompt : "");
        if (model != null && !model.trim().isEmpty()) body.put("model", model.trim());
        if (effort != null && !effort.trim().isEmpty()) body.put("effort", effort.trim());
        if (approvalMode != null && !approvalMode.trim().isEmpty()) body.put("approvalMode", approvalMode.trim());
        if (mode != null && !mode.trim().isEmpty()) body.put("mode", mode.trim());
        putAttachmentsJson(body, attachments);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/message";
        requestApi(path, "POST", body, 35000);
    }

    Models.QueueState enqueueMessage(String convId, String prompt, String model, String effort, String approvalMode,
                                     List<Models.AttachmentDraft> attachments, String mode) throws Exception {
        JSONObject body = new JSONObject();
        body.put("prompt", prompt != null ? prompt : "");
        if (model != null && !model.trim().isEmpty()) body.put("model", model.trim());
        if (effort != null && !effort.trim().isEmpty()) body.put("effort", effort.trim());
        if (approvalMode != null && !approvalMode.trim().isEmpty()) body.put("approvalMode", approvalMode.trim());
        if (mode != null && !mode.trim().isEmpty()) body.put("mode", mode.trim());
        putAttachmentsJson(body, attachments);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/queue";
        JSONObject res = requestApi(path, "POST", body, 18000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState setQueuePaused(String convId, boolean paused) throws Exception {
        JSONObject body = new JSONObject();
        body.put("paused", paused);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/queue";
        JSONObject res = requestApi(path, "PATCH", body, 16000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState updateQueuedItem(String convId, String qid, String newText, String direction) throws Exception {
        JSONObject body = new JSONObject();
        if (newText != null) body.put("text", newText);
        if (direction != null && !direction.isEmpty()) body.put("direction", direction);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/queue/" + URLEncoder.encode(qid, "UTF-8");
        JSONObject res = requestApi(path, "PATCH", body, 16000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState sendQueuedItemNow(String convId, String qid, String action) throws Exception {
        JSONObject body = new JSONObject();
        body.put("action", (action != null && !action.isEmpty()) ? action : "send_now");
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/queue/" + URLEncoder.encode(qid, "UTF-8");
        JSONObject res = requestApi(path, "PATCH", body, 35000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState deleteQueuedItem(String convId, String qid) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/queue/" + URLEncoder.encode(qid, "UTF-8");
        JSONObject res = requestApi(path, "DELETE", null, 16000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    Models.QueueState clearQueue(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/queue";
        JSONObject res = requestApi(path, "DELETE", null, 16000);
        return Models.parseQueueState(res.optJSONObject("queue"));
    }

    JSONObject runChatCommand(String convId, String command, String args) throws Exception {
        return runChatCommand(convId, command, args, null);
    }

    JSONObject runChatCommand(String convId, String command, String args, JSONObject extra) throws Exception {
        JSONObject body = extra != null ? new JSONObject(extra.toString()) : new JSONObject();
        body.put("command", command != null ? command : "");
        if (args != null && !args.isEmpty()) body.put("args", args);
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/command";
        return requestApi(path, "POST", body, 35000);
    }

    Models.TaskLogChunk getTaskLog(String convId, String taskId, long offset) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
            + "/tasks/" + URLEncoder.encode(taskId, "UTF-8")
            + "/log?offset=" + offset;
        JSONObject res = requestApi(path, "GET", null, 12000);
        Models.TaskLogChunk chunk = new Models.TaskLogChunk();
        chunk.ok = res.optBoolean("ok", false);
        chunk.taskId = res.optString("taskId", taskId);
        chunk.exists = res.optBoolean("exists", false);
        chunk.sizeBytes = res.optLong("sizeBytes", 0L);
        chunk.nextOffset = res.optLong("nextOffset", 0L);
        chunk.mtimeMs = res.optLong("mtimeMs", 0L);
        chunk.running = res.optBoolean("running", false);
        chunk.content = res.optString("content", "");
        return chunk;
    }

    Models.ProviderCommandsResult getConversationCommands(String convId) throws Exception {
        String path = "/api/conversations/" + URLEncoder.encode(convId, "UTF-8") + "/commands";
        JSONObject res = requestApi(path, "GET", null, 12000);
        Models.ProviderCommandsResult out = new Models.ProviderCommandsResult();
        out.provider = res.optString("provider", "");
        JSONArray cmds = res.optJSONArray("commands");
        if (cmds != null) {
            for (int i = 0; i < cmds.length(); i++) {
                JSONObject co = cmds.optJSONObject(i);
                if (co == null) continue;
                Models.SlashCommand sc = new Models.SlashCommand();
                sc.name = co.optString("name", "");
                sc.slash = co.optString("slash", sc.name.isEmpty() ? "" : ("/" + sc.name));
                sc.description = co.optString("description", "");
                sc.argumentHint = co.optString("argumentHint", "");
                sc.scope = co.optString("scope", "provider");
                sc.interactive = co.optBoolean("interactive", false);
                if (!sc.slash.isEmpty()) out.commands.add(sc);
            }
        }
        JSONArray rps = res.optJSONArray("revertPoints");
        if (rps != null) {
            for (int i = 0; i < rps.length(); i++) {
                JSONObject ro = rps.optJSONObject(i);
                if (ro == null) continue;
                Models.RevertPoint rp = new Models.RevertPoint();
                rp.turnId = ro.optString("turnId", "");
                rp.index = ro.optInt("index", i + 1);
                rp.preview = ro.optString("preview", "Turn " + rp.index);
                rp.itemCount = ro.optInt("itemCount", 0);
                if (!rp.turnId.isEmpty()) out.revertPoints.add(rp);
            }
        }
        return out;
    }

    Models.ConversationItem handoffConversation(String sourceConvId, String targetProvider,
                                                String targetModel, String targetEngine,
                                                String cwd, String prompt) throws Exception {
        JSONObject body = new JSONObject();
        body.put("targetProvider", targetProvider != null ? targetProvider : "");
        if (targetModel != null && !targetModel.isEmpty()) body.put("targetModel", targetModel);
        if (targetEngine != null && !targetEngine.isEmpty()) body.put("targetEngine", targetEngine);
        if (cwd != null && !cwd.isEmpty()) body.put("cwd", cwd);
        if (prompt != null && !prompt.isEmpty()) body.put("prompt", prompt);
        String path = "/api/conversations/" + URLEncoder.encode(sourceConvId, "UTF-8") + "/handoff";
        JSONObject res = requestApi(path, "POST", body, 45000);
        Models.ConversationItem conv = Models.parseConversation(res.optJSONObject("conversation"));
        if (conv.id.isEmpty()) {
            conv.id = res.optString("conversationId", "");
        }
        return conv;
    }

    interface SseListener {
        void onEvent(String eventType, JSONObject data);
        void onDisconnected(Exception error);
    }

    static final class SseSubscription implements AutoCloseable {
        private volatile boolean closed = false;
        private volatile HttpURLConnection activeConn = null;
        private Thread thread;

        void attach(Thread t) { this.thread = t; }
        void setConn(HttpURLConnection c) { this.activeConn = c; }
        boolean isClosed() { return closed; }

        @Override
        public void close() {
            closed = true;
            HttpURLConnection c = activeConn;
            if (c != null) {
                try { c.disconnect(); } catch (Exception ignored) {}
            }
            if (thread != null) {
                thread.interrupt();
            }
        }
    }

    SseSubscription connectEventStream(final String convIdFilter, final SseListener listener) {
        final SseSubscription sub = new SseSubscription();
        Thread t = new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                String rel = "/api/events" + (convIdFilter != null && !convIdFilter.isEmpty()
                    ? ("?convId=" + URLEncoder.encode(convIdFilter, "UTF-8")) : "");
                String[] urls = orderedUrls();
                String targetBase = "";
                for (String u : urls) {
                    if (u != null && !u.isEmpty()) {
                        targetBase = u;
                        break;
                    }
                }
                if (targetBase.isEmpty()) throw new Exception("No bridge URL");
                conn = (HttpURLConnection) new URL(targetBase + rel).openConnection();
                sub.setConn(conn);
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(4500);
                conn.setReadTimeout(45000);
                conn.setRequestProperty("Accept", "text/event-stream");
                if (token != null && !token.isEmpty()) {
                    conn.setRequestProperty("Authorization", "Bearer " + token);
                }
                int code = conn.getResponseCode();
                if (code < 200 || code >= 300) throw new Exception("SSE HTTP " + code);
                try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8), 2048)) {
                    String curEvent = "message";
                    StringBuilder dataBuf = new StringBuilder();
                    String line;
                    while (!sub.isClosed() && (line = br.readLine()) != null) {
                        if (line.startsWith(":")) continue;
                        if (line.isEmpty()) {
                            if (dataBuf.length() > 0 && listener != null) {
                                JSONObject obj = new JSONObject();
                                try { obj = new JSONObject(dataBuf.toString()); } catch (Exception ignored) {}
                                listener.onEvent(curEvent, obj);
                            }
                            curEvent = "message";
                            dataBuf.setLength(0);
                            continue;
                        }
                        if (line.startsWith("event:")) {
                            curEvent = line.substring(6).trim();
                        } else if (line.startsWith("data:")) {
                            if (dataBuf.length() > 0) dataBuf.append('\n');
                            dataBuf.append(line.substring(5).trim());
                        }
                    }
                }
                if (!sub.isClosed() && listener != null) listener.onDisconnected(null);
            } catch (Exception e) {
                if (!sub.isClosed() && listener != null) listener.onDisconnected(e);
            } finally {
                if (conn != null) {
                    try { conn.disconnect(); } catch (Exception ignored) {}
                }
            }
        }, "cybr-sse");
        t.setDaemon(true);
        sub.attach(t);
        t.start();
        return sub;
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
        Integer epoch = bitmapEpochs.get(urlPathOrUrl);
        String cacheKey = urlPathOrUrl + "#" + (epoch != null ? epoch : 0) + "#" + targetMax;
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

    void downloadStreamToOutput(String urlPathOrUrl, OutputStream out, long maxBytes) throws Exception {
        if (urlPathOrUrl == null || urlPathOrUrl.trim().isEmpty()) {
            throw new Exception("Empty URL");
        }
        String clean = urlPathOrUrl.trim();
        if (clean.startsWith("http://") || clean.startsWith("https://")) {
            streamUrlToOutput(clean, isOwnBridgeUrl(clean), 5000, 30000, out, maxBytes);
            return;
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
                streamUrlToOutput(base + rel, true, cTimeout, 30000, out, maxBytes);
                activeBaseUrl = base;
                activeLabel = labels[i];
                return;
            } catch (Exception e) {
                lastErr = e;
                if (e instanceof HttpStatusException && ((HttpStatusException) e).status >= 400) {
                    throw e;
                }
            }
        }
        throw (lastErr != null ? lastErr : new Exception("Bridge unreachable"));
    }

    private void streamUrlToOutput(String fullUrl, boolean sendAuth, int connectTimeoutMs, int readTimeoutMs,
                                   OutputStream out, long maxBytes) throws Exception {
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
            try (InputStream is = conn.getInputStream()) {
                byte[] buf = new byte[32768];
                int n;
                long total = 0L;
                while ((n = is.read(buf)) != -1) {
                    total += n;
                    if (maxBytes > 0 && total > maxBytes) {
                        throw new Exception("File exceeds download size limit");
                    }
                    out.write(buf, 0, n);
                }
                out.flush();
            }
        } catch (Exception e) {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
            throw e;
        }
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

    private static final class RawHttpResp {
        final boolean notModified;
        final String etag;
        final String body;
        RawHttpResp(boolean notModified, String etag, String body) {
            this.notModified = notModified;
            this.etag = etag;
            this.body = body;
        }
        JSONObject json() throws Exception {
            return (body == null || body.isEmpty()) ? new JSONObject() : new JSONObject(body);
        }
    }

    private RawHttpResp requestApiWithEtag(String path, String method, JSONObject body, int readTimeoutMs, String ifNoneMatch) throws Exception {
        String[] urls = orderedUrls();
        String[] labels = orderedLabels();
        Exception lastErr = null;
        for (int i = 0; i < urls.length; i++) {
            String base = urls[i];
            if (base.isEmpty()) continue;
            long t0 = System.currentTimeMillis();
            try {
                int cTimeout = (i == 0 && "LAN".equals(labels[i])) ? 1600 : 3500;
                RawHttpResp res = rawRequest(base + path, method, body, cTimeout, readTimeoutMs, ifNoneMatch);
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

    private JSONObject requestApi(String path, String method, JSONObject body, int readTimeoutMs) throws Exception {
        return requestApiWithEtag(path, method, body, readTimeoutMs, null).json();
    }

    private static final class HttpStatusException extends Exception {
        final int status;
        HttpStatusException(int status, String msg) {
            super(msg);
            this.status = status;
        }
    }

    private JSONObject rawRequest(String fullUrl, String method, JSONObject body, int connectTimeoutMs, int readTimeoutMs) throws Exception {
        return rawRequest(fullUrl, method, body, connectTimeoutMs, readTimeoutMs, null).json();
    }

    private RawHttpResp rawRequest(String fullUrl, String method, JSONObject body, int connectTimeoutMs, int readTimeoutMs, String ifNoneMatch) throws Exception {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(fullUrl).openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Accept-Encoding", "gzip");
            if (ifNoneMatch != null && !ifNoneMatch.isEmpty()) {
                conn.setRequestProperty("If-None-Match", ifNoneMatch);
            }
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
            String respEtag = conn.getHeaderField("ETag");
            if (code == 304) {
                InputStream es = conn.getErrorStream();
                if (es != null) try { es.close(); } catch (Exception ignored) {}
                return new RawHttpResp(true, respEtag != null ? respEtag : ifNoneMatch, "");
            }
            InputStream rawIs = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
            String respText = "";
            if (rawIs != null) {
                String enc = conn.getContentEncoding();
                InputStream is = ("gzip".equalsIgnoreCase(enc)) ? new GZIPInputStream(rawIs) : rawIs;
                StringBuilder sb = new StringBuilder(1024);
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8), 8192)) {
                    char[] buf = new char[4096];
                    int n;
                    while ((n = br.read(buf)) != -1) sb.append(buf, 0, n);
                }
                respText = sb.toString().trim();
            }
            if (code < 200 || code >= 300) {
                String msg = "HTTP " + code;
                try {
                    JSONObject errObj = new JSONObject(respText);
                    if (errObj.has("error")) msg = errObj.optString("error", msg);
                } catch (Exception ignored) {}
                throw new HttpStatusException(code, msg);
            }
            return new RawHttpResp(false, respEtag, respText);
        } catch (Exception e) {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
            throw e;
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
        } catch (Exception e) {
            if (conn != null) {
                try { conn.disconnect(); } catch (Exception ignored) {}
            }
            throw e;
        }
    }
}
