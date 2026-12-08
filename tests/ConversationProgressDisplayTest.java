package com.cybrdelic.antigravity;

import java.util.Map;
import java.util.Objects;
import org.json.JSONObject;

final class ConversationProgressDisplayTest {
    private static int count = 0;

    private static void eq(Object expected, Object actual) {
        count++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("Expected <" + expected + "> but got <" + actual + ">");
        }
    }

    public static void main(String[] args) throws Exception {
        JSONObject liveJson = new JSONObject()
            .put("id", "provider:native:codex:123")
            .put("provider", "codex")
            .put("state", new JSONObject().put("runState", "RUN_STATE_RUNNING").put("summary", "Fix login bug"))
            .put("telemetry", new JSONObject()
                .put("derivedState", "running")
                .put("isWorking", true)
                .put("stepCount", 4)
                .put("currentFocus", "Editing ApiClient.java")
                .put("statusLabel", "Working")
                .put("statusDetail", "Active turn"));
        Models.ConversationItem live = Models.parseConversation(liveJson);
        eq(true, live.isRunning());
        eq(4, live.stepCount);
        eq("Step 4 \u00b7 Editing ApiClient.java", live.displayPreview());

        live.currentFocus = "";
        live.statusDetail = "";
        eq("Step 4 in progress", live.displayPreview());

        live.stepCount = 0;
        live.statusDetail = "Working in Claude\u2026";
        eq("Working in Claude\u2026", live.displayPreview());

        JSONObject qJson = new JSONObject()
            .put("id", "conv-gemini-q")
            .put("provider", "gemini")
            .put("state", new JSONObject().put("runState", "RUN_STATE_IDLE").put("summary", "Deploy app"))
            .put("telemetry", new JSONObject()
                .put("derivedState", "waiting_question")
                .put("isWorking", false)
                .put("stepCount", 6)
                .put("statusLabel", "Input requested")
                .put("statusDetail", "Confirm prod target?"));
        Models.ConversationItem q = Models.parseConversation(qJson);
        eq(false, q.isRunning());
        eq(true, q.isWaiting());
        eq("Confirm prod target?", q.displayPreview());

        JSONObject trJson = new JSONObject()
            .put("derivedState", "running")
            .put("isWorking", true)
            .put("latestFocus", "Running Gradle build")
            .put("statusLabel", "Working")
            .put("statusDetail", "Executing task")
            .put("conversation", new JSONObject()
                .put("id", "conv-gem-1")
                .put("provider", "gemini")
                .put("state", new JSONObject().put("runState", "RUN_STATE_RUNNING")));
        Models.TranscriptPayload tr = Models.parseTranscript(trJson);
        eq("Running Gradle build", tr.conversation.currentFocus);
        eq(true, tr.conversation.isRunning());

        JSONObject multiPermJson = new JSONObject("{\"derivedState\":\"waiting_permission\",\"pendingPermissions\":[{\"requestId\":\"r1\",\"kind\":\"approval\",\"title\":\"Run cargo test\",\"options\":[{\"optionId\":\"allow\",\"name\":\"Allow\",\"kind\":\"allow_once\"}]},{\"requestId\":\"r2\",\"kind\":\"question\",\"title\":\"Target\",\"questions\":[{\"id\":\"t\",\"question\":\"Which?\",\"options\":[{\"label\":\"Release\",\"description\":\"Optimized\"}]}]}]}");
        Models.TranscriptPayload multi = Models.parseTranscript(multiPermJson);
        eq(2, multi.pendingPermissions.size());
        eq(2, multi.pendingPermissions.get(0).pendingTotal);
        eq(2, multi.pendingPermissions.get(1).pendingTotal);
        eq("Optimized", multi.pendingPermissions.get(1).questions.get(0).optionDescriptions.get(0));

        long todayStart = Models.startOfLocalDayMs(System.currentTimeMillis());
        Models.ConversationItem cToday = new Models.ConversationItem();
        cToday.updateTime = java.time.Instant.now().toString();
        Models.ConversationItem cOld = new Models.ConversationItem();
        cOld.updateTime = "2020-01-01T12:00:00Z";
        eq(true, Models.isConversationToday(cToday, todayStart));
        eq(false, Models.isConversationToday(cOld, todayStart));

        eq("yolo", Models.normalizeApprovalMode("bypassPermissions"));
        eq("yolo", Models.normalizeApprovalMode("danger-full-access"));
        eq("auto", Models.normalizeApprovalMode("acceptEdits"));
        eq("plan", Models.normalizeApprovalMode("read-only"));
        eq("ask", Models.normalizeApprovalMode("unknown"));
        eq("YOLO", Models.approvalModeShortLabel("yolo"));
        eq("Plan / Read-Only", Models.approvalModeHumanLabel("plan"));

        JSONObject settingsJson = new JSONObject()
            .put("providers", new JSONObject()
                .put("gemini", new JSONObject().put("engine", "acp").put("effort", "xhigh").put("approvalMode", "yolo").put("yoloEnabled", true))
                .put("codex", new JSONObject().put("model", "gpt-5.4").put("approvalMode", "plan").put("sandbox", "read-only"))
                .put("claude", new JSONObject().put("model", "claude-opus-4-6").put("approvalMode", "auto").put("permissionMode", "acceptEdits")));
        Map<String, Models.ProviderSetting> parsedSettings = Models.parseProviderSettingsResponse(settingsJson);
        eq(3, parsedSettings.size());
        eq("acp", parsedSettings.get("gemini").engine);
        eq("yolo", parsedSettings.get("gemini").approvalMode);
        eq(true, parsedSettings.get("gemini").yoloEnabled);
        eq("plan", parsedSettings.get("codex").approvalMode);
        eq("read-only", parsedSettings.get("codex").sandbox);
        eq("auto", parsedSettings.get("claude").approvalMode);

        System.out.println(count + " conversation progress display checks passed");
    }
}
