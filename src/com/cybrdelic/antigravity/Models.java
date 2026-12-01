package com.cybrdelic.antigravity;

import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

final class Models {
    private Models() {}

    static final class StepItem {
        String title = "";
        String status = "pending"; // done, in_progress, pending, failed, skipped
    }

    static final class MediaItem {
        String name = "";
        String path = "";
        String mimeType = "image/png";
        long sizeBytes;
        String caption = "";
        String urlPath = "";
    }

    static final class QuestionSpec {
        String question = "";
        boolean isMultiSelect;
        final List<String> options = new ArrayList<>();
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
        String kind = "doc"; // plan, walkthrough, task, doc, image, pdf, html, json
        String location = "artifact";
        String mimeType = "text/plain";
        String summary = "";
        long sizeBytes;
        long updatedMs;
        String urlPath = "";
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

    static final class UsageSummary {
        String generatedAt = "";
        String quotaNote = "";
        int conversationCount;
        int runningCount;
        final UsageWindow window5h = new UsageWindow();
        final UsageWindow window7d = new UsageWindow();
        final UsageWindow allTime = new UsageWindow();
    }

    static final class FileEntry {
        String name = "";
        String relPath = "";
        String path = "";
        String root = "";
        String kind = "file";
        long sizeBytes;
    }

    static final class FilePreview {
        String name = "";
        String path = "";
        String mimeType = "";
        long sizeBytes;
        boolean isImage;
        boolean isPdf;
        boolean isBinary;
        boolean truncated;
        String urlPath = "";
        String content = "";
    }

    static final class GitFileChange {
        String status = "M";
        String name = "";
        String path = "";
        String relPath = "";
        int added;
        int removed;
        String diff = "";
    }

    static final class GitRepoChanges {
        String workspace = "";
        String workspaceName = "";
        String branch = "";
        final List<GitFileChange> files = new ArrayList<>();
    }

    static final class AttachmentDraft {
        String name = "";
        String path = "";
        String mimeType = "";
        long sizeBytes;
        String urlPath = "";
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
        String title = "";
        String toolName = "";
        String description = "";
        final List<PermissionOption> options = new ArrayList<>();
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
        String source = "desktop";
        String title = "";
        String summary = "";
        String projectId = "";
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
        String derivedState = "idle"; // running, stopping, stopped, waiting_input, completed, idle
        String statusLabel = "Idle";
        String statusDetail = "";
        String matchSource = "";
        String matchSnippet = "";
        final List<StepItem> activeSteps = new ArrayList<>();

        boolean isRunning() {
            return "RUN_STATE_RUNNING".equals(runState) || "running".equals(derivedState);
        }

        boolean isStopping() {
            return "RUN_STATE_CANCELLING".equals(runState) || "stopping".equals(derivedState);
        }

        boolean isStopped() {
            return "stopped".equals(derivedState);
        }

        boolean isWaiting() {
            return "waiting_input".equals(derivedState);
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
            if (isRunning() && currentFocus != null && !currentFocus.isEmpty()) {
                return currentFocus;
            }
            if (isStopped() && statusDetail != null && !statusDetail.isEmpty()) {
                return statusDetail;
            }
            if (isWaiting() && statusDetail != null && !statusDetail.isEmpty()) {
                return statusDetail;
            }
            if (lastReplySnippet != null && !lastReplySnippet.isEmpty()) {
                return lastReplySnippet;
            }
            if (summary != null && !summary.isEmpty()) {
                String clean = summary;
                int fuIdx = clean.indexOf("User follow-up:");
                if (fuIdx >= 0 && clean.startsWith("Continuing from conversation")) {
                    clean = clean.substring(fuIdx + "User follow-up:".length());
                }
                return clean
                    .replace("[MOBILE_USER]", "")
                    .replaceAll("\\[([^\\]]+)\\]\\((?:file:///|https?://|conversation://)[^)]*\\)", "$1")
                    .replaceAll("file:///[^\\s)]+", "")
                    .replaceAll("\\s+", " ")
                    .trim();
            }
            return "";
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
        int totalSteps;
    }

    static final class HealthInfo {
        boolean ok;
        boolean lsConnected;
        boolean agyInstalled;
        boolean agyReady;
        String endpointLabel = "";
        String baseUrl = "";
        long latencyMs;
        String error = "";
    }

    static ConversationItem parseConversation(JSONObject o) {
        ConversationItem c = new ConversationItem();
        if (o == null) return c;
        c.id = o.optString("id", "");
        c.source = o.optString("source", c.id.startsWith("acp:") ? "acp" : "desktop");
        c.matchSource = o.optString("matchSource", "");
        c.matchSnippet = o.optString("matchSnippet", "");
        JSONObject meta = o.optJSONObject("metadata");
        if (meta != null) {
            c.projectId = meta.optString("projectId", "");
            c.createTime = meta.optString("createTime", "");
        }
        JSONObject ann = o.optJSONObject("annotations");
        if (ann != null) {
            c.title = ann.optString("title", "");
            c.pinned = ann.optBoolean("pinned", false);
            c.starred = ann.optBoolean("starred", false);
            c.archived = ann.optBoolean("archived", false);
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
            c.activeModel = tel.optString("activeModel", "");
            c.derivedState = tel.optString("derivedState", c.isRunning() ? "running" : "idle");
            c.statusLabel = tel.optString("statusLabel", c.isRunning() ? "Running" : "Idle");
            c.statusDetail = tel.optString("statusDetail", "");
            parseStepsInto(tel.optJSONArray("activeSteps"), c.activeSteps);
        } else if (c.isRunning()) {
            c.derivedState = "running";
            c.statusLabel = "Running";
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
        mi.sizeBytes = mo.optLong("sizeBytes", 0L);
        mi.caption = mo.optString("caption", "");
        mi.urlPath = mo.optString("urlPath", "");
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
        p.derivedState = o.optString("derivedState", p.conversation != null ? p.conversation.derivedState : "idle");
        p.statusLabel = o.optString("statusLabel", p.conversation != null ? p.conversation.statusLabel : "Idle");
        p.statusDetail = o.optString("statusDetail", "");
        if (p.conversation != null) {
            p.conversation.derivedState = p.derivedState;
            p.conversation.statusLabel = p.statusLabel;
            p.conversation.statusDetail = p.statusDetail;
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
                            tc.subagentConvId = to.optString("subagentConvId", "");

                            JSONArray qs = to.optJSONArray("questions");
                            if (qs != null) {
                                for (int qi = 0; qi < qs.length(); qi++) {
                                    JSONObject qo = qs.optJSONObject(qi);
                                    if (qo == null) continue;
                                    QuestionSpec qSpec = new QuestionSpec();
                                    qSpec.question = qo.optString("question", "");
                                    qSpec.isMultiSelect = qo.optBoolean("isMultiSelect", false);
                                    JSONArray opts = qo.optJSONArray("options");
                                    if (opts != null) {
                                        for (int oi = 0; oi < opts.length(); oi++) {
                                            String opt = opts.optString(oi, "");
                                            if (!opt.isEmpty()) qSpec.options.add(opt);
                                        }
                                    }
                                    if (!qSpec.question.isEmpty()) tc.questions.add(qSpec);
                                }
                            }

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
                pr.title = po.optString("title", "Approval Needed");
                pr.toolName = po.optString("toolName", "tool");
                pr.description = po.optString("description", "");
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
        if (model == null || model.isEmpty()) return "Gemini 4 Neon";
        String m = model.toLowerCase(Locale.US);
        if (m.contains("orchestrator")) return "Orchestrator";
        if (m.contains("neon") && m.contains("xhigh")) return "Gemini 4 Neon Extra";
        if (m.contains("neon") && m.contains("high")) return "Gemini 4 Neon High";
        if (m.contains("neon") && m.contains("low")) return "Gemini 4 Neon Low";
        if (m.contains("neon")) return "Gemini 4 Neon";
        if (m.contains("carbon") && m.contains("high")) return "Gemini 4 Carbon High";
        if (m.contains("carbon")) return "Gemini 4 Carbon";
        if (m.contains("hydrogen") && m.contains("xhigh")) return "Gemini 4 Hydrogen Extra";
        if (m.contains("hydrogen") && m.contains("high")) return "Gemini 4 Hydrogen High";
        if (m.contains("hydrogen")) return "Gemini 4 Hydrogen";
        if (m.contains("argon")) return "Gemini 4 Argon";
        if (m.contains("flash_lite") || m.contains("flash-lite")) return "Flash Lite";
        if (m.contains("flash")) return "Flash";
        if (m.contains("pro")) return "Pro";
        return model;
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
}
