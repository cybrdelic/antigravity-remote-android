package com.cybrdelic.antigravity;

import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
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

/**
 * Antigravity drawers and modal sheets:
 * - Left Slide-Over Sidebar Drawer (New Chat, Search, Usage, Projects + Conversations, Settings)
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
    }

    interface ArtifactCallback { void onLoaded(String content, String error); }
    interface FilePreviewCallback { void onLoaded(Models.FilePreview preview, String error); }
    interface FilesListingCallback { void onLoaded(ApiClient.FilesListing listing, String error); }
    interface GitDiffCallback { void onLoaded(List<Models.GitRepoChanges> repos, String error); }
    interface UsageCallback { void onLoaded(Models.UsageSummary usage, String error); }

    private static final ExecutorService SHEET_THUMB_EXEC = Executors.newFixedThreadPool(3);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private final Context ctx;
    private final Host host;
    private final FrameLayout sidebarOverlay;
    private final FrameLayout sidebarFrame;
    private final LiquidGlassLensView sidebarLens;
    private final LinearLayout sidebarPanel;
    private final FrameLayout modalOverlay;
    private FrameLayout currentSheetFrame;
    private LiquidGlassLensView currentSheetLens;
    private LinearLayout currentSheetCard;
    private LinearLayout currentSheetHdr;
    private int sidebarGen = 0;
    private boolean sidebarClosing = false;
    private int modalGen = 0;
    private boolean modalClosing = false;
    private final Set<String> collapsedSidebarProjects = new LinkedHashSet<>();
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

        sidebarOverlay = new FrameLayout(ctx);
        sidebarOverlay.setVisibility(View.GONE);
        sidebarOverlay.setClickable(true);
        sidebarOverlay.setElevation(Theme.dp(ctx, 28));
        sidebarOverlay.setOnClickListener(v -> closeSidebar());

        sidebarFrame = new FrameLayout(ctx);
        sidebarFrame.setClickable(true);
        sidebarFrame.setElevation(Theme.dp(ctx, 20));

        sidebarLens = new LiquidGlassLensView(ctx);
        sidebarFrame.addView(sidebarLens, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        sidebarPanel = new LinearLayout(ctx);
        sidebarPanel.setOrientation(LinearLayout.VERTICAL);
        sidebarPanel.setBackgroundColor(Color.TRANSPARENT);
        sidebarFrame.addView(sidebarPanel, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        sidebarOverlay.addView(sidebarFrame, new FrameLayout.LayoutParams(
            Theme.dp(ctx, 296), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT));
        rootFrame.addView(sidebarOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        modalOverlay = new FrameLayout(ctx);
        modalOverlay.setVisibility(View.GONE);
        modalOverlay.setClickable(true);
        modalOverlay.setElevation(Theme.dp(ctx, 40));
        modalOverlay.setOnClickListener(v -> closeModal());
        rootFrame.addView(modalOverlay, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    boolean isAnyOpen() {
        return (sidebarOverlay.getVisibility() == View.VISIBLE && !sidebarClosing)
            || (modalOverlay.getVisibility() == View.VISIBLE && !modalClosing);
    }

    boolean closeTopmost() {
        if (modalOverlay.getVisibility() == View.VISIBLE && !modalClosing) {
            closeModal();
            return true;
        }
        if (sidebarOverlay.getVisibility() == View.VISIBLE && !sidebarClosing) {
            closeSidebar();
            return true;
        }
        return false;
    }

    void closeSidebar() {
        if (sidebarOverlay.getVisibility() != View.VISIBLE || sidebarClosing) return;
        sidebarClosing = true;
        final int gen = ++sidebarGen;
        animateBackdropBlur(0f);
        Spring.springTranslate(sidebarFrame, -Theme.dp(ctx, 296), 0f, 820f, 38f);
        Spring.springAlpha(sidebarOverlay, 0f, 760f, 36f, () -> {
            if (sidebarGen == gen && sidebarClosing) {
                sidebarClosing = false;
                sidebarOverlay.setVisibility(View.GONE);
                sidebarOverlay.setAlpha(1f);
            }
        });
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
                Models.MediaItem mi = new Models.MediaItem();
                mi.name = title != null && !title.isEmpty() ? title : "Image";
                mi.urlPath = urlOrPath != null ? urlOrPath : "";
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

    // --------------------------------------------------- LEFT SIDEBAR DRAWER ----

    private boolean isModalAlive() {
        return modalOverlay.getVisibility() == View.VISIBLE && !modalClosing;
    }

    void openSidebar(final String activeConvId) {
        final Theme th = host.theme();
        host.hideKeyboard(sidebarOverlay);
        sidebarClosing = false;
        sidebarGen++;
        Spring.cancelAll(sidebarOverlay);
        Spring.cancelAll(sidebarFrame);
        sidebarOverlay.setBackgroundColor(!th.lightMode ? 0x6E000000 : 0x3D000000);
        sidebarPanel.removeAllViews();
        sidebarPanel.setBackgroundColor(Color.TRANSPARENT);
        sidebarLens.setSources(host.getGiBackdropView(), host.getBlurStageView());
        sidebarLens.setOptics(0, 24, 24, 0,
            "subtle".equals(host.getGlassMode()) ? Theme.dp(ctx, 22) : Theme.dp(ctx, 36),
            11f, 2.0f,
            Theme.withAlpha(th.GLASS_SHEET, th.lightMode ? 236 : 228), th.BLUE, th.lightMode);
        sidebarPanel.setPadding(0, host.getInsetTop() + Theme.dp(ctx, 8), 0, host.getInsetBottom() + Theme.dp(ctx, 8));

        sidebarPanel.addView(sidebarActionRow("plus", "New Conversation", th.INK, v -> {
            host.haptics().tick(v);
            closeSidebar();
            host.onNewConversation();
        }));
        sidebarPanel.addView(sidebarActionRow("search", "Search Conversations", th.MUTED, v -> {
            host.haptics().tick(v);
            closeSidebar();
            host.onOpenSearch();
        }));
        sidebarPanel.addView(sidebarActionRow("gauge", "Usage & Context", th.MUTED, v -> {
            host.haptics().tick(v);
            closeSidebar();
            host.onOpenUsageSheet();
        }));
        sidebarPanel.addView(sidebarActionRow("palette", "Themes & Colors", th.BLUE_TEXT, v -> {
            host.haptics().tick(v);
            closeSidebar();
            host.onOpenThemeSheet();
        }));

        View div1 = UiWidgets.hairline(ctx, th, 14);
        LinearLayout.LayoutParams dLp = (LinearLayout.LayoutParams) div1.getLayoutParams();
        dLp.topMargin = Theme.dp(ctx, 6);
        dLp.bottomMargin = Theme.dp(ctx, 10);
        sidebarPanel.addView(div1);

        TextView hdr = UiWidgets.text(ctx, "Projects", 11.5f, th.FAINT, true);
        hdr.setPadding(Theme.dp(ctx, 16), Theme.dp(ctx, 2), Theme.dp(ctx, 16), Theme.dp(ctx, 6));
        sidebarPanel.addView(hdr);

        ScrollView sv = new ScrollView(ctx);
        sv.setOverScrollMode(View.OVER_SCROLL_ALWAYS);
        sidebarPanel.addView(sv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final LinearLayout listCol = new LinearLayout(ctx);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(Theme.dp(ctx, 8), 0, Theme.dp(ctx, 8), Theme.dp(ctx, 12));
        sv.addView(listCol);

        final Map<String, List<Models.ConversationItem>> grouped = new LinkedHashMap<>();
        for (Models.ConversationItem c : host.getConversations()) {
            if (c.archived) continue;
            String p = (c.projectId == null || c.projectId.isEmpty()) ? "outside-of-project" : c.projectId;
            List<Models.ConversationItem> bucket = grouped.get(p);
            if (bucket == null) {
                bucket = new ArrayList<>();
                grouped.put(p, bucket);
            }
            bucket.add(c);
        }

        final Runnable[] renderSidebarList = new Runnable[1];
        renderSidebarList[0] = () -> {
            FlipAnimator.Snapshot snap = FlipAnimator.capture(listCol);
            listCol.removeAllViews();
            float dens = ctx.getResources().getDisplayMetrics().density;
            for (Map.Entry<String, List<Models.ConversationItem>> e : grouped.entrySet()) {
                final String projKey = e.getKey();
                final boolean collapsed = collapsedSidebarProjects.contains(projKey);
                LinearLayout projRow = new LinearLayout(ctx);
                projRow.setOrientation(LinearLayout.HORIZONTAL);
                projRow.setGravity(Gravity.CENTER_VERTICAL);
                projRow.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 8), Theme.dp(ctx, 10), Theme.dp(ctx, 4));
                projRow.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 7)));
                projRow.setClickable(true);
                Spring.attachPressSpring(projRow, 0.985f);
                FlipAnimator.tag(projRow, "sb_proj:" + projKey);
                projRow.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    if (collapsedSidebarProjects.contains(projKey)) collapsedSidebarProjects.remove(projKey);
                    else collapsedSidebarProjects.add(projKey);
                    renderSidebarList[0].run();
                });

                ImageView fi = new ImageView(ctx);
                fi.setImageDrawable(new AgIcons("folder", th.FAINT).size(Theme.dp(ctx, 14)));
                projRow.addView(fi, new LinearLayout.LayoutParams(Theme.dp(ctx, 14), Theme.dp(ctx, 14)));

                TextView pTv = UiWidgets.text(ctx, projKey, 12.5f, th.MUTED, true);
                pTv.setSingleLine(true);
                pTv.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                pLp.leftMargin = Theme.dp(ctx, 8);
                projRow.addView(pTv, pLp);

                ImageView ch = new ImageView(ctx);
                ch.setImageDrawable(new AgIcons("chevron_right", th.FAINT).size(Theme.dp(ctx, 12)));
                ch.setRotation(collapsed ? 0f : 90f);
                projRow.addView(ch, new LinearLayout.LayoutParams(Theme.dp(ctx, 12), Theme.dp(ctx, 12)));
                listCol.addView(projRow);

                if (!collapsed) {
                    for (final Models.ConversationItem c : e.getValue()) {
                        boolean active = c.id.equals(activeConvId);
                        LinearLayout row = new LinearLayout(ctx);
                        row.setOrientation(LinearLayout.HORIZONTAL);
                        row.setGravity(Gravity.CENTER_VERTICAL);
                        row.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 8), Theme.dp(ctx, 10), Theme.dp(ctx, 8));
                        row.setBackground(Theme.hoverBg(active ? th.SURFACE_HOVER : Color.TRANSPARENT,
                            th.SURFACE_HOVER, Theme.dp(ctx, 8)));
                        row.setClickable(true);
                        Spring.attachPressSpring(row, 0.98f);
                        FlipAnimator.tag(row, "sb_conv:" + c.id);
                        row.setOnClickListener(v -> {
                            host.haptics().tick(v);
                            closeSidebar();
                            host.onSelectConversation(c);
                        });

                        if (c.isRunning() || c.isStopped() || c.isWaiting()) {
                            int dotC = c.isRunning() ? th.GREEN : (c.isStopped() ? th.STOPPED : th.BLUE_TEXT);
                            View dot = new View(ctx);
                            dot.setBackground(Theme.circle(dotC, Color.TRANSPARENT, 0));
                            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(Theme.dp(ctx, 6), Theme.dp(ctx, 6));
                            dlp.rightMargin = Theme.dp(ctx, 7);
                            row.addView(dot, dlp);
                        }

                        TextView tTv = UiWidgets.text(ctx, c.displayTitle(), 13f, active ? th.INK : th.MUTED, active);
                        tTv.setSingleLine(true);
                        tTv.setEllipsize(TextUtils.TruncateAt.END);
                        row.addView(tTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                        String rel = Models.formatIsoRelativeShort(c.updateTime);
                        if (!rel.isEmpty()) {
                            TextView rTv = UiWidgets.text(ctx, rel, 11f, th.FAINT, false);
                            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                            rLp.leftMargin = Theme.dp(ctx, 6);
                            row.addView(rTv, rLp);
                        }
                        listCol.addView(row);
                    }
                }
            }
            if (!snap.isEmpty()) {
                FlipAnimator.play(listCol, snap, FlipAnimator.listConfig(8f, dens));
            }
        };
        renderSidebarList[0].run();

        sidebarPanel.addView(UiWidgets.hairline(ctx, th, 14));
        sidebarPanel.addView(sidebarActionRow("settings", "Settings", th.MUTED, v -> {
            host.haptics().tick(v);
            closeSidebar();
            host.onOpenSettings();
        }));

        sidebarOverlay.setVisibility(View.VISIBLE);
        sidebarOverlay.setAlpha(0f);
        Spring.springAlpha(sidebarOverlay, 1f, 680f, 34f, null);
        sidebarFrame.setTranslationX(-Theme.dp(ctx, 296));
        Spring.springTranslate(sidebarFrame, 0f, 0f, 780f, 38f);
        sidebarLens.post(() -> sidebarLens.requestRefresh());
        animateBackdropBlur(0.85f);
        GestureHelper.attachSidebarDragClose(sidebarFrame, sidebarOverlay, Theme.dp(ctx, 296), host.haptics(),
            new GestureHelper.SidebarDragListener() {
                @Override public void onDragProgress(float openFraction) {
                    sidebarOverlay.setAlpha(0.35f + 0.65f * openFraction);
                    setBackdropBlurImmediate(0.85f * openFraction);
                    sidebarLens.requestRefresh();
                }
                @Override public void onClose() {
                    closeSidebar();
                }
            });
        FlipAnimator.staggerIn(listCol, 10, -Theme.dp(ctx, 10), 0f, 0.98f);
    }

    private View sidebarActionRow(String iconName, String label, int color, View.OnClickListener onClick) {
        Theme th = host.theme();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Theme.dp(ctx, 16), Theme.dp(ctx, 11), Theme.dp(ctx, 16), Theme.dp(ctx, 11));
        row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
        row.setClickable(true);
        Spring.attachPressSpring(row, 0.98f);
        row.setOnClickListener(onClick);
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, color).size(Theme.dp(ctx, 17)));
        row.addView(iv, new LinearLayout.LayoutParams(Theme.dp(ctx, 17), Theme.dp(ctx, 17)));
        TextView tv = UiWidgets.text(ctx, label, 13.5f, color, true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = Theme.dp(ctx, 11);
        row.addView(tv, tLp);
        return row;
    }

    // --------------------------------------------------------- MODAL SHELL ----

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

        final LinearLayout globalHolder = new LinearLayout(ctx);
        globalHolder.setOrientation(LinearLayout.VERTICAL);
        body.addView(globalHolder);

        if (initialUsage != null) {
            populateUsageSummary(globalHolder, initialUsage, currentChat);
        } else {
            TextView loading = UiWidgets.text(ctx, "Measuring 5h / 7d local session telemetry\u2026",
                12.5f, th.FAINT, false);
            loading.setPadding(0, Theme.dp(ctx, 14), 0, Theme.dp(ctx, 8));
            globalHolder.addView(loading);
            host.loadUsageSummary((usage, error) -> {
                if (!isModalAlive()) return;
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

    private void populateUsageSummary(final LinearLayout target, final Models.UsageSummary usage,
                                      final Models.TranscriptPayload currentChat) {
        final Theme th = host.theme();
        TextView hdr0 = sectionHeader("5-Hour & 7-Day Session Usage");
        FlipAnimator.tag(hdr0, "usg:hdr");
        target.addView(hdr0);

        TextView disc = UiWidgets.text(ctx,
            "Measured from local Antigravity transcript logs + CLI runs across "
                + usage.conversationCount + " chats (" + usage.runningCount + " active).",
            11.5f, th.FAINT, false);
        disc.setPadding(0, 0, 0, Theme.dp(ctx, 6));
        FlipAnimator.tag(disc, "usg:disc");
        target.addView(disc);

        if (usage.quotaNote != null && !usage.quotaNote.isEmpty()) {
            TextView qNote = UiWidgets.text(ctx, usage.quotaNote, 11f, th.MUTED, false);
            qNote.setPadding(0, 0, 0, Theme.dp(ctx, 8));
            FlipAnimator.tag(qNote, "usg:qnote");
            target.addView(qNote);
        }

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
                String statusRight = isRun ? "LIVE" : (isDm ? "DAEMON" : bt.status);
                body.addView(overviewRow("terminal", title, statusRight, c, v -> {
                    host.haptics().tick(v);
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
                String ic = "walkthrough".equals(am.kind) ? "book" : ("image".equals(am.kind) ? "image" : "doc");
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

    void openArtifactSmart(String convId, Models.ArtifactMeta am) {
        if ("image".equals(am.kind)) {
            Models.MediaItem mi = new Models.MediaItem();
            mi.name = !am.name.isEmpty() ? am.name : am.fileName;
            mi.path = am.path;
            mi.mimeType = am.mimeType;
            mi.sizeBytes = am.sizeBytes;
            mi.urlPath = !am.urlPath.isEmpty() ? am.urlPath : MarkdownRenderer.resolveImageUrl(convId, am.path);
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

    void showFilesBrowserSheet(final String convId) {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("Files & Artifacts", null);

        final EditText filterEt = settingsInput("", "Filter files by name or path\u2026");
        sheet.addView(filterEt);

        final TextView wsTv = UiWidgets.text(ctx, "Loading workspaces\u2026", 11.5f, th.FAINT, false);
        wsTv.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
        sheet.addView(wsTv);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 430)));
        sheet.addView(sv);

        final LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);

        final Runnable reload = () -> {
            String q = filterEt.getText().toString().trim();
            host.loadFilesListing(convId, q, (listing, error) -> {
                if (!isModalAlive()) return;
                float dens = ctx.getResources().getDisplayMetrics().density;
                FlipAnimator.Snapshot snap = FlipAnimator.capture(list);
                list.removeAllViews();
                if (error != null || listing == null) {
                    wsTv.setText("Error loading files");
                    list.addView(UiWidgets.text(ctx, error != null ? error : "Unknown error", 12.5f, th.RED, false));
                    FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
                    return;
                }
                wsTv.setText(listing.workspaces.isEmpty()
                    ? (listing.files.size() + " files")
                    : (listing.files.size() + " files \u00b7 " + TextUtils.join(", ", listing.workspaces)));
                if (listing.files.isEmpty()) {
                    list.addView(UiWidgets.text(ctx, "No matching files found.", 13f, th.FAINT, false));
                    FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
                    return;
                }
                for (final Models.FileEntry fe : listing.files) {
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 9), Theme.dp(ctx, 4), Theme.dp(ctx, 9));
                    row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
                    row.setClickable(true);
                    Spring.attachPressSpring(row, 0.985f);
                    FlipAnimator.tag(row, "file:" + fe.path);

                    row.addView(UiWidgets.fileExtensionBadge(ctx, fe.name, th));

                    LinearLayout col = new LinearLayout(ctx);
                    col.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    cLp.leftMargin = Theme.dp(ctx, 10);
                    col.setLayoutParams(cLp);
                    TextView nTv = UiWidgets.text(ctx, fe.name, 13.5f, th.INK, true);
                    nTv.setSingleLine(true);
                    nTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    col.addView(nTv);
                    TextView pTv = UiWidgets.text(ctx, fe.root + " \u00b7 " + fe.relPath, 11f, th.FAINT, false);
                    pTv.setSingleLine(true);
                    pTv.setEllipsize(TextUtils.TruncateAt.START);
                    col.addView(pTv);
                    row.addView(col);

                    TextView szTv = UiWidgets.text(ctx, Models.formatBytesCompact(fe.sizeBytes), 11f, th.MUTED, false);
                    szTv.setPadding(Theme.dp(ctx, 6), 0, Theme.dp(ctx, 4), 0);
                    row.addView(szTv);

                    row.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        showFilePreviewSheet(convId, fe.path, fe.relPath);
                    });
                    list.addView(row);
                }
                FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
            });
        };

        filterEt.addTextChangedListener(new TextWatcher() {
            private final Runnable deb = reload;
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                MAIN_HANDLER.removeCallbacks(deb);
                MAIN_HANDLER.postDelayed(deb, 220);
            }
        });
        reload.run();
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
                return;
            }
            if (fp.isImage) {
                Models.MediaItem mi = new Models.MediaItem();
                mi.name = fp.name;
                mi.path = fp.path;
                mi.mimeType = fp.mimeType;
                mi.sizeBytes = fp.sizeBytes;
                mi.urlPath = fp.urlPath;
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

            ScrollView sv = new ScrollView(ctx);
            sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 450)));
            newSheet.addView(sv);

            if (fp.isBinary) {
                TextView bin = UiWidgets.text(ctx, "Binary file (" + fp.mimeType + ") cannot be displayed as text.",
                    13f, th.MUTED, false);
                sv.addView(bin);
                return;
            }

            LinearLayout body = new LinearLayout(ctx);
            body.setOrientation(LinearLayout.VERTICAL);
            sv.addView(body);

            boolean isMd = fp.name.toLowerCase(Locale.US).endsWith(".md")
                || fp.name.toLowerCase(Locale.US).endsWith(".txt");
            float dens = ctx.getResources().getDisplayMetrics().density;
            if (isMd) {
                MarkdownRenderer.renderInto(ctx, body, convId, host.api(), fp.content, th, dens, host.haptics(),
                    makeRichCallbacks(convId));
            } else {
                addNumberedCodeView(body, fp.content);
            }
        });
    }

    private void addNumberedCodeView(LinearLayout target, String code) {
        Theme th = host.theme();
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
        hsv.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10));

        String[] lines = (code != null ? code : "").replace("\r\n", "\n").split("\n", -1);
        StringBuilder sb = new StringBuilder();
        int maxLines = Math.min(lines.length, 1500);
        for (int i = 0; i < maxLines; i++) {
            sb.append(String.format(Locale.US, "%4d  %s", i + 1, lines[i]));
            if (i + 1 < maxLines) sb.append('\n');
        }
        if (lines.length > maxLines) {
            sb.append("\n\u2026 (" + (lines.length - maxLines) + " more lines)");
        }
        TextView tv = new TextView(ctx);
        tv.setText(sb.toString());
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTextColor(th.INK);
        tv.setTextIsSelectable(true);
        hsv.addView(tv);
        target.addView(hsv);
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

            LinearLayout cell = new LinearLayout(ctx);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
            cell.setClipToOutline(true);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i % cols < cols - 1) cLp.rightMargin = Theme.dp(ctx, 8);
            cell.setLayoutParams(cLp);

            final ImageView iv = new ImageView(ctx);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageDrawable(new AgIcons("image", th.FAINT).size(Theme.dp(ctx, 24)));
            cell.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 96)));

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

            final String url = !mi.urlPath.isEmpty() ? mi.urlPath : MarkdownRenderer.resolveImageUrl(convId, mi.path);
            if (!url.isEmpty()) {
                iv.setTag(url);
                SHEET_THUMB_EXEC.execute(() -> {
                    try {
                        Bitmap bmp = host.api().fetchBitmap(url, 380);
                        MAIN_HANDLER.post(() -> {
                            if (url.equals(iv.getTag())) {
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

        if (!sa.id.isEmpty()) {
            TextView openBtn = UiWidgets.boldText(ctx, "Open Full Subagent Transcript", 13.5f, th.ON_BLUE);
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
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 440)));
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

        final Runnable renderGit = () -> {
            tabGit.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            tabGit.setTextColor(th.INK);
            tabAgent.setBackground(null);
            tabAgent.setTextColor(th.FAINT);
            Spring.pop(tabGit, 0.96f);
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot loadSnap = FlipAnimator.capture(body);
            body.removeAllViews();
            body.addView(UiWidgets.text(ctx, "Running git diff\u2026", 12.5f, th.FAINT, false));
            FlipAnimator.play(body, loadSnap, FlipAnimator.listConfig(8f, dens));

            host.loadGitDiff(convId, (repos, error) -> {
                if (!isModalAlive()) return;
                FlipAnimator.Snapshot snap = FlipAnimator.capture(body);
                body.removeAllViews();
                if (error != null || repos == null) {
                    body.addView(UiWidgets.text(ctx, "Failed to read git diff: " + (error != null ? error : "unknown"),
                        12.5f, th.RED, false));
                    FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
                    return;
                }
                if (repos.isEmpty()) {
                    body.addView(UiWidgets.text(ctx, "No git repositories linked to this conversation.", 13f, th.FAINT, false));
                    FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
                    return;
                }
                for (Models.GitRepoChanges rc : repos) {
                    String hdr = rc.workspaceName + (rc.branch.isEmpty() ? "" : (" \u00b7 " + rc.branch));
                    body.addView(sectionHeader(hdr));
                    if (rc.files.isEmpty()) {
                        body.addView(UiWidgets.text(ctx, "Working tree clean.", 12.5f, th.FAINT, false));
                    } else {
                        for (Models.GitFileChange gf : rc.files) {
                            addDiffItemBlock(body, convId, "[" + gf.status + "] " + gf.relPath,
                                gf.path, gf.added, gf.removed, gf.diff);
                        }
                    }
                }
                FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
            });
        };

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

    // ------------------------------------------------ MODEL & TARGET PICKER ----

    void showModelPicker(final boolean inActiveChat) {
        final Theme th = host.theme();
        LinearLayout sheet = openBottomSheet("Model & Send Target", null);

        if (inActiveChat) {
            TextView ctHdr = UiWidgets.text(ctx, "Send Message Target", 12f, th.MUTED, true);
            ctHdr.setPadding(0, 0, 0, Theme.dp(ctx, 6));
            sheet.addView(ctHdr);

            LinearLayout seg = new LinearLayout(ctx);
            seg.setOrientation(LinearLayout.HORIZONTAL);
            seg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
            seg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.bottomMargin = Theme.dp(ctx, 10);
            sheet.addView(seg, sLp);

            final String[][] targets = {
                {"reply", "Reply here"},
                {"new", "New chat"},
                {"followup", "Follow-up"}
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

        final String[][] models = {
            {"orchestrator", "Orchestrator", "Planner + fast executor handoff"},
            {"gemini-4-neon-high", "Gemini 4 Neon High", "Deep reasoning and complex architecture"},
            {"gemini-4-neon-medium", "Gemini 4 Neon Medium", "Balanced frontier reasoning"},
            {"gemini-4-carbon-high", "Gemini 4 Carbon High", "High-precision synthesis and audits"},
            {"gemini-4-hydrogen-high", "Gemini 4 Hydrogen High", "Fast everyday coding and iterations"},
            {"flash", "Flash", "Low-latency execution"},
            {"flash_lite", "Flash Lite", "Ultra-fast lightweight tasks"}
        };
        String cur = host.getModelId();

        LinearLayout modelsBox = new LinearLayout(ctx);
        modelsBox.setOrientation(LinearLayout.VERTICAL);
        sheet.addView(modelsBox);

        for (final String[] m : models) {
            boolean sel = m[0].equals(cur);
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 10), Theme.dp(ctx, 12), Theme.dp(ctx, 10));
            row.setBackground(Theme.hoverBg(sel ? th.SURFACE_HOVER : Color.TRANSPARENT,
                th.SURFACE_HOVER, Theme.dp(ctx, 10)));
            row.setClickable(true);
            Spring.attachPressSpring(row, 0.98f);
            row.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.onSetModel(m[0], m[1]);
                closeModal();
            });

            LinearLayout col = new LinearLayout(ctx);
            col.setOrientation(LinearLayout.VERTICAL);
            col.addView(UiWidgets.text(ctx, m[1], 14f, th.INK, true));
            col.addView(UiWidgets.text(ctx, m[2], 12f, th.FAINT, false));
            row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (sel) {
                ImageView ck = new ImageView(ctx);
                ck.setImageDrawable(new AgIcons("check", th.BLUE_TEXT).size(Theme.dp(ctx, 16)));
                row.addView(ck, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));
            }
            modelsBox.addView(row);
        }
        FlipAnimator.staggerIn(modelsBox, 14, 0f, Theme.dp(ctx, 8), 0.97f);

        sheet.addView(UiWidgets.hairline(ctx, th, 4));
        sheet.addView(overviewRow("gauge", "View Usage & Context", "5h / 7d meters", th.BLUE_TEXT, v -> {
            host.haptics().tick(v);
            closeModal();
            host.onOpenUsageSheet();
        }));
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
        LinearLayout sheet = openBottomSheet("Conversation", null);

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
}
