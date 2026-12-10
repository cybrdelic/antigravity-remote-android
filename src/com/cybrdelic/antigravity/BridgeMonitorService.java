package com.cybrdelic.antigravity;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.RemoteInput;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.Bundle;
import android.os.IBinder;
import android.util.Log;
import org.json.JSONObject;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Opt-in foreground background monitor that listens to the bridge SSE event stream (with fallback polling)
 * and posts native Android notifications for completed turns, actionable approvals/questions, and low quota alerts.
 */
public final class BridgeMonitorService extends Service {
    static final String PREF_MONITOR_ENABLED = "backgroundMonitorEnabled";
    static final String EXTRA_OPEN_CONV_ID = "open_conv_id";
    static final String ACTION_RESOLVE_PERMISSION = "com.cybrdelic.antigravity.ACTION_RESOLVE_PERMISSION";
    private static final String EXTRA_CONV_ID = "perm_conv_id";
    private static final String EXTRA_REQUEST_ID = "perm_req_id";
    private static final String EXTRA_OPTION_ID = "perm_opt_id";
    private static final String EXTRA_CANCELLED = "perm_cancelled";
    private static final String EXTRA_IS_QUESTION = "perm_is_question";
    private static final String EXTRA_QUESTION_KEY = "perm_q_key";
    private static final String EXTRA_CHOICE_VALUE = "perm_choice_value";
    private static final String EXTRA_FALLBACK_MSG = "perm_fallback_msg";
    private static final String EXTRA_NOTIF_ID = "perm_notif_id";
    private static final String EXTRA_REPLY_TEXT = "perm_remote_reply";
    private static final String CHANNEL_SERVICE = "cybr_monitor_service";
    private static final String CHANNEL_ALERTS = "cybr_agent_alerts";
    private static final int FOREGROUND_ID = 44201;

    private final AtomicInteger notifySeq = new AtomicInteger(44210);
    private volatile boolean stopped = false;
    private ApiClient api;
    private volatile ApiClient.SseSubscription activeSse;
    private Thread workerThread;
    private final ExecutorService actionExec = Executors.newCachedThreadPool();
    private final Map<String, String> lastStates = new HashMap<>();
    private final Map<String, String> lastTitles = new HashMap<>();
    private final Map<String, String> activePermSignatures = new HashMap<>();
    private final Set<String> alertedLowQuotaWindows = new HashSet<>();
    private long lastQuotaResetCheckMs = 0L;

    static void syncServiceState(Context ctx, boolean enabled) {
        if (ctx == null) return;
        SharedPreferences p = ctx.getSharedPreferences("antigravity-native", MODE_PRIVATE);
        p.edit().putBoolean(PREF_MONITOR_ENABLED, enabled).apply();
        Intent i = new Intent(ctx, BridgeMonitorService.class);
        try {
            if (enabled) {
                ctx.startForegroundService(i);
            } else {
                ctx.stopService(i);
            }
        } catch (Exception e) {
            Log.w("CybrMonitor", "syncServiceState failed: " + e.getMessage());
        }
    }

    static boolean isEnabled(Context ctx) {
        if (ctx == null) return false;
        return ctx.getSharedPreferences("antigravity-native", MODE_PRIVATE)
            .getBoolean(PREF_MONITOR_ENABLED, false);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        api = new ApiClient(this);
        ensureChannels();
        Notification fg = new Notification.Builder(this, CHANNEL_SERVICE)
            .setContentTitle("CybrRemote Monitor")
            .setContentText("Listening for agent finishes, approvals & renders")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .setContentIntent(buildOpenAppIntent(""))
            .build();
        startForeground(FOREGROUND_ID, fg);
        startMonitorLoop();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_RESOLVE_PERMISSION.equals(intent.getAction())) {
            handlePermissionActionIntent(intent);
            return isEnabled(this) ? START_STICKY : START_NOT_STICKY;
        }
        if (!isEnabled(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        stopped = true;
        if (activeSse != null) {
            try { activeSse.close(); } catch (Exception ignored) {}
            activeSse = null;
        }
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        actionExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannels() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel svc = new NotificationChannel(
            CHANNEL_SERVICE, "Bridge Monitor", NotificationManager.IMPORTANCE_LOW);
        svc.setDescription("Keeps background bridge alert listener connected");
        nm.createNotificationChannel(svc);

        NotificationChannel alerts = new NotificationChannel(
            CHANNEL_ALERTS, "Agent Alerts", NotificationManager.IMPORTANCE_HIGH);
        alerts.setDescription("Notifies on completed turns, approvals, questions, and low quota");
        nm.createNotificationChannel(alerts);
    }

    private PendingIntent buildOpenAppIntent(String convId) {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (convId != null && !convId.isEmpty()) {
            i.putExtra(EXTRA_OPEN_CONV_ID, convId);
        }
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(this, Math.abs((convId != null ? convId : "home").hashCode()), i, flags);
    }

    private void postAlert(String title, String body, String convId) {
        if (stopped) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ALERTS);
        b.setContentTitle(title)
            .setContentText(body)
            .setStyle(new Notification.BigTextStyle().bigText(body))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setAutoCancel(true)
            .setContentIntent(buildOpenAppIntent(convId));
        nm.notify(notifySeq.incrementAndGet(), b.build());
    }

    private void startMonitorLoop() {
        workerThread = new Thread(() -> {
            while (!stopped && isEnabled(this)) {
                try {
                    api.reloadFromPrefs();
                    final Object waitLock = new Object();
                    final boolean[] sseDropped = {false};
                    activeSse = api.connectEventStream(null, new ApiClient.SseListener() {
                        @Override
                        public void onEvent(String eventType, JSONObject data) {
                            handleSseEvent(eventType, data);
                        }

                        @Override
                        public void onDisconnected(Exception error) {
                            synchronized (waitLock) {
                                sseDropped[0] = true;
                                waitLock.notifyAll();
                            }
                        }
                    });
                    long lastPollMs = System.currentTimeMillis() - 22_500L;
                    while (!stopped && !sseDropped[0] && isEnabled(this)) {
                        long now = System.currentTimeMillis();
                        if (now - lastPollMs >= 25_000L) {
                            lastPollMs = now;
                            pollOnce();
                        }
                        synchronized (waitLock) {
                            if (!sseDropped[0] && !stopped) {
                                waitLock.wait(8000L);
                            }
                        }
                    }
                    if (activeSse != null) {
                        try { activeSse.close(); } catch (Exception ignored) {}
                        activeSse = null;
                    }
                } catch (InterruptedException ie) {
                    break;
                } catch (Exception e) {
                    Log.w("CybrMonitor", "Monitor loop iteration failed: " + e.getMessage());
                }
                if (!stopped) {
                    try { Thread.sleep(6000L); } catch (InterruptedException ie) { break; }
                }
            }
        }, "cybr-bg-monitor");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    private static int permNotifIdForConv(String convId) {
        return 100000 + (Math.abs((convId != null ? convId : "").hashCode()) % 800000);
    }

    private void cancelPermAlert(String convId) {
        if (convId == null || convId.isEmpty()) return;
        synchronized (activePermSignatures) {
            activePermSignatures.remove(convId);
        }
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(permNotifIdForConv(convId));
    }

    private PendingIntent buildServiceActionIntent(String convId, String reqId, String optId,
                                                   boolean cancelled, boolean isQuestion, String qKey,
                                                   String choiceVal, boolean fallbackMsg, int notifId,
                                                   String actionTag, boolean mutable) {
        Intent i = new Intent(this, BridgeMonitorService.class);
        i.setAction(ACTION_RESOLVE_PERMISSION);
        i.putExtra(EXTRA_CONV_ID, convId);
        i.putExtra(EXTRA_REQUEST_ID, reqId != null ? reqId : "");
        i.putExtra(EXTRA_OPTION_ID, optId != null ? optId : "");
        i.putExtra(EXTRA_CANCELLED, cancelled);
        i.putExtra(EXTRA_IS_QUESTION, isQuestion);
        i.putExtra(EXTRA_QUESTION_KEY, qKey != null ? qKey : "");
        i.putExtra(EXTRA_CHOICE_VALUE, choiceVal != null ? choiceVal : "");
        i.putExtra(EXTRA_FALLBACK_MSG, fallbackMsg);
        i.putExtra(EXTRA_NOTIF_ID, notifId);
        int code = Math.abs((convId + "|" + reqId + "|" + actionTag).hashCode());
        int mutFlag = (mutable && Build.VERSION.SDK_INT >= 31) ? PendingIntent.FLAG_MUTABLE : PendingIntent.FLAG_IMMUTABLE;
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | mutFlag;
        return PendingIntent.getService(this, code, i, flags);
    }

    static String pickAllowOptionId(Models.PermissionRequestItem pr) {
        if (pr == null) return "allow";
        for (Models.PermissionOption o : pr.options) {
            String k = o.kind != null ? o.kind.toLowerCase(Locale.US) : "";
            String id = o.optionId != null ? o.optionId.toLowerCase(Locale.US) : "";
            if (k.startsWith("allow") && !k.contains("always")) return o.optionId;
            if ("allow".equals(id) || "allow_once".equals(id) || "accept".equals(id)) return o.optionId;
        }
        return pr.options.isEmpty() ? "allow" : pr.options.get(0).optionId;
    }

    static String pickDenyOptionId(Models.PermissionRequestItem pr) {
        if (pr == null) return "";
        for (Models.PermissionOption o : pr.options) {
            String k = o.kind != null ? o.kind.toLowerCase(Locale.US) : "";
            String id = o.optionId != null ? o.optionId.toLowerCase(Locale.US) : "";
            if (k.contains("reject") || id.contains("deny") || id.contains("reject") || id.contains("decline")) {
                return o.optionId;
            }
        }
        return "";
    }

    private static String clipLabel(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : t.substring(0, max - 1) + "\u2026";
    }

    private void addQuestionActions(Notification.Builder b, String convId, String reqId,
                                    List<Models.QuestionSpec> qs, boolean fallbackMsg, int notifId) {
        if (qs == null || qs.isEmpty()) return;
        Models.QuestionSpec q = qs.get(0);
        String qKey = (q.id != null && !q.id.isEmpty()) ? q.id : q.question;
        String promptHint = q.question != null && !q.question.isEmpty() ? clipLabel(q.question, 42) : "Type answer";
        PendingIntent replyPi = buildServiceActionIntent(
            convId, reqId, "accept", false, true, qKey, "", fallbackMsg, notifId, "reply", true);
        RemoteInput ri = new RemoteInput.Builder(EXTRA_REPLY_TEXT).setLabel(promptHint).build();
        b.addAction(new Notification.Action.Builder(
            Icon.createWithResource(this, android.R.drawable.ic_menu_send),
            qs.size() > 1 ? "Reply Q1" : "Reply",
            replyPi)
            .addRemoteInput(ri)
            .build());
        if (qs.size() == 1 && !q.isMultiSelect && !q.options.isEmpty()) {
            int limit = Math.min(2, q.options.size());
            for (int i = 0; i < limit; i++) {
                String opt = q.options.get(i);
                if (opt == null || opt.trim().isEmpty()) continue;
                PendingIntent optPi = buildServiceActionIntent(
                    convId, reqId, "accept", false, true, qKey, opt, fallbackMsg, notifId, "opt" + i, false);
                b.addAction(new Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_input_add),
                    clipLabel(opt, 18),
                    optPi).build());
            }
        }
    }

    private void fetchAndPostActionablePermAlert(final String convId, final String fallbackKind,
                                                 final String fallbackTitle, final boolean recheckOnly) {
        if (stopped || convId == null || convId.isEmpty()) return;
        actionExec.execute(() -> {
            if (stopped) return;
            boolean fetchedPayload = false;
            try {
                api.reloadFromPrefs();
                Models.TranscriptPayload payload = api.getTranscript(convId, 20);
                fetchedPayload = (payload != null);
                if (stopped) return;
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm == null) return;
                int notifId = permNotifIdForConv(convId);

                if (payload != null && payload.pendingPermissions != null && !payload.pendingPermissions.isEmpty()) {
                    Models.PermissionRequestItem pr = payload.pendingPermissions.get(0);
                    boolean isQ = "question".equalsIgnoreCase(pr.kind) || !pr.questions.isEmpty();
                    String sig = pr.requestId + "|" + pr.pendingTotal + "|" + pr.kind;
                    synchronized (activePermSignatures) {
                        if (sig.equals(activePermSignatures.get(convId))) return;
                        activePermSignatures.put(convId, sig);
                    }
                    String prefix = pr.pendingTotal > 1 ? ("(1/" + pr.pendingTotal + ") ") : "";
                    String title = prefix + (isQ ? "Question Waiting" : "Approval Needed");
                    String body = (pr.title != null && !pr.title.isEmpty() ? pr.title : fallbackTitle);
                    if (pr.description != null && !pr.description.isEmpty() && !pr.description.equals(body)) {
                        body += " — " + clipLabel(pr.description, 120);
                    }
                    Notification.Builder b = new Notification.Builder(this, CHANNEL_ALERTS)
                        .setContentTitle(title)
                        .setContentText(body)
                        .setStyle(new Notification.BigTextStyle().bigText(body))
                        .setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setAutoCancel(true)
                        .setOnlyAlertOnce(false)
                        .setContentIntent(buildOpenAppIntent(convId));

                    if (isQ) {
                        addQuestionActions(b, convId, pr.requestId, pr.questions, false, notifId);
                    } else {
                        String allowOpt = pickAllowOptionId(pr);
                        String denyOpt = pickDenyOptionId(pr);
                        PendingIntent allowPi = buildServiceActionIntent(
                            convId, pr.requestId, allowOpt, false, false, "", "", false, notifId, "allow", false);
                        PendingIntent denyPi = buildServiceActionIntent(
                            convId, pr.requestId, denyOpt, true, false, "", "", false, notifId, "deny", false);
                        b.addAction(new Notification.Action.Builder(
                            Icon.createWithResource(this, android.R.drawable.ic_input_add),
                            "Allow once", allowPi).build());
                        b.addAction(new Notification.Action.Builder(
                            Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                            "Deny", denyPi).build());
                    }
                    nm.notify(notifId, b.build());
                    return;
                }

                // Fallback for Antigravity Desktop ask_question steps surfaced in transcript items
                if (payload != null && "waiting_input".equals(payload.derivedState) && !payload.items.isEmpty()) {
                    for (int idx = payload.items.size() - 1; idx >= 0; idx--) {
                        Models.TimelineItem item = payload.items.get(idx);
                        if (!"assistant".equals(item.kind) || item.activity == null) continue;
                        for (int s = item.activity.steps.size() - 1; s >= 0; s--) {
                            Models.ToolCallItem tc = item.activity.steps.get(s);
                            if ("question".equals(tc.kind) && !tc.questions.isEmpty()) {
                                String reqId = "askq:" + item.stepIndex;
                                String sig = reqId + "|" + tc.questions.get(0).question;
                                synchronized (activePermSignatures) {
                                    if (sig.equals(activePermSignatures.get(convId))) return;
                                    activePermSignatures.put(convId, sig);
                                }
                                String qText = tc.questions.get(0).question;
                                Notification.Builder b = new Notification.Builder(this, CHANNEL_ALERTS)
                                    .setContentTitle("Question Waiting")
                                    .setContentText(qText)
                                    .setStyle(new Notification.BigTextStyle().bigText(qText))
                                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                                    .setAutoCancel(true)
                                    .setContentIntent(buildOpenAppIntent(convId));
                                addQuestionActions(b, convId, reqId, tc.questions, true, notifId);
                                nm.notify(notifId, b.build());
                                return;
                            }
                        }
                        break;
                    }
                }
            } catch (Exception e) {
                Log.w("CybrMonitor", "Permission/question lookup failed for " + convId + ": " + e.getMessage());
            }

            if (recheckOnly || fetchedPayload) return;
            // Generic fallback notification only if transcript lookup failed on initial event
            synchronized (activePermSignatures) {
                if (activePermSignatures.containsKey(convId)) return;
            }
            postAlert("question".equals(fallbackKind) ? "Question Waiting" : "Approval Needed", fallbackTitle, convId);
        });
    }

    private void handlePermissionActionIntent(final Intent intent) {
        final String convId = intent.getStringExtra(EXTRA_CONV_ID);
        final String reqId = intent.getStringExtra(EXTRA_REQUEST_ID);
        final String optId = intent.getStringExtra(EXTRA_OPTION_ID);
        final boolean cancelled = intent.getBooleanExtra(EXTRA_CANCELLED, false);
        final boolean isQuestion = intent.getBooleanExtra(EXTRA_IS_QUESTION, false);
        final String qKey = intent.getStringExtra(EXTRA_QUESTION_KEY);
        final String choiceVal = intent.getStringExtra(EXTRA_CHOICE_VALUE);
        final boolean fallbackMsg = intent.getBooleanExtra(EXTRA_FALLBACK_MSG, false);
        final int notifId = intent.getIntExtra(EXTRA_NOTIF_ID, permNotifIdForConv(convId));
        if (convId == null || convId.isEmpty()) return;

        Bundle remoteResults = RemoteInput.getResultsFromIntent(intent);
        CharSequence remoteChars = remoteResults != null ? remoteResults.getCharSequence(EXTRA_REPLY_TEXT) : null;
        final String answerVal = remoteChars != null && remoteChars.toString().trim().length() > 0
            ? remoteChars.toString().trim()
            : (choiceVal != null ? choiceVal.trim() : "");

        actionExec.execute(() -> {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            try {
                api.reloadFromPrefs();
                Map<String, List<String>> answersMap = null;
                if (isQuestion && !cancelled && !answerVal.isEmpty()) {
                    answersMap = new HashMap<>();
                    answersMap.put(qKey != null && !qKey.isEmpty() ? qKey : "answer", Collections.singletonList(answerVal));
                }
                api.resolvePermission(convId, reqId, optId, cancelled, answersMap, fallbackMsg, answerVal);
                cancelPermAlert(convId);
                // If another item was queued in multi-permission queue, surface the next card immediately
                fetchAndPostActionablePermAlert(convId, isQuestion ? "question" : "approval", "Next request waiting", true);
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : "Failed";
                if (msg.contains("409") || msg.toLowerCase(Locale.US).contains("already resolved")) {
                    cancelPermAlert(convId);
                } else if (nm != null) {
                    Notification.Builder b = new Notification.Builder(this, CHANNEL_ALERTS)
                        .setContentTitle("Action failed — tap to open")
                        .setContentText(msg)
                        .setSmallIcon(android.R.drawable.ic_dialog_alert)
                        .setAutoCancel(true)
                        .setContentIntent(buildOpenAppIntent(convId));
                    nm.notify(notifId, b.build());
                }
            }
        });
    }

    static String formatTurnOutcomeBody(int filesCount, int addedLines, int removedLines, String summary) {
        StringBuilder sb = new StringBuilder();
        if (filesCount > 0) {
            sb.append("Edited ").append(filesCount).append(filesCount == 1 ? " file" : " files");
            if (addedLines > 0 || removedLines > 0) {
                sb.append(" (+").append(addedLines).append(" / -").append(removedLines).append(")");
            }
        }
        String cleanSum = summary != null ? summary.replaceAll("\\s+", " ").trim() : "";
        if (!cleanSum.isEmpty()) {
            if (sb.length() > 0) sb.append(" \u00b7 ");
            sb.append(clipLabel(cleanSum, 150));
        }
        return sb.length() > 0 ? sb.toString() : "Conversation finished \u2014 tap to inspect results";
    }

    private void handleSseEvent(String eventType, JSONObject data) {
        if (stopped || data == null) return;
        String convId = data.optString("convId", "");
        if ("turn_completed".equals(eventType)) {
            cancelPermAlert(convId);
            String status = data.optString("status", "completed");
            boolean isStopped = "stopped".equals(status) || "interrupted".equals(status) || "failed".equals(status);
            String evTitle = data.optString("title", "").trim();
            if (evTitle.isEmpty()) {
                synchronized (lastTitles) {
                    evTitle = lastTitles.getOrDefault(convId, "");
                }
            }
            String title = evTitle.isEmpty()
                ? (isStopped ? "Agent Stopped" : "Turn Completed")
                : ((isStopped ? "Stopped: " : "Finished: ") + clipLabel(evTitle, 44));
            String body = formatTurnOutcomeBody(
                data.optInt("filesCount", 0),
                data.optInt("addedLines", 0),
                data.optInt("removedLines", 0),
                data.optString("summary", ""));
            postAlert(title, body, convId);
        } else if ("permission_request".equals(eventType)) {
            String kind = data.optString("kind", "approval");
            String pTitle = data.optString("title", "Approval Needed");
            fetchAndPostActionablePermAlert(convId, kind, pTitle, false);
        }
    }

    private void pollOnce() {
        try {
            List<Models.ConversationItem> list = api.listConversations(false);
            for (Models.ConversationItem c : list) {
                if (c.id == null || c.id.isEmpty()) continue;
                String dTitle = c.displayTitle();
                if (!dTitle.isEmpty()) {
                    synchronized (lastTitles) {
                        lastTitles.put(c.id, dTitle);
                    }
                }
                String prev = lastStates.get(c.id);
                lastStates.put(c.id, c.derivedState);
                if (!c.isWaiting()) {
                    cancelPermAlert(c.id);
                }
                if (prev != null && !prev.equals(c.derivedState)) {
                    boolean nowIdle = !c.isRunning() && !c.isWaiting() && !c.isStopped();
                    if ("running".equals(prev) && nowIdle) {
                        String sum = !c.displayPreview().isEmpty() ? c.displayPreview()
                            : (c.stepCount > 0 ? (c.stepCount + " steps completed") : "");
                        postAlert("Finished: " + dTitle, formatTurnOutcomeBody(0, 0, 0, sum), c.id);
                    } else if ("running".equals(prev) && c.isStopped()) {
                        postAlert("Stopped: " + dTitle,
                            !c.statusDetail.isEmpty() ? c.statusDetail : "Stopped before completing", c.id);
                    } else if (!"waiting_input".equals(prev) && c.isWaiting()) {
                        String fk = "waiting_question".equals(c.derivedState) ? "question" : "approval";
                        fetchAndPostActionablePermAlert(
                            c.id, fk, !c.currentFocus.isEmpty() ? c.currentFocus : dTitle, false);
                    }
                }
            }
            long now = System.currentTimeMillis();
            if (now - lastQuotaResetCheckMs > 180_000L) {
                lastQuotaResetCheckMs = now;
                if (now % 3_600_000L < 200_000L) alertedLowQuotaWindows.clear();
                List<ProviderLimits.Account> accounts = api.getProviderLimits();
                for (ProviderLimits.Account acc : accounts) {
                    for (ProviderLimits.Window w : acc.windows) {
                        if (w.remaining != null && w.remaining <= 15.0) {
                            String key = acc.id + ":" + w.label;
                            if (alertedLowQuotaWindows.add(key)) {
                                postAlert("Low Quota Warning",
                                    acc.id + " · " + w.label + " only " + Math.round(w.remaining) + "% remaining", "");
                            }
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.w("CybrMonitor", "Low-quota poll check failed: " + e.getMessage());
        }
    }
}
