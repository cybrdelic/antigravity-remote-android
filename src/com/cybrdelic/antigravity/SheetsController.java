package com.cybrdelic.antigravity;

import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.concurrent.atomic.AtomicReference;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Antigravity modal sheets & right/bottom drawers:
 * - Overview Panel (Review, Files, Media, Usage + Tasks, Subagents, Background Tasks, Artifacts, Links, Session)
 * - Usage & Context Window Meter Sheet (This Chat Context + 5h/7d/All-Time Local Telemetry)
 * - Workspace & Artifact Files Browser + Rich File Previewer
 * - Media Gallery Grid Sheet
 * - Review Changes Diff Viewer (Agent Edits tab + Git Uncommitted tab + Tap-to-Quote/Comment)
 * - Artifact Reader (+ Image/PDF handoff + Plan Proceed/Request Changes) & Tool Inspector
 * - Model & Composer Target Picker + Settings Sheet + Manage Conversation Sheet
 */
final class SheetsController {
    interface Host {
        Theme theme();
        Haptics haptics();
        ApiClient api();
        SharedPreferences prefs();
        void onNewConversation();
        void onSelectConversation(Models.ConversationItem item);
        void onOpenSettings();
        void onOpenSearch();
        void onOpenUsageSheet();
        void onSetModel(String modelId, String modelLabel);
        String getModelId();
        String getModelLabel();
        default String getSelectedProvider() { return "gemini"; }
        default void setSelectedProvider(String provider) {}
        default String getSelectedEffort() { return ""; }
        default void setSelectedEffort(String effort) {}
        default String getSelectedApprovalMode() { return "ask"; }
        default void setSelectedApprovalMode(String mode) {}
        default String getProviderApprovalMode(String provider) { return getSelectedApprovalMode(); }
        default String getProviderEffort(String provider) { return getSelectedEffort(); }
        default String getProviderModelId(String provider) { return getModelId(); }
        default void setProviderApprovalMode(String provider, String mode) { setSelectedApprovalMode(mode); }
        default void setProviderSettings(String provider, String engine, String model, String effort, String approvalMode) {}
        default void setYoloAllProviders(boolean yolo) {}
        default void loadProviderSettings(Runnable onLoaded) { if (onLoaded != null) onLoaded.run(); }
        default void onOpenProviderSettingsSheet(String focusProvider) {}
        default String getSelectedWorkspace() { return ""; }
        default void setSelectedWorkspace(String cwd) {}
        default void onForkConversation(String convId) {}
        default void loadProviderModels(boolean forceRefresh, ProviderModelsCallback cb) {}
        default void loadProviderLimits(ProviderLimitsCallback cb) {}
        default void probeProviderLimits(ProviderLimitsCallback cb) {}
        default void loadWorkspaces(WorkspacesCallback cb) {}
        String getComposerTarget();
        void setComposerTarget(String target);
        long getUsageBudgetTokens();
        void setUsageBudgetTokens(long tokens);
        void onSetTheme(String themeId, String accentId, boolean keepThemeSheet, String category, int scrollY);
        void onOpenThemeSheet();
        void onPrefsChanged();
        void onTestBridge(String lan, String ts, String token);
        void onToggleAnnotation(String convId, String key, boolean value);
        void onRenameConversation(String convId, String title);
        void onDeleteConversation(String convId);
        void onProceedWithPlan(Models.ArtifactMeta artifact);
        void onRequestPlanChanges(Models.ArtifactMeta artifact, String feedback);
        void onQuoteIntoComposer(String label, String quoteText);
        void onOpenUrl(String url);
        void onOpenImageGallery(String convId, List<Models.MediaItem> gallery, int startIdx);
        void onOpenPdf(String convId, String title, String urlPath, String fileName);
        void onOpenSubagent(Models.SubagentItem subagent);
        void loadArtifactText(String convId, String filename, ArtifactCallback cb);
        void loadFilePreview(String convId, String path, FilePreviewCallback cb);
        void loadFilesListing(String convId, String query, FilesListingCallback cb);
        void loadGitDiff(String convId, GitDiffCallback cb);
        void loadUsageSummary(UsageCallback cb);
        void hideKeyboard(View v);
        List<Models.ConversationItem> getConversations();
        int getInsetTop();
        int getInsetBottom();
        boolean isKeepAwake();
        void setKeepAwake(boolean v);
        boolean isShowThinking();
        void setShowThinking(boolean v);
        boolean isShowTools();
        void setShowTools(boolean v);
        default boolean isNotifyOnComplete() { return false; }
        default void setNotifyOnComplete(boolean v) {}
        default String getOpenConvId() { return ""; }
        default void loadSubagentTranscript(String convId, String subagentId, SubagentTranscriptCallback cb) {}
        default void runGitAction(String convId, String workspace, String action, String filePath, String message, boolean stageAll, GitDiffCallback cb) {}
        default void onRunSlashCommand(String convId, String command) {}
        default void onClearQueue(String convId) {}
        default void onForkConversationWithPrompt(String convId, String prompt) {}
        default void onQueueOrEditPrompt(String prompt) {}
        boolean isHomeSortByRecent();
        void setHomeSortByRecent(boolean v);
        String getChatEngine();
        void setChatEngine(String engine);
        void onSendBtwToMainChat(String text);
        void onBackdropBlurProgress(float progress);
        View getBlurStageView();
        GiBackdropView getGiBackdropView();
        String getGlassMode();
        void setGlassMode(String mode);
        default Models.ConversationItem getOpenConversationItem() { return null; }
        default void onHandoffConversation(String convId, String targetProvider, String targetModel, String prompt) {}
        default void onTakeoverInAcp(Models.ConversationItem conv) {}
        default void runExtendedGitAction(String convId, String workspace, String action, String filePath, String message, boolean stageAll, String branch, boolean confirm, GitDiffCallback cb) {
            runGitAction(convId, workspace, action, filePath, message, stageAll, cb);
        }
        default void onClaimBankedReset(String resetId, ProviderLimitsCallback cb) {}
        default void onRunReviewScope(String convId, String scope, String arg) {}
        default void onRevertCodexTurn(String convId, String turnId) {}
        default void onExportConversationMarkdown(Models.ConversationItem conv, boolean share) {}
        default boolean isBackgroundMonitorEnabled() { return false; }
        default void setBackgroundMonitorEnabled(boolean v) {}
        default void onEnterHomeSelectMode(String initialId) {}
        default void onEnterChatTurnSelectMode() {}
        default void onOpenSwitchThreadSheet() {}
        default void loadFilesListing(String convId, String query, String cwd, String dir, String scope, FilesListingCallback cb) {
            loadFilesListing(convId, query, cb);
        }
        default void onAttachFileEntry(String convId, Models.FileEntry entry) {}
        default void onUploadFilesRequested(String convId, String workspaceDir, Runnable onComplete) {}
        default void onDeleteUploadedFile(String convId, String filePath, Runnable onDeleted) {}
    }

    interface ThreadPickCallback { void onPick(Models.ConversationItem conv); }
    interface TextSubmitCallback { void onSubmit(String value); }

    interface ArtifactCallback { void onLoaded(String content, String error); }
    interface FilePreviewCallback { void onLoaded(Models.FilePreview preview, String error); }
    interface FilesListingCallback { void onLoaded(ApiClient.FilesListing listing, String error); }
    interface GitDiffCallback { void onLoaded(List<Models.GitRepoChanges> repos, String error); }
    interface UsageCallback { void onLoaded(Models.UsageSummary usage, String error); }
    interface ProviderModelsCallback { void onLoaded(List<Models.ProviderModelCatalog> catalogs, String error); }
    interface ProviderLimitsCallback { void onLoaded(List<ProviderLimits.Account> accounts, String error); }
    interface WorkspacesCallback { void onLoaded(ApiClient.WorkspacesListing listing, String error); }
    interface SubagentTranscriptCallback { void onLoaded(Models.TranscriptPayload payload, String error); }
    interface QueuedEditCallback { void onSave(String newText); void onSendNow(String mode); }

    static final ExecutorService SHEET_THUMB_EXEC = Executors.newFixedThreadPool(3);
    static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    final Context ctx;
    final Host host;
    private final SettingsThemeSheets settingsSheets;
    private final FilesAndDiffSheets filesSheets;
    private final FrameLayout modalOverlay;
    private FrameLayout currentSheetFrame;
    private LiquidGlassLensView currentSheetLens;
    private LinearLayout currentSheetCard;
    private LinearLayout currentSheetHdr;
    private int modalGen = 0;
    private boolean modalClosing = false;
    private float backdropBlurProgress = 0f;
    private ValueAnimator backdropBlurAnim;

    private void setBackdropBlurImmediate(float p) {
        if (backdropBlurAnim != null) {
            backdropBlurAnim.cancel();
            backdropBlurAnim = null;
        }
        backdropBlurProgress = Math.max(0f, Math.min(1f, p));
        host.onBackdropBlurProgress(backdropBlurProgress);
    }

    private void animateBackdropBlur(float target) {
        final float clamped = Math.max(0f, Math.min(1f, target));
        if (backdropBlurAnim != null) {
            backdropBlurAnim.cancel();
            backdropBlurAnim = null;
        }
        if (Math.abs(clamped - backdropBlurProgress) < 0.01f) {
            backdropBlurProgress = clamped;
            host.onBackdropBlurProgress(clamped);
            return;
        }
        backdropBlurAnim = ValueAnimator.ofFloat(backdropBlurProgress, clamped);
        backdropBlurAnim.setDuration(clamped > backdropBlurProgress ? 220 : 180);
        backdropBlurAnim.addUpdateListener(anim -> {
            backdropBlurProgress = (Float) anim.getAnimatedValue();
            host.onBackdropBlurProgress(backdropBlurProgress);
        });
        backdropBlurAnim.start();
    }

    private static ScrollView findFirstScrollView(View v) {
        if (v instanceof ScrollView) return (ScrollView) v;
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                ScrollView sv = findFirstScrollView(vg.getChildAt(i));
                if (sv != null) return sv;
            }
        }
        return null;
    }

    SheetsController(Context ctx, Host host, FrameLayout rootFrame) {
        this.ctx = ctx;
        this.host = host;
        this.settingsSheets = new SettingsThemeSheets(this);
        this.filesSheets = new FilesAndDiffSheets(this);

        modalOverlay = new FrameLayout(ctx);
        modalOverlay.setVisibility(View.GONE);
        modalOverlay.setClickable(true);
        modalOverlay.setElevation(Theme.dp(ctx, 40));
        modalOverlay.setOnClickListener(v -> closeModal());
        rootFrame.addView(modalOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isAnyOpen() {
        return modalOverlay.getVisibility() == View.VISIBLE && !modalClosing;
    }

    boolean closeTopmost() {
        if (modalOverlay.getVisibility() == View.VISIBLE && !modalClosing) {
            closeModal();
            return true;
        }
        return false;
    }

    void closeModal() {
        if (modalOverlay.getVisibility() != View.VISIBLE || modalClosing) return;
        modalClosing = true;
        final int gen = ++modalGen;
        animateBackdropBlur(0f);
        if (currentSheetFrame != null) {
            Spring.springTranslate(currentSheetFrame, 0f, Theme.dp(ctx, 44), 820f, 36f);
            Spring.springScale(currentSheetFrame, 0.95f, 820f, 36f);
            Spring.springAlpha(currentSheetFrame, 0f, 760f, 36f, null);
        }
        Spring.springAlpha(modalOverlay, 0f, 760f, 36f, () -> {
            if (modalGen == gen && modalClosing) {
                modalClosing = false;
                modalOverlay.setVisibility(View.GONE);
                modalOverlay.setAlpha(1f);
                modalOverlay.removeAllViews();
                currentSheetFrame = null;
                currentSheetLens = null;
                currentSheetCard = null;
                currentSheetHdr = null;
            }
        });
    }

    MarkdownRenderer.RichCallbacks makeRichCallbacks(final String convId) {
        return new MarkdownRenderer.RichCallbacks() {
            @Override
            public void onImageClick(String urlOrPath, String title) {
                Models.MediaItem mi = makeMediaItemFromUrl(convId, urlOrPath, title);
                closeModal();
                host.onOpenImageGallery(convId, Collections.singletonList(mi), 0);
            }

            @Override
            public void onFileClick(String pathOrUrl, String title) {
                if (convId != null && !convId.isEmpty()) {
                    showFilePreviewSheet(convId, pathOrUrl, title);
                }
            }

            @Override
            public void onLinkClick(String url) {
                host.onOpenUrl(url);
            }
        };
    }

    // --------------------------------------------------------- MODAL SHELL ----

    boolean isModalAlive() {
        return modalOverlay.getVisibility() == View.VISIBLE && !modalClosing;
    }

    int capSheetBodyPx(int targetDp) {
        int desired = Theme.dp(ctx, targetDp);
        int avail = (modalOverlay != null && modalOverlay.getHeight() > Theme.dp(ctx, 260))
            ? (modalOverlay.getHeight() - host.getInsetTop() - host.getInsetBottom() - Theme.dp(ctx, 128))
            : Math.round(ctx.getResources().getDisplayMetrics().heightPixels * 0.62f);
        return Math.max(Theme.dp(ctx, 190), Math.min(desired, avail));
    }

    LinearLayout openBottomSheet(String title, View trailingAction) {
        return openBottomSheet(title, trailingAction, true);
    }

    LinearLayout openBottomSheet(String title, View trailingAction, boolean animateEntrance) {
        Theme th = host.theme();
        if (animateEntrance) host.hideKeyboard(modalOverlay);
        modalClosing = false;
        modalGen++;
        Spring.cancelAll(modalOverlay);
        modalOverlay.setBackgroundColor(!th.lightMode ? 0x78000000 : 0x44000000);

        boolean morphInPlace = !animateEntrance && isModalAlive()
            && currentSheetFrame != null && currentSheetFrame.getParent() == modalOverlay
            && currentSheetCard != null;

        if (morphInPlace) {
            Spring.cancelAll(currentSheetFrame);
            currentSheetFrame.setAlpha(1f);
            currentSheetFrame.setScaleX(1f);
            currentSheetFrame.setScaleY(1f);
            currentSheetFrame.setTranslationY(0f);

            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot snap = FlipAnimator.capture(modalOverlay);
            int count = currentSheetCard.getChildCount();
            if (count > 1) {
                currentSheetCard.removeViews(1, count - 1);
            }
            populateSheetHeader(currentSheetHdr, title, trailingAction, th);
            FlipAnimator.play(modalOverlay, snap, FlipAnimator.layoutConfig(8f, dens));
            final FrameLayout frameRef = currentSheetFrame;
            final LinearLayout sheetRef = currentSheetCard;
            final LiquidGlassLensView lensRef = currentSheetLens;
            final View handleRef = currentSheetCard.getChildCount() > 0 ? currentSheetCard.getChildAt(0) : currentSheetHdr;
            frameRef.post(() -> {
                if (lensRef != null) lensRef.requestRefresh();
                GestureHelper.attachSheetDragDismiss(
                    frameRef, handleRef, findFirstScrollView(sheetRef), host.haptics(),
                    new GestureHelper.SheetDragListener() {
                        @Override public void onDragProgress(float openFraction) {
                            modalOverlay.setAlpha(0.3f + 0.7f * openFraction);
                            setBackdropBlurImmediate(openFraction);
                            if (lensRef != null) lensRef.requestRefresh();
                        }
                        @Override public void onDismiss() {
                            closeModal();
                        }
                    });
            });
            return currentSheetCard;
        }

        modalOverlay.removeAllViews();

        FrameLayout sheetWrap = new FrameLayout(ctx);
        sheetWrap.setClickable(true);
        sheetWrap.setElevation(Theme.dp(ctx, 22));

        LiquidGlassLensView sheetLens = new LiquidGlassLensView(ctx);
        sheetLens.setSources(host.getGiBackdropView(), host.getBlurStageView());
        sheetLens.setOptics(24, 24, 16, 16,
            "subtle".equals(host.getGlassMode()) ? Theme.dp(ctx, 12) : Theme.dp(ctx, 18),
            11f, 2.0f,
            Theme.withAlpha(th.GLASS_SHEET, th.lightMode ? 240 : 232), th.BLUE, th.lightMode);
        sheetWrap.addView(sheetLens, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackgroundColor(Color.TRANSPARENT);
        sheet.setPadding(Theme.dp(ctx, 18), Theme.dp(ctx, 10), Theme.dp(ctx, 18),
            Theme.dp(ctx, 18) + host.getInsetBottom());
        sheetWrap.addView(sheet, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout headerArea = new LinearLayout(ctx);
        headerArea.setOrientation(LinearLayout.VERTICAL);

        View grabHandle = new View(ctx);
        grabHandle.setBackground(Theme.rect(th.GLASS_HIGHLIGHT, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
        LinearLayout.LayoutParams ghLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 38), Theme.dp(ctx, 4));
        ghLp.gravity = Gravity.CENTER_HORIZONTAL;
        ghLp.topMargin = Theme.dp(ctx, 2);
        ghLp.bottomMargin = Theme.dp(ctx, 8);
        headerArea.addView(grabHandle, ghLp);

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(0, 0, 0, Theme.dp(ctx, 10));
        FlipAnimator.tag(hdr, "sheet_hdr");
        populateSheetHeader(hdr, title, trailingAction, th);
        headerArea.addView(hdr);
        sheet.addView(headerArea);

        currentSheetFrame = sheetWrap;
        currentSheetLens = sheetLens;
        currentSheetCard = sheet;
        currentSheetHdr = hdr;

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        lp.leftMargin = Theme.dp(ctx, 8);
        lp.rightMargin = Theme.dp(ctx, 8);
        lp.bottomMargin = Theme.dp(ctx, 6);
        modalOverlay.addView(sheetWrap, lp);
        modalOverlay.setVisibility(View.VISIBLE);
        animateBackdropBlur(1f);
        sheetWrap.post(() -> {
            sheetLens.requestRefresh();
            GestureHelper.attachSheetDragDismiss(
                sheetWrap, headerArea, findFirstScrollView(sheet), host.haptics(),
                new GestureHelper.SheetDragListener() {
                    @Override public void onDragProgress(float openFraction) {
                        modalOverlay.setAlpha(0.3f + 0.7f * openFraction);
                        setBackdropBlurImmediate(openFraction);
                        sheetLens.requestRefresh();
                    }
                    @Override public void onDismiss() {
                        closeModal();
                    }
                });
        });

        if (animateEntrance) {
            modalOverlay.setAlpha(0f);
            Spring.springAlpha(modalOverlay, 1f, 700f, 34f, null);
            sheetWrap.setAlpha(0f);
            sheetWrap.setTranslationY(Theme.dp(ctx, 44));
            sheetWrap.setScaleX(0.96f);
            sheetWrap.setScaleY(0.96f);
            Spring.springAlpha(sheetWrap, 1f, 740f, 34f, null);
            Spring.springTranslate(sheetWrap, 0f, 0f, 800f, 34f);
            Spring.springScale(sheetWrap, 1f, 820f, 32f);
        } else {
            modalOverlay.setAlpha(1f);
            sheetWrap.setAlpha(1f);
            sheetWrap.setTranslationY(0f);
            sheetWrap.setScaleX(1f);
            sheetWrap.setScaleY(1f);
        }
        return sheet;
    }

    private void populateSheetHeader(LinearLayout hdr, String title, View trailingAction, Theme th) {
        hdr.removeAllViews();
        TextView tTv = UiWidgets.boldText(ctx, title, 16f, th.INK);
        tTv.setSingleLine(true);
        tTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        hdr.addView(tTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (trailingAction != null) hdr.addView(trailingAction);

        hdr.addView(UiWidgets.framelessIconBtn(ctx, th, "close", th.MUTED, 16, 32, v -> {
            host.haptics().tick(v);
            closeModal();
        }));
    }

    // --------------------------------------------------------- USAGE METER ----

    void showUsageSheet(final Models.TranscriptPayload currentChat, final Models.UsageSummary initialUsage) {
        final Theme th = host.theme();
        final FrameLayout[] refHolder = new FrameLayout[1];
        refHolder[0] = UiWidgets.framelessIconBtn(ctx, th, "refresh", th.MUTED, 16, 32, v -> {
            host.haptics().tick(v);
            v.setRotation(0f);
            Spring.springRotation(v, 360f, 520f, 28f);
            showUsageSheet(currentChat, null);
        });
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet("Usage & Context", refHolder[0], !morph);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 500)));
        sheet.addView(sv);

        final LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        // Render Current Chat Context Window immediately
        if (currentChat != null && currentChat.context != null) {
            Models.ContextInfo cx = currentChat.context;
            body.addView(sectionHeader("This Chat \u00b7 Context Window"));
            LinearLayout card = makeCardBox();
            body.addView(card);

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            String mLabel = Models.formatModelHuman(cx.activeModel);
            top.addView(UiWidgets.boldText(ctx, mLabel, 13.5f, th.INK),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            String pctStr = String.format(Locale.US, "%.1f%%", cx.contextPct);
            int pctColor = cx.contextPct >= 90 ? th.RED : (cx.contextPct >= 75 ? th.AMBER : th.BLUE_TEXT);
            top.addView(UiWidgets.boldText(ctx, pctStr, 13.5f, pctColor));
            card.addView(top);

            String ratio = Models.formatTokensCompact(cx.contextUsedTokens)
                + " / " + Models.formatTokensCompact(cx.contextLimitTokens) + " tokens";
            TextView rTv = UiWidgets.text(ctx, ratio, 12f, th.MUTED, false);
            rTv.setPadding(0, Theme.dp(ctx, 3), 0, Theme.dp(ctx, 8));
            card.addView(rTv);

            View bar = UiWidgets.buildContextMeterBar(ctx, th, cx.contextPct);
            card.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 5)));

            card.addView(statSpacer());
            card.addView(diagLine("Latest Input", Models.formatTokensCompact(cx.inputTokens)));
            card.addView(diagLine("Cache Read", Models.formatTokensCompact(cx.cacheReadTokens)));
            card.addView(diagLine("Latest Output", Models.formatTokensCompact(cx.outputTokens)));
            card.addView(diagLine("User / Tools", Models.formatTokensCompact(cx.userPromptTokens)
                + " user \u00b7 " + Models.formatTokensCompact(cx.toolPayloadTokens) + " tools"));
            card.addView(diagLine("Chat Cumulative",
                Models.formatTokensCompact(cx.cumulativeInputTokens + cx.cumulativeOutputTokens)
                    + " total \u00b7 " + cx.turnCount + " turns"));
        }

        final LinearLayout limitsHolder = new LinearLayout(ctx);
        limitsHolder.setOrientation(LinearLayout.VERTICAL);
        body.addView(limitsHolder);

        final LinearLayout globalHolder = new LinearLayout(ctx);
        globalHolder.setOrientation(LinearLayout.VERTICAL);
        body.addView(globalHolder);

        final AtomicReference<List<ProviderLimits.Account>> limitsState = new AtomicReference<>();
        final String[] limitsErrState = new String[]{null};
        final Models.UsageSummary[] usageState = new Models.UsageSummary[]{initialUsage};

        final Runnable[] renderLimitsBox = new Runnable[1];
        final Runnable refreshUsageNow = () -> host.loadUsageSummary((usage, error) -> {
            if (!isModalAlive()) return;
            if (usage != null) {
                usageState[0] = usage;
                if (limitsState.get() != null || limitsErrState[0] != null) {
                    renderLimitsBox[0].run();
                }
            }
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot snap = FlipAnimator.capture(globalHolder);
            globalHolder.removeAllViews();
            if (usage != null) {
                populateUsageSummary(globalHolder, usage, currentChat);
            } else if (error != null && initialUsage == null) {
                globalHolder.addView(UiWidgets.text(ctx,
                    "Failed to load usage telemetry: " + error,
                    12.5f, th.RED, false));
            } else if (initialUsage != null) {
                populateUsageSummary(globalHolder, initialUsage, currentChat);
            }
            FlipAnimator.play(globalHolder, snap, FlipAnimator.listConfig(10f, dens));
        });

        renderLimitsBox[0] = () -> {
            if (!isModalAlive()) return;
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot snap = FlipAnimator.capture(limitsHolder);
            limitsHolder.removeAllViews();
            if (limitsState.get() == null && limitsErrState[0] == null) {
                TextView lTv = UiWidgets.text(ctx, "Checking Codex, Claude & Gemini account limits\u2026",
                    12f, th.FAINT, false);
                lTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 4));
                limitsHolder.addView(lTv);
            } else {
                populateProviderLimitsSection(limitsHolder, limitsState.get(), limitsErrState[0], usageState[0], () -> {
                    host.haptics().tick(limitsHolder);
                    float d = ctx.getResources().getDisplayMetrics().density;
                    FlipAnimator.Snapshot s2 = FlipAnimator.capture(limitsHolder);
                    limitsHolder.removeAllViews();
                    TextView pTv = UiWidgets.text(ctx, "Probing live Antigravity, Codex & Claude limits\u2026",
                        12f, th.BLUE_TEXT, false);
                    pTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 6));
                    limitsHolder.addView(pTv);
                    FlipAnimator.play(limitsHolder, s2, FlipAnimator.listConfig(10f, d));
                    host.probeProviderLimits((accs2, err2) -> {
                        if (!isModalAlive()) return;
                        limitsState.set(accs2);
                        limitsErrState[0] = err2;
                        renderLimitsBox[0].run();
                        refreshUsageNow.run();
                    });
                });
            }
            FlipAnimator.play(limitsHolder, snap, FlipAnimator.listConfig(10f, dens));
        };

        renderLimitsBox[0].run();
        host.loadProviderLimits((accounts, err) -> {
            if (!isModalAlive()) return;
            limitsState.set(accounts);
            limitsErrState[0] = err;
            renderLimitsBox[0].run();
        });

        if (initialUsage != null) {
            populateUsageSummary(globalHolder, initialUsage, currentChat);
        } else {
            TextView loading = UiWidgets.text(ctx, "Measuring 5h / 7d local telemetry across providers\u2026",
                12.5f, th.FAINT, false);
            loading.setPadding(0, Theme.dp(ctx, 14), 0, Theme.dp(ctx, 8));
            globalHolder.addView(loading);
        }
        refreshUsageNow.run();
    }

    private static String formatResetCountdown(Instant now, Instant reset) {
        long mins = Math.max(1L, Duration.between(now, reset).toMinutes());
        if (mins >= 1440) return (mins / 1440) + "d " + ((mins % 1440) / 60) + "h";
        if (mins >= 60) return (mins / 60) + "h " + (mins % 60) + "m";
        return mins + "m";
    }

    private Models.ProviderUsageEntry findProviderUsage(Models.UsageSummary usage, String accountId) {
        if (usage == null || usage.byProvider == null) return null;
        String match = "claude-code".equals(accountId) ? "claude" : accountId;
        for (Models.ProviderUsageEntry pe : usage.byProvider) {
            if (match.equalsIgnoreCase(pe.id) || accountId.equalsIgnoreCase(pe.id)) {
                return pe;
            }
        }
        return null;
    }

    private void populateProviderLimitsSection(LinearLayout target, List<ProviderLimits.Account> accounts, String error,
                                               Models.UsageSummary usage, final Runnable onProbeClick) {
        final Theme th = host.theme();
        LinearLayout hdrBar = new LinearLayout(ctx);
        hdrBar.setOrientation(LinearLayout.HORIZONTAL);
        hdrBar.setGravity(Gravity.CENTER_VERTICAL);
        hdrBar.setPadding(0, Theme.dp(ctx, 14), 0, Theme.dp(ctx, 8));
        hdrBar.addView(UiWidgets.boldText(ctx, "ACCOUNT QUOTAS & LIMITS", 11f, th.FAINT),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (onProbeClick != null) {
            TextView refBtn = UiWidgets.text(ctx, "Check Live", 11f, th.BLUE_TEXT, true);
            refBtn.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 4), Theme.dp(ctx, 10), Theme.dp(ctx, 4));
            refBtn.setBackground(Theme.rect(th.BLUE_SUBTLE, Theme.withAlpha(th.BLUE, 85),
                Math.max(1, Theme.dp(ctx, 0.75f)), Theme.dp(ctx, 99)));
            Spring.attachPressSpring(refBtn, 0.94f);
            refBtn.setOnClickListener(v -> onProbeClick.run());
            hdrBar.addView(refBtn);
        }
        target.addView(hdrBar);

        if (error != null && !error.isEmpty() && (accounts == null || accounts.isEmpty())) {
            target.addView(UiWidgets.text(ctx, "Limits unavailable: " + error, 12f, th.FAINT, false));
            return;
        }
        if (accounts == null || accounts.isEmpty()) {
            target.addView(UiWidgets.text(ctx, "No provider quota windows reported yet.", 12f, th.FAINT, false));
            return;
        }
        Instant now = Instant.now();
        long budget = host.getUsageBudgetTokens();
        for (int i = 0; i < accounts.size(); i++) {
            ProviderLimits.Account acc = accounts.get(i);
            Models.ProviderUsageEntry provStats = findProviderUsage(usage, acc.id);

            LinearLayout card = makeCardBox();
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.getLayoutParams();
            if (i > 0) lp.topMargin = Theme.dp(ctx, 8);
            target.addView(card);

            LinearLayout hdr = new LinearLayout(ctx);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            hdr.setGravity(Gravity.CENTER_VERTICAL);
            hdr.addView(UiWidgets.buildProviderChip(ctx, th, acc.id, false));
            if (!acc.plan.isEmpty()) {
                TextView planTv = UiWidgets.text(ctx, " \u00b7 " + acc.plan, 11f, th.MUTED, true);
                planTv.setSingleLine(true);
                planTv.setEllipsize(TextUtils.TruncateAt.END);
                hdr.addView(planTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            } else {
                hdr.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
            }

            boolean isGeminiLocal = "gemini".equals(acc.id) && acc.windows.isEmpty();
            boolean isOk = "ok".equals(acc.status) || "partial".equals(acc.status);
            int stCol = isOk ? th.GREEN : ("stale".equals(acc.status) ? th.AMBER : (isGeminiLocal ? th.BLUE_TEXT : th.FAINT));
            int stBg = isOk ? th.GREEN_BG : ("stale".equals(acc.status) ? th.AMBER_BG : (isGeminiLocal ? th.BLUE_SUBTLE : th.CHIP_BG));
            String stLabel;
            if ("auth_required".equals(acc.status)) stLabel = "Sign in";
            else if ("ok".equals(acc.status)) stLabel = "Live";
            else if ("partial".equals(acc.status)) stLabel = "Partial";
            else if ("stale".equals(acc.status)) {
                String ago = acc.observed != null ? Models.formatIsoRelativeShort(acc.observed.toString()) : "";
                stLabel = ago.isEmpty() ? "Cached" : ("Cached " + ago);
            } else if (isGeminiLocal) {
                stLabel = "Local Load";
            } else if ("claude-code".equals(acc.id) && acc.windows.isEmpty()) {
                stLabel = "Tap Check Live";
            } else {
                stLabel = acc.status.toUpperCase(Locale.US);
            }
            TextView stTv = UiWidgets.boldText(ctx, stLabel, 10f, stCol);
            stTv.setPadding(Theme.dp(ctx, 7), Theme.dp(ctx, 2), Theme.dp(ctx, 7), Theme.dp(ctx, 2));
            stTv.setBackground(Theme.rect(stBg, Color.TRANSPARENT, 0, Theme.dp(ctx, 6)));
            hdr.addView(stTv);
            card.addView(hdr);

            if (!acc.windows.isEmpty()) {
                if (!acc.note.isEmpty() && ("gemini".equals(acc.id) || "codex".equals(acc.id))) {
                    TextView noteTv = UiWidgets.text(ctx, acc.note, 10.5f, th.FAINT, false);
                    noteTv.setPadding(0, Theme.dp(ctx, 5), 0, 0);
                    card.addView(noteTv);
                }
                for (ProviderLimits.Window w : acc.windows) {
                    Double usedVal = w.usedForMeter();
                    double usedPct = usedVal != null ? usedVal : 0.0;
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.VERTICAL);
                    row.setPadding(0, Theme.dp(ctx, 8), 0, Theme.dp(ctx, 2));

                    LinearLayout rowTop = new LinearLayout(ctx);
                    rowTop.setOrientation(LinearLayout.HORIZONTAL);
                    rowTop.addView(UiWidgets.text(ctx, w.label, 12.5f, th.INK, true),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    int pCol = usedPct >= 90 ? th.RED : (usedPct >= 75 ? th.AMBER : th.BLUE_TEXT);
                    String pctFmt = Math.abs(usedPct - Math.rint(usedPct)) < 0.05 ? "%.0f%% used" : "%.1f%% used";
                    rowTop.addView(UiWidgets.boldText(ctx,
                        String.format(Locale.US, pctFmt, usedPct), 12f, pCol));
                    row.addView(rowTop);

                    View bar = UiWidgets.buildContextMeterBar(ctx, th, usedPct);
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 4));
                    bLp.topMargin = Theme.dp(ctx, 4);
                    row.addView(bar, bLp);

                    if (w.reset != null && w.reset.isAfter(now)) {
                        TextView rTv = UiWidgets.text(ctx, "Resets in " + formatResetCountdown(now, w.reset),
                            10.5f, th.FAINT, false);
                        rTv.setPadding(0, Theme.dp(ctx, 3), 0, 0);
                        row.addView(rTv);
                    }
                    card.addView(row);
                }
            } else {
                String msg = !acc.note.isEmpty() ? acc.note
                    : ("auth_required".equals(acc.status)
                        ? "Sign in on PC CLI to enable quota reporting."
                        : ("claude-code".equals(acc.id)
                            ? "Tap Check Live or send a Claude message to pull 5h & 7d rate limits."
                            : "Antigravity CLI hides account %; check /usage on desktop or 5h token load below."));
                TextView emptyTv = UiWidgets.text(ctx, msg, 11.5f, th.FAINT, false);
                emptyTv.setPadding(0, Theme.dp(ctx, 6), 0, 0);
                card.addView(emptyTv);
                if (isGeminiLocal && provStats != null && budget > 0) {
                    double bp = Math.min(100.0, (provStats.window5h.totalTokens * 100.0) / budget);
                    LinearLayout bRow = new LinearLayout(ctx);
                    bRow.setOrientation(LinearLayout.HORIZONTAL);
                    bRow.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 2));
                    bRow.addView(UiWidgets.text(ctx, "5h Token Budget", 11.5f, th.MUTED, true),
                        new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    bRow.addView(UiWidgets.boldText(ctx,
                        Models.formatTokensCompact(provStats.window5h.totalTokens) + " / "
                            + Models.formatTokensCompact(budget) + String.format(Locale.US, " (%.0f%%)", bp),
                        11.5f, th.BLUE_TEXT));
                    card.addView(bRow);
                    View bBar = UiWidgets.buildContextMeterBar(ctx, th, bp);
                    LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 4));
                    bLp.topMargin = Theme.dp(ctx, 3);
                    card.addView(bBar, bLp);
                }
            }

            if (provStats != null) {
                card.addView(statSpacer());
                LinearLayout actRow = new LinearLayout(ctx);
                actRow.setOrientation(LinearLayout.HORIZONTAL);
                actRow.addView(UiWidgets.text(ctx,
                    "5h: " + Models.formatTokensCompact(provStats.window5h.totalTokens) + " (" + provStats.window5h.turns + "t)",
                    11f, th.MUTED, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                actRow.addView(UiWidgets.text(ctx,
                    "7d: " + Models.formatTokensCompact(provStats.window7d.totalTokens) + " (" + provStats.window7d.turns + "t)",
                    11f, th.MUTED, false));
                card.addView(actRow);
                if (!provStats.window7d.byModel.isEmpty()) {
                    Models.ModelUsageRow topM = provStats.window7d.byModel.get(0);
                    String topModelLine = "Top (7d): " + Models.formatModelHuman(topM.model)
                        + " \u00b7 " + Models.formatTokensCompact(topM.totalTokens);
                    TextView tmTv = UiWidgets.text(ctx, topModelLine, 10.5f, th.FAINT, false);
                    tmTv.setPadding(0, Theme.dp(ctx, 2), 0, 0);
                    card.addView(tmTv);
                }
            }

            if ("gemini".equals(acc.id)) {
                List<ProviderLimits.BankedReset> banked = host.api().getLastGeminiBankedResets();
                if (!banked.isEmpty()) {
                    card.addView(statSpacer());
                    for (final ProviderLimits.BankedReset br : banked) {
                        LinearLayout bRow = new LinearLayout(ctx);
                        bRow.setOrientation(LinearLayout.HORIZONTAL);
                        bRow.setGravity(Gravity.CENTER_VERTICAL);
                        bRow.setPadding(0, Theme.dp(ctx, 4), 0, Theme.dp(ctx, 2));
                        LinearLayout bCol = new LinearLayout(ctx);
                        bCol.setOrientation(LinearLayout.VERTICAL);
                        bCol.addView(UiWidgets.boldText(ctx,
                            br.displayLabel.isEmpty() ? "Banked Quota Reset" : br.displayLabel, 11.5f, th.INK));
                        String sub = br.claimable
                            ? ("Available resets: " + Math.max(1, br.remainingCount))
                            : (!br.ineligibleReason.isEmpty() ? br.ineligibleReason : "Not currently eligible");
                        bCol.addView(UiWidgets.text(ctx, sub, 10.5f, th.FAINT, false));
                        bRow.addView(bCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                        if (br.claimable) {
                            TextView claimBtn = UiWidgets.boldText(ctx, "Claim", 11.5f, th.BLUE_TEXT);
                            claimBtn.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
                            claimBtn.setBackground(Theme.hoverBg(th.BLUE_SUBTLE, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
                            Spring.attachPressSpring(claimBtn, 0.94f);
                            claimBtn.setOnClickListener(v -> {
                                host.haptics().confirm(v);
                                claimBtn.setEnabled(false);
                                claimBtn.setText("Claiming\u2026");
                                host.onClaimBankedReset(br.resetId, (accountsOut, err) -> {
                                    if (!isModalAlive()) return;
                                    if (err != null) {
                                        Toast.makeText(ctx, err, Toast.LENGTH_LONG).show();
                                        claimBtn.setEnabled(true);
                                        claimBtn.setText("Claim Reset");
                                    } else {
                                        Toast.makeText(ctx, "Quota reset claimed", Toast.LENGTH_SHORT).show();
                                        host.onOpenUsageSheet();
                                    }
                                });
                            });
                            bRow.addView(claimBtn);
                        }
                        card.addView(bRow);
                    }
                }
            }
        }
    }

    private void populateUsageSummary(final LinearLayout target, final Models.UsageSummary usage,
                                      final Models.TranscriptPayload currentChat) {
        final Theme th = host.theme();
        TextView hdr0 = sectionHeader("Combined 5-Hour & 7-Day Telemetry");
        FlipAnimator.tag(hdr0, "usg:hdr");
        target.addView(hdr0);

        TextView disc = UiWidgets.text(ctx,
            "Aggregated across Gemini, Codex & Claude Code ("
                + usage.conversationCount + " chats, " + usage.runningCount + " active).",
            11.5f, th.FAINT, false);
        disc.setPadding(0, 0, 0, Theme.dp(ctx, 8));
        FlipAnimator.tag(disc, "usg:disc");
        target.addView(disc);

        // 5-hour window card with optional user alert budget bar
        LinearLayout w5Card = makeCardBox();
        FlipAnimator.tag(w5Card, "usg:w5");
        target.addView(w5Card);
        long budget = host.getUsageBudgetTokens();
        LinearLayout w5Top = new LinearLayout(ctx);
        w5Top.setOrientation(LinearLayout.HORIZONTAL);
        w5Top.addView(UiWidgets.boldText(ctx, "5-Hour Window", 13.5f, th.INK),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String w5Right = Models.formatTokensCompact(usage.window5h.totalTokens) + " tokens";
        if (budget > 0) {
            double bp = Math.min(999.0, (usage.window5h.totalTokens * 100.0) / budget);
            w5Right = Models.formatTokensCompact(usage.window5h.totalTokens) + " / "
                + Models.formatTokensCompact(budget) + String.format(Locale.US, " (%.0f%%)", bp);
        }
        w5Top.addView(UiWidgets.boldText(ctx, w5Right, 12.5f, th.BLUE_TEXT));
        w5Card.addView(w5Top);

        if (budget > 0) {
            double bp = Math.min(100.0, (usage.window5h.totalTokens * 100.0) / budget);
            View b = UiWidgets.buildContextMeterBar(ctx, th, bp);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 5));
            bLp.topMargin = Theme.dp(ctx, 7);
            bLp.bottomMargin = Theme.dp(ctx, 7);
            w5Card.addView(b, bLp);
        } else {
            w5Card.addView(statSpacer());
        }
        w5Card.addView(diagLine("Responses / Turns", usage.window5h.responses + " responses \u00b7 " + usage.window5h.turns + " turns"));
        w5Card.addView(diagLine("Uncached Input", Models.formatTokensCompact(usage.window5h.inputTokens)));
        w5Card.addView(diagLine("Cache Read", Models.formatTokensCompact(usage.window5h.cacheReadTokens)));
        w5Card.addView(diagLine("Output", Models.formatTokensCompact(usage.window5h.outputTokens)));
        addModelBreakdownRows(w5Card, usage.window5h);

        // 7-day window card
        LinearLayout w7Card = makeCardBox();
        FlipAnimator.tag(w7Card, "usg:w7");
        LinearLayout.LayoutParams w7Lp = (LinearLayout.LayoutParams) w7Card.getLayoutParams();
        w7Lp.topMargin = Theme.dp(ctx, 10);
        target.addView(w7Card);

        LinearLayout w7Top = new LinearLayout(ctx);
        w7Top.setOrientation(LinearLayout.HORIZONTAL);
        w7Top.addView(UiWidgets.boldText(ctx, "7-Day Window", 13.5f, th.INK),
            new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        w7Top.addView(UiWidgets.boldText(ctx,
            Models.formatTokensCompact(usage.window7d.totalTokens) + " tokens", 12.5f, th.GREEN));
        w7Card.addView(w7Top);
        w7Card.addView(statSpacer());
        w7Card.addView(diagLine("Responses / Turns", usage.window7d.responses + " responses \u00b7 " + usage.window7d.turns + " turns"));
        w7Card.addView(diagLine("All-Time Tracked", Models.formatTokensCompact(usage.allTime.totalTokens) + " tokens"));
        addModelBreakdownRows(w7Card, usage.window7d);

        // Alert threshold chip bar (in-place FLIP update!)
        TextView thHdr = sectionHeader("5h Alert Threshold");
        FlipAnimator.tag(thHdr, "usg:thhdr");
        target.addView(thHdr);
        LinearLayout chips = new LinearLayout(ctx);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        FlipAnimator.tag(chips, "usg:chips");
        long[] vals = {0L, 5_000_000L, 20_000_000L, 50_000_000L, 100_000_000L};
        String[] labels = {"Off", "5M", "20M", "50M", "100M"};
        for (int i = 0; i < vals.length; i++) {
            final long val = vals[i];
            boolean sel = budget == val;
            TextView ch = UiWidgets.text(ctx, labels[i], 12f, sel ? th.ON_BLUE : th.MUTED, sel);
            ch.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 6), Theme.dp(ctx, 12), Theme.dp(ctx, 6));
            ch.setBackground(Theme.rect(sel ? th.BLUE : th.SURFACE, th.BORDER,
                sel ? 0 : Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.rightMargin = Theme.dp(ctx, 6);
            ch.setLayoutParams(cLp);
            Spring.attachPressSpring(ch, 0.94f);
            ch.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setUsageBudgetTokens(val);
                float dens = ctx.getResources().getDisplayMetrics().density;
                FlipAnimator.Snapshot snap = FlipAnimator.capture(target);
                target.removeAllViews();
                populateUsageSummary(target, usage, currentChat);
                FlipAnimator.play(target, snap, FlipAnimator.layoutConfig(6f, dens));
            });
            chips.addView(ch);
        }
        target.addView(chips);
    }

    private void addModelBreakdownRows(LinearLayout card, Models.UsageWindow win) {
        if (win.byModel.isEmpty()) return;
        Theme th = host.theme();
        card.addView(UiWidgets.hairline(ctx, th, 0));
        TextView hdr = UiWidgets.text(ctx, "By Model", 11.5f, th.FAINT, true);
        hdr.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 4));
        card.addView(hdr);

        long maxTok = Math.max(1L, win.totalTokens);
        int limit = Math.min(6, win.byModel.size());
        for (int i = 0; i < limit; i++) {
            Models.ModelUsageRow mr = win.byModel.get(i);
            LinearLayout r = new LinearLayout(ctx);
            r.setOrientation(LinearLayout.VERTICAL);
            r.setPadding(0, Theme.dp(ctx, 3), 0, Theme.dp(ctx, 5));

            LinearLayout rowTop = new LinearLayout(ctx);
            rowTop.setOrientation(LinearLayout.HORIZONTAL);
            rowTop.addView(UiWidgets.text(ctx, Models.formatModelHuman(mr.model), 12f, th.INK, true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            rowTop.addView(UiWidgets.text(ctx,
                Models.formatTokensCompact(mr.totalTokens) + " (" + mr.responses + ")", 11.5f, th.MUTED, false));
            r.addView(rowTop);

            double pct = Math.min(100.0, (mr.totalTokens * 100.0) / maxTok);
            View b = UiWidgets.buildContextMeterBar(ctx, th, pct);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 3));
            bLp.topMargin = Theme.dp(ctx, 3);
            r.addView(b, bLp);
            card.addView(r);
        }
    }

    // ------------------------------------------------------- OVERVIEW PANEL ----

    void showOverviewPanel(final Models.TranscriptPayload payload) {
        if (payload == null) return;
        Theme th = host.theme();
        final String convId = payload.conversation != null ? payload.conversation.id : "";
        LinearLayout sheet = openBottomSheet("Overview", null);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 480)));
        sheet.addView(sv);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        // Launcher rows
        int totAdd = 0, totRem = 0;
        for (Models.FileChangeItem fc : payload.filesChanged) {
            totAdd += fc.added;
            totRem += fc.removed;
        }
        String reviewBadge = payload.filesChanged.isEmpty()
            ? "Check Git & Edits"
            : (payload.filesChanged.size() + " files  +" + totAdd + " -" + totRem);

        body.addView(overviewRow("diff", "Review Changes", reviewBadge,
            payload.filesChanged.isEmpty() ? th.MUTED : th.GREEN, v -> {
                host.haptics().tick(v);
                showReviewChangesSheet(convId, payload.filesChanged);
            }));

        body.addView(overviewRow("folder", "Files & Workspace", "Browse", th.MUTED, v -> {
            host.haptics().tick(v);
            showFilesBrowserSheet(convId);
        }));

        if (!payload.media.isEmpty()) {
            body.addView(overviewRow("image", "Media & Screenshots", payload.media.size() + " items", th.BLUE_TEXT, v -> {
                host.haptics().tick(v);
                showMediaGallerySheet(convId, payload.media);
            }));
        }

        String ctxRight = payload.context != null
            ? (String.format(Locale.US, "%.0f%%  %s", payload.context.contextPct,
                Models.formatTokensCompact(payload.context.contextUsedTokens)))
            : "Meters";
        body.addView(overviewRow("gauge", "Usage & Context", ctxRight, th.BLUE_TEXT, v -> {
            host.haptics().tick(v);
            showUsageSheet(payload, null);
        }));

        // Active Steps / Tasks
        if (!payload.activeSteps.isEmpty()) {
            int done = 0;
            for (Models.StepItem s : payload.activeSteps) {
                if ("done".equals(s.status) || "completed".equals(s.status)) done++;
            }
            body.addView(sectionHeader("Tasks  " + done + "/" + payload.activeSteps.size()));
            for (Models.StepItem s : payload.activeSteps) {
                LinearLayout r = new LinearLayout(ctx);
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 6), Theme.dp(ctx, 4), Theme.dp(ctx, 6));
                ImageView iv = new ImageView(ctx);
                iv.setImageDrawable(new AgIcons(UiWidgets.stepIconName(s.status),
                    UiWidgets.stepIconColor(th, s.status)).size(Theme.dp(ctx, 15)));
                r.addView(iv, new LinearLayout.LayoutParams(Theme.dp(ctx, 15), Theme.dp(ctx, 15)));
                boolean muted = "done".equals(s.status) || "skipped".equals(s.status);
                TextView stTv = UiWidgets.text(ctx, s.title, 13f, muted ? th.MUTED : th.INK, "in_progress".equals(s.status));
                LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                stLp.leftMargin = Theme.dp(ctx, 10);
                r.addView(stTv, stLp);
                body.addView(r);
            }
        }

        // Subagents
        if (!payload.subagents.isEmpty()) {
            body.addView(sectionHeader("Subagents  " + payload.subagents.size()));
            for (final Models.SubagentItem sa : payload.subagents) {
                String label = !sa.role.isEmpty() ? sa.role : ("Subagent " + sa.id.substring(0, Math.min(8, sa.id.length())));
                String right = !sa.status.isEmpty() ? sa.status : sa.derivedState;
                int rColor = "running".equals(sa.derivedState) ? th.GREEN : ("stopped".equals(sa.derivedState) ? th.STOPPED : th.FAINT);
                body.addView(overviewRow("subagent", label, right, rColor, v -> {
                    host.haptics().tick(v);
                    showSubagentSheet(sa);
                }));
            }
        }

        // Background tasks
        if (!payload.backgroundTasks.isEmpty()) {
            body.addView(sectionHeader("Background Tasks  " + payload.backgroundTasks.size()));
            int shown = 0;
            for (final Models.BgTaskItem bt : payload.backgroundTasks) {
                if (shown++ >= 8) break;
                String title = !bt.summary.isEmpty() ? bt.summary : bt.taskId;
                boolean isRun = "RUNNING".equalsIgnoreCase(bt.status);
                boolean isDm = "DAEMON".equalsIgnoreCase(bt.status) || bt.isDaemon;
                int c = isRun ? th.GREEN : (isDm ? th.BLUE_TEXT : th.FAINT);
                String statusRight = isRun ? "LIVE \u00b7 Stream" : (isDm ? "DAEMON" : bt.status);
                body.addView(overviewRow("terminal", title, statusRight, c, v -> {
                    host.haptics().tick(v);
                    if (bt.taskId != null && !bt.taskId.isEmpty() && !convId.isEmpty()) {
                        showLiveLogDrawerSheet(convId, bt.taskId, title);
                        return;
                    }
                    LinearLayout s = openBottomSheet(title, null);
                    ScrollView oSv = new ScrollView(ctx);
                    oSv.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 380)));
                    LinearLayout oBody = new LinearLayout(ctx);
                    oBody.setOrientation(LinearLayout.VERTICAL);
                    String logText = (bt.output != null && !bt.output.isEmpty())
                        ? bt.output : ("Task ID: " + bt.taskId + "\nStatus: " + bt.status + "\nNo output captured yet.");
                    MarkdownRenderer.addCodeBlock(ctx, oBody, "text", logText, th,
                        ctx.getResources().getDisplayMetrics().density, host.haptics());
                    oSv.addView(oBody);
                    s.addView(oSv);
                }));
            }
        }

        // Artifacts
        if (!payload.artifacts.isEmpty()) {
            body.addView(sectionHeader("Artifacts  " + payload.artifacts.size()));
            for (final Models.ArtifactMeta am : payload.artifacts) {
                String ic = "walkthrough".equals(am.kind) ? "book"
                    : ("image".equals(am.kind) ? "image"
                    : ("video".equals(am.kind) ? "video"
                    : ("audio".equals(am.kind) ? "audio" : "doc")));
                String title = (am.title != null && !am.title.isEmpty()) ? am.title : am.name;
                body.addView(overviewRow(ic, title, Models.formatBytesCompact(am.sizeBytes), th.FAINT, v -> {
                    host.haptics().tick(v);
                    openArtifactSmart(convId, am);
                }));
            }
        }

        // Extracted links
        if (!payload.links.isEmpty()) {
            body.addView(sectionHeader("Links  " + payload.links.size()));
            int limit = Math.min(10, payload.links.size());
            for (int i = 0; i < limit; i++) {
                final Models.LinkItem li = payload.links.get(i);
                String t = (li.title != null && !li.title.isEmpty()) ? li.title : li.url;
                body.addView(overviewRow("link", t, "Open", th.BLUE_TEXT, v -> {
                    host.haptics().tick(v);
                    if (li.url.startsWith("http://") || li.url.startsWith("https://")) {
                        host.onOpenUrl(li.url);
                    } else if (li.url.startsWith("file://") || MarkdownRenderer.looksLikeLocalPath(li.url)) {
                        showFilePreviewSheet(convId, MarkdownRenderer.stripFileScheme(li.url), t);
                    } else {
                        UiWidgets.copyText(ctx, li.url);
                    }
                }));
            }
        }

        if (payload.conversation != null) {
            Models.ConversationItem c = payload.conversation;
            body.addView(UiWidgets.hairline(ctx, th, 0));
            body.addView(sectionHeader("Session"));
            body.addView(diagLine("Project", c.projectId.isEmpty() ? "outside-of-project" : c.projectId));
            body.addView(diagLine("Status", payload.statusLabel
                + (payload.statusDetail.isEmpty() ? "" : (" \u00b7 " + payload.statusDetail))));
            if (!c.activeModel.isEmpty()) body.addView(diagLine("Model", Models.formatModelHuman(c.activeModel)));
            body.addView(diagLine("ID", c.id));
        }
        FlipAnimator.staggerIn(body, 12, 0f, Theme.dp(ctx, 10), 0.97f);
    }

    private static Models.MediaItem makeMediaItemFromUrl(String convId, String urlOrPath, String title) {
        Models.MediaItem mi = new Models.MediaItem();
        boolean isVid = MarkdownRenderer.looksLikeVideo(urlOrPath);
        boolean isAud = !isVid && MarkdownRenderer.looksLikeAudio(urlOrPath);
        mi.mediaKind = isVid ? "video" : (isAud ? "audio" : "image");
        mi.mimeType = isVid ? "video/mp4" : (isAud ? "audio/mpeg" : "image/png");
        mi.name = title != null && !title.isEmpty() ? title : (isVid ? "Video" : (isAud ? "Audio" : "Image"));
        mi.urlPath = urlOrPath != null ? urlOrPath : "";
        mi.thumbUrlPath = isVid ? MarkdownRenderer.resolveVideoThumbUrl(convId, mi.urlPath) : "";
        return mi;
    }

    void openArtifactSmart(String convId, Models.ArtifactMeta am) {
        if ("image".equals(am.kind) || "video".equals(am.kind) || "audio".equals(am.kind)) {
            Models.MediaItem mi = new Models.MediaItem();
            mi.name = !am.name.isEmpty() ? am.name : am.fileName;
            mi.path = am.path;
            mi.mimeType = am.mimeType;
            mi.mediaKind = am.kind;
            mi.sizeBytes = am.sizeBytes;
            mi.urlPath = !am.urlPath.isEmpty() ? am.urlPath : MarkdownRenderer.resolveImageUrl(convId, am.path);
            mi.thumbUrlPath = !am.thumbUrlPath.isEmpty()
                ? am.thumbUrlPath
                : ("video".equals(am.kind) ? MarkdownRenderer.resolveVideoThumbUrl(convId, am.path) : "");
            closeModal();
            host.onOpenImageGallery(convId, Collections.singletonList(mi), 0);
            return;
        }
        if ("pdf".equals(am.kind)) {
            String url = !am.urlPath.isEmpty() ? am.urlPath : MarkdownRenderer.resolveImageUrl(convId, am.path);
            String title = !am.title.isEmpty() ? am.title : am.name;
            closeModal();
            host.onOpenPdf(convId, title, url, am.fileName.isEmpty() ? am.name : am.fileName);
            return;
        }
        showArtifactReader(convId, am);
    }

    // --------------------------------------------------- FILES & PREVIEW ----

    void showFilesBrowserSheet(final String rawConvId) {
        filesSheets.showFilesBrowserSheet(rawConvId);
    }

    void showFilePreviewSheet(final String convId, final String path, final String title) {
        filesSheets.showFilePreviewSheet(convId, path, title);
    }

    void showMediaGallerySheet(final String convId, final List<Models.MediaItem> mediaList) {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("Media & Screenshots (" + mediaList.size() + ")", null);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 470)));
        sheet.addView(sv);

        LinearLayout grid = new LinearLayout(ctx);
        grid.setOrientation(LinearLayout.VERTICAL);
        sv.addView(grid);

        int cols = 3;
        LinearLayout row = null;
        for (int i = 0; i < mediaList.size(); i++) {
            if (i % cols == 0) {
                row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = Theme.dp(ctx, 8);
                grid.addView(row, rLp);
            }
            final int idx = i;
            final Models.MediaItem mi = mediaList.get(i);
            final boolean isVid = mi.isVideo();
            final boolean isAud = !isVid && mi.isAudio();

            LinearLayout cell = new LinearLayout(ctx);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
            cell.setClipToOutline(true);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % cols < cols - 1) cLp.rightMargin = Theme.dp(ctx, 8);
            cell.setLayoutParams(cLp);

            FrameLayout mediaBox = new FrameLayout(ctx);
            mediaBox.setBackgroundColor(isVid ? 0xFF0E1015 : th.SURFACE);
            final ImageView iv = new ImageView(ctx);
            iv.setScaleType(isAud ? ImageView.ScaleType.CENTER : ImageView.ScaleType.CENTER_CROP);
            iv.setImageDrawable(new AgIcons(isVid ? "video" : (isAud ? "audio" : "image"),
                isAud ? th.GREEN : th.FAINT).size(Theme.dp(ctx, 24)));
            mediaBox.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            if (isVid) {
                FrameLayout playRing = new FrameLayout(ctx);
                playRing.setBackground(Theme.circle(0xB80A0B0E, 0x66FFFFFF, Math.max(1, Theme.dp(ctx, 1f))));
                ImageView playIc = new ImageView(ctx);
                playIc.setImageDrawable(new AgIcons("play", 0xFFFFFFFF).size(Theme.dp(ctx, 16)));
                playRing.addView(playIc, new FrameLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16), Gravity.CENTER));
                mediaBox.addView(playRing, new FrameLayout.LayoutParams(
                    Theme.dp(ctx, 34), Theme.dp(ctx, 34), Gravity.CENTER));

                TextView vidTag = UiWidgets.boldText(ctx, "VID", 8.5f, 0xFFF4F4F5);
                vidTag.setPadding(Theme.dp(ctx, 5), Theme.dp(ctx, 1.5f), Theme.dp(ctx, 5), Theme.dp(ctx, 1.5f));
                vidTag.setBackground(Theme.rect(0xC00A0B0E, Color.TRANSPARENT, 0, Theme.dp(ctx, 4)));
                FrameLayout.LayoutParams vtLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
                vtLp.topMargin = Theme.dp(ctx, 5);
                vtLp.rightMargin = Theme.dp(ctx, 5);
                mediaBox.addView(vidTag, vtLp);
            } else if (isAud) {
                TextView audTag = UiWidgets.boldText(ctx, "AUD", 8.5f, th.GREEN);
                audTag.setPadding(Theme.dp(ctx, 5), Theme.dp(ctx, 1.5f), Theme.dp(ctx, 5), Theme.dp(ctx, 1.5f));
                audTag.setBackground(Theme.rect(th.GREEN_BG, Color.TRANSPARENT, 0, Theme.dp(ctx, 4)));
                FrameLayout.LayoutParams atLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
                atLp.topMargin = Theme.dp(ctx, 5);
                atLp.rightMargin = Theme.dp(ctx, 5);
                mediaBox.addView(audTag, atLp);
            }
            cell.addView(mediaBox, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 96)));

            TextView cap = UiWidgets.text(ctx, mi.name, 10.5f, th.MUTED, false);
            cap.setSingleLine(true);
            cap.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            cap.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 4), Theme.dp(ctx, 6), Theme.dp(ctx, 5));
            cell.addView(cap);

            cell.setClickable(true);
            Spring.attachPressSpring(cell, 0.96f);
            cell.setOnClickListener(v -> {
                host.haptics().tick(v);
                closeModal();
                host.onOpenImageGallery(convId, mediaList, idx);
            });
            row.addView(cell);

            final String thumbUrl = isVid
                ? (!mi.thumbUrlPath.isEmpty() ? mi.thumbUrlPath
                    : MarkdownRenderer.resolveVideoThumbUrl(convId, !mi.path.isEmpty() ? mi.path : mi.urlPath))
                : (isAud ? "" : (!mi.urlPath.isEmpty() ? mi.urlPath : MarkdownRenderer.resolveImageUrl(convId, mi.path)));
            if (!thumbUrl.isEmpty()) {
                iv.setTag(thumbUrl);
                SHEET_THUMB_EXEC.execute(() -> {
                    try {
                        Bitmap bmp = host.api().fetchBitmap(thumbUrl, 380);
                        MAIN_HANDLER.post(() -> {
                            if (thumbUrl.equals(iv.getTag())) {
                                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                                iv.setAlpha(0f);
                                iv.setImageBitmap(bmp);
                                Spring.springAlpha(iv, 1f, 620f, 34f, null);
                            }
                        });
                    } catch (Exception ignored) {}
                });
            }
        }
        int rem = mediaList.size() % cols;
        if (rem != 0 && row != null) {
            for (int k = rem; k < cols; k++) {
                View blank = new View(ctx);
                LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, Theme.dp(ctx, 10), 1f);
                if (k < cols - 1) bLp.rightMargin = Theme.dp(ctx, 8);
                row.addView(blank, bLp);
            }
        }
        FlipAnimator.staggerIn(grid, 18, 0f, Theme.dp(ctx, 12), 0.92f);
    }

    // --------------------------------------------------------- SUBAGENT SHEET ----

    void showSubagentSheet(final Models.SubagentItem sa) {
        final Theme th = host.theme();
        String title = !sa.role.isEmpty() ? sa.role : "Subagent";
        LinearLayout sheet = openBottomSheet(title, null);

        LinearLayout card = makeCardBox();
        sheet.addView(card);
        card.addView(UiWidgets.buildStatusBadge(ctx, th, sa.derivedState,
            !sa.status.isEmpty() ? sa.status : sa.derivedState));
        card.addView(statSpacer());
        if (!sa.focus.isEmpty()) card.addView(diagLine("Focus", sa.focus));
        if (sa.stepCount > 0) card.addView(diagLine("Steps", String.valueOf(sa.stepCount)));
        if (!sa.updateTime.isEmpty()) card.addView(diagLine("Updated", Models.formatIsoAgo(sa.updateTime)));
        card.addView(diagLine("ID", sa.id));

        final String parentId = host.getOpenConvId();
        if (parentId != null && !parentId.isEmpty() && !sa.id.isEmpty()) {
            sheet.addView(sectionHeader("Subagent Transcript"));
            ScrollView trSv = new ScrollView(ctx);
            trSv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 290)));
            sheet.addView(trSv);

            final LinearLayout trCol = new LinearLayout(ctx);
            trCol.setOrientation(LinearLayout.VERTICAL);
            trSv.addView(trCol);
            trCol.addView(UiWidgets.text(ctx, "Loading subagent transcript\u2026", 12.5f, th.FAINT, false));

            final float dens = ctx.getResources().getDisplayMetrics().density;
            host.loadSubagentTranscript(parentId, sa.id, (payload, error) -> {
                if (!isModalAlive()) return;
                trCol.removeAllViews();
                if (error != null || payload == null) {
                    trCol.addView(UiWidgets.text(ctx, error != null ? error : "Unavailable", 12.5f, th.MUTED, false));
                    return;
                }
                if (payload.items.isEmpty()) {
                    trCol.addView(UiWidgets.text(ctx, "No messages recorded in subagent yet.", 12.5f, th.FAINT, false));
                    return;
                }
                for (Models.TimelineItem ti : payload.items) {
                    if ("user".equals(ti.kind)) {
                        trCol.addView(UiWidgets.buildUserBubble(ctx, th, ti.text));
                    } else {
                        if (ti.activity != null && !ti.activity.steps.isEmpty()) {
                            for (Models.ToolCallItem step : ti.activity.steps) {
                                TextView stv = UiWidgets.text(ctx, "\u2022 " + step.label + ": " + step.summary, 11.5f, th.MUTED, false);
                                stv.setPadding(0, Theme.dp(ctx, 2), 0, Theme.dp(ctx, 2));
                                trCol.addView(stv);
                            }
                        }
                        if (ti.text != null && !ti.text.isEmpty()) {
                            LinearLayout mdHost = new LinearLayout(ctx);
                            mdHost.setOrientation(LinearLayout.VERTICAL);
                            MarkdownRenderer.renderInto(ctx, mdHost, parentId, host.api(), ti.text, th, dens, host.haptics(), null);
                            trCol.addView(mdHost);
                        }
                    }
                }
            });
        }

        if (!sa.id.isEmpty() && !sa.id.contains(":agent:")) {
            TextView openBtn = UiWidgets.boldText(ctx, "Open Full Subagent Thread", 13.5f, th.ON_BLUE);
            openBtn.setGravity(Gravity.CENTER);
            openBtn.setPadding(0, Theme.dp(ctx, 11), 0, Theme.dp(ctx, 11));
            openBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
            openBtn.setClickable(true);
            openBtn.setOnClickListener(v -> {
                host.haptics().confirm(v);
                closeModal();
                host.onOpenSubagent(sa);
            });
            LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            oLp.topMargin = Theme.dp(ctx, 12);
            sheet.addView(openBtn, oLp);
        }
    }

    // ------------------------------------------------- REVIEW CHANGES / DIFF ----

    void showReviewChangesSheet(final String convId, final List<Models.FileChangeItem> agentChanges) {
        filesSheets.showReviewChangesSheet(convId, agentChanges);
    }

    // --------------------------------------------------- ARTIFACT & INSPECTOR ----

    void showArtifactReader(final String convId, final Models.ArtifactMeta am) {
        final Theme th = host.theme();
        String title = (am.title != null && !am.title.isEmpty()) ? am.title : am.name;
        final LinearLayout sheet = openBottomSheet(title, null);
        final TextView loadingTv = UiWidgets.text(ctx, "Loading\u2026", 13f, th.FAINT, false);
        sheet.addView(loadingTv);

        host.loadArtifactText(convId, am.name, (content, error) -> {
            if (!isModalAlive()) return;
            if (error != null) {
                loadingTv.setText("Failed to load: " + error);
                loadingTv.setTextColor(th.RED);
                return;
            }
            FrameLayout copyBtn = UiWidgets.framelessIconBtn(ctx, th, "copy", th.MUTED, 16, 32, v -> {
                host.haptics().tick(v);
                UiWidgets.copyText(ctx, content);
            });
            String t = (am.title != null && !am.title.isEmpty()) ? am.title : am.name;
            LinearLayout newSheet = openBottomSheet(t, copyBtn, false);

            ScrollView sv = new ScrollView(ctx);
            sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 450)));
            newSheet.addView(sv);

            LinearLayout mdCol = new LinearLayout(ctx);
            mdCol.setOrientation(LinearLayout.VERTICAL);
            MarkdownRenderer.renderInto(ctx, mdCol, convId, host.api(), content, th,
                ctx.getResources().getDisplayMetrics().density, host.haptics(), makeRichCallbacks(convId));
            sv.addView(mdCol);

            if ("plan".equals(am.kind)) {
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.topMargin = Theme.dp(ctx, 10);

                TextView pBtn = UiWidgets.boldText(ctx, "Proceed with Plan", 13f, th.ON_BLUE);
                pBtn.setGravity(Gravity.CENTER);
                pBtn.setPadding(0, Theme.dp(ctx, 11), 0, Theme.dp(ctx, 11));
                pBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
                pBtn.setClickable(true);
                pBtn.setOnClickListener(v -> {
                    host.haptics().confirm(v);
                    closeModal();
                    host.onProceedWithPlan(am);
                });
                row.addView(pBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView cBtn = UiWidgets.boldText(ctx, "Request Changes", 13f, th.INK);
                cBtn.setGravity(Gravity.CENTER);
                cBtn.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 11), Theme.dp(ctx, 14), Theme.dp(ctx, 11));
                cBtn.setBackground(Theme.hoverBorderedBg(th.SURFACE, th.SURFACE_HOVER,
                    th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
                cBtn.setClickable(true);
                cBtn.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    showRequestChangesDialog(am);
                });
                LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                cbLp.leftMargin = Theme.dp(ctx, 8);
                row.addView(cBtn, cbLp);
                newSheet.addView(row, rLp);
            }
        });
    }

    void showRequestChangesDialog(final Models.ArtifactMeta am) {
        final Theme th = host.theme();
        String title = "Request Changes \u00b7 " + (!am.title.isEmpty() ? am.title : am.name);
        LinearLayout sheet = openBottomSheet(title, null);

        final EditText fbEt = settingsInput("", "Describe what to change in this plan\u2026");
        fbEt.setSingleLine(false);
        fbEt.setMinLines(3);
        fbEt.setMaxLines(6);
        fbEt.setGravity(Gravity.TOP | Gravity.LEFT);
        sheet.addView(fbEt);

        TextView sendBtn = UiWidgets.boldText(ctx, "Send Plan Feedback", 13.5f, th.ON_BLUE);
        sendBtn.setGravity(Gravity.CENTER);
        sendBtn.setPadding(0, Theme.dp(ctx, 11), 0, Theme.dp(ctx, 11));
        sendBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        sendBtn.setClickable(true);
        sendBtn.setOnClickListener(v -> {
            String fb = fbEt.getText().toString().trim();
            if (fb.isEmpty()) {
                Toast.makeText(ctx, "Enter feedback first", Toast.LENGTH_SHORT).show();
                return;
            }
            host.haptics().confirm(v);
            host.hideKeyboard(fbEt);
            closeModal();
            host.onRequestPlanChanges(am, fb);
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = Theme.dp(ctx, 10);
        sheet.addView(sendBtn, sLp);
    }

    void showToolInspector(final String convId, final Models.ToolCallItem tc) {
        Theme th = host.theme();
        FrameLayout copyBtn = UiWidgets.framelessIconBtn(ctx, th, "copy", th.MUTED, 16, 32, v -> {
            host.haptics().tick(v);
            UiWidgets.copyText(ctx, (tc.args + "\n\n" + tc.output).trim());
        });
        LinearLayout sheet = openBottomSheet(tc.label + " \u00B7 " + tc.summary, copyBtn);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 430)));
        sheet.addView(sv);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        // Action bar (Open file preview, Open Subagent, status badge)
        LinearLayout topActions = new LinearLayout(ctx);
        topActions.setOrientation(LinearLayout.HORIZONTAL);
        topActions.setGravity(Gravity.CENTER_VERTICAL);
        topActions.setPadding(0, 0, 0, Theme.dp(ctx, 10));
        if ("STOPPED".equalsIgnoreCase(tc.status)) {
            topActions.addView(UiWidgets.buildStatusBadge(ctx, th, "stopped", "Stopped"));
        } else if ("RUNNING".equalsIgnoreCase(tc.status)) {
            topActions.addView(UiWidgets.buildStatusBadge(ctx, th, "running", "Running"));
        } else if ("WAITING".equalsIgnoreCase(tc.status)) {
            topActions.addView(UiWidgets.buildStatusBadge(ctx, th, "waiting_input", "Needs Answer"));
        } else if ("DAEMON".equalsIgnoreCase(tc.status)) {
            topActions.addView(UiWidgets.buildStatusBadge(ctx, th, "waiting_input", "Background Daemon"));
        }
        topActions.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

        final String extractedTaskId = extractTaskIdFromText(tc.output);
        if (!extractedTaskId.isEmpty() && !convId.isEmpty()) {
            TextView liveLogBtn = UiWidgets.boldText(ctx, "Live Log", 12f, th.GREEN);
            liveLogBtn.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
            liveLogBtn.setBackground(Theme.rect(th.GREEN_BG, Color.TRANSPARENT, 0, Theme.dp(ctx, 7)));
            LinearLayout.LayoutParams llLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llLp.rightMargin = Theme.dp(ctx, 6);
            liveLogBtn.setLayoutParams(llLp);
            liveLogBtn.setOnClickListener(v -> {
                host.haptics().tick(v);
                showLiveLogDrawerSheet(convId, extractedTaskId, tc.summary.isEmpty() ? tc.label : tc.summary);
            });
            topActions.addView(liveLogBtn);
        }
        if (!tc.filePath.isEmpty() && !convId.isEmpty()) {
            TextView openFile = UiWidgets.boldText(ctx, "Open File", 12f, th.BLUE_TEXT);
            openFile.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
            openFile.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 7)));
            openFile.setOnClickListener(v -> {
                host.haptics().tick(v);
                showFilePreviewSheet(convId, tc.filePath, tc.fileName.isEmpty() ? tc.summary : tc.fileName);
            });
            topActions.addView(openFile);
        }
        if (!tc.subagentConvId.isEmpty()) {
            TextView openSa = UiWidgets.boldText(ctx, "Open Subagent \u203a", 12f, th.BLUE_TEXT);
            openSa.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
            openSa.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 7)));
            openSa.setOnClickListener(v -> {
                host.haptics().tick(v);
                Models.SubagentItem sa = new Models.SubagentItem();
                sa.id = tc.subagentConvId;
                sa.role = tc.summary;
                closeModal();
                host.onOpenSubagent(sa);
            });
            topActions.addView(openSa);
        }
        if (topActions.getChildCount() > 1) body.addView(topActions);

        if (!tc.questions.isEmpty()) {
            for (Models.QuestionSpec q : tc.questions) {
                LinearLayout qBox = makeCardBox();
                LinearLayout.LayoutParams qLp = (LinearLayout.LayoutParams) qBox.getLayoutParams();
                qLp.bottomMargin = Theme.dp(ctx, 10);
                qBox.addView(UiWidgets.boldText(ctx, q.question, 13.5f, th.INK));
                for (int oi = 0; oi < q.options.size(); oi++) {
                    TextView optTv = UiWidgets.text(ctx, (oi + 1) + ". " + q.options.get(oi), 12.5f, th.MUTED, false);
                    optTv.setPadding(0, Theme.dp(ctx, 4), 0, 0);
                    qBox.addView(optTv);
                }
                body.addView(qBox);
            }
        }

        if (!tc.media.isEmpty()) {
            body.addView(UiWidgets.text(ctx, "Media (" + tc.media.size() + ")", 12f, th.FAINT, true));
            View strip = UiWidgets.buildInlineMediaStrip(ctx, th, host.api(), convId, tc.media, 120, 88,
                new UiWidgets.StepActionListener() {
                    @Override
                    public void onMediaClick(List<Models.MediaItem> gallery, int index) {
                        closeModal();
                        host.onOpenImageGallery(convId, gallery, index);
                    }
                    @Override public void onSubagentClick(String id, String t) {}
                }, host.haptics());
            if (strip != null) body.addView(strip);
        }

        float dens = ctx.getResources().getDisplayMetrics().density;
        if (tc.diffSnippet != null && !tc.diffSnippet.isEmpty()) {
            MarkdownRenderer.addCodeBlock(ctx, body, "diff", tc.diffSnippet, th, dens, host.haptics());
        }
        if (tc.args != null && !tc.args.isEmpty()) {
            body.addView(UiWidgets.text(ctx, "Arguments", 12f, th.FAINT, true));
            MarkdownRenderer.addCodeBlock(ctx, body, "json", tc.args, th, dens, host.haptics());
        }
        if (tc.output != null && !tc.output.isEmpty()) {
            body.addView(UiWidgets.text(ctx, "Output", 12f, th.FAINT, true));
            MarkdownRenderer.addCodeBlock(ctx, body, "text", tc.output, th, dens, host.haptics());
        }
    }

    // ----------------------------------- PROVIDER, MODEL, EFFORT & WORKSPACE ----

    void showModelPicker(final boolean inActiveChat) {
        showModelPicker(inActiveChat, null, false);
    }

    void showModelPicker(final boolean inActiveChat, final String overrideProvider, final boolean forceRefresh) {
        final Theme th = host.theme();
        final String activeProv = overrideProvider != null && !overrideProvider.isEmpty()
            ? overrideProvider
            : host.getSelectedProvider();

        FrameLayout refreshBtn = UiWidgets.framelessIconBtn(ctx, th, "refresh", th.MUTED, 16, 32, v -> {
            host.haptics().tick(v);
            v.setRotation(0f);
            Spring.springRotation(v, 360f, 520f, 28f);
            showModelPicker(inActiveChat, activeProv, true);
        });
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet("Provider, Model & Mode", refreshBtn, !morph);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(510)));
        sheet.addView(sv);

        final LinearLayout content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        sv.addView(content);

        if (inActiveChat) {
            TextView ctHdr = UiWidgets.text(ctx, "Send Message Target", 12f, th.MUTED, true);
            ctHdr.setPadding(0, 0, 0, Theme.dp(ctx, 6));
            content.addView(ctHdr);

            LinearLayout seg = new LinearLayout(ctx);
            seg.setOrientation(LinearLayout.HORIZONTAL);
            seg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
            seg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.bottomMargin = Theme.dp(ctx, 10);
            content.addView(seg, sLp);

            final String[][] targets = {
                {"reply", "Reply here"},
                {"new", "New chat"},
                {"followup", "Fork / Next"}
            };
            final TextView[] segViews = new TextView[targets.length];
            for (int idx = 0; idx < targets.length; idx++) {
                final int pos = idx;
                final String[] tg = targets[idx];
                boolean active = tg[0].equals(host.getComposerTarget());
                TextView t = UiWidgets.text(ctx, tg[1], 12f, active ? th.INK : th.FAINT, active);
                t.setGravity(Gravity.CENTER);
                t.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
                if (active) t.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                Spring.attachPressSpring(t, 0.96f);
                t.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    host.setComposerTarget(tg[0]);
                    for (int k = 0; k < segViews.length; k++) {
                        boolean a = (k == pos);
                        segViews[k].setTextColor(a ? th.INK : th.FAINT);
                        segViews[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                        segViews[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)) : null);
                        if (a) Spring.pop(segViews[k], 0.94f);
                    }
                });
                segViews[idx] = t;
                seg.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
        }

        // Provider Selector Tabs
        TextView pHdr = UiWidgets.text(ctx, "Runtime Provider", 12f, th.MUTED, true);
        pHdr.setPadding(0, 0, 0, Theme.dp(ctx, 6));
        content.addView(pHdr);

        LinearLayout pSeg = new LinearLayout(ctx);
        pSeg.setOrientation(LinearLayout.HORIZONTAL);
        pSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        pSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.bottomMargin = Theme.dp(ctx, 12);
        content.addView(pSeg, psLp);

        final String[][] provs = {
            {"gemini", "Gemini", "gemini"},
            {"codex", "Codex", "codex"},
            {"claude-code", "Claude Code", "claude"}
        };
        final String normalizedActiveProv = "claude".equalsIgnoreCase(activeProv) || "claude-code".equalsIgnoreCase(activeProv)
            ? "claude-code" : ("codex".equalsIgnoreCase(activeProv) ? "codex" : "gemini");

        for (final String[] pv : provs) {
            boolean act = pv[0].equals(normalizedActiveProv);
            LinearLayout tab = new LinearLayout(ctx);
            tab.setOrientation(LinearLayout.HORIZONTAL);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 7), Theme.dp(ctx, 4), Theme.dp(ctx, 7));
            if (act) tab.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            tab.setClickable(true);
            Spring.attachPressSpring(tab, 0.95f);

            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(new AgIcons(pv[2], act ? th.INK : th.FAINT).size(Theme.dp(ctx, 13)));
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 13), Theme.dp(ctx, 13));
            iLp.rightMargin = Theme.dp(ctx, 5);
            tab.addView(iv, iLp);
            tab.addView(UiWidgets.text(ctx, pv[1], 12f, act ? th.INK : th.FAINT, act));

            tab.setOnClickListener(v -> {
                host.haptics().tick(v);
                String chosenProv = "claude-code".equals(pv[0]) ? "claude" : pv[0];
                host.setSelectedProvider(chosenProv);
                showModelPicker(inActiveChat, pv[0], false);
            });
            pSeg.addView(tab, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }

        final LinearLayout modelsHolder = new LinearLayout(ctx);
        modelsHolder.setOrientation(LinearLayout.VERTICAL);
        content.addView(modelsHolder);

        List<Models.ProviderModelCatalog> cached = host.api().getCachedProviderModels();
        boolean cachedHasActiveModels = false;
        if (cached != null) {
            for (Models.ProviderModelCatalog c : cached) {
                if (normalizedActiveProv.equals(c.id) && !c.models.isEmpty()) {
                    cachedHasActiveModels = true;
                    break;
                }
            }
        }
        boolean autoRecoverEmpty = !forceRefresh && cached != null && !cachedHasActiveModels && !"gemini".equals(normalizedActiveProv);
        if (!forceRefresh && !autoRecoverEmpty && cached != null && !cached.isEmpty()) {
            populateProviderModelsBody(modelsHolder, inActiveChat, normalizedActiveProv, cached, null);
        } else {
            modelsHolder.addView(UiWidgets.text(ctx, "Loading models from host bridge\u2026", 12.5f, th.FAINT, false));
            host.loadProviderModels(forceRefresh || autoRecoverEmpty, (catalogs, err) -> {
                if (!isModalAlive()) return;
                float dens = ctx.getResources().getDisplayMetrics().density;
                FlipAnimator.Snapshot snap = FlipAnimator.capture(modelsHolder);
                modelsHolder.removeAllViews();
                populateProviderModelsBody(modelsHolder, inActiveChat, normalizedActiveProv, catalogs, err);
                FlipAnimator.play(modelsHolder, snap, FlipAnimator.listConfig(8f, dens));
            });
        }
    }

    private void populateProviderModelsBody(final LinearLayout target, final boolean inActiveChat,
                                            final String provId, final List<Models.ProviderModelCatalog> catalogs,
                                            final String error) {
        final Theme th = host.theme();
        Models.ProviderModelCatalog cat = null;
        if (catalogs != null) {
            for (Models.ProviderModelCatalog c : catalogs) {
                if (provId.equals(c.id)) { cat = c; break; }
            }
        }

        List<Models.ProviderModelSpec> specs = new ArrayList<>();
        if (cat != null && !cat.models.isEmpty()) {
            specs.addAll(cat.models);
        } else if ("gemini".equals(provId)) {
            String[][] fallbacks = {
                {"gemini-4-neon-high", "Gemini 4 Neon (High)", "Deep reasoning and complex architecture"},
                {"gemini-4-neon-xhigh", "Gemini 4 Neon (XHigh)", "Maximum frontier reasoning and architecture"},
                {"gemini-4-carbon-high", "Gemini 4 Carbon (High)", "High-precision synthesis and audits"},
                {"orchestrator", "Orchestrator", "Planner + fast executor handoff"},
                {"gemini-4-hydrogen-high", "Gemini 4 Hydrogen (High)", "Fast everyday coding"},
                {"flash", "Flash", "Low-latency execution"},
                {"flash_lite", "Flash Lite", "Ultra-fast lightweight tasks"}
            };
            for (String[] f : fallbacks) {
                Models.ProviderModelSpec s = new Models.ProviderModelSpec();
                s.id = f[0]; s.label = f[1]; s.description = f[2];
                specs.add(s);
            }
        } else {
            String hint = error != null && !error.isEmpty() ? error
                : (cat != null ? ("Status: " + cat.status + " (" + cat.reason + ")") : "Runtime not detected on bridge.");
            target.addView(UiWidgets.text(ctx, hint, 12.5f, th.AMBER, false));
        }

        String curModel = host.getModelId();
        Models.ProviderModelSpec selectedSpec = null;
        for (Models.ProviderModelSpec s : specs) {
            if (s.id.equals(curModel)) { selectedSpec = s; break; }
        }
        if (selectedSpec == null && !specs.isEmpty()) {
            for (Models.ProviderModelSpec s : specs) {
                if (s.isDefault) { selectedSpec = s; break; }
            }
            if (selectedSpec == null) selectedSpec = specs.get(0);
        }

        for (final Models.ProviderModelSpec m : specs) {
            boolean sel = selectedSpec != null && m.id.equals(selectedSpec.id) && m.id.equals(curModel);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 9), Theme.dp(ctx, 12), Theme.dp(ctx, 9));
            row.setBackground(Theme.hoverBg(sel ? th.SURFACE_HOVER : Color.TRANSPARENT,
                th.SURFACE_HOVER, Theme.dp(ctx, 10)));
            row.setClickable(true);
            Spring.attachPressSpring(row, 0.98f);

            row.setOnClickListener(v -> {
                host.haptics().tick(v);
                String chosenProv = "claude-code".equals(provId) ? "claude" : provId;
                host.setSelectedProvider(chosenProv);
                String nextEff = host.getSelectedEffort();
                if (!m.efforts.isEmpty() && (nextEff.isEmpty() || !m.efforts.contains(nextEff))) {
                    nextEff = !m.defaultEffort.isEmpty() ? m.defaultEffort : m.efforts.get(0);
                }
                if (m.efforts.isEmpty()) nextEff = "";
                host.setSelectedEffort(nextEff);
                String chosenLabel = (m.label != null && !m.label.trim().isEmpty())
                    ? m.label.trim()
                    : Models.formatModelHuman(m.id);
                host.onSetModel(m.id, chosenLabel);
                if (m.efforts.isEmpty()) {
                    closeModal();
                } else {
                    showModelPicker(inActiveChat, provId, false);
                }
            });

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            LinearLayout titleLine = new LinearLayout(ctx);
            titleLine.setOrientation(LinearLayout.HORIZONTAL);
            titleLine.setGravity(Gravity.CENTER_VERTICAL);
            String titleStr = (m.label != null && !m.label.trim().isEmpty())
                ? m.label.trim()
                : Models.formatModelHuman(m.id);
            titleLine.addView(UiWidgets.text(ctx, titleStr, 14f, th.INK, true));
            if (m.isDefault) {
                TextView defTag = UiWidgets.boldText(ctx, "Default", 9.5f, th.BLUE_TEXT);
                defTag.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 1.5f), Theme.dp(ctx, 6), Theme.dp(ctx, 1.5f));
                defTag.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 5)));
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                dlp.leftMargin = Theme.dp(ctx, 7);
                titleLine.addView(defTag, dlp);
            }
            col.addView(titleLine);

            String sub = !m.description.isEmpty() ? m.description : m.id;
            if (!m.efforts.isEmpty()) sub += " \u00b7 Supports reasoning effort";
            TextView subTv = UiWidgets.text(ctx, sub, 11.5f, th.FAINT, false);
            subTv.setMaxLines(2);
            subTv.setEllipsize(TextUtils.TruncateAt.END);
            col.addView(subTv);
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (sel) {
                ImageView ck = new ImageView(ctx);
                ck.setImageDrawable(new AgIcons("check", th.BLUE_TEXT).size(Theme.dp(ctx, 16)));
                row.addView(ck, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));
            }
            target.addView(row);
        }

        // Reasoning Effort chips when selected model supports effort levels
        if (selectedSpec != null && !selectedSpec.efforts.isEmpty()) {
            target.addView(sectionHeader("Reasoning Effort"));
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout chips = new LinearLayout(ctx);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            String curEff = host.getSelectedEffort();
            if (curEff.isEmpty() || !selectedSpec.efforts.contains(curEff)) {
                curEff = !selectedSpec.defaultEffort.isEmpty() ? selectedSpec.defaultEffort : selectedSpec.efforts.get(0);
            }
            for (final String eff : selectedSpec.efforts) {
                boolean selEff = eff.equals(curEff);
                TextView ch = UiWidgets.text(ctx, eff, 12f, selEff ? th.ON_BLUE : th.MUTED, selEff);
                ch.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 6), Theme.dp(ctx, 12), Theme.dp(ctx, 6));
                ch.setBackground(Theme.rect(selEff ? th.BLUE : th.SURFACE, th.BORDER,
                    selEff ? 0 : Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 9)));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                clp.rightMargin = Theme.dp(ctx, 6);
                ch.setLayoutParams(clp);
                Spring.attachPressSpring(ch, 0.94f);
                ch.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    host.setSelectedEffort(eff);
                    showModelPicker(inActiveChat, provId, false);
                });
                chips.addView(ch);
            }
            hsv.addView(chips);
            target.addView(hsv);
        }

        // Permission & Approval Mode for ALL providers (Gemini ACP, Codex, Claude Code)
        final String provKey = Models.normalizeProviderKey(provId);
        target.addView(sectionHeader("Permission & Approval Mode (YOLO)"));
        HorizontalScrollView hsvAppr = new HorizontalScrollView(ctx);
        hsvAppr.setHorizontalScrollBarEnabled(false);
        LinearLayout mChips = new LinearLayout(ctx);
        mChips.setOrientation(LinearLayout.HORIZONTAL);
        final String curAppr = Models.normalizeApprovalMode(host.getSelectedApprovalMode());
        final String[][] modes = {
            {"ask", "Ask Approvals"},
            {"auto", "Auto Edits"},
            {"plan", "Plan / Read-Only"},
            {"yolo", "\u26A1 YOLO Bypass"}
        };
        for (final String[] md : modes) {
            final boolean selM = md[0].equals(curAppr);
            final boolean isYoloChip = "yolo".equals(md[0]);
            int fg = selM ? (isYoloChip ? Color.WHITE : th.ON_BLUE) : (isYoloChip ? th.AMBER : th.MUTED);
            int bg = selM ? (isYoloChip ? th.AMBER : th.BLUE) : th.SURFACE;
            int stroke = selM ? 0 : Math.max(1, Theme.dp(ctx, 1f));
            TextView ch = UiWidgets.text(ctx, md[1], 11.5f, fg, selM || isYoloChip);
            ch.setPadding(Theme.dp(ctx, 11), Theme.dp(ctx, 6), Theme.dp(ctx, 11), Theme.dp(ctx, 6));
            ch.setBackground(Theme.rect(bg, isYoloChip && !selM ? th.AMBER : th.BORDER, stroke, Theme.dp(ctx, 9)));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.rightMargin = Theme.dp(ctx, 6);
            ch.setLayoutParams(clp);
            Spring.attachPressSpring(ch, 0.94f);
            ch.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setSelectedApprovalMode(md[0]);
                showModelPicker(inActiveChat, provId, false);
            });
            mChips.addView(ch);
        }
        hsvAppr.addView(mChips);
        target.addView(hsvAppr);

        boolean isClaudeProv = "claude".equals(provKey);
        boolean isCodexProv = "codex".equals(provKey);
        boolean isGeminiProv = "gemini".equals(provKey);
        if (isClaudeProv && "yolo".equals(curAppr)) {
            TextView yoloNote = UiWidgets.text(ctx,
                "YOLO (bypassPermissions) auto-approves all tools and skips AskUserQuestion prompts.",
                11f, th.AMBER, false);
            LinearLayout.LayoutParams ynLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ynLp.topMargin = Theme.dp(ctx, 6);
            target.addView(yoloNote, ynLp);
        } else if (isCodexProv && "yolo".equals(curAppr)) {
            TextView codexYoloNote = UiWidgets.text(ctx,
                "YOLO active: Codex runs with approvalPolicy=never & sandbox=danger-full-access.",
                11f, th.AMBER, false);
            LinearLayout.LayoutParams ynLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ynLp.topMargin = Theme.dp(ctx, 6);
            target.addView(codexYoloNote, ynLp);
        } else if (isGeminiProv) {
            boolean isAcpEng = "acp".equalsIgnoreCase(host.getChatEngine());
            if (!isAcpEng && ("yolo".equals(curAppr) || "plan".equals(curAppr) || "auto".equals(curAppr))) {
                TextView switchAcp = UiWidgets.text(ctx,
                    "New chats use Desktop Sync (PC IDE policy). Tap to switch to Interactive ACP for phone YOLO & approvals \u203a",
                    11f, th.AMBER, true);
                switchAcp.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 7), Theme.dp(ctx, 10), Theme.dp(ctx, 7));
                switchAcp.setBackground(Theme.rect(th.SURFACE, th.AMBER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
                switchAcp.setClickable(true);
                Spring.attachPressSpring(switchAcp, 0.97f);
                switchAcp.setOnClickListener(v -> {
                    host.haptics().confirm(v);
                    host.setChatEngine("acp");
                    showModelPicker(inActiveChat, provId, false);
                });
                LinearLayout.LayoutParams ynLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ynLp.topMargin = Theme.dp(ctx, 6);
                target.addView(switchAcp, ynLp);
            } else {
                String gHint = isAcpEng
                    ? ("yolo".equals(curAppr)
                        ? "Interactive ACP YOLO: tool requests auto-approve remotely while questions stay interactive."
                        : "Interactive ACP applies mode (" + Models.approvalModeHumanLabel(curAppr) + ") and thinking level live.")
                    : "Desktop Sync mirrors your PC Antigravity IDE.";
                TextView gTv = UiWidgets.text(ctx, gHint, 11f, "yolo".equals(curAppr) ? th.AMBER : th.FAINT, false);
                LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                gLp.topMargin = Theme.dp(ctx, 6);
                target.addView(gTv, gLp);
            }
        }

        target.addView(overviewRow("settings", "All Provider Settings & Defaults",
            "Configure Gemini, Codex & Claude YOLO/effort defaults", th.BLUE_TEXT, v -> {
                host.haptics().tick(v);
                settingsSheets.showProviderSettingsSheet(provKey);
            }));

        target.addView(UiWidgets.hairline(ctx, th, 6));
        if (inActiveChat) {
            Models.ConversationItem openC = host.getOpenConversationItem();
            final String curConvId = host.getOpenConvId();
            boolean isDesktopGemini = openC != null && !openC.isCodex() && !openC.isClaude() && !openC.id.startsWith("acp:");
            if (isDesktopGemini && selectedSpec != null && !selectedSpec.id.equals(openC.activeModel)
                    && !"acp".equalsIgnoreCase(host.getChatEngine())) {
                final String targetMId = selectedSpec.id;
                final String targetMLabel = !selectedSpec.label.isEmpty() ? selectedSpec.label : Models.formatModelHuman(targetMId);
                target.addView(overviewRow("fork", "Continue in " + targetMLabel,
                    "Hand off Desktop context to selected model", th.BLUE_TEXT, v -> {
                        host.haptics().confirm(v);
                        showHandoffSheet(curConvId, "gemini", targetMId);
                    }));
            }
            if (openC != null && !curConvId.isEmpty()) {
                target.addView(overviewRow("fork", "Continue in Another Agent",
                    "Hand off to Codex, Claude, or Gemini", th.BLUE_TEXT, v -> {
                        host.haptics().tick(v);
                        showHandoffSheet(curConvId, openC.isCodex() ? "claude" : "codex", "");
                    }));
            }
        }
        if (!inActiveChat) {
            String curWs = host.getSelectedWorkspace();
            String wsDisp = (curWs == null || curWs.isEmpty()) ? "Default Scratch" : curWs;
            target.addView(overviewRow("folder", "Workspace Directory", wsDisp, th.MUTED, v -> {
                host.haptics().tick(v);
                showWorkspacePickerSheet(true);
            }));
        }
        target.addView(overviewRow("gauge", "View Usage & Account Limits", "5h / 7d meters", th.BLUE_TEXT, v -> {
            host.haptics().tick(v);
            closeModal();
            host.onOpenUsageSheet();
        }));
    }

    void showWorkspacePickerSheet(final boolean returnToModelPicker) {
        final Theme th = host.theme();
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet("Select Workspace", null, !morph);

        LinearLayout customRow = new LinearLayout(ctx);
        customRow.setOrientation(LinearLayout.HORIZONTAL);
        customRow.setGravity(Gravity.CENTER_VERTICAL);
        final EditText pathEt = settingsInput(host.getSelectedWorkspace(), "C:\\path\\to\\project");
        customRow.addView(pathEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView useBtn = UiWidgets.boldText(ctx, "Use", 12.5f, th.ON_BLUE);
        useBtn.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 9), Theme.dp(ctx, 14), Theme.dp(ctx, 9));
        useBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
        useBtn.setClickable(true);
        Spring.attachPressSpring(useBtn, 0.94f);
        useBtn.setOnClickListener(v -> {
            host.haptics().confirm(v);
            host.hideKeyboard(pathEt);
            host.setSelectedWorkspace(pathEt.getText().toString().trim());
            if (returnToModelPicker) showModelPicker(false);
            else closeModal();
        });
        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        uLp.leftMargin = Theme.dp(ctx, 8);
        customRow.addView(useBtn, uLp);
        sheet.addView(customRow);

        ScrollView sv = new ScrollView(ctx);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 390));
        svLp.topMargin = Theme.dp(ctx, 10);
        sv.setLayoutParams(svLp);
        sheet.addView(sv);

        final LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        list.addView(UiWidgets.text(ctx, "Scanning project workspaces\u2026", 12.5f, th.FAINT, false));

        host.loadWorkspaces((listing, err) -> {
            if (!isModalAlive()) return;
            list.removeAllViews();
            String curWs = host.getSelectedWorkspace();
            if (err != null || listing == null) {
                list.addView(UiWidgets.text(ctx, "Failed to list workspaces: " + err, 12.5f, th.RED, false));
                return;
            }
            for (final Models.WorkspaceInfo ws : listing.workspaces) {
                boolean sel = ws.path.equalsIgnoreCase(curWs);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 10), Theme.dp(ctx, 8), Theme.dp(ctx, 10));
                row.setBackground(Theme.hoverBg(sel ? th.SURFACE_HOVER : Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
                row.setClickable(true);
                Spring.attachPressSpring(row, 0.985f);

                ImageView fi = new ImageView(ctx);
                fi.setImageDrawable(new AgIcons("folder", sel ? th.BLUE_TEXT : th.MUTED).size(Theme.dp(ctx, 16)));
                row.addView(fi, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));

                LinearLayout col = new LinearLayout(ctx);
                col.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                cLp.leftMargin = Theme.dp(ctx, 10);
                String title = ws.name + (!ws.branch.isEmpty() ? (" \u00b7 " + ws.branch) : "");
                col.addView(UiWidgets.text(ctx, title, 13.5f, th.INK, true));
                TextView pTv = UiWidgets.text(ctx, ws.path, 11f, th.FAINT, false);
                pTv.setSingleLine(true);
                pTv.setEllipsize(TextUtils.TruncateAt.START);
                col.addView(pTv);
                row.addView(col, cLp);

                if (!ws.providers.isEmpty()) {
                    TextView provsTv = UiWidgets.text(ctx, TextUtils.join(" \u00b7 ", ws.providers), 10.5f, th.MUTED, false);
                    row.addView(provsTv);
                }

                row.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    host.setSelectedWorkspace(ws.path);
                    if (returnToModelPicker) showModelPicker(false);
                    else closeModal();
                });
                list.addView(row);
            }
        });
    }

    // ---------------------------------------------- THEME & COLORS STUDIO ----

    void showThemeSheet() {
        settingsSheets.showThemeSheet();
    }

    void showThemeSheet(final String initialCategory, final int restoreScrollY, boolean animateEntrance) {
        settingsSheets.showThemeSheet(initialCategory, restoreScrollY, animateEntrance);
    }

    void showSettingsSheet() {
        settingsSheets.showSettingsSheet();
    }

    void showProviderSettingsSheet(final String focusProvider) {
        settingsSheets.showProviderSettingsSheet(focusProvider);
    }

    // --------------------------------------------------- ISOLATED /BTW SHEET ----

    void showBtwSheet(final String convId, final String initialQuestion) {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("Side Question (/btw)", null);

        TextView sub = UiWidgets.text(ctx,
            "Isolated via unmodified agy -p \u2014 will not modify main chat history.",
            11.5f, th.FAINT, false);
        sub.setPadding(0, 0, 0, Theme.dp(ctx, 10));
        sheet.addView(sub);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 360)));
        sheet.addView(sv);

        final LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        final LinearLayout footerRow = new LinearLayout(ctx);
        footerRow.setOrientation(LinearLayout.HORIZONTAL);
        footerRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams frLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        frLp.topMargin = Theme.dp(ctx, 10);

        final EditText qEt = settingsInput(initialQuestion != null ? initialQuestion : "", "Ask a quick side question\u2026");
        qEt.setSingleLine(false);
        qEt.setMaxLines(3);
        LinearLayout.LayoutParams qLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        qEt.setLayoutParams(qLp);
        footerRow.addView(qEt);

        final TextView askBtn = UiWidgets.boldText(ctx, "Ask", 12.5f, th.ON_BLUE);
        askBtn.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 9), Theme.dp(ctx, 14), Theme.dp(ctx, 9));
        askBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
        askBtn.setClickable(true);
        Spring.attachPressSpring(askBtn, 0.94f);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        abLp.leftMargin = Theme.dp(ctx, 8);
        footerRow.addView(askBtn, abLp);
        sheet.addView(footerRow, frLp);

        final float dens = ctx.getResources().getDisplayMetrics().density;
        final Runnable[] runQuery = new Runnable[1];
        runQuery[0] = () -> {
            final String q = qEt.getText().toString().trim();
            if (q.isEmpty()) {
                body.removeAllViews();
                body.addView(UiWidgets.text(ctx, "Enter a question below to query agy cleanly in an isolated turn.",
                    13f, th.FAINT, false));
                return;
            }
            host.hideKeyboard(qEt);
            askBtn.setEnabled(false);
            askBtn.setAlpha(0.6f);
            body.removeAllViews();
            LinearLayout qCard = makeCardBox();
            qCard.addView(UiWidgets.text(ctx, q, 13.5f, th.INK, true));
            body.addView(qCard);

            TextView waitTv = UiWidgets.text(ctx, "Running isolated agy -p\u2026", 12.5f, th.BLUE_TEXT, false);
            waitTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 6));
            body.addView(waitTv);

            new Thread(() -> {
                Models.BtwResult res;
                String errMsg = null;
                try {
                    res = host.api().sendBtw(convId, q);
                } catch (Exception e) {
                    res = null;
                    errMsg = e.getMessage();
                }
                final Models.BtwResult finalRes = res;
                final String finalErr = errMsg;
                MAIN_HANDLER.post(() -> {
                    if (!isModalAlive()) return;
                    askBtn.setEnabled(true);
                    askBtn.setAlpha(1f);
                    body.removeAllViews();
                    LinearLayout qc2 = makeCardBox();
                    qc2.addView(UiWidgets.text(ctx, q, 13.5f, th.INK, true));
                    body.addView(qc2);

                    if (finalErr != null || finalRes == null || !finalRes.ok) {
                        String msg = finalErr != null ? finalErr : (finalRes != null && !finalRes.error.isEmpty() ? finalRes.error : "Failed");
                        if (finalRes != null && finalRes.needsAgyLogin) {
                            msg = "Sign in with 'agy' once on your PC to enable isolated /btw.\n(" + msg + ")";
                        }
                        TextView et = UiWidgets.text(ctx, msg, 13f, th.RED, false);
                        et.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 6));
                        body.addView(et);
                        return;
                    }

                    LinearLayout ansBox = new LinearLayout(ctx);
                    ansBox.setOrientation(LinearLayout.VERTICAL);
                    ansBox.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 8));
                    String ans = finalRes.response != null ? finalRes.response : "";
                    MarkdownRenderer.renderInto(ctx, ansBox, convId != null ? convId : "", host.api(), ans,
                        th, dens, host.haptics(), makeRichCallbacks(convId != null ? convId : ""));
                    body.addView(ansBox);

                    String meta = String.format(Locale.US, "%.1fs \u00b7 %s tokens",
                        finalRes.durationSeconds, Models.formatTokensCompact(finalRes.totalTokens));
                    body.addView(UiWidgets.text(ctx, meta, 11.5f, th.FAINT, false));

                    LinearLayout actions = new LinearLayout(ctx);
                    actions.setOrientation(LinearLayout.HORIZONTAL);
                    LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    actLp.topMargin = Theme.dp(ctx, 10);

                    TextView copyBtn = UiWidgets.boldText(ctx, "Copy", 12f, th.INK);
                    copyBtn.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 7), Theme.dp(ctx, 12), Theme.dp(ctx, 7));
                    copyBtn.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
                    Spring.attachPressSpring(copyBtn, 0.95f);
                    copyBtn.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("btw", ans));
                        Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show();
                    });
                    actions.addView(copyBtn);

                    if (convId != null && !convId.isEmpty()) {
                        TextView insBtn = UiWidgets.boldText(ctx, "Send to Main Chat", 12f, th.BLUE_TEXT);
                        insBtn.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 7), Theme.dp(ctx, 12), Theme.dp(ctx, 7));
                        insBtn.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        iLp.leftMargin = Theme.dp(ctx, 8);
                        Spring.attachPressSpring(insBtn, 0.95f);
                        insBtn.setOnClickListener(v -> {
                            host.haptics().confirm(v);
                            closeModal();
                            host.onSendBtwToMainChat("Side note (" + q + "):\n" + ans);
                        });
                        actions.addView(insBtn, iLp);
                    }
                    body.addView(actions, actLp);
                });
            }).start();
        };

        askBtn.setOnClickListener(v -> {
            host.haptics().tick(v);
            runQuery[0].run();
        });
        runQuery[0].run();
    }

    // ------------------------------------------- CONVERSATION ACTIONS SHEET ----

    void showManageConversationSheet(final Models.ConversationItem conv) {
        if (conv == null) return;
        final Theme th = host.theme();
        LinearLayout outer = openBottomSheet("Conversation", null);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(480)));
        outer.addView(sv);

        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sv.addView(sheet);

        final EditText titleEt = settingsInput(conv.displayTitle(), "Conversation title");
        sheet.addView(titleEt);

        TextView saveBtn = UiWidgets.boldText(ctx, "Rename", 13f, th.ON_BLUE);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(0, Theme.dp(ctx, 9), 0, Theme.dp(ctx, 9));
        saveBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
        saveBtn.setClickable(true);
        Spring.attachPressSpring(saveBtn, 0.96f);
        saveBtn.setOnClickListener(v -> {
            String nt = titleEt.getText().toString().trim();
            if (nt.isEmpty()) return;
            host.haptics().confirm(v);
            host.hideKeyboard(titleEt);
            host.onRenameConversation(conv.id, nt);
            closeModal();
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = Theme.dp(ctx, 8);
        sLp.bottomMargin = Theme.dp(ctx, 10);
        sheet.addView(saveBtn, sLp);

        sheet.addView(overviewRow(conv.pinned ? "pin_filled" : "pin",
            conv.pinned ? "Unpin conversation" : "Pin conversation", "", th.FAINT, v -> {
                host.haptics().tick(v);
                host.onToggleAnnotation(conv.id, "pinned", !conv.pinned);
                closeModal();
            }));
        sheet.addView(overviewRow(conv.starred ? "star_filled" : "star",
            conv.starred ? "Remove star" : "Star conversation", "", th.FAINT, v -> {
                host.haptics().tick(v);
                host.onToggleAnnotation(conv.id, "starred", !conv.starred);
                closeModal();
            }));
        sheet.addView(overviewRow("archive",
            conv.archived ? "Unarchive conversation" : "Archive conversation", "", th.FAINT, v -> {
                host.haptics().tick(v);
                host.onToggleAnnotation(conv.id, "archived", !conv.archived);
                closeModal();
            }));
        if (conv.canFork) {
            sheet.addView(overviewRow("fork", "Fork / Branch conversation", "", th.BLUE_TEXT, v -> {
                host.haptics().tick(v);
                closeModal();
                host.onForkConversation(conv.id);
            }));
        }
        if (conv.isCodex() || conv.isClaude()) {
            sheet.addView(overviewRow("spark", "Compact context window", "", th.BLUE_TEXT, v -> {
                host.haptics().confirm(v);
                closeModal();
                host.onRunSlashCommand(conv.id, "compact");
            }));
            sheet.addView(overviewRow("diff", "Run AI review on changes\u2026", "", th.GREEN, v -> {
                host.haptics().tick(v);
                if (conv.isCodex()) showReviewScopeSheet(conv.id);
                else {
                    closeModal();
                    host.onRunSlashCommand(conv.id, "review");
                }
            }));
        }
        if (conv.isCodex()) {
            sheet.addView(overviewRow("rewind", "Revert before a turn\u2026", "", th.AMBER, v -> {
                host.haptics().tick(v);
                showRevertTurnSheet(conv.id);
            }));
        }
        sheet.addView(overviewRow("share", "Export / Share Markdown transcript", "", th.INK, v -> {
            host.haptics().tick(v);
            closeModal();
            host.onExportConversationMarkdown(conv, true);
        }));
        if (!host.getOpenConvId().isEmpty() && host.getOpenConvId().equals(conv.id)) {
            sheet.addView(overviewRow("edit", "Select & export turns", "", th.MUTED, v -> {
                host.haptics().tick(v);
                closeModal();
                host.onEnterChatTurnSelectMode();
            }));
            sheet.addView(overviewRow("sidebar", "Switch conversation", "", th.MUTED, v -> {
                host.haptics().tick(v);
                host.onOpenSwitchThreadSheet();
            }));
        } else {
            sheet.addView(overviewRow("check", "Select multiple conversations", "", th.MUTED, v -> {
                host.haptics().tick(v);
                closeModal();
                host.onEnterHomeSelectMode(conv.id);
            }));
        }
        boolean isDesktopGemini = !conv.isCodex() && !conv.isClaude() && !"acp".equalsIgnoreCase(conv.source);
        if (isDesktopGemini) {
            sheet.addView(overviewRow("fork", "Take over in ACP (Phone Controls)", "Approvals, questions & mid-chat model switch", th.BLUE_TEXT, v -> {
                host.haptics().confirm(v);
                closeModal();
                host.onTakeoverInAcp(conv);
            }));
        }
        sheet.addView(overviewRow("fork", "Continue in another agent", "Codex / Claude / Gemini", th.BLUE_TEXT, v -> {
            host.haptics().tick(v);
            showHandoffSheet(conv.id, conv.isCodex() ? "claude" : "codex", "");
        }));
        if (conv.queuedCount > 0) {
            sheet.addView(overviewRow("close", "Clear queued messages (" + conv.queuedCount + ")", "", th.AMBER, v -> {
                host.haptics().tick(v);
                closeModal();
                host.onClearQueue(conv.id);
            }));
        }
        sheet.addView(overviewRow("copy", "Copy conversation ID", "", th.FAINT, v -> {
            host.haptics().tick(v);
            UiWidgets.copyText(ctx, conv.id);
            closeModal();
        }));

        LinearLayout delRow = (LinearLayout) overviewRow("trash", "Delete permanently", "", th.RED, v -> {
            host.haptics().dismiss(v);
            host.onDeleteConversation(conv.id);
            closeModal();
        });
        ((TextView) delRow.getChildAt(1)).setTextColor(th.RED);
        ((ImageView) delRow.getChildAt(0)).setImageDrawable(new AgIcons("trash", th.RED).size(Theme.dp(ctx, 16)));
        sheet.addView(delRow);
    }

    void showEditQueuedSheet(final Models.QueuedMessage qm, final boolean supportsSteer, final QueuedEditCallback cb) {
        if (qm == null) return;
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("Edit Queued Prompt", null);
        final EditText et = settingsInput(qm.text, "Queued message\u2026");
        et.setMinLines(3);
        et.setMaxLines(8);
        et.setSingleLine(false);
        sheet.addView(et);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = Theme.dp(ctx, 12);
        sheet.addView(btnRow, brLp);

        TextView sendNowBtn = UiWidgets.boldText(ctx, supportsSteer ? "Steer Now" : "Send Now", 13f, th.INK);
        sendNowBtn.setGravity(Gravity.CENTER);
        sendNowBtn.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
        sendNowBtn.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 9)));
        Spring.attachPressSpring(sendNowBtn, 0.96f);
        sendNowBtn.setOnClickListener(v -> {
            host.haptics().confirm(v);
            host.hideKeyboard(et);
            closeModal();
            if (cb != null) cb.onSendNow(supportsSteer ? "steer" : "send_now");
        });
        LinearLayout.LayoutParams snLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        snLp.rightMargin = Theme.dp(ctx, 8);
        btnRow.addView(sendNowBtn, snLp);

        TextView saveBtn = UiWidgets.boldText(ctx, "Save Queue", 13f, th.ON_BLUE);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
        saveBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
        Spring.attachPressSpring(saveBtn, 0.96f);
        saveBtn.setOnClickListener(v -> {
            String next = et.getText().toString().trim();
            if (next.isEmpty()) return;
            host.haptics().confirm(v);
            host.hideKeyboard(et);
            closeModal();
            if (cb != null) cb.onSave(next);
        });
        btnRow.addView(saveBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
    }

    void showUserPromptActionsSheet(final Models.ConversationItem conv, final String promptText) {
        if (promptText == null || promptText.trim().isEmpty()) return;
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("User Prompt", null);

        LinearLayout preview = makeCardBox();
        TextView tv = UiWidgets.text(ctx, promptText.trim(), 13f, th.MUTED, false);
        tv.setMaxLines(4);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        preview.addView(tv);
        sheet.addView(preview);

        View sp = new View(ctx);
        sp.setLayoutParams(new LinearLayout.LayoutParams(1, Theme.dp(ctx, 8)));
        sheet.addView(sp);

        sheet.addView(overviewRow("copy", "Copy prompt text", "", th.FAINT, v -> {
            host.haptics().tick(v);
            UiWidgets.copyText(ctx, promptText.trim());
            closeModal();
        }));
        sheet.addView(overviewRow("edit", "Load into composer (Edit / Queue)", "", th.BLUE_TEXT, v -> {
            host.haptics().tick(v);
            closeModal();
            host.onQueueOrEditPrompt(promptText.trim());
        }));
        if (conv != null && conv.canFork) {
            sheet.addView(overviewRow("fork", "Fork & retry from new branch", "", th.GREEN, v -> {
                host.haptics().confirm(v);
                closeModal();
                host.onForkConversationWithPrompt(conv.id, promptText.trim());
            }));
        }
    }

    // --------------------------------------------------- SHARED SHEET HELPERS ----

    LinearLayout makeCardBox() {
        Theme th = host.theme();
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 11), Theme.dp(ctx, 12), Theme.dp(ctx, 11));
        card.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        card.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    TextView sectionHeader(String title) {
        TextView tv = UiWidgets.text(ctx, title, 12f, host.theme().FAINT, true);
        tv.setPadding(0, Theme.dp(ctx, 12), 0, Theme.dp(ctx, 5));
        return tv;
    }

    private View statSpacer() {
        return new View(ctx) {{
            setLayoutParams(new LinearLayout.LayoutParams(1, Theme.dp(ctx, 4)));
        }};
    }

    View overviewRow(String iconName, String title, String rightText, int rightColor, View.OnClickListener onClick) {
        Theme th = host.theme();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 10), Theme.dp(ctx, 6), Theme.dp(ctx, 10));
        row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
        row.setClickable(true);
        Spring.attachPressSpring(row, 0.985f);
        row.setOnClickListener(onClick);

        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, th.MUTED).size(Theme.dp(ctx, 16)));
        row.addView(iv, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));

        TextView tTv = UiWidgets.text(ctx, title, 13.5f, th.INK, true);
        tTv.setSingleLine(true);
        tTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = Theme.dp(ctx, 10);
        tLp.rightMargin = Theme.dp(ctx, 6);
        row.addView(tTv, tLp);

        if (rightText != null && !rightText.isEmpty()) {
            TextView rTv = UiWidgets.text(ctx, rightText, 12f, rightColor, false);
            rTv.setSingleLine(true);
            row.addView(rTv);
        }
        return row;
    }

    interface SwitchToggleListener {
        void onToggle(boolean newState);
    }

    View switchRow(String title, String sub, boolean initialOn, final SwitchToggleListener listener) {
        final Theme th = host.theme();
        final boolean[] state = { initialOn };
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 11), Theme.dp(ctx, 12), Theme.dp(ctx, 11));
        row.setClickable(true);
        Spring.attachPressSpring(row, 0.985f);

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(UiWidgets.text(ctx, title, 13.5f, th.INK, true));
        col.addView(UiWidgets.text(ctx, sub, 11.5f, th.FAINT, false));
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final FrameLayout track = new FrameLayout(ctx);
        track.setBackground(Theme.rect(initialOn ? th.BLUE : th.CHIP_BG, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
        final View knob = new View(ctx);
        knob.setBackground(Theme.circle(initialOn ? th.ON_BLUE : th.MUTED, Color.TRANSPARENT, 0));
        FrameLayout.LayoutParams kLp = new FrameLayout.LayoutParams(
            Theme.dp(ctx, 16), Theme.dp(ctx, 16), Gravity.LEFT | Gravity.CENTER_VERTICAL);
        kLp.leftMargin = Theme.dp(ctx, 3);
        knob.setTranslationX(initialOn ? Theme.dp(ctx, 16) : 0f);
        track.addView(knob, kLp);
        row.addView(track, new LinearLayout.LayoutParams(Theme.dp(ctx, 38), Theme.dp(ctx, 22)));

        row.setOnClickListener(v -> {
            host.haptics().tick(v);
            boolean next = !state[0];
            state[0] = next;
            track.setBackground(Theme.rect(next ? th.BLUE : th.CHIP_BG, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
            knob.setBackground(Theme.circle(next ? th.ON_BLUE : th.MUTED, Color.TRANSPARENT, 0));
            Spring.springTranslate(knob, next ? Theme.dp(ctx, 16) : 0f, 0f, 880f, 30f);
            Spring.pop(track, 0.94f);
            if (listener != null) listener.onToggle(next);
        });
        return row;
    }

    TextView fieldTitle(String s) {
        TextView tv = UiWidgets.text(ctx, s, 11.5f, host.theme().FAINT, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dp(ctx, 10);
        lp.bottomMargin = Theme.dp(ctx, 4);
        tv.setLayoutParams(lp);
        return tv;
    }

    EditText settingsInput(String val, String hint) {
        Theme th = host.theme();
        EditText et = new EditText(ctx);
        et.setText(val);
        et.setHint(hint);
        et.setHintTextColor(th.FAINT);
        et.setTextColor(th.INK);
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f);
        et.setSingleLine(true);
        et.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 8), Theme.dp(ctx, 10), Theme.dp(ctx, 8));
        et.setBackground(Theme.rect(th.SURFACE_ALT, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
        return et;
    }

    View diagLine(String k, String v) {
        Theme th = host.theme();
        LinearLayout r = new LinearLayout(ctx);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setPadding(0, Theme.dp(ctx, 3), 0, Theme.dp(ctx, 3));
        r.addView(UiWidgets.text(ctx, k, 12f, th.FAINT, false),
            new LinearLayout.LayoutParams(Theme.dp(ctx, 125), ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView vt = UiWidgets.text(ctx, v, 12f, th.MUTED, false);
        vt.setSingleLine(true);
        vt.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        r.addView(vt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return r;
    }

    private static String extractTaskIdFromText(String txt) {
        if (txt == null || txt.isEmpty()) return "";
        Matcher m = Pattern.compile("(?:tasks[/\\\\]|\\btask\\s*id[:\\s=\"']+|\\(task\\s+)([a-zA-Z0-9_-]{3,40})(?:\\.(?:log|output))?", Pattern.CASE_INSENSITIVE).matcher(txt);
        return m.find() ? m.group(1) : "";
    }

    void showLiveLogDrawerSheet(final String convId, final String taskId, final String title) {
        final Theme th = host.theme();
        final StringBuilder buf = new StringBuilder();
        final long[] offset = {-1L};
        final boolean[] follow = {true};
        final boolean[] alive = {true};

        LinearLayout trail = new LinearLayout(ctx);
        trail.setOrientation(LinearLayout.HORIZONTAL);
        trail.setGravity(Gravity.CENTER_VERTICAL);
        final TextView followBtn = UiWidgets.boldText(ctx, "Following", 11.5f, th.GREEN);
        followBtn.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 4), Theme.dp(ctx, 8), Theme.dp(ctx, 4));
        followBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 7)));
        trail.addView(followBtn);
        trail.addView(UiWidgets.framelessIconBtn(ctx, th, "copy", th.MUTED, 15, 30, v -> {
            host.haptics().tick(v);
            UiWidgets.copyText(ctx, buf.toString());
        }));

        LinearLayout sheet = openBottomSheet(title != null && !title.isEmpty() ? title : ("Log " + taskId), trail);
        final TextView metaTv = UiWidgets.text(ctx, "Connecting live log\u2026", 11.5f, th.FAINT, false);
        metaTv.setPadding(0, 0, 0, Theme.dp(ctx, 8));
        sheet.addView(metaTv);

        final ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(430)));
        sv.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        sv.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10));
        sheet.addView(sv);

        final HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        final TextView logTv = new TextView(ctx);
        logTv.setTypeface(Typeface.MONOSPACE);
        logTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        logTv.setTextColor(th.INK);
        logTv.setTextIsSelectable(true);
        hsv.addView(logTv);
        sv.addView(hsv);

        followBtn.setOnClickListener(v -> {
            host.haptics().tick(v);
            follow[0] = !follow[0];
            followBtn.setText(follow[0] ? "Following" : "Paused");
            followBtn.setTextColor(follow[0] ? th.GREEN : th.MUTED);
        });

        final Runnable[] tickRef = new Runnable[1];
        tickRef[0] = () -> {
            if (!alive[0] || !isModalAlive()) return;
            SHEET_THUMB_EXEC.execute(() -> {
                try {
                    final Models.TaskLogChunk chunk = host.api().getTaskLog(convId, taskId, offset[0]);
                    MAIN_HANDLER.post(() -> {
                        if (!alive[0] || !isModalAlive()) return;
                        if (chunk.nextOffset > offset[0]) offset[0] = chunk.nextOffset;
                        if (chunk.content != null && !chunk.content.isEmpty()) {
                            if (buf.length() > 160_000) buf.delete(0, buf.length() - 80_000);
                            buf.append(chunk.content);
                            logTv.setText(buf.toString());
                            if (follow[0]) sv.post(() -> sv.fullScroll(View.FOCUS_DOWN));
                        }
                        metaTv.setText((chunk.running ? "Streaming \u00b7 " : "Finished \u00b7 ")
                            + Models.formatBytesCompact(chunk.sizeBytes));
                        metaTv.setTextColor(chunk.running ? th.GREEN : th.FAINT);
                        if (chunk.running || !chunk.exists) {
                            MAIN_HANDLER.postDelayed(tickRef[0], 1100L);
                        }
                    });
                } catch (Exception e) {
                    MAIN_HANDLER.post(() -> {
                        if (!alive[0] || !isModalAlive()) return;
                        metaTv.setText("Log error: " + e.getMessage());
                        metaTv.setTextColor(th.RED);
                        MAIN_HANDLER.postDelayed(tickRef[0], 2500L);
                    });
                }
            });
        };
        sheet.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) {
                alive[0] = false;
                MAIN_HANDLER.removeCallbacks(tickRef[0]);
            }
        });
        tickRef[0].run();
    }

    void showConfirmSheet(String title, String message, String confirmLabel, boolean destructive, final Runnable onConfirm) {
        final Theme th = host.theme();
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet(title, null, !morph);
        if (message != null && !message.isEmpty()) {
            TextView msgTv = UiWidgets.text(ctx, message, 13f, th.MUTED, false);
            msgTv.setPadding(0, 0, 0, Theme.dp(ctx, 14));
            sheet.addView(msgTv);
        }
        TextView confirmBtn = UiWidgets.boldText(ctx, confirmLabel, 13.5f, th.ON_BLUE);
        confirmBtn.setGravity(Gravity.CENTER);
        confirmBtn.setPadding(0, Theme.dp(ctx, 11), 0, Theme.dp(ctx, 11));
        confirmBtn.setBackground(Theme.rect(destructive ? th.RED : th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        Spring.attachPressSpring(confirmBtn, 0.96f);
        confirmBtn.setOnClickListener(v -> {
            host.haptics().dismiss(v);
            closeModal();
            if (onConfirm != null) onConfirm.run();
        });
        sheet.addView(confirmBtn);

        TextView cancelBtn = UiWidgets.text(ctx, "Cancel", 13f, th.MUTED, true);
        cancelBtn.setGravity(Gravity.CENTER);
        cancelBtn.setPadding(0, Theme.dp(ctx, 12), 0, Theme.dp(ctx, 4));
        cancelBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
        cancelBtn.setOnClickListener(v -> {
            host.haptics().tick(v);
            closeModal();
        });
        sheet.addView(cancelBtn);
    }

    void showTextInputSheet(String title, String hint, String prefill, String submitLabel, boolean numeric, final TextSubmitCallback cb) {
        final Theme th = host.theme();
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet(title, null, !morph);
        final EditText et = settingsInput(prefill, hint);
        if (numeric) et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        sheet.addView(et);
        TextView goBtn = UiWidgets.boldText(ctx, submitLabel, 13.5f, th.ON_BLUE);
        goBtn.setGravity(Gravity.CENTER);
        goBtn.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
        goBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        glp.topMargin = Theme.dp(ctx, 10);
        Spring.attachPressSpring(goBtn, 0.96f);
        goBtn.setOnClickListener(v -> {
            host.haptics().confirm(v);
            host.hideKeyboard(et);
            String val = et.getText().toString().trim();
            closeModal();
            if (cb != null && !val.isEmpty()) cb.onSubmit(val);
        });
        sheet.addView(goBtn, glp);
    }

    void showSwitchThreadSheet(final List<Models.ConversationItem> pool, final String currentId,
                               final Set<String> unreadDoneIds, final ThreadPickCallback cb) {
        final Theme th = host.theme();
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet("Switch Conversation", null, !morph);
        if (pool == null || pool.isEmpty()) {
            sheet.addView(UiWidgets.text(ctx, "No other conversations available.", 13f, th.FAINT, false));
            return;
        }
        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(400)));
        sheet.addView(sv);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        for (int i = 0; i < pool.size(); i++) {
            final Models.ConversationItem c = pool.get(i);
            if (c.id.equals(currentId)) continue;
            if (list.getChildCount() > 0) list.addView(UiWidgets.hairline(ctx, th, 8));
            String ic = c.isCodex() ? "codex" : (c.isClaude() ? "claude" : "gemini");
            String tag = c.isRunning() ? "Working" : (unreadDoneIds != null && unreadDoneIds.contains(c.id) ? "Done" : Models.formatIsoRelativeShort(c.updateTime));
            int col = c.isRunning() ? th.GREEN : (unreadDoneIds != null && unreadDoneIds.contains(c.id) ? th.BLUE_TEXT : th.FAINT);
            list.addView(overviewRow(ic, c.displayTitle(), tag, col, v -> {
                host.haptics().tick(v);
                closeModal();
                if (cb != null) cb.onPick(c);
            }));
        }
    }


    void showHandoffSheet(final String convId, final String defaultProv, final String defaultModel) {
        if (convId == null || convId.isEmpty()) return;
        final Theme th = host.theme();
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet("Hand Off With Context", null, !morph);

        sheet.addView(UiWidgets.text(ctx,
            "Starts a new thread on the chosen agent with this workspace path and recent conversation summary.",
            12f, th.MUTED, false));

        final String[] selProv = {defaultProv != null && !defaultProv.isEmpty() ? defaultProv : "codex"};
        LinearLayout pSeg = new LinearLayout(ctx);
        pSeg.setOrientation(LinearLayout.HORIZONTAL);
        pSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        pSeg.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = Theme.dp(ctx, 10);
        prLp.bottomMargin = Theme.dp(ctx, 10);
        String[][] provOpts = {{"codex", "Codex"}, {"claude", "Claude"}, {"gemini", "Gemini"}};
        final TextView[] btns = new TextView[provOpts.length];
        for (int i = 0; i < provOpts.length; i++) {
            final int pos = i;
            final String[] po = provOpts[i];
            boolean act = po[0].equals(selProv[0]);
            TextView tv = UiWidgets.text(ctx, po[1], 12.5f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                selProv[0] = po[0];
                for (int k = 0; k < btns.length; k++) {
                    boolean a = (k == pos);
                    btns[k].setTextColor(a ? th.INK : th.FAINT);
                    btns[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    btns[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)) : null);
                }
            });
            btns[i] = tv;
            pSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        sheet.addView(pSeg, prLp);

        final EditText instEt = settingsInput("", "Optional instruction for next agent\u2026");
        instEt.setSingleLine(false);
        instEt.setMinLines(2);
        instEt.setMaxLines(4);
        sheet.addView(instEt);

        TextView goBtn = UiWidgets.boldText(ctx, "Continue & Open Thread", 13.5f, th.ON_BLUE);
        goBtn.setGravity(Gravity.CENTER);
        goBtn.setPadding(0, Theme.dp(ctx, 11), 0, Theme.dp(ctx, 11));
        goBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gLp.topMargin = Theme.dp(ctx, 12);
        Spring.attachPressSpring(goBtn, 0.96f);
        goBtn.setOnClickListener(v -> {
            host.haptics().confirm(v);
            host.hideKeyboard(instEt);
            String p = instEt.getText().toString().trim();
            closeModal();
            host.onHandoffConversation(convId, selProv[0],
                selProv[0].equals(defaultProv) ? defaultModel : "", p);
        });
        sheet.addView(goBtn, gLp);
    }

    void showReviewScopeSheet(final String convId) {
        final Theme th = host.theme();
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet("Codex AI Code Review", null, !morph);

        sheet.addView(overviewRow("diff", "Review uncommitted changes", "Working tree + staged diff", th.GREEN, v -> {
            host.haptics().confirm(v);
            closeModal();
            host.onRunReviewScope(convId, "uncommitted", "");
        }));
        sheet.addView(UiWidgets.hairline(ctx, th, 8));

        final EditText argEt = settingsInput("", "Branch name, commit SHA, or custom instructions");
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = Theme.dp(ctx, 8);
        aLp.bottomMargin = Theme.dp(ctx, 6);
        sheet.addView(argEt, aLp);

        String[][] scopes = {
            {"code", "baseBranch", "Review diff against branch", "Uses branch name above"},
            {"clock", "commit", "Review specific commit SHA", "Uses commit hash above"},
            {"spark", "custom", "Custom review instructions", "Uses prompt above"}
        };
        for (int i = 0; i < scopes.length; i++) {
            final String[] sc = scopes[i];
            if (i > 0) sheet.addView(UiWidgets.hairline(ctx, th, 8));
            sheet.addView(overviewRow(sc[0], sc[2], sc[3], th.FAINT, v -> {
                String val = argEt.getText().toString().trim();
                if (val.isEmpty()) {
                    Toast.makeText(ctx, "Enter value above first", Toast.LENGTH_SHORT).show();
                    return;
                }
                host.haptics().confirm(v);
                host.hideKeyboard(argEt);
                closeModal();
                host.onRunReviewScope(convId, sc[1], val);
            }));
        }
    }

    void showRevertTurnSheet(final String convId) {
        final Theme th = host.theme();
        boolean morph = isModalAlive() && currentSheetHdr != null;
        LinearLayout sheet = openBottomSheet("Revert Codex Thread", null, !morph);
        final TextView infoTv = UiWidgets.text(ctx, "Loading thread checkpoints\u2026", 12.5f, th.FAINT, false);
        sheet.addView(infoTv);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(380)));
        sheet.addView(sv);
        final LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);

        SHEET_THUMB_EXEC.execute(() -> {
            try {
                final Models.ProviderCommandsResult res = host.api().getConversationCommands(convId);
                MAIN_HANDLER.post(() -> {
                    if (!isModalAlive()) return;
                    if (res.revertPoints.isEmpty()) {
                        infoTv.setText("No revert checkpoints available on this thread.");
                        return;
                    }
                    infoTv.setText("Tap a checkpoint to revert conversation state before that turn:");
                    for (int i = res.revertPoints.size() - 1; i >= 0; i--) {
                        final Models.RevertPoint rp = res.revertPoints.get(i);
                        list.addView(overviewRow("rewind", "Before Turn " + rp.index, rp.preview, th.AMBER, v -> {
                            host.haptics().dismiss(v);
                            showConfirmSheet("Revert Before Turn " + rp.index + "?",
                                "Roll thread state back before \"" + rp.preview + "\"?",
                                "Revert", true, () -> {
                                    host.onRevertCodexTurn(convId, rp.turnId);
                                });
                        }));
                    }
                });
            } catch (Exception e) {
                MAIN_HANDLER.post(() -> {
                    if (!isModalAlive()) return;
                    infoTv.setText("Failed to load turns: " + e.getMessage());
                    infoTv.setTextColor(th.RED);
                });
            }
        });
    }
}
