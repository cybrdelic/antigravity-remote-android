package com.cybrdelic.antigravity;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.IBinder;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Opt-in foreground background monitor that listens to the bridge SSE event stream (with fallback polling)
 * and posts native Android notifications for completed turns, pending approvals/questions, and low quota alerts.
 */
public final class BridgeMonitorService extends Service {
    static final String PREF_MONITOR_ENABLED = "backgroundMonitorEnabled";
    static final String EXTRA_OPEN_CONV_ID = "open_conv_id";
    private static final String CHANNEL_SERVICE = "cybr_monitor_service";
    private static final String CHANNEL_ALERTS = "cybr_agent_alerts";
    private static final int FOREGROUND_ID = 44201;

    private final AtomicInteger notifySeq = new AtomicInteger(44210);
    private volatile boolean stopped = false;
    private ApiClient api;
    private volatile ApiClient.SseSubscription activeSse;
    private Thread workerThread;
    private final Map<String, String> lastStates = new HashMap<>();
    private final Set<String> alertedLowQuotaWindows = new HashSet<>();
    private long lastQuotaResetCheckMs = 0L;

    static void syncServiceState(Context ctx, boolean enabled) {
        if (ctx == null) return;
        SharedPreferences p = ctx.getSharedPreferences("antigravity-native", MODE_PRIVATE);
        p.edit().putBoolean(PREF_MONITOR_ENABLED, enabled).apply();
        Intent i = new Intent(ctx, BridgeMonitorService.class);
        try {
            if (enabled) {
                if (Build.VERSION.SDK_INT >= 26) {
                    ctx.startForegroundService(i);
                } else {
                    ctx.startService(i);
                }
            } else {
                ctx.stopService(i);
            }
        } catch (Exception ignored) {}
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
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void ensureChannels() {
        if (Build.VERSION.SDK_INT < 26) return;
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
        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
            ? new Notification.Builder(this, CHANNEL_ALERTS)
            : new Notification.Builder(this);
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
                    long lastPollMs = 0L;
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
                } catch (Exception ignored) {}
                if (!stopped) {
                    try { Thread.sleep(6000L); } catch (InterruptedException ie) { break; }
                }
            }
        }, "cybr-bg-monitor");
        workerThread.setDaemon(true);
        workerThread.start();
    }

    private void handleSseEvent(String eventType, JSONObject data) {
        if (stopped || data == null) return;
        String convId = data.optString("convId", "");
        if ("turn_completed".equals(eventType)) {
            String status = data.optString("status", "completed");
            String title = "stopped".equals(status) ? "Agent Stopped" : "Turn Completed";
            postAlert(title, "Conversation finished — tap to inspect results", convId);
        } else if ("permission_request".equals(eventType)) {
            String kind = data.optString("kind", "approval");
            String pTitle = data.optString("title", "Approval Needed");
            postAlert("question".equals(kind) ? "Question Waiting" : "Approval Needed", pTitle, convId);
        }
    }

    private void pollOnce() {
        try {
            List<Models.ConversationItem> list = api.listConversations(false);
            for (Models.ConversationItem c : list) {
                if (c.id == null || c.id.isEmpty()) continue;
                String prev = lastStates.get(c.id);
                lastStates.put(c.id, c.derivedState);
                if (prev != null && !prev.equals(c.derivedState)) {
                    boolean nowIdle = !c.isRunning() && !c.isWaiting() && !c.isStopped();
                    if ("running".equals(prev) && nowIdle) {
                        postAlert("Finished: " + c.displayTitle(),
                            c.displayPreview().isEmpty() ? "Agent finished running." : c.displayPreview(), c.id);
                    } else if (!"waiting_input".equals(prev) && c.isWaiting()) {
                        postAlert("Needs Input: " + c.displayTitle(),
                            !c.currentFocus.isEmpty() ? c.currentFocus : "Tap to answer or approve", c.id);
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
        } catch (Exception ignored) {}
    }
}
