package com.cybrdelic.antigravity;

import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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

    private static final ExecutorService SHEET_THUMB_EXEC = Executors.newFixedThreadPool(3);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private final Context ctx;
    private final Host host;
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

    private MarkdownRenderer.RichCallbacks makeRichCallbacks(final String convId) {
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

    private boolean isModalAlive() {
        return modalOverlay.getVisibility() == View.VISIBLE && !modalClosing;
    }

    private int capSheetBodyPx(int targetDp) {
        int desired = Theme.dp(ctx, targetDp);
        int avail = (modalOverlay != null && modalOverlay.getHeight() > Theme.dp(ctx, 260))
            ? (modalOverlay.getHeight() - host.getInsetTop() - host.getInsetBottom() - Theme.dp(ctx, 128))
            : Math.round(ctx.getResources().getDisplayMetrics().heightPixels * 0.62f);
        return Math.max(Theme.dp(ctx, 190), Math.min(desired, avail));
    }

    private LinearLayout openBottomSheet(String title, View trailingAction) {
        return openBottomSheet(title, trailingAction, true);
    }

    private LinearLayout openBottomSheet(String title, View trailingAction, boolean animateEntrance) {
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
            "subtle".equals(host.getGlassMode()) ? Theme.dp(ctx, 24) : Theme.dp(ctx, 40),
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

        final List<ProviderLimits.Account>[] limitsState = new List[]{null};
        final String[] limitsErrState = new String[]{null};
        final Models.UsageSummary[] usageState = new Models.UsageSummary[]{initialUsage};

        final Runnable[] renderLimitsBox = new Runnable[1];
        renderLimitsBox[0] = () -> {
            if (!isModalAlive()) return;
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot snap = FlipAnimator.capture(limitsHolder);
            limitsHolder.removeAllViews();
            if (limitsState[0] == null && limitsErrState[0] == null) {
                TextView lTv = UiWidgets.text(ctx, "Checking Codex, Claude & Gemini account limits\u2026",
                    12f, th.FAINT, false);
                lTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 4));
                limitsHolder.addView(lTv);
            } else {
                populateProviderLimitsSection(limitsHolder, limitsState[0], limitsErrState[0], usageState[0], () -> {
                    host.haptics().tick(limitsHolder);
                    float d = ctx.getResources().getDisplayMetrics().density;
                    FlipAnimator.Snapshot s2 = FlipAnimator.capture(limitsHolder);
                    limitsHolder.removeAllViews();
                    TextView pTv = UiWidgets.text(ctx, "Probing live Claude & Codex limits\u2026",
                        12f, th.BLUE_TEXT, false);
                    pTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 6));
                    limitsHolder.addView(pTv);
                    FlipAnimator.play(limitsHolder, s2, FlipAnimator.listConfig(10f, d));
                    host.probeProviderLimits((accs2, err2) -> {
                        if (!isModalAlive()) return;
                        limitsState[0] = accs2;
                        limitsErrState[0] = err2;
                        renderLimitsBox[0].run();
                    });
                });
            }
            FlipAnimator.play(limitsHolder, snap, FlipAnimator.listConfig(10f, dens));
        };

        renderLimitsBox[0].run();
        host.loadProviderLimits((accounts, err) -> {
            if (!isModalAlive()) return;
            limitsState[0] = accounts;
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
            host.loadUsageSummary((usage, error) -> {
                if (!isModalAlive()) return;
                usageState[0] = usage;
                if (limitsState[0] != null || limitsErrState[0] != null) {
                    renderLimitsBox[0].run();
                }
                float dens = ctx.getResources().getDisplayMetrics().density;
                FlipAnimator.Snapshot snap = FlipAnimator.capture(globalHolder);
                globalHolder.removeAllViews();
                if (error != null || usage == null) {
                    globalHolder.addView(UiWidgets.text(ctx,
                        "Failed to load usage telemetry: " + (error != null ? error : "unknown"),
                        12.5f, th.RED, false));
                } else {
                    populateUsageSummary(globalHolder, usage, currentChat);
                }
                FlipAnimator.play(globalHolder, snap, FlipAnimator.listConfig(10f, dens));
            });
        }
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
                hdr.addView(planTv);
            }
            hdr.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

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
        final String convId = (rawConvId != null && !rawConvId.isEmpty()) ? rawConvId : "_workspace";
        final Theme th = host.theme();
        final String[] curScope = {"all"};
        final String[] curDir = {""};
        final String[] activeWsRoot = {host.getSelectedWorkspace() != null ? host.getSelectedWorkspace() : ""};
        final Runnable[] reloadRef = new Runnable[1];

        LinearLayout hdrTrail = new LinearLayout(ctx);
        hdrTrail.setOrientation(LinearLayout.HORIZONTAL);
        hdrTrail.setGravity(Gravity.CENTER_VERTICAL);
        TextView uploadBtn = UiWidgets.text(ctx, "+ Upload", 12f, th.BLUE_TEXT, true);
        uploadBtn.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
        uploadBtn.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
        Spring.attachPressSpring(uploadBtn, 0.94f);
        uploadBtn.setOnClickListener(v -> {
            host.haptics().tick(v);
            host.onUploadFilesRequested(convId, activeWsRoot[0], () -> {
                if (isModalAlive() && reloadRef[0] != null) reloadRef[0].run();
            });
        });
        hdrTrail.addView(uploadBtn);

        LinearLayout sheet = openBottomSheet("Files & Uploads", hdrTrail);

        // Clean borderless segmented scope filter: All | Uploads | Workspace
        LinearLayout seg = new LinearLayout(ctx);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        seg.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.bottomMargin = Theme.dp(ctx, 8);
        final String[] scopeIds = {"all", "uploads", "workspace"};
        final String[] scopeLabels = {"All", "Uploads", "Workspace"};
        final TextView[] scopeTabs = new TextView[3];
        for (int sIdx = 0; sIdx < 3; sIdx++) {
            final int i = sIdx;
            TextView tv = UiWidgets.text(ctx, scopeLabels[i], 12f, i == 0 ? th.INK : th.FAINT, i == 0);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
            if (i == 0) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                curScope[0] = scopeIds[i];
                if ("uploads".equals(curScope[0])) curDir[0] = "";
                for (int j = 0; j < 3; j++) {
                    boolean active = (j == i);
                    scopeTabs[j].setBackground(active ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)) : null);
                    scopeTabs[j].setTextColor(active ? th.INK : th.FAINT);
                }
                if (reloadRef[0] != null) reloadRef[0].run();
            });
            scopeTabs[i] = tv;
            seg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        sheet.addView(seg, segLp);

        final EditText filterEt = settingsInput("", "Filter files by name or path\u2026");
        sheet.addView(filterEt);

        final LinearLayout crumbRow = new LinearLayout(ctx);
        crumbRow.setOrientation(LinearLayout.HORIZONTAL);
        crumbRow.setGravity(Gravity.CENTER_VERTICAL);
        crumbRow.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 2));
        crumbRow.setVisibility(View.GONE);
        sheet.addView(crumbRow);

        final TextView wsTv = UiWidgets.text(ctx, "Loading workspaces\u2026", 11.5f, th.FAINT, false);
        wsTv.setPadding(0, Theme.dp(ctx, 5), 0, Theme.dp(ctx, 6));
        sheet.addView(wsTv);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 410)));
        sheet.addView(sv);

        final LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);

        reloadRef[0] = () -> {
            final String q = filterEt.getText().toString().trim();
            final String reqDir = q.isEmpty() ? curDir[0] : "";
            final String reqScope = curScope[0];
            host.loadFilesListing(convId, q, activeWsRoot[0], reqDir, reqScope, (listing, error) -> {
                if (!isModalAlive()) return;
                float dens = ctx.getResources().getDisplayMetrics().density;
                FlipAnimator.Snapshot snap = FlipAnimator.capture(list);
                list.removeAllViews();
                crumbRow.removeAllViews();

                if (error != null || listing == null) {
                    wsTv.setText("Error loading files");
                    list.addView(UiWidgets.text(ctx, error != null ? error : "Unknown error", 12.5f, th.RED, false));
                    TextView retryTv = UiWidgets.text(ctx, "Tap to retry", 13f, th.BLUE_TEXT, true);
                    retryTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
                    retryTv.setOnClickListener(rv -> {
                        host.haptics().tick(rv);
                        if (reloadRef[0] != null) reloadRef[0].run();
                    });
                    list.addView(retryTv);
                    FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
                    return;
                }

                if (activeWsRoot[0].isEmpty() && !listing.workspaces.isEmpty()) {
                    activeWsRoot[0] = listing.workspaces.get(0);
                }
                if (q.isEmpty() && !curDir[0].isEmpty()) {
                    crumbRow.setVisibility(View.VISIBLE);
                    TextView rootCrumb = UiWidgets.text(ctx, "Root", 11.5f, th.BLUE_TEXT, true);
                    rootCrumb.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 2), Theme.dp(ctx, 4), Theme.dp(ctx, 2));
                    rootCrumb.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        curDir[0] = "";
                        reloadRef[0].run();
                    });
                    crumbRow.addView(rootCrumb);
                    String[] parts = curDir[0].split("/");
                    StringBuilder acc = new StringBuilder();
                    for (int pIdx = 0; pIdx < parts.length; pIdx++) {
                        if (parts[pIdx].isEmpty()) continue;
                        if (acc.length() > 0) acc.append('/');
                        acc.append(parts[pIdx]);
                        final String targetRel = acc.toString();
                        crumbRow.addView(UiWidgets.text(ctx, " / ", 11.5f, th.FAINT, false));
                        boolean isLast = (pIdx == parts.length - 1);
                        TextView segTv = UiWidgets.text(ctx, parts[pIdx], 11.5f, isLast ? th.INK : th.BLUE_TEXT, isLast);
                        segTv.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 2), Theme.dp(ctx, 3), Theme.dp(ctx, 2));
                        if (!isLast) {
                            segTv.setOnClickListener(v -> {
                                host.haptics().tick(v);
                                curDir[0] = targetRel;
                                reloadRef[0].run();
                            });
                        }
                        crumbRow.addView(segTv);
                    }
                } else {
                    crumbRow.setVisibility(View.GONE);
                }

                List<String> wsNames = new ArrayList<>();
                for (String w : listing.workspaces) {
                    int sep = Math.max(w.lastIndexOf('/'), w.lastIndexOf('\\'));
                    wsNames.add(sep >= 0 && sep + 1 < w.length() ? w.substring(sep + 1) : w);
                }
                String wsDesc = wsNames.isEmpty() ? "" : (" \u00b7 " + TextUtils.join(", ", wsNames));
                wsTv.setText(listing.files.size() + " files"
                    + (listing.directories.isEmpty() ? "" : (" \u00b7 " + listing.directories.size() + " folders"))
                    + wsDesc);

                if (listing.directories.isEmpty() && listing.files.isEmpty()) {
                    list.addView(UiWidgets.text(ctx, "uploads".equals(reqScope)
                        ? "No uploaded files yet — tap + Upload above."
                        : "No matching files found.", 13f, th.FAINT, false));
                    FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
                    return;
                }

                for (final Models.FileEntry dirEntry : listing.directories) {
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 8), Theme.dp(ctx, 4), Theme.dp(ctx, 8));
                    row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
                    row.setClickable(true);
                    Spring.attachPressSpring(row, 0.985f);
                    FlipAnimator.tag(row, "dir:" + dirEntry.relPath);

                    ImageView fIc = new ImageView(ctx);
                    fIc.setImageDrawable(new AgIcons("folder", th.BLUE_TEXT).size(Theme.dp(ctx, 18)));
                    row.addView(fIc, new LinearLayout.LayoutParams(Theme.dp(ctx, 24), Theme.dp(ctx, 24)));

                    LinearLayout col = new LinearLayout(ctx);
                    col.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    cLp.leftMargin = Theme.dp(ctx, 10);
                    col.setLayoutParams(cLp);
                    TextView dTv = UiWidgets.text(ctx, dirEntry.name + "/", 13.5f, th.INK, true);
                    dTv.setSingleLine(true);
                    col.addView(dTv);
                    TextView rTv = UiWidgets.text(ctx, dirEntry.root + " folder", 11f, th.FAINT, false);
                    col.addView(rTv);
                    row.addView(col);

                    row.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        curDir[0] = dirEntry.relPath;
                        reloadRef[0].run();
                    });
                    list.addView(row);
                }

                for (final Models.FileEntry fe : listing.files) {
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 8), Theme.dp(ctx, 4), Theme.dp(ctx, 8));
                    row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
                    row.setClickable(true);
                    Spring.attachPressSpring(row, 0.985f);
                    FlipAnimator.tag(row, "file:" + fe.path);

                    if (!fe.thumbUrlPath.isEmpty()) {
                        final ImageView thumbIv = new ImageView(ctx);
                        thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        thumbIv.setClipToOutline(true);
                        thumbIv.setBackground(Theme.rect(th.SURFACE_ALT, Color.TRANSPARENT, 0, Theme.dp(ctx, 7)));
                        thumbIv.setImageDrawable(new AgIcons("image".equals(fe.kind) ? "image" : "file", th.FAINT).size(Theme.dp(ctx, 16)));
                        row.addView(thumbIv, new LinearLayout.LayoutParams(Theme.dp(ctx, 34), Theme.dp(ctx, 34)));
                        final String tUrl = fe.thumbUrlPath;
                        SHEET_THUMB_EXEC.execute(() -> {
                            try {
                                Bitmap bmp = host.api().fetchBitmap(tUrl, 128);
                                if (bmp != null) {
                                    MAIN_HANDLER.post(() -> {
                                        if (isModalAlive() && thumbIv.isAttachedToWindow()) {
                                            thumbIv.setImageBitmap(bmp);
                                        }
                                    });
                                }
                            } catch (Exception ignored) {}
                        });
                    } else {
                        row.addView(UiWidgets.fileExtensionBadge(ctx, fe.name, th));
                    }

                    LinearLayout col = new LinearLayout(ctx);
                    col.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    cLp.leftMargin = Theme.dp(ctx, 10);
                    col.setLayoutParams(cLp);
                    TextView nTv = UiWidgets.text(ctx, fe.name, 13.5f, th.INK, true);
                    nTv.setSingleLine(true);
                    nTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    col.addView(nTv);
                    String prefixTag = fe.isUpload ? "Upload" : (fe.isArtifact ? "Artifact" : fe.root);
                    String detail = fe.isUpload ? (prefixTag + " \u00b7 " + Models.formatBytesCompact(fe.sizeBytes))
                        : (prefixTag + " \u00b7 " + fe.relPath + " \u00b7 " + Models.formatBytesCompact(fe.sizeBytes));
                    TextView pTv = UiWidgets.text(ctx, detail, 11f, fe.isUpload ? th.BLUE_TEXT : th.FAINT, false);
                    pTv.setSingleLine(true);
                    pTv.setEllipsize(TextUtils.TruncateAt.START);
                    col.addView(pTv);
                    row.addView(col);

                    row.addView(UiWidgets.framelessIconBtn(ctx, th, "attach", th.MUTED, 15, 30, av -> {
                        host.haptics().confirm(av);
                        closeModal();
                        host.onAttachFileEntry(convId, fe);
                    }));

                    row.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        showFilePreviewSheet(convId, fe.path, fe.relPath);
                    });
                    row.setOnLongClickListener(v -> {
                        host.haptics().tick(v);
                        showFileItemActionsSheet(convId, fe, reloadRef[0]);
                        return true;
                    });
                    list.addView(row);
                }
                FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
            });
        };

        filterEt.addTextChangedListener(new TextWatcher() {
            private final Runnable deb = () -> { if (reloadRef[0] != null) reloadRef[0].run(); };
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                MAIN_HANDLER.removeCallbacks(deb);
                MAIN_HANDLER.postDelayed(deb, 220);
            }
        });
        reloadRef[0].run();
    }

    private void showFileItemActionsSheet(final String convId, final Models.FileEntry fe, final Runnable onReload) {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet(fe.name, null);
        TextView pathTv = UiWidgets.text(ctx, fe.path, 11f, th.FAINT, false);
        pathTv.setPadding(0, 0, 0, Theme.dp(ctx, 10));
        sheet.addView(pathTv);

        sheet.addView(actionItemRow("Preview File", "Open reader / media viewer", th.INK, v -> {
            closeModal();
            showFilePreviewSheet(convId, fe.path, fe.relPath);
        }));
        sheet.addView(actionItemRow("Attach to Composer", "Include as file attachment in your next prompt", th.BLUE_TEXT, v -> {
            closeModal();
            host.onAttachFileEntry(convId, fe);
        }));
        sheet.addView(actionItemRow("Quote @path", "Insert inline file reference", th.INK, v -> {
            closeModal();
            host.onQuoteIntoComposer("File: " + fe.name, fe.path);
        }));
        sheet.addView(actionItemRow("Copy Full Path", fe.path, th.INK, v -> {
            UiWidgets.copyText(ctx, fe.path);
            closeModal();
        }));
        if (fe.canDelete) {
            sheet.addView(actionItemRow("Delete Upload", "Remove from bridge uploads folder", th.RED, v -> {
                host.onDeleteUploadedFile(convId, fe.path, () -> {
                    showFilesBrowserSheet(convId);
                });
            }));
        }
    }

    private View actionItemRow(String title, String sub, int color, View.OnClickListener onClick) {
        Theme th = host.theme();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 11), Theme.dp(ctx, 6), Theme.dp(ctx, 11));
        row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
        row.setClickable(true);
        Spring.attachPressSpring(row, 0.985f);
        row.addView(UiWidgets.text(ctx, title, 14f, color, true));
        if (sub != null && !sub.isEmpty()) {
            TextView sTv = UiWidgets.text(ctx, sub, 11.5f, th.FAINT, false);
            sTv.setSingleLine(true);
            sTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(sTv);
        }
        row.setOnClickListener(v -> {
            host.haptics().tick(v);
            onClick.onClick(v);
        });
        return row;
    }

    void showFilePreviewSheet(final String convId, final String path, final String title) {
        final Theme th = host.theme();
        String displayTitle = (title != null && !title.isEmpty()) ? title : path;
        LinearLayout sheet = openBottomSheet(displayTitle, null);
        final TextView loadingTv = UiWidgets.text(ctx, "Loading file\u2026", 13f, th.FAINT, false);
        sheet.addView(loadingTv);

        host.loadFilePreview(convId, path, (fp, error) -> {
            if (!isModalAlive()) return;
            if (error != null || fp == null) {
                loadingTv.setText("Failed to open file: " + (error != null ? error : "unknown"));
                loadingTv.setTextColor(th.RED);
                TextView retryTv = UiWidgets.text(ctx, "Tap to retry", 13f, th.BLUE_TEXT, true);
                retryTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
                retryTv.setOnClickListener(rv -> {
                    host.haptics().tick(rv);
                    showFilePreviewSheet(convId, path, title);
                });
                sheet.addView(retryTv);
                return;
            }
            if (fp.isImage || fp.isVideo || fp.isAudio) {
                Models.MediaItem mi = new Models.MediaItem();
                mi.name = fp.name;
                mi.path = fp.path;
                mi.mimeType = fp.mimeType;
                mi.mediaKind = fp.isVideo ? "video" : (fp.isAudio ? "audio" : "image");
                mi.sizeBytes = fp.sizeBytes;
                mi.urlPath = fp.urlPath;
                mi.thumbUrlPath = fp.thumbUrlPath;
                closeModal();
                host.onOpenImageGallery(convId, Collections.singletonList(mi), 0);
                return;
            }
            if (fp.isPdf) {
                closeModal();
                host.onOpenPdf(convId, fp.name, fp.urlPath, fp.name);
                return;
            }

            LinearLayout trail = new LinearLayout(ctx);
            trail.setOrientation(LinearLayout.HORIZONTAL);
            trail.setGravity(Gravity.CENTER_VERTICAL);
            trail.addView(UiWidgets.framelessIconBtn(ctx, th, "attach", th.BLUE_TEXT, 16, 30, av -> {
                host.haptics().confirm(av);
                Models.FileEntry entry = new Models.FileEntry();
                entry.name = fp.name;
                entry.relPath = displayTitle;
                entry.path = fp.path;
                entry.mimeType = fp.mimeType;
                entry.sizeBytes = fp.sizeBytes;
                entry.urlPath = fp.urlPath;
                closeModal();
                host.onAttachFileEntry(convId, entry);
            }));
            final String lowerName = fp.name.toLowerCase(Locale.US);
            final boolean isMd = lowerName.endsWith(".md") || lowerName.endsWith(".txt");
            final boolean isHtml = lowerName.endsWith(".html") || lowerName.endsWith(".htm");
            final boolean[] wrapOn = {false};
            final boolean[] htmlPreviewOn = {false};
            final TextView[] codeTvRef = new TextView[1];
            final ScrollView sv = new ScrollView(ctx);
            final LinearLayout body = new LinearLayout(ctx);
            final Runnable[] renderCodeRef = new Runnable[1];

            final TextView wrapBtn = !isMd ? UiWidgets.text(ctx, "Wrap", 11.5f, th.MUTED, true) : null;
            if (wrapBtn != null) {
                wrapBtn.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 4), Theme.dp(ctx, 8), Theme.dp(ctx, 4));
                wrapBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 7)));
                trail.addView(wrapBtn);
            }
            if (!isMd) {
                trail.addView(UiWidgets.framelessIconBtn(ctx, th, "search", th.MUTED, 15, 30, v -> {
                    host.haptics().tick(v);
                    showTextInputSheet("Jump to Line", "Line number (1\u2026)", "", "Go", true, val -> {
                        try {
                            int lineNum = Math.max(1, Integer.parseInt(val.trim()));
                            TextView tv = codeTvRef[0];
                            if (tv != null && tv.getLayout() != null) {
                                int lineIdx = Math.min(tv.getLineCount() - 1, lineNum - 1);
                                int y = tv.getLayout().getLineTop(Math.max(0, lineIdx));
                                sv.smoothScrollTo(0, y);
                            }
                        } catch (Exception ignored) {}
                    });
                }));
            }
            trail.addView(UiWidgets.framelessIconBtn(ctx, th, "quote", th.MUTED, 16, 30, v -> {
                host.haptics().tick(v);
                String sn = fp.content.length() > 360 ? fp.content.substring(0, 360) + "\u2026" : fp.content;
                closeModal();
                host.onQuoteIntoComposer("File: " + fp.name, sn);
            }));
            trail.addView(UiWidgets.framelessIconBtn(ctx, th, "copy", th.MUTED, 16, 30, v -> {
                host.haptics().tick(v);
                UiWidgets.copyText(ctx, fp.content);
            }));

            LinearLayout newSheet = openBottomSheet(fp.name.isEmpty() ? displayTitle : fp.name, trail, false);
            TextView meta = UiWidgets.text(ctx,
                fp.path + " \u00b7 " + Models.formatBytesCompact(fp.sizeBytes) + (fp.truncated ? " (truncated)" : ""),
                11f, th.FAINT, false);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.START);
            meta.setPadding(0, 0, 0, Theme.dp(ctx, 8));
            newSheet.addView(meta);

            if (fp.isBinary) {
                TextView bin = UiWidgets.text(ctx, "Binary file (" + fp.mimeType + ") cannot be displayed as text.",
                    13f, th.MUTED, false);
                newSheet.addView(bin);
                return;
            }

            if (isHtml) {
                LinearLayout seg = new LinearLayout(ctx);
                seg.setOrientation(LinearLayout.HORIZONTAL);
                seg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
                seg.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
                LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                segLp.bottomMargin = Theme.dp(ctx, 8);
                final TextView tabCode = UiWidgets.text(ctx, "Source", 12f, th.INK, true);
                final TextView tabHtml = UiWidgets.text(ctx, "Preview", 12f, th.FAINT, false);
                tabCode.setGravity(Gravity.CENTER);
                tabHtml.setGravity(Gravity.CENTER);
                tabCode.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
                tabHtml.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
                tabCode.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                seg.addView(tabCode, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                seg.addView(tabHtml, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                newSheet.addView(seg, segLp);

                tabCode.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    htmlPreviewOn[0] = false;
                    tabCode.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                    tabCode.setTextColor(th.INK);
                    tabHtml.setBackground(null);
                    tabHtml.setTextColor(th.FAINT);
                    if (renderCodeRef[0] != null) renderCodeRef[0].run();
                });
                tabHtml.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    htmlPreviewOn[0] = true;
                    tabHtml.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                    tabHtml.setTextColor(th.INK);
                    tabCode.setBackground(null);
                    tabCode.setTextColor(th.FAINT);
                    if (renderCodeRef[0] != null) renderCodeRef[0].run();
                });
            }

            sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(430)));
            body.setOrientation(LinearLayout.VERTICAL);
            sv.addView(body);

            if (!isMd) {
                renderCodeRef[0] = () -> {
                    body.removeAllViews();
                    if (htmlPreviewOn[0]) {
                        WebView wv = new WebView(ctx);
                        WebSettings ws = wv.getSettings();
                        ws.setJavaScriptEnabled(false);
                        ws.setAllowFileAccess(false);
                        ws.setAllowContentAccess(false);
                        ws.setBuiltInZoomControls(true);
                        ws.setDisplayZoomControls(false);
                        wv.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(400)));
                        wv.loadDataWithBaseURL("about:blank", fp.content != null ? fp.content : "", "text/html", "utf-8", null);
                        body.addView(wv);
                    } else {
                        codeTvRef[0] = addNumberedCodeView(body, fp.content, wrapOn[0]);
                    }
                };
                renderCodeRef[0].run();

                if (wrapBtn != null) {
                    wrapBtn.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        wrapOn[0] = !wrapOn[0];
                        wrapBtn.setTextColor(wrapOn[0] ? th.BLUE_TEXT : th.MUTED);
                        wrapBtn.setBackground(Theme.hoverBg(wrapOn[0] ? th.BLUE_SUBTLE : Color.TRANSPARENT,
                            th.SURFACE_HOVER, Theme.dp(ctx, 7)));
                        if (renderCodeRef[0] != null) renderCodeRef[0].run();
                    });
                }
            } else {
                float dens = ctx.getResources().getDisplayMetrics().density;
                MarkdownRenderer.renderInto(ctx, body, convId, host.api(), fp.content, th, dens, host.haptics(),
                    makeRichCallbacks(convId));
            }
            newSheet.addView(sv);
        });
    }

    private TextView addNumberedCodeView(LinearLayout target, String code) {
        return addNumberedCodeView(target, code, false);
    }

    private TextView addNumberedCodeView(LinearLayout target, String code, boolean wrapLines) {
        Theme th = host.theme();
        String[] lines = (code != null ? code : "").replace("\r\n", "\n").split("\n", -1);
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        int maxLines = Math.min(lines.length, 1500);
        int lineNumColor = th.FAINT;
        int kwColor = th.PURPLE;
        int strColor = th.GREEN;
        int cmtColor = th.FAINT;
        int numColor = th.AMBER;
        Pattern tokPat = Pattern.compile(
            "(//.*$|#.*$|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\b(?:import|export|from|const|let|var|function|async|await|return|if|else|for|while|switch|case|break|class|final|private|public|static|void|int|long|boolean|float|double|def|try|catch|throw|new|null|true|false)\\b|\\b\\d+(?:\\.\\d+)?\\b)");

        for (int i = 0; i < maxLines; i++) {
            int lnStart = ssb.length();
            String prefix = String.format(Locale.US, "%4d  ", i + 1);
            ssb.append(prefix);
            ssb.setSpan(new ForegroundColorSpan(lineNumColor), lnStart, lnStart + prefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

            int codeStart = ssb.length();
            String ln = lines[i];
            ssb.append(ln);
            Matcher m = tokPat.matcher(ln);
            while (m.find()) {
                String tok = m.group();
                int col;
                if (tok.startsWith("//") || tok.startsWith("#")) col = cmtColor;
                else if (tok.startsWith("\"") || tok.startsWith("'")) col = strColor;
                else if (Character.isDigit(tok.charAt(0))) col = numColor;
                else col = kwColor;
                ssb.setSpan(new ForegroundColorSpan(col), codeStart + m.start(), codeStart + m.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (i + 1 < maxLines) ssb.append('\n');
        }
        if (lines.length > maxLines) {
            ssb.append("\n\u2026 (" + (lines.length - maxLines) + " more lines)");
        }
        TextView tv = new TextView(ctx);
        tv.setText(ssb);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTextColor(th.INK);
        tv.setTextIsSelectable(true);

        if (wrapLines) {
            tv.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
            tv.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10));
            target.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
            hsv.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10));
            hsv.addView(tv);
            target.addView(hsv);
        }
        return tv;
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
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("Review Changes", null);

        // Two-tab segmented toggle: Agent Edits vs Git Uncommitted
        LinearLayout seg = new LinearLayout(ctx);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        seg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.bottomMargin = Theme.dp(ctx, 10);
        sheet.addView(seg, segLp);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(460)));
        sheet.addView(sv);

        final LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        final TextView tabAgent = UiWidgets.text(ctx, "Agent Edits (" + agentChanges.size() + ")", 12.5f, th.INK, true);
        final TextView tabGit = UiWidgets.text(ctx, "Git Uncommitted", 12.5f, th.MUTED, false);
        tabAgent.setGravity(Gravity.CENTER);
        tabGit.setGravity(Gravity.CENTER);
        tabAgent.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
        tabGit.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
        seg.addView(tabAgent, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        seg.addView(tabGit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Runnable renderAgent = () -> {
            tabAgent.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            tabAgent.setTextColor(th.INK);
            tabGit.setBackground(null);
            tabGit.setTextColor(th.FAINT);
            Spring.pop(tabAgent, 0.96f);
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot snap = FlipAnimator.capture(body);
            body.removeAllViews();
            if (agentChanges.isEmpty()) {
                body.addView(UiWidgets.text(ctx, "No agent file edits recorded in this conversation yet. Switch to Git Uncommitted to inspect working tree changes.",
                    13f, th.FAINT, false));
                FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
                return;
            }
            for (final Models.FileChangeItem fc : agentChanges) {
                addDiffItemBlock(body, convId, fc.name, fc.path, fc.added, fc.removed, fc.diff);
            }
            FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
        };

        final Runnable[] renderGitRef = new Runnable[1];
        renderGitRef[0] = () -> {
            tabGit.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            tabGit.setTextColor(th.INK);
            tabAgent.setBackground(null);
            tabAgent.setTextColor(th.FAINT);
            Spring.pop(tabGit, 0.96f);
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot loadSnap = FlipAnimator.capture(body);
            body.removeAllViews();
            body.addView(UiWidgets.text(ctx, "Inspecting git repository\u2026", 12.5f, th.FAINT, false));
            FlipAnimator.play(body, loadSnap, FlipAnimator.listConfig(8f, dens));

            final List<Models.GitRepoChanges>[] lastRepos = new List[]{null};
            final GitDiffCallback[] applyRepos = new GitDiffCallback[1];
            applyRepos[0] = (repos, error) -> {
                if (!isModalAlive()) return;
                if (error != null && lastRepos[0] != null) {
                    Toast.makeText(ctx, error, Toast.LENGTH_LONG).show();
                    repos = lastRepos[0];
                } else if (repos != null) {
                    lastRepos[0] = repos;
                }
                FlipAnimator.Snapshot snap = FlipAnimator.capture(body);
                body.removeAllViews();
                if (repos == null) {
                    body.addView(UiWidgets.text(ctx, "Git error: " + (error != null ? error : "unknown"),
                        12.5f, th.RED, false));
                    FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
                    return;
                }
                if (repos.isEmpty()) {
                    body.addView(UiWidgets.text(ctx, "No git repositories linked to this conversation.", 13f, th.FAINT, false));
                    FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
                    return;
                }
                for (final Models.GitRepoChanges rc : repos) {
                    LinearLayout repoHdr = new LinearLayout(ctx);
                    repoHdr.setOrientation(LinearLayout.HORIZONTAL);
                    repoHdr.setGravity(Gravity.CENTER_VERTICAL);
                    repoHdr.setPadding(0, Theme.dp(ctx, 8), 0, Theme.dp(ctx, 6));
                    String hdr = rc.workspaceName + (rc.branch.isEmpty() ? "" : (" \u00b7 " + rc.branch));
                    if (rc.ahead > 0 || rc.behind > 0) {
                        hdr += " (" + (rc.ahead > 0 ? "\u2191" + rc.ahead : "")
                            + (rc.ahead > 0 && rc.behind > 0 ? " " : "")
                            + (rc.behind > 0 ? "\u2193" + rc.behind : "") + ")";
                    }
                    TextView rhTv = UiWidgets.boldText(ctx, hdr, 12.5f, th.INK);
                    repoHdr.addView(rhTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    if (!rc.files.isEmpty()) {
                        boolean anyUnstaged = rc.unstagedCount > 0 || rc.stagedCount < rc.files.size();
                        TextView stageAllBtn = UiWidgets.boldText(ctx, anyUnstaged ? "Stage All" : "Unstage All", 11.5f, th.BLUE_TEXT);
                        stageAllBtn.setPadding(Theme.dp(ctx, 9), Theme.dp(ctx, 4), Theme.dp(ctx, 9), Theme.dp(ctx, 4));
                        stageAllBtn.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 7)));
                        Spring.attachPressSpring(stageAllBtn, 0.94f);
                        stageAllBtn.setOnClickListener(v -> {
                            host.haptics().tick(v);
                            stageAllBtn.setEnabled(false);
                            host.runGitAction(convId, rc.workspace, anyUnstaged ? "stage_all" : "unstage_all", "", "", false, applyRepos[0]);
                        });
                        repoHdr.addView(stageAllBtn);
                    }
                    repoHdr.addView(UiWidgets.framelessIconBtn(ctx, th, "more", th.MUTED, 15, 28, v -> {
                        host.haptics().tick(v);
                        showGitRepoActionsSheet(convId, rc, applyRepos[0]);
                    }));
                    body.addView(repoHdr);

                    if (!rc.files.isEmpty()) {
                        LinearLayout commitCard = makeCardBox();
                        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        ccLp.bottomMargin = Theme.dp(ctx, 8);
                        body.addView(commitCard, ccLp);

                        final EditText commitEt = settingsInput("", "Commit message (" + rc.stagedCount + " staged / " + rc.files.size() + " changed)");
                        commitCard.addView(commitEt);

                        LinearLayout cBtnRow = new LinearLayout(ctx);
                        cBtnRow.setOrientation(LinearLayout.HORIZONTAL);
                        cBtnRow.setGravity(Gravity.RIGHT);
                        LinearLayout.LayoutParams cbrLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        cbrLp.topMargin = Theme.dp(ctx, 8);
                        commitCard.addView(cBtnRow, cbrLp);

                        TextView commitBtn = UiWidgets.boldText(ctx, rc.stagedCount > 0 ? "Commit Staged" : "Stage All & Commit", 12f, th.ON_BLUE);
                        commitBtn.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 7), Theme.dp(ctx, 12), Theme.dp(ctx, 7));
                        commitBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                        Spring.attachPressSpring(commitBtn, 0.95f);
                        commitBtn.setOnClickListener(v -> {
                            String msg = commitEt.getText().toString().trim();
                            if (msg.isEmpty()) {
                                Toast.makeText(ctx, "Enter a commit message", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            host.haptics().confirm(v);
                            host.hideKeyboard(commitEt);
                            commitBtn.setEnabled(false);
                            commitBtn.setText("Committing\u2026");
                            host.runGitAction(convId, rc.workspace, "commit", "", msg, rc.stagedCount == 0, applyRepos[0]);
                        });
                        cBtnRow.addView(commitBtn);

                        for (final Models.GitFileChange gf : rc.files) {
                            addGitDiffItemBlock(body, convId, rc.workspace, gf, applyRepos[0]);
                        }
                    } else {
                        body.addView(UiWidgets.text(ctx, "Working tree clean.", 12.5f, th.FAINT, false));
                    }

                    if (!rc.recentCommits.isEmpty()) {
                        body.addView(sectionHeader("Recent Commits"));
                        LinearLayout logCard = makeCardBox();
                        body.addView(logCard);
                        for (int ci = 0; ci < rc.recentCommits.size(); ci++) {
                            if (ci > 0) logCard.addView(UiWidgets.hairline(ctx, th, 0));
                            Models.GitCommitItem cm = rc.recentCommits.get(ci);
                            LinearLayout crow = new LinearLayout(ctx);
                            crow.setOrientation(LinearLayout.VERTICAL);
                            crow.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
                            crow.addView(UiWidgets.text(ctx, cm.message, 12.5f, th.INK, true));
                            crow.addView(UiWidgets.text(ctx, cm.hash + " \u00b7 " + cm.author + " \u00b7 " + cm.relativeTime, 11f, th.FAINT, false));
                            logCard.addView(crow);
                        }
                    }
                }
                FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
            };

            host.loadGitDiff(convId, applyRepos[0]);
        };
        final Runnable renderGit = renderGitRef[0];

        tabAgent.setOnClickListener(v -> { host.haptics().tick(v); renderAgent.run(); });
        tabGit.setOnClickListener(v -> { host.haptics().tick(v); renderGit.run(); });

        if (!agentChanges.isEmpty()) renderAgent.run();
        else renderGit.run();
    }

    private void addDiffItemBlock(LinearLayout body, final String convId, final String title, final String path,
                                  int added, int removed, final String diff) {
        final Theme th = host.theme();
        LinearLayout fHdr = new LinearLayout(ctx);
        fHdr.setOrientation(LinearLayout.HORIZONTAL);
        fHdr.setGravity(Gravity.CENTER_VERTICAL);
        fHdr.setPadding(0, Theme.dp(ctx, 8), 0, Theme.dp(ctx, 6));
        FlipAnimator.tag(fHdr, "diff_hdr:" + title);
        fHdr.addView(UiWidgets.fileExtensionBadge(ctx, title, th));

        TextView nTv = UiWidgets.boldText(ctx, title, 13f, th.INK);
        nTv.setSingleLine(true);
        nTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nLp.leftMargin = Theme.dp(ctx, 8);
        fHdr.addView(nTv, nLp);
        if (!path.isEmpty()) {
            nTv.setOnClickListener(v -> {
                host.haptics().tick(v);
                showFilePreviewSheet(convId, path, title);
            });
        }
        if (added > 0) fHdr.addView(UiWidgets.text(ctx, "+" + added + " ", 11.5f, th.GREEN, true));
        if (removed > 0) fHdr.addView(UiWidgets.text(ctx, "-" + removed + " ", 11.5f, th.RED, true));

        fHdr.addView(UiWidgets.framelessIconBtn(ctx, th, "copy", th.MUTED, 14, 26, v -> {
            host.haptics().tick(v);
            UiWidgets.copyText(ctx, (diff != null && !diff.isEmpty()) ? diff : title);
        }));

        fHdr.addView(UiWidgets.framelessIconBtn(ctx, th, "quote", th.BLUE_TEXT, 14, 26, v -> {
            host.haptics().tick(v);
            String sn = (diff != null && !diff.isEmpty())
                ? (diff.length() > 360 ? diff.substring(0, 360) + "\u2026" : diff)
                : path;
            closeModal();
            host.onQuoteIntoComposer("Comment on " + title, sn);
        }));

        body.addView(fHdr);
        if (diff != null && !diff.isEmpty()) {
            MarkdownRenderer.addCodeBlock(ctx, body, "diff", diff, th,
                ctx.getResources().getDisplayMetrics().density, host.haptics());
        }
    }

    private void addGitDiffItemBlock(LinearLayout body, final String convId, final String workspace,
                                     final Models.GitFileChange gf, final GitDiffCallback refreshCb) {
        final Theme th = host.theme();
        final String title = "[" + gf.status + "] " + gf.relPath;
        LinearLayout fHdr = new LinearLayout(ctx);
        fHdr.setOrientation(LinearLayout.HORIZONTAL);
        fHdr.setGravity(Gravity.CENTER_VERTICAL);
        fHdr.setPadding(0, Theme.dp(ctx, 8), 0, Theme.dp(ctx, 6));
        fHdr.addView(UiWidgets.fileExtensionBadge(ctx, gf.name, th));

        TextView nTv = UiWidgets.boldText(ctx, title, 13f, th.INK);
        nTv.setSingleLine(true);
        nTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nLp.leftMargin = Theme.dp(ctx, 8);
        fHdr.addView(nTv, nLp);
        if (gf.path != null && !gf.path.isEmpty()) {
            nTv.setOnClickListener(v -> {
                host.haptics().tick(v);
                showFilePreviewSheet(convId, gf.path, title);
            });
        }
        if (gf.added > 0) fHdr.addView(UiWidgets.text(ctx, "+" + gf.added + " ", 11f, th.GREEN, true));
        if (gf.removed > 0) fHdr.addView(UiWidgets.text(ctx, "-" + gf.removed + " ", 11f, th.RED, true));

        TextView stageBtn = UiWidgets.boldText(ctx, gf.staged ? "Staged" : "Stage", 11f, gf.staged ? th.GREEN : th.BLUE_TEXT);
        stageBtn.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 3), Theme.dp(ctx, 8), Theme.dp(ctx, 3));
        stageBtn.setBackground(Theme.rect(gf.staged ? th.GREEN_BG : th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 6)));
        Spring.attachPressSpring(stageBtn, 0.92f);
        stageBtn.setOnClickListener(v -> {
            host.haptics().tick(v);
            stageBtn.setEnabled(false);
            host.runGitAction(convId, workspace, gf.staged ? "unstage" : "stage", gf.relPath, "", false, refreshCb);
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.leftMargin = Theme.dp(ctx, 4);
        sLp.rightMargin = Theme.dp(ctx, 2);
        fHdr.addView(stageBtn, sLp);

        fHdr.addView(UiWidgets.framelessIconBtn(ctx, th, "more", th.MUTED, 14, 26, v -> {
            host.haptics().tick(v);
            showFileDiffActionsSheet(convId, workspace, gf, refreshCb);
        }));

        body.addView(fHdr);
        if (gf.diff != null && !gf.diff.isEmpty()) {
            MarkdownRenderer.addCodeBlock(ctx, body, "diff", gf.diff, th,
                ctx.getResources().getDisplayMetrics().density, host.haptics());
        }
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

    private void showModelPicker(final boolean inActiveChat, final String overrideProvider, final boolean forceRefresh) {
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
        if (!forceRefresh && cached != null && !cached.isEmpty()) {
            populateProviderModelsBody(modelsHolder, inActiveChat, normalizedActiveProv, cached, null);
        } else {
            modelsHolder.addView(UiWidgets.text(ctx, "Loading models from host bridge\u2026", 12.5f, th.FAINT, false));
            host.loadProviderModels(forceRefresh, (catalogs, err) -> {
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

        // Approval / Permission Mode for Codex & Claude Code
        if ("codex".equals(provId) || "claude-code".equals(provId)) {
            target.addView(sectionHeader("Permission & Approval Mode"));
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setHorizontalScrollBarEnabled(false);
            LinearLayout mChips = new LinearLayout(ctx);
            mChips.setOrientation(LinearLayout.HORIZONTAL);
            String curAppr = host.getSelectedApprovalMode();
            String[][] modes = {
                {"ask", "Ask Approvals"},
                {"auto", "Auto Edits"},
                {"plan", "Plan / Read-Only"},
                {"yolo", "Full Bypass"}
            };
            for (final String[] md : modes) {
                boolean selM = md[0].equals(curAppr);
                TextView ch = UiWidgets.text(ctx, md[1], 11.5f, selM ? th.ON_BLUE : th.MUTED, selM);
                ch.setPadding(Theme.dp(ctx, 11), Theme.dp(ctx, 6), Theme.dp(ctx, 11), Theme.dp(ctx, 6));
                ch.setBackground(Theme.rect(selM ? th.BLUE : th.SURFACE, th.BORDER,
                    selM ? 0 : Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 9)));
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
            hsv.addView(mChips);
            target.addView(hsv);
        }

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
        showThemeSheet(Theme.CAT_ALL, 0, true);
    }

    void showThemeSheet(final String initialCategory, final int restoreScrollY, boolean animateEntrance) {
        final Theme th = host.theme();
        final String[] activeCat = {
            (initialCategory != null && !initialCategory.isEmpty()) ? initialCategory : Theme.CAT_ALL
        };

        TextView badge = UiWidgets.boldText(ctx, th.themeName, 11f, th.BLUE_TEXT);
        badge.setPadding(Theme.dp(ctx, 9), Theme.dp(ctx, 4), Theme.dp(ctx, 9), Theme.dp(ctx, 4));
        badge.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.rightMargin = Theme.dp(ctx, 6);
        badge.setLayoutParams(bLp);

        LinearLayout sheet = openBottomSheet("Themes & Colors", badge, animateEntrance);

        // Category Tabs with sliding Spring indicator
        FrameLayout tabsHost = new FrameLayout(ctx);
        tabsHost.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams thLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 36));
        thLp.bottomMargin = Theme.dp(ctx, 10);
        sheet.addView(tabsHost, thLp);

        final View catIndicator = new View(ctx);
        catIndicator.setBackground(Theme.rect(th.SURFACE_HOVER, th.BORDER_SUBTLE,
            Math.max(1, Theme.dp(ctx, 0.8f)), Theme.dp(ctx, 8)));
        FrameLayout.LayoutParams ciLp = new FrameLayout.LayoutParams(
            Theme.dp(ctx, 60), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        ciLp.topMargin = Theme.dp(ctx, 3);
        ciLp.bottomMargin = Theme.dp(ctx, 3);
        tabsHost.addView(catIndicator, ciLp);

        final LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRow.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        tabsHost.addView(tabRow, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Scrollable Swatch Grid
        final ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 360)));

        // GUI Accent Swatch Strip (pinned above grid)
        TextView accHdr = UiWidgets.text(ctx, "GUI Accent Color", 11.5f, th.MUTED, true);
        accHdr.setPadding(0, 0, 0, Theme.dp(ctx, 6));
        sheet.addView(accHdr);

        HorizontalScrollView accScroll = new HorizontalScrollView(ctx);
        accScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        asLp.bottomMargin = Theme.dp(ctx, 12);
        sheet.addView(accScroll, asLp);

        LinearLayout accRow = new LinearLayout(ctx);
        accRow.setOrientation(LinearLayout.HORIZONTAL);
        accRow.setClipChildren(false);
        accRow.setPadding(Theme.dp(ctx, 2), Theme.dp(ctx, 2), Theme.dp(ctx, 2), Theme.dp(ctx, 2));
        accScroll.addView(accRow);

        for (final Theme.AccentSpec acc : Theme.ACCENTS) {
            boolean sel = acc.id.equals(th.accentId);
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 2), Theme.dp(ctx, 4), Theme.dp(ctx, 2));
            item.setClickable(true);
            Spring.attachPressSpring(item, 0.90f);

            FrameLayout ring = new FrameLayout(ctx);
            ring.setBackground(Theme.circle(Color.TRANSPARENT, sel ? th.INK : th.BORDER,
                sel ? Theme.dp(ctx, 2) : Math.max(1, Theme.dp(ctx, 1f))));
            View dot = new View(ctx);
            int swatchCol = Theme.accentSwatchColor(acc, th.lightMode);
            dot.setBackground(Theme.circle(swatchCol, Color.TRANSPARENT, 0));
            ring.addView(dot, new FrameLayout.LayoutParams(Theme.dp(ctx, 22), Theme.dp(ctx, 22), Gravity.CENTER));
            if ("auto".equals(acc.id)) {
                TextView aTv = UiWidgets.boldText(ctx, "A", 10.5f, Theme.contrastOn(swatchCol));
                aTv.setGravity(Gravity.CENTER);
                ring.addView(aTv, new FrameLayout.LayoutParams(Theme.dp(ctx, 22), Theme.dp(ctx, 22), Gravity.CENTER));
            }
            item.addView(ring, new LinearLayout.LayoutParams(Theme.dp(ctx, 30), Theme.dp(ctx, 30)));

            TextView lbl = UiWidgets.text(ctx, acc.name, 10f, sel ? th.INK : th.FAINT, sel);
            lbl.setPadding(0, Theme.dp(ctx, 3), 0, 0);
            item.addView(lbl);

            item.setOnClickListener(v -> {
                host.haptics().tick(v);
                Spring.pop(ring, 0.84f);
                host.onSetTheme(th.themeId, acc.id, true, activeCat[0], sv.getScrollY());
            });
            accRow.addView(item);
        }

        TextView presetHdr = UiWidgets.text(ctx, "GUI Theme Presets", 11.5f, th.MUTED, true);
        presetHdr.setPadding(0, 0, 0, Theme.dp(ctx, 6));
        sheet.addView(presetHdr);

        sheet.addView(sv);

        final LinearLayout grid = new LinearLayout(ctx);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setPadding(0, Theme.dp(ctx, 2), 0, Theme.dp(ctx, 10));
        sv.addView(grid);

        final Runnable[] populateGrid = new Runnable[1];
        populateGrid[0] = () -> {
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot snap = FlipAnimator.capture(grid);
            grid.removeAllViews();

            List<Theme.ThemeSpec> matching = new ArrayList<>();
            for (Theme.ThemeSpec s : Theme.PRESETS) {
                if (Theme.CAT_ALL.equals(activeCat[0]) || s.category.equals(activeCat[0])) {
                    matching.add(s);
                }
            }

            LinearLayout row = null;
            for (int i = 0; i < matching.size(); i++) {
                if (i % 2 == 0) {
                    row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setClipChildren(false);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.bottomMargin = Theme.dp(ctx, 8);
                    grid.addView(row, rLp);
                }

                final Theme.ThemeSpec spec = matching.get(i);
                final Theme pv = new Theme(spec.id, th.accentId);
                final boolean sel = spec.id.equals(th.themeId);

                LinearLayout card = new LinearLayout(ctx);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 8), Theme.dp(ctx, 8), Theme.dp(ctx, 8));
                card.setBackground(Theme.rect(pv.SURFACE, sel ? pv.BLUE : pv.BORDER,
                    sel ? Theme.dp(ctx, 2) : Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
                card.setClickable(true);
                Spring.attachPressSpring(card, 0.96f);
                FlipAnimator.tag(card, "theme_card:" + spec.id);

                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i % 2 == 0) cLp.rightMargin = Theme.dp(ctx, 8);
                card.setLayoutParams(cLp);

                // Mini live GUI preview frame
                LinearLayout miniGui = new LinearLayout(ctx);
                miniGui.setOrientation(LinearLayout.HORIZONTAL);
                miniGui.setBackground(Theme.rect(pv.BG, pv.BORDER_SUBTLE,
                    Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
                miniGui.setClipToOutline(true);
                LinearLayout.LayoutParams mgLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 48));
                mgLp.bottomMargin = Theme.dp(ctx, 7);
                card.addView(miniGui, mgLp);

                // Mini sidebar sliver
                LinearLayout miniSb = new LinearLayout(ctx);
                miniSb.setOrientation(LinearLayout.VERTICAL);
                miniSb.setBackgroundColor(pv.SIDEBAR_BG);
                miniSb.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 5), Theme.dp(ctx, 3), Theme.dp(ctx, 4));
                View sbDot = new View(ctx);
                sbDot.setBackground(Theme.rect(pv.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 2)));
                miniSb.addView(sbDot, new LinearLayout.LayoutParams(Theme.dp(ctx, 8), Theme.dp(ctx, 3)));
                View sbLine = new View(ctx);
                sbLine.setBackground(Theme.rect(pv.FAINT, Color.TRANSPARENT, 0, Theme.dp(ctx, 2)));
                LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 6), Theme.dp(ctx, 2));
                slLp.topMargin = Theme.dp(ctx, 4);
                miniSb.addView(sbLine, slLp);
                miniGui.addView(miniSb, new LinearLayout.LayoutParams(Theme.dp(ctx, 15), ViewGroup.LayoutParams.MATCH_PARENT));

                // Mini chat area
                LinearLayout miniMain = new LinearLayout(ctx);
                miniMain.setOrientation(LinearLayout.VERTICAL);
                miniMain.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 5), Theme.dp(ctx, 6), Theme.dp(ctx, 5));
                miniGui.addView(miniMain, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

                // Mini top dots
                LinearLayout miniTop = new LinearLayout(ctx);
                miniTop.setOrientation(LinearLayout.HORIZONTAL);
                miniTop.setGravity(Gravity.CENTER_VERTICAL);
                View mTitle = new View(ctx);
                mTitle.setBackground(Theme.rect(pv.INK, Color.TRANSPARENT, 0, Theme.dp(ctx, 2)));
                miniTop.addView(mTitle, new LinearLayout.LayoutParams(Theme.dp(ctx, 28), Theme.dp(ctx, 3)));
                miniTop.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
                View mGreen = new View(ctx);
                mGreen.setBackground(Theme.circle(pv.GREEN, Color.TRANSPARENT, 0));
                miniTop.addView(mGreen, new LinearLayout.LayoutParams(Theme.dp(ctx, 4), Theme.dp(ctx, 4)));
                miniMain.addView(miniTop);

                // Mini bubble + bottom bar
                miniMain.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 1f));
                LinearLayout miniBot = new LinearLayout(ctx);
                miniBot.setOrientation(LinearLayout.HORIZONTAL);
                miniBot.setGravity(Gravity.CENTER_VERTICAL);
                View pill = new View(ctx);
                pill.setBackground(Theme.rect(pv.BLUE_SUBTLE, pv.BLUE, Math.max(1, Theme.dp(ctx, 0.8f)), Theme.dp(ctx, 99)));
                miniBot.addView(pill, new LinearLayout.LayoutParams(Theme.dp(ctx, 22), Theme.dp(ctx, 7)));
                miniBot.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
                View sendDot = new View(ctx);
                sendDot.setBackground(Theme.circle(pv.SEND_BG, Color.TRANSPARENT, 0));
                miniBot.addView(sendDot, new LinearLayout.LayoutParams(Theme.dp(ctx, 10), Theme.dp(ctx, 10)));
                miniMain.addView(miniBot);

                // Label + checkmark footer
                LinearLayout foot = new LinearLayout(ctx);
                foot.setOrientation(LinearLayout.HORIZONTAL);
                foot.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout txtCol = new LinearLayout(ctx);
                txtCol.setOrientation(LinearLayout.VERTICAL);
                TextView nTv = UiWidgets.text(ctx, spec.name, 12.5f, pv.INK, true);
                nTv.setSingleLine(true);
                nTv.setEllipsize(TextUtils.TruncateAt.END);
                txtCol.addView(nTv);
                TextView sTv = UiWidgets.text(ctx, spec.subtitle, 10f, pv.FAINT, false);
                sTv.setSingleLine(true);
                sTv.setEllipsize(TextUtils.TruncateAt.END);
                txtCol.addView(sTv);
                foot.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (sel) {
                    ImageView ck = new ImageView(ctx);
                    ck.setImageDrawable(new AgIcons("check_circle", pv.BLUE_TEXT).size(Theme.dp(ctx, 15)));
                    foot.addView(ck, new LinearLayout.LayoutParams(Theme.dp(ctx, 15), Theme.dp(ctx, 15)));
                }
                card.addView(foot);

                card.setOnClickListener(v -> {
                    host.haptics().confirm(v);
                    Spring.flipSwap(card, null);
                    host.onSetTheme(spec.id, th.accentId, true, activeCat[0], sv.getScrollY());
                });

                row.addView(card);
            }
            if (matching.size() % 2 == 1 && row != null) {
                row.addView(new View(ctx), new LinearLayout.LayoutParams(0, Theme.dp(ctx, 10), 1f));
            }

            if (snap.isEmpty()) {
                FlipAnimator.staggerIn(grid, 14, 0f, Theme.dp(ctx, 10), 0.94f);
            } else {
                FlipAnimator.play(grid, snap, new FlipAnimator.Config()
                    .enter(0f, Theme.dp(ctx, 12), 0.92f)
                    .spring(760f, 34f)
                    .stagger(12, 8));
            }
        };

        final String[][] cats = {
            {Theme.CAT_ALL, "All"},
            {Theme.CAT_BLACK, "Black"},
            {Theme.CAT_COLOR, "Colored"},
            {Theme.CAT_LIGHT, "Light"}
        };
        final Map<String, TextView> catViews = new LinkedHashMap<>();
        final Runnable updateCatTabs = () -> {
            for (Map.Entry<String, TextView> e : catViews.entrySet()) {
                boolean s = e.getKey().equals(activeCat[0]);
                e.getValue().setTextColor(s ? th.INK : th.FAINT);
                e.getValue().setTypeface(s ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
            }
            final TextView actTv = catViews.get(activeCat[0]);
            if (actTv != null) {
                tabRow.post(() -> {
                    int w = actTv.getWidth();
                    if (w <= 0) return;
                    Spring.springWidth(catIndicator, w, 780f, 35f);
                    Spring.springTranslate(catIndicator, actTv.getLeft() + Theme.dp(ctx, 3), 0f, 780f, 35f);
                });
            }
        };

        for (final String[] c : cats) {
            TextView tv = UiWidgets.text(ctx, c[1], 12f, c[0].equals(activeCat[0]) ? th.INK : th.FAINT, true);
            tv.setGravity(Gravity.CENTER);
            tv.setClickable(true);
            tv.setOnClickListener(v -> {
                if (c[0].equals(activeCat[0])) return;
                host.haptics().tick(v);
                activeCat[0] = c[0];
                Spring.pop(v, 0.94f);
                updateCatTabs.run();
                populateGrid[0].run();
            });
            catViews.put(c[0], tv);
            tabRow.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        updateCatTabs.run();
        populateGrid[0].run();
        if (restoreScrollY > 0) {
            sv.post(() -> sv.scrollTo(0, restoreScrollY));
        }
    }

    // --------------------------------------------------- SETTINGS SHEET ----

    void showSettingsSheet() {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("Settings", null, !isModalAlive());

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 500)));
        sheet.addView(sv);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        // Appearance (Theme summary + quick preset pills + full Theme Studio button)
        body.addView(UiWidgets.text(ctx, "Appearance", 12.5f, th.MUTED, true));
        LinearLayout themeBox = new LinearLayout(ctx);
        themeBox.setOrientation(LinearLayout.VERTICAL);
        themeBox.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 10), Theme.dp(ctx, 12), Theme.dp(ctx, 10));
        themeBox.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = Theme.dp(ctx, 6);
        trLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(themeBox, trLp);

        LinearLayout themeTop = new LinearLayout(ctx);
        themeTop.setOrientation(LinearLayout.HORIZONTAL);
        themeTop.setGravity(Gravity.CENTER_VERTICAL);
        themeTop.setClickable(true);
        Spring.attachPressSpring(themeTop, 0.985f);
        themeTop.setOnClickListener(v -> {
            host.haptics().tick(v);
            showThemeSheet(Theme.CAT_ALL, 0, true);
        });

        LinearLayout swatchDots = new LinearLayout(ctx);
        swatchDots.setOrientation(LinearLayout.HORIZONTAL);
        swatchDots.setGravity(Gravity.CENTER_VERTICAL);
        swatchDots.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 5), Theme.dp(ctx, 6), Theme.dp(ctx, 5));
        swatchDots.setBackground(Theme.rect(th.BG, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
        View d1 = new View(ctx); d1.setBackground(Theme.circle(th.INK, Color.TRANSPARENT, 0));
        View d2 = new View(ctx); d2.setBackground(Theme.circle(th.BLUE, Color.TRANSPARENT, 0));
        LinearLayout.LayoutParams d2Lp = new LinearLayout.LayoutParams(Theme.dp(ctx, 10), Theme.dp(ctx, 10));
        d2Lp.leftMargin = Theme.dp(ctx, 4);
        swatchDots.addView(d1, new LinearLayout.LayoutParams(Theme.dp(ctx, 10), Theme.dp(ctx, 10)));
        swatchDots.addView(d2, d2Lp);
        themeTop.addView(swatchDots);

        LinearLayout tInfo = new LinearLayout(ctx);
        tInfo.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tiLp.leftMargin = Theme.dp(ctx, 10);
        tInfo.setLayoutParams(tiLp);
        tInfo.addView(UiWidgets.text(ctx, th.themeName, 13.5f, th.INK, true));
        Theme.AccentSpec activeAcc = Theme.findAccent(th.accentId);
        tInfo.addView(UiWidgets.text(ctx, "Accent: " + activeAcc.name + " \u00b7 " + Theme.PRESETS.length + " themes",
            11.5f, th.FAINT, false));
        themeTop.addView(tInfo);

        TextView customizeBtn = UiWidgets.boldText(ctx, "Themes & Colors \u203a", 12f, th.BLUE_TEXT);
        customizeBtn.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 6), Theme.dp(ctx, 10), Theme.dp(ctx, 6));
        customizeBtn.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
        themeTop.addView(customizeBtn);
        themeBox.addView(themeTop);

        // Quick 1-tap theme chips inside Settings
        HorizontalScrollView qScroll = new HorizontalScrollView(ctx);
        qScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams qsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qsLp.topMargin = Theme.dp(ctx, 10);
        themeBox.addView(qScroll, qsLp);

        LinearLayout qRow = new LinearLayout(ctx);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        qScroll.addView(qRow);
        String[] quickIds = {"obsidian", "oled_black", "black_cyan", "black_crimson", "midnight", "aurora", "forest", "amethyst", "light", "warm_paper"};
        for (final String qid : quickIds) {
            final Theme.ThemeSpec sp = Theme.findPreset(qid);
            Theme pv = new Theme(sp.id, "auto");
            boolean act = sp.id.equals(th.themeId);
            LinearLayout chip = new LinearLayout(ctx);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
            chip.setBackground(Theme.rect(act ? pv.BLUE_SUBTLE : pv.BG,
                act ? pv.BLUE : th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 99)));
            LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chLp.rightMargin = Theme.dp(ctx, 6);
            chip.setLayoutParams(chLp);
            Spring.attachPressSpring(chip, 0.94f);

            View cDot = new View(ctx);
            cDot.setBackground(Theme.circle(pv.BLUE, Color.TRANSPARENT, 0));
            LinearLayout.LayoutParams cdLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 8), Theme.dp(ctx, 8));
            cdLp.rightMargin = Theme.dp(ctx, 5);
            chip.addView(cDot, cdLp);
            chip.addView(UiWidgets.text(ctx, sp.name, 11.5f, act ? th.INK : pv.INK, act));
            chip.setOnClickListener(v -> {
                host.haptics().tick(v);
                Spring.pop(v, 0.92f);
                host.onSetTheme(sp.id, "auto", false, Theme.CAT_ALL, 0);
            });
            qRow.addView(chip);
        }

        // Liquid Glass & Global Illumination atmosphere control
        body.addView(UiWidgets.text(ctx, "Glass & GI Atmosphere", 12.5f, th.MUTED, true));
        LinearLayout glassSeg = new LinearLayout(ctx);
        glassSeg.setOrientation(LinearLayout.HORIZONTAL);
        glassSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        glassSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams gbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gbLp.topMargin = Theme.dp(ctx, 6);
        gbLp.bottomMargin = Theme.dp(ctx, 14);
        final String curGlass = host.getGlassMode();
        final String[][] glassModes = {{"full", "Full Glass & GI"}, {"subtle", "Subtle"}};
        final TextView[] glassSegTvs = new TextView[glassModes.length];
        for (int idx = 0; idx < glassModes.length; idx++) {
            final int pos = idx;
            final String[] gm = glassModes[idx];
            boolean act = gm[0].equals(curGlass);
            TextView tv = UiWidgets.text(ctx, gm[1], 12f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setGlassMode(gm[0]);
                for (int k = 0; k < glassSegTvs.length; k++) {
                    boolean a = (k == pos);
                    glassSegTvs[k].setTextColor(a ? th.INK : th.FAINT);
                    glassSegTvs[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    glassSegTvs[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)) : null);
                    if (a) Spring.pop(glassSegTvs[k], 0.94f);
                }
            });
            glassSegTvs[idx] = tv;
            glassSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.addView(glassSeg, gbLp);

        // Composer default inside chat (in-place FLIP!)
        body.addView(UiWidgets.text(ctx, "In-Chat Composer Default", 12.5f, th.MUTED, true));
        LinearLayout sendSeg = new LinearLayout(ctx);
        sendSeg.setOrientation(LinearLayout.HORIZONTAL);
        sendSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        sendSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams sgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sgLp.topMargin = Theme.dp(ctx, 6);
        sgLp.bottomMargin = Theme.dp(ctx, 14);
        String ct = host.getComposerTarget();
        final String[][] targets = {{"reply", "Reply here"}, {"new", "New chat"}, {"followup", "Follow-up"}};
        final TextView[] setSegTvs = new TextView[targets.length];
        for (int idx = 0; idx < targets.length; idx++) {
            final int pos = idx;
            final String[] tg = targets[idx];
            boolean act = tg[0].equals(ct);
            TextView tv = UiWidgets.text(ctx, tg[1], 12f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setComposerTarget(tg[0]);
                for (int k = 0; k < setSegTvs.length; k++) {
                    boolean a = (k == pos);
                    setSegTvs[k].setTextColor(a ? th.INK : th.FAINT);
                    setSegTvs[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    setSegTvs[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)) : null);
                    if (a) Spring.pop(setSegTvs[k], 0.94f);
                }
            });
            setSegTvs[idx] = tv;
            sendSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.addView(sendSeg, sgLp);

        // Chat Display switches (animated in-place without sheet reload!)
        body.addView(UiWidgets.text(ctx, "Agent Canvas", 12.5f, th.MUTED, true));
        LinearLayout prefsGroup = new LinearLayout(ctx);
        prefsGroup.setOrientation(LinearLayout.VERTICAL);
        prefsGroup.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams pgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pgLp.topMargin = Theme.dp(ctx, 6);
        pgLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(prefsGroup, pgLp);

        prefsGroup.addView(switchRow("Keep Screen Awake", "Prevent sleep during live agent runs",
            host.isKeepAwake(), newOn -> {
                host.setKeepAwake(newOn);
                host.onPrefsChanged();
            }));
        prefsGroup.addView(UiWidgets.hairline(ctx, th, 12));
        prefsGroup.addView(switchRow("Include Thought Process", "Show reasoning inside Worked disclosure",
            host.isShowThinking(), newOn -> {
                host.setShowThinking(newOn);
                host.onPrefsChanged();
            }));
        prefsGroup.addView(UiWidgets.hairline(ctx, th, 12));
        prefsGroup.addView(switchRow("Include Tool Steps", "Show file reads, edits, and commands",
            host.isShowTools(), newOn -> {
                host.setShowTools(newOn);
                host.onPrefsChanged();
            }));
        prefsGroup.addView(UiWidgets.hairline(ctx, th, 12));
        prefsGroup.addView(switchRow("Reply Completion Haptic", "Pulse gently when an active turn finishes",
            host.isNotifyOnComplete(), newOn -> {
                host.setNotifyOnComplete(newOn);
            }));
        prefsGroup.addView(UiWidgets.hairline(ctx, th, 12));
        prefsGroup.addView(switchRow("Background Alert Monitor", "Foreground listener for finishes, approvals & low quota",
            host.isBackgroundMonitorEnabled(), newOn -> {
                host.setBackgroundMonitorEnabled(newOn);
            }));

        // Home Feed Order (keep created-time order by default so live agents don't jump around)
        body.addView(UiWidgets.text(ctx, "Home Feed Order", 12.5f, th.MUTED, true));
        LinearLayout sortSeg = new LinearLayout(ctx);
        sortSeg.setOrientation(LinearLayout.HORIZONTAL);
        sortSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        sortSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams srtLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srtLp.topMargin = Theme.dp(ctx, 6);
        srtLp.bottomMargin = Theme.dp(ctx, 14);
        final boolean sortRecentNow = host.isHomeSortByRecent();
        final String[] sortLabels = {"Newest created (Stable)", "Recent activity"};
        final TextView[] sortBtns = new TextView[2];
        for (int sIdx = 0; sIdx < 2; sIdx++) {
            final boolean isRecent = (sIdx == 1);
            boolean act = (isRecent == sortRecentNow);
            TextView tv = UiWidgets.text(ctx, sortLabels[sIdx], 12f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setHomeSortByRecent(isRecent);
                for (int k = 0; k < 2; k++) {
                    boolean a = ((k == 1) == isRecent);
                    sortBtns[k].setTextColor(a ? th.INK : th.FAINT);
                    sortBtns[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    sortBtns[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)) : null);
                    if (a) Spring.pop(sortBtns[k], 0.94f);
                }
            });
            sortBtns[sIdx] = tv;
            sortSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.addView(sortSeg, srtLp);

        // New Chat Engine toggle (Desktop Sync vs Official Interactive ACP)
        body.addView(UiWidgets.text(ctx, "New Chat Engine", 12.5f, th.MUTED, true));
        LinearLayout engSeg = new LinearLayout(ctx);
        engSeg.setOrientation(LinearLayout.HORIZONTAL);
        engSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        engSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams egLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        egLp.topMargin = Theme.dp(ctx, 6);
        egLp.bottomMargin = Theme.dp(ctx, 4);
        final boolean acpNow = "acp".equalsIgnoreCase(host.getChatEngine());
        final String[] engLabels = {"Desktop Sync", "Interactive ACP"};
        final TextView[] engBtns = new TextView[2];
        for (int eIdx = 0; eIdx < 2; eIdx++) {
            final boolean isAcp = (eIdx == 1);
            boolean act = (isAcp == acpNow);
            TextView tv = UiWidgets.text(ctx, engLabels[eIdx], 12f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setChatEngine(isAcp ? "acp" : "desktop");
                for (int k = 0; k < 2; k++) {
                    boolean a = ((k == 1) == isAcp);
                    engBtns[k].setTextColor(a ? th.INK : th.FAINT);
                    engBtns[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    engBtns[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)) : null);
                    if (a) Spring.pop(engBtns[k], 0.94f);
                }
            });
            engBtns[eIdx] = tv;
            engSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.addView(engSeg, egLp);
        String agyHint = host.api().isLastAgyReady()
            ? "Interactive ACP supports remote approvals & instant stop (agy ACP ready)"
            : (host.api().isLastAgyInstalled()
                ? "Run 'agy' once on PC to sign in for ACP & /btw"
                : "Official agy CLI not detected on host PC");
        TextView agyHintTv = UiWidgets.text(ctx, agyHint, 11f, th.FAINT, false);
        LinearLayout.LayoutParams ahLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ahLp.bottomMargin = Theme.dp(ctx, 14);
        agyHintTv.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 2), Theme.dp(ctx, 4), 0);
        body.addView(agyHintTv, ahLp);

        // Quick shortcut to Usage & Token Meters (keeps Home header uncluttered)
        LinearLayout usageCard = new LinearLayout(ctx);
        usageCard.setOrientation(LinearLayout.HORIZONTAL);
        usageCard.setGravity(Gravity.CENTER_VERTICAL);
        usageCard.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 10), Theme.dp(ctx, 12), Theme.dp(ctx, 10));
        usageCard.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        usageCard.setClickable(true);
        Spring.attachPressSpring(usageCard, 0.985f);
        usageCard.setOnClickListener(v -> {
            host.haptics().tick(v);
            host.onOpenUsageSheet();
        });
        ImageView ugIc = new ImageView(ctx);
        ugIc.setImageDrawable(new AgIcons("gauge", th.BLUE_TEXT).size(Theme.dp(ctx, 16)));
        usageCard.addView(ugIc, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));
        LinearLayout ugTextCol = new LinearLayout(ctx);
        ugTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ugTLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ugTLp.leftMargin = Theme.dp(ctx, 10);
        ugTextCol.addView(UiWidgets.text(ctx, "Usage & Token Meters", 13.5f, th.INK, true));
        ugTextCol.addView(UiWidgets.text(ctx, "Context window, 5h/7d & local totals", 11.5f, th.FAINT, false));
        usageCard.addView(ugTextCol, ugTLp);
        usageCard.addView(UiWidgets.boldText(ctx, "Open \u203a", 12f, th.BLUE_TEXT));
        LinearLayout.LayoutParams ucLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ucLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(usageCard, ucLp);

        // Bridge Connection
        body.addView(UiWidgets.text(ctx, "Bridge Connection", 12.5f, th.MUTED, true));
        LinearLayout bGroup = new LinearLayout(ctx);
        bGroup.setOrientation(LinearLayout.VERTICAL);
        bGroup.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 12), Theme.dp(ctx, 12), Theme.dp(ctx, 12));
        bGroup.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bgLp.topMargin = Theme.dp(ctx, 6);
        bgLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(bGroup, bgLp);

        String ep = host.api().getActiveLabel();
        long lat = host.api().getLastLatencyMs();
        bGroup.addView(UiWidgets.text(ctx, lat >= 0 ? (ep + " \u00B7 " + lat + "ms") : ep,
            12f, lat >= 0 ? th.GREEN : th.RED, true));

        bGroup.addView(fieldTitle("LAN URL"));
        final EditText lanEt = settingsInput(host.api().getLanUrl(), "http://192.168.1.100:4420");
        bGroup.addView(lanEt);

        bGroup.addView(fieldTitle("Tailscale URL"));
        final EditText tsEt = settingsInput(host.api().getTailscaleUrl(), "http://100.64.0.1:4420");
        bGroup.addView(tsEt);

        bGroup.addView(fieldTitle("Bearer Token"));
        final EditText tokEt = settingsInput(host.api().getToken(), "Bridge token");
        bGroup.addView(tokEt);

        TextView saveBtn = UiWidgets.boldText(ctx, "Save & Test Connection", 13f, th.ON_BLUE);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
        saveBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        saveBtn.setClickable(true);
        Spring.attachPressSpring(saveBtn, 0.96f);
        saveBtn.setOnClickListener(v -> {
            host.haptics().confirm(v);
            host.hideKeyboard(tokEt);
            host.onTestBridge(lanEt.getText().toString(), tsEt.getText().toString(), tokEt.getText().toString());
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.topMargin = Theme.dp(ctx, 12);
        bGroup.addView(saveBtn, sbLp);

        body.addView(diagLine("Language Server", host.api().isLastLsConnected() ? "Connected" : "Unknown"));
        body.addView(diagLine("Antigravity CLI (ACP)",
            host.api().isLastAgyReady() ? "Ready" : (host.api().isLastAgyInstalled() ? "Installed (Sign-in needed)" : "Not installed")));
        body.addView(diagLine("Codex App-Server", host.api().isLastCodexEnabled() ? "Ready" : "Not configured"));
        body.addView(diagLine("Claude Code SDK", host.api().isLastClaudeEnabled() ? "Ready" : "Not configured"));
        body.addView(diagLine("Android", "API " + Build.VERSION.SDK_INT + " (" + Build.VERSION.RELEASE + ")"));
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

    private LinearLayout makeCardBox() {
        Theme th = host.theme();
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 11), Theme.dp(ctx, 12), Theme.dp(ctx, 11));
        card.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        card.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return card;
    }

    private TextView sectionHeader(String title) {
        TextView tv = UiWidgets.text(ctx, title, 12f, host.theme().FAINT, true);
        tv.setPadding(0, Theme.dp(ctx, 12), 0, Theme.dp(ctx, 5));
        return tv;
    }

    private View statSpacer() {
        return new View(ctx) {{
            setLayoutParams(new LinearLayout.LayoutParams(1, Theme.dp(ctx, 4)));
        }};
    }

    private View overviewRow(String iconName, String title, String rightText, int rightColor, View.OnClickListener onClick) {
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

    private View switchRow(String title, String sub, boolean initialOn, final SwitchToggleListener listener) {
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

    private TextView fieldTitle(String s) {
        TextView tv = UiWidgets.text(ctx, s, 11.5f, host.theme().FAINT, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Theme.dp(ctx, 10);
        lp.bottomMargin = Theme.dp(ctx, 4);
        tv.setLayoutParams(lp);
        return tv;
    }

    private EditText settingsInput(String val, String hint) {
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

    private View diagLine(String k, String v) {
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
        Matcher m = Pattern.compile("(?:tasks/|task\\s*id[:\\s]+)([a-zA-Z0-9_-]{3,40})(?:\\.log)?", Pattern.CASE_INSENSITIVE).matcher(txt);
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

    private void showGitRepoActionsSheet(final String convId, final Models.GitRepoChanges rc, final GitDiffCallback cb) {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet(rc.workspaceName + " \u00b7 Git", null, false);
        if (!rc.branches.isEmpty()) {
            sheet.addView(overviewRow("code", "Switch branch", rc.branch.isEmpty() ? "HEAD" : rc.branch, th.BLUE_TEXT, v -> {
                host.haptics().tick(v);
                showGitBranchSheet(convId, rc, cb);
            }));
            sheet.addView(UiWidgets.hairline(ctx, th, 8));
        }
        sheet.addView(overviewRow("download", "Pull latest (fast-forward)", "", th.INK, v -> {
            host.haptics().confirm(v);
            closeModal();
            host.runExtendedGitAction(convId, rc.workspace, "pull", "", "", false, "", false, cb);
        }));
        if (!rc.files.isEmpty()) {
            sheet.addView(UiWidgets.hairline(ctx, th, 8));
            sheet.addView(overviewRow("archive", "Stash working changes", "", th.MUTED, v -> {
                host.haptics().confirm(v);
                closeModal();
                host.runExtendedGitAction(convId, rc.workspace, "stash", "", "", false, "", false, cb);
            }));
        }
        if (rc.stashCount > 0) {
            sheet.addView(UiWidgets.hairline(ctx, th, 8));
            sheet.addView(overviewRow("refresh", "Pop latest stash", rc.stashCount + " stashed", th.AMBER, v -> {
                host.haptics().confirm(v);
                closeModal();
                host.runExtendedGitAction(convId, rc.workspace, "stash_pop", "", "", false, "", false, cb);
            }));
        }
    }

    private void showGitBranchSheet(final String convId, final Models.GitRepoChanges rc, final GitDiffCallback cb) {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("Switch Branch", null, false);
        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, capSheetBodyPx(360)));
        sheet.addView(sv);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        for (int i = 0; i < rc.branches.size(); i++) {
            final String br = rc.branches.get(i);
            if (i > 0) list.addView(UiWidgets.hairline(ctx, th, 8));
            boolean cur = br.equals(rc.branch);
            list.addView(overviewRow("code", br, cur ? "Current" : "", cur ? th.GREEN : th.FAINT, v -> {
                host.haptics().confirm(v);
                closeModal();
                host.runExtendedGitAction(convId, rc.workspace, "checkout", "", "", false, br, false, cb);
            }));
        }
    }

    private void showFileDiffActionsSheet(final String convId, final String workspace,
                                          final Models.GitFileChange gf, final GitDiffCallback cb) {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet(gf.name, null, false);
        if (gf.path != null && !gf.path.isEmpty()) {
            sheet.addView(overviewRow("doc", "Open full file", gf.relPath, th.FAINT, v -> {
                host.haptics().tick(v);
                showFilePreviewSheet(convId, gf.path, gf.relPath);
            }));
            sheet.addView(UiWidgets.hairline(ctx, th, 8));
        }
        sheet.addView(overviewRow("copy", "Copy diff patch", "", th.FAINT, v -> {
            host.haptics().tick(v);
            UiWidgets.copyText(ctx, (gf.diff != null && !gf.diff.isEmpty()) ? gf.diff : gf.relPath);
            closeModal();
        }));
        sheet.addView(UiWidgets.hairline(ctx, th, 8));
        sheet.addView(overviewRow("quote", "Comment on file in composer", "", th.BLUE_TEXT, v -> {
            host.haptics().tick(v);
            String sn = (gf.diff != null && !gf.diff.isEmpty())
                ? (gf.diff.length() > 360 ? gf.diff.substring(0, 360) + "\u2026" : gf.diff)
                : gf.path;
            closeModal();
            host.onQuoteIntoComposer("Comment on " + gf.relPath, sn);
        }));
        sheet.addView(UiWidgets.hairline(ctx, th, 8));
        LinearLayout discRow = (LinearLayout) overviewRow("trash", "Discard local changes", "", th.RED, v -> {
            host.haptics().dismiss(v);
            showConfirmSheet("Discard Changes?",
                "Revert all local edits to " + gf.relPath + "? This cannot be undone.",
                "Discard", true, () -> {
                    host.runExtendedGitAction(convId, workspace, "discard", gf.relPath, "", false, "", true, cb);
                    Toast.makeText(ctx, "Discarded " + gf.name, Toast.LENGTH_SHORT).show();
                });
        });
        ((TextView) discRow.getChildAt(1)).setTextColor(th.RED);
        ((ImageView) discRow.getChildAt(0)).setImageDrawable(new AgIcons("trash", th.RED).size(Theme.dp(ctx, 16)));
        sheet.addView(discRow);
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
