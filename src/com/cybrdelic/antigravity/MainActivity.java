package com.cybrdelic.antigravity;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.RenderEffect;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognizerIntent;
import android.text.TextUtils;
import android.util.Log;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class MainActivity extends Activity implements SheetsController.Host {
    private static final int REQ_VOICE = 4091;
    private static final int REQ_ATTACH_FILE = 4092;
    private static final int MAX_UPLOAD_BYTES = 48 * 1024 * 1024;

    private Theme theme;
    private SharedPreferences prefs;
    private ApiClient api;
    private Haptics haptics;
    private SheetsController sheets;
    private MediaViewer mediaViewer;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService netExec = Executors.newCachedThreadPool();
    private final ExecutorService transcriptExec = Executors.newFixedThreadPool(2);
    private final ExecutorService prewarmExec = Executors.newSingleThreadExecutor();
    private final Set<String> prewarmedConvKeys = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean destroyed;
    private volatile boolean resumed;
    private volatile boolean hasCompletedAnyFetch;

    // Preferences
    private boolean keepAwake = true;
    private boolean showThinking = true;
    private boolean showTools = true;
    private boolean notifyOnComplete = true;
    private boolean groupByProject = false;
    private boolean homeSortByRecent = false;
    private String selectedProvider = "gemini"; // gemini | codex | claude
    private String selectedModelId = "orchestrator";
    private String selectedModelLabel = "Orchestrator";
    private String selectedEffort = "";
    private String selectedApprovalMode = "ask";
    private String selectedProject = "outside-of-project";
    private String selectedWorkspace = "";
    private String composerTarget = "reply"; // reply (default inside open chat), new, followup
    private String chatEngine = "desktop"; // desktop | acp
    private String glassMode = "full"; // full | subtle
    private long usageBudgetTokens = 20_000_000L;

    // Workspace state
    private final List<Models.ConversationItem> conversations = new ArrayList<>();
    private final List<Models.ConversationItem> archivedConversations = new ArrayList<>();
    private final List<Models.ConversationItem> remoteSearchResults = new ArrayList<>();
    private String remoteSearchQuery = "";
    private final Set<String> collapsedProjects = new LinkedHashSet<>();
    private String listFilter = "all"; // all, attention, gemini, codex, claude, running, stopped, pinned, starred, archived
    private String searchQuery = "";
    private boolean searchVisible = false;
    private boolean loadingList = false;
    private String listError = "";
    private Models.UsageSummary cachedUsage = null;
    private final Set<String> prevRunningIds = new LinkedHashSet<>();
    private final Set<String> unreadFinishedIds = new LinkedHashSet<>();
    private boolean homeSelectMode = false;
    private final Set<String> selectedHomeIds = new LinkedHashSet<>();
    private LinearLayout homeSelectBar;
    private TextView homeSelectCountTv;
    private final List<Models.SlashCommand> cachedConvCommands = new ArrayList<>();
    private String cachedCommandsConvId = "";
    private volatile ApiClient.SseSubscription activeSse;
    private final List<String[]> pendingOfflineDrafts = new ArrayList<>();
    private boolean replayingOffline = false;
    private LinearLayout offlineReplayBanner;
    private TextView offlineReplayTv;
    private boolean turnSelectMode = false;
    private final Set<Integer> selectedTurnIndices = new LinkedHashSet<>();
    private LinearLayout turnSelectBar;
    private TextView turnSelectCountTv;
    private int promptJumpCursor = -1;
    private long lastLiveTimerTickMs = 0L;

    // Chat state
    private boolean inChatScreen = false;
    private String openConvId = null;
    private long openConvGen = 0L;
    private Models.TranscriptPayload activeTranscript = null;
    private String lastRenderedSig = "";
    private String lastHomeListSig = "";
    private String lastFilterStripSig = "";
    private String lastHeaderSig = "";
    private String lastChecklistSig = "";
    private String lastQuestionSig = "";
    private View cachedQuestionView = null;
    private final Set<String> answeredQuestionSigs = new HashSet<>();
    private final Map<String, String> lastQuestionAnswerByConvId = new HashMap<>();
    private String lastPermSig = "";
    private View cachedPermView = null;
    private View stoppedBannerView = null;
    private View takeoverBannerView = null;
    private View loadEarlierView = null;
    private final List<Models.TimelineItem> olderPrefixItems = new ArrayList<>();
    private String olderNextCursor = "";
    private boolean loadingOlderTurns = false;
    private final List<String> renderedTurnSigs = new ArrayList<>();
    private final List<View> renderedTurnViews = new ArrayList<>();
    private int oldestUnmountedIdx = -1;
    private long chunkScheduledGen = -1L;
    private final Map<String, HomeRowHolder> homeRowHolders = new HashMap<>();
    private final List<String> renderedHomeIds = new ArrayList<>();
    private boolean lastHomeGrouped = false;
    private boolean checklistExpanded = false;
    private final Set<Integer> expandedActivitySteps = new LinkedHashSet<>();
    private final Set<String> expandedExploreGroups = new LinkedHashSet<>();
    private final Map<String, String> draftTexts = new LinkedHashMap<>();
    private final List<Models.AttachmentDraft> draftAttachments = new ArrayList<>();
    private final Map<String, Bitmap> attachThumbs = new HashMap<>();
    private final AtomicBoolean listFetchInFlight = new AtomicBoolean(false);
    private volatile boolean listFetchQueued = false;
    private final AtomicBoolean transcriptFetchInFlight = new AtomicBoolean(false);
    private volatile String transcriptFetchQueuedId = null;
    private volatile boolean transcriptScrollQueued = false;
    private volatile boolean sseConnected = false;
    private long createdAtMs = 0L;
    private boolean startupMetaLoaded = false;
    private ConnectivityManager.NetworkCallback connectivityCallback;
    private final Runnable networkRecoveryDebounce = this::onNetworkRecoveryTriggered;
    private String pendingUploadConvId = null;
    private String pendingUploadWorkspace = "";
    private Runnable pendingUploadCallback = null;
    private Runnable pendingAutoSend = null;
    private final Map<String, Models.ConversationItem> recentLocalConvs = new LinkedHashMap<>();
    private final Map<String, Long> recentLocalConvExpiry = new HashMap<>();
    private String optimisticTurnConvId = "";
    private int optimisticTurnMinItems = 0;
    private long optimisticTurnUntilMs = 0L;
    private List<Models.FileEntry> cachedWorkspaceFiles = new ArrayList<>();
    private String cachedFilesConvId = "";
    private long lastFilesFetchMs = 0L;

    // Insets
    private int insetTop, insetBottom, insetLeft, insetRight, imeBottom;
    private boolean imeVisible;

    // Root & Home views
    private FrameLayout rootFrame;

    private void buildPendingIntentCheck(Intent intent) {
        if (intent == null) return;
        String targetConv = intent.getStringExtra(BridgeMonitorService.EXTRA_OPEN_CONV_ID);
        if (targetConv == null || targetConv.isEmpty()) return;
        intent.removeExtra(BridgeMonitorService.EXTRA_OPEN_CONV_ID);
        netExec.execute(() -> {
            try {
                List<Models.ConversationItem> list = api.listConversations(false);
                Models.ConversationItem found = null;
                for (Models.ConversationItem c : list) {
                    if (targetConv.equals(c.id)) { found = c; break; }
                }
                if (found == null) {
                    found = new Models.ConversationItem();
                    found.id = targetConv;
                    found.title = targetConv;
                }
                final Models.ConversationItem openMe = found;
                main.post(() -> {
                    if (!destroyed) openConversation(openMe);
                });
            } catch (Exception e) {
                Log.w("CybrRemote", "Pending intent openConversation lookup failed for " + targetConv + ": " + e.getMessage());
            }
        });
    }
    private GiBackdropView giBackdrop;
    private FrameLayout contentStage;
    private float lastBlurPx = -1f;
    private final float[] edgeSwipeState = new float[4];
    private final VelocityTracker[] edgeVt = new VelocityTracker[1];
    private final float[] chatBodySwipeState = new float[3];
    private FrameLayout homeScreen;
    private ScrollView homeScroll;
    private LiveBlurBackdropView homeTopBlur;
    private LiveBlurBackdropView homeBottomBlur;
    private LiquidGlassLensView homeQuickLens;
    private LiquidGlassLensView homeRefreshLens;
    private LinearLayout homeTopChrome;
    private LinearLayout homeBottomChrome;
    private FrameLayout homeRefreshOrb;
    private View homeConnDot;
    private TextView homeConnLabel;
    private LinearLayout searchBarContainer;
    private EditText searchInput;
    private View searchClearBtn;
    private LinearLayout filterRow;
    private View filterIndicator;
    private final Map<String, TextView> filterTabViews = new LinkedHashMap<>();
    private ImageView groupToggleIcon;
    private LinearLayout homeListCol;
    private LinearLayout homeQuickMetaRow;
    private ImageView homeModelChipIcon;
    private TextView homeModelChipLabel;
    private TextView homeModeChipTv;
    private TextView homeWorkspaceLabel;
    private HorizontalScrollView homeAttachStripScroll;
    private LinearLayout homeAttachStripCol;
    private EditText homeInput;
    private FrameLayout homeSendBtn;
    private ImageView homeSendIcon;

    // Chat views
    private FrameLayout chatScreen;
    private LiveBlurBackdropView chatTopBlur;
    private LiveBlurBackdropView chatBottomBlur;
    private LiquidGlassLensView chatComposerLens;
    private LiquidGlassLensView chatScrollOrbLens;
    private LinearLayout chatTopChrome;
    private LinearLayout chatBottomChrome;
    private LinearLayout chatHeaderRow;
    private View chatStatusDot;
    private TextView chatTitleTv;
    private TextView chatSubtitleTv;
    private FrameLayout chatFindBtn;
    private LinearLayout chatFindBar;
    private EditText chatFindInput;
    private TextView chatFindCountTv;
    private final List<Integer> chatFindMatchIndices = new ArrayList<>();
    private int chatFindCursor = 0;
    private String chatFindQuery = "";
    private FrameLayout chatStopBtn;
    private FrameLayout chatMoreBtn;
    private FrameLayout chatOverviewBtn;
    private View chatOverviewDot;
    private FrameLayout chatCtxBarHost;
    private UiWidgets.HeaderProgressLine chatHeaderProgressLine;
    private View liveWorkingStreamRow;
    private ScrollView chatScroll;
    private LinearLayout chatStreamCol;
    private FrameLayout scrollDownBtn;
    private LinearLayout checklistHost;
    private LinearLayout liveStatusBanner;
    private View liveStatusDot;
    private TextView liveStatusTextTv;
    private TextView liveStatusSubTv;
    private TextView liveStatusStopBtn;
    private LinearLayout queueDockCol;
    private String lastQueueDockSig = "";
    private boolean wasOpenConvRunning = false;
    private long lastManualModelChangeAtMs = 0L;
    private String lastManualModelConvId = "";
    private String manualModelConvId = "";
    private LinearLayout autocompleteBox;
    private LinearLayout projectBarRow;
    private TextView projectBarLabel;
    private HorizontalScrollView attachStripScroll;
    private LinearLayout attachStripCol;
    private LinearLayout composerCard;
    private LinearLayout composerToolbar;
    private EditText chatInput;
    private TextView composerTargetChip;
    private TextView composerModelLabel;
    private TextView composerModeChipTv;
    private FrameLayout composerSendBtn;
    private ImageView composerSendIcon;
    private boolean sendingPrompt = false;
    private boolean stoppingTurn = false;
    private int screenTransGen = 0;
    private boolean lastHomeSendActive = false;
    private boolean lastComposerSendActive = false;

    private ValueAnimator pulseAnim;

    private final Runnable remoteSearchRunnable = new Runnable() {
        @Override
        public void run() {
            final String q = searchQuery.trim();
            if (q.length() < 2) {
                remoteSearchResults.clear();
                remoteSearchQuery = "";
                return;
            }
            netExec.execute(() -> {
                try {
                    final List<Models.ConversationItem> hits = api.searchConversations(q);
                    main.post(() -> {
                        if (destroyed || !q.equals(searchQuery.trim())) return;
                        remoteSearchQuery = q;
                        remoteSearchResults.clear();
                        remoteSearchResults.addAll(hits);
                        renderHomeList();
                    });
                } catch (Exception e) {
                    Log.w("CybrRemote", "Remote conversation search failed for query \"" + q + "\": " + e.getMessage());
                }
            });
        }
    };

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (destroyed || !resumed) return;
            if (inChatScreen && openConvId != null) {
                fetchTranscript(openConvId, false);
                if (activeTranscript != null && activeTranscript.conversation != null) {
                    refreshLiveStatusUi(activeTranscript.conversation, activeTranscript);
                }
                boolean running = wasOpenConvRunning || (activeTranscript != null
                    && (activeTranscript.isWorking || "running".equals(activeTranscript.derivedState)
                    || (activeTranscript.conversation != null && activeTranscript.conversation.isRunning())));
                long delay = sseConnected ? (running ? 8000L : 15000L) : (running ? 1400L : 4200L);
                main.postDelayed(this, delay);
            } else {
                fetchConversations(false);
                boolean active = anyHomeConversationActive();
                long delay = sseConnected ? (active ? 9000L : 16000L) : (active ? 1800L : 3500L);
                main.postDelayed(this, delay);
            }
        }
    };

    private boolean anyHomeConversationActive() {
        for (Models.ConversationItem c : conversations) {
            if (!c.archived && (c.isRunning() || c.isStopping() || c.isWaiting())) {
                return true;
            }
        }
        return false;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("antigravity-native", MODE_PRIVATE);
        api = new ApiClient(this);
        haptics = new Haptics(this);

        String themeId = prefs.getString("themeId", "");
        if (themeId.isEmpty()) {
            themeId = prefs.getBoolean("lightMode", false) ? "light" : "obsidian";
        }
        String accentId = prefs.getString("accentId", "auto");
        keepAwake = prefs.getBoolean("keepAwake", true);
        showThinking = prefs.getBoolean("showThinking", true);
        showTools = prefs.getBoolean("showToolCalls", true);
        notifyOnComplete = prefs.getBoolean("notifyOnComplete", true);
        groupByProject = prefs.getBoolean("groupByProject", false);
        homeSortByRecent = prefs.getBoolean("homeSortByRecent", false);
        selectedProvider = Models.normalizeProviderKey(prefs.getString("selectedProvider", "gemini"));
        String prefMdl = prefs.getString("preferredModel_" + selectedProvider, "");
        selectedModelId = !prefMdl.isEmpty() ? prefMdl : prefs.getString("modelId", Models.defaultModelIdForProvider(selectedProvider));
        if (selectedModelId.contains("-tiered-") || !Models.isModelCompatibleWithProvider(selectedModelId, selectedProvider)) {
            selectedModelId = Models.defaultModelIdForProvider(selectedProvider);
        }
        selectedModelLabel = formatCatalogOrHumanLabel(selectedProvider, selectedModelId);
        selectedEffort = prefs.getString("preferredEffort_" + selectedProvider, prefs.getString("selectedEffort", ""));
        selectedApprovalMode = Models.normalizeApprovalMode(
            prefs.getString("preferredApprovalMode_" + selectedProvider, prefs.getString("selectedApprovalMode", "ask")));
        selectedWorkspace = prefs.getString("selectedWorkspace", "");
        if (!prefs.getBoolean("composerTargetV31Migrated", false)) {
            composerTarget = "reply";
            prefs.edit()
                .putString("composerTarget", "reply")
                .putBoolean("composerTargetV31Migrated", true)
                .apply();
        } else {
            composerTarget = prefs.getString("composerTarget", "reply");
        }
        chatEngine = prefs.getString("chatEngine", "desktop");
        glassMode = prefs.getString("glassMode", "full");
        usageBudgetTokens = prefs.getLong("usageBudgetTokens", 20_000_000L);
        String savedFilter = prefs.getString("listFilter", "all");
        if (savedFilter != null && !savedFilter.isEmpty()) listFilter = savedFilter;

        createdAtMs = android.os.SystemClock.elapsedRealtime();
        theme = new Theme(themeId, accentId);
        applyKeepAwakeFlag();
        buildUi();
        setupEdgeToEdge();
        preloadDiskConversations();
        fetchConversations(true);
        buildPendingIntentCheck(getIntent());
        registerConnectivityMonitor();
        if (BridgeMonitorService.isEnabled(this)) {
            BridgeMonitorService.syncServiceState(this, true);
        }
    }

    private void registerConnectivityMonitor() {
        try {
            ConnectivityManager cm = getSystemService(ConnectivityManager.class);
            if (cm == null) return;
            connectivityCallback = new ConnectivityManager.NetworkCallback() {
                @Override
                public void onAvailable(Network network) {
                    scheduleConnectivityRecovery();
                }

                @Override
                public void onLost(Network network) {
                    scheduleConnectivityRecovery();
                }

                @Override
                public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                    if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                        api.onConnectivityChanged();
                    }
                }
            };
            cm.registerDefaultNetworkCallback(connectivityCallback);
        } catch (Throwable ignored) {}
    }

    private void scheduleConnectivityRecovery() {
        main.removeCallbacks(networkRecoveryDebounce);
        main.postDelayed(networkRecoveryDebounce, 350L);
    }

    private void onNetworkRecoveryTriggered() {
        if (destroyed) return;
        api.onConnectivityChanged();
        if (!resumed) return;
        stopSseStream();
        startSseStream();
        main.removeCallbacks(pollRunnable);
        fetchConversations(false);
        if (inChatScreen && openConvId != null) {
            fetchTranscript(openConvId, false);
        }
        main.postDelayed(pollRunnable, 2200L);
    }

    private void reconnectBridgeNow(final boolean showToast) {
        if (destroyed) return;
        api.onConnectivityChanged();
        if (homeConnDot != null && homeConnLabel != null) {
            homeConnDot.setBackground(Theme.circle(theme.AMBER, Color.TRANSPARENT, 0));
            homeConnLabel.setText("Reconnecting\u2026");
            homeConnLabel.setTextColor(theme.FAINT);
        }
        netExec.execute(() -> {
            final Models.HealthInfo info = api.checkHealth();
            main.post(() -> {
                if (destroyed) return;
                if (info.ok) {
                    listError = "";
                    stopSseStream();
                    startSseStream();
                    fetchConversations(false);
                    if (inChatScreen && openConvId != null) {
                        fetchTranscript(openConvId, false);
                    }
                    if (showToast) {
                        haptics.connected(rootFrame);
                        toast("Connected via " + info.endpointLabel + " (" + info.latencyMs + "ms)");
                    }
                } else {
                    if (showToast) {
                        toast("Bridge unreachable: " + info.error);
                    }
                }
                updateHomeConnState();
                renderHomeList();
            });
        });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        buildPendingIntentCheck(intent);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 4421) {
            boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                BridgeMonitorService.syncServiceState(this, true);
                toast("Background monitor enabled");
            } else {
                BridgeMonitorService.syncServiceState(this, false);
                toast("Notification permission denied");
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        api.onConnectivityChanged();
        if (giBackdrop != null) giBackdrop.setPaused(false);
        boolean coldBooting = !hasCompletedAnyFetch
            && (android.os.SystemClock.elapsedRealtime() - createdAtMs) < 1200L;
        if (!coldBooting) {
            startSseStream();
        }
        main.removeCallbacks(pollRunnable);
        if (!coldBooting) {
            if ("Offline".equals(api.getActiveLabel()) || !listError.isEmpty()) {
                reconnectBridgeNow(false);
            } else {
                fetchConversations(false);
                if (inChatScreen && openConvId != null) {
                    fetchTranscript(openConvId, false);
                }
            }
        }
        main.postDelayed(pollRunnable, sseConnected ? 8000L : 2200L);
    }

    @Override
    protected void onPause() {
        super.onPause();
        resumed = false;
        if (mediaViewer != null) mediaViewer.onHostPause();
        if (giBackdrop != null) giBackdrop.setPaused(true);
        stopSseStream();
        saveCurrentDraft();
        main.removeCallbacks(pollRunnable);
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (api != null) api.clearBitmapCache();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        if (connectivityCallback != null) {
            try {
                ConnectivityManager cm = getSystemService(ConnectivityManager.class);
                if (cm != null) cm.unregisterNetworkCallback(connectivityCallback);
            } catch (Throwable ignored) {}
            connectivityCallback = null;
        }
        stopSseStream();
        main.removeCallbacksAndMessages(null);
        if (mediaViewer != null) mediaViewer.release();
        if (pulseAnim != null) pulseAnim.cancel();
        netExec.shutdownNow();
        transcriptExec.shutdownNow();
        prewarmExec.shutdownNow();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK && data != null) {
            ArrayList<String> res = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (res != null && !res.isEmpty()) {
                String spoken = res.get(0).trim();
                EditText activeEt = (inChatScreen && chatInput != null) ? chatInput : homeInput;
                if (activeEt != null) {
                    String cur = activeEt.getText().toString();
                    String next = cur.isEmpty() ? spoken : (cur + " " + spoken);
                    activeEt.setText(next);
                    activeEt.setSelection(next.length());
                }
            }
        } else if (requestCode == REQ_ATTACH_FILE) {
            final String targetConv = pendingUploadConvId;
            final String targetWs = pendingUploadWorkspace;
            final Runnable doneCb = pendingUploadCallback;
            pendingUploadConvId = null;
            pendingUploadWorkspace = "";
            pendingUploadCallback = null;
            if (resultCode != RESULT_OK || data == null) return;
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null && clip.getItemCount() > 0) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (uris.isEmpty()) return;
            final boolean intoComposer = (doneCb == null);
            final java.util.concurrent.atomic.AtomicInteger remaining = new java.util.concurrent.atomic.AtomicInteger(uris.size());
            for (Uri u : uris) {
                handlePickedAttachmentUri(u, targetConv, targetWs, intoComposer, () -> {
                    if (doneCb != null && remaining.decrementAndGet() <= 0) {
                        doneCb.run();
                    }
                });
            }
        }
    }

    private void applyKeepAwakeFlag() {
        Window w = getWindow();
        if (w == null) return;
        if (keepAwake) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    private void setupEdgeToEdge() {
        Window w = getWindow();
        if (w == null) return;
        w.setBackgroundDrawable(new ColorDrawable(theme.BG));
        applySystemBarsCompat(w);
    }

    @SuppressWarnings("deprecation")
    private void extractLegacyWindowInsets(WindowInsets insets) {
        insetLeft = insets.getSystemWindowInsetLeft();
        insetTop = insets.getSystemWindowInsetTop();
        insetRight = insets.getSystemWindowInsetRight();
        insetBottom = insets.getSystemWindowInsetBottom();
        imeBottom = 0;
    }

    @SuppressWarnings("deprecation")
    private void applySystemBarsCompat(Window w) {
        if (Build.VERSION.SDK_INT >= 30) {
            if (Build.VERSION.SDK_INT < 35) {
                w.setDecorFitsSystemWindows(false);
                w.setStatusBarColor(Color.TRANSPARENT);
                w.setNavigationBarColor(Color.TRANSPARENT);
            }
            WindowInsetsController ic = w.getInsetsController();
            if (ic != null) {
                int flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                    | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                ic.setSystemBarsAppearance(theme.lightMode ? flags : 0, flags);
            }
        } else {
            w.setStatusBarColor(theme.BG);
            w.setNavigationBarColor(theme.BG);
        }
    }

    // -------------------------------------------------------------- BUILD UI ----

    private void buildUi() {
        rootFrame = new FrameLayout(this) {
            @Override
            public boolean dispatchTouchEvent(MotionEvent ev) {
                int act = ev.getActionMasked();
                if (giBackdrop != null) {
                    if (act == MotionEvent.ACTION_DOWN || act == MotionEvent.ACTION_MOVE) {
                        giBackdrop.setTouchPoint(ev.getX(), ev.getY(), true);
                    } else if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        giBackdrop.setTouchPoint(ev.getX(), ev.getY(), false);
                    }
                }
                boolean overlayOpen = (mediaViewer != null && mediaViewer.isVisible())
                    || (sheets != null && sheets.isAnyOpen());
                if (chatBodySwipeState[2] > 1.5f || (!overlayOpen && inChatScreen)) {
                    boolean prevEdgeDrag = edgeSwipeState[2] > 0.5f;
                    if (inChatScreen && GestureHelper.handleEdgeSwipeBackTouch(
                            ev, chatScreen, homeScreen, edgeSwipeState, edgeVt, haptics,
                            () -> { if (inChatScreen) closeChatToHome(); })) {
                        if (!prevEdgeDrag && edgeSwipeState[2] > 0.5f) {
                            MotionEvent cancel = MotionEvent.obtain(ev);
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            super.dispatchTouchEvent(cancel);
                            cancel.recycle();
                        }
                        return true;
                    }
                    boolean prevBodyConsumed = chatBodySwipeState[2] > 1.5f;
                    if (edgeSwipeState[3] < 0.5f && sheets != null && GestureHelper.handleChatBodySwipe(
                            ev, chatScreen, chatBodySwipeState, haptics,
                            () -> {
                                hideKeyboard(chatInput);
                                closeChatToHome();
                            },
                            () -> {
                                hideKeyboard(chatInput);
                                if (activeTranscript != null) sheets.showOverviewPanel(activeTranscript);
                                else onOpenUsageSheet();
                            })) {
                        if (!prevBodyConsumed && chatBodySwipeState[2] > 1.5f) {
                            MotionEvent cancel = MotionEvent.obtain(ev);
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            super.dispatchTouchEvent(cancel);
                            cancel.recycle();
                        }
                        return true;
                    }
                }
                return super.dispatchTouchEvent(ev);
            }
        };
        rootFrame.setBackgroundColor(theme.BG);

        giBackdrop = new GiBackdropView(this);
        giBackdrop.applyTheme(theme);
        giBackdrop.setIntensity("subtle".equals(glassMode) ? 0.45f : 1.0f);
        giBackdrop.setPaused(!resumed);
        rootFrame.addView(giBackdrop, matchFrame());

        contentStage = new FrameLayout(this);
        contentStage.setBackgroundColor(Color.TRANSPARENT);
        lastBlurPx = -1f;
        onBackdropBlurProgress(0f);

        homeScreen = buildHomeScreen();
        chatScreen = buildChatScreen();

        homeScreen.setVisibility(inChatScreen ? View.GONE : View.VISIBLE);
        chatScreen.setVisibility(inChatScreen ? View.VISIBLE : View.GONE);

        contentStage.addView(homeScreen, matchFrame());
        contentStage.addView(chatScreen, matchFrame());
        rootFrame.addView(contentStage, matchFrame());

        screenTransGen++;
        lastHomeSendActive = false;
        lastComposerSendActive = false;

        sheets = new SheetsController(this, this, rootFrame);
        mediaViewer = new MediaViewer(this, rootFrame, api, haptics, main, netExec, insetTop, insetBottom);

        rootFrame.setOnApplyWindowInsetsListener((v, insets) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                insetLeft = bars.left;
                insetTop = bars.top;
                insetRight = bars.right;
                insetBottom = bars.bottom;
                imeBottom = ime.bottom;
            } else {
                extractLegacyWindowInsets(insets);
            }
            imeVisible = imeBottom > dp(80);
            applyInsets();
            return insets;
        });

        setContentView(rootFrame);
        startPulseAnimation();
        lastHomeListSig = "";
        lastFilterStripSig = "";
        lastHeaderSig = "";
        renderedTurnSigs.clear();
        renderedTurnViews.clear();
        homeRowHolders.clear();
        renderedHomeIds.clear();
        lastHomeGrouped = false;
        cachedQuestionView = null;
        lastPermSig = "";
        cachedPermView = null;
        stoppedBannerView = null;
        updateHomeConnState();
        updateFilterStrip();
        renderHomeList();
        renderAttachmentStrip();
        applyInsets();

        if (inChatScreen) {
            if (openConvId != null && activeTranscript != null) {
                lastRenderedSig = "";
                lastChecklistSig = "";
                lastQuestionSig = "";
                renderTranscriptUI(activeTranscript, false);
            } else {
                renderEmptyChatCanvas();
            }
        }
    }

    private void applyInsets() {
        int bot = imeVisible ? imeBottom : insetBottom;
        if (homeScreen != null) {
            homeScreen.setPadding(insetLeft, 0, insetRight, 0);
        }
        if (homeTopChrome != null) {
            homeTopChrome.setPadding(0, insetTop, 0, dp(2));
        }
        if (homeBottomChrome != null) {
            homeBottomChrome.setPadding(0, dp(6), 0, bot + dp(8));
        }
        if (homeRefreshOrb != null && homeRefreshOrb.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) homeRefreshOrb.getLayoutParams();
            int targetTop = (homeTopChrome != null && homeTopChrome.getHeight() > 0)
                ? homeTopChrome.getHeight() - dp(12)
                : insetTop + dp(78);
            if (lp.topMargin != targetTop) {
                lp.topMargin = targetTop;
                homeRefreshOrb.setLayoutParams(lp);
            }
        }
        if (chatScreen != null) {
            chatScreen.setPadding(insetLeft, 0, insetRight, 0);
        }
        if (chatTopChrome != null) {
            chatTopChrome.setPadding(0, insetTop, 0, 0);
        }
        if (chatBottomChrome != null) {
            chatBottomChrome.setPadding(0, dp(6), 0, bot + dp(8));
        }
        syncHomeScrollPadding();
        syncChatScrollPadding();
        if (mediaViewer != null) {
            mediaViewer.updateInsets(insetTop, insetBottom);
        }
    }

    private void syncBlurHeight(final LiveBlurBackdropView blurView, final int targetH) {
        if (blurView == null || targetH <= 0) return;
        ViewGroup.LayoutParams lp = blurView.getLayoutParams();
        if (lp != null && lp.height != targetH) {
            lp.height = targetH;
            blurView.post(() -> {
                if (blurView.getParent() != null) {
                    blurView.setLayoutParams(lp);
                    blurView.requestRefresh();
                }
            });
        } else {
            blurView.requestRefresh();
        }
    }

    private void syncHomeScrollPadding() {
        if (homeScroll == null) return;
        int topH = (homeTopChrome != null && homeTopChrome.getHeight() > 0)
            ? homeTopChrome.getHeight() : (insetTop + dp(96));
        int botH = (homeBottomChrome != null && homeBottomChrome.getHeight() > 0)
            ? homeBottomChrome.getHeight() : ((imeVisible ? imeBottom : insetBottom) + dp(86));
        homeScroll.setPadding(0, topH + dp(6), 0, botH + dp(10));
        syncBlurHeight(homeTopBlur, topH + dp(24));
        syncBlurHeight(homeBottomBlur, botH + dp(16));
        if (homeQuickLens != null) homeQuickLens.requestRefresh();
    }

    private void syncChatScrollPadding() {
        if (chatScroll == null) return;
        int topH = (chatTopChrome != null && chatTopChrome.getHeight() > 0)
            ? chatTopChrome.getHeight() : (insetTop + dp(68));
        int botH = (chatBottomChrome != null && chatBottomChrome.getHeight() > 0)
            ? chatBottomChrome.getHeight() : ((imeVisible ? imeBottom : insetBottom) + dp(112));
        chatScroll.setPadding(0, topH + dp(10), 0, botH + dp(14));
        syncBlurHeight(chatTopBlur, topH + dp(28));
        syncBlurHeight(chatBottomBlur, botH + dp(16));
        if (chatComposerLens != null) chatComposerLens.requestRefresh();
        if (chatScrollOrbLens != null) chatScrollOrbLens.requestRefresh();
        if (scrollDownBtn != null && scrollDownBtn.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) scrollDownBtn.getLayoutParams();
            int targetBot = botH + dp(8);
            if (lp.bottomMargin != targetBot) {
                lp.bottomMargin = targetBot;
                scrollDownBtn.setLayoutParams(lp);
            }
        }
    }

    private void attachHeaderDoubleTap(View header, final ScrollView targetScroll) {
        if (header == null || targetScroll == null) return;
        final GestureDetector gd = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDoubleTap(MotionEvent e) {
                haptics.tick(header);
                targetScroll.smoothScrollTo(0, 0);
                return true;
            }
        });
        header.setOnTouchListener((v, ev) -> {
            gd.onTouchEvent(ev);
            return false;
        });
    }

    private void attachComposerSwipeDownHide(View composerCardView, final EditText input) {
        if (composerCardView == null || input == null) return;
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        final float[] down = new float[3];
        composerCardView.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = ev.getRawX();
                    down[1] = ev.getRawY();
                    down[2] = 0f;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    float dy = ev.getRawY() - down[1];
                    float dx = ev.getRawX() - down[0];
                    if (down[2] < 0.5f && dy > slop * 2.2f && dy > Math.abs(dx) * 1.5f) {
                        down[2] = 1f;
                        hideKeyboard(input);
                        haptics.tick(v);
                    }
                    return false;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    down[2] = 0f;
                    return false;
            }
            return false;
        });
    }

    // ----------------------------------------------------------- HOME SCREEN ----

    private FrameLayout buildHomeScreen() {
        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(Color.TRANSPARENT);
        screen.setClipChildren(false);

        // Layer 1: Full-bleed scroll-under Conversations List
        homeScroll = new ScrollView(this);
        homeScroll.setClipToPadding(false);
        homeScroll.setVerticalScrollBarEnabled(false);
        homeScroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        homeScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (giBackdrop != null && !inChatScreen) {
                giBackdrop.setScrollParallax(scrollY);
            }
            if (!inChatScreen) {
                if (homeTopBlur != null) homeTopBlur.notifyScrollMoved();
                if (homeBottomBlur != null) homeBottomBlur.notifyScrollMoved();
                if (homeQuickLens != null) homeQuickLens.notifyScrollMoved();
            }
        });
        screen.addView(homeScroll, matchFrame());

        homeListCol = new LinearLayout(this);
        homeListCol.setOrientation(LinearLayout.VERTICAL);
        homeListCol.setClipChildren(false);
        homeListCol.setPadding(0, dp(4), 0, dp(16));
        homeScroll.addView(homeListCol, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Layer 2a: Seamless Edge-to-Edge Live GPU Blur Strip behind Home Top Bar
        float initBlur = "subtle".equals(glassMode) ? 16f : 34f;
        float initLensBlur = "subtle".equals(glassMode) ? 8f : 14f;
        homeTopBlur = new LiveBlurBackdropView(this);
        homeTopBlur.setBlurRadiusPx(initBlur);
        homeTopBlur.setSources(giBackdrop, homeScroll, true);
        screen.addView(homeTopBlur, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, insetTop + dp(122), Gravity.TOP));

        // Layer 2b: Clean Borderless Top Header + Search + Sliding Filter Capsule over Live Blur
        homeTopChrome = new LinearLayout(this);
        homeTopChrome.setOrientation(LinearLayout.VERTICAL);
        homeTopChrome.setBackground(GlassSurfaceDrawable.floatingBar(this, theme, true));
        homeTopChrome.setElevation(dp(8));
        homeTopChrome.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((b - t) != (ob - ot)) syncHomeScrollPadding();
        });
        screen.addView(homeTopChrome, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Clean borderless Top Bar (NO pills on top bar)
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(4), dp(8), dp(4));
        attachHeaderDoubleTap(topBar, homeScroll);
        homeTopChrome.addView(topBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(50)));

        ImageView logo = new ImageView(this);
        logo.setImageDrawable(new AgIcons("brand", theme.INK).size(dp(18)));
        logo.setClickable(true);
        Spring.attachPressSpring(logo, 0.88f);
        logo.setOnClickListener(v -> {
            haptics.tick(v);
            if (homeScroll != null) homeScroll.smoothScrollTo(0, 0);
        });
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(dp(18), dp(18));
        lLp.leftMargin = dp(6);
        topBar.addView(logo, lLp);

        TextView brand = UiWidgets.text(this, "CybrRemote", 17.5f, theme.INK, true);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = dp(10);
        topBar.addView(brand, bLp);

        homeConnDot = new View(this);
        homeConnDot.setBackground(Theme.circle(theme.FAINT, Color.TRANSPARENT, 0));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dLp.leftMargin = dp(9);
        dLp.rightMargin = dp(5);
        topBar.addView(homeConnDot, dLp);

        homeConnLabel = UiWidgets.text(this, "Connecting", 11.5f, theme.FAINT, false);
        homeConnLabel.setSingleLine(true);
        homeConnLabel.setEllipsize(TextUtils.TruncateAt.END);
        homeConnLabel.setClickable(true);
        homeConnLabel.setOnClickListener(v -> {
            haptics.tick(v);
            if ("Offline".equals(api.getActiveLabel()) || !listError.isEmpty()) {
                reconnectBridgeNow(true);
                return;
            }
            List<Models.ConversationItem> runningNow = new ArrayList<>();
            for (Models.ConversationItem c : conversations) {
                if (!c.archived && c.isRunning()) runningNow.add(c);
            }
            if (runningNow.size() == 1) {
                openConversation(runningNow.get(0));
            } else if (runningNow.size() > 1) {
                sheets.showSwitchThreadSheet(runningNow, "", unreadFinishedIds, conv -> openConversation(conv));
            } else {
                sheets.showSettingsSheet();
            }
        });
        topBar.addView(homeConnLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        topBar.addView(UiWidgets.framelessIconBtn(this, theme, "search", theme.MUTED, 18, 36, v -> {
            haptics.tick(v);
            toggleHomeSearch(!searchVisible);
        }));
        topBar.addView(UiWidgets.framelessIconBtn(this, theme, "gauge", theme.MUTED, 18, 36, v -> {
            haptics.tick(v);
            onOpenUsageSheet();
        }));
        topBar.addView(UiWidgets.framelessIconBtn(this, theme, "plus", theme.INK, 19, 36, v -> {
            haptics.tick(v);
            openNewChatCanvas();
        }));
        topBar.addView(UiWidgets.framelessIconBtn(this, theme, "settings", theme.MUTED, 18, 36, v -> {
            haptics.tick(v);
            sheets.showSettingsSheet();
        }));

        // Expandable matte search bar inside blurred top chrome
        searchBarContainer = new LinearLayout(this);
        searchBarContainer.setOrientation(LinearLayout.HORIZONTAL);
        searchBarContainer.setGravity(Gravity.CENTER_VERTICAL);
        searchBarContainer.setPadding(dp(12), 0, dp(6), 0);
        searchBarContainer.setBackground(Theme.rect(theme.SURFACE, theme.BORDER,
            Math.max(1, dp(1)), dp(12)));
        searchBarContainer.setVisibility(searchVisible || !searchQuery.isEmpty() ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        sbLp.leftMargin = dp(14);
        sbLp.rightMargin = dp(14);
        sbLp.bottomMargin = dp(6);
        homeTopChrome.addView(searchBarContainer, sbLp);

        ImageView sIc = new ImageView(this);
        sIc.setImageDrawable(new AgIcons("search", theme.FAINT).size(dp(16)));
        searchBarContainer.addView(sIc, new LinearLayout.LayoutParams(dp(16), dp(16)));

        searchInput = new EditText(this);
        searchInput.setHint("Search titles, prompts, replies, or projects\u2026");
        searchInput.setHintTextColor(theme.FAINT);
        searchInput.setTextColor(theme.INK);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        searchInput.setSingleLine(true);
        searchInput.setBackgroundColor(Color.TRANSPARENT);
        searchInput.setPadding(dp(10), 0, dp(6), 0);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        if (!searchQuery.isEmpty()) searchInput.setText(searchQuery);
        searchInput.addTextChangedListener(MainIoAndExport.afterTextChanged(s -> {
            searchQuery = s.trim();
            if (searchClearBtn != null) {
                FlipAnimator.animateVisibility(searchBarContainer, searchClearBtn,
                    !searchQuery.isEmpty(), dp(8), 0f, 0.80f);
            }
            main.removeCallbacks(remoteSearchRunnable);
            if (searchQuery.length() >= 2) {
                main.postDelayed(remoteSearchRunnable, 280L);
            } else {
                remoteSearchResults.clear();
                remoteSearchQuery = "";
            }
            renderHomeList(false);
        }));
        searchInput.setOnEditorActionListener((v, id, ev) -> {
            hideKeyboard(v);
            return true;
        });
        searchBarContainer.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        searchClearBtn = UiWidgets.framelessIconBtn(this, theme, "close", theme.FAINT, 15, 32, v -> {
            haptics.tick(v);
            searchInput.setText("");
            toggleHomeSearch(false);
        });
        searchClearBtn.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
        searchBarContainer.addView(searchClearBtn);

        // Scrollable Filter Strip with Sliding Liquid Glass Pill + Project Group Toggle
        LinearLayout stripBar = new LinearLayout(this);
        stripBar.setOrientation(LinearLayout.HORIZONTAL);
        stripBar.setGravity(Gravity.CENTER_VERTICAL);
        stripBar.setPadding(dp(12), dp(2), dp(10), dp(6));
        homeTopChrome.addView(stripBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));

        HorizontalScrollView filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setHorizontalFadingEdgeEnabled(true);
        filterScroll.setFadingEdgeLength(dp(22));
        stripBar.addView(filterScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        FrameLayout tabsHost = new FrameLayout(this);
        filterScroll.addView(tabsHost, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Sliding Liquid Glass Capsule behind active tab
        filterIndicator = new View(this);
        filterIndicator.setBackground(GlassSurfaceDrawable.pill(this, theme, 99, true));
        FrameLayout.LayoutParams fiLp = new FrameLayout.LayoutParams(
            dp(48), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        fiLp.topMargin = dp(2);
        fiLp.bottomMargin = dp(2);
        tabsHost.addView(filterIndicator, fiLp);

        filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        tabsHost.addView(filterRow, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));

        filterTabViews.clear();
        String[][] tabs = {
            {"all", "All"}, {"today", "Today"}, {"attention", "Attention"}, {"gemini", "Gemini"}, {"codex", "Codex"}, {"claude", "Claude"},
            {"running", "Running"}, {"stopped", "Stopped"},
            {"pinned", "Pinned"}, {"starred", "Starred"}, {"archived", "Archived"}
        };
        for (final String[] t : tabs) {
            TextView tv = UiWidgets.text(this, t[1], 12.5f, theme.FAINT, true);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(dp(12), 0, dp(12), 0);
            tv.setClickable(true);
            Spring.attachPressSpring(tv, 0.94f);
            tv.setOnClickListener(v -> {
                haptics.tick(v);
                Spring.pop(v, 0.92f);
                boolean loadArch = "archived".equals(t[0]) && archivedConversations.isEmpty();
                listFilter = t[0];
                prefs.edit().putString("listFilter", listFilter).apply();
                updateFilterStrip();
                if (loadArch) fetchConversations(true);
                else renderHomeList(true);
            });
            filterRow.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            filterTabViews.put(t[0], tv);
        }

        FrameLayout grpBtn = new FrameLayout(this);
        grpBtn.setClickable(true);
        grpBtn.setBackground(Theme.hoverBg(groupByProject ? theme.SURFACE_HOVER : Color.TRANSPARENT,
            theme.SURFACE_HOVER, dp(8)));
        Spring.attachPressSpring(grpBtn, 0.90f);
        groupToggleIcon = new ImageView(this);
        groupToggleIcon.setImageDrawable(new AgIcons("folder", groupByProject ? theme.BLUE_TEXT : theme.FAINT).size(dp(15)));
        grpBtn.addView(groupToggleIcon, new FrameLayout.LayoutParams(dp(15), dp(15), Gravity.CENTER));
        grpBtn.setOnClickListener(v -> {
            haptics.tick(v);
            groupByProject = !groupByProject;
            prefs.edit().putBoolean("groupByProject", groupByProject).apply();
            v.setBackground(Theme.hoverBg(groupByProject ? theme.SURFACE_HOVER : Color.TRANSPARENT,
                theme.SURFACE_HOVER, dp(8)));
            groupToggleIcon.setImageDrawable(new AgIcons("folder", groupByProject ? theme.BLUE_TEXT : theme.FAINT).size(dp(15)));
            Spring.pop(v, 0.86f);
            renderHomeList(true);
        });
        stripBar.addView(grpBtn, new LinearLayout.LayoutParams(dp(34), dp(32)));

        // Frameless Batch Multi-Select Cleanup Bar (Archive / Delete)
        homeSelectBar = new LinearLayout(this);
        homeSelectBar.setOrientation(LinearLayout.HORIZONTAL);
        homeSelectBar.setGravity(Gravity.CENTER_VERTICAL);
        homeSelectBar.setPadding(dp(14), dp(6), dp(12), dp(8));
        homeSelectBar.setVisibility(View.GONE);
        homeSelectCountTv = UiWidgets.boldText(this, "0 selected", 12.5f, theme.INK);
        homeSelectBar.addView(homeSelectCountTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView hArchBtn = UiWidgets.boldText(this, "Archive", 12f, theme.BLUE_TEXT);
        hArchBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        hArchBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(7)));
        hArchBtn.setOnClickListener(v -> { haptics.confirm(v); performBatchHomeArchive(); });
        homeSelectBar.addView(hArchBtn);
        TextView hDelBtn = UiWidgets.boldText(this, "Delete", 12f, theme.RED);
        hDelBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        hDelBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(7)));
        hDelBtn.setOnClickListener(v -> { haptics.dismiss(v); performBatchHomeDelete(); });
        homeSelectBar.addView(hDelBtn);
        TextView hCancelBtn = UiWidgets.text(this, "Done", 12f, theme.MUTED, true);
        hCancelBtn.setPadding(dp(10), dp(5), dp(6), dp(5));
        hCancelBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(7)));
        hCancelBtn.setOnClickListener(v -> { haptics.tick(v); toggleHomeSelectMode(false); });
        homeSelectBar.addView(hCancelBtn);
        homeTopChrome.addView(homeSelectBar, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Layer 3: Pull-to-Refresh Refracting Liquid Glass Orb
        homeRefreshOrb = new FrameLayout(this);
        homeRefreshOrb.setElevation(dp(12));
        homeRefreshOrb.setVisibility(View.GONE);
        homeRefreshLens = new LiquidGlassLensView(this);
        homeRefreshLens.setSources(giBackdrop, homeScroll);
        homeRefreshLens.setOptics(99, 99, 99, 99, 10f, 22f, 4.6f,
            Theme.withAlpha(theme.GLASS_SHEET, theme.lightMode ? 186 : 142), theme.BLUE, theme.lightMode);
        homeRefreshOrb.addView(homeRefreshLens, matchFrame());
        ImageView orbIc = new ImageView(this);
        orbIc.setImageDrawable(new AgIcons("refresh", theme.INK).size(dp(17)));
        homeRefreshOrb.addView(orbIc, new FrameLayout.LayoutParams(dp(17), dp(17), Gravity.CENTER));
        FrameLayout.LayoutParams orbLp = new FrameLayout.LayoutParams(
            dp(40), dp(40), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        orbLp.topMargin = insetTop + dp(78);
        screen.addView(homeRefreshOrb, orbLp);

        GestureHelper.attachPullToRefresh(homeScroll, homeRefreshOrb, haptics, () -> {
            fetchConversations(true);
            toast("Refreshing\u2026");
        });

        // Layer 4a: Live GPU Blur Strip behind Floating Home Bottom Chrome
        homeBottomBlur = new LiveBlurBackdropView(this);
        homeBottomBlur.setBlurRadiusPx(initBlur);
        homeBottomBlur.setSources(giBackdrop, homeScroll, false);
        screen.addView(homeBottomBlur, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, insetBottom + dp(128), Gravity.BOTTOM));

        // Layer 4b: Floating Bottom Quick-Start Liquid Glass Chrome
        homeBottomChrome = new LinearLayout(this);
        homeBottomChrome.setOrientation(LinearLayout.VERTICAL);
        homeBottomChrome.setBackground(GlassSurfaceDrawable.floatingBar(this, theme, false));
        homeBottomChrome.setElevation(dp(10));
        homeBottomChrome.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((b - t) != (ob - ot)) syncHomeScrollPadding();
        });
        screen.addView(homeBottomChrome, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        // Compact Provider/Model & Workspace Quick-Start selector row
        homeQuickMetaRow = new LinearLayout(this);
        homeQuickMetaRow.setOrientation(LinearLayout.HORIZONTAL);
        homeQuickMetaRow.setGravity(Gravity.CENTER_VERTICAL);
        homeQuickMetaRow.setPadding(dp(14), dp(2), dp(14), dp(5));

        LinearLayout homeModelChip = new LinearLayout(this);
        homeModelChip.setOrientation(LinearLayout.HORIZONTAL);
        homeModelChip.setGravity(Gravity.CENTER_VERTICAL);
        homeModelChip.setPadding(dp(9), dp(4), dp(9), dp(4));
        homeModelChip.setBackground(Theme.hoverBorderedBg(theme.SURFACE, theme.SURFACE_HOVER,
            theme.BORDER, Math.max(1, dp(0.9f)), dp(99)));
        homeModelChip.setClickable(true);
        Spring.attachPressSpring(homeModelChip, 0.94f);
        homeModelChipIcon = new ImageView(this);
        homeModelChip.addView(homeModelChipIcon, new LinearLayout.LayoutParams(dp(12), dp(12)));
        homeModelChipLabel = UiWidgets.text(this, "", 11.5f, theme.INK, true);
        homeModelChipLabel.setSingleLine(true);
        homeModelChipLabel.setMaxWidth(dp(168));
        homeModelChipLabel.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams hmLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hmLp.leftMargin = dp(5);
        hmLp.rightMargin = dp(3);
        homeModelChip.addView(homeModelChipLabel, hmLp);
        ImageView hmChev = new ImageView(this);
        hmChev.setImageDrawable(new AgIcons("chevron_down", theme.FAINT).size(dp(11)));
        homeModelChip.addView(hmChev, new LinearLayout.LayoutParams(dp(11), dp(11)));
        homeModelChip.setOnClickListener(v -> {
            haptics.tick(v);
            sheets.showModelPicker(false);
        });
        homeQuickMetaRow.addView(homeModelChip);

        homeModeChipTv = UiWidgets.text(this, "Ask", 11f, theme.MUTED, true);
        homeModeChipTv.setPadding(dp(8), dp(4), dp(8), dp(4));
        homeModeChipTv.setClickable(true);
        Spring.attachPressSpring(homeModeChipTv, 0.94f);
        homeModeChipTv.setOnClickListener(v -> {
            haptics.tick(v);
            sheets.showProviderSettingsSheet(selectedProvider);
        });
        homeModeChipTv.setOnLongClickListener(v -> {
            toggleQuickYoloForActiveProvider();
            return true;
        });
        LinearLayout.LayoutParams hmcLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hmcLp.leftMargin = dp(6);
        homeQuickMetaRow.addView(homeModeChipTv, hmcLp);

        homeQuickMetaRow.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        LinearLayout homeWsChip = new LinearLayout(this);
        homeWsChip.setOrientation(LinearLayout.HORIZONTAL);
        homeWsChip.setGravity(Gravity.CENTER_VERTICAL);
        homeWsChip.setPadding(dp(8), dp(4), dp(8), dp(4));
        homeWsChip.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(99)));
        homeWsChip.setClickable(true);
        Spring.attachPressSpring(homeWsChip, 0.94f);
        ImageView wsIc = new ImageView(this);
        wsIc.setImageDrawable(new AgIcons("folder", theme.FAINT).size(dp(12)));
        homeWsChip.addView(wsIc, new LinearLayout.LayoutParams(dp(12), dp(12)));
        homeWorkspaceLabel = UiWidgets.text(this, "", 11.5f, theme.MUTED, false);
        homeWorkspaceLabel.setSingleLine(true);
        homeWorkspaceLabel.setMaxWidth(dp(125));
        homeWorkspaceLabel.setEllipsize(TextUtils.TruncateAt.START);
        LinearLayout.LayoutParams hwLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hwLp.leftMargin = dp(5);
        homeWsChip.addView(homeWorkspaceLabel, hwLp);
        homeWsChip.setOnClickListener(v -> {
            haptics.tick(v);
            sheets.showWorkspacePickerSheet(false);
        });
        homeQuickMetaRow.addView(homeWsChip);
        homeBottomChrome.addView(homeQuickMetaRow);
        syncComposerLabels();

        // Home attachment & quote chips above floating Quick-Start capsule
        homeAttachStripScroll = new HorizontalScrollView(this);
        homeAttachStripScroll.setHorizontalScrollBarEnabled(false);
        homeAttachStripScroll.setVisibility(View.GONE);
        homeAttachStripCol = new LinearLayout(this);
        homeAttachStripCol.setOrientation(LinearLayout.HORIZONTAL);
        homeAttachStripCol.setClipChildren(false);
        homeAttachStripCol.setPadding(dp(12), dp(2), dp(12), dp(6));
        homeAttachStripScroll.addView(homeAttachStripCol);
        homeBottomChrome.addView(homeAttachStripScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Floating Refracting Liquid Glass Quick-Start New Chat capsule
        FrameLayout homeQuickWrap = new FrameLayout(this);
        homeQuickWrap.setElevation(dp(8));

        homeQuickLens = new LiquidGlassLensView(this);
        homeQuickLens.setSources(giBackdrop, homeScroll);
        homeQuickLens.setOptics(18, 18, 18, 18, initLensBlur, 22f, 4.6f,
            Theme.withAlpha(theme.GLASS_SHEET, theme.lightMode ? 190 : 142), theme.BLUE, theme.lightMode);
        homeQuickWrap.addView(homeQuickLens, matchFrame());

        LinearLayout quickCard = new LinearLayout(this);
        quickCard.setOrientation(LinearLayout.HORIZONTAL);
        quickCard.setGravity(Gravity.CENTER_VERTICAL);
        quickCard.setPadding(dp(10), dp(7), dp(10), dp(7));
        quickCard.setBackgroundColor(Color.TRANSPARENT);
        homeQuickWrap.addView(quickCard, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View homeAttachBtn = UiWidgets.framelessIconBtn(this, theme, "attach", theme.MUTED, 17, 32, v -> {
            haptics.tick(v);
            launchFilePicker();
        });
        homeAttachBtn.setOnLongClickListener(v -> {
            haptics.tick(v);
            sheets.showFilesBrowserSheet("_workspace");
            return true;
        });
        quickCard.addView(homeAttachBtn);

        homeInput = new EditText(this);
        homeInput.setHint("Start a new chat\u2026");
        homeInput.setHintTextColor(theme.FAINT);
        homeInput.setTextColor(theme.INK);
        homeInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        homeInput.setMaxLines(3);
        homeInput.setBackgroundColor(Color.TRANSPARENT);
        homeInput.setPadding(dp(6), dp(5), dp(6), dp(5));
        homeInput.addTextChangedListener(MainIoAndExport.afterTextChanged(s -> updateHomeSendVisual()));
        quickCard.addView(homeInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        homeSendBtn = new FrameLayout(this);
        homeSendBtn.setClickable(true);
        Spring.attachPressSpring(homeSendBtn, 0.88f);
        homeSendIcon = new ImageView(this);
        homeSendBtn.addView(homeSendIcon, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        homeSendBtn.setOnClickListener(v -> submitHomeQuickComposer());
        quickCard.addView(homeSendBtn, new LinearLayout.LayoutParams(dp(32), dp(32)));

        attachComposerSwipeDownHide(quickCard, homeInput);

        LinearLayout.LayoutParams qbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qbLp.leftMargin = dp(12);
        qbLp.rightMargin = dp(12);
        qbLp.topMargin = dp(2);
        homeBottomChrome.addView(homeQuickWrap, qbLp);

        updateHomeSendVisual();
        return screen;
    }

    private void updateHomeSendVisual() {
        if (homeSendBtn == null || homeSendIcon == null || homeInput == null) return;
        boolean hasText = !homeInput.getText().toString().trim().isEmpty() || !draftAttachments.isEmpty();
        boolean activeNow = !sendingPrompt && hasText;
        if (sendingPrompt) {
            homeSendBtn.setBackground(Theme.circle(theme.CHIP_BG, Color.TRANSPARENT, 0));
            homeSendIcon.setImageDrawable(new AgIcons("clock", theme.MUTED).size(dp(15)));
        } else if (hasText) {
            homeSendBtn.setBackground(Theme.circle(theme.SEND_BG, Color.TRANSPARENT, 0));
            homeSendIcon.setImageDrawable(new AgIcons("send_up", theme.SEND_FG).size(dp(16)));
            if (!lastHomeSendActive) Spring.pop(homeSendBtn, 0.84f);
        } else {
            homeSendBtn.setBackground(Theme.circle(theme.CHIP_BG, Color.TRANSPARENT, 0));
            homeSendIcon.setImageDrawable(new AgIcons("send_up", theme.FAINT).size(dp(16)));
        }
        lastHomeSendActive = activeNow;
    }

    private void toggleHomeSearch(boolean show) {
        searchVisible = show;
        if (searchBarContainer != null) {
            FlipAnimator.animateVisibility(homeTopChrome != null ? homeTopChrome : homeScreen,
                searchBarContainer, show, 0f, -dp(12), 0.96f);
        }
        if (show && searchInput != null) {
            searchInput.requestFocus();
            showKeyboard(searchInput);
        } else if (!show && searchInput != null) {
            searchQuery = "";
            remoteSearchQuery = "";
            remoteSearchResults.clear();
            searchInput.setText("");
            hideKeyboard(searchInput);
            renderHomeList(false);
        }
    }

    private void updateFilterStrip() {
        long todayStartMs = Models.startOfLocalDayMs(System.currentTimeMillis());
        int allCount = 0;
        int todayCount = 0;
        int attentionCount = 0;
        int geminiCount = 0;
        int runningCount = 0;
        int stoppedCount = 0;
        int codexCount = 0;
        int claudeCount = 0;
        for (Models.ConversationItem c : conversations) {
            if (!c.archived) {
                allCount++;
                if (Models.isConversationToday(c, todayStartMs)) todayCount++;
                if (c.isNeedsAttention()) attentionCount++;
                if (c.isRunning()) runningCount++;
                else if (c.isStopped()) stoppedCount++;
                if (c.isCodex()) codexCount++;
                else if (c.isClaude()) claudeCount++;
                else geminiCount++;
            }
        }
        if (giBackdrop != null) {
            giBackdrop.setAgentActive(runningCount > 0);
        }
        String fSig = allCount + "|" + todayCount + "|" + attentionCount + "|" + geminiCount + "|" + runningCount + "|" + stoppedCount + "|" + codexCount + "|" + claudeCount + "|" + listFilter;
        if (fSig.equals(lastFilterStripSig)) return;
        lastFilterStripSig = fSig;

        TextView allTab = filterTabViews.get("all");
        if (allTab != null) allTab.setText(allCount > 0 ? ("All " + allCount) : "All");
        TextView todayTab = filterTabViews.get("today");
        if (todayTab != null) todayTab.setText(todayCount > 0 ? ("Today " + todayCount) : "Today");
        TextView attTab = filterTabViews.get("attention");
        if (attTab != null) attTab.setText(attentionCount > 0 ? ("Attention " + attentionCount) : "Attention");
        TextView geminiTab = filterTabViews.get("gemini");
        if (geminiTab != null) geminiTab.setText(geminiCount > 0 ? ("Gemini " + geminiCount) : "Gemini");
        TextView runTab = filterTabViews.get("running");
        if (runTab != null) runTab.setText(runningCount > 0 ? ("Running " + runningCount) : "Running");
        TextView stopTab = filterTabViews.get("stopped");
        if (stopTab != null) stopTab.setText(stoppedCount > 0 ? ("Stopped " + stoppedCount) : "Stopped");
        TextView codexTab = filterTabViews.get("codex");
        if (codexTab != null) codexTab.setText(codexCount > 0 ? ("Codex " + codexCount) : "Codex");
        TextView claudeTab = filterTabViews.get("claude");
        if (claudeTab != null) claudeTab.setText(claudeCount > 0 ? ("Claude " + claudeCount) : "Claude");

        for (Map.Entry<String, TextView> e : filterTabViews.entrySet()) {
            boolean sel = e.getKey().equals(listFilter);
            e.getValue().setTextColor(sel ? theme.INK : theme.FAINT);
        }
        final TextView active = filterTabViews.get(listFilter);
        if (filterIndicator != null && active != null && filterRow != null) {
            filterRow.post(() -> {
                int w = active.getWidth();
                if (w <= 0) return;
                Spring.springWidth(filterIndicator, w, 760f, 36f);
                Spring.springTranslate(filterIndicator, active.getLeft(), 0f, 760f, 36f);
            });
        }
    }

    private static final class HomeRowHolder {
        View row;
        View hairline;
        View statusDot;
        TextView titleTv;
        ImageView providerIcon;
        TextView stateTagTv;
        ImageView pinIcon;
        ImageView starIcon;
        TextView timeTv;
        TextView previewTv;
        TextView pinPeekTv;
        TextView starPeekTv;
        Models.ConversationItem boundItem;
        String lastRenderSig = "";
    }

    private void sortConversationsList(List<Models.ConversationItem> list) {
        MainIoAndExport.sortConversationsList(list, homeSortByRecent);
    }

    private void refreshHomeBlurs() {
        if (homeTopBlur != null) homeTopBlur.post(() -> { if (homeTopBlur != null) homeTopBlur.requestRefresh(); });
        if (homeBottomBlur != null) homeBottomBlur.post(() -> { if (homeBottomBlur != null) homeBottomBlur.requestRefresh(); });
        if (homeQuickLens != null) homeQuickLens.post(() -> { if (homeQuickLens != null) homeQuickLens.requestRefresh(); });
    }

    private void refreshChatBlurs() {
        if (chatTopBlur != null) chatTopBlur.post(() -> { if (chatTopBlur != null) chatTopBlur.requestRefresh(); });
        if (chatBottomBlur != null) chatBottomBlur.post(() -> { if (chatBottomBlur != null) chatBottomBlur.requestRefresh(); });
        if (chatComposerLens != null) chatComposerLens.post(() -> { if (chatComposerLens != null) chatComposerLens.requestRefresh(); });
        if (chatScrollOrbLens != null) chatScrollOrbLens.post(() -> { if (chatScrollOrbLens != null) chatScrollOrbLens.requestRefresh(); });
    }

    private void renderHomeList() {
        renderHomeList(false);
    }

    private void renderHomeList(boolean animateFlip) {
        if (homeListCol == null) return;
        if (animateFlip) {
            float dens = getResources().getDisplayMetrics().density;
            FlipAnimator.morph(homeListCol, () -> renderHomeListInternal(), FlipAnimator.listConfig(8f, dens));
        } else {
            renderHomeListInternal();
        }
        refreshHomeBlurs();
    }

    private boolean matchesListFilter(Models.ConversationItem c, long todayStartMs) {
        return MainIoAndExport.matchesListFilter(c, listFilter, todayStartMs);
    }

    private void renderHomeListInternal() {
        if (homeListCol == null) return;
        List<Models.ConversationItem> src = "archived".equals(listFilter) ? archivedConversations : conversations;
        List<Models.ConversationItem> filtered = new ArrayList<>();
        String q = searchQuery.toLowerCase(Locale.US);
        long todayStartMs = Models.startOfLocalDayMs(System.currentTimeMillis());

        if (!q.isEmpty() && q.equalsIgnoreCase(remoteSearchQuery) && !remoteSearchResults.isEmpty()) {
            for (Models.ConversationItem c : remoteSearchResults) {
                if (matchesListFilter(c, todayStartMs)) filtered.add(c);
            }
        } else {
            for (Models.ConversationItem c : src) {
                if (!matchesListFilter(c, todayStartMs)) continue;
                if (!q.isEmpty()) {
                    String hay = (c.displayTitle() + " " + c.providerLabel + " " + c.projectId + " " + c.cwd + " " + c.displayPreview() + " " + c.currentFocus)
                        .toLowerCase(Locale.US);
                    if (!hay.contains(q)) continue;
                }
                filtered.add(c);
            }
        }
        sortConversationsList(filtered);

        if (filtered.isEmpty()) {
            String emptySig = "EMPTY|" + loadingList + "|" + listError + "|" + conversations.size();
            if (emptySig.equals(lastHomeListSig)) return;
            lastHomeListSig = emptySig;
            renderedHomeIds.clear();
            lastHomeGrouped = groupByProject;
            homeListCol.removeAllViews();

            LinearLayout empty = new LinearLayout(this);
            empty.setOrientation(LinearLayout.VERTICAL);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(24), dp(48), dp(24), dp(32));
            if (!listError.isEmpty() && conversations.isEmpty()) {
                empty.addView(UiWidgets.text(this, "Bridge offline", 15.5f, theme.INK, true));
                TextView msg = UiWidgets.text(this, listError + "\nCheck LAN / Tailscale settings.", 13f, theme.MUTED, false);
                msg.setGravity(Gravity.CENTER);
                msg.setPadding(0, dp(6), 0, dp(16));
                empty.addView(msg);

                TextView btn = UiWidgets.boldText(this, "Bridge Settings", 13f, theme.ON_BLUE);
                btn.setPadding(dp(18), dp(9), dp(18), dp(9));
                btn.setBackground(Theme.rect(theme.BLUE, Color.TRANSPARENT, 0, dp(99)));
                btn.setClickable(true);
                Spring.attachPressSpring(btn, 0.95f);
                btn.setOnClickListener(v -> {
                    haptics.tick(v);
                    sheets.showSettingsSheet();
                });
                empty.addView(btn);
            } else {
                String msg = loadingList ? "Syncing conversations\u2026" : "No conversations found";
                empty.addView(UiWidgets.text(this, msg, 14f, theme.FAINT, false));
            }
            homeListCol.addView(empty);
            return;
        }

        if (!groupByProject) {
            List<String> newIds = new ArrayList<>(filtered.size());
            for (Models.ConversationItem c : filtered) newIds.add(c.id);
            boolean sameOrderInPlace = !lastHomeGrouped && newIds.equals(renderedHomeIds)
                && homeListCol.getChildCount() == filtered.size() * 2;
            if (sameOrderInPlace) {
                for (Models.ConversationItem c : filtered) {
                    HomeRowHolder h = getOrCreateHomeHolder(c);
                    bindHomeRow(h, c);
                }
                lastHomeListSig = "";
                return;
            }
            renderedHomeIds.clear();
            renderedHomeIds.addAll(newIds);
            lastHomeGrouped = false;
            lastHomeListSig = "";
            homeListCol.removeAllViews();
            for (Models.ConversationItem c : filtered) {
                HomeRowHolder h = getOrCreateHomeHolder(c);
                bindHomeRow(h, c);
                detachFromParent(h.row);
                detachFromParent(h.hairline);
                homeListCol.addView(h.row);
                homeListCol.addView(h.hairline);
            }
            return;
        }

        StringBuilder sig = new StringBuilder();
        sig.append(listFilter).append('|').append(q).append('|').append(homeSortByRecent).append('|')
           .append(collapsedProjects.toString()).append('|').append(filtered.size());
        for (Models.ConversationItem c : filtered) {
            sig.append(';').append(c.id).append('|').append(c.updateTime).append('|')
               .append(conversationProgressSig(c));
        }
        String newHomeSig = sig.toString();
        if (lastHomeGrouped && newHomeSig.equals(lastHomeListSig)) return;
        lastHomeListSig = newHomeSig;
        lastHomeGrouped = true;
        renderedHomeIds.clear();

        homeListCol.removeAllViews();
        Map<String, List<Models.ConversationItem>> groups = new LinkedHashMap<>();
        for (Models.ConversationItem c : filtered) {
            String proj = (c.projectId == null || c.projectId.isEmpty()) ? "outside-of-project" : c.projectId;
            List<Models.ConversationItem> bucket = groups.get(proj);
            if (bucket == null) {
                bucket = new ArrayList<>();
                groups.put(proj, bucket);
            }
            bucket.add(c);
        }
        for (Map.Entry<String, List<Models.ConversationItem>> e : groups.entrySet()) {
            final String projName = e.getKey();
            final boolean collapsed = collapsedProjects.contains(projName);

            LinearLayout pHdr = new LinearLayout(this);
            pHdr.setOrientation(LinearLayout.HORIZONTAL);
            pHdr.setGravity(Gravity.CENTER_VERTICAL);
            pHdr.setPadding(dp(18), dp(11), dp(16), dp(8));
            pHdr.setClickable(true);
            Spring.attachPressSpring(pHdr, 0.985f);
            pHdr.setOnClickListener(v -> {
                haptics.tick(v);
                if (collapsed) collapsedProjects.remove(projName);
                else collapsedProjects.add(projName);
                renderHomeList(true);
            });
            ImageView fi = new ImageView(this);
            fi.setImageDrawable(new AgIcons("folder", theme.FAINT).size(dp(14)));
            pHdr.addView(fi, new LinearLayout.LayoutParams(dp(14), dp(14)));

            TextView pTv = UiWidgets.text(this, projName + " (" + e.getValue().size() + ")", 12.5f, theme.MUTED, true);
            LinearLayout.LayoutParams ptLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            ptLp.leftMargin = dp(8);
            pHdr.addView(pTv, ptLp);

            ImageView ch = new ImageView(this);
            ch.setImageDrawable(new AgIcons("chevron_right", theme.FAINT).size(dp(14)));
            ch.setRotation(collapsed ? 0f : 90f);
            pHdr.addView(ch, new LinearLayout.LayoutParams(dp(14), dp(14)));
            homeListCol.addView(pHdr);

            if (!collapsed) {
                for (Models.ConversationItem c : e.getValue()) {
                    HomeRowHolder h = getOrCreateHomeHolder(c);
                    bindHomeRow(h, c);
                    detachFromParent(h.row);
                    detachFromParent(h.hairline);
                    homeListCol.addView(h.row);
                    homeListCol.addView(h.hairline);
                }
            }
        }
    }

    private void detachFromParent(View v) {
        if (v != null && v.getParent() instanceof ViewGroup) {
            ((ViewGroup) v.getParent()).removeView(v);
        }
    }

    private HomeRowHolder getOrCreateHomeHolder(Models.ConversationItem c) {
        HomeRowHolder existing = homeRowHolders.get(c.id);
        if (existing != null) return existing;

        final HomeRowHolder h = new HomeRowHolder();
        h.boundItem = c;

        FrameLayout rowWrap = new FrameLayout(this);
        FlipAnimator.tag(rowWrap, "conv:" + c.id);

        // Swipe-right Pin reveal badge
        LinearLayout leftReveal = new LinearLayout(this);
        leftReveal.setOrientation(LinearLayout.HORIZONTAL);
        leftReveal.setGravity(Gravity.CENTER_VERTICAL);
        leftReveal.setPadding(dp(10), dp(5), dp(12), dp(5));
        leftReveal.setBackground(Theme.rect(theme.BLUE_SUBTLE, Theme.withAlpha(theme.BLUE, 120),
            Math.max(1, dp(1)), dp(99)));
        ImageView pRevIc = new ImageView(this);
        pRevIc.setImageDrawable(new AgIcons("pin_filled", theme.BLUE_TEXT).size(dp(13)));
        leftReveal.addView(pRevIc, new LinearLayout.LayoutParams(dp(13), dp(13)));
        h.pinPeekTv = UiWidgets.text(this, c.pinned ? "Unpin" : "Pin", 11.5f, theme.BLUE_TEXT, true);
        LinearLayout.LayoutParams ppLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ppLp.leftMargin = dp(5);
        leftReveal.addView(h.pinPeekTv, ppLp);
        FrameLayout.LayoutParams lrLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        lrLp.leftMargin = dp(16);
        rowWrap.addView(leftReveal, lrLp);

        // Swipe-left Archive reveal badge
        LinearLayout rightReveal = new LinearLayout(this);
        rightReveal.setOrientation(LinearLayout.HORIZONTAL);
        rightReveal.setGravity(Gravity.CENTER_VERTICAL);
        rightReveal.setPadding(dp(12), dp(5), dp(10), dp(5));
        rightReveal.setBackground(Theme.rect(theme.AMBER_BG, Theme.withAlpha(theme.AMBER, 130),
            Math.max(1, dp(1)), dp(99)));
        h.starPeekTv = UiWidgets.text(this, c.archived ? "Unarchive" : "Archive", 11.5f, theme.AMBER, true);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        spLp.rightMargin = dp(5);
        rightReveal.addView(h.starPeekTv, spLp);
        ImageView sRevIc = new ImageView(this);
        sRevIc.setImageDrawable(new AgIcons("archive", theme.AMBER).size(dp(13)));
        rightReveal.addView(sRevIc, new LinearLayout.LayoutParams(dp(13), dp(13)));
        FrameLayout.LayoutParams rrLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        rrLp.rightMargin = dp(16);
        rowWrap.addView(rightReveal, rrLp);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(dp(18), dp(14), dp(18), dp(14));
        row.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(12)));
        row.setClickable(true);
        Spring.attachPressSpring(row, 0.985f);
        row.setOnClickListener(v -> {
            if (h.boundItem == null) return;
            haptics.tick(v);
            if (homeSelectMode) {
                if (selectedHomeIds.contains(h.boundItem.id)) selectedHomeIds.remove(h.boundItem.id);
                else selectedHomeIds.add(h.boundItem.id);
                h.lastRenderSig = "";
                bindHomeRow(h, h.boundItem);
                updateHomeSelectBarCount();
                return;
            }
            openConversation(h.boundItem);
        });
        row.setOnLongClickListener(v -> {
            if (h.boundItem == null) return false;
            haptics.tick(v);
            sheets.showManageConversationSheet(h.boundItem);
            return true;
        });
        GestureHelper.attachRowSwipeActions(row, leftReveal, rightReveal, haptics, new GestureHelper.RowSwipeListener() {
            @Override public void onSwipeRightPin() {
                if (h.boundItem == null) return;
                boolean next = !h.boundItem.pinned;
                onToggleAnnotation(h.boundItem.id, "pinned", next);
                toast(next ? "Pinned" : "Unpinned");
            }
            @Override public void onSwipeLeftStar() {
                if (h.boundItem == null) return;
                boolean next = !h.boundItem.archived;
                onToggleAnnotation(h.boundItem.id, "archived", next);
                toast(next ? "Archived" : "Unarchived");
            }
        });

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(top);

        h.statusDot = new View(this);
        h.statusDot.setVisibility(View.GONE);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        dotLp.rightMargin = dp(8);
        top.addView(h.statusDot, dotLp);

        h.titleTv = new TextView(this);
        h.titleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        h.titleTv.setTextColor(theme.INK);
        h.titleTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        h.titleTv.setSingleLine(true);
        h.titleTv.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(h.titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        h.providerIcon = new ImageView(this);
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(dp(11), dp(11));
        pvLp.leftMargin = dp(6);
        top.addView(h.providerIcon, pvLp);

        h.stateTagTv = UiWidgets.text(this, "", 10.5f, theme.FAINT, true);
        h.stateTagTv.setPadding(dp(6), dp(2), dp(6), dp(2));
        h.stateTagTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.leftMargin = dp(8);
        top.addView(h.stateTagTv, stLp);

        h.pinIcon = new ImageView(this);
        h.pinIcon.setImageDrawable(new AgIcons("pin_filled", theme.FAINT).size(dp(11)));
        h.pinIcon.setVisibility(View.GONE);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(dp(11), dp(11));
        pLp.leftMargin = dp(6);
        top.addView(h.pinIcon, pLp);

        h.starIcon = new ImageView(this);
        h.starIcon.setImageDrawable(new AgIcons("star_filled", theme.AMBER).size(dp(11)));
        h.starIcon.setVisibility(View.GONE);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(dp(11), dp(11));
        sLp.leftMargin = dp(5);
        top.addView(h.starIcon, sLp);

        h.timeTv = UiWidgets.text(this, "", 12f, theme.FAINT, false);
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.leftMargin = dp(8);
        top.addView(h.timeTv, rLp);

        h.previewTv = new TextView(this);
        h.previewTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        h.previewTv.setTextColor(theme.MUTED);
        h.previewTv.setSingleLine(true);
        h.previewTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = dp(3);
        row.addView(h.previewTv, prLp);

        rowWrap.addView(row, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        h.row = rowWrap;
        h.hairline = UiWidgets.hairline(this, theme, 18);
        homeRowHolders.put(c.id, h);
        return h;
    }

    private String conversationProgressSig(Models.ConversationItem c) {
        String rel = Models.formatIsoRelativeShort(c.updateTime);
        String preview = c.displayPreview();
        String title = c.displayTitle();
        return title + "|" + c.provider + "|" + c.derivedState + "|" + c.statusLabel + "|" + c.statusDetail
            + "|" + c.currentFocus + "|" + c.lastTool + "|" + c.stepCount + "|" + c.activeSteps.size()
            + "|" + c.isRunning() + "|" + c.isStopping() + "|" + c.isWaiting() + "|" + c.queuedCount
            + "|" + c.activeModel + "|" + Math.round(c.contextPct) + "|" + rel + "|" + preview
            + "|" + c.pinned + "|" + c.starred + "|" + c.archived + "|" + unreadFinishedIds.contains(c.id);
    }

    private void bindHomeRow(HomeRowHolder h, Models.ConversationItem c) {
        h.boundItem = c;
        String rel = Models.formatIsoRelativeShort(c.updateTime);
        String preview = c.displayPreview();
        String title = c.displayTitle();
        String rowSig = conversationProgressSig(c)
            + "|" + homeSelectMode + "|" + selectedHomeIds.contains(c.id) + "|" + searchQuery;
        if (rowSig.equals(h.lastRenderSig)) return;
        h.lastRenderSig = rowSig;
        if (h.row != null) {
            boolean sel = homeSelectMode && selectedHomeIds.contains(c.id);
            h.row.setBackgroundColor(sel ? Theme.withAlpha(theme.BLUE, theme.lightMode ? 36 : 42) : Color.TRANSPARENT);
        }
        if (h.pinPeekTv != null) h.pinPeekTv.setText(c.pinned ? "Unpin" : "Pin");
        if (h.starPeekTv != null) h.starPeekTv.setText(c.archived ? "Unarchive" : "Archive");

        h.titleTv.setText(UiWidgets.highlightQuery(title, searchQuery, theme));

        if (h.providerIcon != null) {
            boolean isCodex = c.isCodex();
            boolean isClaude = c.isClaude();
            String pvIcon = isCodex ? "codex" : (isClaude ? "claude" : "gemini");
            int tint = isCodex ? theme.GREEN : (isClaude ? theme.AMBER : theme.BLUE_TEXT);
            h.providerIcon.setImageDrawable(new AgIcons(pvIcon, tint).size(dp(11)));
        }

        boolean running = c.isRunning();
        boolean waiting = c.isWaiting();
        boolean stopping = c.isStopping();
        boolean stopped = c.isStopped();
        boolean unreadDone = unreadFinishedIds.contains(c.id);

        if (running || waiting || stopping || stopped || unreadDone) {
            int dotCol = waiting ? theme.BLUE : (running ? theme.GREEN : (stopped ? theme.STOPPED : (unreadDone ? theme.BLUE : theme.AMBER)));
            h.statusDot.setBackground(Theme.circle(dotCol, Color.TRANSPARENT, 0));
            h.statusDot.setVisibility(View.VISIBLE);
        } else {
            h.statusDot.setVisibility(View.GONE);
        }

        if (waiting) {
            boolean isPerm = c.statusLabel != null && c.statusLabel.contains("Approval");
            h.stateTagTv.setText(isPerm ? "Approve" : "Needs answer");
            h.stateTagTv.setTextColor(isPerm ? theme.AMBER : theme.BLUE_TEXT);
            h.stateTagTv.setBackground(Theme.rect(isPerm ? theme.AMBER_BG : theme.BLUE_SUBTLE, Color.TRANSPARENT, 0, dp(6)));
            h.stateTagTv.setVisibility(View.VISIBLE);
        } else if (running) {
            String lbl = c.queuedCount > 0 ? ("Working \u00b7 " + c.queuedCount) : "Working";
            h.stateTagTv.setText(lbl);
            h.stateTagTv.setTextColor(theme.GREEN);
            h.stateTagTv.setBackground(Theme.rect(theme.SURFACE_ALT, Theme.withAlpha(theme.GREEN, 80), Math.max(1, dp(0.8f)), dp(6)));
            h.stateTagTv.setVisibility(View.VISIBLE);
        } else if (stopping) {
            h.stateTagTv.setText("Stopping");
            h.stateTagTv.setTextColor(theme.AMBER);
            h.stateTagTv.setBackground(Theme.rect(theme.AMBER_BG, Color.TRANSPARENT, 0, dp(6)));
            h.stateTagTv.setVisibility(View.VISIBLE);
        } else if (stopped) {
            h.stateTagTv.setText("Stopped");
            h.stateTagTv.setTextColor(theme.STOPPED);
            h.stateTagTv.setBackground(Theme.rect(theme.STOPPED_BG, Color.TRANSPARENT, 0, dp(6)));
            h.stateTagTv.setVisibility(View.VISIBLE);
        } else if (unreadDone) {
            h.stateTagTv.setText("Done");
            h.stateTagTv.setTextColor(theme.BLUE_TEXT);
            h.stateTagTv.setBackground(Theme.rect(theme.BLUE_SUBTLE, Color.TRANSPARENT, 0, dp(6)));
            h.stateTagTv.setVisibility(View.VISIBLE);
        } else if (c.queuedCount > 0) {
            h.stateTagTv.setText(c.queuedCount + " queued");
            h.stateTagTv.setTextColor(theme.MUTED);
            h.stateTagTv.setBackground(Theme.rect(theme.SURFACE_ALT, theme.BORDER, Math.max(1, dp(0.8f)), dp(6)));
            h.stateTagTv.setVisibility(View.VISIBLE);
        } else {
            h.stateTagTv.setVisibility(View.GONE);
        }

        h.pinIcon.setVisibility(c.pinned ? View.VISIBLE : View.GONE);
        h.starIcon.setVisibility(c.starred ? View.VISIBLE : View.GONE);

        h.timeTv.setText(rel);
        h.timeTv.setVisibility(rel.isEmpty() ? View.GONE : View.VISIBLE);

        if (!preview.isEmpty()) {
            h.previewTv.setText(UiWidgets.highlightQuery(preview, searchQuery, theme));
            int pColor = stopped ? theme.STOPPED : (waiting ? theme.BLUE_TEXT : theme.MUTED);
            h.previewTv.setTextColor(pColor);
            h.previewTv.setVisibility(View.VISIBLE);
        } else {
            h.previewTv.setVisibility(View.GONE);
        }
    }

    // ----------------------------------------------------------- CHAT SCREEN ----

    private FrameLayout buildChatScreen() {
        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(Color.TRANSPARENT);
        screen.setClipChildren(false);

        // Layer 1: Full-bleed scroll-under Message Stream
        chatScroll = new ScrollView(this);
        chatScroll.setClipToPadding(false);
        chatScroll.setVerticalScrollBarEnabled(false);
        chatScroll.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        screen.addView(chatScroll, matchFrame());

        chatStreamCol = new LinearLayout(this);
        chatStreamCol.setOrientation(LinearLayout.VERTICAL);
        chatStreamCol.setClipChildren(false);
        chatStreamCol.setPadding(dp(16), dp(10), dp(16), dp(18));
        chatScroll.addView(chatStreamCol, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Layer 2a: Seamless Edge-to-Edge Live GPU Blur Strip behind Chat Top Header
        float initBlur = "subtle".equals(glassMode) ? 16f : 34f;
        float initLensBlur = "subtle".equals(glassMode) ? 8f : 14f;
        chatTopBlur = new LiveBlurBackdropView(this);
        chatTopBlur.setBlurRadiusPx(initBlur);
        chatTopBlur.setSources(giBackdrop, chatScroll, true);
        screen.addView(chatTopBlur, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, insetTop + dp(82), Gravity.TOP));

        // Layer 2b: Clean Borderless Top Header over Live Blur + Context Hairline Track
        chatTopChrome = new LinearLayout(this);
        chatTopChrome.setOrientation(LinearLayout.VERTICAL);
        chatTopChrome.setBackground(GlassSurfaceDrawable.floatingBar(this, theme, true));
        chatTopChrome.setElevation(dp(8));
        chatTopChrome.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((b - t) != (ob - ot)) syncChatScrollPadding();
        });
        screen.addView(chatTopChrome, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Clean borderless Chat Header (NO pills in top bar; pure blur + crisp typography)
        chatHeaderRow = new LinearLayout(this);
        LinearLayout hdr = chatHeaderRow;
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(dp(6), dp(4), dp(6), dp(6));
        attachHeaderDoubleTap(hdr, chatScroll);
        chatTopChrome.addView(hdr, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(52)));

        hdr.addView(UiWidgets.framelessIconBtn(this, theme, "back", theme.INK, 19, 36, v -> {
            haptics.tick(v);
            closeChatToHome();
        }));

        chatStatusDot = new View(this);
        chatStatusDot.setBackground(Theme.circle(theme.GREEN, Color.TRANSPARENT, 0));
        chatStatusDot.setVisibility(View.GONE);
        LinearLayout.LayoutParams sdLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        sdLp.leftMargin = dp(4);
        sdLp.rightMargin = dp(7);
        hdr.addView(chatStatusDot, sdLp);

        LinearLayout titleStack = new LinearLayout(this);
        titleStack.setOrientation(LinearLayout.VERTICAL);
        titleStack.setPadding(dp(2), dp(2), dp(4), dp(2));
        chatTitleTv = UiWidgets.text(this, "New Conversation", 15.5f, theme.INK, true);
        chatTitleTv.setSingleLine(true);
        chatTitleTv.setEllipsize(TextUtils.TruncateAt.END);
        chatTitleTv.setClickable(true);
        chatTitleTv.setOnClickListener(v -> {
            if (activeTranscript != null && activeTranscript.conversation != null) {
                haptics.tick(v);
                sheets.showManageConversationSheet(activeTranscript.conversation);
            }
        });
        chatTitleTv.setOnLongClickListener(v -> {
            haptics.confirm(v);
            showThreadSwitcherDialog();
            return true;
        });
        titleStack.addView(chatTitleTv);

        chatSubtitleTv = UiWidgets.text(this, "", 11f, theme.MUTED, false);
        chatSubtitleTv.setSingleLine(true);
        chatSubtitleTv.setEllipsize(TextUtils.TruncateAt.END);
        chatSubtitleTv.setPadding(0, dp(2), dp(8), dp(2));
        chatSubtitleTv.setClickable(true);
        chatSubtitleTv.setOnClickListener(v -> {
            haptics.tick(v);
            onOpenUsageSheet();
        });
        chatSubtitleTv.setVisibility(View.GONE);
        titleStack.addView(chatSubtitleTv);
        hdr.addView(titleStack, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        chatStopBtn = UiWidgets.framelessIconBtn(this, theme, "stop_circle", theme.STOPPED, 18, 34, v -> {
            haptics.dismiss(v);
            triggerStopTurn();
        });
        chatStopBtn.setVisibility(View.GONE);
        hdr.addView(chatStopBtn);

        chatFindBtn = UiWidgets.framelessIconBtn(this, theme, "search", theme.MUTED, 16, 32, v -> {
            haptics.tick(v);
            toggleChatFind(chatFindBar == null || chatFindBar.getVisibility() != View.VISIBLE, "");
        });
        hdr.addView(chatFindBtn);

        chatMoreBtn = UiWidgets.framelessIconBtn(this, theme, "more", theme.MUTED, 17, 34, v -> {
            haptics.tick(v);
            if (activeTranscript != null && activeTranscript.conversation != null) {
                sheets.showManageConversationSheet(activeTranscript.conversation);
            } else {
                sheets.showSettingsSheet();
            }
        });
        hdr.addView(chatMoreBtn);

        chatOverviewBtn = UiWidgets.framelessIconBtn(this, theme, "overview", theme.MUTED, 17, 34, v -> {
            haptics.tick(v);
            if (activeTranscript != null) {
                sheets.showOverviewPanel(activeTranscript);
            } else {
                onOpenUsageSheet();
            }
        });
        chatOverviewDot = new View(this);
        chatOverviewDot.setBackground(Theme.circle(theme.BLUE, Color.TRANSPARENT, 0));
        chatOverviewDot.setVisibility(View.GONE);
        FrameLayout.LayoutParams odLp = new FrameLayout.LayoutParams(dp(5), dp(5), Gravity.TOP | Gravity.RIGHT);
        odLp.topMargin = dp(7);
        odLp.rightMargin = dp(6);
        chatOverviewBtn.addView(chatOverviewDot, odLp);
        hdr.addView(chatOverviewBtn);

        // Inline Find-in-Chat search bar under header
        chatFindBar = new LinearLayout(this);
        chatFindBar.setOrientation(LinearLayout.HORIZONTAL);
        chatFindBar.setGravity(Gravity.CENTER_VERTICAL);
        chatFindBar.setPadding(dp(10), dp(4), dp(8), dp(6));
        chatFindBar.setVisibility(View.GONE);
        LinearLayout findWrap = new LinearLayout(this);
        findWrap.setOrientation(LinearLayout.HORIZONTAL);
        findWrap.setGravity(Gravity.CENTER_VERTICAL);
        findWrap.setPadding(dp(10), dp(5), dp(8), dp(5));
        findWrap.setBackground(Theme.rect(theme.SURFACE, theme.BORDER, Math.max(1, dp(1f)), dp(10)));
        chatFindInput = new EditText(this);
        chatFindInput.setHint("Find in conversation\u2026");
        chatFindInput.setHintTextColor(theme.FAINT);
        chatFindInput.setTextColor(theme.INK);
        chatFindInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        chatFindInput.setSingleLine(true);
        chatFindInput.setBackgroundColor(Color.TRANSPARENT);
        chatFindInput.addTextChangedListener(MainIoAndExport.afterTextChanged(this::performChatFind));
        findWrap.addView(chatFindInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        chatFindCountTv = UiWidgets.text(this, "", 11f, theme.MUTED, true);
        chatFindCountTv.setPadding(dp(6), 0, dp(4), 0);
        findWrap.addView(chatFindCountTv);
        findWrap.addView(UiWidgets.framelessIconBtn(this, theme, "chevron_up", theme.MUTED, 14, 28, v -> {
            haptics.tick(v);
            if (chatFindInput != null && chatFindInput.getText().toString().trim().isEmpty()) {
                jumpUserPrompt(-1);
            } else {
                jumpChatFind(-1);
            }
        }));
        findWrap.addView(UiWidgets.framelessIconBtn(this, theme, "chevron_down", theme.MUTED, 14, 28, v -> {
            haptics.tick(v);
            if (chatFindInput != null && chatFindInput.getText().toString().trim().isEmpty()) {
                jumpUserPrompt(1);
            } else {
                jumpChatFind(1);
            }
        }));
        findWrap.addView(UiWidgets.framelessIconBtn(this, theme, "close", theme.FAINT, 14, 28, v -> {
            haptics.tick(v);
            toggleChatFind(false, "");
        }));
        chatFindBar.addView(findWrap, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        chatTopChrome.addView(chatFindBar);

        // Frameless Multi-Select Turn Export bar
        turnSelectBar = new LinearLayout(this);
        turnSelectBar.setOrientation(LinearLayout.HORIZONTAL);
        turnSelectBar.setGravity(Gravity.CENTER_VERTICAL);
        turnSelectBar.setPadding(dp(14), dp(6), dp(12), dp(6));
        turnSelectBar.setVisibility(View.GONE);
        turnSelectCountTv = UiWidgets.boldText(this, "0 selected", 12.5f, theme.INK);
        turnSelectBar.addView(turnSelectCountTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView copyMdBtn = UiWidgets.boldText(this, "Copy", 12f, theme.BLUE_TEXT);
        copyMdBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        copyMdBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(7)));
        copyMdBtn.setOnClickListener(v -> { haptics.confirm(v); exportSelectedTurnsMarkdown(false); });
        turnSelectBar.addView(copyMdBtn);
        TextView shareMdBtn = UiWidgets.boldText(this, "Share", 12f, theme.BLUE_TEXT);
        shareMdBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        shareMdBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(7)));
        shareMdBtn.setOnClickListener(v -> { haptics.confirm(v); exportSelectedTurnsMarkdown(true); });
        turnSelectBar.addView(shareMdBtn);
        TextView doneSelBtn = UiWidgets.text(this, "Done", 12f, theme.MUTED, true);
        doneSelBtn.setPadding(dp(10), dp(5), dp(6), dp(5));
        doneSelBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(7)));
        doneSelBtn.setOnClickListener(v -> { haptics.tick(v); toggleTurnSelectMode(false); });
        turnSelectBar.addView(doneSelBtn);
        chatTopChrome.addView(turnSelectBar);

        // Subtle Offline Reconnect Draft Replay notice
        offlineReplayBanner = new LinearLayout(this);
        offlineReplayBanner.setOrientation(LinearLayout.HORIZONTAL);
        offlineReplayBanner.setGravity(Gravity.CENTER_VERTICAL);
        offlineReplayBanner.setPadding(dp(14), dp(4), dp(12), dp(5));
        offlineReplayBanner.setVisibility(View.GONE);
        offlineReplayTv = UiWidgets.text(this, "", 11.5f, theme.AMBER, true);
        offlineReplayBanner.addView(offlineReplayTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView retryNowBtn = UiWidgets.boldText(this, "Retry", 11.5f, theme.BLUE_TEXT);
        retryNowBtn.setPadding(dp(8), dp(4), dp(8), dp(4));
        retryNowBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(7)));
        retryNowBtn.setOnClickListener(v -> { haptics.tick(v); flushPendingOfflineDrafts(); });
        offlineReplayBanner.addView(retryNowBtn);
        chatTopChrome.addView(offlineReplayBanner);

        // Flush edge-to-edge Liquid Glass Progress Line / Context Hairline (zero gaps)
        chatCtxBarHost = new FrameLayout(this);
        chatCtxBarHost.setClickable(true);
        chatCtxBarHost.setOnClickListener(v -> {
            haptics.tick(v);
            onOpenUsageSheet();
        });
        chatHeaderProgressLine = new UiWidgets.HeaderProgressLine(this, theme);
        chatCtxBarHost.addView(chatHeaderProgressLine, matchFrame());
        chatTopChrome.addView(chatCtxBarHost, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(2, dp(2f))));
        refreshChatContextBar(0.0, false);

        // Layer 3: Refracting Liquid Glass Scroll-to-Bottom Orb
        scrollDownBtn = new FrameLayout(this);
        scrollDownBtn.setClickable(true);
        scrollDownBtn.setVisibility(View.GONE);
        scrollDownBtn.setElevation(dp(8));
        Spring.attachPressSpring(scrollDownBtn, 0.88f);
        chatScrollOrbLens = new LiquidGlassLensView(this);
        chatScrollOrbLens.setSources(giBackdrop, chatScroll);
        chatScrollOrbLens.setOptics(99, 99, 99, 99, 10f, 22f, 4.6f,
            Theme.withAlpha(theme.GLASS_SHEET, theme.lightMode ? 186 : 142), theme.BLUE, theme.lightMode);
        scrollDownBtn.addView(chatScrollOrbLens, matchFrame());
        ImageView ad = new ImageView(this);
        ad.setImageDrawable(new AgIcons("arrow_down", theme.INK).size(dp(16)));
        scrollDownBtn.addView(ad, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        scrollDownBtn.setOnClickListener(v -> {
            haptics.tick(v);
            chatScroll.smoothScrollTo(0, chatStreamCol.getBottom());
        });
        FrameLayout.LayoutParams sdBtnLp = new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.BOTTOM | Gravity.RIGHT);
        sdBtnLp.rightMargin = dp(16);
        sdBtnLp.bottomMargin = dp(120);
        screen.addView(scrollDownBtn, sdBtnLp);

        chatScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (giBackdrop != null && inChatScreen) {
                giBackdrop.setScrollParallax(scrollY);
            }
            if (inChatScreen) {
                if (chatTopBlur != null) chatTopBlur.notifyScrollMoved();
                if (chatBottomBlur != null) chatBottomBlur.notifyScrollMoved();
                if (chatComposerLens != null) chatComposerLens.notifyScrollMoved();
                if (chatScrollOrbLens != null) chatScrollOrbLens.notifyScrollMoved();
            }
            if (openConvId == null || chatStreamCol == null) {
                FlipAnimator.popHide(scrollDownBtn, dp(12));
                return;
            }
            int diff = chatStreamCol.getHeight() - (scrollY + chatScroll.getHeight());
            if (diff > dp(180)) {
                FlipAnimator.popShow(scrollDownBtn, dp(12));
            } else {
                FlipAnimator.popHide(scrollDownBtn, dp(12));
            }
        });

        // Layer 4a: Live GPU Blur Strip behind Floating Chat Bottom Chrome
        chatBottomBlur = new LiveBlurBackdropView(this);
        chatBottomBlur.setBlurRadiusPx(initBlur);
        chatBottomBlur.setSources(giBackdrop, chatScroll, false);
        screen.addView(chatBottomBlur, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, insetBottom + dp(126), Gravity.BOTTOM));

        // Layer 4b: Floating Bottom Liquid Glass Chrome (Autocomplete, Checklist, Project, Attachments, Composer Capsule)
        chatBottomChrome = new LinearLayout(this);
        chatBottomChrome.setOrientation(LinearLayout.VERTICAL);
        chatBottomChrome.setBackground(GlassSurfaceDrawable.floatingBar(this, theme, false));
        chatBottomChrome.setElevation(dp(10));
        chatBottomChrome.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((b - t) != (ob - ot)) syncChatScrollPadding();
        });
        screen.addView(chatBottomChrome, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        // Floating "/" & "@" Autocomplete Menu right above composer
        autocompleteBox = new LinearLayout(this);
        autocompleteBox.setOrientation(LinearLayout.VERTICAL);
        autocompleteBox.setPadding(dp(8), dp(6), dp(8), dp(6));
        autocompleteBox.setBackground(GlassSurfaceDrawable.floatingComposer(this, theme, 16, false));
        autocompleteBox.setElevation(dp(6));
        autocompleteBox.setVisibility(View.GONE);
        LinearLayout.LayoutParams acLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        acLp.leftMargin = dp(12);
        acLp.rightMargin = dp(12);
        acLp.bottomMargin = dp(6);
        chatBottomChrome.addView(autocompleteBox, acLp);

        // Live Checklist Strip above composer
        checklistHost = new LinearLayout(this);
        checklistHost.setOrientation(LinearLayout.VERTICAL);
        checklistHost.setVisibility(View.GONE);
        LinearLayout.LayoutParams clLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clLp.leftMargin = dp(12);
        clLp.rightMargin = dp(12);
        clLp.bottomMargin = dp(4);
        chatBottomChrome.addView(checklistHost, clLp);

        // Project Selector Strip above composer when creating a New Conversation
        projectBarRow = new LinearLayout(this);
        projectBarRow.setOrientation(LinearLayout.HORIZONTAL);
        projectBarRow.setGravity(Gravity.CENTER_VERTICAL);
        projectBarRow.setPadding(dp(14), dp(2), dp(14), dp(6));
        projectBarRow.setVisibility(View.GONE);
        LinearLayout projBtn = new LinearLayout(this);
        projBtn.setOrientation(LinearLayout.HORIZONTAL);
        projBtn.setGravity(Gravity.CENTER_VERTICAL);
        projBtn.setPadding(dp(8), dp(4), dp(10), dp(4));
        projBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(6)));
        projBtn.setClickable(true);
        Spring.attachPressSpring(projBtn, 0.95f);
        projBtn.setOnClickListener(v -> {
            haptics.tick(v);
            sheets.showWorkspacePickerSheet(false);
        });
        ImageView pFi = new ImageView(this);
        pFi.setImageDrawable(new AgIcons("folder", theme.MUTED).size(dp(14)));
        projBtn.addView(pFi, new LinearLayout.LayoutParams(dp(14), dp(14)));
        projectBarLabel = UiWidgets.text(this, selectedProject, 12.5f, theme.MUTED, false);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.leftMargin = dp(6);
        pbLp.rightMargin = dp(4);
        projBtn.addView(projectBarLabel, pbLp);
        ImageView pCh = new ImageView(this);
        pCh.setImageDrawable(new AgIcons("chevron_down", theme.FAINT).size(dp(12)));
        projBtn.addView(pCh, new LinearLayout.LayoutParams(dp(12), dp(12)));
        projectBarRow.addView(projBtn);
        chatBottomChrome.addView(projectBarRow);

        // Attachment & Quote Draft Chips Strip above composer
        attachStripScroll = new HorizontalScrollView(this);
        attachStripScroll.setHorizontalScrollBarEnabled(false);
        attachStripScroll.setVisibility(View.GONE);
        attachStripCol = new LinearLayout(this);
        attachStripCol.setOrientation(LinearLayout.HORIZONTAL);
        attachStripCol.setClipChildren(false);
        attachStripCol.setPadding(dp(12), dp(2), dp(12), dp(6));
        attachStripScroll.addView(attachStripCol);
        chatBottomChrome.addView(attachStripScroll, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Live Working / Waiting strip matching UiWidgets.buildChecklistStrip
        liveStatusBanner = new LinearLayout(this);
        liveStatusBanner.setOrientation(LinearLayout.HORIZONTAL);
        liveStatusBanner.setGravity(Gravity.CENTER_VERTICAL);
        liveStatusBanner.setPadding(dp(11), dp(7), dp(10), dp(7));
        liveStatusBanner.setBackground(Theme.rect(theme.SURFACE, theme.BORDER, Math.max(1, dp(1f)), dp(12)));
        liveStatusBanner.setVisibility(View.GONE);
        liveStatusDot = new View(this);
        liveStatusDot.setBackground(Theme.circle(theme.GREEN, Color.TRANSPARENT, 0));
        LinearLayout.LayoutParams lsDotLp = new LinearLayout.LayoutParams(dp(6), dp(6));
        lsDotLp.rightMargin = dp(8);
        liveStatusBanner.addView(liveStatusDot, lsDotLp);
        liveStatusTextTv = UiWidgets.text(this, "Working", 12.5f, theme.INK, true);
        liveStatusTextTv.setSingleLine(true);
        liveStatusBanner.addView(liveStatusTextTv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        liveStatusSubTv = UiWidgets.text(this, "", 11.5f, theme.MUTED, false);
        liveStatusSubTv.setSingleLine(true);
        liveStatusSubTv.setEllipsize(TextUtils.TruncateAt.END);
        liveStatusSubTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams lssLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lssLp.leftMargin = dp(7);
        liveStatusBanner.addView(liveStatusSubTv, lssLp);
        liveStatusStopBtn = UiWidgets.text(this, "Stop", 12f, theme.STOPPED, true);
        liveStatusStopBtn.setPadding(dp(8), dp(3), dp(8), dp(3));
        liveStatusStopBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.STOPPED_BG, dp(7)));
        Spring.attachPressSpring(liveStatusStopBtn, 0.94f);
        liveStatusStopBtn.setOnClickListener(v -> {
            haptics.dismiss(v);
            triggerStopTurn();
        });
        liveStatusBanner.addView(liveStatusStopBtn);
        LinearLayout.LayoutParams lsbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lsbLp.leftMargin = dp(12);
        lsbLp.rightMargin = dp(12);
        lsbLp.bottomMargin = dp(4);
        chatBottomChrome.addView(liveStatusBanner, lsbLp);

        // Persisted Message Queue Dock matching checklist & surface cards
        queueDockCol = new LinearLayout(this);
        queueDockCol.setOrientation(LinearLayout.VERTICAL);
        queueDockCol.setPadding(dp(11), dp(8), dp(10), dp(8));
        queueDockCol.setBackground(Theme.rect(theme.SURFACE, theme.BORDER, Math.max(1, dp(1f)), dp(12)));
        queueDockCol.setVisibility(View.GONE);
        LinearLayout.LayoutParams qdLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qdLp.leftMargin = dp(12);
        qdLp.rightMargin = dp(12);
        qdLp.bottomMargin = dp(4);
        chatBottomChrome.addView(queueDockCol, qdLp);

        // Floating Refracting Liquid Glass Composer Capsule
        FrameLayout chatComposerWrap = new FrameLayout(this);
        chatComposerWrap.setElevation(dp(8));

        chatComposerLens = new LiquidGlassLensView(this);
        chatComposerLens.setSources(giBackdrop, chatScroll);
        chatComposerLens.setOptics(16, 16, 16, 16, initLensBlur, 22f, 4.6f,
            Theme.withAlpha(theme.GLASS_SHEET, theme.lightMode ? 190 : 142), theme.BLUE, theme.lightMode);
        chatComposerWrap.addView(chatComposerLens, matchFrame());

        composerCard = new LinearLayout(this);
        composerCard.setOrientation(LinearLayout.VERTICAL);
        composerCard.setPadding(dp(14), dp(10), dp(10), dp(8));
        composerCard.setBackgroundColor(Color.TRANSPARENT);
        chatComposerWrap.addView(composerCard, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ccLp.leftMargin = dp(12);
        ccLp.rightMargin = dp(12);
        ccLp.topMargin = dp(2);
        chatBottomChrome.addView(chatComposerWrap, ccLp);

        chatInput = new EditText(this);
        chatInput.setHintTextColor(theme.FAINT);
        chatInput.setTextColor(theme.INK);
        chatInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        chatInput.setMaxLines(5);
        chatInput.setBackgroundColor(Color.TRANSPARENT);
        chatInput.setPadding(dp(2), dp(2), dp(4), dp(8));
        chatInput.addTextChangedListener(MainIoAndExport.afterTextChanged(s -> {
            updateComposerSendVisual();
            updateAutocompleteMenu(s);
        }));
        composerCard.addView(chatInput, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        attachComposerSwipeDownHide(composerCard, chatInput);

        composerToolbar = new LinearLayout(this);
        LinearLayout toolbar = composerToolbar;
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setGravity(Gravity.CENTER_VERTICAL);
        composerCard.addView(toolbar);

        toolbar.addView(UiWidgets.framelessIconBtn(this, theme, "plus", theme.MUTED, 17, 30, v -> {
            haptics.tick(v);
            String cur = chatInput.getText().toString();
            if (cur.isEmpty()) {
                chatInput.setText("/");
                chatInput.setSelection(1);
            } else {
                chatInput.append(" @");
                chatInput.setSelection(chatInput.getText().length());
            }
        }));

        View chatAttachBtn = UiWidgets.framelessIconBtn(this, theme, "attach", theme.MUTED, 16, 30, v -> {
            haptics.tick(v);
            launchFilePicker();
        });
        chatAttachBtn.setOnLongClickListener(v -> {
            haptics.tick(v);
            sheets.showFilesBrowserSheet(openConvId != null ? openConvId : "_workspace");
            return true;
        });
        toolbar.addView(chatAttachBtn);

        // Explicit Composer Target Pill ("New chat" / "Reply here" / "Follow-up")
        composerTargetChip = UiWidgets.text(this, "", 11.5f, theme.BLUE_TEXT, true);
        composerTargetChip.setPadding(dp(8), dp(4), dp(8), dp(4));
        composerTargetChip.setBackground(Theme.rect(theme.BLUE_SUBTLE, Color.TRANSPARENT, 0, dp(7)));
        composerTargetChip.setClickable(true);
        Spring.attachPressSpring(composerTargetChip, 0.94f);
        composerTargetChip.setOnClickListener(v -> {
            haptics.tick(v);
            cycleComposerTarget();
        });
        LinearLayout.LayoutParams ctLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctLp.leftMargin = dp(4);
        toolbar.addView(composerTargetChip, ctLp);

        LinearLayout modelBtn = new LinearLayout(this);
        modelBtn.setOrientation(LinearLayout.HORIZONTAL);
        modelBtn.setGravity(Gravity.CENTER_VERTICAL);
        modelBtn.setPadding(dp(6), dp(5), dp(6), dp(5));
        modelBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(7)));
        modelBtn.setClickable(true);
        Spring.attachPressSpring(modelBtn, 0.95f);
        modelBtn.setOnClickListener(v -> {
            haptics.tick(v);
            sheets.showModelPicker(openConvId != null);
        });
        composerModelLabel = UiWidgets.text(this, selectedModelLabel, 12f, theme.MUTED, false);
        composerModelLabel.setSingleLine(true);
        composerModelLabel.setMaxWidth(dp(110));
        composerModelLabel.setEllipsize(TextUtils.TruncateAt.END);
        modelBtn.addView(composerModelLabel);
        ImageView mChev = new ImageView(this);
        mChev.setImageDrawable(new AgIcons("chevron_down", theme.FAINT).size(dp(12)));
        LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(dp(12), dp(12));
        mcLp.leftMargin = dp(3);
        modelBtn.addView(mChev, mcLp);
        LinearLayout.LayoutParams mbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mbLp.leftMargin = dp(4);
        toolbar.addView(modelBtn, mbLp);

        composerModeChipTv = UiWidgets.text(this, "Ask", 11f, theme.MUTED, true);
        composerModeChipTv.setPadding(dp(7), dp(4), dp(7), dp(4));
        composerModeChipTv.setClickable(true);
        Spring.attachPressSpring(composerModeChipTv, 0.94f);
        composerModeChipTv.setOnClickListener(v -> {
            haptics.tick(v);
            sheets.showProviderSettingsSheet(selectedProvider);
        });
        composerModeChipTv.setOnLongClickListener(v -> {
            toggleQuickYoloForActiveProvider();
            return true;
        });
        LinearLayout.LayoutParams cmcLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cmcLp.leftMargin = dp(4);
        toolbar.addView(composerModeChipTv, cmcLp);

        toolbar.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        toolbar.addView(UiWidgets.framelessIconBtn(this, theme, "mic", theme.MUTED, 16, 30, v -> {
            haptics.tick(v);
            launchVoiceDictation();
        }));

        composerSendBtn = new FrameLayout(this);
        composerSendBtn.setClickable(true);
        Spring.attachPressSpring(composerSendBtn, 0.88f);
        composerSendIcon = new ImageView(this);
        composerSendBtn.addView(composerSendIcon, new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER));
        composerSendBtn.setOnClickListener(v -> submitComposer());
        LinearLayout.LayoutParams sbLp2 = new LinearLayout.LayoutParams(dp(32), dp(32));
        sbLp2.leftMargin = dp(4);
        toolbar.addView(composerSendBtn, sbLp2);

        updateComposerTargetUi();
        updateComposerSendVisual();
        return screen;
    }

    private void refreshChatContextBar(double pct) {
        refreshChatContextBar(pct, false);
    }

    private void refreshChatContextBar(double pct, boolean working) {
        if (chatHeaderProgressLine != null) {
            chatHeaderProgressLine.setState(pct, working);
        }
    }

    private void cycleComposerTarget() {
        String next = "reply".equals(composerTarget) ? "new"
            : ("new".equals(composerTarget) ? "followup" : "reply");
        if (composerTargetChip != null) {
            Spring.flipSwap(composerTargetChip, () -> setComposerTarget(next));
        } else {
            setComposerTarget(next);
        }
    }

    private void updateComposerTargetUi() {
        boolean existingChat = (openConvId != null);
        if (composerTargetChip != null) {
            FlipAnimator.animateLayoutChange(composerToolbar,
                FlipAnimator.horizontalConfig(6f, getResources().getDisplayMetrics().density), () -> {
                    composerTargetChip.setVisibility(existingChat ? View.VISIBLE : View.GONE);
                    String label = "New chat";
                    int fg = theme.BLUE_TEXT;
                    int bg = theme.BLUE_SUBTLE;
                    if ("reply".equals(composerTarget)) {
                        label = "Reply here";
                        fg = theme.GREEN;
                        bg = theme.GREEN_BG;
                    } else if ("followup".equals(composerTarget)) {
                        label = "Follow-up";
                        fg = theme.MUTED;
                        bg = theme.CHIP_BG;
                    }
                    composerTargetChip.setText(label);
                    composerTargetChip.setTextColor(fg);
                    composerTargetChip.setBackground(Theme.rect(bg, Color.TRANSPARENT, 0, dp(7)));
                });
        }
        if (chatInput != null) {
            String curDs = activeTranscript != null ? activeTranscript.derivedState : "";
            boolean waitingNow = existingChat && "reply".equals(composerTarget)
                && ("waiting_input".equals(curDs) || "waiting_permission".equals(curDs) || "waiting_question".equals(curDs));
            boolean busyNow = existingChat && "reply".equals(composerTarget) && !waitingNow
                && activeTranscript != null && activeTranscript.conversation != null
                && activeTranscript.conversation.isRunning();
            boolean isDesktopCtx = activeTranscript != null && activeTranscript.conversation != null
                && !activeTranscript.conversation.isCodex() && !activeTranscript.conversation.isClaude()
                && !"acp".equalsIgnoreCase(activeTranscript.conversation.source);
            if (!existingChat || "new".equals(composerTarget)) {
                chatInput.setHint("Start a new chat (@ files, / actions)\u2026");
            } else if (waitingNow) {
                chatInput.setHint(isDesktopCtx
                    ? "Waiting for answer \u00b7 reply below or continue in ACP\u2026"
                    : "Approval or answer needed above\u2026");
            } else if (busyNow) {
                chatInput.setHint("Agent working \u00b7 message will queue automatically\u2026");
            } else if ("reply".equals(composerTarget)) {
                chatInput.setHint("Reply in this chat (@ files, / actions)\u2026");
            } else {
                chatInput.setHint("Start linked follow-up chat\u2026");
            }
        }
    }

    private void updateComposerSendVisual() {
        if (composerSendBtn == null || composerSendIcon == null || chatInput == null) return;
        boolean hasText = !chatInput.getText().toString().trim().isEmpty() || !draftAttachments.isEmpty();
        boolean activeNow = !sendingPrompt && hasText;
        boolean willQueue = inChatScreen && openConvId != null && "reply".equals(composerTarget)
            && activeTranscript != null
            && ((activeTranscript.conversation != null && activeTranscript.conversation.isRunning())
                || (activeTranscript.queue != null && !activeTranscript.queue.items.isEmpty() && activeTranscript.queue.paused));
        if (sendingPrompt) {
            composerSendBtn.setBackground(Theme.circle(theme.CHIP_BG, Color.TRANSPARENT, 0));
            composerSendIcon.setImageDrawable(new AgIcons("clock", theme.MUTED).size(dp(15)));
        } else if (hasText) {
            composerSendBtn.setBackground(Theme.circle(theme.SEND_BG, Color.TRANSPARENT, 0));
            composerSendIcon.setImageDrawable(new AgIcons(willQueue ? "clock" : "send_up", theme.SEND_FG).size(dp(16)));
            if (!lastComposerSendActive) Spring.pop(composerSendBtn, 0.84f);
        } else {
            composerSendBtn.setBackground(Theme.circle(theme.CHIP_BG, Color.TRANSPARENT, 0));
            composerSendIcon.setImageDrawable(new AgIcons("send_up", theme.FAINT).size(dp(16)));
        }
        lastComposerSendActive = activeNow;
    }

    private void updateAutocompleteMenu(String raw) {
        if (autocompleteBox == null) return;
        boolean wasVis = autocompleteBox.getVisibility() == View.VISIBLE;
        float dens = getResources().getDisplayMetrics().density;
        FlipAnimator.Snapshot snap = chatBottomChrome != null ? FlipAnimator.capture(chatBottomChrome) : null;
        autocompleteBox.removeAllViews();
        if (raw == null || raw.isEmpty()) {
            autocompleteBox.setVisibility(View.GONE);
            if (wasVis && snap != null) FlipAnimator.play(chatBottomChrome, snap, FlipAnimator.listConfig(8f, dens));
            return;
        }

        // "/" slash commands (merged with live provider & Claude SDK skills)
        if (raw.startsWith("/") && !raw.contains(" ")) {
            String q = raw.substring(1).toLowerCase(Locale.US);
            List<String[]> cmds = new ArrayList<>();
            if (openConvId != null && openConvId.equals(cachedCommandsConvId) && !cachedConvCommands.isEmpty()) {
                for (Models.SlashCommand sc : cachedConvCommands) {
                    String title = sc.slash + (sc.argumentHint.isEmpty() ? "" : (" " + sc.argumentHint));
                    cmds.add(new String[]{sc.slash, sc.description.isEmpty() ? title : sc.description});
                }
            } else {
                String[][] fallbackCmds = {
                    {"/queue", "Add prompt to persistent send queue"},
                    {"/steer", "Steer an active Codex turn immediately"},
                    {"/compact", "Compact conversation context on Codex / Claude"},
                    {"/review", "Run AI code review on uncommitted or branch changes"},
                    {"/revert", "Revert Codex thread before an earlier turn"},
                    {"/diff", "Open Git & Agent Diff Review sheet"},
                    {"/files", "Browse workspace and session files"},
                    {"/find", "Search inside this conversation"},
                    {"/model", "Switch provider, model, or continue in another agent"},
                    {"/usage", "Inspect quota limits and token usage"},
                    {"/btw", "Quick side question without derailing flow"}
                };
                Collections.addAll(cmds, fallbackCmds);
            }
            int shown = 0;
            for (final String[] c : cmds) {
                if (!q.isEmpty() && !c[0].toLowerCase(Locale.US).contains(q)
                        && !c[1].toLowerCase(Locale.US).contains(q)) continue;
                View r = acRow("code", c[0], c[1], v -> {
                    haptics.tick(v);
                    String txt = c[0] + " ";
                    chatInput.setText(txt);
                    chatInput.setSelection(txt.length());
                    autocompleteBox.setVisibility(View.GONE);
                });
                autocompleteBox.addView(r);
                if (++shown >= 7) break;
            }
            boolean nowVis = shown > 0;
            autocompleteBox.setVisibility(nowVis ? View.VISIBLE : View.GONE);
            if (wasVis != nowVis && snap != null) FlipAnimator.play(chatBottomChrome, snap, FlipAnimator.listConfig(8f, dens));
            return;
        }

        // "@" mention menu (workspace files + artifacts + recent chats)
        int at = raw.lastIndexOf('@');
        if (at >= 0 && (at == 0 || raw.charAt(at - 1) == ' ') && !raw.substring(at).contains(" ")) {
            final String prefix = raw.substring(0, at);
            final String q = raw.substring(at + 1).toLowerCase(Locale.US);

            if (openConvId != null && (!openConvId.equals(cachedFilesConvId)
                    || System.currentTimeMillis() - lastFilesFetchMs > 25_000L)) {
                lastFilesFetchMs = System.currentTimeMillis();
                final String targetId = openConvId;
                netExec.execute(() -> {
                    try {
                        ApiClient.FilesListing listing = api.listFiles(targetId, "");
                        main.post(() -> {
                            if (destroyed || !targetId.equals(openConvId)) return;
                            cachedFilesConvId = targetId;
                            cachedWorkspaceFiles.clear();
                            cachedWorkspaceFiles.addAll(listing.files);
                            if (chatInput != null) updateAutocompleteMenu(chatInput.getText().toString());
                        });
                    } catch (Exception e) {
                        Log.w("CybrRemote", "Autocomplete file list failed for " + targetId + ": " + e.getMessage());
                    }
                });
            }

            int shown = 0;
            for (final Models.FileEntry fe : cachedWorkspaceFiles) {
                if (!q.isEmpty() && !fe.relPath.toLowerCase(Locale.US).contains(q)
                        && !fe.name.toLowerCase(Locale.US).contains(q)) continue;
                View r = acRow("file", "@" + fe.name, fe.root + " \u00b7 " + fe.relPath, v -> {
                    haptics.tick(v);
                    String next = prefix + "`" + fe.path + "` ";
                    chatInput.setText(next);
                    chatInput.setSelection(next.length());
                    autocompleteBox.setVisibility(View.GONE);
                });
                autocompleteBox.addView(r);
                if (++shown >= 4) break;
            }

            if (activeTranscript != null && shown < 6) {
                for (final Models.ArtifactMeta am : activeTranscript.artifacts) {
                    if (!q.isEmpty() && !am.name.toLowerCase(Locale.US).contains(q)) continue;
                    View r = acRow("doc", am.name, "Artifact", v -> {
                        haptics.tick(v);
                        String next = prefix + "@" + am.name + " ";
                        chatInput.setText(next);
                        chatInput.setSelection(next.length());
                        autocompleteBox.setVisibility(View.GONE);
                    });
                    autocompleteBox.addView(r);
                    if (++shown >= 6) break;
                }
            }
            if (shown < 6) {
                for (final Models.ConversationItem conv : conversations) {
                    if (conv.id.equals(openConvId)) continue;
                    String title = conv.displayTitle();
                    if (!q.isEmpty() && !title.toLowerCase(Locale.US).contains(q)) continue;
                    View r = acRow("folder", title,
                        conv.projectId.isEmpty() ? "Conversation" : conv.projectId, v -> {
                            haptics.tick(v);
                            String next = prefix + "[Conversation: " + conv.displayTitle() + " (" + conv.id + ")] ";
                            chatInput.setText(next);
                            chatInput.setSelection(next.length());
                            autocompleteBox.setVisibility(View.GONE);
                        });
                    autocompleteBox.addView(r);
                    if (++shown >= 6) break;
                }
            }
            boolean nowVis = shown > 0;
            autocompleteBox.setVisibility(nowVis ? View.VISIBLE : View.GONE);
            if (wasVis != nowVis && snap != null) FlipAnimator.play(chatBottomChrome, snap, FlipAnimator.listConfig(8f, dens));
            return;
        }

        autocompleteBox.setVisibility(View.GONE);
        if (wasVis && snap != null) FlipAnimator.play(chatBottomChrome, snap, FlipAnimator.listConfig(8f, dens));
    }

    private View acRow(String iconName, String title, String desc, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(10), dp(9), dp(10), dp(9));
        row.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(8)));
        row.setClickable(true);
        Spring.attachPressSpring(row, 0.985f);
        row.setOnClickListener(onClick);

        ImageView iv = new ImageView(this);
        String resolvedIcon = "file".equals(iconName) ? "doc" : iconName;
        iv.setImageDrawable(new AgIcons(resolvedIcon, theme.BLUE_TEXT).size(dp(15)));
        row.addView(iv, new LinearLayout.LayoutParams(dp(15), dp(15)));

        TextView tTv = UiWidgets.text(this, title, 13f, theme.INK, true);
        tTv.setSingleLine(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.leftMargin = dp(9);
        row.addView(tTv, tLp);

        TextView dTv = UiWidgets.text(this, desc, 12f, theme.FAINT, false);
        dTv.setSingleLine(true);
        dTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dLp.leftMargin = dp(8);
        row.addView(dTv, dLp);
        return row;
    }

    // --------------------------------------------------- NAVIGATION & CANVAS ----

    private String currentDraftKey() {
        return openConvId != null ? openConvId : "__new__";
    }

    private void saveCurrentDraft() {
        if (chatInput == null) return;
        String t = chatInput.getText().toString();
        if (t.isEmpty()) draftTexts.remove(currentDraftKey());
        else draftTexts.put(currentDraftKey(), t);
    }

    private void restoreDraftForCurrent() {
        if (chatInput == null) return;
        String d = draftTexts.get(currentDraftKey());
        chatInput.setText(d != null ? d : "");
        if (d != null && !d.isEmpty()) chatInput.setSelection(d.length());
    }

    private void renderAttachmentStrip() {
        populateAttachmentStrip(attachStripScroll, attachStripCol, chatBottomChrome != null ? chatBottomChrome : chatScreen);
        populateAttachmentStrip(homeAttachStripScroll, homeAttachStripCol, homeBottomChrome != null ? homeBottomChrome : homeScreen);
        updateComposerSendVisual();
        updateHomeSendVisual();
    }

    private void updateDraftProgressVisuals(String draftId) {
        updateProgressInCol(attachStripCol, draftId);
        updateProgressInCol(homeAttachStripCol, draftId);
    }

    private void updateProgressInCol(LinearLayout col, String draftId) {
        if (col == null || draftId == null) return;
        for (int i = 0; i < col.getChildCount(); i++) {
            View child = col.getChildAt(i);
            Object tag = child.getTag();
            if (draftId.equals(tag) && i < draftAttachments.size()) {
                Models.AttachmentDraft d = draftAttachments.get(i);
                TextView sub = child.findViewWithTag("sub");
                View barFill = child.findViewWithTag("bar");
                if (sub != null && "uploading".equals(d.status)) {
                    sub.setText(d.progressPct > 0 ? ("Uploading " + d.progressPct + "%") : "Uploading\u2026");
                }
                if (barFill != null && barFill.getParent() instanceof View) {
                    int maxW = ((View) barFill.getParent()).getWidth();
                    if (maxW > 0) {
                        ViewGroup.LayoutParams lp = barFill.getLayoutParams();
                        lp.width = Math.max(dp(4), Math.round(maxW * Math.min(100, Math.max(4, d.progressPct)) / 100f));
                        barFill.setLayoutParams(lp);
                    }
                }
            }
        }
    }

    private void populateAttachmentStrip(HorizontalScrollView scroll, LinearLayout col, ViewGroup parentScreen) {
        if (scroll == null || col == null) return;
        float dens = getResources().getDisplayMetrics().density;
        boolean wasVis = scroll.getVisibility() == View.VISIBLE;
        boolean willVis = !draftAttachments.isEmpty();
        FlipAnimator.Snapshot parentSnap = (wasVis != willVis && parentScreen != null)
            ? FlipAnimator.capture(parentScreen) : null;
        FlipAnimator.Snapshot stripSnap = FlipAnimator.capture(col);

        col.removeAllViews();
        if (draftAttachments.isEmpty()) {
            scroll.setVisibility(View.GONE);
            if (parentSnap != null) {
                FlipAnimator.play(parentScreen, parentSnap, FlipAnimator.layoutConfig(8f, dens));
            }
            return;
        }
        scroll.setVisibility(View.VISIBLE);
        Map<String, Integer> seenCounts = new LinkedHashMap<>();
        for (int i = 0; i < draftAttachments.size(); i++) {
            final int idx = i;
            final Models.AttachmentDraft d = draftAttachments.get(i);
            String baseKey = (!d.id.isEmpty() ? d.id : d.name) + ":" + (d.isQuote ? d.quoteText.hashCode() : d.mimeType.hashCode());
            int occ = seenCounts.containsKey(baseKey) ? seenCounts.get(baseKey) + 1 : 0;
            seenCounts.put(baseKey, occ);

            boolean uploading = "uploading".equals(d.status);
            boolean failed = "failed".equals(d.status);
            int bgCol = failed ? Theme.withAlpha(theme.RED, 28) : theme.SURFACE_ALT;
            int bdCol = failed ? Theme.withAlpha(theme.RED, 110) : Color.TRANSPARENT;

            LinearLayout chipWrap = new LinearLayout(this);
            chipWrap.setOrientation(LinearLayout.VERTICAL);
            chipWrap.setBackground(Theme.rect(bgCol, bdCol, failed ? Math.max(1, dp(1)) : 0, dp(10)));
            chipWrap.setTag(d.id);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.rightMargin = dp(7);
            chipWrap.setLayoutParams(cLp);
            FlipAnimator.tag(chipWrap, "att:" + baseKey + ":" + occ);
            Spring.attachPressSpring(chipWrap, 0.96f);

            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(dp(7), dp(5), dp(6), dp(5));
            chipWrap.addView(chip);

            Bitmap thumb = !d.id.isEmpty() ? attachThumbs.get(d.id) : null;
            if (thumb != null && !thumb.isRecycled()) {
                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                iv.setImageBitmap(thumb);
                iv.setClipToOutline(true);
                iv.setBackground(Theme.rect(theme.SURFACE, Color.TRANSPARENT, 0, dp(6)));
                chip.addView(iv, new LinearLayout.LayoutParams(dp(26), dp(26)));
            } else {
                String ic = d.isQuote ? "quote" : (failed ? "alert" : (d.mimeType.startsWith("image/") ? "image" : "attach"));
                ImageView iv = new ImageView(this);
                iv.setImageDrawable(new AgIcons(ic, failed ? theme.RED : theme.BLUE_TEXT).size(dp(14)));
                LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(14), dp(14));
                iLp.leftMargin = dp(2);
                chip.addView(iv, iLp);
            }

            LinearLayout metaCol = new LinearLayout(this);
            metaCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mLp.leftMargin = dp(6);
            mLp.rightMargin = dp(4);
            chip.addView(metaCol, mLp);

            TextView tv = UiWidgets.text(this, d.name, 11.5f, theme.INK, true);
            tv.setSingleLine(true);
            tv.setMaxWidth(dp(145));
            tv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            metaCol.addView(tv);

            String subText = d.isQuote ? "Quoted snippet"
                : (uploading ? (d.progressPct > 0 ? ("Uploading " + d.progressPct + "%") : "Uploading\u2026")
                : (failed ? "Failed \u00b7 Tap to retry"
                : (d.sizeBytes > 0 ? Models.formatBytesCompact(d.sizeBytes) : "Attached")));
            TextView subTv = UiWidgets.text(this, subText, 9.5f,
                failed ? theme.RED : (uploading ? theme.BLUE_TEXT : theme.FAINT), failed || uploading);
            subTv.setTag("sub");
            subTv.setSingleLine(true);
            metaCol.addView(subTv);

            chipWrap.setOnClickListener(v -> {
                haptics.tick(v);
                if (failed) {
                    retryAttachmentDraft(d);
                } else if (!uploading && !d.isQuote && !d.path.isEmpty()) {
                    String previewConv = (openConvId != null && !openConvId.isEmpty()) ? openConvId : "_mobile_uploads";
                    sheets.showFilePreviewSheet(previewConv, d.path, d.name);
                }
            });

            ImageView rm = new ImageView(this);
            rm.setImageDrawable(new AgIcons("close", theme.FAINT).size(dp(12)));
            rm.setPadding(dp(4), dp(4), dp(4), dp(4));
            rm.setOnClickListener(v -> {
                haptics.tick(v);
                if (idx >= 0 && idx < draftAttachments.size()) {
                    Models.AttachmentDraft removed = draftAttachments.remove(idx);
                    if (!removed.id.isEmpty()) attachThumbs.remove(removed.id);
                    renderAttachmentStrip();
                }
            });
            chip.addView(rm);

            if (uploading) {
                FrameLayout barTrack = new FrameLayout(this);
                barTrack.setBackgroundColor(Theme.withAlpha(theme.BLUE, 35));
                LinearLayout.LayoutParams btLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
                chipWrap.addView(barTrack, btLp);

                View barFill = new View(this);
                barFill.setTag("bar");
                barFill.setBackgroundColor(theme.BLUE);
                barTrack.addView(barFill, new FrameLayout.LayoutParams(
                    Math.max(dp(12), dp((int) (1.2f * Math.max(10, d.progressPct)))),
                    ViewGroup.LayoutParams.MATCH_PARENT));
            }
            col.addView(chipWrap);
        }
        if (parentSnap != null) {
            FlipAnimator.play(parentScreen, parentSnap, FlipAnimator.layoutConfig(8f, dens));
        }
        FlipAnimator.play(col, stripSnap, FlipAnimator.horizontalConfig(12f, dens));
    }

    private void transitionToChat() {
        final int gen = ++screenTransGen;
        if (homeScreen != null) Spring.cancelAll(homeScreen);
        if (chatScreen != null) Spring.cancelAll(chatScreen);

        if (chatScreen != null) {
            float shift = (rootFrame != null && rootFrame.getWidth() > 0) ? rootFrame.getWidth() * 0.14f : dp(48);
            chatScreen.setVisibility(View.VISIBLE);
            chatScreen.setAlpha(0f);
            chatScreen.setTranslationX(shift);
            chatScreen.setScaleX(0.985f);
            chatScreen.setScaleY(0.985f);
            Spring.springAlpha(chatScreen, 1f, 760f, 36f, null);
            Spring.springTranslate(chatScreen, 0f, 0f, 780f, 36f);
            Spring.springScale(chatScreen, 1f, 780f, 36f);
            refreshChatBlurs();
        }
        if (homeScreen != null && homeScreen.getVisibility() == View.VISIBLE) {
            Spring.springTranslate(homeScreen, -dp(24), 0f, 780f, 38f);
            Spring.springAlpha(homeScreen, 0f, 820f, 38f, () -> {
                if (screenTransGen == gen && inChatScreen && homeScreen != null) {
                    homeScreen.setVisibility(View.GONE);
                    homeScreen.setTranslationX(0f);
                    homeScreen.setAlpha(1f);
                }
            });
        }
    }

    private void transitionToHome() {
        final int gen = ++screenTransGen;
        if (homeScreen != null) Spring.cancelAll(homeScreen);
        if (chatScreen != null) Spring.cancelAll(chatScreen);

        if (homeScreen != null) {
            homeScreen.setVisibility(View.VISIBLE);
            homeScreen.setAlpha(0f);
            homeScreen.setTranslationX(-dp(22));
            Spring.springAlpha(homeScreen, 1f, 760f, 36f, null);
            Spring.springTranslate(homeScreen, 0f, 0f, 780f, 36f);
            refreshHomeBlurs();
        }
        if (chatScreen != null && chatScreen.getVisibility() == View.VISIBLE) {
            float shift = (rootFrame != null && rootFrame.getWidth() > 0) ? rootFrame.getWidth() * 0.16f : dp(54);
            Spring.springTranslate(chatScreen, shift, 0f, 780f, 38f);
            Spring.springScale(chatScreen, 0.985f, 780f, 38f);
            Spring.springAlpha(chatScreen, 0f, 820f, 38f, () -> {
                if (screenTransGen == gen && !inChatScreen && chatScreen != null) {
                    chatScreen.setVisibility(View.GONE);
                    chatScreen.setTranslationX(0f);
                    chatScreen.setScaleX(1f);
                    chatScreen.setScaleY(1f);
                    chatScreen.setAlpha(1f);
                }
            });
        }
    }

    private void openNewChatCanvas() {
        saveCurrentDraft();
        openConvGen++;
        inChatScreen = true;
        openConvId = null;
        activeTranscript = null;
        lastRenderedSig = "";
        lastHeaderSig = "";
        lastChecklistSig = "";
        lastQuestionSig = "";
        cachedQuestionView = null;
        lastPermSig = "";
        cachedPermView = null;
        stoppedBannerView = null;
        loadEarlierView = null;
        wasOpenConvRunning = false;
        lastQueueDockSig = "";
        toggleChatFind(false, "");
        if (liveStatusBanner != null) liveStatusBanner.setVisibility(View.GONE);
        if (queueDockCol != null) queueDockCol.setVisibility(View.GONE);
        olderPrefixItems.clear();
        olderNextCursor = "";
        loadingOlderTurns = false;
        renderedTurnSigs.clear();
        renderedTurnViews.clear();
        oldestUnmountedIdx = -1;
        chunkScheduledGen = -1L;
        checklistExpanded = false;
        expandedActivitySteps.clear();
        expandedExploreGroups.clear();

        transitionToChat();
        applyPreferredModelForProvider(selectedProvider);
        if (chatStatusDot != null) chatStatusDot.setVisibility(View.GONE);
        if (chatStopBtn != null) chatStopBtn.setVisibility(View.GONE);
        if (chatTitleTv != null) chatTitleTv.setText("New Conversation");
        if (chatSubtitleTv != null) chatSubtitleTv.setVisibility(View.GONE);
        if (chatOverviewDot != null) chatOverviewDot.setVisibility(View.GONE);
        if (checklistHost != null) checklistHost.setVisibility(View.GONE);
        if (projectBarRow != null) projectBarRow.setVisibility(View.VISIBLE);
        if (projectBarLabel != null) {
            String wsTxt = (selectedWorkspace != null && !selectedWorkspace.isEmpty()) ? selectedWorkspace : selectedProject;
            projectBarLabel.setText(wsTxt);
        }
        syncComposerLabels();
        if (scrollDownBtn != null) scrollDownBtn.setVisibility(View.GONE);
        refreshChatContextBar(0.0);
        updateComposerTargetUi();
        restoreDraftForCurrent();

        renderEmptyChatCanvas();
        main.removeCallbacks(pollRunnable);
        main.postDelayed(pollRunnable, 3000L);
    }

    private void openConversation(Models.ConversationItem item) {
        if (item == null || item.id.isEmpty()) return;
        saveCurrentDraft();
        unreadFinishedIds.remove(item.id);
        turnSelectMode = false;
        selectedTurnIndices.clear();
        if (turnSelectBar != null) turnSelectBar.setVisibility(View.GONE);
        promptJumpCursor = -1;
        openConvGen++;
        inChatScreen = true;
        openConvId = item.id;
        manualModelConvId = "";
        activeTranscript = null;
        lastRenderedSig = "";
        lastHeaderSig = "";
        lastChecklistSig = "";
        lastQuestionSig = "";
        cachedQuestionView = null;
        lastPermSig = "";
        cachedPermView = null;
        stoppedBannerView = null;
        loadEarlierView = null;
        wasOpenConvRunning = false;
        lastQueueDockSig = "";
        toggleChatFind(false, "");
        if (liveStatusBanner != null) liveStatusBanner.setVisibility(View.GONE);
        if (queueDockCol != null) queueDockCol.setVisibility(View.GONE);
        olderPrefixItems.clear();
        olderNextCursor = "";
        loadingOlderTurns = false;
        renderedTurnSigs.clear();
        renderedTurnViews.clear();
        oldestUnmountedIdx = -1;
        chunkScheduledGen = -1L;
        checklistExpanded = false;
        expandedActivitySteps.clear();
        expandedExploreGroups.clear();

        fetchConversationCommands(item.id);
        startSseStream();
        transitionToChat();
        if (item.isCodex() || item.isClaude() || !item.provider.isEmpty()) {
            String p = item.isClaude() ? "claude" : (item.isCodex() ? "codex" : "gemini");
            boolean providerChanged = !p.equals(selectedProvider);
            if (providerChanged) {
                selectedProvider = p;
                prefs.edit().putString("selectedProvider", p).apply();
            }
            if (Models.isModelCompatibleWithProvider(item.activeModel, p) && !item.activeModel.contains("-tiered-")) {
                selectedModelId = item.activeModel;
                selectedModelLabel = formatCatalogOrHumanLabel(p, item.activeModel);
            } else if (providerChanged || !Models.isModelCompatibleWithProvider(selectedModelId, p) || selectedModelId.contains("-tiered-")) {
                applyPreferredModelForProvider(p);
            }
            selectedEffort = !item.effort.isEmpty() ? item.effort : prefs.getString("preferredEffort_" + p, "");
            selectedApprovalMode = !item.approvalMode.isEmpty()
                ? Models.normalizeApprovalMode(item.approvalMode)
                : getProviderApprovalMode(p);
        }
        syncComposerLabels();
        if (projectBarRow != null) projectBarRow.setVisibility(View.GONE);
        if (checklistHost != null) checklistHost.setVisibility(View.GONE);
        if (chatTitleTv != null) chatTitleTv.setText(item.displayTitle());
        updateChatHeaderState(item, null);
        updateComposerTargetUi();
        restoreDraftForCurrent();

        Models.TranscriptPayload warm = api.getCachedTranscript(item.id);
        if (warm != null) {
            activeTranscript = warm;
            renderTranscriptUI(warm, true);
            fetchTranscript(openConvId, false);
        } else {
            chatStreamCol.removeAllViews();
            chatStreamCol.addView(UiWidgets.text(this, "Loading conversation\u2026", 13.5f, theme.FAINT, false));
            fetchTranscript(openConvId, true);
        }
        main.removeCallbacks(pollRunnable);
        main.postDelayed(pollRunnable, 1400L);
    }

    private void closeChatToHome() {
        saveCurrentDraft();
        openConvGen++;
        inChatScreen = false;
        openConvId = null;
        manualModelConvId = "";
        activeTranscript = null;
        lastRenderedSig = "";
        lastHeaderSig = "";
        lastChecklistSig = "";
        lastQuestionSig = "";
        cachedQuestionView = null;
        lastPermSig = "";
        cachedPermView = null;
        stoppedBannerView = null;
        loadEarlierView = null;
        wasOpenConvRunning = false;
        lastQueueDockSig = "";
        toggleChatFind(false, "");
        if (liveStatusBanner != null) liveStatusBanner.setVisibility(View.GONE);
        if (queueDockCol != null) queueDockCol.setVisibility(View.GONE);
        olderPrefixItems.clear();
        olderNextCursor = "";
        loadingOlderTurns = false;
        renderedTurnSigs.clear();
        renderedTurnViews.clear();
        oldestUnmountedIdx = -1;
        chunkScheduledGen = -1L;
        hideKeyboard(chatInput);
        if (autocompleteBox != null) autocompleteBox.setVisibility(View.GONE);
        if (giBackdrop != null) {
            boolean anyRunning = false;
            for (Models.ConversationItem c : conversations) {
                if (!c.archived && c.isRunning()) { anyRunning = true; break; }
            }
            giBackdrop.setAgentActive(anyRunning);
        }
        transitionToHome();
        applyPreferredModelForProvider(selectedProvider);
        syncComposerLabels();
        sortConversationsList(conversations);
        updateHomeConnState();
        updateFilterStrip();
        renderHomeList();
        startSseStream();
        fetchConversations(false);
        main.removeCallbacks(pollRunnable);
        main.postDelayed(pollRunnable, anyHomeConversationActive() ? 1500L : 3500L);
    }

    private void updateChatHeaderState(Models.ConversationItem conv, Models.TranscriptPayload payload) {
        if (conv == null) return;
        String ds = payload != null ? payload.derivedState : conv.derivedState;
        String sl = payload != null ? payload.statusLabel : conv.statusLabel;
        String sd = payload != null ? payload.statusDetail : conv.statusDetail;
        boolean running = "running".equals(ds) || conv.isRunning();
        boolean stopped = "stopped".equals(ds);
        boolean waiting = "waiting_input".equals(ds) || "waiting_permission".equals(ds) || "waiting_question".equals(ds);
        double ctxPct = (payload != null && payload.context != null) ? payload.context.contextPct : conv.contextPct;
        String activeModelStr = (payload != null && payload.context != null && !payload.context.activeModel.isEmpty())
            ? payload.context.activeModel : conv.activeModel;
        long sinceMs = (payload != null && payload.activeSinceMs > 0L) ? payload.activeSinceMs : conv.activeSinceMs;
        int liveSec = (running && sinceMs > 0L) ? (int) Math.max(0L, (System.currentTimeMillis() - sinceMs) / 1000L) : 0;
        boolean hasBadge = payload != null && (!payload.artifacts.isEmpty() || !payload.filesChanged.isEmpty()
            || !payload.media.isEmpty() || !payload.subagents.isEmpty());

        if (giBackdrop != null && inChatScreen) {
            giBackdrop.setAgentActive(running);
        }
        String apprNorm = conv.approvalMode != null && !conv.approvalMode.isEmpty()
            ? Models.normalizeApprovalMode(conv.approvalMode) : "";
        String hSig = conv.provider + "|" + conv.source + "|" + activeModelStr + "|" + conv.effort + "|" + apprNorm + "|" + ds + "|" + sl + "|" + sd + "|" + (running ? liveSec : 0) + "|" + stoppingTurn + "|" + Math.round(ctxPct) + "|" + hasBadge;
        if (hSig.equals(lastHeaderSig)) {
            refreshLiveStatusUi(conv, payload);
            renderBottomLiveAndQueue(conv, payload);
            return;
        }
        lastHeaderSig = hSig;

        if (chatStatusDot != null) {
            chatStatusDot.setVisibility((running || stopped || waiting) ? View.VISIBLE : View.GONE);
            int c = running ? theme.GREEN : (stopped ? theme.STOPPED : theme.BLUE_TEXT);
            chatStatusDot.setBackground(Theme.circle(c, Color.TRANSPARENT, 0));
        }
        if (chatStopBtn != null) {
            chatStopBtn.setVisibility(running && !stoppingTurn && conv.canStop ? View.VISIBLE : View.GONE);
        }
        if (chatSubtitleTv != null) {
            StringBuilder sb = new StringBuilder();
            if (conv.isCodex()) sb.append("Codex");
            else if (conv.isClaude()) sb.append("Claude");
            else if ("acp".equals(conv.source)) sb.append("ACP");
            if (activeModelStr != null && !activeModelStr.isEmpty()) {
                if (sb.length() > 0) sb.append(" \u00b7 ");
                sb.append(Models.formatModelHuman(activeModelStr));
            }
            if (conv.effort != null && !conv.effort.isEmpty() && (conv.isCodex() || conv.isClaude() || "acp".equals(conv.source))) {
                sb.append(" (").append(conv.effort).append(')');
            }
            if (!apprNorm.isEmpty() && !"ask".equals(apprNorm)) {
                if (sb.length() > 0) sb.append(" \u00b7 ");
                sb.append("yolo".equals(apprNorm) ? "\u26A1 YOLO" : Models.approvalModeShortLabel(apprNorm));
            }
            if (!sl.isEmpty() && !"Ready".equalsIgnoreCase(sl) && !"Completed".equalsIgnoreCase(sl)) {
                if (sb.length() > 0) sb.append(" \u00b7 ");
                sb.append(running && liveSec > 0 ? (sl + " " + liveSec + "s") : sl);
            }
            if (!sd.isEmpty() && !sd.equals(sl)) {
                if (sb.length() > 0) sb.append(" \u00b7 ");
                sb.append(sd);
            }
            if (ctxPct > 0) {
                if (sb.length() > 0) sb.append(" \u00b7 ");
                sb.append(String.format(Locale.US, "%.0f%% ctx", ctxPct));
            }
            if (sb.length() > 0) {
                chatSubtitleTv.setVisibility(View.VISIBLE);
                chatSubtitleTv.setText(sb.toString());
                chatSubtitleTv.setTextColor(running ? theme.GREEN : (stopped ? theme.STOPPED : (waiting ? theme.BLUE_TEXT : theme.MUTED)));
            } else {
                chatSubtitleTv.setVisibility(View.GONE);
            }
            refreshChatContextBar(ctxPct, running);
        }
        if (chatOverviewDot != null && payload != null) {
            boolean wasDot = chatOverviewDot.getVisibility() == View.VISIBLE;
            chatOverviewDot.setVisibility(hasBadge ? View.VISIBLE : View.GONE);
            if (hasBadge && !wasDot) Spring.pop(chatOverviewDot, 0.2f);
        }
        refreshLiveStatusUi(conv, payload);
        renderBottomLiveAndQueue(conv, payload);
    }

    private void refreshLiveStatusUi(Models.ConversationItem conv, Models.TranscriptPayload payload) {
        if (conv == null || liveStatusBanner == null) return;
        String ds = payload != null ? payload.derivedState : conv.derivedState;
        boolean waiting = "waiting_input".equals(ds) || "waiting_permission".equals(ds) || "waiting_question".equals(ds);
        boolean stopping = "stopping".equals(ds);
        boolean running = !waiting && !stopping
            && ("running".equals(ds) || conv.isRunning() || (payload != null && payload.isWorking));
        long sinceMs = (payload != null && payload.activeSinceMs > 0L) ? payload.activeSinceMs : conv.activeSinceMs;
        int sec = (running && sinceMs > 0L) ? (int) Math.max(0L, (System.currentTimeMillis() - sinceMs) / 1000L) : 0;

        if (running || waiting || stopping) {
            int dotCol = running ? theme.GREEN : (waiting ? theme.BLUE_TEXT : theme.AMBER);
            liveStatusDot.setBackground(Theme.circle(dotCol, Color.TRANSPARENT, 0));
            String title = running ? (sec > 0 ? "Working \u00b7 " + sec + "s" : "Working")
                : (stopping ? "Stopping\u2026"
                : (!conv.statusLabel.isEmpty() ? conv.statusLabel : "Waiting"));
            liveStatusTextTv.setText(title);
            liveStatusTextTv.setTextColor(running ? theme.INK : dotCol);
            String focus = (payload != null && !payload.latestFocus.isEmpty()) ? payload.latestFocus : conv.currentFocus;
            if (focus != null && !focus.trim().isEmpty()) {
                liveStatusSubTv.setText(focus.trim());
                liveStatusSubTv.setVisibility(View.VISIBLE);
            } else {
                liveStatusSubTv.setVisibility(View.GONE);
            }
            if (liveStatusStopBtn != null) {
                liveStatusStopBtn.setVisibility((running || waiting) && !stoppingTurn && conv.canStop ? View.VISIBLE : View.GONE);
            }
            liveStatusBanner.setVisibility(View.VISIBLE);
        } else {
            liveStatusBanner.setVisibility(View.GONE);
        }
    }

    private void renderBottomLiveAndQueue(final Models.ConversationItem conv, final Models.TranscriptPayload payload) {
        if (queueDockCol == null) return;
        final String convId = conv != null ? conv.id : openConvId;
        final Models.QueueState qs = payload != null && payload.queue != null ? payload.queue : new Models.QueueState();
        if (convId == null || qs.items.isEmpty()) {
            lastQueueDockSig = "";
            queueDockCol.setVisibility(View.GONE);
            queueDockCol.removeAllViews();
            updateComposerTargetUi();
            updateComposerSendVisual();
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(convId).append('|').append(qs.paused).append('|').append(qs.items.size());
        for (Models.QueuedMessage m : qs.items) {
            sb.append('|').append(m.id).append(':').append(m.text.hashCode()).append(':').append(m.mode);
        }
        String qSig = sb.toString();
        if (qSig.equals(lastQueueDockSig)) return;
        lastQueueDockSig = qSig;

        queueDockCol.removeAllViews();
        queueDockCol.setVisibility(View.VISIBLE);

        final boolean supportsSteer = conv != null && conv.isCodex() && conv.isRunning();
        LinearLayout hdr = new LinearLayout(this);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(0, 0, 0, dp(4));

        ImageView qIc = new ImageView(this);
        qIc.setImageDrawable(new AgIcons("clock", qs.paused ? theme.AMBER : theme.MUTED).size(dp(13)));
        LinearLayout.LayoutParams qiLp = new LinearLayout.LayoutParams(dp(13), dp(13));
        qiLp.rightMargin = dp(7);
        hdr.addView(qIc, qiLp);

        String qTitle = qs.paused ? ("Queue paused \u00b7 " + qs.items.size()) : ("Queued \u00b7 " + qs.items.size());
        TextView hdrTv = UiWidgets.text(this, qTitle, 12f, qs.paused ? theme.AMBER : theme.INK, true);
        hdr.addView(hdrTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView pauseBtn = UiWidgets.text(this, qs.paused ? "Resume" : "Pause", 11.5f,
            qs.paused ? theme.BLUE_TEXT : theme.MUTED, true);
        pauseBtn.setPadding(dp(7), dp(3), dp(7), dp(3));
        pauseBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(6)));
        Spring.attachPressSpring(pauseBtn, 0.94f);
        pauseBtn.setOnClickListener(v -> {
            haptics.tick(v);
            toggleQueuePaused(convId, !qs.paused);
        });
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pbLp.rightMargin = dp(2);
        hdr.addView(pauseBtn, pbLp);

        hdr.addView(UiWidgets.framelessIconBtn(this, theme, "close", theme.FAINT, 13, 24, v -> {
            haptics.dismiss(v);
            clearQueueForConv(convId);
        }));
        queueDockCol.addView(hdr);

        for (int i = 0; i < qs.items.size(); i++) {
            final int idx = i;
            final Models.QueuedMessage qm = qs.items.get(i);
            queueDockCol.addView(UiWidgets.hairline(this, theme, 0));

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(5), 0, dp(4));

            TextView idxTv = UiWidgets.text(this, (idx + 1) + ".", 11.5f, theme.FAINT, true);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            iLp.rightMargin = dp(6);
            row.addView(idxTv, iLp);

            TextView msgTv = UiWidgets.text(this, qm.text, 12.5f, theme.INK, false);
            msgTv.setSingleLine(true);
            msgTv.setEllipsize(TextUtils.TruncateAt.END);
            msgTv.setClickable(true);
            msgTv.setOnClickListener(v -> {
                haptics.tick(v);
                sheets.showEditQueuedSheet(qm, supportsSteer, new SheetsController.QueuedEditCallback() {
                    @Override public void onSave(String newText) { updateQueuedText(convId, qm.id, newText); }
                    @Override public void onSendNow(String mode) { sendQueuedNow(convId, qm.id, mode); }
                });
            });
            row.addView(msgTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (idx > 0) {
                row.addView(UiWidgets.framelessIconBtn(this, theme, "chevron_up", theme.MUTED, 13, 24, v -> {
                    haptics.tick(v);
                    moveQueuedItemUp(convId, qm.id);
                }));
            }

            TextView nowBtn = UiWidgets.text(this, supportsSteer ? "Steer" : "Send", 11.5f, theme.BLUE_TEXT, true);
            nowBtn.setPadding(dp(7), dp(3), dp(7), dp(3));
            nowBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, dp(6)));
            Spring.attachPressSpring(nowBtn, 0.94f);
            nowBtn.setOnClickListener(v -> {
                haptics.confirm(v);
                sendQueuedNow(convId, qm.id, supportsSteer ? "steer" : "send_now");
            });
            LinearLayout.LayoutParams nbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nbLp.leftMargin = dp(2);
            nbLp.rightMargin = dp(2);
            row.addView(nowBtn, nbLp);

            row.addView(UiWidgets.framelessIconBtn(this, theme, "close", theme.FAINT, 12, 22, v -> {
                haptics.tick(v);
                removeQueuedItem(convId, qm.id);
            }));

            queueDockCol.addView(row);
        }
        updateComposerTargetUi();
        updateComposerSendVisual();
    }

    private void toggleChatFind(boolean show, String initialQuery) {
        if (chatFindBar == null || chatFindInput == null) return;
        if (show) {
            chatFindBar.setVisibility(View.VISIBLE);
            if (initialQuery != null && !initialQuery.isEmpty()) {
                chatFindInput.setText(initialQuery);
                chatFindInput.setSelection(initialQuery.length());
            } else {
                chatFindInput.requestFocus();
                showKeyboard(chatFindInput);
                performChatFind(chatFindInput.getText().toString());
            }
        } else {
            chatFindQuery = "";
            chatFindMatchIndices.clear();
            chatFindCursor = 0;
            if (chatFindCountTv != null) chatFindCountTv.setText("");
            hideKeyboard(chatFindInput);
            chatFindBar.setVisibility(View.GONE);
        }
        if (chatTopChrome != null) chatTopChrome.post(this::syncChatScrollPadding);
    }

    private void performChatFind(String rawQuery) {
        chatFindQuery = rawQuery != null ? rawQuery.trim() : "";
        chatFindMatchIndices.clear();
        chatFindCursor = 0;
        if (activeTranscript == null || chatFindQuery.isEmpty()) {
            if (chatFindCountTv != null) chatFindCountTv.setText("");
            return;
        }
        String needle = chatFindQuery.toLowerCase(Locale.US);
        for (int i = 0; i < activeTranscript.items.size(); i++) {
            Models.TimelineItem it = activeTranscript.items.get(i);
            boolean hit = it.text != null && it.text.toLowerCase(Locale.US).contains(needle);
            if (!hit && it.activity != null) {
                for (String th : it.activity.thoughts) {
                    if (th != null && th.toLowerCase(Locale.US).contains(needle)) { hit = true; break; }
                }
                if (!hit) {
                    for (Models.ToolCallItem step : it.activity.steps) {
                        if ((step.summary != null && step.summary.toLowerCase(Locale.US).contains(needle))
                                || (step.output != null && step.output.toLowerCase(Locale.US).contains(needle))) {
                            hit = true;
                            break;
                        }
                    }
                }
            }
            if (hit) chatFindMatchIndices.add(i);
        }
        if (chatFindMatchIndices.isEmpty()) {
            if (chatFindCountTv != null) chatFindCountTv.setText("0/0");
            return;
        }
        chatFindCursor = chatFindMatchIndices.size() - 1;
        scrollToChatFindMatch();
    }

    private void jumpChatFind(int delta) {
        if (chatFindMatchIndices.isEmpty()) return;
        chatFindCursor = (chatFindCursor + delta + chatFindMatchIndices.size()) % chatFindMatchIndices.size();
        scrollToChatFindMatch();
    }

    private void scrollToChatFindMatch() {
        if (chatFindMatchIndices.isEmpty()) return;
        if (chatFindCountTv != null) {
            chatFindCountTv.setText((chatFindCursor + 1) + "/" + chatFindMatchIndices.size());
        }
        int itemIdx = chatFindMatchIndices.get(chatFindCursor);
        if (itemIdx >= 0 && itemIdx < renderedTurnViews.size() && chatScroll != null) {
            View v = renderedTurnViews.get(itemIdx);
            if (v != null && v.getParent() != null) {
                chatScroll.smoothScrollTo(0, Math.max(0, v.getTop() - dp(80)));
                Spring.pop(v, 0.985f);
            } else {
                chatScroll.smoothScrollTo(0, 0);
                toast("Match in earlier turn (" + (chatFindCursor + 1) + "/" + chatFindMatchIndices.size() + ")");
            }
        }
    }

    private void renderEmptyChatCanvas() {
        if (chatStreamCol == null) return;
        chatStreamCol.removeAllViews();

        LinearLayout center = new LinearLayout(this);
        center.setOrientation(LinearLayout.VERTICAL);
        center.setGravity(Gravity.CENTER_HORIZONTAL);
        center.setClipChildren(false);
        center.setPadding(dp(12), dp(54), dp(12), dp(24));

        ImageView mark = new ImageView(this);
        mark.setImageDrawable(new AgIcons("brand", theme.FAINT).size(dp(38)));
        center.addView(mark, new LinearLayout.LayoutParams(dp(38), dp(38)));

        TextView hi = UiWidgets.text(this, "What are we building?", 19f, theme.INK, true);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = dp(14);
        hLp.bottomMargin = dp(24);
        center.addView(hi, hLp);

        String[][] starters = {
            {"Check workspace status", "Check git status across active projects and summarize uncommitted changes."},
            {"Run tests & diagnose", "Run the test suite in the current project and explain any failures."},
            {"Review recent changes", "Review the most recent commits and edits for bugs or regressions."}
        };
        for (final String[] st : starters) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(11), dp(12), dp(11));
            row.setBackground(Theme.hoverBorderedBg(theme.SURFACE_ALT, theme.SURFACE_HOVER,
                theme.BORDER, Math.max(1, dp(1)), dp(10)));
            row.setClickable(true);
            Spring.attachPressSpring(row, 0.975f);
            row.setOnClickListener(v -> {
                haptics.tick(v);
                chatInput.setText(st[1]);
                chatInput.setSelection(st[1].length());
                chatInput.requestFocus();
            });
            row.addView(UiWidgets.text(this, st[0], 13.5f, theme.MUTED, false),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            ImageView ch = new ImageView(this);
            ch.setImageDrawable(new AgIcons("chevron_right", theme.FAINT).size(dp(14)));
            row.addView(ch, new LinearLayout.LayoutParams(dp(14), dp(14)));

            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.bottomMargin = dp(8);
            center.addView(row, rLp);
        }

        chatStreamCol.addView(center);
        FlipAnimator.staggerIn(center, 18, 0f, dp(12), 0.95f);
    }

    private void renderChecklistStrip(Models.TranscriptPayload payload) {
        if (checklistHost == null) return;
        StringBuilder chkSig = new StringBuilder();
        chkSig.append(checklistExpanded);
        if (payload != null) {
            chkSig.append('|').append(payload.activeSteps.size());
            for (Models.StepItem s : payload.activeSteps) {
                chkSig.append('|').append(s.status).append(':').append(s.title);
            }
        }
        String newChkSig = chkSig.toString();
        if (newChkSig.equals(lastChecklistSig)) return;
        lastChecklistSig = newChkSig;

        checklistHost.removeAllViews();
        if (payload == null || payload.activeSteps.isEmpty()) {
            checklistHost.setVisibility(View.GONE);
            return;
        }
        View strip = UiWidgets.buildChecklistStrip(this, theme, payload.activeSteps, checklistExpanded, v -> {
            haptics.tick(v);
            float d = getResources().getDisplayMetrics().density;
            ViewGroup host = chatBottomChrome != null ? chatBottomChrome : checklistHost;
            FlipAnimator.morph(host, () -> {
                checklistExpanded = !checklistExpanded;
                renderChecklistStrip(activeTranscript);
            }, FlipAnimator.listConfig(8f, d));
        });
        if (strip != null) {
            checklistHost.setVisibility(View.VISIBLE);
            checklistHost.addView(strip);
            Spring.pop(strip, 0.985f);
        } else {
            checklistHost.setVisibility(View.GONE);
        }
    }

    private void renderTranscriptUI(final Models.TranscriptPayload payload, boolean scrollOnInitial) {
        if (payload == null || chatStreamCol == null) return;
        final Models.ConversationItem conv = payload.conversation;
        final String convId = conv != null ? conv.id : (openConvId != null ? openConvId : "");
        if (conv != null) {
            if (chatTitleTv != null) chatTitleTv.setText(conv.displayTitle());
            updateChatHeaderState(conv, payload);
        }
        renderChecklistStrip(payload);
        renderBottomLiveAndQueue(conv, payload);

        boolean isWaitingState = "waiting_input".equals(payload.derivedState)
            || "waiting_permission".equals(payload.derivedState)
            || "waiting_question".equals(payload.derivedState);
        if (!isWaitingState && !convId.isEmpty()) {
            lastQuestionAnswerByConvId.remove(convId);
        }
        boolean isWorkingNow = !isWaitingState && !"stopping".equals(payload.derivedState)
            && ("running".equals(payload.derivedState) || payload.isWorking
            || (conv != null && conv.isRunning()));
        int itemCnt = payload.items.size();
        String tailSig = "";
        if (itemCnt > 0) {
            Models.TimelineItem tail = payload.items.get(itemCnt - 1);
            int stepCnt = tail.activity != null ? tail.activity.steps.size() : 0;
            String lastSt = stepCnt > 0 ? tail.activity.steps.get(stepCnt - 1).status : "";
            int lastOutHash = stepCnt > 0 && tail.activity.steps.get(stepCnt - 1).output != null
                ? tail.activity.steps.get(stepCnt - 1).output.hashCode() : 0;
            tailSig = tail.kind + ":" + tail.isLive + ":" + (tail.text != null ? tail.text.length() : 0)
                + ":" + stepCnt + ":" + lastSt + ":" + lastOutHash;
        }
        StringBuilder sig = new StringBuilder();
        sig.append(convId).append('|').append(payload.totalSteps).append('|')
           .append(itemCnt).append('|').append(isWorkingNow).append('|')
           .append(payload.derivedState).append('|')
           .append(payload.statusDetail).append('|')
           .append(payload.latestFocus).append('|')
           .append(tailSig).append('|')
           .append(payload.context != null ? payload.context.totalDurationSec : 0).append('|')
           .append(payload.backgroundTasks.size()).append('|')
           .append(payload.pendingPermissions.size()).append('|')
           .append(answeredQuestionSigs.size()).append('|')
           .append(lastQuestionAnswerByConvId.containsKey(convId) ? 1 : 0).append('|')
           .append(payload.media.size()).append('|')
           .append(payload.artifacts.size()).append('|')
           .append(payload.subagents.size()).append('|')
           .append(payload.queue != null ? payload.queue.items.size() : 0).append('|')
           .append(showThinking).append('|')
           .append(showTools).append('|')
           .append(expandedActivitySteps.toString()).append('|')
           .append(expandedExploreGroups.toString());
        String newSig = sig.toString();
        if (newSig.equals(lastRenderedSig)) return;

        boolean wasNearBottom = true;
        if (chatScroll != null && !scrollOnInitial) {
            int diff = chatStreamCol.getHeight() - (chatScroll.getScrollY() + chatScroll.getHeight());
            wasNearBottom = diff < dp(180);
        }
        lastRenderedSig = newSig;

        if (payload.items.isEmpty()) {
            renderedTurnSigs.clear();
            renderedTurnViews.clear();
            oldestUnmountedIdx = -1;
            chunkScheduledGen = -1L;
            lastQuestionSig = "";
            cachedQuestionView = null;
            lastPermSig = "";
            cachedPermView = null;
            stoppedBannerView = null;
            liveWorkingStreamRow = null;
            chatStreamCol.removeAllViews();
            if (isWorkingNow) {
                liveWorkingStreamRow = UiWidgets.buildTurnLiveIndicator(this, theme,
                    "Working", payload.latestFocus);
                chatStreamCol.addView(liveWorkingStreamRow);
            } else {
                chatStreamCol.addView(UiWidgets.text(this, "Waiting for agent response\u2026", 13.5f, theme.FAINT, false));
            }
            return;
        }

        // Remove non-interactive trailing banners temporarily; keep unchanged interactive cards attached to preserve focus/IME
        if (loadEarlierView != null && loadEarlierView.getParent() == chatStreamCol) {
            chatStreamCol.removeView(loadEarlierView);
        }
        if (stoppedBannerView != null && stoppedBannerView.getParent() == chatStreamCol) {
            chatStreamCol.removeView(stoppedBannerView);
        }
        if (takeoverBannerView != null && takeoverBannerView.getParent() == chatStreamCol) {
            chatStreamCol.removeView(takeoverBannerView);
        }
        if (liveWorkingStreamRow != null && liveWorkingStreamRow.getParent() == chatStreamCol) {
            chatStreamCol.removeView(liveWorkingStreamRow);
        }
        liveWorkingStreamRow = null;
        String cursorToLoad = !olderNextCursor.isEmpty() ? olderNextCursor : payload.nextCursor;
        boolean showOlderBtn = !cursorToLoad.isEmpty() && (payload.hasMoreOlder || !olderNextCursor.isEmpty());
        if (showOlderBtn) {
            final String curTok = cursorToLoad;
            loadEarlierView = UiWidgets.buildLoadEarlierPill(this, theme, v -> loadOlderTranscriptPage(convId, curTok));
            if (loadEarlierView instanceof TextView && loadingOlderTurns) {
                ((TextView) loadEarlierView).setText("Loading earlier turns\u2026");
            }
            chatStreamCol.addView(loadEarlierView, 0);
        } else {
            loadEarlierView = null;
        }
        if (renderedTurnViews.isEmpty() && chatStreamCol.getChildCount() > (loadEarlierView != null ? 1 : 0)) {
            if (cachedQuestionView != null && cachedQuestionView.getParent() == chatStreamCol) {
                chatStreamCol.removeView(cachedQuestionView);
            }
            if (cachedPermView != null && cachedPermView.getParent() == chatStreamCol) {
                chatStreamCol.removeView(cachedPermView);
            }
            chatStreamCol.removeAllViews();
            if (loadEarlierView != null) chatStreamCol.addView(loadEarlierView, 0);
        }

        final TurnRenderEnv env = createTurnRenderEnv(convId, conv, payload);
        final int lastAssistantIdx = env.lastAssistantIdx;
        final String lastUserText = env.lastUserText;

        // Prune excess trailing turn boxes if history shrank
        while (renderedTurnViews.size() > payload.items.size()) {
            int last = renderedTurnViews.size() - 1;
            View rem = renderedTurnViews.remove(last);
            renderedTurnSigs.remove(last);
            if (rem != null) chatStreamCol.removeView(rem);
        }
        if (oldestUnmountedIdx >= renderedTurnViews.size()) {
            oldestUnmountedIdx = renderedTurnViews.size() - 1;
        }

        int initialStart = 0;
        if (renderedTurnViews.isEmpty() && payload.items.size() > 8) {
            initialStart = payload.items.size() - 8;
            for (int k = 0; k < initialStart; k++) {
                renderedTurnViews.add(null);
                renderedTurnSigs.add("");
            }
            oldestUnmountedIdx = initialStart - 1;
        }

        // Incremental per-turn diffing: completed earlier turns & unmounted chunk slots stay untouched!
        for (int i = initialStart; i < payload.items.size(); i++) {
            if (i < renderedTurnViews.size() && renderedTurnViews.get(i) == null) {
                continue;
            }
            Models.TimelineItem item = payload.items.get(i);
            String tSig = computeTurnItemSignature(item, i == env.lastAssistantIdx, env.convIdle, payload.latestFocus, env.subagentMap);
            if (i < renderedTurnViews.size() && tSig.equals(renderedTurnSigs.get(i))) {
                continue;
            }

            LinearLayout turnBox = buildTurnBox(
                convId, item, i == env.lastAssistantIdx, env.convIdle,
                item.isLive ? payload.latestFocus : "", env.dens,
                env.toolListener, env.stepActionListener, env.artListener, env.richCb, env.quoteListener, env.toggleRefresh, env.subagentMap);

            if (i < renderedTurnViews.size()) {
                View old = renderedTurnViews.set(i, turnBox);
                renderedTurnSigs.set(i, tSig);
                int childIdx = chatStreamCol.indexOfChild(old);
                if (childIdx >= 0) {
                    chatStreamCol.removeViewAt(childIdx);
                    chatStreamCol.addView(turnBox, childIdx);
                } else {
                    chatStreamCol.addView(turnBox);
                }
            } else {
                renderedTurnViews.add(turnBox);
                renderedTurnSigs.add(tSig);
                int qChildIdx = cachedQuestionView != null ? chatStreamCol.indexOfChild(cachedQuestionView) : -1;
                int pChildIdx = cachedPermView != null ? chatStreamCol.indexOfChild(cachedPermView) : -1;
                int insertIdx = -1;
                if (qChildIdx >= 0) insertIdx = qChildIdx;
                if (pChildIdx >= 0 && (insertIdx < 0 || pChildIdx < insertIdx)) insertIdx = pChildIdx;
                if (insertIdx >= 0) {
                    chatStreamCol.addView(turnBox, insertIdx);
                } else {
                    chatStreamCol.addView(turnBox);
                }
                if (!scrollOnInitial) Spring.pop(turnBox, 0.985f);
            }
        }

        boolean overlayNewlyCreated = false;
        boolean hasPermCards = payload.pendingPermissions != null && !payload.pendingPermissions.isEmpty();

        // Interactive ask_question card on unanswered waiting_input turn (when not already covered by pendingPermissions)
        List<Models.QuestionSpec> pendingQs = null;
        int qStepIndex = -1;
        boolean hasLaterUserTurn = false;
        if (lastAssistantIdx >= 0) {
            for (int u = lastAssistantIdx + 1; u < payload.items.size(); u++) {
                if ("user".equals(payload.items.get(u).kind)) {
                    hasLaterUserTurn = true;
                    break;
                }
            }
        }
        if (!hasPermCards && !hasLaterUserTurn && lastAssistantIdx >= 0) {
            Models.TimelineItem lastTurn = payload.items.get(lastAssistantIdx);
            qStepIndex = lastTurn.stepIndex;
            if (lastTurn.activity != null) {
                for (int s = lastTurn.activity.steps.size() - 1; s >= 0; s--) {
                    Models.ToolCallItem tc = lastTurn.activity.steps.get(s);
                    if ("question".equals(tc.kind) && !tc.questions.isEmpty()) {
                        if ("waiting_input".equals(payload.derivedState)
                            || (!"DONE".equalsIgnoreCase(tc.status)
                                && !"ERROR".equalsIgnoreCase(tc.status)
                                && !"STOPPED".equalsIgnoreCase(tc.status))) {
                            pendingQs = tc.questions;
                        }
                        break;
                    }
                }
            }
        }
        final boolean isDesktopThread = conv != null && !conv.isCodex() && !conv.isClaude() && !"acp".equalsIgnoreCase(conv.source);
        String nextQuestionSig = (pendingQs != null && !pendingQs.isEmpty())
            ? (convId + ":" + qStepIndex + ":" + pendingQs.get(0).question + ":" + pendingQs.get(0).options.size() + ":" + (isDesktopThread ? "desk" : "nat"))
            : "";
        if (pendingQs != null && !pendingQs.isEmpty() && !answeredQuestionSigs.contains(nextQuestionSig)) {
            final String qSig = nextQuestionSig;
            final int qIdxForSubmit = qStepIndex;
            if (!qSig.equals(lastQuestionSig) || cachedQuestionView == null) {
                if (cachedQuestionView != null && cachedQuestionView.getParent() == chatStreamCol) {
                    chatStreamCol.removeView(cachedQuestionView);
                }
                lastQuestionSig = qSig;
                final Models.ConversationItem desktopConvRef = isDesktopThread ? conv : null;
                UiWidgets.QuestionSubmitListener acpTakeoverListener = isDesktopThread
                    ? (formattedAnswer, answersMap, cb) -> {
                        if (!qSig.isEmpty()) answeredQuestionSigs.add(qSig);
                        if (formattedAnswer != null && !formattedAnswer.trim().isEmpty()) {
                            lastQuestionAnswerByConvId.put(convId, formattedAnswer.trim());
                        }
                        lastRenderedSig = "";
                        onTakeoverInAcpWithPrompt(desktopConvRef, formattedAnswer, cb);
                    }
                    : null;
                cachedQuestionView = UiWidgets.buildQuestionCard(this, theme, pendingQs,
                    (formattedAnswer, answersMap, cb) -> submitQuestionCardAnswer(convId, qIdxForSubmit, qSig, formattedAnswer, answersMap, cb),
                    acpTakeoverListener, haptics);
                overlayNewlyCreated = true;
            }
            if (cachedQuestionView != null && cachedQuestionView.getParent() != chatStreamCol) {
                chatStreamCol.addView(cachedQuestionView);
            }
        } else {
            if (cachedQuestionView != null && cachedQuestionView.getParent() == chatStreamCol) {
                chatStreamCol.removeView(cachedQuestionView);
            }
            lastQuestionSig = "";
            cachedQuestionView = null;
        }

        // Interactive Approval / User Input card (ACP, Codex, Claude Code)
        if (hasPermCards) {
            Models.PermissionRequestItem perm = payload.pendingPermissions.get(0);
            String pSig = convId + ":" + perm.requestId + ":" + perm.kind + ":" + perm.title + ":"
                + perm.options.size() + ":" + perm.questions.size() + ":" + payload.pendingPermissions.size();
            if (!pSig.equals(lastPermSig) || cachedPermView == null) {
                if (cachedPermView != null && cachedPermView.getParent() == chatStreamCol) {
                    chatStreamCol.removeView(cachedPermView);
                }
                lastPermSig = pSig;
                cachedPermView = UiWidgets.buildPermissionCard(this, theme, perm,
                    (reqId, optId, cancelled, answers, cb) -> resolvePermissionCardAction(convId, reqId, optId, cancelled, answers, cb),
                    haptics);
                overlayNewlyCreated = true;
            }
            if (cachedPermView != null && cachedPermView.getParent() != chatStreamCol) {
                chatStreamCol.addView(cachedPermView);
            }
        } else {
            if (cachedPermView != null && cachedPermView.getParent() == chatStreamCol) {
                chatStreamCol.removeView(cachedPermView);
            }
            lastPermSig = "";
            cachedPermView = null;
        }

        // Inline live progress indicator when working/rendering and no live assistant turn is visible yet
        if (isWorkingNow) {
            Models.TimelineItem lastItem = payload.items.get(payload.items.size() - 1);
            boolean hasLiveCard = "assistant".equals(lastItem.kind) && lastItem.isLive
                && ((lastItem.text != null && !lastItem.text.trim().isEmpty())
                || (lastItem.activity != null && !lastItem.activity.steps.isEmpty()));
            if (!hasLiveCard) {
                liveWorkingStreamRow = UiWidgets.buildTurnLiveIndicator(this, theme,
                    "Working", payload.latestFocus);
                chatStreamCol.addView(liveWorkingStreamRow);
            }
        }

        // Clear Stopped Banner with 1-tap Continue / Retry
        if ("stopped".equals(payload.derivedState) && !convId.isEmpty()) {
            stoppedBannerView = UiWidgets.buildStoppedBanner(
                this, theme, payload.statusDetail,
                () -> sendDirectInCurrentChat(convId, "Continue from where you stopped and finish the remaining work."),
                () -> {
                    if (!lastUserText.isEmpty()) {
                        sendDirectInCurrentChat(convId, lastUserText);
                    } else {
                        sendDirectInCurrentChat(convId, "Retry the previous step.");
                    }
                }, haptics);
            chatStreamCol.addView(stoppedBannerView);
        } else {
            stoppedBannerView = null;
        }

        // Desktop Gemini stuck waiting on PC approval/popup: 1-tap promote into ACP
        boolean questionCleared = (pendingQs == null || pendingQs.isEmpty())
            || answeredQuestionSigs.contains(nextQuestionSig);
        boolean isDesktopWait = isDesktopThread
            && "waiting_input".equals(payload.derivedState) && !hasPermCards
            && questionCleared && !convId.isEmpty();
        if (isDesktopWait) {
            final Models.ConversationItem convRef = conv;
            final String queuedAnswer = lastQuestionAnswerByConvId.get(convId);
            takeoverBannerView = UiWidgets.buildDesktopTakeoverBanner(
                this, theme, payload.latestFocus, queuedAnswer,
                () -> onTakeoverInAcpWithPrompt(convRef, queuedAnswer, null), haptics);
            chatStreamCol.addView(takeoverBannerView);
        } else {
            takeoverBannerView = null;
        }

        if (scrollOnInitial || wasNearBottom || overlayNewlyCreated) {
            final boolean smooth = !scrollOnInitial;
            chatScroll.post(() -> {
                if (chatScroll == null) return;
                if (smooth && chatStreamCol != null) {
                    chatScroll.smoothScrollTo(0, Math.max(0, chatStreamCol.getBottom()));
                } else {
                    chatScroll.fullScroll(View.FOCUS_DOWN);
                }
                refreshChatBlurs();
            });
        } else {
            refreshChatBlurs();
        }
        if (oldestUnmountedIdx >= 0 && chunkScheduledGen != openConvGen) {
            chunkScheduledGen = openConvGen;
            scheduleOlderTurnChunk(convId, openConvGen, 28L);
        }
    }

    private static final class TurnRenderEnv {
        final float dens;
        final boolean convIdle;
        final int lastAssistantIdx;
        final String lastUserText;
        final Map<String, Models.SubagentItem> subagentMap;
        final UiWidgets.ToolClickListener toolListener;
        final UiWidgets.StepActionListener stepActionListener;
        final UiWidgets.ArtifactClickListener artListener;
        final MarkdownRenderer.RichCallbacks richCb;
        final UiWidgets.QuoteClickListener quoteListener;
        final Runnable toggleRefresh;

        TurnRenderEnv(float dens, boolean convIdle, int lastAssistantIdx, String lastUserText,
                      Map<String, Models.SubagentItem> subagentMap,
                      UiWidgets.ToolClickListener toolListener,
                      UiWidgets.StepActionListener stepActionListener,
                      UiWidgets.ArtifactClickListener artListener,
                      MarkdownRenderer.RichCallbacks richCb,
                      UiWidgets.QuoteClickListener quoteListener,
                      Runnable toggleRefresh) {
            this.dens = dens;
            this.convIdle = convIdle;
            this.lastAssistantIdx = lastAssistantIdx;
            this.lastUserText = lastUserText;
            this.subagentMap = subagentMap;
            this.toolListener = toolListener;
            this.stepActionListener = stepActionListener;
            this.artListener = artListener;
            this.richCb = richCb;
            this.quoteListener = quoteListener;
            this.toggleRefresh = toggleRefresh;
        }
    }

    private TurnRenderEnv createTurnRenderEnv(final String convId, Models.ConversationItem conv,
                                              final Models.TranscriptPayload payload) {
        final float dens = getResources().getDisplayMetrics().density;
        final boolean convIdle = conv == null || (!"running".equals(payload.derivedState) && !conv.isRunning());
        int lastAssistantIdx = -1;
        int lastUserIdx = -1;
        for (int i = payload.items.size() - 1; i >= 0; i--) {
            String k = payload.items.get(i).kind;
            if (lastAssistantIdx < 0 && "assistant".equals(k)) lastAssistantIdx = i;
            if (lastUserIdx < 0 && "user".equals(k)) lastUserIdx = i;
        }
        final String lastUserText = lastUserIdx >= 0 ? payload.items.get(lastUserIdx).text : "";

        Map<String, Models.SubagentItem> subagentMap = new HashMap<>();
        for (Models.SubagentItem sa : payload.subagents) {
            if (sa.id != null && !sa.id.isEmpty()) subagentMap.put(sa.id, sa);
        }

        UiWidgets.ToolClickListener toolListener = tool -> sheets.showToolInspector(convId, tool);
        UiWidgets.StepActionListener stepActionListener = new UiWidgets.StepActionListener() {
            @Override public void onMediaClick(List<Models.MediaItem> gallery, int index) {
                onOpenImageGallery(convId, gallery, index);
            }
            @Override public void onSubagentClick(String subagentConvId, String title) {
                Models.SubagentItem sa = new Models.SubagentItem();
                sa.id = subagentConvId;
                sa.role = title;
                onOpenSubagent(sa);
            }
        };
        UiWidgets.ArtifactClickListener artListener = new UiWidgets.ArtifactClickListener() {
            @Override public void onOpenArtifact(Models.ArtifactMeta artifact) {
                sheets.openArtifactSmart(convId, artifact);
            }
            @Override public void onProceedPlan(Models.ArtifactMeta artifact) {
                onProceedWithPlan(artifact);
            }
            @Override public void onRequestChangesPlan(Models.ArtifactMeta artifact) {
                sheets.showRequestChangesDialog(artifact);
            }
        };
        MarkdownRenderer.RichCallbacks richCb = new MarkdownRenderer.RichCallbacks() {
            @Override public void onImageClick(String urlOrPath, String title) {
                List<Models.MediaItem> all = payload.media;
                int found = -1;
                for (int k = 0; k < all.size(); k++) {
                    if (urlOrPath.equals(all.get(k).urlPath) || urlOrPath.contains(all.get(k).name)) {
                        found = k;
                        break;
                    }
                }
                if (found >= 0) {
                    onOpenImageGallery(convId, all, found);
                } else {
                    Models.MediaItem mi = new Models.MediaItem();
                    boolean isVid = MarkdownRenderer.looksLikeVideo(urlOrPath);
                    boolean isAud = !isVid && MarkdownRenderer.looksLikeAudio(urlOrPath);
                    mi.mediaKind = isVid ? "video" : (isAud ? "audio" : "image");
                    mi.mimeType = isVid ? "video/mp4" : (isAud ? "audio/mpeg" : "image/png");
                    mi.name = title != null && !title.isEmpty() ? title : (isVid ? "Video" : (isAud ? "Audio" : "Image"));
                    mi.urlPath = urlOrPath;
                    mi.thumbUrlPath = isVid ? MarkdownRenderer.resolveVideoThumbUrl(convId, urlOrPath) : "";
                    onOpenImageGallery(convId, Collections.singletonList(mi), 0);
                }
            }
            @Override public void onFileClick(String pathOrUrl, String title) {
                onOpenFilePreview(convId, pathOrUrl, title);
            }
            @Override public void onLinkClick(String url) {
                onOpenUrl(url);
            }
        };
        UiWidgets.QuoteClickListener quoteListener = (lbl, txt) -> onQuoteIntoComposer(lbl, txt);
        Runnable toggleRefresh = () -> {
            FlipAnimator.morph(chatStreamCol, () -> {
                lastRenderedSig = "";
                if (activeTranscript != null) renderTranscriptUI(activeTranscript, false);
            }, FlipAnimator.listConfig(8f, dens));
        };
        return new TurnRenderEnv(dens, convIdle, lastAssistantIdx, lastUserText, subagentMap,
            toolListener, stepActionListener, artListener, richCb, quoteListener, toggleRefresh);
    }

    private String computeTurnItemSignature(Models.TimelineItem item, boolean isLastAssistant,
                                            boolean convIdle, String latestFocus,
                                            Map<String, Models.SubagentItem> subagentMap) {
        boolean showProceedAny = false;
        for (Models.ArtifactMeta am : item.artifacts) {
            if (convIdle && isLastAssistant && "plan".equals(am.kind)) {
                showProceedAny = true;
                break;
            }
        }
        return computeTurnSignature(item, showProceedAny, item.isLive ? latestFocus : "", subagentMap);
    }

    private void scheduleOlderTurnChunk(final String convId, final long reqGen, long delayMs) {
        main.postDelayed(() -> {
            if (destroyed || reqGen != openConvGen || !convId.equals(openConvId)
                    || activeTranscript == null || chatStreamCol == null || chatScroll == null
                    || oldestUnmountedIdx < 0) {
                if (reqGen == chunkScheduledGen) chunkScheduledGen = -1L;
                return;
            }
            Models.TranscriptPayload p = activeTranscript;
            TurnRenderEnv env = createTurnRenderEnv(convId, p.conversation, p);
            if (oldestUnmountedIdx >= p.items.size()) {
                oldestUnmountedIdx = p.items.size() - 1;
            }
            if (oldestUnmountedIdx < 0) {
                chunkScheduledGen = -1L;
                refreshChatBlurs();
                return;
            }

            final int prevScrollY = chatScroll.getScrollY();
            final int prevColH = chatStreamCol.getHeight();
            int built = 0;
            while (oldestUnmountedIdx >= 0 && built < 2) {
                int idx = oldestUnmountedIdx--;
                if (idx >= renderedTurnViews.size() || renderedTurnViews.get(idx) != null) continue;
                Models.TimelineItem item = p.items.get(idx);
                String tSig = computeTurnItemSignature(item, idx == env.lastAssistantIdx, env.convIdle, p.latestFocus, env.subagentMap);
                LinearLayout turnBox = buildTurnBox(
                    convId, item, idx == env.lastAssistantIdx, env.convIdle,
                    item.isLive ? p.latestFocus : "", env.dens,
                    env.toolListener, env.stepActionListener, env.artListener, env.richCb, env.quoteListener, env.toggleRefresh, env.subagentMap);
                renderedTurnViews.set(idx, turnBox);
                renderedTurnSigs.set(idx, tSig);
                chatStreamCol.addView(turnBox, 0);
                built++;
            }

            if (built > 0 && prevColH > 0) {
                final ViewTreeObserver vto = chatScroll.getViewTreeObserver();
                vto.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
                    @Override
                    public boolean onPreDraw() {
                        ViewTreeObserver curVto = chatScroll.getViewTreeObserver();
                        if (curVto.isAlive()) curVto.removeOnPreDrawListener(this);
                        if (chatStreamCol != null) {
                            int deltaH = chatStreamCol.getHeight() - prevColH;
                            if (deltaH > 0) {
                                chatScroll.setScrollY(prevScrollY + deltaH);
                            }
                        }
                        return true;
                    }
                });
            }

            if (oldestUnmountedIdx >= 0) {
                scheduleOlderTurnChunk(convId, reqGen, 20L);
            } else {
                chunkScheduledGen = -1L;
                refreshChatBlurs();
            }
        }, delayMs);
    }

    private String computeTurnSignature(Models.TimelineItem item, boolean showProceed, String focusIfLive,
                                        Map<String, Models.SubagentItem> subagentMap) {
        StringBuilder sb = new StringBuilder();
        sb.append(item.stepIndex).append('|').append(item.kind).append('|')
          .append(item.text != null ? item.text.length() + ":" + item.text.hashCode() : "0").append('|')
          .append(item.isLive).append('|').append(item.wasStopped).append('|')
          .append(item.media.size()).append(':').append(item.media.isEmpty() ? 0 : item.media.get(0).urlPath.hashCode()).append('|')
          .append(item.artifacts.size()).append('|')
          .append(item.filesChanged.size()).append('|').append(showProceed).append('|')
          .append(focusIfLive).append('|').append(showThinking).append('|').append(showTools);
        if (item.activity != null) {
            int sCnt = item.activity.steps.size();
            String lastStatus = sCnt > 0 ? item.activity.steps.get(sCnt - 1).status : "";
            sb.append('|').append(item.activity.thoughts.size()).append('|').append(sCnt)
              .append('|').append(lastStatus).append('|').append(item.activity.durationSec);
            if (item.isLive) {
                for (Models.ToolCallItem st : item.activity.steps) {
                    if ("RUNNING".equalsIgnoreCase(st.status) || "DAEMON".equalsIgnoreCase(st.status)) {
                        sb.append('|').append(st.output != null ? st.output.hashCode() : 0);
                    }
                    if (subagentMap != null && !st.subagentConvId.isEmpty()) {
                        Models.SubagentItem sa = subagentMap.get(st.subagentConvId);
                        if (sa != null) {
                            sb.append('|').append(sa.derivedState).append(':').append(sa.focus).append(':').append(sa.stepCount);
                        }
                    }
                }
            }
        }
        sb.append('|').append(expandedActivitySteps.contains(item.stepIndex));
        if (expandedActivitySteps.contains(item.stepIndex) || item.isLive) {
            String prefix = item.stepIndex + ":";
            for (String ek : expandedExploreGroups) {
                if (ek.startsWith(prefix)) sb.append(',').append(ek);
            }
        }
        return sb.toString();
    }

    private LinearLayout buildTurnBox(String convId, Models.TimelineItem item, boolean isLastAssistant,
                                      boolean convIdle, String focus, float dens,
                                      UiWidgets.ToolClickListener toolListener,
                                      UiWidgets.StepActionListener stepActionListener,
                                      UiWidgets.ArtifactClickListener artListener,
                                      MarkdownRenderer.RichCallbacks richCb,
                                      UiWidgets.QuoteClickListener quoteListener,
                                      Runnable toggleRefresh,
                                      Map<String, Models.SubagentItem> subagentMap) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if ("user".equals(item.kind)) {
            View ub = UiWidgets.buildUserBubble(this, theme, item.text);
            Runnable openUserActions = () -> {
                if (turnSelectMode) {
                    toggleTurnSelection(item.stepIndex, box);
                    return;
                }
                Models.ConversationItem c = activeTranscript != null ? activeTranscript.conversation : null;
                sheets.showUserPromptActionsSheet(c, item.text);
            };
            ub.setOnClickListener(v -> {
                haptics.tick(v);
                openUserActions.run();
            });
            ub.setOnLongClickListener(v -> {
                haptics.confirm(v);
                openUserActions.run();
                return true;
            });
            box.addView(ub);
            if (!item.media.isEmpty()) {
                View userMediaStrip = UiWidgets.buildInlineMediaStrip(this, theme, api, convId,
                    item.media, 128, 90, stepActionListener, haptics);
                if (userMediaStrip != null) box.addView(userMediaStrip);
            }
            applyTurnSelectionHighlight(item.stepIndex, box);
            return box;
        }

        if (turnSelectMode) {
            box.setOnClickListener(v -> {
                haptics.tick(v);
                toggleTurnSelection(item.stepIndex, box);
            });
        }
        applyTurnSelectionHighlight(item.stepIndex, box);

        View actView = UiWidgets.buildTurnActivityView(
            this, theme, api, convId, item, focus,
            showThinking, showTools,
            expandedActivitySteps, expandedExploreGroups,
            toggleRefresh, toolListener, stepActionListener, haptics, subagentMap);
        if (actView != null) {
            box.addView(actView);
        }

        if (item.text != null && !item.text.isEmpty()) {
            LinearLayout mdHost = new LinearLayout(this);
            mdHost.setOrientation(LinearLayout.VERTICAL);
            MarkdownRenderer.renderInto(this, mdHost, convId, api, item.text, theme, dens, haptics, richCb);
            box.addView(mdHost);
        }

        if (!item.media.isEmpty()) {
            if (item.isLive) {
                for (Models.MediaItem mi : item.media) {
                    String mUrl = (mi.urlPath != null && !mi.urlPath.isEmpty())
                        ? mi.urlPath : MarkdownRenderer.resolveImageUrl(convId, mi.path);
                    api.invalidateBitmapUrl(mUrl);
                }
            }
            View turnMedia = UiWidgets.buildInlineMediaStrip(this, theme, api, convId,
                item.media, 128, 90, stepActionListener, haptics);
            if (turnMedia != null) box.addView(turnMedia);
        }

        for (Models.ArtifactMeta am : item.artifacts) {
            boolean showProceed = convIdle && isLastAssistant && "plan".equals(am.kind);
            box.addView(UiWidgets.buildArtifactCard(this, theme, am, showProceed, artListener, haptics));
        }

        if (!item.filesChanged.isEmpty()) {
            final List<Models.FileChangeItem> turnFiles = item.filesChanged;
            box.addView(UiWidgets.buildFilesChangedBar(this, theme, turnFiles,
                v -> sheets.showReviewChangesSheet(convId, turnFiles), haptics));
        }

        if (!item.isLive && item.text != null && !item.text.isEmpty()) {
            box.addView(UiWidgets.buildTurnFooter(this, theme, item.timestamp, item.text, quoteListener, haptics));
        }
        return box;
    }

    private void launchVoiceDictation() {
        try {
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to Antigravity");
            if (intent.resolveActivity(getPackageManager()) != null) {
                startActivityForResult(intent, REQ_VOICE);
            } else {
                toast("Voice dictation unavailable on this device");
            }
        } catch (Exception e) {
            toast("Voice dictation unavailable");
        }
    }

    private void launchFilePicker() {
        launchFilePickerForTarget(null, "", null);
    }

    private void launchFilePickerForTarget(String convId, String workspaceDir, Runnable onComplete) {
        try {
            pendingUploadConvId = convId;
            pendingUploadWorkspace = workspaceDir != null ? workspaceDir : "";
            pendingUploadCallback = onComplete;
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("*/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(i, REQ_ATTACH_FILE);
        } catch (Exception e) {
            pendingUploadCallback = null;
            toast("Cannot open file picker");
        }
    }

    private void handlePickedAttachmentUri(final Uri uri) {
        handlePickedAttachmentUri(uri, null, "", true, null);
    }

    private void handlePickedAttachmentUri(final Uri uri, final String targetConvOverride,
                                           final String workspaceOverride, final boolean intoComposer,
                                           final Runnable onDone) {
        final String fileName = MainIoAndExport.queryUriDisplayName(getContentResolver(), uri);
        final long knownSize = MainIoAndExport.queryUriSize(getContentResolver(), uri);
        if (knownSize > MAX_UPLOAD_BYTES) {
            toast(fileName + " exceeds 48 MB upload limit");
            if (onDone != null) main.post(onDone);
            return;
        }
        String detMime = getContentResolver().getType(uri);
        final String mime = (detMime != null && !detMime.isEmpty()) ? detMime : "application/octet-stream";
        final String convForUpload = (targetConvOverride != null)
            ? targetConvOverride
            : ((inChatScreen && openConvId != null && !"new".equals(composerTarget)) ? openConvId : null);

        final Models.AttachmentDraft draft = new Models.AttachmentDraft();
        draft.id = UUID.randomUUID().toString();
        draft.name = fileName;
        draft.mimeType = mime;
        draft.sizeBytes = Math.max(0L, knownSize);
        draft.localUri = uri.toString();
        draft.status = "uploading";
        draft.progressPct = 4;

        if (intoComposer) {
            draftAttachments.add(draft);
            if (!inChatScreen && homeScreen != null && homeInput != null) {
                homeInput.requestFocus();
            }
            renderAttachmentStrip();
        } else {
            toast("Uploading " + fileName + "\u2026");
        }

        if (mime.startsWith("image/")) {
            netExec.execute(() -> {
                Bitmap thumb = MainIoAndExport.decodeLocalThumb(getContentResolver(), uri);
                if (thumb != null) {
                    main.post(() -> {
                        if (!destroyed && draftAttachments.contains(draft)) {
                            attachThumbs.put(draft.id, thumb);
                            renderAttachmentStrip();
                        }
                    });
                }
            });
        }

        uploadDraftWorker(draft, uri, convForUpload, workspaceOverride, intoComposer, onDone);
    }

    private void retryAttachmentDraft(final Models.AttachmentDraft draft) {
        if (draft == null || draft.localUri == null || draft.localUri.isEmpty()) return;
        draft.status = "uploading";
        draft.progressPct = 4;
        draft.error = "";
        renderAttachmentStrip();
        final String convForUpload = (inChatScreen && openConvId != null && !"new".equals(composerTarget))
            ? openConvId : null;
        uploadDraftWorker(draft, Uri.parse(draft.localUri), convForUpload, "", true, null);
    }

    private void uploadDraftWorker(final Models.AttachmentDraft draft, final Uri uri, final String convForUpload,
                                   final String workspaceOverride, final boolean intoComposer, final Runnable onDone) {
        final long knownSize = draft.sizeBytes > 0 ? draft.sizeBytes : MainIoAndExport.queryUriSize(getContentResolver(), uri);
        netExec.execute(() -> {
            try {
                final Models.AttachmentDraft uploaded = api.uploadAttachmentStream(
                    convForUpload,
                    draft.name,
                    draft.mimeType,
                    workspaceOverride,
                    knownSize,
                    () -> getContentResolver().openInputStream(uri),
                    (sent, total) -> {
                        int pct = total > 0 ? (int) Math.min(99L, (sent * 100L) / total) : 50;
                        main.post(() -> {
                            if (destroyed || !intoComposer) return;
                            draft.progressPct = Math.max(5, pct);
                            updateDraftProgressVisuals(draft.id);
                        });
                    }
                );
                main.post(() -> {
                    if (destroyed) return;
                    draft.name = uploaded.name;
                    draft.path = uploaded.path;
                    draft.mimeType = uploaded.mimeType;
                    draft.sizeBytes = uploaded.sizeBytes;
                    draft.urlPath = uploaded.urlPath;
                    draft.thumbUrlPath = uploaded.thumbUrlPath;
                    draft.status = "ready";
                    draft.progressPct = 100;
                    draft.error = "";
                    if (intoComposer) {
                        renderAttachmentStrip();
                        maybeFlushPendingAutoSend();
                    } else {
                        toast("Uploaded " + uploaded.name);
                    }
                    haptics.confirm(rootFrame);
                    if (onDone != null) onDone.run();
                });
            } catch (Exception e) {
                main.post(() -> {
                    if (destroyed) return;
                    draft.status = "failed";
                    draft.error = e.getMessage() != null ? e.getMessage() : "Upload failed";
                    if (intoComposer) {
                        pendingAutoSend = null;
                        renderAttachmentStrip();
                    }
                    toast("Upload failed: " + draft.name);
                    if (onDone != null) onDone.run();
                });
            }
        });
    }

    private boolean hasUploadingAttachments() {
        for (Models.AttachmentDraft d : draftAttachments) {
            if ("uploading".equals(d.status)) return true;
        }
        return false;
    }

    private boolean hasFailedAttachments() {
        for (Models.AttachmentDraft d : draftAttachments) {
            if ("failed".equals(d.status)) return true;
        }
        return false;
    }

    private void maybeFlushPendingAutoSend() {
        if (pendingAutoSend != null && !hasUploadingAttachments()) {
            Runnable r = pendingAutoSend;
            pendingAutoSend = null;
            if (!hasFailedAttachments()) r.run();
        }
    }

    // --------------------------------------------------------- NETWORK CALLS ----

    private <T> void runBridgeCall(Callable<T> call, Consumer<T> onOk, Consumer<String> onErr) {
        MainIoAndExport.runAsync(netExec, main, call, () -> destroyed, onOk, onErr);
    }

    private <T> void runBridgeCall(Callable<T> call, Consumer<T> onOk, final String errPrefix) {
        MainIoAndExport.runAsync(netExec, main, call, () -> destroyed, onOk, msg -> toast(errPrefix + msg));
    }

    private List<Models.ConversationItem> conversationsCopyPendingOnly() {
        List<Models.ConversationItem> pending = new ArrayList<>();
        for (Models.ConversationItem c : conversations) {
            if (c != null && c.id != null && c.id.startsWith("_pending_")) {
                pending.add(c);
            }
        }
        return pending;
    }

    private void removeConversationById(String id) {
        if (id == null || id.isEmpty()) return;
        for (int i = conversations.size() - 1; i >= 0; i--) {
            Models.ConversationItem c = conversations.get(i);
            if (c != null && id.equals(c.id)) {
                conversations.remove(i);
            }
        }
    }

    private void upsertConversationTop(Models.ConversationItem item) {
        if (item == null || item.id == null || item.id.isEmpty()) return;
        removeConversationById(item.id);
        conversations.add(0, item);
        renderHomeList();
    }

    private Models.ConversationItem beginOptimisticNewChat(String displayPrompt, String promptText,
                                                           String prov, String mdl, String eff,
                                                           String appr, String proj) {
        String tempId = "_pending_" + UUID.randomUUID().toString();
        String nowIso = java.time.Instant.now().toString();
        String cleanTitle = (displayPrompt != null ? displayPrompt : "").trim().replaceAll("\\s+", " ");
        if (cleanTitle.length() > 72) cleanTitle = cleanTitle.substring(0, 72) + "\u2026";
        if (cleanTitle.isEmpty()) cleanTitle = "New Chat";

        Models.ConversationItem temp = new Models.ConversationItem();
        temp.id = tempId;
        temp.title = cleanTitle;
        temp.summary = promptText != null ? promptText : cleanTitle;
        temp.provider = prov != null ? prov : "gemini";
        temp.providerLabel = MainIoAndExport.providerDisplayName(temp.provider);
        temp.activeModel = mdl != null ? mdl : "";
        temp.effort = eff != null ? eff : "";
        temp.approvalMode = appr != null ? appr : "";
        temp.projectId = (proj != null && !"outside-of-project".equals(proj)) ? proj : "";
        temp.runState = "RUN_STATE_RUNNING";
        temp.derivedState = "running";
        temp.statusLabel = "Starting";
        temp.currentFocus = "Starting session\u2026";
        temp.isWorking = true;
        temp.createTime = nowIso;
        temp.updateTime = nowIso;
        temp.lastReplySnippet = cleanTitle;

        upsertConversationTop(temp);

        // Open conversation canvas immediately on frame 0 with the user's message visible
        saveCurrentDraft();
        openConvGen++;
        boolean alreadyInChat = inChatScreen;
        inChatScreen = true;
        openConvId = tempId;
        lastRenderedSig = "";
        lastHeaderSig = "";
        lastChecklistSig = "";
        lastQuestionSig = "";
        cachedQuestionView = null;
        lastPermSig = "";
        cachedPermView = null;
        stoppedBannerView = null;
        loadEarlierView = null;
        wasOpenConvRunning = true;
        lastQueueDockSig = "";
        olderPrefixItems.clear();
        olderNextCursor = "";
        loadingOlderTurns = false;
        renderedTurnSigs.clear();
        renderedTurnViews.clear();
        oldestUnmountedIdx = -1;
        chunkScheduledGen = -1L;

        Models.TranscriptPayload opt = new Models.TranscriptPayload();
        opt.conversation = temp;
        opt.isWorking = true;
        opt.derivedState = "running";
        opt.latestFocus = "Starting session\u2026";
        Models.TimelineItem uItem = new Models.TimelineItem();
        uItem.kind = "user";
        uItem.stepIndex = 0;
        uItem.text = promptText != null && !promptText.isEmpty() ? promptText : cleanTitle;
        uItem.timestamp = nowIso;
        opt.items.add(uItem);
        activeTranscript = opt;

        if (!alreadyInChat) {
            transitionToChat();
        }
        syncComposerLabels();
        if (projectBarRow != null) projectBarRow.setVisibility(View.GONE);
        if (checklistHost != null) checklistHost.setVisibility(View.GONE);
        if (chatTitleTv != null) chatTitleTv.setText(temp.displayTitle());
        updateChatHeaderState(temp, opt);
        updateComposerTargetUi();
        renderTranscriptUI(opt, true);
        return temp;
    }

    private void finishOptimisticNewChat(Models.ConversationItem temp, Models.ConversationItem created) {
        if (temp == null) return;
        removeConversationById(temp.id);
        if (created == null || created.id == null || created.id.isEmpty()) {
            renderHomeList();
            return;
        }
        if (created.title.isEmpty() && created.summary.isEmpty()) created.title = temp.title;
        if (created.provider.isEmpty()) created.provider = temp.provider;
        if (created.providerLabel.isEmpty()) created.providerLabel = temp.providerLabel;
        if (created.activeModel.isEmpty()) created.activeModel = temp.activeModel;
        if (created.updateTime.isEmpty()) created.updateTime = temp.updateTime;
        if ("idle".equals(created.derivedState)) {
            created.derivedState = "running";
            created.runState = "RUN_STATE_RUNNING";
            created.isWorking = true;
        }
        upsertConversationTop(created);
        recentLocalConvs.put(created.id, created);
        recentLocalConvExpiry.put(created.id, System.currentTimeMillis() + 6500L);
        if (activeTranscript != null && !activeTranscript.items.isEmpty()) {
            optimisticTurnConvId = created.id;
            optimisticTurnMinItems = activeTranscript.items.size();
            optimisticTurnUntilMs = System.currentTimeMillis() + 6500L;
        }

        if (inChatScreen && temp.id.equals(openConvId)) {
            openConvId = created.id;
            manualModelConvId = "";
            if (activeTranscript != null) {
                activeTranscript.conversation = created;
                updateChatHeaderState(created, activeTranscript);
            }
            if (chatTitleTv != null) chatTitleTv.setText(created.displayTitle());
            if ("new".equals(composerTarget) || "followup".equals(composerTarget)) setComposerTarget("reply");
            updateComposerTargetUi();
            startSseStream();
            fetchConversationCommands(created.id);
            fetchTranscript(created.id, true);
            main.removeCallbacks(pollRunnable);
            main.postDelayed(pollRunnable, 750L);
        }
        fetchConversations(false);
    }

    private void submitHomeQuickComposer() {
        if (sendingPrompt || homeInput == null) return;
        String raw = homeInput.getText().toString().trim();
        if (raw.isEmpty() && draftAttachments.isEmpty()) {
            openNewChatCanvas();
            return;
        }
        if (raw.equals("/btw") || raw.startsWith("/btw ")) {
            String q = raw.length() > 4 ? raw.substring(4).trim() : "";
            homeInput.setText("");
            hideKeyboard(homeInput);
            sheets.showBtwSheet(null, q);
            return;
        }
        if (hasFailedAttachments()) {
            haptics.dismiss(homeSendBtn);
            toast("Tap failed upload to retry or remove it");
            return;
        }
        if (hasUploadingAttachments()) {
            pendingAutoSend = this::submitHomeQuickComposer;
            toast("Waiting for upload to finish\u2026");
            return;
        }
        final String displayRaw = raw.isEmpty() ? "Inspect attached file(s)." : raw;
        final String prompt = MainIoAndExport.composeFinalPrompt(displayRaw, draftAttachments);
        final List<Models.AttachmentDraft> atts = new ArrayList<>(draftAttachments);
        final String prov = selectedProvider;
        final String mdl = selectedModelId;
        final String eff = selectedEffort;
        final String appr = selectedApprovalMode;
        final String ws = selectedWorkspace;
        final String mode = ("gemini".equals(prov) && "acp".equals(chatEngine)) ? "acp" : "";
        haptics.confirm(homeSendBtn);
        hideKeyboard(homeInput);

        homeInput.setText("");
        draftAttachments.clear();
        attachThumbs.clear();
        renderAttachmentStrip();
        sendingPrompt = true;
        updateHomeSendVisual();
        final Models.ConversationItem tempConv = beginOptimisticNewChat(displayRaw, prompt, prov, mdl, eff, appr, selectedProject);

        netExec.execute(() -> {
            try {
                final Models.ConversationItem created = api.createConversation(
                    "", selectedProject, ws, prov, mdl, eff, appr, prompt, atts, mode);
                main.post(() -> {
                    if (destroyed) return;
                    sendingPrompt = false;
                    updateHomeSendVisual();
                    haptics.connected(rootFrame);
                    finishOptimisticNewChat(tempConv, created);
                });
            } catch (Exception e) {
                main.post(() -> handleHomeQuickSendFailure(tempConv, displayRaw, e));
            }
        });
    }

    private void handleHomeQuickSendFailure(Models.ConversationItem tempConv, String displayRaw, Exception e) {
        sendingPrompt = false;
        updateHomeSendVisual();
        removeConversationById(tempConv.id);
        renderHomeList();
        if (inChatScreen && tempConv.id.equals(openConvId)) {
            closeChatToHome();
            if (homeInput != null && homeInput.getText().toString().isEmpty()) {
                homeInput.setText(displayRaw);
                homeInput.setSelection(displayRaw.length());
            }
        }
        toast("Send failed: " + e.getMessage());
    }

    private void dismissComposerSlashInput(boolean removeDraft) {
        if (removeDraft) draftTexts.remove(currentDraftKey());
        if (chatInput != null) chatInput.setText("");
        if (autocompleteBox != null) autocompleteBox.setVisibility(View.GONE);
        hideKeyboard(chatInput);
    }

    private boolean tryHandleComposerSlashCommand(String raw) {
        if (raw.equals("/btw") || raw.startsWith("/btw ")) {
            String q = raw.length() > 4 ? raw.substring(4).trim() : "";
            dismissComposerSlashInput(true);
            sheets.showBtwSheet(openConvId, q);
            return true;
        }
        if (raw.equals("/diff") || raw.equals("/git")) {
            dismissComposerSlashInput(false);
            if (openConvId != null) {
                List<Models.FileChangeItem> fc = activeTranscript != null ? activeTranscript.filesChanged : new ArrayList<>();
                sheets.showReviewChangesSheet(openConvId, fc);
            } else {
                toast("Open a conversation first");
            }
            return true;
        }
        if (raw.equals("/files")) {
            dismissComposerSlashInput(false);
            sheets.showFilesBrowserSheet(openConvId != null ? openConvId : "_workspace");
            return true;
        }
        if (raw.equals("/model")) {
            dismissComposerSlashInput(false);
            sheets.showModelPicker(openConvId != null);
            return true;
        }
        if (raw.equals("/usage")) {
            dismissComposerSlashInput(false);
            onOpenUsageSheet();
            return true;
        }
        if (raw.equals("/find") || raw.startsWith("/find ")) {
            String fq = raw.length() > 5 ? raw.substring(5).trim() : "";
            if (chatInput != null) chatInput.setText("");
            if (autocompleteBox != null) autocompleteBox.setVisibility(View.GONE);
            toggleChatFind(true, fq);
            return true;
        }
        if (openConvId != null && (raw.equals("/revert") || raw.startsWith("/revert "))) {
            dismissComposerSlashInput(true);
            if (openConvId.startsWith("provider:native:codex:")) {
                sheets.showRevertTurnSheet(openConvId);
            } else {
                toast("/revert is supported on Codex threads");
            }
            return true;
        }
        if (openConvId != null && (raw.equals("/compact") || raw.equals("/review") || raw.startsWith("/review "))) {
            String cmd = raw.startsWith("/review") ? "review" : "compact";
            String cArgs = (cmd.equals("review") && raw.length() > 7) ? raw.substring(7).trim() : "";
            dismissComposerSlashInput(true);
            if ("review".equals(cmd) && cArgs.isEmpty() && openConvId.startsWith("provider:native:codex:")) {
                sheets.showReviewScopeSheet(openConvId);
            } else {
                executeSlashCommand(openConvId, cmd, cArgs);
            }
            return true;
        }
        if (openConvId != null && raw.startsWith("/") && !raw.startsWith("/queue") && !raw.startsWith("/steer")
                && openConvId.equals(cachedCommandsConvId)) {
            String[] parts = raw.substring(1).split("\\s+", 2);
            String typedCmd = parts[0].toLowerCase(Locale.US);
            String typedArgs = parts.length > 1 ? parts[1].trim() : "";
            for (Models.SlashCommand sc : cachedConvCommands) {
                if ("claude-sdk".equals(sc.scope) && sc.name.equalsIgnoreCase(typedCmd)) {
                    dismissComposerSlashInput(true);
                    executeSlashCommand(openConvId, sc.name, typedArgs);
                    return true;
                }
            }
        }
        return false;
    }

    private Models.TimelineItem createOptimisticUserTurn(String currentConv, String prompt) {
        if (activeTranscript == null) {
            activeTranscript = new Models.TranscriptPayload();
            for (Models.ConversationItem c : conversations) {
                if (currentConv.equals(c.id)) {
                    activeTranscript.conversation = c;
                    break;
                }
            }
        }
        Models.TimelineItem optimisticUserItem = new Models.TimelineItem();
        optimisticUserItem.kind = "user";
        optimisticUserItem.stepIndex = activeTranscript.items.size() + 1;
        optimisticUserItem.text = prompt;
        optimisticUserItem.timestamp = java.time.Instant.now().toString();
        activeTranscript.items.add(optimisticUserItem);
        activeTranscript.isWorking = true;
        activeTranscript.derivedState = "running";
        activeTranscript.latestFocus = "Sending\u2026";
        if (activeTranscript.conversation != null) {
            activeTranscript.conversation.runState = "RUN_STATE_RUNNING";
            activeTranscript.conversation.derivedState = "running";
            activeTranscript.conversation.isWorking = true;
            activeTranscript.conversation.updateTime = optimisticUserItem.timestamp;
        }
        for (Models.ConversationItem hc : conversations) {
            if (currentConv.equals(hc.id)) {
                hc.runState = "RUN_STATE_RUNNING";
                hc.derivedState = "running";
                hc.isWorking = true;
                hc.updateTime = optimisticUserItem.timestamp;
                break;
            }
        }
        renderHomeList();
        lastRenderedSig = "";
        optimisticTurnConvId = currentConv;
        optimisticTurnMinItems = activeTranscript.items.size();
        optimisticTurnUntilMs = System.currentTimeMillis() + 6500L;
        renderTranscriptUI(activeTranscript, true);
        return optimisticUserItem;
    }

    private void handleComposerSendFailure(Exception e, String currentConv, String prompt,
                                         String mdl, String eff, String appr, List<Models.AttachmentDraft> atts,
                                         Models.ConversationItem tempConvRef, Models.TimelineItem optItemRef,
                                         String restoreRawText) {
        sendingPrompt = false;
        updateComposerSendVisual();
        String errMsg = e.getMessage() != null ? e.getMessage() : "Network error";
        String errLow = errMsg.toLowerCase(Locale.US);
        boolean ambiguousDelivery = e instanceof ApiClient.AmbiguousDeliveryException
            || errLow.contains("delivery is uncertain");
        boolean transientNet = !ambiguousDelivery && (errLow.contains("unreachable")
            || errLow.contains("connect") || errLow.contains("refused")
            || errLow.contains("timeout") || errLow.contains("timed out")
            || errLow.contains("socket"));
        if (tempConvRef != null) {
            removeConversationById(tempConvRef.id);
            renderHomeList();
            if (inChatScreen && tempConvRef.id.equals(openConvId)) {
                openConvId = null;
                lastRenderedSig = "";
                renderEmptyChatCanvas();
            }
        } else if (optItemRef != null && activeTranscript != null && currentConv != null && currentConv.equals(openConvId)) {
            activeTranscript.items.remove(optItemRef);
            lastRenderedSig = "";
            renderTranscriptUI(activeTranscript, false);
        }
        if (ambiguousDelivery && currentConv != null && !currentConv.isEmpty()) {
            toast("Connection dropped after send — refreshing chat");
            if (currentConv.equals(openConvId)) fetchTranscript(currentConv, true);
            fetchConversations(false);
        } else if (transientNet && currentConv != null && !currentConv.isEmpty() && atts.isEmpty()) {
            pendingOfflineDrafts.add(new String[]{currentConv, prompt, mdl, eff, appr});
            if (chatInput != null) chatInput.setText("");
            draftTexts.remove(currentDraftKey());
            updateOfflineReplayBanner();
            toast("Bridge offline — saved draft to replay on reconnect");
        } else {
            if (chatInput != null && chatInput.getText().toString().isEmpty() && !restoreRawText.isEmpty()) {
                chatInput.setText(restoreRawText);
                chatInput.setSelection(restoreRawText.length());
            }
            toast("Send failed: " + errMsg);
        }
    }

    private void submitComposer() {
        if (sendingPrompt || chatInput == null) return;
        String raw = chatInput.getText().toString().trim();
        if (raw.isEmpty() && draftAttachments.isEmpty()) return;
        if (tryHandleComposerSlashCommand(raw)) return;

        boolean explicitQueue = false;
        boolean explicitSteer = false;
        String cleanRaw = raw;
        if (raw.equals("/queue") || raw.startsWith("/queue ")) {
            cleanRaw = raw.length() > 6 ? raw.substring(6).trim() : "";
            if (cleanRaw.isEmpty() && draftAttachments.isEmpty()) return;
            explicitQueue = true;
        } else if (raw.equals("/steer") || raw.startsWith("/steer ")) {
            cleanRaw = raw.length() > 6 ? raw.substring(6).trim() : "";
            if (cleanRaw.isEmpty() && draftAttachments.isEmpty()) return;
            explicitSteer = true;
        }

        if (hasFailedAttachments()) {
            haptics.dismiss(composerSendBtn);
            toast("Tap failed upload to retry or remove it");
            return;
        }
        if (hasUploadingAttachments()) {
            pendingAutoSend = this::submitComposer;
            toast("Waiting for upload to finish\u2026");
            return;
        }
        final String prompt = MainIoAndExport.composeFinalPrompt(cleanRaw.isEmpty() ? "Inspect attached file(s)." : cleanRaw, draftAttachments);
        final List<Models.AttachmentDraft> atts = new ArrayList<>(draftAttachments);
        haptics.confirm(composerSendBtn);
        hideKeyboard(chatInput);
        if (autocompleteBox != null) autocompleteBox.setVisibility(View.GONE);
        sendingPrompt = true;
        updateComposerSendVisual();

        final String currentConv = openConvId;
        final String mode = (currentConv == null) ? "new" : composerTarget;
        final String proj = selectedProject;
        final String ws = selectedWorkspace;
        final String prov = selectedProvider;
        final String mdl = selectedModelId;
        final String eff = selectedEffort;
        final String appr = selectedApprovalMode;
        final String engineMode = ("gemini".equals(prov) && "acp".equals(chatEngine)) ? "acp" : "";
        final boolean convBusy = currentConv != null && activeTranscript != null
            && ((activeTranscript.conversation != null && activeTranscript.conversation.isRunning())
                || (activeTranscript.queue != null && !activeTranscript.queue.items.isEmpty() && activeTranscript.queue.paused));
        final boolean shouldQueue = (currentConv != null && "reply".equals(mode) && !explicitSteer && (explicitQueue || convBusy));
        final boolean isLiveCodexSteer = explicitSteer && currentConv != null && currentConv.startsWith("provider:native:codex:");

        final boolean isNewOrFollowup = ("new".equals(mode) || ("followup".equals(mode) && currentConv != null)) && !shouldQueue;
        final String displayRaw = cleanRaw.isEmpty() ? "Inspect attached file(s)." : cleanRaw;
        draftTexts.remove(currentDraftKey());
        if (chatInput != null) chatInput.setText("");
        draftAttachments.clear();
        attachThumbs.clear();
        renderAttachmentStrip();

        Models.ConversationItem tempConv = null;
        Models.TimelineItem optimisticUserItem = null;
        if (isNewOrFollowup) {
            tempConv = beginOptimisticNewChat(displayRaw, prompt, prov, mdl, eff, appr, proj);
        } else if (!shouldQueue && currentConv != null) {
            optimisticUserItem = createOptimisticUserTurn(currentConv, prompt);
        }

        final Models.ConversationItem tempConvRef = tempConv;
        final Models.TimelineItem optItemRef = optimisticUserItem;
        final String restoreRawText = cleanRaw;

        netExec.execute(() -> {
            try {
                Models.ConversationItem opened = null;
                Models.QueueState updatedQueue = null;
                if (shouldQueue) {
                    updatedQueue = api.enqueueMessage(currentConv, prompt, mdl, eff, appr, atts, "send");
                } else if ("new".equals(mode)) {
                    opened = api.createConversation("", proj, ws, prov, mdl, eff, appr, prompt, atts, engineMode);
                } else if ("followup".equals(mode) && currentConv != null) {
                    opened = api.sendFollowup(currentConv, prompt, mdl, eff, appr, atts);
                } else if (currentConv != null) {
                    api.sendMessageInChat(currentConv, prompt, mdl, eff, appr, atts, isLiveCodexSteer ? "steer" : "send");
                }
                final Models.ConversationItem resConv = opened;
                final Models.QueueState resQueue = updatedQueue;
                main.post(() -> {
                    if (destroyed) return;
                    sendingPrompt = false;
                    updateComposerSendVisual();
                    haptics.connected(rootFrame);
                    if (resQueue != null && activeTranscript != null && currentConv.equals(openConvId)) {
                        activeTranscript.queue = resQueue;
                        if (activeTranscript.conversation != null) activeTranscript.conversation.queuedCount = resQueue.items.size();
                        lastQueueDockSig = "";
                        renderBottomLiveAndQueue(activeTranscript.conversation, activeTranscript);
                        toast("Queued (#" + resQueue.items.size() + ")");
                    }
                    if (tempConvRef != null) {
                        finishOptimisticNewChat(tempConvRef, resConv);
                    } else {
                        fetchConversations(false);
                        if (resConv != null && !resConv.id.isEmpty()) {
                            openConversation(resConv);
                        } else if (currentConv != null) {
                            fetchTranscript(currentConv, !shouldQueue);
                            main.removeCallbacks(pollRunnable);
                            main.postDelayed(pollRunnable, 750L);
                        }
                    }
                });
            } catch (Exception e) {
                main.post(() -> handleComposerSendFailure(
                    e, currentConv, prompt, mdl, eff, appr, atts, tempConvRef, optItemRef, restoreRawText));
            }
        });
    }

    private void submitQuestionCardAnswer(final String convId, final int qStepIndex, final String qSig,
                                          final String formattedAnswer,
                                          final Map<String, List<String>> answersMap,
                                          final UiWidgets.ActionCallback callback) {
        if (convId == null || convId.isEmpty()) {
            if (callback != null) callback.onComplete(false, "No conversation selected");
            return;
        }
        final String reqId = qStepIndex >= 0 ? ("askq:" + qStepIndex) : "";
        netExec.execute(() -> {
            try {
                final Models.PermissionResult res = api.resolvePermission(
                    convId, reqId, "accept", false, answersMap, true, formattedAnswer);
                main.post(() -> {
                    if (destroyed) return;
                    if (qSig != null && !qSig.isEmpty()) answeredQuestionSigs.add(qSig);
                    if (formattedAnswer != null && !formattedAnswer.trim().isEmpty()) {
                        lastQuestionAnswerByConvId.put(convId, formattedAnswer.trim());
                    }
                    haptics.connected(rootFrame);
                    if (callback != null) callback.onComplete(true, res != null ? res.notice : "");
                    if (res != null && res.notice != null && !res.notice.isEmpty()) {
                        toast(res.notice);
                    }
                    if (convId.equals(openConvId)) {
                        lastRenderedSig = "";
                        if (activeTranscript != null) {
                            renderTranscriptUI(activeTranscript, false);
                        }
                        fetchTranscript(convId, true);
                        fetchConversations(false);
                        main.removeCallbacks(pollRunnable);
                        main.postDelayed(pollRunnable, 700L);
                    }
                });
            } catch (Exception e) {
                final String errMsg = e.getMessage() != null ? e.getMessage() : "Request failed";
                main.post(() -> {
                    if (destroyed) return;
                    if (callback != null) callback.onComplete(false, errMsg);
                    toast("Submit failed: " + errMsg);
                });
            }
        });
    }

    private void resolvePermissionCardAction(final String convId, final String reqId, final String optId,
                                             final boolean cancelled, final Map<String, List<String>> answers,
                                             final UiWidgets.ActionCallback callback) {
        if (convId == null || convId.isEmpty()) {
            if (callback != null) callback.onComplete(false, "No conversation selected");
            return;
        }
        netExec.execute(() -> {
            try {
                final Models.PermissionResult res = api.resolvePermission(convId, reqId, optId, cancelled, answers);
                main.post(() -> {
                    if (destroyed) return;
                    haptics.connected(rootFrame);
                    if (callback != null) callback.onComplete(true, res != null ? res.notice : "");
                    if (res != null && res.notice != null && !res.notice.isEmpty()) {
                        toast(res.notice);
                    }
                    if (convId.equals(openConvId)) {
                        fetchTranscript(convId, false);
                        fetchConversations(false);
                        main.removeCallbacks(pollRunnable);
                        main.postDelayed(pollRunnable, 650L);
                    }
                });
            } catch (Exception e) {
                final String errMsg = e.getMessage() != null ? e.getMessage() : "Request failed";
                main.post(() -> {
                    if (destroyed) return;
                    if (callback != null) callback.onComplete(false, errMsg);
                    toast("Response failed: " + errMsg);
                });
            }
        });
    }

    private void sendDirectInCurrentChat(final String convId, final String rawPrompt) {
        if (convId == null || convId.isEmpty() || sendingPrompt) return;
        final String prompt = rawPrompt != null ? rawPrompt.trim() : "";
        if (prompt.isEmpty()) return;
        sendingPrompt = true;
        updateComposerSendVisual();
        toast("Sending to agent\u2026");

        netExec.execute(() -> {
            try {
                api.sendMessageInChat(convId, prompt, null);
                main.post(() -> {
                    if (destroyed) return;
                    sendingPrompt = false;
                    updateComposerSendVisual();
                    haptics.connected(rootFrame);
                    if (convId.equals(openConvId)) fetchTranscript(convId, true);
                });
            } catch (Exception e) {
                main.post(() -> {
                    sendingPrompt = false;
                    updateComposerSendVisual();
                    toast("Send failed: " + e.getMessage());
                });
            }
        });
    }

    private void triggerStopTurn() {
        final String convId = openConvId;
        if (convId == null || convId.isEmpty() || stoppingTurn) return;
        stoppingTurn = true;
        if (chatStopBtn != null) chatStopBtn.setVisibility(View.GONE);
        toast("Sending stop signal\u2026");
        netExec.execute(() -> {
            try {
                api.stopConversation(convId);
                main.post(() -> {
                    stoppingTurn = false;
                    toast("Stop requested");
                    if (convId.equals(openConvId)) fetchTranscript(convId, false);
                });
            } catch (Exception e) {
                main.post(() -> {
                    stoppingTurn = false;
                    toast("Stop signal failed: " + e.getMessage());
                });
            }
        });
    }

    private void fetchConversations(boolean forceToastIgnored) {
        if (!listFetchInFlight.compareAndSet(false, true)) {
            listFetchQueued = true;
            return;
        }
        loadingList = true;
        transcriptExec.execute(() -> {
            try {
                final List<Models.ConversationItem> active = api.listConversations(false);
                final List<Models.ConversationItem> arch = "archived".equals(listFilter)
                    ? api.listConversations(true) : archivedConversations;
                main.post(() -> {
                    listFetchInFlight.set(false);
                    if (destroyed) return;
                    hasCompletedAnyFetch = true;
                    loadingList = false;
                    listError = "";

                    Set<String> nowRunningIds = new LinkedHashSet<>();
                    for (Models.ConversationItem c : active) {
                        if (c.isRunning()) nowRunningIds.add(c.id);
                        if (c.isRunning() || c.isStopping() || c.isWaiting()) {
                            unreadFinishedIds.remove(c.id);
                        }
                    }
                    for (String prevRunId : prevRunningIds) {
                        if (!nowRunningIds.contains(prevRunId) && (!inChatScreen || !prevRunId.equals(openConvId))) {
                            unreadFinishedIds.add(prevRunId);
                        }
                    }
                    prevRunningIds.clear();
                    prevRunningIds.addAll(nowRunningIds);
                    flushPendingOfflineDrafts();

                    long nowKeepMs = System.currentTimeMillis();
                    Set<String> activeIds = new HashSet<>();
                    for (Models.ConversationItem c : active) {
                        if (c.id != null) activeIds.add(c.id);
                    }
                    conversations.clear();
                    for (Models.ConversationItem c : conversationsCopyPendingOnly()) {
                        conversations.add(c);
                    }
                    java.util.Iterator<Map.Entry<String, Long>> it = recentLocalConvExpiry.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<String, Long> en = it.next();
                        if (activeIds.contains(en.getKey()) || nowKeepMs > en.getValue()) {
                            it.remove();
                            recentLocalConvs.remove(en.getKey());
                        } else {
                            Models.ConversationItem lc = recentLocalConvs.get(en.getKey());
                            if (lc != null) conversations.add(lc);
                        }
                    }
                    conversations.addAll(active);
                    sortConversationsList(conversations);
                    if ("archived".equals(listFilter)) {
                        archivedConversations.clear();
                        for (Models.ConversationItem c : arch) {
                            if (c.archived) archivedConversations.add(c);
                        }
                        sortConversationsList(archivedConversations);
                    }
                    updateHomeConnState();
                    updateFilterStrip();
                    renderHomeList();
                    if (!startupMetaLoaded) {
                        startupMetaLoaded = true;
                        if (resumed && activeSse == null) {
                            startSseStream();
                        }
                        netExec.execute(() -> {
                            if (!api.isLastAgyInstalled()) {
                                try { api.checkHealth(); } catch (Exception e) { Log.w("CybrRemote", "Startup health check failed: " + e.getMessage()); }
                            }
                            if (api.getCachedProviderModels() == null) {
                                try {
                                    api.getProviderModels(false);
                                    main.post(() -> { if (!destroyed) syncComposerLabels(); });
                                } catch (Exception e) {
                                    Log.w("CybrRemote", "Initial model preload failed: " + e.getMessage());
                                }
                            }
                            loadProviderSettings(null);
                        });
                    }
                    if (listFetchQueued) {
                        listFetchQueued = false;
                        fetchConversations(false);
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    listFetchInFlight.set(false);
                    if (destroyed) return;
                    hasCompletedAnyFetch = true;
                    loadingList = false;
                    listError = e.getMessage() != null ? e.getMessage() : "Connection failed";
                    updateHomeConnState();
                    renderHomeList();
                    if (resumed && activeSse == null) {
                        startSseStream();
                    }
                    if (listFetchQueued) {
                        listFetchQueued = false;
                        fetchConversations(false);
                    }
                });
            }
        });
    }

    private void schedulePrewarmTopChats() {
        // Transcripts load on-demand to avoid startup/home-scroll memory, CPU, and network contention.
    }

    private void fetchTranscript(final String convId, final boolean scrollOnInitial) {
        final long reqGen = openConvGen;
        if (!transcriptFetchInFlight.compareAndSet(false, true)) {
            transcriptFetchQueuedId = convId;
            if (scrollOnInitial) transcriptScrollQueued = true;
            return;
        }
        transcriptExec.execute(() -> {
            try {
                final Models.TranscriptPayload payload = api.getTranscript(convId, -1);
                main.post(() -> {
                    transcriptFetchInFlight.set(false);
                    if (destroyed || reqGen != openConvGen || !convId.equals(openConvId)) {
                        String qId = transcriptFetchQueuedId;
                        boolean qScroll = transcriptScrollQueued;
                        transcriptFetchQueuedId = null;
                        transcriptScrollQueued = false;
                        if (qId != null && qId.equals(openConvId)) fetchTranscript(qId, qScroll);
                        return;
                    }
                    listError = "";
                    final boolean sameCachedObj = (payload == activeTranscript);
                    if (convId.equals(optimisticTurnConvId)
                            && System.currentTimeMillis() < optimisticTurnUntilMs
                            && payload.items.size() < optimisticTurnMinItems
                            && activeTranscript != null && !activeTranscript.items.isEmpty()) {
                        if (payload.conversation != null) {
                            activeTranscript.conversation = payload.conversation;
                            refreshLiveStatusUi(payload.conversation, activeTranscript);
                        }
                        updateHomeConnState();
                        main.removeCallbacks(pollRunnable);
                        main.postDelayed(pollRunnable, 450L);
                        return;
                    }
                    if (convId.equals(optimisticTurnConvId) && payload.items.size() >= optimisticTurnMinItems) {
                        optimisticTurnConvId = "";
                    }
                    if (!sameCachedObj && !olderPrefixItems.isEmpty()) {
                        List<Models.TimelineItem> combined = new ArrayList<>(olderPrefixItems.size() + payload.items.size());
                        combined.addAll(olderPrefixItems);
                        combined.addAll(payload.items);
                        payload.items.clear();
                        payload.items.addAll(combined);
                        if (!olderNextCursor.isEmpty()) {
                            payload.nextCursor = olderNextCursor;
                            payload.hasMoreOlder = true;
                        }
                    }
                    activeTranscript = payload;
                    if (payload.context != null && !payload.context.activeModel.isEmpty()
                            && !convId.equals(manualModelConvId)
                            && !(convId.equals(lastManualModelConvId) && (System.currentTimeMillis() - lastManualModelChangeAtMs) < 12000L)) {
                        String txProv = (payload.conversation != null)
                            ? Models.normalizeProviderKey(payload.conversation.provider)
                            : selectedProvider;
                        if (Models.isModelCompatibleWithProvider(payload.context.activeModel, txProv)
                                && !payload.context.activeModel.contains("-tiered-")
                                && !payload.context.activeModel.equals(selectedModelId) && "reply".equals(composerTarget)) {
                            selectedModelId = payload.context.activeModel;
                            selectedModelLabel = formatCatalogOrHumanLabel(txProv, payload.context.activeModel);
                            syncComposerLabels();
                        }
                    }
                    boolean nowRunning = (payload.conversation != null && payload.conversation.isRunning()) || payload.isWorking;
                    if (notifyOnComplete && wasOpenConvRunning && !nowRunning && !scrollOnInitial
                            && ("idle".equals(payload.derivedState) || "completed".equals(payload.derivedState))) {
                        haptics.confirm(rootFrame);
                    }
                    wasOpenConvRunning = nowRunning;
                    syncOpenConvToHomeList(payload);
                    updateHomeConnState();
                    if (!sameCachedObj || renderedTurnViews.isEmpty()) {
                        renderTranscriptUI(payload, scrollOnInitial);
                    } else {
                        refreshLiveStatusUi(payload.conversation, payload);
                        renderBottomLiveAndQueue(payload.conversation, payload);
                    }
                    String qId = transcriptFetchQueuedId;
                    boolean qScroll = transcriptScrollQueued;
                    transcriptFetchQueuedId = null;
                    transcriptScrollQueued = false;
                    if (qId != null && qId.equals(openConvId)) {
                        fetchTranscript(qId, qScroll);
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    transcriptFetchInFlight.set(false);
                    if (destroyed || reqGen != openConvGen || !convId.equals(openConvId)) {
                        transcriptFetchQueuedId = null;
                        transcriptScrollQueued = false;
                        return;
                    }
                    updateHomeConnState();
                    if (scrollOnInitial && chatStreamCol != null) {
                        chatStreamCol.removeAllViews();
                        chatStreamCol.addView(UiWidgets.text(MainActivity.this,
                            "Failed to load conversation: " + e.getMessage(), 13.5f, theme.RED, false));
                    }
                    String qId = transcriptFetchQueuedId;
                    boolean qScroll = transcriptScrollQueued;
                    transcriptFetchQueuedId = null;
                    transcriptScrollQueued = false;
                    if (qId != null && qId.equals(openConvId)) {
                        fetchTranscript(qId, qScroll);
                    }
                });
            }
        });
    }

    private void syncOpenConvToHomeList(Models.TranscriptPayload payload) {
        if (payload == null || payload.conversation == null || payload.conversation.id == null || payload.conversation.id.isEmpty()) {
            return;
        }
        Models.ConversationItem updated = payload.conversation;
        List<Models.ConversationItem> targetList = updated.archived ? archivedConversations : conversations;
        Models.ConversationItem target = null;
        for (Models.ConversationItem c : targetList) {
            if (updated.id.equals(c.id)) {
                target = c;
                break;
            }
        }
        if (target == null) return;
        target.derivedState = !payload.derivedState.isEmpty() ? payload.derivedState : updated.derivedState;
        target.statusLabel = !payload.statusLabel.isEmpty() ? payload.statusLabel : updated.statusLabel;
        target.statusDetail = !payload.statusDetail.isEmpty() ? payload.statusDetail : updated.statusDetail;
        target.isWorking = payload.isWorking || updated.isRunning();
        target.runState = target.isWorking ? "RUN_STATE_RUNNING"
            : ("stopping".equals(target.derivedState) ? "RUN_STATE_CANCELLING" : "RUN_STATE_IDLE");
        if (payload.activeSinceMs > 0L) target.activeSinceMs = payload.activeSinceMs;
        if (!payload.latestFocus.isEmpty()) target.currentFocus = payload.latestFocus;
        else if (!updated.currentFocus.isEmpty()) target.currentFocus = updated.currentFocus;
        else if (!target.isWorking) target.currentFocus = "";
        if (!updated.lastTool.isEmpty()) target.lastTool = updated.lastTool;
        if (updated.stepCount > 0) target.stepCount = updated.stepCount;
        else if (!payload.items.isEmpty()) target.stepCount = Math.max(target.stepCount, payload.items.size());
        if (!updated.lastReplySnippet.isEmpty()) target.lastReplySnippet = updated.lastReplySnippet;
        if (!updated.updateTime.isEmpty()) target.updateTime = updated.updateTime;
        if (payload.queue != null) target.queuedCount = payload.queue.items.size();
        if (payload.context != null) {
            if (!payload.context.activeModel.isEmpty()) target.activeModel = payload.context.activeModel;
            if (payload.context.contextPct > 0.0) target.contextPct = payload.context.contextPct;
        }
        if (target.isRunning()) prevRunningIds.add(target.id);
        else prevRunningIds.remove(target.id);
    }

    private void loadOlderTranscriptPage(final String convId, final String cursor) {
        if (loadingOlderTurns || cursor == null || cursor.isEmpty() || !convId.equals(openConvId)) return;
        final long reqGen = openConvGen;
        loadingOlderTurns = true;
        if (loadEarlierView instanceof TextView) {
            ((TextView) loadEarlierView).setText("Loading earlier turns\u2026");
        }
        transcriptExec.execute(() -> {
            try {
                final Models.TranscriptPayload older = api.getTranscriptPage(convId, cursor, 25);
                main.post(() -> {
                    loadingOlderTurns = false;
                    if (destroyed || reqGen != openConvGen || !convId.equals(openConvId) || activeTranscript == null) return;
                    int prevHeight = chatStreamCol != null ? chatStreamCol.getHeight() : 0;
                    int prevScrollY = chatScroll != null ? chatScroll.getScrollY() : 0;

                    olderPrefixItems.addAll(0, older.items);
                    olderNextCursor = older.nextCursor != null ? older.nextCursor : "";

                    List<Models.TimelineItem> merged = new ArrayList<>(older.items.size() + activeTranscript.items.size());
                    merged.addAll(older.items);
                    merged.addAll(activeTranscript.items);
                    activeTranscript.items.clear();
                    activeTranscript.items.addAll(merged);
                    activeTranscript.nextCursor = olderNextCursor;
                    activeTranscript.hasMoreOlder = !olderNextCursor.isEmpty();

                    renderedTurnViews.clear();
                    renderedTurnSigs.clear();
                    oldestUnmountedIdx = -1;
                    lastRenderedSig = "";
                    renderTranscriptUI(activeTranscript, false);

                    if (chatScroll != null && chatStreamCol != null) {
                        chatStreamCol.post(() -> {
                            if (chatScroll == null || chatStreamCol == null) return;
                            int delta = Math.max(0, chatStreamCol.getHeight() - prevHeight);
                            chatScroll.scrollTo(0, prevScrollY + delta);
                        });
                    }
                });
            } catch (Exception e) {
                main.post(() -> {
                    loadingOlderTurns = false;
                    if (loadEarlierView instanceof TextView) {
                        ((TextView) loadEarlierView).setText("Load earlier turns");
                    }
                    toast("Failed to load earlier turns: " + e.getMessage());
                });
            }
        });
    }

    private void updateHomeConnState() {
        if (homeConnDot == null || homeConnLabel == null) return;
        String ep = api.getActiveLabel();
        boolean ok = !"Offline".equals(ep) && listError.isEmpty();
        boolean connecting = !ok && (!hasCompletedAnyFetch || loadingList);
        homeConnDot.setBackground(Theme.circle(ok ? theme.GREEN : (connecting ? theme.AMBER : theme.RED),
            Color.TRANSPARENT, 0));
        homeConnDot.setAlpha(1f);
        if (ok) {
            int runCt = 0;
            for (Models.ConversationItem c : conversations) {
                if (!c.archived && c.isRunning()) runCt++;
            }
            homeConnLabel.setText(runCt > 0 ? (ep + " \u00b7 " + runCt + " running") : ep);
            homeConnLabel.setTextColor(runCt > 0 ? theme.GREEN : theme.FAINT);
        } else if (connecting) {
            homeConnLabel.setText(conversations.isEmpty() ? "Connecting\u2026" : "Cached \u00b7 Connecting\u2026");
            homeConnLabel.setTextColor(theme.FAINT);
        } else {
            homeConnLabel.setText("Offline");
            homeConnLabel.setTextColor(theme.RED);
        }
    }

    private void startPulseAnimation() {
        if (pulseAnim != null) pulseAnim.cancel();
        pulseAnim = ValueAnimator.ofFloat(1f, 0.35f);
        pulseAnim.setDuration(950);
        pulseAnim.setRepeatMode(ValueAnimator.REVERSE);
        pulseAnim.setRepeatCount(ValueAnimator.INFINITE);
        pulseAnim.addUpdateListener(a -> {
            float v = (Float) a.getAnimatedValue();
            if (chatStatusDot != null && chatStatusDot.getVisibility() == View.VISIBLE) {
                chatStatusDot.setAlpha(v);
            }
            if (liveStatusDot != null && liveStatusBanner != null && liveStatusBanner.getVisibility() == View.VISIBLE) {
                liveStatusDot.setAlpha(v);
            }
            if (liveWorkingStreamRow instanceof ViewGroup && liveWorkingStreamRow.getParent() != null
                    && ((ViewGroup) liveWorkingStreamRow).getChildCount() > 0) {
                ((ViewGroup) liveWorkingStreamRow).getChildAt(0).setAlpha(v);
            }
            if (inChatScreen && wasOpenConvRunning && chatStreamCol != null) {
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastLiveTimerTickMs >= 950L) {
                    lastLiveTimerTickMs = nowMs;
                    UiWidgets.updateLiveTimers(chatStreamCol);
                }
            }
        });
        pulseAnim.start();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        if (mediaViewer != null && mediaViewer.isVisible()) {
            mediaViewer.dismiss();
            return;
        }
        if (sheets != null && sheets.closeTopmost()) return;
        if (inChatScreen) {
            closeChatToHome();
            return;
        }
        if (searchVisible) {
            toggleHomeSearch(false);
            return;
        }
        super.onBackPressed();
    }

    // ------------------------------------------- SHEETSCONTROLLER HOST API ----

    @Override public Theme theme() { return theme; }
    @Override public Haptics haptics() { return haptics; }
    @Override public ApiClient api() { return api; }
    @Override public SharedPreferences prefs() { return prefs; }
    @Override public List<Models.ConversationItem> getConversations() { return conversations; }
    @Override public int getInsetTop() { return insetTop; }
    @Override public int getInsetBottom() { return insetBottom; }
    @Override public boolean isKeepAwake() { return keepAwake; }
    @Override public void setKeepAwake(boolean v) {
        keepAwake = v;
        prefs.edit().putBoolean("keepAwake", v).apply();
        applyKeepAwakeFlag();
    }
    @Override public boolean isShowThinking() { return showThinking; }
    @Override public void setShowThinking(boolean v) {
        showThinking = v;
        prefs.edit().putBoolean("showThinking", v).apply();
    }
    @Override public boolean isShowTools() { return showTools; }
    @Override public void setShowTools(boolean v) {
        showTools = v;
        prefs.edit().putBoolean("showToolCalls", v).apply();
    }
    @Override public boolean isNotifyOnComplete() { return notifyOnComplete; }
    @Override public void setNotifyOnComplete(boolean v) {
        notifyOnComplete = v;
        prefs.edit().putBoolean("notifyOnComplete", v).apply();
    }
    @Override public String getOpenConvId() { return openConvId != null ? openConvId : ""; }

    @Override
    public void loadSubagentTranscript(final String convId, final String subagentId, final SheetsController.SubagentTranscriptCallback cb) {
        runBridgeCall(() -> api.getSubagentTranscript(convId, subagentId),
            p -> cb.onLoaded(p, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void runGitAction(final String convId, final String workspace, final String action,
                             final String filePath, final String message, final boolean stageAll,
                             final SheetsController.GitDiffCallback cb) {
        runBridgeCall(() -> api.runGitAction(convId, workspace, action, filePath, message, stageAll),
            repos -> cb.onLoaded(repos, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void onRunSlashCommand(final String convId, final String command) {
        executeSlashCommand(convId, command, "");
    }

    @Override
    public void onClearQueue(final String convId) {
        clearQueueForConv(convId);
    }

    @Override
    public void onForkConversationWithPrompt(final String convId, final String prompt) {
        if (convId == null || convId.isEmpty()) return;
        toast("Forking branch with prompt\u2026");
        runBridgeCall(() -> api.sendFollowup(convId, prompt, selectedModelId, selectedEffort, selectedApprovalMode, null),
            forked -> {
                fetchConversations(false);
                if (forked != null && !forked.id.isEmpty()) openConversation(forked);
            }, "Fork failed: ");
    }

    @Override
    public void onQueueOrEditPrompt(final String prompt) {
        if (chatInput == null || prompt == null) return;
        if (inChatScreen && openConvId != null && "new".equals(composerTarget)) {
            setComposerTarget("reply");
        }
        chatInput.setText(prompt);
        chatInput.setSelection(prompt.length());
        chatInput.requestFocus();
        showKeyboard(chatInput);
        updateComposerSendVisual();
    }

    private void executeSlashCommand(final String convId, final String command, final String args) {
        if (convId == null || convId.isEmpty()) return;
        toast("Running /" + command + "\u2026");
        runBridgeCall(() -> { api.runChatCommand(convId, command, args); return null; },
            ignored -> {
                haptics.confirm(rootFrame);
                toast("/" + command + " started");
                if (convId.equals(openConvId)) {
                    fetchTranscript(convId, false);
                    main.removeCallbacks(pollRunnable);
                    main.postDelayed(pollRunnable, 900L);
                }
            }, "/" + command + " failed: ");
    }

    private void applyQueueResult(final String convId, final Models.QueueState q) {
        if (q == null || !convId.equals(openConvId) || activeTranscript == null) return;
        activeTranscript.queue = q;
        if (activeTranscript.conversation != null) activeTranscript.conversation.queuedCount = q.items.size();
        lastQueueDockSig = "";
        renderBottomLiveAndQueue(activeTranscript.conversation, activeTranscript);
        fetchConversations(false);
    }

    private void toggleQueuePaused(final String convId, final boolean paused) {
        runBridgeCall(() -> api.setQueuePaused(convId, paused),
            q -> applyQueueResult(convId, q), "Queue error: ");
    }

    private void clearQueueForConv(final String convId) {
        runBridgeCall(() -> api.clearQueue(convId),
            q -> applyQueueResult(convId, q), "Clear queue failed: ");
    }

    private void updateQueuedText(final String convId, final String qid, final String text) {
        runBridgeCall(() -> api.updateQueuedItem(convId, qid, text, ""),
            q -> applyQueueResult(convId, q), "Update failed: ");
    }

    private void moveQueuedItemUp(final String convId, final String qid) {
        runBridgeCall(() -> api.updateQueuedItem(convId, qid, null, "up"),
            q -> applyQueueResult(convId, q), "Move failed: ");
    }

    private void sendQueuedNow(final String convId, final String qid, final String action) {
        runBridgeCall(() -> api.sendQueuedItemNow(convId, qid, action),
            q -> {
                applyQueueResult(convId, q);
                if (convId.equals(openConvId)) {
                    fetchTranscript(convId, true);
                    main.removeCallbacks(pollRunnable);
                    main.postDelayed(pollRunnable, 900L);
                }
            }, "Send failed: ");
    }

    private void removeQueuedItem(final String convId, final String qid) {
        runBridgeCall(() -> api.deleteQueuedItem(convId, qid),
            q -> applyQueueResult(convId, q), "Remove failed: ");
    }
    @Override public boolean isHomeSortByRecent() { return homeSortByRecent; }
    @Override public void setHomeSortByRecent(boolean v) {
        homeSortByRecent = v;
        prefs.edit().putBoolean("homeSortByRecent", v).apply();
        sortConversationsList(conversations);
        sortConversationsList(archivedConversations);
        renderHomeList(true);
    }
    @Override public String getChatEngine() { return chatEngine; }
    @Override public void setChatEngine(String engine) {
        chatEngine = "acp".equalsIgnoreCase(engine) ? "acp" : "desktop";
        prefs.edit().putString("chatEngine", chatEngine).apply();
        syncComposerLabels();
        pushSingleProviderSettingToBridge("gemini", chatEngine, getProviderModelId("gemini"),
            getProviderEffort("gemini"), getProviderApprovalMode("gemini"));
    }
    @Override public void onSendBtwToMainChat(String text) {
        if (openConvId != null && text != null && !text.trim().isEmpty()) {
            sendDirectInCurrentChat(openConvId, text.trim());
        }
    }
    @Override public void onBackdropBlurProgress(float progress) {
        if (contentStage == null) return;
        float p = Math.max(0f, Math.min(1f, progress));
        float maxR = "subtle".equals(glassMode) ? dp(6) : dp(10);
        float targetPx = Math.round(p * maxR);
        if (Build.VERSION.SDK_INT >= 31 && (Math.abs(targetPx - lastBlurPx) >= 1.0f || (targetPx <= 0.5f && lastBlurPx > 0.5f))) {
            lastBlurPx = targetPx;
            if (targetPx <= 0.5f) {
                contentStage.setRenderEffect(null);
            } else {
                contentStage.setRenderEffect(
                    RenderEffect.createBlurEffect(targetPx, targetPx, Shader.TileMode.CLAMP));
            }
        }
        float sc = 1f - (0.024f * p);
        contentStage.setScaleX(sc);
        contentStage.setScaleY(sc);
    }
    @Override public View getBlurStageView() { return contentStage; }
    @Override public GiBackdropView getGiBackdropView() { return giBackdrop; }
    @Override public String getGlassMode() { return glassMode; }
    @Override public void setGlassMode(String mode) {
        glassMode = "subtle".equals(mode) ? "subtle" : "full";
        prefs.edit().putString("glassMode", glassMode).apply();
        if (giBackdrop != null) {
            giBackdrop.setIntensity("subtle".equals(glassMode) ? 0.45f : 1.0f);
        }
        float barBlur = "subtle".equals(glassMode) ? 16f : 34f;
        float lensBlur = "subtle".equals(glassMode) ? 8f : 14f;
        if (homeTopBlur != null) homeTopBlur.setBlurRadiusPx(barBlur);
        if (homeBottomBlur != null) homeBottomBlur.setBlurRadiusPx(barBlur);
        if (chatTopBlur != null) chatTopBlur.setBlurRadiusPx(barBlur);
        if (chatBottomBlur != null) chatBottomBlur.setBlurRadiusPx(barBlur);
        if (homeQuickLens != null) homeQuickLens.setBlurRadiusPx(lensBlur);
        if (chatComposerLens != null) chatComposerLens.setBlurRadiusPx(lensBlur);
        lastBlurPx = -1f;
        onBackdropBlurProgress((sheets != null && sheets.isAnyOpen()) ? 1f : 0f);
    }
    private void syncComposerLabels() {
        String provDisp = "claude".equalsIgnoreCase(selectedProvider) || "claude-code".equalsIgnoreCase(selectedProvider)
            ? "Claude"
            : ("codex".equalsIgnoreCase(selectedProvider) ? "Codex" : "Gemini");
        String modelDisp = selectedModelLabel != null && !selectedModelLabel.isEmpty()
            ? selectedModelLabel : Models.formatModelHuman(selectedModelId);
        boolean showEffInChip = "codex".equalsIgnoreCase(selectedProvider)
            || "claude".equalsIgnoreCase(selectedProvider)
            || "acp".equalsIgnoreCase(chatEngine)
            || (inChatScreen && activeTranscript != null && activeTranscript.conversation != null
                && "acp".equalsIgnoreCase(activeTranscript.conversation.source));
        String effDisp = (selectedEffort != null && !selectedEffort.isEmpty() && showEffInChip)
            ? (" (" + selectedEffort + ")") : "";
        String fullLabel = provDisp + " \u00b7 " + modelDisp + effDisp;
        if (composerModelLabel != null) {
            composerModelLabel.setText(fullLabel);
        }
        if (homeModelChipLabel != null) {
            homeModelChipLabel.setText(fullLabel);
        }
        if (homeModelChipIcon != null) {
            String ic = "claude".equalsIgnoreCase(selectedProvider) ? "claude"
                : ("codex".equalsIgnoreCase(selectedProvider) ? "codex" : "gemini");
            int col = "claude".equalsIgnoreCase(selectedProvider) ? theme.AMBER
                : ("codex".equalsIgnoreCase(selectedProvider) ? theme.GREEN : theme.BLUE_TEXT);
            homeModelChipIcon.setImageDrawable(new AgIcons(ic, col).size(dp(12)));
        }
        updateModeChipVisual(homeModeChipTv, selectedApprovalMode);
        updateModeChipVisual(composerModeChipTv, selectedApprovalMode);
        if (homeWorkspaceLabel != null) {
            String wsDisp = "Workspace";
            if (selectedWorkspace != null && !selectedWorkspace.isEmpty()) {
                int slash = Math.max(selectedWorkspace.lastIndexOf('/'), selectedWorkspace.lastIndexOf('\\'));
                wsDisp = (slash >= 0 && slash + 1 < selectedWorkspace.length())
                    ? selectedWorkspace.substring(slash + 1) : selectedWorkspace;
            }
            homeWorkspaceLabel.setText(wsDisp);
        }
        if (projectBarLabel != null && openConvId == null) {
            String pDisp = (selectedWorkspace != null && !selectedWorkspace.isEmpty()) ? selectedWorkspace : selectedProject;
            projectBarLabel.setText(pDisp);
        }
    }

    private String formatCatalogOrHumanLabel(String provider, String modelId) {
        if (modelId == null || modelId.isEmpty()) return Models.formatModelHuman("");
        List<Models.ProviderModelCatalog> cats = api.getCachedProviderModels();
        if (cats != null) {
            String pKey = "claude".equals(Models.normalizeProviderKey(provider))
                ? "claude-code" : Models.normalizeProviderKey(provider);
            for (Models.ProviderModelCatalog cat : cats) {
                if (pKey.equals(cat.id)) {
                    for (Models.ProviderModelSpec m : cat.models) {
                        if (modelId.equals(m.id) && m.label != null && !m.label.trim().isEmpty()) {
                            return m.label.trim();
                        }
                    }
                }
            }
        }
        return Models.formatModelHuman(modelId);
    }

    private String bestDefaultModelForProvider(String provider) {
        String p = Models.normalizeProviderKey(provider);
        List<Models.ProviderModelCatalog> cats = api.getCachedProviderModels();
        if (cats != null) {
            String pKey = "claude".equals(p) ? "claude-code" : p;
            for (Models.ProviderModelCatalog cat : cats) {
                if (pKey.equals(cat.id) && !cat.models.isEmpty()) {
                    for (Models.ProviderModelSpec m : cat.models) {
                        if (m.isDefault && Models.isModelCompatibleWithProvider(m.id, p)) {
                            return m.id;
                        }
                    }
                    for (Models.ProviderModelSpec m : cat.models) {
                        if (Models.isModelCompatibleWithProvider(m.id, p)) {
                            return m.id;
                        }
                    }
                }
            }
        }
        return Models.defaultModelIdForProvider(p);
    }

    private void applyPreferredModelForProvider(String provider) {
        String p = Models.normalizeProviderKey(provider);
        String savedPref = prefs.getString("preferredModel_" + p, "");
        String nextId = (Models.isModelCompatibleWithProvider(savedPref, p) && !savedPref.contains("-tiered-"))
            ? savedPref : bestDefaultModelForProvider(p);
        selectedModelId = nextId;
        selectedModelLabel = formatCatalogOrHumanLabel(p, nextId);
    }

    @Override public String getModelId() { return selectedModelId; }
    @Override public String getModelLabel() { return selectedModelLabel; }

    @Override
    public void onSetModel(String modelId, String modelLabel) {
        selectedModelId = modelId;
        selectedModelLabel = (modelLabel != null && !modelLabel.trim().isEmpty())
            ? modelLabel.trim() : formatCatalogOrHumanLabel(selectedProvider, modelId);
        String p = Models.normalizeProviderKey(selectedProvider);
        if (openConvId != null && !openConvId.isEmpty()) {
            manualModelConvId = openConvId;
            lastManualModelConvId = openConvId;
            lastManualModelChangeAtMs = System.currentTimeMillis();
        }
        prefs.edit()
            .putString("modelId", selectedModelId)
            .putString("modelLabel", selectedModelLabel)
            .putString("preferredModel_" + p, selectedModelId)
            .apply();
        syncComposerLabels();
        if (composerModelLabel != null) Spring.pop(composerModelLabel, 0.94f);
        syncActiveChatModelToHeaderAndBridge();
        pushSingleProviderSettingToBridge(p, "gemini".equals(p) ? chatEngine : "",
            selectedModelId, getProviderEffort(p), getProviderApprovalMode(p));
    }

    private void updateModeChipVisual(TextView tv, String rawMode) {
        if (tv == null) return;
        String m = Models.normalizeApprovalMode(rawMode);
        String label = "yolo".equals(m) ? "\u26A1 YOLO" : Models.approvalModeShortLabel(m);
        int fg = "yolo".equals(m) ? Color.WHITE
            : ("auto".equals(m) ? theme.BLUE_TEXT : theme.MUTED);
        int bg = "yolo".equals(m) ? theme.AMBER
            : ("auto".equals(m) ? theme.BLUE_SUBTLE : theme.SURFACE);
        int border = "yolo".equals(m) ? theme.AMBER
            : ("auto".equals(m) ? Color.TRANSPARENT : theme.BORDER);
        tv.setText(label);
        tv.setTextColor(fg);
        tv.setBackground(Theme.rect(bg, border, ("yolo".equals(m) || "auto".equals(m)) ? 0 : Math.max(1, dp(0.9f)), dp(99)));
    }

    private void toggleQuickYoloForActiveProvider() {
        String norm = Models.normalizeApprovalMode(selectedApprovalMode);
        String next = "yolo".equals(norm) ? "ask" : "yolo";
        if ("yolo".equals(next)) haptics.confirm(rootFrame);
        else haptics.tick(rootFrame);
        setSelectedApprovalMode(next);
        if (homeModeChipTv != null && homeModeChipTv.getVisibility() == View.VISIBLE) Spring.pop(homeModeChipTv, 0.92f);
        if (composerModeChipTv != null && composerModeChipTv.getVisibility() == View.VISIBLE) Spring.pop(composerModeChipTv, 0.92f);
        String pvName = "claude".equalsIgnoreCase(selectedProvider) ? "Claude"
            : ("codex".equalsIgnoreCase(selectedProvider) ? "Codex"
            : ("acp".equalsIgnoreCase(chatEngine) ? "Gemini ACP" : "Gemini"));
        if ("yolo".equals(next)) {
            toast("\u26A1 YOLO Mode ON for " + pvName);
        } else {
            toast("YOLO Mode OFF \u00b7 Ask Approvals (" + pvName + ")");
        }
    }

    @Override public String getSelectedProvider() { return selectedProvider; }
    @Override public void setSelectedProvider(String provider) {
        String norm = Models.normalizeProviderKey(provider);
        selectedProvider = norm;
        selectedEffort = prefs.getString("preferredEffort_" + norm, "codex".equals(norm) || "claude".equals(norm) ? "high" : "");
        selectedApprovalMode = getProviderApprovalMode(norm);
        if (!Models.isModelCompatibleWithProvider(selectedModelId, norm) || selectedModelId.contains("-tiered-")) {
            applyPreferredModelForProvider(norm);
            prefs.edit()
                .putString("selectedProvider", norm)
                .putString("modelId", selectedModelId)
                .putString("modelLabel", selectedModelLabel)
                .putString("selectedEffort", selectedEffort)
                .putString("selectedApprovalMode", selectedApprovalMode)
                .apply();
        } else {
            prefs.edit()
                .putString("selectedProvider", norm)
                .putString("selectedEffort", selectedEffort)
                .putString("selectedApprovalMode", selectedApprovalMode)
                .apply();
        }
        syncComposerLabels();
    }

    @Override public String getSelectedEffort() { return selectedEffort; }
    @Override public void setSelectedEffort(String effort) {
        selectedEffort = effort != null ? effort : "";
        String p = Models.normalizeProviderKey(selectedProvider);
        prefs.edit()
            .putString("selectedEffort", selectedEffort)
            .putString("preferredEffort_" + p, selectedEffort)
            .apply();
        syncComposerLabels();
        if (composerModelLabel != null) Spring.pop(composerModelLabel, 0.94f);
        syncActiveChatModelToHeaderAndBridge();
        pushSingleProviderSettingToBridge(p, "gemini".equals(p) ? chatEngine : "",
            getProviderModelId(p), selectedEffort, getProviderApprovalMode(p));
    }

    @Override public String getSelectedApprovalMode() { return selectedApprovalMode; }
    @Override public void setSelectedApprovalMode(String mode) {
        selectedApprovalMode = Models.normalizeApprovalMode(mode);
        String p = Models.normalizeProviderKey(selectedProvider);
        prefs.edit()
            .putString("selectedApprovalMode", selectedApprovalMode)
            .putString("preferredApprovalMode_" + p, selectedApprovalMode)
            .apply();
        syncComposerLabels();
        syncActiveChatModelToHeaderAndBridge();
        pushSingleProviderSettingToBridge(p, "gemini".equals(p) ? chatEngine : "",
            getProviderModelId(p), getProviderEffort(p), selectedApprovalMode);
    }

    @Override public String getProviderApprovalMode(String provider) {
        String p = Models.normalizeProviderKey(provider);
        return Models.normalizeApprovalMode(prefs.getString("preferredApprovalMode_" + p,
            p.equals(Models.normalizeProviderKey(selectedProvider)) ? selectedApprovalMode : "ask"));
    }

    @Override public String getProviderEffort(String provider) {
        String p = Models.normalizeProviderKey(provider);
        String def = p.equals(Models.normalizeProviderKey(selectedProvider)) ? selectedEffort : "high";
        return prefs.getString("preferredEffort_" + p, def);
    }

    @Override public String getProviderModelId(String provider) {
        String p = Models.normalizeProviderKey(provider);
        String saved = prefs.getString("preferredModel_" + p, "");
        if (Models.isModelCompatibleWithProvider(saved, p) && !saved.contains("-tiered-")) return saved;
        if (p.equals(Models.normalizeProviderKey(selectedProvider)) && Models.isModelCompatibleWithProvider(selectedModelId, p)) {
            return selectedModelId;
        }
        return Models.defaultModelIdForProvider(p);
    }

    @Override public void setProviderApprovalMode(String provider, String mode) {
        String p = Models.normalizeProviderKey(provider);
        String norm = Models.normalizeApprovalMode(mode);
        prefs.edit().putString("preferredApprovalMode_" + p, norm).apply();
        if (p.equals(Models.normalizeProviderKey(selectedProvider))) {
            setSelectedApprovalMode(norm);
        } else {
            pushSingleProviderSettingToBridge(p, "gemini".equals(p) ? chatEngine : "",
                getProviderModelId(p), getProviderEffort(p), norm);
        }
    }

    @Override public void setProviderSettings(String provider, String engine, String model, String effort, String approvalMode) {
        String p = Models.normalizeProviderKey(provider);
        String normAppr = Models.normalizeApprovalMode(approvalMode);
        String cleanEff = effort != null ? effort.trim() : "";
        String cleanMdl = (model != null && !model.trim().isEmpty()) ? model.trim() : getProviderModelId(p);
        SharedPreferences.Editor ed = prefs.edit()
            .putString("preferredModel_" + p, cleanMdl)
            .putString("preferredEffort_" + p, cleanEff)
            .putString("preferredApprovalMode_" + p, normAppr);
        if ("gemini".equals(p) && engine != null && !engine.trim().isEmpty()) {
            chatEngine = "acp".equalsIgnoreCase(engine) ? "acp" : "desktop";
            ed.putString("chatEngine", chatEngine);
        }
        ed.apply();
        if (p.equals(Models.normalizeProviderKey(selectedProvider))) {
            selectedModelId = cleanMdl;
            selectedModelLabel = formatCatalogOrHumanLabel(p, cleanMdl);
            selectedEffort = cleanEff;
            selectedApprovalMode = normAppr;
            prefs.edit()
                .putString("modelId", selectedModelId)
                .putString("modelLabel", selectedModelLabel)
                .putString("selectedEffort", selectedEffort)
                .putString("selectedApprovalMode", selectedApprovalMode)
                .apply();
            syncComposerLabels();
            syncActiveChatModelToHeaderAndBridge();
        }
        pushSingleProviderSettingToBridge(p, "gemini".equals(p) ? chatEngine : "", cleanMdl, cleanEff, normAppr);
    }

    @Override public void setYoloAllProviders(boolean yolo) {
        String next = yolo ? "yolo" : "ask";
        SharedPreferences.Editor ed = prefs.edit();
        for (String p : new String[]{"gemini", "codex", "claude"}) {
            ed.putString("preferredApprovalMode_" + p, next);
        }
        selectedApprovalMode = next;
        ed.putString("selectedApprovalMode", next).apply();
        syncComposerLabels();
        syncActiveChatModelToHeaderAndBridge();
        netExec.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                body.put("yoloAll", yolo);
                api.updateProviderSettings(body);
            } catch (Exception e) {
                Log.w("CybrRemote", "updateProviderSettings(yoloAll) failed: " + e.getMessage());
            }
        });
        toast(yolo ? "\u26A1 YOLO Mode enabled for all providers" : "YOLO Mode disabled (Ask Approvals)");
    }

    @Override public void loadProviderSettings(final Runnable onLoaded) {
        netExec.execute(() -> {
            try {
                Map<String, Models.ProviderSetting> map = api.getProviderSettings();
                main.post(() -> {
                    if (destroyed) return;
                    if (map != null && !map.isEmpty()) {
                        SharedPreferences.Editor ed = prefs.edit();
                        for (Models.ProviderSetting ps : map.values()) {
                            if (ps == null) continue;
                            String p = Models.normalizeProviderKey(ps.id);
                            if (!ps.model.isEmpty() && Models.isModelCompatibleWithProvider(ps.model, p)) {
                                ed.putString("preferredModel_" + p, ps.model);
                            }
                            if (ps.effort != null) ed.putString("preferredEffort_" + p, ps.effort);
                            if (!ps.approvalMode.isEmpty()) {
                                ed.putString("preferredApprovalMode_" + p, Models.normalizeApprovalMode(ps.approvalMode));
                            }
                            if ("gemini".equals(p) && !ps.engine.isEmpty()) {
                                chatEngine = "acp".equalsIgnoreCase(ps.engine) ? "acp" : "desktop";
                                ed.putString("chatEngine", chatEngine);
                            }
                        }
                        ed.apply();
                        if (!inChatScreen) {
                            String curP = Models.normalizeProviderKey(selectedProvider);
                            Models.ProviderSetting curRemote = map.get(curP);
                            if (curRemote != null) {
                                if (!curRemote.model.isEmpty() && Models.isModelCompatibleWithProvider(curRemote.model, curP)) {
                                    selectedModelId = curRemote.model;
                                    selectedModelLabel = formatCatalogOrHumanLabel(curP, selectedModelId);
                                }
                                selectedEffort = curRemote.effort != null ? curRemote.effort : selectedEffort;
                                selectedApprovalMode = !curRemote.approvalMode.isEmpty()
                                    ? Models.normalizeApprovalMode(curRemote.approvalMode) : selectedApprovalMode;
                            }
                            syncComposerLabels();
                        }
                    }
                    if (onLoaded != null) onLoaded.run();
                });
            } catch (Exception e) {
                Log.w("CybrRemote", "getProviderSettings failed: " + e.getMessage());
                if (onLoaded != null) main.post(() -> { if (!destroyed) onLoaded.run(); });
            }
        });
    }

    @Override public void onOpenProviderSettingsSheet(String focusProvider) {
        sheets.showProviderSettingsSheet(focusProvider);
    }

    private void pushSingleProviderSettingToBridge(final String prov, final String engine,
                                                   final String model, final String effort,
                                                   final String approvalMode) {
        netExec.execute(() -> {
            try {
                JSONObject s = new JSONObject();
                if ("gemini".equals(prov) && engine != null && !engine.isEmpty()) s.put("engine", engine);
                if (model != null && !model.isEmpty()) s.put("model", model);
                if (effort != null) s.put("effort", effort);
                if (approvalMode != null && !approvalMode.isEmpty()) s.put("approvalMode", approvalMode);
                JSONObject body = new JSONObject();
                body.put("provider", prov);
                body.put("settings", s);
                api.updateProviderSettings(body);
            } catch (Exception e) {
                Log.w("CybrRemote", "pushSingleProviderSettingToBridge failed: " + e.getMessage());
            }
        });
    }

    private void syncActiveChatModelToHeaderAndBridge() {
        if (!inChatScreen || openConvId == null || activeTranscript == null || activeTranscript.conversation == null) {
            return;
        }
        final Models.ConversationItem conv = activeTranscript.conversation;
        String convProv = conv.isClaude() ? "claude" : (conv.isCodex() ? "codex" : "gemini");
        if (!convProv.equalsIgnoreCase(selectedProvider)) {
            if ("reply".equals(composerTarget)) {
                setComposerTarget("new");
                String pvName = "codex".equals(selectedProvider) ? "Codex" : ("claude".equals(selectedProvider) ? "Claude" : "Gemini");
                toast("Composer switched to New chat (" + pvName + ")");
            }
            return;
        }
        boolean isDesktopGemini = !conv.isCodex() && !conv.isClaude() && !"acp".equalsIgnoreCase(conv.source);
        if (isDesktopGemini) {
            if (!selectedModelId.isEmpty() && !selectedModelId.equalsIgnoreCase(conv.activeModel)) {
                if ("reply".equals(composerTarget)) {
                    setComposerTarget("followup");
                }
                toast("Next send continues in Follow-up with " + Models.formatModelHuman(selectedModelId));
                return;
            } else if (!selectedModelId.isEmpty() && selectedModelId.equalsIgnoreCase(conv.activeModel) && "followup".equals(composerTarget)) {
                setComposerTarget("reply");
            }
        }
        lastManualModelConvId = openConvId;
        lastManualModelChangeAtMs = System.currentTimeMillis();
        conv.activeModel = selectedModelId;
        conv.effort = selectedEffort;
        conv.approvalMode = selectedApprovalMode;
        if (activeTranscript.context != null) {
            activeTranscript.context.activeModel = selectedModelId;
        }
        for (Models.ConversationItem item : conversations) {
            if (openConvId.equals(item.id)) {
                item.activeModel = selectedModelId;
                item.effort = selectedEffort;
                break;
            }
        }
        lastHeaderSig = "";
        updateChatHeaderState(conv, activeTranscript);
        if (chatSubtitleTv != null) Spring.pop(chatSubtitleTv, 0.94f);

        if (conv.isStaticSnapshot()) return;
        final String targetConvId = openConvId;
        final String mId = selectedModelId;
        final String eff = selectedEffort;
        final String appr = selectedApprovalMode;
        netExec.execute(() -> {
            try {
                org.json.JSONObject body = new org.json.JSONObject();
                if (mId != null && !mId.isEmpty()) body.put("model", mId);
                if (eff != null) body.put("effort", eff);
                if (appr != null && !appr.isEmpty()) body.put("approvalMode", appr);
                api.updateConversation(targetConvId, body);
            } catch (Exception e) {
                Log.w("CybrRemote", "syncActiveChatModelToHeaderAndBridge failed for " + targetConvId + ": " + e.getMessage());
            }
        });
    }

    @Override public String getSelectedWorkspace() { return selectedWorkspace; }
    @Override public void setSelectedWorkspace(String cwd) {
        selectedWorkspace = cwd != null ? cwd.trim() : "";
        prefs.edit().putString("selectedWorkspace", selectedWorkspace).apply();
        syncComposerLabels();
    }

    @Override
    public void onForkConversation(final String convId) {
        if (convId == null || convId.isEmpty()) return;
        toast("Forking conversation\u2026");
        final boolean isNativeCodexOrClaude = convId.startsWith("provider:native:codex:") || convId.startsWith("provider:native:claude:");
        final String forkPrompt = isNativeCodexOrClaude ? "" : "Continue from this checkpoint cleanly.";
        runBridgeCall(() -> api.sendFollowup(convId, forkPrompt, selectedModelId, selectedEffort, selectedApprovalMode, null),
            forked -> {
                fetchConversations(false);
                if (forked != null && !forked.id.isEmpty()) openConversation(forked);
            }, "Fork failed: ");
    }

    @Override public String getComposerTarget() { return composerTarget; }
    @Override public void setComposerTarget(String target) {
        composerTarget = target != null ? target : "reply";
        prefs.edit()
            .putString("composerTarget", composerTarget)
            .putBoolean("composerTargetV31Migrated", true)
            .apply();
        if ("new".equals(composerTarget)) {
            applyPreferredModelForProvider(selectedProvider);
            syncComposerLabels();
        }
        updateComposerTargetUi();
    }

    @Override public long getUsageBudgetTokens() { return usageBudgetTokens; }
    @Override public void setUsageBudgetTokens(long tokens) {
        usageBudgetTokens = Math.max(0L, tokens);
        prefs.edit().putLong("usageBudgetTokens", usageBudgetTokens).apply();
    }

    @Override public void onNewConversation() { openNewChatCanvas(); }
    @Override public void onSelectConversation(Models.ConversationItem item) { openConversation(item); }
    @Override public void onOpenSettings() { sheets.showSettingsSheet(); }
    @Override public void onOpenSearch() {
        if (inChatScreen) closeChatToHome();
        toggleHomeSearch(true);
    }
    @Override public void onOpenUsageSheet() {
        sheets.showUsageSheet(inChatScreen ? activeTranscript : null, cachedUsage);
    }

    @Override
    public void onOpenThemeSheet() {
        sheets.showThemeSheet();
    }

    @Override
    public void onSetTheme(String themeId, String accentId, boolean keepThemeSheet, String category, int scrollY) {
        Bitmap snap = null;
        try {
            if (rootFrame != null && rootFrame.getWidth() > 0 && rootFrame.getHeight() > 0) {
                snap = Bitmap.createBitmap(rootFrame.getWidth(), rootFrame.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(snap);
                rootFrame.draw(c);
            }
        } catch (Throwable ignored) {
            snap = null;
        }

        theme.setTheme(themeId, accentId);
        prefs.edit()
            .putString("themeId", theme.themeId)
            .putString("accentId", theme.accentId)
            .putBoolean("lightMode", theme.lightMode)
            .apply();

        buildUi();
        setupEdgeToEdge();
        if (keepThemeSheet) {
            sheets.showThemeSheet(category, scrollY, false);
        }

        if (snap != null && rootFrame != null) {
            final Bitmap oldBmp = snap;
            final ImageView fade = new ImageView(this);
            fade.setScaleType(ImageView.ScaleType.FIT_XY);
            fade.setImageBitmap(oldBmp);
            fade.setElevation(dp(80));
            rootFrame.addView(fade, matchFrame());
            Spring.springAlpha(fade, 0f, 640f, 36f, () -> {
                if (fade.getParent() == rootFrame) rootFrame.removeView(fade);
                if (!oldBmp.isRecycled()) oldBmp.recycle();
            });
        }
    }

    @Override
    public void onPrefsChanged() {
        lastRenderedSig = "";
        if (inChatScreen && activeTranscript != null) {
            renderTranscriptUI(activeTranscript, false);
        }
    }

    @Override
    public void onTestBridge(String lan, String ts, String token) {
        api.saveConfig(lan, ts, token);
        netExec.execute(() -> {
            final Models.HealthInfo info = api.checkHealth();
            main.post(() -> {
                if (destroyed) return;
                if (info.ok) {
                    haptics.connected(rootFrame);
                    toast("Connected via " + info.endpointLabel + " (" + info.latencyMs + "ms)");
                    fetchConversations(false);
                } else {
                    haptics.dismiss(rootFrame);
                    toast("Unreachable: " + info.error);
                }
                updateHomeConnState();
                sheets.showSettingsSheet();
            });
        });
    }

    @Override
    public void onToggleAnnotation(final String convId, final String key, final boolean value) {
        runBridgeCall(() -> {
            JSONObject body = new JSONObject();
            body.put(key, value);
            api.updateConversation(convId, body);
            return null;
        }, ignored -> {
            fetchConversations(false);
            if (convId.equals(openConvId)) fetchTranscript(convId, false);
        }, "Update failed: ");
    }

    @Override
    public void onRenameConversation(final String convId, final String title) {
        runBridgeCall(() -> {
            JSONObject body = new JSONObject();
            body.put("title", title);
            api.updateConversation(convId, body);
            return null;
        }, ignored -> {
            fetchConversations(false);
            if (convId.equals(openConvId)) fetchTranscript(convId, false);
        }, "Rename failed: ");
    }

    @Override
    public void onDeleteConversation(final String convId) {
        runBridgeCall(() -> { api.deleteConversation(convId); return null; },
            ignored -> {
                toast("Conversation deleted");
                if (convId.equals(openConvId)) closeChatToHome();
                else fetchConversations(false);
            }, "Delete failed: ");
    }

    @Override
    public void onProceedWithPlan(Models.ArtifactMeta artifact) {
        String title = (artifact != null && !artifact.title.isEmpty()) ? artifact.title : "the plan";
        if (openConvId != null) {
            sendDirectInCurrentChat(openConvId, "Proceed with " + title);
        } else if (chatInput != null) {
            chatInput.setText("Proceed with " + title);
            submitComposer();
        }
    }

    @Override
    public void onRequestPlanChanges(Models.ArtifactMeta artifact, String feedback) {
        String title = (artifact != null && !artifact.title.isEmpty()) ? artifact.title : "the plan";
        String msg = "Regarding " + title + " — requested changes:\n" + feedback;
        if (openConvId != null) {
            sendDirectInCurrentChat(openConvId, msg);
        } else if (chatInput != null) {
            chatInput.setText(msg);
            submitComposer();
        }
    }

    @Override
    public void onQuoteIntoComposer(String label, String quoteText) {
        Models.AttachmentDraft d = new Models.AttachmentDraft();
        d.isQuote = true;
        d.name = label != null ? label : "Quote";
        d.quoteText = quoteText != null ? quoteText : "";
        draftAttachments.add(d);
        if (inChatScreen && openConvId != null && "new".equals(composerTarget)) {
            setComposerTarget("reply");
        }
        renderAttachmentStrip();
        if (chatInput != null) {
            chatInput.requestFocus();
            showKeyboard(chatInput);
        }
    }

    @Override
    public void onOpenUrl(String url) {
        if (url == null || url.trim().isEmpty()) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
            startActivity(i);
        } catch (Exception e) {
            UiWidgets.copyText(this, url);
        }
    }

    public void onOpenFilePreview(String convId, String path, String title) {
        String cid = (convId != null && !convId.isEmpty()) ? convId : (openConvId != null ? openConvId : "");
        if (!cid.isEmpty()) {
            sheets.showFilePreviewSheet(cid, path, title);
        }
    }

    @Override
    public void onOpenImageGallery(String convId, List<Models.MediaItem> gallery, int startIdx) {
        if (mediaViewer != null) {
            mediaViewer.showImageGallery(convId, gallery, startIdx);
        }
    }

    @Override
    public void onOpenPdf(String convId, String title, String urlPath, String fileName) {
        if (mediaViewer != null) {
            mediaViewer.showPdf(convId, title, urlPath, fileName);
        }
    }

    @Override
    public void onOpenSubagent(Models.SubagentItem subagent) {
        if (subagent == null || subagent.id.isEmpty()) return;
        Models.ConversationItem c = new Models.ConversationItem();
        c.id = subagent.id;
        if (subagent.id.startsWith("provider:native:codex:")) c.provider = "codex";
        else if (subagent.id.startsWith("provider:native:claude:")) c.provider = "claude";
        else if (activeTranscript != null && activeTranscript.conversation != null) c.provider = activeTranscript.conversation.provider;
        c.title = !subagent.role.isEmpty() ? subagent.role : ("Subagent " + subagent.id.substring(0, Math.min(8, subagent.id.length())));
        c.derivedState = subagent.derivedState;
        c.statusLabel = subagent.status;
        openConversation(c);
    }

    @Override
    public void loadArtifactText(final String convId, final String filename, final SheetsController.ArtifactCallback cb) {
        runBridgeCall(() -> api.getArtifactContent(convId, filename),
            content -> cb.onLoaded(content, null), err -> cb.onLoaded("", err));
    }

    @Override
    public void loadFilePreview(final String convId, final String path, final SheetsController.FilePreviewCallback cb) {
        runBridgeCall(() -> api.getFilePreview(convId, path),
            fp -> cb.onLoaded(fp, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void loadFilesListing(final String convId, final String query, final SheetsController.FilesListingCallback cb) {
        loadFilesListing(convId, query, "", "", "all", cb);
    }

    @Override
    public void loadFilesListing(final String convId, final String query, final String cwd,
                                 final String dir, final String scope, final SheetsController.FilesListingCallback cb) {
        final String effCwd = (cwd != null && !cwd.isEmpty()) ? cwd : selectedWorkspace;
        runBridgeCall(() -> api.listFiles(convId, query, effCwd, dir, scope),
            listing -> cb.onLoaded(listing, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void onAttachFileEntry(String convId, Models.FileEntry fe) {
        if (fe == null || fe.path == null || fe.path.isEmpty()) return;
        for (Models.AttachmentDraft ex : draftAttachments) {
            if (!ex.isQuote && fe.path.equals(ex.path)) {
                toast("Already attached");
                return;
            }
        }
        Models.AttachmentDraft d = new Models.AttachmentDraft();
        d.id = UUID.randomUUID().toString();
        d.name = fe.name != null && !fe.name.isEmpty() ? fe.name : fe.relPath;
        d.path = fe.path;
        d.mimeType = fe.mimeType != null ? fe.mimeType : "";
        d.sizeBytes = fe.sizeBytes;
        d.urlPath = fe.urlPath != null ? fe.urlPath : "";
        d.thumbUrlPath = fe.thumbUrlPath != null ? fe.thumbUrlPath : "";
        d.status = "ready";
        d.progressPct = 100;
        d.isQuote = false;
        draftAttachments.add(d);
        if (inChatScreen && openConvId != null && "new".equals(composerTarget)) {
            setComposerTarget("reply");
        }
        renderAttachmentStrip();
        haptics.confirm(rootFrame);
        toast("Attached " + d.name);
        if ("image".equals(fe.kind) && !d.thumbUrlPath.isEmpty()) {
            final String draftId = d.id;
            netExec.execute(() -> {
                try {
                    Bitmap bmp = api.fetchBitmap(d.thumbUrlPath, 128);
                    if (bmp != null) {
                        main.post(() -> {
                            if (!destroyed && draftAttachments.contains(d)) {
                                attachThumbs.put(draftId, bmp);
                                renderAttachmentStrip();
                            }
                        });
                    }
                } catch (Exception e) {
                    Log.w("CybrRemote", "Attachment thumbnail fetch failed for " + draftId + ": " + e.getMessage());
                }
            });
        }
    }

    @Override
    public void onUploadFilesRequested(String convId, String workspaceDir, Runnable onComplete) {
        launchFilePickerForTarget(convId, workspaceDir, onComplete);
    }

    @Override
    public void onDeleteUploadedFile(final String convId, final String filePath, final Runnable onDeleted) {
        runBridgeCall(() -> { api.deleteUploadedFile(convId, filePath); return null; },
            ignored -> {
                haptics.tick(rootFrame);
                toast("Deleted uploaded file");
                if (onDeleted != null) onDeleted.run();
            }, "Delete failed: ");
    }

    @Override
    public void loadGitDiff(final String convId, final SheetsController.GitDiffCallback cb) {
        runBridgeCall(() -> api.getGitDiff(convId),
            repos -> cb.onLoaded(repos, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void loadUsageSummary(final SheetsController.UsageCallback cb) {
        runBridgeCall(() -> api.getUsage(),
            usage -> {
                cachedUsage = usage;
                cb.onLoaded(usage, null);
            }, err -> cb.onLoaded(null, err));
    }

    @Override
    public void loadProviderModels(final boolean forceRefresh, final SheetsController.ProviderModelsCallback cb) {
        runBridgeCall(() -> api.getProviderModels(forceRefresh),
            cats -> cb.onLoaded(cats, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void loadProviderLimits(final SheetsController.ProviderLimitsCallback cb) {
        runBridgeCall(() -> api.getProviderLimits(),
            accs -> cb.onLoaded(accs, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void probeProviderLimits(final SheetsController.ProviderLimitsCallback cb) {
        runBridgeCall(() -> api.probeProviderLimits(),
            accs -> cb.onLoaded(accs, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void loadWorkspaces(final SheetsController.WorkspacesCallback cb) {
        runBridgeCall(() -> api.getWorkspaces(),
            listing -> cb.onLoaded(listing, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public Models.ConversationItem getOpenConversationItem() {
        if (activeTranscript != null && activeTranscript.conversation != null) {
            return activeTranscript.conversation;
        }
        if (openConvId != null) {
            for (Models.ConversationItem c : conversations) {
                if (openConvId.equals(c.id)) return c;
            }
        }
        return null;
    }

    private void preloadDiskConversations() {
        transcriptExec.execute(() -> {
            final List<Models.ConversationItem> disk = api.getCachedConversations();
            if (disk == null || disk.isEmpty()) return;
            main.post(() -> {
                if (destroyed || hasCompletedAnyFetch || !conversations.isEmpty()) return;
                conversations.addAll(disk);
                sortConversationsList(conversations);
                updateHomeConnState();
                updateFilterStrip();
                renderHomeList();
            });
        });
    }

    @Override
    public void onHandoffConversation(final String convId, final String targetProvider,
                                      final String targetModel, final String prompt) {
        if (convId == null || convId.isEmpty()) return;
        toast("Handing off to " + targetProvider + "\u2026");
        runBridgeCall(() -> api.handoffConversation(convId, targetProvider, targetModel, chatEngine,
                selectedWorkspace, prompt, getProviderEffort(targetProvider), getProviderApprovalMode(targetProvider)),
            created -> {
                fetchConversations(false);
                if (created != null && !created.id.isEmpty()) openConversation(created);
                else toast("Handoff created");
            }, "Handoff failed: ");
    }

    @Override
    public void onTakeoverInAcp(final Models.ConversationItem conv) {
        onTakeoverInAcpWithPrompt(conv, "", null);
    }

    private void onTakeoverInAcpWithPrompt(final Models.ConversationItem conv,
                                           final String extraPrompt,
                                           final UiWidgets.ActionCallback callback) {
        if (conv == null || conv.id == null || conv.id.isEmpty()) {
            if (callback != null) callback.onComplete(false, "Conversation unavailable");
            return;
        }
        toast("Moving conversation into ACP\u2026");
        final String mdl = (conv.activeModel != null && !conv.activeModel.isEmpty() && !conv.activeModel.contains("-tiered-"))
            ? conv.activeModel : selectedModelId;
        final String promptText = extraPrompt != null ? extraPrompt.trim() : "";
        netExec.execute(() -> {
            try {
                final Models.ConversationItem created = api.handoffConversation(
                    conv.id, "gemini", mdl, "acp", selectedWorkspace, promptText, selectedEffort, selectedApprovalMode);
                main.post(() -> {
                    if (destroyed) return;
                    if (callback != null) callback.onComplete(true, "Continued in ACP");
                    fetchConversations(false);
                    if (created != null && !created.id.isEmpty()) openConversation(created);
                    else toast("Continued in ACP");
                });
            } catch (Exception e) {
                final String msg = e.getMessage() != null ? e.getMessage() : "ACP handoff failed";
                main.post(() -> {
                    if (destroyed) return;
                    if (callback != null) callback.onComplete(false, msg);
                    toast("ACP takeover failed: " + msg);
                });
            }
        });
    }

    @Override
    public void runExtendedGitAction(final String convId, final String workspace, final String action,
                                       final String filePath, final String message, final boolean stageAll,
                                       final String branch, final boolean confirm,
                                       final SheetsController.GitDiffCallback cb) {
        runBridgeCall(() -> api.runGitAction(convId, workspace, action, filePath, message, stageAll, branch, confirm),
            repos -> cb.onLoaded(repos, null), err -> cb.onLoaded(null, err));
    }

    @Override
    public void onClaimBankedReset(final String resetId, final SheetsController.ProviderLimitsCallback cb) {
        runBridgeCall(() -> api.claimAntigravityReset(resetId, ""),
            accs -> { if (cb != null) cb.onLoaded(accs, null); },
            err -> { if (cb != null) cb.onLoaded(null, err); });
    }

    @Override
    public void onRunReviewScope(final String convId, final String scope, final String arg) {
        if (convId == null || convId.isEmpty()) return;
        toast("Starting review\u2026");
        runBridgeCall(() -> {
            JSONObject extra = new JSONObject();
            extra.put("scope", scope != null ? scope : "uncommitted");
            if ("baseBranch".equals(scope)) extra.put("branch", arg);
            else if ("commit".equals(scope)) extra.put("commitSha", arg);
            else if ("custom".equals(scope)) extra.put("instructions", arg);
            api.runChatCommand(convId, "review", "", extra);
            return null;
        }, ignored -> {
            haptics.confirm(rootFrame);
            if (convId.equals(openConvId)) fetchTranscript(convId, false);
        }, "Review failed: ");
    }

    @Override
    public void onRevertCodexTurn(final String convId, final String turnId) {
        if (convId == null || convId.isEmpty() || turnId == null || turnId.isEmpty()) return;
        toast("Reverting thread\u2026");
        runBridgeCall(() -> {
            JSONObject extra = new JSONObject();
            extra.put("beforeTurnId", turnId);
            api.runChatCommand(convId, "revert", "", extra);
            return null;
        }, ignored -> {
            haptics.confirm(rootFrame);
            toast("Thread reverted");
            if (convId.equals(openConvId)) fetchTranscript(convId, false);
        }, "Revert failed: ");
    }

    @Override
    public void onExportConversationMarkdown(final Models.ConversationItem conv, final boolean share) {
        if (conv == null || conv.id.isEmpty()) return;
        if (activeTranscript != null && conv.id.equals(openConvId) && !activeTranscript.items.isEmpty()) {
            MainIoAndExport.shareOrCopyMarkdown(
                this, conv.displayTitle(), MainIoAndExport.buildConversationMarkdown(conv.displayTitle(), activeTranscript.items), share);
            return;
        }
        toast("Loading transcript for export\u2026");
        runBridgeCall(() -> api.getTranscript(conv.id, -1),
            tp -> {
                String md = MainIoAndExport.buildConversationMarkdown(conv.displayTitle(), tp.items);
                MainIoAndExport.shareOrCopyMarkdown(this, conv.displayTitle(), md, share);
            }, "Export failed: ");
    }

    @Override
    public boolean isBackgroundMonitorEnabled() {
        return BridgeMonitorService.isEnabled(this);
    }

    @Override
    public void setBackgroundMonitorEnabled(boolean v) {
        if (v && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, 4421);
            return;
        }
        BridgeMonitorService.syncServiceState(this, v);
        toast(v ? "Background monitor enabled" : "Background monitor disabled");
    }

    private final Runnable sseReconnectRunnable = () -> {
        if (!destroyed && resumed) startSseStream();
    };

    private boolean homeListSseRefreshPending = false;
    private long lastHomeListSseRefreshMs = 0L;
    private final Runnable homeListSseRefreshRunnable = () -> {
        homeListSseRefreshPending = false;
        if (!destroyed && resumed && !inChatScreen) {
            lastHomeListSseRefreshMs = System.currentTimeMillis();
            fetchConversations(false);
        }
    };

    private boolean transcriptSseRefreshPending = false;
    private long lastTranscriptSseRefreshMs = 0L;
    private final Runnable transcriptSseRefreshRunnable = () -> {
        transcriptSseRefreshPending = false;
        if (!destroyed && resumed && inChatScreen && openConvId != null) {
            lastTranscriptSseRefreshMs = System.currentTimeMillis();
            fetchTranscript(openConvId, false);
        }
    };

    private void scheduleTranscriptSseRefresh() {
        if (destroyed || !resumed || !inChatScreen || openConvId == null) return;
        long now = System.currentTimeMillis();
        long elapsed = now - lastTranscriptSseRefreshMs;
        if (elapsed >= 180L) {
            main.removeCallbacks(transcriptSseRefreshRunnable);
            transcriptSseRefreshPending = false;
            lastTranscriptSseRefreshMs = now;
            fetchTranscript(openConvId, false);
            return;
        }
        if (!transcriptSseRefreshPending) {
            transcriptSseRefreshPending = true;
            main.postDelayed(transcriptSseRefreshRunnable, Math.max(80L, 180L - elapsed));
        }
    }

    private void scheduleHomeListSseRefresh(boolean immediate) {
        if (destroyed || !resumed || inChatScreen) return;
        long now = System.currentTimeMillis();
        long elapsed = now - lastHomeListSseRefreshMs;
        if (immediate && elapsed >= 650L) {
            main.removeCallbacks(homeListSseRefreshRunnable);
            homeListSseRefreshPending = false;
            lastHomeListSseRefreshMs = now;
            fetchConversations(false);
            return;
        }
        if (!homeListSseRefreshPending) {
            homeListSseRefreshPending = true;
            long delay = immediate ? Math.max(120L, 650L - elapsed) : 700L;
            main.postDelayed(homeListSseRefreshRunnable, delay);
        }
    }

    private void startSseStream() {
        main.removeCallbacks(sseReconnectRunnable);
        stopSseStream();
        if (destroyed || !resumed) return;
        final String filterConv = inChatScreen && openConvId != null ? openConvId : "";
        activeSse = api.connectEventStream(filterConv, new ApiClient.SseListener() {
            @Override
            public void onEvent(final String eventType, final JSONObject data) {
                if (destroyed || !resumed) return;
                main.post(() -> {
                    if (destroyed || !resumed) return;
                    sseConnected = true;
                    if (!listError.isEmpty()) {
                        listError = "";
                        updateHomeConnState();
                    } else if ("connected".equals(eventType)) {
                        updateHomeConnState();
                    }
                    flushPendingOfflineDrafts();
                    String evConv = data != null ? data.optString("convId", "") : "";
                    if ("commands_changed".equals(eventType) && openConvId != null
                            && (evConv.isEmpty() || evConv.equals(openConvId))) {
                        fetchConversationCommands(openConvId);
                    } else if ("turn_completed".equals(eventType)) {
                        if (inChatScreen && openConvId != null && (evConv.isEmpty() || evConv.equals(openConvId))) {
                            main.removeCallbacks(transcriptSseRefreshRunnable);
                            transcriptSseRefreshPending = false;
                            lastTranscriptSseRefreshMs = System.currentTimeMillis();
                            fetchTranscript(openConvId, false);
                        }
                        if (!evConv.isEmpty() && (!inChatScreen || !evConv.equals(openConvId))) {
                            unreadFinishedIds.add(evConv);
                        }
                        if (!inChatScreen) {
                            scheduleHomeListSseRefresh(true);
                        }
                    } else if ("permission_request".equals(eventType)) {
                        if (inChatScreen && openConvId != null && (evConv.isEmpty() || evConv.equals(openConvId))) {
                            main.removeCallbacks(transcriptSseRefreshRunnable);
                            transcriptSseRefreshPending = false;
                            lastTranscriptSseRefreshMs = System.currentTimeMillis();
                            fetchTranscript(openConvId, false);
                        } else if (!inChatScreen) {
                            if (!evConv.isEmpty()) unreadFinishedIds.remove(evConv);
                            scheduleHomeListSseRefresh(true);
                        }
                    } else if ("transcript_dirty".equals(eventType)) {
                        if (inChatScreen && openConvId != null && (evConv.isEmpty() || evConv.equals(openConvId))) {
                            scheduleTranscriptSseRefresh();
                        } else if (!inChatScreen) {
                            scheduleHomeListSseRefresh(false);
                        }
                    } else if ("conversations_dirty".equals(eventType)) {
                        if (!inChatScreen) {
                            scheduleHomeListSseRefresh(true);
                        }
                    }
                });
            }

            @Override
            public void onDisconnected(Exception error) {
                if (destroyed || !resumed) return;
                sseConnected = false;
                main.removeCallbacks(sseReconnectRunnable);
                main.postDelayed(sseReconnectRunnable, 4000L);
            }
        });
    }

    private void stopSseStream() {
        sseConnected = false;
        main.removeCallbacks(homeListSseRefreshRunnable);
        homeListSseRefreshPending = false;
        main.removeCallbacks(transcriptSseRefreshRunnable);
        transcriptSseRefreshPending = false;
        ApiClient.SseSubscription sub = activeSse;
        activeSse = null;
        if (sub != null) {
            try { sub.close(); } catch (Exception ignored) {}
        }
    }

    private void fetchConversationCommands(final String convId) {
        if (convId == null || convId.isEmpty()) return;
        netExec.execute(() -> {
            try {
                final Models.ProviderCommandsResult res = api.getConversationCommands(convId);
                main.post(() -> {
                    if (destroyed) return;
                    cachedCommandsConvId = convId;
                    cachedConvCommands.clear();
                    cachedConvCommands.addAll(res.commands);
                    if (chatInput != null && chatInput.getText().toString().startsWith("/")) {
                        updateAutocompleteMenu(chatInput.getText().toString());
                    }
                });
            } catch (Exception e) {
                Log.w("CybrRemote", "fetchConversationCommands failed for " + convId + ": " + e.getMessage());
            }
        });
    }

    @Override
    public void onEnterHomeSelectMode(String initialId) {
        homeSelectMode = true;
        selectedHomeIds.clear();
        if (initialId != null && !initialId.isEmpty()) selectedHomeIds.add(initialId);
        if (homeSelectBar != null) homeSelectBar.setVisibility(View.VISIBLE);
        updateHomeSelectBarCount();
        updateFilterStrip();
        renderHomeList(true);
    }

    @Override
    public void onEnterChatTurnSelectMode() {
        toggleTurnSelectMode(true);
    }

    @Override
    public void onOpenSwitchThreadSheet() {
        showThreadSwitcherDialog();
    }

    private void toggleHomeSelectMode(boolean on) {
        homeSelectMode = on;
        selectedHomeIds.clear();
        if (homeSelectBar != null) homeSelectBar.setVisibility(on ? View.VISIBLE : View.GONE);
        updateHomeSelectBarCount();
        updateFilterStrip();
        renderHomeList(true);
    }

    private void updateHomeSelectBarCount() {
        if (homeSelectCountTv != null) {
            homeSelectCountTv.setText(selectedHomeIds.size() + " selected");
        }
    }

    private interface BatchHomeOp {
        void apply(String id) throws Exception;
    }

    private void runBatchHomeConversationOp(final List<String> ids, final String actionLabel,
                                            final BatchHomeOp op, final String verbPast) {
        toggleHomeSelectMode(false);
        netExec.execute(() -> {
            int ok = 0;
            for (String id : ids) {
                try {
                    op.apply(id);
                    ok++;
                } catch (Exception e) {
                    Log.w("CybrRemote", "Batch " + actionLabel + " failed for " + id + ": " + e.getMessage());
                }
            }
            final int doneCount = ok;
            main.post(() -> {
                if (destroyed) return;
                toast(verbPast + " " + doneCount + " conversations");
                fetchConversations(false);
            });
        });
    }

    private void performBatchHomeArchive() {
        if (selectedHomeIds.isEmpty()) return;
        final List<String> ids = new ArrayList<>(selectedHomeIds);
        final boolean targetArchive = !"archived".equals(listFilter);
        runBatchHomeConversationOp(ids, targetArchive ? "archive" : "unarchive", id -> {
            JSONObject body = new JSONObject();
            body.put("archived", targetArchive);
            api.updateConversation(id, body);
        }, targetArchive ? "Archived" : "Unarchived");
    }

    private void performBatchHomeDelete() {
        if (selectedHomeIds.isEmpty()) return;
        final List<String> ids = new ArrayList<>(selectedHomeIds);
        sheets.showConfirmSheet("Delete " + ids.size() + " conversations?",
            "This permanently removes the selected conversations from disk.",
            "Delete", true, () -> runBatchHomeConversationOp(ids, "delete", id -> api.deleteConversation(id), "Deleted"));
    }

    private void showThreadSwitcherDialog() {
        final List<Models.ConversationItem> pool = new ArrayList<>();
        for (Models.ConversationItem c : conversations) {
            if (c.isRunning() && !c.id.equals(openConvId)) pool.add(c);
        }
        for (Models.ConversationItem c : conversations) {
            if (!c.isRunning() && !c.id.equals(openConvId) && !c.archived) {
                pool.add(c);
                if (pool.size() >= 14) break;
            }
        }
        if (pool.isEmpty()) {
            toast("No other conversations available");
            return;
        }
        sheets.showSwitchThreadSheet(pool, openConvId != null ? openConvId : "", unreadFinishedIds,
            conv -> openConversation(conv));
    }

    private void jumpUserPrompt(int delta) {
        if (activeTranscript == null || chatScroll == null || renderedTurnViews.isEmpty()) return;
        List<Integer> userViewIdx = new ArrayList<>();
        for (int i = 0; i < activeTranscript.items.size() && i < renderedTurnViews.size(); i++) {
            if ("user".equals(activeTranscript.items.get(i).kind)) {
                userViewIdx.add(i);
            }
        }
        if (userViewIdx.isEmpty()) {
            toast("No user prompts loaded yet");
            return;
        }
        if (promptJumpCursor < 0 || promptJumpCursor >= userViewIdx.size()) {
            promptJumpCursor = delta < 0 ? userViewIdx.size() - 1 : 0;
        } else {
            promptJumpCursor = Math.max(0, Math.min(userViewIdx.size() - 1, promptJumpCursor + delta));
        }
        int targetIdx = userViewIdx.get(promptJumpCursor);
        View targetView = renderedTurnViews.get(targetIdx);
        if (targetView != null) {
            int y = Math.max(0, targetView.getTop() - dp(12));
            chatScroll.smoothScrollTo(0, y);
            toast("Prompt " + (promptJumpCursor + 1) + " / " + userViewIdx.size());
        }
    }

    private void toggleTurnSelectMode(boolean on) {
        turnSelectMode = on;
        selectedTurnIndices.clear();
        if (turnSelectBar != null) turnSelectBar.setVisibility(on ? View.VISIBLE : View.GONE);
        updateTurnSelectBarCount();
        lastRenderedSig = "";
        if (activeTranscript != null) renderTranscriptUI(activeTranscript, false);
    }

    private void updateTurnSelectBarCount() {
        if (turnSelectCountTv != null) {
            turnSelectCountTv.setText(selectedTurnIndices.size() + " turns selected");
        }
    }

    private void toggleTurnSelection(int stepIdx, View box) {
        if (selectedTurnIndices.contains(stepIdx)) selectedTurnIndices.remove(stepIdx);
        else selectedTurnIndices.add(stepIdx);
        applyTurnSelectionHighlight(stepIdx, box);
        updateTurnSelectBarCount();
    }

    private void applyTurnSelectionHighlight(int stepIdx, View box) {
        if (box == null) return;
        if (turnSelectMode && selectedTurnIndices.contains(stepIdx)) {
            box.setBackground(Theme.rect(Theme.withAlpha(theme.BLUE, theme.lightMode ? 22 : 28), Color.TRANSPARENT, 0, dp(10)));
            box.setPadding(dp(8), dp(6), dp(8), dp(6));
        } else {
            box.setBackground(null);
            box.setPadding(0, 0, 0, 0);
        }
    }

    private void exportSelectedTurnsMarkdown(boolean share) {
        if (activeTranscript == null) return;
        List<Models.TimelineItem> chosen = new ArrayList<>();
        for (Models.TimelineItem ti : activeTranscript.items) {
            if (selectedTurnIndices.isEmpty() || selectedTurnIndices.contains(ti.stepIndex)) {
                chosen.add(ti);
            }
        }
        String title = (activeTranscript.conversation != null)
            ? activeTranscript.conversation.displayTitle() : "Conversation";
        String md = MainIoAndExport.buildConversationMarkdown(title, chosen);
        toggleTurnSelectMode(false);
        MainIoAndExport.shareOrCopyMarkdown(this, title, md, share);
    }

    private void updateOfflineReplayBanner() {
        if (offlineReplayBanner == null || offlineReplayTv == null) return;
        if (pendingOfflineDrafts.isEmpty()) {
            offlineReplayBanner.setVisibility(View.GONE);
        } else {
            offlineReplayTv.setText(pendingOfflineDrafts.size() + " offline draft(s) queued for reconnect");
            offlineReplayBanner.setVisibility(View.VISIBLE);
        }
    }

    private void flushPendingOfflineDrafts() {
        if (replayingOffline || pendingOfflineDrafts.isEmpty()) return;
        replayingOffline = true;
        final String[] head = pendingOfflineDrafts.get(0);
        netExec.execute(() -> {
            try {
                api.sendMessageInChat(head[0], head[1], head[2], head[3], head[4], null, "send");
                main.post(() -> {
                    replayingOffline = false;
                    if (!pendingOfflineDrafts.isEmpty()) pendingOfflineDrafts.remove(0);
                    updateOfflineReplayBanner();
                    toast("Replayed queued offline message");
                    if (head[0].equals(openConvId)) fetchTranscript(head[0], true);
                    flushPendingOfflineDrafts();
                });
            } catch (Exception e) {
                Log.w("CybrRemote", "Offline draft replay failed for " + head[0] + ": " + e.getMessage());
                main.post(() -> replayingOffline = false);
            }
        });
    }

    @Override
    public void hideKeyboard(View v) {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && v != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private void showKeyboard(View v) {
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (imm != null && v != null) imm.showSoftInput(v, InputMethodManager.SHOW_IMPLICIT);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private FrameLayout.LayoutParams matchFrame() {
        return new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    private int dp(float d) {
        return Math.round(d * getResources().getDisplayMetrics().density);
    }
}
