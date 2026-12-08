package com.cybrdelic.antigravity;

import org.json.JSONArray;
import org.json.JSONObject;
import java.net.URLDecoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

final class Models {
    private Models() {}

    static String extractExtPath(String path) {
        if (path == null) return "";
        String s = path.trim();
        int pIdx = s.indexOf("path=");
        if (pIdx >= 0) {
            String sub = s.substring(pIdx + 5);
            int amp = sub.indexOf('&');
            if (amp >= 0) sub = sub.substring(0, amp);
            try {
                s = URLDecoder.decode(sub, "UTF-8");
            } catch (Exception ignored) {
                s = sub;
            }
        }
        String low = s.toLowerCase(Locale.US);
        int q = low.indexOf('?');
        if (q >= 0) low = low.substring(0, q);
        int h = low.indexOf('#');
        if (h >= 0) low = low.substring(0, h);
        return low;
    }

    static boolean looksLikeImage(String path) {
        String low = extractExtPath(path);
        return low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".jpeg")
            || low.endsWith(".webp") || low.endsWith(".gif") || low.endsWith(".bmp");
    }

    static boolean looksLikeVideo(String path) {
        String low = extractExtPath(path);
        return low.endsWith(".mp4") || low.endsWith(".webm") || low.endsWith(".mov")
            || low.endsWith(".m4v") || low.endsWith(".mkv") || low.endsWith(".avi") || low.endsWith(".3gp");
    }

    static boolean looksLikeAudio(String path) {
        String low = extractExtPath(path);
        return low.endsWith(".mp3") || low.endsWith(".wav") || low.endsWith(".m4a")
            || low.endsWith(".ogg") || low.endsWith(".oga") || low.endsWith(".aac")
            || low.endsWith(".flac") || low.endsWith(".opus");
    }

    static final class StepItem {
        String title = "";
        String status = "pending"; // done, in_progress, pending, failed, skipped
    }

    static final class MediaItem {
        String name = "";
        String path = "";
        String mimeType = "image/png";
        String mediaKind = "image"; // image, video, audio
        long sizeBytes;
        String caption = "";
        String urlPath = "";
        String thumbUrlPath = "";

        boolean isVideo() {
            if ("video".equalsIgnoreCase(mediaKind)) return true;
            if (mimeType != null && mimeType.toLowerCase(Locale.US).startsWith("video/")) return true;
            return looksLikeVideo(path) || looksLikeVideo(name) || looksLikeVideo(urlPath);
        }

        boolean isAudio() {
            if ("audio".equalsIgnoreCase(mediaKind)) return true;
            if (mimeType != null && mimeType.toLowerCase(Locale.US).startsWith("audio/")) return true;
            return looksLikeAudio(path) || looksLikeAudio(name) || looksLikeAudio(urlPath);
        }

        boolean isImage() {
            return !isVideo() && !isAudio();
        }
    }

    static final class QuestionSpec {
        String id = "";
        String header = "";
        String question = "";
        boolean isMultiSelect;
        boolean isOther = true;
        boolean isSecret;
        final List<String> options = new ArrayList<>();
        final List<String> optionDescriptions = new ArrayList<>();
    }

    static final class ToolCallItem {
        String name = "";
        String kind = "tool"; // read, search, edit, write, artifact, command, subagent, question, workflow, tool
        String label = "";
        String summary = "";
        String filePath = "";
        String fileName = "";
        boolean isReadOnly;
        boolean isDaemon;
        int addedLines;
        int removedLines;
        String diffSnippet = "";
        String args = "";
        String output = "";
        String status = "DONE"; // DONE, RUNNING, STOPPED, DAEMON
        long startedMs;
        String subagentConvId = "";
        final List<QuestionSpec> questions = new ArrayList<>();
        final List<MediaItem> media = new ArrayList<>();
    }

    static final class FileChangeItem {
        String path = "";
        String name = "";
        int added;
        int removed;
        String diff = "";
    }

    static final class ArtifactMeta {
        String name = "";
        String fileName = "";
        String path = "";
        String title = "";
        String kind = "doc"; // plan, walkthrough, task, doc, image, video, audio, pdf, html, json
        String location = "artifact";
        String mimeType = "text/plain";
        String summary = "";
        long sizeBytes;
        long updatedMs;
        String urlPath = "";
        String thumbUrlPath = "";
    }

    static final class SubagentItem {
        String id = "";
        String role = "";
        String status = "";
        String derivedState = "idle";
        String focus = "";
        int stepCount;
        String updateTime = "";
    }

    static final class BgTaskItem {
        String taskId = "";
        String summary = "";
        String status = "";
        boolean isDaemon;
        String output = "";
    }

    static final class LinkItem {
        String title = "";
        String url = "";
    }

    static final class ContextInfo {
        String activeModel = "";
        long contextUsedTokens;
        long contextLimitTokens = 524288L;
        double contextPct;
        long inputTokens;
        long cacheReadTokens;
        long outputTokens;
        long cumulativeInputTokens;
        long cumulativeOutputTokens;
        long cumulativeCacheTokens;
        long userPromptTokens;
        long toolPayloadTokens;
        int turnCount;
        int totalDurationSec;
    }

    static final class ModelUsageRow {
        String model = "";
        long inputTokens;
        long outputTokens;
        long cacheReadTokens;
        long totalTokens;
        int responses;
    }

    static final class UsageWindow {
        long inputTokens;
        long outputTokens;
        long cacheReadTokens;
        long totalTokens;
        int turns;
        int responses;
        final List<ModelUsageRow> byModel = new ArrayList<>();
    }

    static final class ProviderUsageEntry {
        String id = "";
        String label = "";
        String plan = "";
        String quotaNote = "";
        int conversationCount;
        int runningCount;
        final UsageWindow window5h = new UsageWindow();
        final UsageWindow window7d = new UsageWindow();
        final UsageWindow allTime = new UsageWindow();
    }

    static final class UsageSummary {
        String generatedAt = "";
        String quotaNote = "";
        int conversationCount;
        int runningCount;
        final UsageWindow window5h = new UsageWindow();
        final UsageWindow window7d = new UsageWindow();
        final UsageWindow allTime = new UsageWindow();
        final List<ProviderUsageEntry> byProvider = new ArrayList<>();
    }

    static final class FileEntry {
        String name = "";
        String relPath = "";
        String path = "";
        String root = "";
        String kind = "file";
        String mimeType = "";
        long sizeBytes;
        long mtimeMs;
        boolean isUpload;
        boolean isArtifact;
        boolean canDelete;
        String urlPath = "";
        String thumbUrlPath = "";
    }

    static final class FilePreview {
        String name = "";
        String path = "";
        String mimeType = "";
        long sizeBytes;
        boolean isImage;
        boolean isPdf;
        boolean isVideo;
        boolean isAudio;
        boolean isBinary;
        boolean truncated;
        String urlPath = "";
        String thumbUrlPath = "";
        String content = "";
    }

    static final class GitFileChange {
        String status = "M";
        boolean staged;
        boolean unstaged;
        String name = "";
        String path = "";
        String relPath = "";
        int added;
        int removed;
        String diff = "";
    }

    static final class GitCommitItem {
        String hash = "";
        String message = "";
        String author = "";
        String relativeTime = "";
    }

    static final class GitRepoChanges {
        String workspace = "";
        String workspaceName = "";
        String branch = "";
        int ahead;
        int behind;
        int stashCount;
        final List<String> branches = new ArrayList<>();
        int stagedCount;
        int unstagedCount;
        final List<GitFileChange> files = new ArrayList<>();
        final List<GitCommitItem> recentCommits = new ArrayList<>();
    }

    static final class SlashCommand {
        String name = "";
        String slash = "";
        String description = "";
        String argumentHint = "";
        String scope = "provider";
        boolean interactive;
    }

    static final class RevertPoint {
        String turnId = "";
        int index;
        String preview = "";
        int itemCount;
    }

    static final class ProviderCommandsResult {
        String provider = "";
        final List<SlashCommand> commands = new ArrayList<>();
        final List<RevertPoint> revertPoints = new ArrayList<>();
    }

    static final class TaskLogChunk {
        boolean ok;
        String taskId = "";
        boolean exists;
        long sizeBytes;
        long nextOffset;
        long mtimeMs;
        boolean running;
        String content = "";
    }

    static final class QueuedMessage {
        String id = "";
        String text = "";
        String mode = "send";
        String model = "";
        String effort = "";
        String approvalMode = "";
        String createdAt = "";
    }

    static final class QueueState {
        boolean paused;
        final List<QueuedMessage> items = new ArrayList<>();
    }

    static final class AttachmentDraft {
        String id = "";
        String name = "";
        String path = "";
        String mimeType = "";
        long sizeBytes;
        String urlPath = "";
        String thumbUrlPath = "";
        String localUri = "";
        String status = "ready"; // uploading, ready, failed
        int progressPct = 100;
        String error = "";
        boolean isQuote;
        String quoteText = "";
    }

    static final class TurnActivity {
        int durationSec;
        int exploredCount;
        final List<String> thoughts = new ArrayList<>();
        final List<ToolCallItem> steps = new ArrayList<>();
    }

    static final class TimelineItem {
        int stepIndex;
        String kind = "assistant"; // user, assistant
        String timestamp = "";
        String model = "";
        String text = "";
        boolean isLive;
        boolean wasStopped;
        TurnActivity activity;
        final List<FileChangeItem> filesChanged = new ArrayList<>();
        final List<ArtifactMeta> artifacts = new ArrayList<>();
        final List<MediaItem> media = new ArrayList<>();
    }

    static final class PermissionOption {
        String optionId = "";
        String name = "";
        String kind = "";
    }

    static final class PermissionRequestItem {
        String requestId = "";
        String kind = "approval"; // approval, question
        String title = "";
        String toolName = "";
        String description = "";
        int pendingTotal = 1;
        final List<PermissionOption> options = new ArrayList<>();
        final List<QuestionSpec> questions = new ArrayList<>();
    }

    static final class PermissionResult {
        boolean ok = true;
        boolean resolvedPopup = true;
        boolean queuedMessage = false;
        String notice = "";
    }

    static final class ProviderModelSpec {
        String id = "";
        String label = "";
        String description = "";
        boolean isDefault;
        final List<String> efforts = new ArrayList<>();
        String defaultEffort = "";
    }

    static final class ProviderModelCatalog {
        String id = ""; // codex, claude-code, gemini, antigravity
        String status = "unavailable";
        String reason = "";
        boolean launchEnabled;
        String selectionMode = "none";
        String revision = "";
        final List<ProviderModelSpec> models = new ArrayList<>();
    }

    static final class WorkspaceInfo {
        String path = "";
        String name = "";
        final List<String> providers = new ArrayList<>();
        int sessionCount;
        String branch = "";
    }

    static final class BtwResult {
        boolean ok;
        boolean needsAgyLogin;
        String response = "";
        String error = "";
        double durationSeconds;
        long totalTokens;
    }

    static final class ConversationItem {
        String id = "";
        String provider = "gemini"; // gemini, codex, claude
        String providerLabel = "Gemini";
        String source = "desktop";
        String title = "";
        String summary = "";
        String projectId = "";
        String cwd = "";
        String branch = "";
        String runState = "RUN_STATE_IDLE";
        String createTime = "";
        String updateTime = "";
        boolean pinned;
        boolean starred;
        boolean archived;
        String currentFocus = "";
        String lastTool = "";
        int stepCount;
        int artifactCount;
        int mediaCount;
        String lastReplySnippet = "";
        long totalTokens;
        long contextUsedTokens;
        long contextLimitTokens = 524288L;
        double contextPct;
        String activeModel = "";
        String effort = "";
        String approvalMode = "";
        String derivedState = "idle"; // running, stopping, stopped, waiting_input, completed, idle
        String statusLabel = "Idle";
        String statusDetail = "";
        boolean isWorking;
        long activeSinceMs;
        int queuedCount;
        String matchSource = "";
        String matchSnippet = "";
        boolean canSend = true;
        boolean canStop = true;
        boolean canFork = true;
        boolean canRename = true;
        boolean canArchive = true;
        boolean canDelete = true;
        boolean canApprove = true;
        boolean canUpload = true;
        boolean canBrowseFiles = true;
        boolean canGit = true;
        final List<StepItem> activeSteps = new ArrayList<>();

        boolean isCodex() { return "codex".equalsIgnoreCase(provider); }
        boolean isClaude() { return "claude".equalsIgnoreCase(provider) || "claude-code".equalsIgnoreCase(provider); }
        boolean isStaticSnapshot() { return id != null && id.startsWith("provider:") && !id.startsWith("provider:native:"); }

        boolean isRunning() {
            return isWorking || "RUN_STATE_RUNNING".equals(runState) || "running".equals(derivedState);
        }

        boolean isStopping() {
            return "RUN_STATE_CANCELLING".equals(runState) || "stopping".equals(derivedState);
        }

        boolean isStopped() {
            return "stopped".equals(derivedState) || "error".equals(derivedState);
        }

        boolean isWaiting() {
            return "waiting_input".equals(derivedState)
                || "waiting_permission".equals(derivedState)
                || "waiting_question".equals(derivedState);
        }

        boolean isNeedsAttention() {
            return isWaiting() || isStopped();
        }

        String displayTitle() {
            if (title != null && !title.trim().isEmpty()) return title.trim();
            if (summary != null && !summary.trim().isEmpty()) {
                String s = summary.trim().replaceAll("\\s+", " ");
                return s.length() > 72 ? s.substring(0, 72) + "\u2026" : s;
            }
            return id.length() > 8 ? "Session " + id.substring(0, 8) : "New Conversation";
        }

        String displayPreview() {
            if (matchSnippet != null && !matchSnippet.isEmpty()) {
                return matchSnippet;
            }
            if (isRunning()) {
                String focus = (currentFocus != null && !currentFocus.trim().isEmpty())
                    ? currentFocus.trim()
                    : ((statusDetail != null && !statusDetail.trim().isEmpty()) ? statusDetail.trim() : "");
                if (stepCount > 0) {
                    return !focus.isEmpty()
                        ? ("Step " + stepCount + " \u00b7 " + focus)
                        : ("Step " + stepCount + " in progress");
                }
                if (!focus.isEmpty()) {
                    return focus;
                }
            }
            if (isStopping() && statusDetail != null && !statusDetail.isEmpty()) {
                return statusDetail;
            }
            if (isStopped() && statusDetail != null && !statusDetail.isEmpty()) {
                return statusDetail;
            }
            if (isWaiting() && statusDetail != null && !statusDetail.isEmpty()) {
                return statusDetail;
            }
            String cand = "";
            if (lastReplySnippet != null && !lastReplySnippet.isEmpty()) {
                cand = lastReplySnippet.trim().replaceAll("\\s+", " ");
            } else if (summary != null && !summary.isEmpty()) {
                String clean = summary;
                int fuIdx = clean.indexOf("User follow-up:");
                if (fuIdx >= 0 && clean.startsWith("Continuing from conversation")) {
                    clean = clean.substring(fuIdx + "User follow-up:".length());
                }
                cand = clean
                    .replace("[MOBILE_USER]", "")
                    .replaceAll("\\[([^\\]]+)\\]\\((?:file:///|https?://|conversation://)[^)]*\\)", "$1")
                    .replaceAll("file:///[^\\s)]+", "")
                    .replaceAll("\\s+", " ")
                    .trim();
            }
            String tNorm = displayTitle().replace("\u2026", "").trim().toLowerCase(Locale.US);
            String cNorm = cand.replace("\u2026", "").trim().toLowerCase(Locale.US);
            if (!cNorm.isEmpty() && !cNorm.equals(tNorm) && !tNorm.startsWith(cNorm)) {
                return cand;
            }
            StringBuilder meta = new StringBuilder();
            if (projectId != null && !projectId.trim().isEmpty()
                    && !"outside-of-project".equals(projectId)
                    && !"claude".equalsIgnoreCase(projectId)
                    && !"codex".equalsIgnoreCase(projectId)) {
                meta.append(projectId.trim());
            }
            if (branch != null && !branch.trim().isEmpty()) {
                if (meta.length() > 0) meta.append(" \u00b7 ");
                meta.append(branch.trim());
            }
            return meta.toString();
        }
    }

    static final class TranscriptPayload {
        ConversationItem conversation;
        final List<TimelineItem> items = new ArrayList<>();
        String latestFocus = "";
        final List<StepItem> activeSteps = new ArrayList<>();
        final List<ArtifactMeta> artifacts = new ArrayList<>();
        final List<MediaItem> media = new ArrayList<>();
        final List<LinkItem> links = new ArrayList<>();
        final List<FileChangeItem> filesChanged = new ArrayList<>();
        final List<BgTaskItem> backgroundTasks = new ArrayList<>();
        final List<SubagentItem> subagents = new ArrayList<>();
        final List<PermissionRequestItem> pendingPermissions = new ArrayList<>();
        ContextInfo context = new ContextInfo();
        String derivedState = "idle";
        String statusLabel = "Idle";
        String statusDetail = "";
        boolean isWorking;
        long activeSinceMs;
        QueueState queue = new QueueState();
        String nextCursor = "";
        boolean hasMoreOlder;
        int totalSteps;
    }

    static final class HealthInfo {
        boolean ok;
        boolean lsConnected;
        boolean agyInstalled;
        boolean agyReady;
        boolean codexEnabled;
        boolean claudeEnabled;
        int codexRunningCount;
        int claudeRunningCount;
        String endpointLabel = "";
        String baseUrl = "";
        long latencyMs;
        String error = "";
    }

    static final class ProviderSetting {
        String id = "gemini"; // gemini | codex | claude
        String engine = "desktop"; // desktop | acp
        String model = "";
        String effort = "";
        String approvalMode = "ask"; // ask | auto | plan | yolo
        boolean yoloEnabled;
        boolean configured = true;
        boolean acpInstalled;
        boolean lsConnected;
        String approvalPolicy = "";
        String sandbox = "";
        String permissionMode = "";
        String acpMode = "";
        String authMode = "";
        String desktopNote = "";
    }

    static Map<String, ProviderSetting> parseProviderSettingsResponse(JSONObject obj) {
        Map<String, ProviderSetting> out = new LinkedHashMap<>();
        if (obj == null) return out;
        JSONObject provs = obj.optJSONObject("providers");
        if (provs == null) return out;
        String[] keys = {"gemini", "codex", "claude"};
        for (String key : keys) {
            JSONObject po = provs.optJSONObject(key);
            if (po == null) continue;
            ProviderSetting ps = new ProviderSetting();
            ps.id = normalizeProviderKey(po.optString("id", key));
            ps.engine = po.optString("engine", "desktop");
            ps.model = po.optString("model", "");
            ps.effort = po.optString("effort", "");
            ps.approvalMode = normalizeApprovalMode(po.optString("approvalMode", "ask"));
            ps.yoloEnabled = po.optBoolean("yoloEnabled", "yolo".equals(ps.approvalMode));
            ps.configured = po.optBoolean("configured", true);
            ps.acpInstalled = po.optBoolean("acpInstalled", false);
            ps.lsConnected = po.optBoolean("lsConnected", false);
            ps.approvalPolicy = po.optString("approvalPolicy", "");
            ps.sandbox = po.optString("sandbox", "");
            ps.permissionMode = po.optString("permissionMode", "");
            ps.acpMode = po.optString("acpMode", "");
            ps.authMode = po.optString("authMode", "");
            ps.desktopNote = po.optString("desktopNote", "");
            out.put(key, ps);
        }
        return out;
    }

    static ConversationItem parseConversation(JSONObject o) {
        ConversationItem c = new ConversationItem();
        if (o == null) return c;
        c.id = o.optString("id", "");
        c.source = o.optString("source", c.id.startsWith("acp:") ? "acp" : "desktop");
        String defaultProv = "gemini";
        if (c.id.startsWith("provider:native:codex:") || c.id.startsWith("provider:codex:")) defaultProv = "codex";
        else if (c.id.startsWith("provider:native:claude:") || c.id.startsWith("provider:claude:")) defaultProv = "claude";
        c.provider = o.optString("provider", defaultProv);
        if ("claude-code".equalsIgnoreCase(c.provider)) c.provider = "claude";
        c.providerLabel = o.optString("providerLabel",
            "codex".equalsIgnoreCase(c.provider) ? "Codex"
                : ("claude".equalsIgnoreCase(c.provider) ? "Claude"
                : ("acp".equals(c.source) ? "Gemini ACP" : "Gemini")));
        c.cwd = o.optString("cwd", "");
        c.queuedCount = o.optInt("queuedCount", 0);
        c.matchSource = o.optString("matchSource", "");
        c.matchSnippet = o.optString("matchSnippet", "");
        JSONObject meta = o.optJSONObject("metadata");
        if (meta != null) {
            c.projectId = meta.optString("projectId", "");
            c.createTime = meta.optString("createTime", "");
            if (c.cwd.isEmpty()) c.cwd = meta.optString("cwd", "");
            c.branch = meta.optString("branch", "");
        }
        JSONObject ann = o.optJSONObject("annotations");
        if (ann != null) {
            c.title = ann.optString("title", "");
            c.pinned = ann.optBoolean("pinned", false);
            c.starred = ann.optBoolean("starred", false);
            c.archived = ann.optBoolean("archived", false);
            c.effort = ann.optString("effort", "");
            c.approvalMode = ann.optString("approvalMode", "");
            if (c.activeModel.isEmpty()) c.activeModel = ann.optString("model", "");
        }
        JSONObject caps = o.optJSONObject("capabilities");
        if (caps != null) {
            c.canSend = caps.optBoolean("canSend", true);
            c.canStop = caps.optBoolean("canStop", true);
            c.canFork = caps.optBoolean("canFork", true);
            c.canRename = caps.optBoolean("canRename", true);
            c.canArchive = caps.optBoolean("canArchive", true);
            c.canDelete = caps.optBoolean("canDelete", true);
            c.canApprove = caps.optBoolean("canApprove", true);
            c.canUpload = caps.optBoolean("canUpload", true);
            c.canBrowseFiles = caps.optBoolean("canBrowseFiles", true);
            c.canGit = caps.optBoolean("canGit", true);
        } else if (c.isStaticSnapshot()) {
            c.canSend = false; c.canStop = false; c.canFork = false;
            c.canRename = false; c.canArchive = false; c.canDelete = false;
            c.canApprove = false; c.canUpload = false; c.canBrowseFiles = false; c.canGit = false;
        }
        JSONObject st = o.optJSONObject("state");
        if (st != null) {
            c.summary = st.optString("summary", "");
            c.runState = st.optString("runState", "RUN_STATE_IDLE");
            c.updateTime = st.optString("updateTime", "");
        }
        JSONObject tel = o.optJSONObject("telemetry");
        if (tel != null) {
            c.currentFocus = tel.optString("currentFocus", "");
            c.lastTool = tel.optString("lastTool", "");
            c.stepCount = tel.optInt("stepCount", 0);
            c.artifactCount = tel.optInt("artifactCount", 0);
            c.mediaCount = tel.optInt("mediaCount", 0);
            c.lastReplySnippet = tel.optString("lastReplySnippet", "");
            c.totalTokens = tel.optLong("totalTokens", 0L);
            c.contextUsedTokens = tel.optLong("contextUsedTokens", 0L);
            c.contextLimitTokens = tel.optLong("contextLimitTokens", 524288L);
            c.contextPct = tel.optDouble("contextPct", 0.0);
            String telModel = tel.optString("activeModel", "");
            if (!telModel.isEmpty()) c.activeModel = telModel;
            if (c.effort.isEmpty()) c.effort = tel.optString("reasoningEffort", "");
            if (c.approvalMode.isEmpty()) c.approvalMode = tel.optString("approvalMode", "");
            c.derivedState = tel.optString("derivedState", c.isRunning() ? "running" : "idle");
            c.isWorking = tel.optBoolean("isWorking", "running".equals(c.derivedState) || "RUN_STATE_RUNNING".equals(c.runState));
            c.activeSinceMs = tel.optLong("activeSinceMs", 0L);
            c.statusLabel = tel.optString("statusLabel", c.isRunning() ? "Working" : "Idle");
            if (c.isRunning() && "Running".equalsIgnoreCase(c.statusLabel)) c.statusLabel = "Working";
            c.statusDetail = tel.optString("statusDetail", "");
            parseStepsInto(tel.optJSONArray("activeSteps"), c.activeSteps);
        } else if (c.isRunning()) {
            c.derivedState = "running";
            c.isWorking = true;
            c.statusLabel = "Working";
        }
        return c;
    }

    static void parseStepsInto(JSONArray arr, List<StepItem> dest) {
        dest.clear();
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject so = arr.optJSONObject(i);
            if (so == null) continue;
            StepItem s = new StepItem();
            s.title = so.optString("title", "");
            s.status = so.optString("status", "pending");
            if (!s.title.isEmpty()) dest.add(s);
        }
    }

    private static MediaItem parseMedia(JSONObject mo) {
        MediaItem mi = new MediaItem();
        mi.name = mo.optString("name", "");
        mi.path = mo.optString("path", "");
        mi.mimeType = mo.optString("mimeType", "image/png");
        mi.mediaKind = mo.optString("mediaKind", "");
        if (mi.mediaKind.isEmpty()) {
            String lowMime = mi.mimeType.toLowerCase(Locale.US);
            if (lowMime.startsWith("video/") || looksLikeVideo(mi.path) || looksLikeVideo(mi.name)) {
                mi.mediaKind = "video";
            } else if (lowMime.startsWith("audio/") || looksLikeAudio(mi.path) || looksLikeAudio(mi.name)) {
                mi.mediaKind = "audio";
            } else {
                mi.mediaKind = "image";
            }
        }
        mi.sizeBytes = mo.optLong("sizeBytes", 0L);
        mi.caption = mo.optString("caption", "");
        mi.urlPath = mo.optString("urlPath", "");
        mi.thumbUrlPath = mo.optString("thumbUrlPath", "");
        return mi;
    }

    private static ArtifactMeta parseArtifact(JSONObject ao) {
        ArtifactMeta am = new ArtifactMeta();
        am.name = ao.optString("name", "");
        am.fileName = ao.optString("fileName", am.name);
        am.path = ao.optString("path", "");
        am.title = ao.optString("title", am.name);
        am.kind = ao.optString("kind", "doc");
        am.location = ao.optString("location", "artifact");
        am.mimeType = ao.optString("mimeType", "text/plain");
        am.summary = ao.optString("summary", "");
        am.sizeBytes = ao.optLong("sizeBytes", 0L);
        am.updatedMs = ao.optLong("updatedMs", 0L);
        am.urlPath = ao.optString("urlPath", "");
        am.thumbUrlPath = ao.optString("thumbUrlPath", "");
        return am;
    }

    private static void parseFileChangesInto(JSONArray arr, List<FileChangeItem> dest) {
        dest.clear();
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject fo = arr.optJSONObject(i);
            if (fo == null) continue;
            FileChangeItem fc = new FileChangeItem();
            fc.path = fo.optString("path", "");
            fc.name = fo.optString("name", "");
            fc.added = fo.optInt("added", 0);
            fc.removed = fo.optInt("removed", 0);
            fc.diff = fo.optString("diff", "");
            if (!fc.name.isEmpty() || !fc.path.isEmpty()) dest.add(fc);
        }
    }

    static TranscriptPayload parseTranscript(JSONObject o) {
        TranscriptPayload p = new TranscriptPayload();
        if (o == null) return p;
        p.conversation = parseConversation(o.optJSONObject("conversation"));
        p.latestFocus = o.optString("latestFocus", "");
        p.totalSteps = o.optInt("totalSteps", 0);
        p.nextCursor = o.optString("nextCursor", "");
        p.hasMoreOlder = o.optBoolean("hasMoreOlder", !p.nextCursor.isEmpty());
        p.derivedState = o.optString("derivedState", p.conversation != null ? p.conversation.derivedState : "idle");
        p.isWorking = o.optBoolean("isWorking", p.conversation != null && p.conversation.isRunning());
        p.activeSinceMs = o.optLong("activeSinceMs", p.conversation != null ? p.conversation.activeSinceMs : 0L);
        p.statusLabel = o.optString("statusLabel", p.conversation != null ? p.conversation.statusLabel : "Idle");
        if (p.isWorking && "Running".equalsIgnoreCase(p.statusLabel)) p.statusLabel = "Working";
        p.statusDetail = o.optString("statusDetail", "");
        p.queue = parseQueueState(o.optJSONObject("queue"));
        if (p.conversation != null) {
            p.conversation.derivedState = p.derivedState;
            p.conversation.isWorking = p.isWorking || "running".equals(p.derivedState);
            p.conversation.activeSinceMs = p.activeSinceMs;
            p.conversation.queuedCount = p.queue.items.size();
            p.conversation.statusLabel = p.statusLabel;
            p.conversation.statusDetail = p.statusDetail;
            if (!p.latestFocus.isEmpty() && (p.conversation.currentFocus.isEmpty() || p.isWorking)) {
                p.conversation.currentFocus = p.latestFocus;
            }
        }
        parseStepsInto(o.optJSONArray("activeSteps"), p.activeSteps);
        parseFileChangesInto(o.optJSONArray("filesChanged"), p.filesChanged);

        JSONObject ctxObj = o.optJSONObject("context");
        if (ctxObj != null) {
            p.context.activeModel = ctxObj.optString("activeModel", "");
            p.context.contextUsedTokens = ctxObj.optLong("contextUsedTokens", 0L);
            p.context.contextLimitTokens = ctxObj.optLong("contextLimitTokens", 524288L);
            p.context.contextPct = ctxObj.optDouble("contextPct", 0.0);
            p.context.inputTokens = ctxObj.optLong("inputTokens", 0L);
            p.context.cacheReadTokens = ctxObj.optLong("cacheReadTokens", 0L);
            p.context.outputTokens = ctxObj.optLong("outputTokens", 0L);
            p.context.cumulativeInputTokens = ctxObj.optLong("cumulativeInputTokens", 0L);
            p.context.cumulativeOutputTokens = ctxObj.optLong("cumulativeOutputTokens", 0L);
            p.context.cumulativeCacheTokens = ctxObj.optLong("cumulativeCacheTokens", 0L);
            p.context.userPromptTokens = ctxObj.optLong("userPromptTokens", 0L);
            p.context.toolPayloadTokens = ctxObj.optLong("toolPayloadTokens", 0L);
            p.context.turnCount = ctxObj.optInt("turnCount", 0);
            p.context.totalDurationSec = ctxObj.optInt("totalDurationSec", 0);
            if (p.conversation != null) {
                p.conversation.contextUsedTokens = p.context.contextUsedTokens;
                p.conversation.contextLimitTokens = p.context.contextLimitTokens;
                p.conversation.contextPct = p.context.contextPct;
                p.conversation.activeModel = p.context.activeModel;
            }
        }

        JSONArray arts = o.optJSONArray("artifacts");
        if (arts != null) {
            for (int i = 0; i < arts.length(); i++) {
                JSONObject ao = arts.optJSONObject(i);
                if (ao == null) continue;
                ArtifactMeta am = parseArtifact(ao);
                if (!am.name.isEmpty()) p.artifacts.add(am);
            }
        }

        JSONArray mediaArr = o.optJSONArray("media");
        if (mediaArr != null) {
            for (int i = 0; i < mediaArr.length(); i++) {
                JSONObject mo = mediaArr.optJSONObject(i);
                if (mo != null) p.media.add(parseMedia(mo));
            }
        }

        JSONArray linkArr = o.optJSONArray("links");
        if (linkArr != null) {
            for (int i = 0; i < linkArr.length(); i++) {
                JSONObject lo = linkArr.optJSONObject(i);
                if (lo == null) continue;
                LinkItem li = new LinkItem();
                li.title = lo.optString("title", "");
                li.url = lo.optString("url", "");
                if (!li.url.isEmpty()) p.links.add(li);
            }
        }

        JSONArray bgArr = o.optJSONArray("backgroundTasks");
        if (bgArr != null) {
            for (int i = 0; i < bgArr.length(); i++) {
                JSONObject bo = bgArr.optJSONObject(i);
                if (bo == null) continue;
                BgTaskItem bt = new BgTaskItem();
                bt.taskId = bo.optString("taskId", "");
                bt.summary = bo.optString("summary", "");
                bt.status = bo.optString("status", "");
                bt.isDaemon = bo.optBoolean("isDaemon", false);
                bt.output = bo.optString("output", "");
                p.backgroundTasks.add(bt);
            }
        }

        JSONArray subArr = o.optJSONArray("subagents");
        if (subArr != null) {
            for (int i = 0; i < subArr.length(); i++) {
                JSONObject so = subArr.optJSONObject(i);
                if (so == null) continue;
                SubagentItem sb = new SubagentItem();
                sb.id = so.optString("id", "");
                sb.role = so.optString("role", "");
                sb.status = so.optString("status", "");
                sb.derivedState = so.optString("derivedState", "idle");
                sb.focus = so.optString("focus", "");
                sb.stepCount = so.optInt("stepCount", 0);
                sb.updateTime = so.optString("updateTime", "");
                if (!sb.id.isEmpty()) p.subagents.add(sb);
            }
        }

        JSONArray arr = o.optJSONArray("items");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject io = arr.optJSONObject(i);
                if (io == null) continue;
                TimelineItem ti = new TimelineItem();
                ti.stepIndex = io.optInt("stepIndex", i);
                ti.kind = io.optString("kind", "assistant");
                ti.timestamp = io.optString("timestamp", "");
                ti.model = io.optString("model", "");
                ti.text = io.optString("text", "");
                ti.isLive = io.optBoolean("isLive", false);
                ti.wasStopped = io.optBoolean("wasStopped", false);

                JSONObject ao = io.optJSONObject("activity");
                if (ao != null) {
                    TurnActivity act = new TurnActivity();
                    act.durationSec = ao.optInt("durationSec", 0);
                    act.exploredCount = ao.optInt("exploredCount", 0);
                    JSONArray th = ao.optJSONArray("thoughts");
                    if (th != null) {
                        for (int j = 0; j < th.length(); j++) {
                            String t = th.optString(j, "").trim();
                            if (!t.isEmpty()) act.thoughts.add(t);
                        }
                    }
                    JSONArray st = ao.optJSONArray("steps");
                    if (st != null) {
                        for (int j = 0; j < st.length(); j++) {
                            JSONObject to = st.optJSONObject(j);
                            if (to == null) continue;
                            ToolCallItem tc = new ToolCallItem();
                            tc.name = to.optString("name", "tool");
                            tc.kind = to.optString("kind", "tool");
                            tc.label = to.optString("label", tc.name);
                            tc.summary = to.optString("summary", tc.name);
                            tc.filePath = to.optString("filePath", "");
                            tc.fileName = to.optString("fileName", "");
                            tc.isReadOnly = to.optBoolean("isReadOnly", false);
                            tc.isDaemon = to.optBoolean("isDaemon", false);
                            tc.addedLines = to.optInt("addedLines", 0);
                            tc.removedLines = to.optInt("removedLines", 0);
                            tc.diffSnippet = to.optString("diffSnippet", "");
                            tc.args = to.optString("args", "");
                            tc.output = to.optString("output", "");
                            tc.status = to.optString("status", "DONE");
                            tc.startedMs = to.optLong("startedMs", to.optLong("startedAtMs", 0L));
                            tc.subagentConvId = to.optString("subagentConvId", "");
                            parseQuestionsInto(to.optJSONArray("questions"), tc.questions);

                            JSONArray tMed = to.optJSONArray("media");
                            if (tMed != null) {
                                for (int mi = 0; mi < tMed.length(); mi++) {
                                    JSONObject mo = tMed.optJSONObject(mi);
                                    if (mo != null) tc.media.add(parseMedia(mo));
                                }
                            }
                            act.steps.add(tc);
                        }
                    }
                    ti.activity = act;
                }

                parseFileChangesInto(io.optJSONArray("filesChanged"), ti.filesChanged);
                JSONArray tArts = io.optJSONArray("artifacts");
                if (tArts != null) {
                    for (int j = 0; j < tArts.length(); j++) {
                        JSONObject tao = tArts.optJSONObject(j);
                        if (tao != null) {
                            ArtifactMeta am = parseArtifact(tao);
                            if (!am.name.isEmpty()) ti.artifacts.add(am);
                        }
                    }
                }
                JSONArray tMed = io.optJSONArray("media");
                if (tMed != null) {
                    for (int j = 0; j < tMed.length(); j++) {
                        JSONObject mo = tMed.optJSONObject(j);
                        if (mo != null) ti.media.add(parseMedia(mo));
                    }
                }
                p.items.add(ti);
            }
        }
        JSONArray permArr = o.optJSONArray("pendingPermissions");
        if (permArr != null) {
            for (int i = 0; i < permArr.length(); i++) {
                JSONObject po = permArr.optJSONObject(i);
                if (po == null) continue;
                PermissionRequestItem pr = new PermissionRequestItem();
                pr.requestId = po.optString("requestId", "");
                pr.kind = po.optString("kind", "approval");
                pr.title = po.optString("title", "Approval Needed");
                pr.toolName = po.optString("toolName", "tool");
                pr.description = po.optString("description", "");
                pr.pendingTotal = permArr.length();
                parseQuestionsInto(po.optJSONArray("questions"), pr.questions);
                if (!pr.questions.isEmpty() && "approval".equals(pr.kind)) pr.kind = "question";
                JSONArray opts = po.optJSONArray("options");
                if (opts != null) {
                    for (int j = 0; j < opts.length(); j++) {
                        JSONObject oo = opts.optJSONObject(j);
                        if (oo == null) continue;
                        PermissionOption opt = new PermissionOption();
                        opt.optionId = oo.optString("optionId", "");
                        opt.name = oo.optString("name", opt.optionId);
                        opt.kind = oo.optString("kind", "");
                        if (!opt.optionId.isEmpty()) pr.options.add(opt);
                    }
                }
                if (!pr.requestId.isEmpty()) p.pendingPermissions.add(pr);
            }
        }
        return p;
    }

    static QueueState parseQueueState(JSONObject qo) {
        QueueState q = new QueueState();
        if (qo == null) return q;
        q.paused = qo.optBoolean("paused", false);
        JSONArray items = qo.optJSONArray("items");
        if (items != null) {
            for (int i = 0; i < items.length(); i++) {
                JSONObject io = items.optJSONObject(i);
                if (io == null) continue;
                QueuedMessage m = new QueuedMessage();
                m.id = io.optString("id", "");
                m.text = io.optString("text", "");
                m.mode = io.optString("mode", "send");
                m.model = io.optString("model", "");
                m.effort = io.optString("effort", "");
                m.approvalMode = io.optString("approvalMode", "");
                m.createdAt = io.optString("createdAt", "");
                if (!m.id.isEmpty()) q.items.add(m);
            }
        }
        return q;
    }

    private static void parseQuestionsInto(JSONArray qs, List<QuestionSpec> dest) {
        if (qs == null) return;
        for (int qi = 0; qi < qs.length(); qi++) {
            JSONObject qo = qs.optJSONObject(qi);
            if (qo == null) continue;
            QuestionSpec qSpec = new QuestionSpec();
            qSpec.id = qo.optString("id", "");
            qSpec.header = qo.optString("header", "");
            qSpec.question = qo.optString("question", "");
            if (qSpec.id.isEmpty()) qSpec.id = qSpec.question;
            qSpec.isMultiSelect = qo.optBoolean("isMultiSelect", qo.optBoolean("multiSelect", false));
            qSpec.isOther = qo.optBoolean("isOther", true);
            qSpec.isSecret = qo.optBoolean("isSecret", false);
            JSONArray opts = qo.optJSONArray("options");
            if (opts != null) {
                for (int oi = 0; oi < opts.length(); oi++) {
                    Object rawOpt = opts.opt(oi);
                    if (rawOpt instanceof JSONObject) {
                        JSONObject optObj = (JSONObject) rawOpt;
                        String lbl = optObj.optString("label", optObj.optString("text", ""));
                        String desc = optObj.optString("description", "");
                        if (!lbl.isEmpty()) {
                            qSpec.options.add(lbl);
                            qSpec.optionDescriptions.add(desc);
                        }
                    } else {
                        String opt = opts.optString(oi, "");
                        if (!opt.isEmpty()) {
                            qSpec.options.add(opt);
                            qSpec.optionDescriptions.add("");
                        }
                    }
                }
            }
            if (!qSpec.question.isEmpty()) dest.add(qSpec);
        }
    }

    static List<ProviderModelCatalog> parseProviderModelsResponse(JSONObject o) {
        List<ProviderModelCatalog> out = new ArrayList<>();
        JSONArray arr = o != null ? o.optJSONArray("providers") : null;
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject po = arr.optJSONObject(i);
            if (po == null) continue;
            ProviderModelCatalog cat = new ProviderModelCatalog();
            cat.id = po.optString("id", "");
            cat.status = po.optString("status", "unavailable");
            cat.reason = po.optString("reason", "");
            cat.launchEnabled = po.optBoolean("launchEnabled", false);
            cat.selectionMode = po.optString("selectionMode", "none");
            cat.revision = po.optString("revision", "");
            JSONArray ms = po.optJSONArray("models");
            if (ms != null) {
                for (int j = 0; j < ms.length(); j++) {
                    JSONObject mo = ms.optJSONObject(j);
                    if (mo == null) continue;
                    ProviderModelSpec spec = new ProviderModelSpec();
                    spec.id = mo.optString("id", "");
                    spec.label = mo.optString("label", spec.id);
                    spec.description = mo.optString("description", "");
                    spec.isDefault = mo.optBoolean("isDefault", false);
                    spec.defaultEffort = mo.optString("defaultEffort", "");
                    JSONArray efs = mo.optJSONArray("efforts");
                    if (efs != null) {
                        for (int k = 0; k < efs.length(); k++) {
                            JSONObject eo = efs.optJSONObject(k);
                            String eid = eo != null ? eo.optString("id", "") : efs.optString(k, "");
                            if (!eid.isEmpty()) spec.efforts.add(eid);
                        }
                    }
                    if (!spec.id.isEmpty()) cat.models.add(spec);
                }
            }
            if (!cat.id.isEmpty()) out.add(cat);
        }
        return out;
    }

    static List<WorkspaceInfo> parseWorkspacesResponse(JSONObject o, String[] defaultWsOut) {
        if (defaultWsOut != null && defaultWsOut.length > 0 && o != null) {
            defaultWsOut[0] = o.optString("defaultWorkspace", "");
        }
        List<WorkspaceInfo> out = new ArrayList<>();
        JSONArray arr = o != null ? o.optJSONArray("workspaces") : null;
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject wo = arr.optJSONObject(i);
            if (wo == null) continue;
            WorkspaceInfo wi = new WorkspaceInfo();
            wi.path = wo.optString("path", "");
            wi.name = wo.optString("name", wi.path);
            wi.sessionCount = wo.optInt("sessionCount", 0);
            wi.branch = wo.optString("branch", "");
            JSONArray ps = wo.optJSONArray("providers");
            if (ps != null) {
                for (int k = 0; k < ps.length(); k++) {
                    String pv = ps.optString(k, "");
                    if (!pv.isEmpty()) wi.providers.add(pv);
                }
            }
            if (!wi.path.isEmpty()) out.add(wi);
        }
        return out;
    }

    static UsageSummary parseUsageSummary(JSONObject o) {
        UsageSummary us = new UsageSummary();
        if (o == null) return us;
        us.generatedAt = o.optString("generatedAt", "");
        us.quotaNote = o.optString("quotaNote", "");
        us.conversationCount = o.optInt("conversationCount", 0);
        us.runningCount = o.optInt("runningCount", 0);
        parseUsageWindow(o.optJSONObject("window5h"), us.window5h);
        parseUsageWindow(o.optJSONObject("window7d"), us.window7d);
        parseUsageWindow(o.optJSONObject("allTime"), us.allTime);
        JSONArray bp = o.optJSONArray("byProvider");
        if (bp != null) {
            for (int i = 0; i < bp.length(); i++) {
                JSONObject po = bp.optJSONObject(i);
                if (po == null) continue;
                ProviderUsageEntry pe = new ProviderUsageEntry();
                pe.id = po.optString("id", "");
                pe.label = po.optString("label", pe.id);
                pe.plan = po.optString("plan", "");
                pe.quotaNote = po.optString("quotaNote", "");
                pe.conversationCount = po.optInt("conversationCount", 0);
                pe.runningCount = po.optInt("runningCount", 0);
                parseUsageWindow(po.optJSONObject("window5h"), pe.window5h);
                parseUsageWindow(po.optJSONObject("window7d"), pe.window7d);
                parseUsageWindow(po.optJSONObject("allTime"), pe.allTime);
                if (!pe.id.isEmpty()) us.byProvider.add(pe);
            }
        }
        return us;
    }

    private static void parseUsageWindow(JSONObject wo, UsageWindow dest) {
        if (wo == null) return;
        dest.inputTokens = wo.optLong("inputTokens", 0L);
        dest.outputTokens = wo.optLong("outputTokens", 0L);
        dest.cacheReadTokens = wo.optLong("cacheReadTokens", 0L);
        dest.totalTokens = wo.optLong("totalTokens", 0L);
        dest.turns = wo.optInt("turns", 0);
        dest.responses = wo.optInt("responses", 0);
        JSONArray bm = wo.optJSONArray("byModel");
        if (bm != null) {
            for (int i = 0; i < bm.length(); i++) {
                JSONObject mo = bm.optJSONObject(i);
                if (mo == null) continue;
                ModelUsageRow r = new ModelUsageRow();
                r.model = mo.optString("model", "");
                r.inputTokens = mo.optLong("inputTokens", 0L);
                r.outputTokens = mo.optLong("outputTokens", 0L);
                r.cacheReadTokens = mo.optLong("cacheReadTokens", 0L);
                r.totalTokens = mo.optLong("totalTokens", 0L);
                r.responses = mo.optInt("responses", 0);
                dest.byModel.add(r);
            }
        }
    }

    private static final ThreadLocal<SimpleDateFormat> ISO_FMT = new ThreadLocal<SimpleDateFormat>() {
        @Override
        protected SimpleDateFormat initialValue() {
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
            return sdf;
        }
    };

    static long parseIsoMs(String iso) {
        if (iso == null || iso.isEmpty()) return 0L;
        try {
            int dot = iso.indexOf('.');
            long fracMs = 0L;
            String base = iso;
            if (dot >= 0) {
                int z = iso.indexOf('Z', dot);
                String frac = z > dot ? iso.substring(dot + 1, z) : iso.substring(dot + 1);
                if (!frac.isEmpty()) {
                    while (frac.length() < 3) frac += "0";
                    fracMs = Long.parseLong(frac.substring(0, 3));
                }
                base = iso.substring(0, dot) + "Z";
            }
            Date d = ISO_FMT.get().parse(base);
            return d != null ? (d.getTime() + fracMs) : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    static long startOfLocalDayMs(long nowMs) {
        Calendar cal = Calendar.getInstance();
        cal.setTimeInMillis(nowMs);
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    static boolean isConversationToday(ConversationItem c, long todayStartMs) {
        if (c == null) return false;
        long ts = parseIsoMs(c.updateTime);
        if (ts <= 0L) ts = parseIsoMs(c.createTime);
        return ts >= todayStartMs;
    }

    static String formatIsoRelativeShort(String iso) {
        long ms = parseIsoMs(iso);
        if (ms <= 0L) return "";
        long diff = Math.max(0L, System.currentTimeMillis() - ms);
        long sec = diff / 1000L;
        if (sec < 45) return "now";
        long min = sec / 60L;
        if (min < 60) return min + "m";
        long hr = min / 60L;
        if (hr < 24) return hr + "h";
        return (hr / 24L) + "d";
    }

    static String formatIsoAgo(String iso) {
        String s = formatIsoRelativeShort(iso);
        if (s.isEmpty()) return "";
        if ("now".equals(s)) return "just now";
        return s + " ago";
    }

    static String formatDuration(int sec) {
        if (sec <= 0) return "1s";
        if (sec < 60) return sec + "s";
        int m = sec / 60;
        int rem = sec % 60;
        if (m < 60) return rem == 0 ? (m + "m") : (m + "m " + rem + "s");
        int h = m / 60;
        int rm = m % 60;
        return rm == 0 ? (h + "h") : (h + "h " + rm + "m");
    }

    static String formatModelHuman(String model) {
        if (model == null || model.isEmpty()) return "Gemini 4 Neon (High)";
        String m = model.toLowerCase(Locale.US);
        if (m.contains("-tiered-")) return "Orchestrator";
        if (m.contains("orchestrator") && m.contains("neon")) return "Orchestrator (Neon)";
        if (m.contains("orchestrator") && m.contains("argon")) return "Orchestrator (Argon)";
        if (m.equals("gemini-pro-orchestrator")) return "Orchestrator (Carbon)";
        if (m.contains("orchestrator")) return "Orchestrator";
        String m1Suffix = m.contains("[1m]") ? " (1M)" : "";
        if (m.equals("fable") || m.contains("fable-5-2")) return "Fable 5.2" + m1Suffix;
        if (m.contains("fable-5-1")) return "Fable 5.1" + m1Suffix;
        if (m.contains("fable-5")) return "Fable 5" + m1Suffix;
        String tierSuffix = m.endsWith("-xhigh") ? " (XHigh)"
            : (m.endsWith("-high") ? " (High)"
            : (m.endsWith("-medium") ? " (Medium)"
            : (m.endsWith("-low") ? " (Low)" : "")));
        if (m.contains("claude-opus-5-5")) return "Claude Opus 5.5" + tierSuffix;
        if (m.contains("claude-sonnet-5-5")) return "Claude Sonnet 5.5" + tierSuffix;
        if (m.contains("claude-opus") || m.equals("opus")) return "Opus 5.5" + tierSuffix;
        if (m.contains("claude-sonnet") || m.equals("sonnet")) return "Sonnet 5.5" + tierSuffix;
        if (m.contains("claude-haiku") || m.equals("haiku")) return "Haiku 5.5" + m1Suffix;
        if (m.equals("default")) return "Opus 5.5 (Default)";
        if (m.equals("claude")) return "Claude Code";
        if (m.startsWith("gpt-")) {
            String[] parts = model.split("-");
            if (parts.length >= 2) {
                StringBuilder sb = new StringBuilder("GPT-" + parts[1]);
                for (int i = 2; i < parts.length; i++) {
                    String part = parts[i];
                    if (part.isEmpty()) continue;
                    sb.append(" ");
                    if ("codex".equalsIgnoreCase(part)) sb.append("Codex");
                    else sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
                }
                return sb.toString();
            }
        }
        if (m.equals("codex")) return "Codex";
        if (m.contains("neon")) return "Gemini 4 Neon" + tierSuffix;
        if (m.contains("carbon")) return "Gemini 4 Carbon" + tierSuffix;
        if (m.contains("hydrogen")) return "Gemini 4 Hydrogen" + tierSuffix;
        if (m.contains("argon")) return "Gemini 4 Argon" + tierSuffix;
        if (m.contains("flash_lite") || m.contains("flash-lite")) return "Flash Lite";
        if (m.contains("flash")) return "Flash";
        if (m.equals("pro")) return "Pro";
        return model;
    }

    static String normalizeProviderKey(String provider) {
        if (provider == null) return "gemini";
        String p = provider.trim().toLowerCase(Locale.US);
        if ("claude".equals(p) || "claude-code".equals(p)) return "claude";
        if ("codex".equals(p)) return "codex";
        return "gemini";
    }

    static String defaultModelIdForProvider(String provider) {
        String p = normalizeProviderKey(provider);
        if ("claude".equals(p)) return "opus";
        if ("codex".equals(p)) return "gpt-6.2-sol";
        return "gemini-4-neon-high";
    }

    static String normalizeApprovalMode(String raw) {
        if (raw == null) return "ask";
        String m = raw.trim().toLowerCase(Locale.US);
        if ("yolo".equals(m) || "danger".equals(m) || "danger-full-access".equals(m)
                || "bypass".equals(m) || "bypasspermissions".equals(m) || "full_bypass".equals(m)) {
            return "yolo";
        }
        if ("auto".equals(m) || "full_auto".equals(m) || "full-auto".equals(m)
                || "acceptedits".equals(m) || "accept-edits".equals(m) || "accept_edits".equals(m)) {
            return "auto";
        }
        if ("plan".equals(m) || "read_only".equals(m) || "read-only".equals(m)) {
            return "plan";
        }
        return "ask";
    }

    static String approvalModeShortLabel(String raw) {
        String m = normalizeApprovalMode(raw);
        if ("yolo".equals(m)) return "YOLO";
        if ("auto".equals(m)) return "Auto";
        if ("plan".equals(m)) return "Plan";
        return "Ask";
    }

    static String approvalModeHumanLabel(String raw) {
        String m = normalizeApprovalMode(raw);
        if ("yolo".equals(m)) return "YOLO Bypass";
        if ("auto".equals(m)) return "Auto Edits";
        if ("plan".equals(m)) return "Plan / Read-Only";
        return "Ask Approvals";
    }

    static boolean isModelCompatibleWithProvider(String modelId, String provider) {
        if (modelId == null) return false;
        String trimmed = modelId.trim();
        if (trimmed.isEmpty() || "<synthetic>".equals(trimmed)) return false;
        String low = trimmed.toLowerCase(Locale.US);
        String p = normalizeProviderKey(provider);
        if ("claude".equals(p)) {
            if ("claude".equals(low)) return false;
            if (low.matches("^claude-(?:opus|sonnet|haiku)-[\\d-]+-(?:low|medium|high|xhigh)$")) return false;
            if (low.startsWith("gemini-") || low.startsWith("gpt-") || low.startsWith("codex")
                    || low.contains("orchestrator") || "pro".equals(low) || "flash".equals(low)
                    || "flash_lite".equals(low) || "flash-lite".equals(low)
                    || low.matches("^o[134](?:-.*)?$")) {
                return false;
            }
            return "default".equals(low) || "opus".equals(low) || "sonnet".equals(low)
                || "haiku".equals(low) || "fable".equals(low) || low.startsWith("claude-");
        }
        if ("codex".equals(p)) {
            if ("codex".equals(low)) return false;
            if (low.startsWith("claude-") || low.startsWith("gemini-") || low.contains("orchestrator")
                    || "default".equals(low) || "opus".equals(low) || "sonnet".equals(low)
                    || "haiku".equals(low) || "fable".equals(low) || "pro".equals(low) || "flash".equals(low)
                    || "flash_lite".equals(low) || "flash-lite".equals(low)) {
                return false;
            }
            return low.startsWith("gpt-") || low.contains("codex") || low.matches("^o[134](?:-.*)?$");
        }
        // gemini / antigravity
        if (low.startsWith("gpt-") || low.contains("codex") || "default".equals(low)
                || "opus".equals(low) || "sonnet".equals(low) || "haiku".equals(low) || "fable".equals(low)
                || low.matches("^o[134](?:-.*)?$")) {
            return false;
        }
        return true;
    }

    static String formatTokensCompact(long tokens) {
        if (tokens <= 0) return "0";
        if (tokens >= 1_000_000) return String.format(Locale.US, "%.1fM", tokens / 1_000_000.0);
        if (tokens >= 1_000) return String.format(Locale.US, "%.0fk", tokens / 1_000.0);
        return String.valueOf(tokens);
    }

    static String formatBytesCompact(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return Math.max(1, bytes / 1024) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    static String formatMediaTimeMs(int ms) {
        if (ms <= 0) return "0:00";
        int totalSec = ms / 1000;
        int sec = totalSec % 60;
        int min = (totalSec / 60) % 60;
        int hr = totalSec / 3600;
        if (hr > 0) {
            return String.format(Locale.US, "%d:%02d:%02d", hr, min, sec);
        }
        return String.format(Locale.US, "%d:%02d", min, sec);
    }
}
