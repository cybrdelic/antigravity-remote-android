package com.cybrdelic.antigravity;

import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.animation.LinearInterpolator;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Antigravity UI building blocks: frameless icon buttons, inline activity disclosure trees,
 * media thumbnails, status badges, context bars, checklists, interactive ask_question cards,
 * artifact cards, and diff summaries.
 */
final class UiWidgets {
    interface ToolClickListener {
        void onToolClick(Models.ToolCallItem tool);
    }

    interface StepActionListener {
        void onMediaClick(List<Models.MediaItem> gallery, int index);
        void onSubagentClick(String subagentConvId, String title);
    }

    interface ArtifactClickListener {
        void onOpenArtifact(Models.ArtifactMeta artifact);
        void onProceedPlan(Models.ArtifactMeta artifact);
        default void onRequestChangesPlan(Models.ArtifactMeta artifact) {}
    }

    interface ActionCallback {
        void onComplete(boolean success, String message);
    }

    interface QuestionSubmitListener {
        void onSubmitAnswer(String formattedAnswer, Map<String, List<String>> answers, ActionCallback callback);
    }

    interface PermissionActionListener {
        void onResolvePermission(String requestId, String optionId, boolean cancelled,
                                 Map<String, List<String>> answers, ActionCallback callback);
    }

    interface QuoteClickListener {
        void onQuote(String label, String text);
    }

    private static final ExecutorService THUMB_EXEC = Executors.newFixedThreadPool(3);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private UiWidgets() {}

    static TextView text(Context ctx, String s, float sp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        if (bold) tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return tv;
    }

    static TextView boldText(Context ctx, String s, float sp, int color) {
        TextView tv = new TextView(ctx);
        tv.setText(s);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        tv.setTextColor(color);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    static FrameLayout framelessIconBtn(Context ctx, Theme theme, String iconName, int tint,
                                        int sizeDp, int boxDp, View.OnClickListener onClick) {
        FrameLayout f = new FrameLayout(ctx);
        f.setClickable(true);
        f.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, Theme.dp(ctx, 10)));
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, tint).size(Theme.dp(ctx, sizeDp)));
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        f.addView(iv, new FrameLayout.LayoutParams(Theme.dp(ctx, sizeDp), Theme.dp(ctx, sizeDp), Gravity.CENTER));
        f.setOnClickListener(onClick);
        Spring.attachPressSpring(f, 0.90f);
        f.setLayoutParams(new LinearLayout.LayoutParams(Theme.dp(ctx, boxDp), Theme.dp(ctx, boxDp)));
        return f;
    }

    static View hairline(Context ctx, Theme theme, int insetHorizontalDp) {
        View v = new View(ctx);
        v.setBackgroundColor(theme.BORDER_SUBTLE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Theme.dp(ctx, 0.8f)));
        if (insetHorizontalDp > 0) {
            int px = Theme.dp(ctx, insetHorizontalDp);
            lp.leftMargin = px;
            lp.rightMargin = px;
        }
        v.setLayoutParams(lp);
        return v;
    }

    static View fileExtensionBadge(Context ctx, String fileName, Theme theme) {
        String tag = MarkdownRenderer.detectFileBadge(fileName);
        if (tag == null) tag = "\u25A1";
        TextView tv = boldText(ctx, tag, 9.5f, MarkdownRenderer.badgeColorFor(tag, theme));
        tv.setGravity(Gravity.CENTER);
        tv.setMinWidth(Theme.dp(ctx, 18));
        return tv;
    }

    static SpannableStringBuilder highlightQuery(String fullText, String query, Theme theme) {
        SpannableStringBuilder ssb = new SpannableStringBuilder(fullText != null ? fullText : "");
        if (query == null || query.trim().isEmpty() || fullText == null) return ssb;
        String low = fullText.toLowerCase(Locale.US);
        String q = query.trim().toLowerCase(Locale.US);
        int idx = 0;
        while ((idx = low.indexOf(q, idx)) >= 0) {
            ssb.setSpan(new ForegroundColorSpan(theme.BLUE_TEXT), idx, idx + q.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ssb.setSpan(new StyleSpan(Typeface.BOLD), idx, idx + q.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            idx += q.length();
        }
        return ssb;
    }

    static View buildStatusBadge(Context ctx, Theme theme, String derivedState, String statusLabel) {
        String ds = derivedState != null ? derivedState : "idle";
        String lbl = (statusLabel != null && !statusLabel.isEmpty()) ? statusLabel : "Idle";
        int dotColor = theme.FAINT;
        int fg = theme.MUTED;
        int bg = theme.SURFACE;
        int border = theme.BORDER_SUBTLE;
        if ("running".equals(ds)) {
            dotColor = theme.GREEN;
            fg = theme.GREEN;
            bg = theme.GREEN_BG;
            border = Color.TRANSPARENT;
        } else if ("stopping".equals(ds)) {
            dotColor = theme.AMBER;
            fg = theme.AMBER;
            bg = theme.AMBER_BG;
            border = Color.TRANSPARENT;
        } else if ("stopped".equals(ds)) {
            dotColor = theme.STOPPED;
            fg = theme.STOPPED;
            bg = theme.STOPPED_BG;
            border = Color.TRANSPARENT;
        } else if ("waiting_input".equals(ds)) {
            dotColor = theme.BLUE_TEXT;
            fg = theme.BLUE_TEXT;
            bg = theme.BLUE_SUBTLE;
            border = Color.TRANSPARENT;
        } else if ("completed".equals(ds)) {
            dotColor = theme.FAINT;
            fg = theme.MUTED;
            bg = Color.TRANSPARENT;
            border = theme.BORDER;
        }

        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 2), Theme.dp(ctx, 7), Theme.dp(ctx, 2));
        pill.setBackground(Theme.rect(bg, border, border == Color.TRANSPARENT ? 0 : Math.max(1, Theme.dp(ctx, 0.8f)), Theme.dp(ctx, 6)));

        if ("stopped".equals(ds)) {
            ImageView si = new ImageView(ctx);
            si.setImageDrawable(new AgIcons("stop_circle", dotColor).size(Theme.dp(ctx, 10)));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 10), Theme.dp(ctx, 10));
            sLp.rightMargin = Theme.dp(ctx, 4);
            pill.addView(si, sLp);
        } else {
            View dot = new View(ctx);
            dot.setBackground(Theme.circle(dotColor, Color.TRANSPARENT, 0));
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 5), Theme.dp(ctx, 5));
            dLp.rightMargin = Theme.dp(ctx, 5);
            pill.addView(dot, dLp);
        }

        TextView tv = text(ctx, lbl, 10.5f, fg, true);
        tv.setSingleLine(true);
        pill.addView(tv);
        return pill;
    }

    static View buildContextMeterBar(Context ctx, Theme theme, double pct) {
        double clamped = Math.max(0.0, Math.min(100.0, pct));
        FrameLayout track = new FrameLayout(ctx);
        track.setBackground(Theme.rect(Theme.withAlpha(theme.INK, 18), Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
        int fillColor = clamped >= 90.0 ? theme.RED : (clamped >= 75.0 ? theme.AMBER : theme.BLUE);
        View fill = new View(ctx);
        fill.setBackground(Theme.rect(fillColor, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
        track.post(() -> {
            int w = track.getWidth();
            if (w > 0) {
                int fw = Math.max(clamped > 0.5 ? Theme.dp(ctx, 3) : 0, (int) Math.round(w * (clamped / 100.0)));
                Spring.springWidth(fill, fw, 520f, 34f);
            }
        });
        track.addView(fill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        return track;
    }

    /** Flush edge-to-edge liquid-glass progress hairline & live working beam for the chat top bar. */
    static final class HeaderProgressLine extends View {
        private final Theme theme;
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint shimmerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private double targetPct = 0.0;
        private double currentPct = 0.0;
        private boolean working = false;
        private float shimmerPhase = 0f;
        private ValueAnimator shimmerAnim;
        private ValueAnimator pctAnim;

        HeaderProgressLine(Context ctx, Theme theme) {
            super(ctx);
            this.theme = theme;
        }

        void setState(double pct, boolean isWorking) {
            double clamped = Math.max(0.0, Math.min(100.0, pct));
            boolean pctChanged = Math.abs(clamped - targetPct) > 0.1;
            targetPct = clamped;
            if (pctChanged) {
                if (pctAnim != null) pctAnim.cancel();
                final double start = currentPct;
                pctAnim = ValueAnimator.ofFloat(0f, 1f);
                pctAnim.setDuration(320L);
                pctAnim.addUpdateListener(a -> {
                    float f = (Float) a.getAnimatedValue();
                    currentPct = start + (targetPct - start) * f;
                    invalidate();
                });
                pctAnim.start();
            }
            if (working != isWorking) {
                working = isWorking;
                if (working) startShimmer();
                else stopShimmer();
                invalidate();
            } else if (working && (shimmerAnim == null || !shimmerAnim.isRunning()) && isAttachedToWindow()) {
                startShimmer();
            }
        }

        private void startShimmer() {
            if (shimmerAnim != null) shimmerAnim.cancel();
            shimmerAnim = ValueAnimator.ofFloat(0f, 1f);
            shimmerAnim.setDuration(1350L);
            shimmerAnim.setRepeatCount(ValueAnimator.INFINITE);
            shimmerAnim.setInterpolator(new LinearInterpolator());
            shimmerAnim.addUpdateListener(a -> {
                shimmerPhase = (Float) a.getAnimatedValue();
                invalidate();
            });
            shimmerAnim.start();
        }

        private void stopShimmer() {
            if (shimmerAnim != null) {
                shimmerAnim.cancel();
                shimmerAnim = null;
            }
        }

        @Override
        protected void onAttachedToWindow() {
            super.onAttachedToWindow();
            if (working) startShimmer();
        }

        @Override
        protected void onDetachedFromWindow() {
            stopShimmer();
            if (pctAnim != null) {
                pctAnim.cancel();
                pctAnim = null;
            }
            super.onDetachedFromWindow();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;

            trackPaint.setColor(Theme.withAlpha(theme.INK, theme.lightMode ? 16 : 18));
            canvas.drawRect(0f, 0f, w, h, trackPaint);

            if (currentPct > 0.4) {
                int baseCol = currentPct >= 90.0 ? theme.RED : (currentPct >= 75.0 ? theme.AMBER : theme.BLUE);
                float fillW = Math.max(h * 2f, (float) (w * (currentPct / 100.0)));
                int c0 = Theme.withAlpha(baseCol, theme.lightMode ? 48 : 42);
                int c1 = Theme.withAlpha(baseCol, theme.lightMode ? 190 : 182);
                int c2 = Theme.withAlpha(baseCol, 0);
                float featherStop = fillW > 18f ? Math.max(0.75f, (fillW - 14f) / fillW) : 0.85f;
                fillPaint.setShader(new LinearGradient(0f, 0f, fillW, 0f,
                    new int[]{c0, c1, c2},
                    new float[]{0f, featherStop, 1f}, Shader.TileMode.CLAMP));
                canvas.drawRect(0f, 0f, fillW, h, fillPaint);
            }

            if (working) {
                int beamCol = theme.GREEN;
                float span = Math.max(w * 0.34f, 120f);
                float startX = -span + (w + span) * shimmerPhase;
                float endX = startX + span;
                shimmerPaint.setShader(new LinearGradient(startX, 0f, endX, 0f,
                    new int[]{
                        Theme.withAlpha(beamCol, 0),
                        Theme.withAlpha(beamCol, theme.lightMode ? 205 : 225),
                        Theme.withAlpha(theme.INK, theme.lightMode ? 160 : 190),
                        Theme.withAlpha(beamCol, 0)
                    },
                    new float[]{0f, 0.48f, 0.72f, 1f}, Shader.TileMode.CLAMP));
                canvas.drawRect(Math.max(0f, startX), 0f, Math.min(w, endX), h, shimmerPaint);
            }
        }
    }

    static LinearLayout buildTurnLiveIndicator(Context ctx, Theme theme, String title, String focus) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 10), Theme.dp(ctx, 4), Theme.dp(ctx, 10));

        View dot = new View(ctx);
        dot.setBackground(Theme.circle(theme.GREEN, Color.TRANSPARENT, 0));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 6), Theme.dp(ctx, 6));
        dLp.rightMargin = Theme.dp(ctx, 9);
        box.addView(dot, dLp);

        String lbl = (title != null && !title.isEmpty()) ? title : "Working";
        TextView tTv = boldText(ctx, lbl, 13f, theme.INK);
        box.addView(tTv);

        if (focus != null && !focus.trim().isEmpty()) {
            TextView fTv = text(ctx, "  \u00b7  " + focus.trim(), 12.5f, theme.MUTED, false);
            fTv.setSingleLine(true);
            fTv.setEllipsize(TextUtils.TruncateAt.END);
            box.addView(fTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return box;
    }

    static View buildChecklistStrip(Context ctx, Theme theme, List<Models.StepItem> steps,
                                    boolean expanded, View.OnClickListener onToggle) {
        if (steps == null || steps.isEmpty()) return null;
        int done = 0;
        int skipped = 0;
        Models.StepItem focusStep = null;
        for (Models.StepItem s : steps) {
            if ("done".equals(s.status) || "completed".equals(s.status)) done++;
            else if ("skipped".equals(s.status)) skipped++;
            else if ("in_progress".equals(s.status) && focusStep == null) focusStep = s;
        }
        if (focusStep == null) {
            for (Models.StepItem s : steps) {
                if (!"done".equals(s.status) && !"completed".equals(s.status) && !"skipped".equals(s.status)) {
                    focusStep = s;
                    break;
                }
            }
        }
        if (focusStep == null) focusStep = steps.get(steps.size() - 1);

        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setBackground(Theme.rect(theme.SURFACE, theme.BORDER,
            Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 7), Theme.dp(ctx, 10), Theme.dp(ctx, 7));
        hdr.setClickable(true);
        hdr.setOnClickListener(onToggle);
        Spring.attachPressSpring(hdr, 0.985f);
        FlipAnimator.tag(hdr, "chk:hdr");

        String iconName = stepIconName(focusStep.status);
        int iconColor = stepIconColor(theme, focusStep.status);
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, iconColor).size(Theme.dp(ctx, 14)));
        hdr.addView(iv, new LinearLayout.LayoutParams(Theme.dp(ctx, 14), Theme.dp(ctx, 14)));

        TextView titleTv = text(ctx, focusStep.title, 12.5f, theme.INK, true);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = Theme.dp(ctx, 7);
        tLp.rightMargin = Theme.dp(ctx, 8);
        hdr.addView(titleTv, tLp);

        String countStr = done + "/" + steps.size() + (skipped > 0 ? " (" + skipped + " skipped)" : "");
        hdr.addView(text(ctx, countStr, 11.5f, theme.MUTED, false));

        ImageView chev = new ImageView(ctx);
        chev.setImageDrawable(new AgIcons(expanded ? "chevron_down" : "chevron_up", theme.FAINT)
            .size(Theme.dp(ctx, 13)));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 14), Theme.dp(ctx, 14));
        cLp.leftMargin = Theme.dp(ctx, 5);
        hdr.addView(chev, cLp);
        wrap.addView(hdr);

        if (expanded) {
            View div = hairline(ctx, theme, 10);
            FlipAnimator.tag(div, "chk:div");
            wrap.addView(div);
            LinearLayout list = new LinearLayout(ctx);
            list.setOrientation(LinearLayout.VERTICAL);
            list.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 6), Theme.dp(ctx, 10), Theme.dp(ctx, 8));
            FlipAnimator.tag(list, "chk:list");
            for (int siIdx = 0; siIdx < steps.size(); siIdx++) {
                Models.StepItem s = steps.get(siIdx);
                LinearLayout row = new LinearLayout(ctx);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, Theme.dp(ctx, 3), 0, Theme.dp(ctx, 3));
                FlipAnimator.tag(row, "chk:row:" + siIdx);
                ImageView si = new ImageView(ctx);
                si.setImageDrawable(new AgIcons(stepIconName(s.status), stepIconColor(theme, s.status))
                    .size(Theme.dp(ctx, 13)));
                row.addView(si, new LinearLayout.LayoutParams(Theme.dp(ctx, 13), Theme.dp(ctx, 13)));
                int color = "done".equals(s.status) || "skipped".equals(s.status) ? theme.MUTED : theme.INK;
                TextView st = text(ctx, s.title, 12f, color, "in_progress".equals(s.status));
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                sLp.leftMargin = Theme.dp(ctx, 7);
                row.addView(st, sLp);
                list.addView(row);
            }
            wrap.addView(list);
        }
        return wrap;
    }

    static String stepIconName(String status) {
        if ("done".equals(status) || "completed".equals(status)) return "check_circle";
        if ("in_progress".equals(status)) return "clock";
        if ("skipped".equals(status)) return "skipped_circle";
        if ("failed".equals(status)) return "warning";
        return "circle_outline";
    }

    static int stepIconColor(Theme theme, String status) {
        if ("done".equals(status) || "completed".equals(status)) return theme.GREEN;
        if ("in_progress".equals(status)) return theme.BLUE_TEXT;
        if ("failed".equals(status)) return theme.RED;
        return theme.FAINT;
    }

    private static TextView buildBannerActionButton(Context ctx, Theme theme, String label,
                                                    boolean primary, Haptics haptics, boolean confirmHaptic,
                                                    Runnable action) {
        TextView btn = boldText(ctx, label, 12.5f, primary ? theme.ON_BLUE : theme.INK);
        btn.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 7), Theme.dp(ctx, 14), Theme.dp(ctx, 7));
        btn.setBackground(primary
            ? Theme.rect(theme.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8))
            : Theme.hoverBorderedBg(theme.SURFACE, theme.SURFACE_HOVER, theme.BORDER,
                Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
        btn.setClickable(true);
        btn.setOnClickListener(v -> {
            if (haptics != null) {
                if (confirmHaptic) haptics.confirm(v);
                else haptics.tick(v);
            }
            if (action != null) action.run();
        });
        Spring.attachPressSpring(btn, 0.95f);
        return btn;
    }

    private static View buildStatusActionCard(Context ctx, Theme theme, String iconName, int iconColor,
                                              int bgColor, int borderColor, String title, String subtitle,
                                              boolean btnsMatchParent, View... buttons) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Theme.dp(ctx, 13), Theme.dp(ctx, 11), Theme.dp(ctx, 13), Theme.dp(ctx, 11));
        card.setBackground(Theme.rect(bgColor, borderColor,
            Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, iconColor).size(Theme.dp(ctx, 16)));
        hdr.addView(iv, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));
        TextView titleTv = boldText(ctx, title, 13.5f, theme.INK);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = Theme.dp(ctx, 8);
        hdr.addView(titleTv, tLp);
        card.addView(hdr);

        TextView subTv = text(ctx, subtitle, 12.5f, theme.MUTED, false);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = Theme.dp(ctx, 4);
        card.addView(subTv, sLp);

        LinearLayout btns = new LinearLayout(ctx);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            btnsMatchParent ? ViewGroup.LayoutParams.MATCH_PARENT : ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = Theme.dp(ctx, 9);
        for (int i = 0; i < buttons.length; i++) {
            if (i == 0) {
                btns.addView(buttons[i]);
            } else {
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.leftMargin = Theme.dp(ctx, 8);
                btns.addView(buttons[i], rLp);
            }
        }
        card.addView(btns, bLp);

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = Theme.dp(ctx, 6);
        cLp.bottomMargin = Theme.dp(ctx, 10);
        card.setLayoutParams(cLp);
        return card;
    }

    static View buildStoppedBanner(Context ctx, Theme theme, String detail,
                                   Runnable onContinue, Runnable onRetry, Haptics haptics) {
        String sub = (detail != null && !detail.isEmpty())
            ? detail
            : "Agent execution stopped without completing a final response.";
        return buildStatusActionCard(ctx, theme, "stop_circle", theme.STOPPED,
            theme.STOPPED_BG, theme.STOPPED_BORDER, "Stopped before finishing", sub, true,
            buildBannerActionButton(ctx, theme, "Continue", true, haptics, true, onContinue),
            buildBannerActionButton(ctx, theme, "Retry prompt", false, haptics, false, onRetry));
    }

    static View buildDesktopTakeoverBanner(Context ctx, Theme theme, String detail,
                                           Runnable onTakeoverAcp, Haptics haptics) {
        return buildDesktopTakeoverBanner(ctx, theme, detail, "", onTakeoverAcp, haptics);
    }

    static View buildDesktopTakeoverBanner(Context ctx, Theme theme, String detail, String queuedAnswer,
                                           Runnable onTakeoverAcp, Haptics haptics) {
        boolean hasQueuedAnswer = queuedAnswer != null && !queuedAnswer.trim().isEmpty();
        String title = hasQueuedAnswer
            ? "Desktop popup requires click on laptop"
            : "Waiting on Antigravity Desktop PC";
        String sub;
        if (hasQueuedAnswer) {
            sub = "Your answer was queued in Desktop chat, but Antigravity LS cannot unblock the laptop popup remotely. Run your answer in ACP to continue immediately on your phone.";
        } else if (detail != null && !detail.isEmpty()) {
            sub = detail + " — Desktop tool approvals cannot be submitted remotely by Antigravity LS.";
        } else {
            sub = "This Desktop thread is waiting for approval on PC. Take over in ACP to approve tools and switch models from your phone.";
        }
        String btnLabel = hasQueuedAnswer
            ? "Run Answer in ACP (Phone)"
            : "Continue in ACP (Phone Controls)";
        return buildStatusActionCard(ctx, theme, "fork", theme.BLUE_TEXT,
            theme.BLUE_SUBTLE, theme.BLUE, title, sub, false,
            buildBannerActionButton(ctx, theme, btnLabel, true, haptics, true, onTakeoverAcp));
    }

    private static final class QuestionFormBinding {
        final List<Set<String>> selections = new ArrayList<>();
        final List<EditText> otherInputs = new ArrayList<>();
    }

    private static void hideSoftKeyboardFrom(Context ctx, View focusAnchor) {
        if (ctx == null || focusAnchor == null) return;
        try {
            focusAnchor.clearFocus();
            InputMethodManager imm = (InputMethodManager) ctx.getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && focusAnchor.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(focusAnchor.getWindowToken(), 0);
            }
        } catch (Exception ignored) {}
    }

    private static QuestionFormBinding populateQuestionForm(final Context ctx, final Theme theme,
                                                             LinearLayout container,
                                                             final List<Models.QuestionSpec> questions,
                                                             String cardTitle, final Haptics haptics) {
        QuestionFormBinding binding = new QuestionFormBinding();
        String normCardTitle = cardTitle != null ? cardTitle.trim() : "";

        for (int qIdx = 0; qIdx < questions.size(); qIdx++) {
            final Models.QuestionSpec q = questions.get(qIdx);
            final Set<String> chosen = new LinkedHashSet<>();
            binding.selections.add(chosen);

            String qDisplay = (q.header != null && !q.header.isEmpty() && !q.header.equalsIgnoreCase(normCardTitle))
                ? (q.header + ": " + q.question)
                : q.question;
            boolean skipDupQuestion = questions.size() == 1
                && qDisplay != null && qDisplay.trim().equalsIgnoreCase(normCardTitle);
            if (!skipDupQuestion && qDisplay != null && !qDisplay.trim().isEmpty()) {
                TextView qTv = boldText(ctx, qDisplay, 13.5f, theme.INK);
                LinearLayout.LayoutParams qtLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                qtLp.topMargin = Theme.dp(ctx, qIdx == 0 ? 8 : 12);
                qtLp.bottomMargin = Theme.dp(ctx, 6);
                container.addView(qTv, qtLp);
            } else if (qIdx == 0) {
                View spacer = new View(ctx);
                container.addView(spacer, new LinearLayout.LayoutParams(1, Theme.dp(ctx, 8)));
            }

            final List<LinearLayout> optionRows = new ArrayList<>();
            final List<ImageView> optionIcons = new ArrayList<>();
            for (int oIdx = 0; oIdx < q.options.size(); oIdx++) {
                final String opt = q.options.get(oIdx);
                final String optDesc = oIdx < q.optionDescriptions.size() ? q.optionDescriptions.get(oIdx) : "";
                final LinearLayout optRow = new LinearLayout(ctx);
                optRow.setOrientation(LinearLayout.HORIZONTAL);
                optRow.setGravity(Gravity.CENTER_VERTICAL);
                optRow.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 8), Theme.dp(ctx, 10), Theme.dp(ctx, 8));
                optRow.setBackground(Theme.rect(theme.BG, theme.BORDER,
                    Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 9)));
                LinearLayout.LayoutParams orLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                orLp.bottomMargin = Theme.dp(ctx, 5);
                optRow.setLayoutParams(orLp);

                final ImageView ic = new ImageView(ctx);
                ic.setImageDrawable(new AgIcons("circle_outline", theme.FAINT).size(Theme.dp(ctx, 15)));
                optRow.addView(ic, new LinearLayout.LayoutParams(Theme.dp(ctx, 15), Theme.dp(ctx, 15)));

                String label = opt;
                boolean isRec = label.startsWith("(Recommended)");
                if (isRec) label = label.substring("(Recommended)".length()).trim();

                LinearLayout labelCol = new LinearLayout(ctx);
                labelCol.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams lcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lcLp.leftMargin = Theme.dp(ctx, 8);
                labelCol.addView(text(ctx, label, 13f, theme.INK, !optDesc.isEmpty()));
                if (!optDesc.isEmpty()) {
                    TextView dTv = text(ctx, optDesc, 11.5f, theme.MUTED, false);
                    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    dLp.topMargin = Theme.dp(ctx, 2);
                    labelCol.addView(dTv, dLp);
                }
                optRow.addView(labelCol, lcLp);

                if (isRec) {
                    TextView rec = boldText(ctx, "Recommended", 10.5f, theme.BLUE_TEXT);
                    rec.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 2), Theme.dp(ctx, 6), Theme.dp(ctx, 2));
                    rec.setBackground(Theme.rect(theme.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 5)));
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.leftMargin = Theme.dp(ctx, 6);
                    optRow.addView(rec, rLp);
                }

                optionRows.add(optRow);
                optionIcons.add(ic);
                optRow.setClickable(true);
                Spring.attachPressSpring(optRow, 0.975f);
                final int rowIdx = oIdx;
                optRow.setOnClickListener(v -> {
                    if (haptics != null) haptics.tick(v);
                    if (!q.isMultiSelect) {
                        if (chosen.contains(opt) && chosen.size() == 1) {
                            chosen.clear();
                        } else {
                            chosen.clear();
                            chosen.add(opt);
                        }
                    } else {
                        if (chosen.contains(opt)) chosen.remove(opt);
                        else chosen.add(opt);
                    }
                    for (int k = 0; k < optionRows.size(); k++) {
                        boolean sel = chosen.contains(q.options.get(k));
                        optionRows.get(k).setBackground(Theme.rect(
                            sel ? theme.BLUE_SUBTLE : theme.BG,
                            sel ? theme.BLUE : theme.BORDER,
                            Math.max(1, Theme.dp(ctx, 1f)),
                            Theme.dp(ctx, 9)));
                        String icName = sel ? "check_circle" : "circle_outline";
                        optionIcons.get(k).setImageDrawable(new AgIcons(icName, sel ? theme.BLUE_TEXT : theme.FAINT)
                            .size(Theme.dp(ctx, 15)));
                        if (k == rowIdx) {
                            Spring.pop(optionRows.get(k), 0.975f);
                            Spring.pop(optionIcons.get(k), 0.72f);
                        }
                    }
                });
                container.addView(optRow);
            }

            if (q.isOther || q.options.isEmpty()) {
                EditText otherEt = new EditText(ctx);
                otherEt.setHint(q.options.isEmpty() ? "Type your answer\u2026" : "Or type another answer\u2026");
                otherEt.setHintTextColor(theme.FAINT);
                otherEt.setTextColor(theme.INK);
                otherEt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                otherEt.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 8), Theme.dp(ctx, 10), Theme.dp(ctx, 8));
                otherEt.setBackground(Theme.rect(theme.BG, theme.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
                otherEt.setSingleLine(true);
                otherEt.setImeOptions(EditorInfo.IME_ACTION_DONE);
                if (q.isSecret) {
                    otherEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
                }
                LinearLayout.LayoutParams oeLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                oeLp.topMargin = Theme.dp(ctx, q.options.isEmpty() ? 2 : 3);
                container.addView(otherEt, oeLp);
                binding.otherInputs.add(otherEt);
            } else {
                binding.otherInputs.add(null);
            }
        }
        return binding;
    }

    private static Map<String, List<String>> collectQuestionAnswersMap(List<Models.QuestionSpec> questions,
                                                                       QuestionFormBinding binding,
                                                                       StringBuilder formattedOut) {
        Map<String, List<String>> ansMap = new LinkedHashMap<>();
        for (int qIdx = 0; qIdx < questions.size(); qIdx++) {
            Models.QuestionSpec q = questions.get(qIdx);
            List<String> parts = new ArrayList<>(binding.selections.get(qIdx));
            EditText otherEt = binding.otherInputs.get(qIdx);
            String custom = otherEt != null ? otherEt.getText().toString().trim() : "";
            if (!custom.isEmpty()) parts.add(custom);
            if (parts.isEmpty()) continue;
            String key = (q.id != null && !q.id.isEmpty()) ? q.id : q.question;
            ansMap.put(key, parts);
            if (formattedOut != null) {
                if (formattedOut.length() > 0) formattedOut.append('\n');
                if (questions.size() > 1 && q.question != null && !q.question.isEmpty()) {
                    formattedOut.append(q.question).append(": ");
                }
                formattedOut.append(TextUtils.join(", ", parts));
            }
        }
        return ansMap;
    }

    static View buildQuestionCard(Context ctx, Theme theme, List<Models.QuestionSpec> questions,
                                  QuestionSubmitListener listener, Haptics haptics) {
        return buildQuestionCard(ctx, theme, questions, listener, null, haptics);
    }

    static View buildQuestionCard(Context ctx, Theme theme, List<Models.QuestionSpec> questions,
                                  QuestionSubmitListener listener,
                                  QuestionSubmitListener onAcpTakeover,
                                  Haptics haptics) {
        if (questions == null || questions.isEmpty()) return null;
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 12), Theme.dp(ctx, 14), Theme.dp(ctx, 12));
        card.setBackground(Theme.rect(theme.SURFACE, Theme.withAlpha(theme.BLUE, 120),
            Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        ImageView qi = new ImageView(ctx);
        qi.setImageDrawable(new AgIcons("info", theme.BLUE_TEXT).size(Theme.dp(ctx, 15)));
        hdr.addView(qi, new LinearLayout.LayoutParams(Theme.dp(ctx, 15), Theme.dp(ctx, 15)));
        TextView ht = boldText(ctx, "Antigravity needs your input", 13f, theme.BLUE_TEXT);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hLp.leftMargin = Theme.dp(ctx, 7);
        hdr.addView(ht, hLp);
        card.addView(hdr);

        final QuestionFormBinding form = populateQuestionForm(ctx, theme, card, questions, "", haptics);

        LinearLayout footer = new LinearLayout(ctx);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fLp.topMargin = Theme.dp(ctx, 10);

        final String defaultNote = onAcpTakeover != null
            ? "Queue Reply sends to Desktop chat; Run in ACP continues on your phone now."
            : "Select an option or type a reply, then submit.";
        final TextView hintNote = text(ctx, defaultNote, 10.5f, theme.FAINT, false);
        LinearLayout.LayoutParams hnLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hnLp.rightMargin = Theme.dp(ctx, 10);
        footer.addView(hintNote, hnLp);

        final boolean[] inFlight = { false };
        final boolean[] submitted = { false };
        final String submitIdleLabel = onAcpTakeover != null ? "Queue Reply" : "Send Answer";
        final TextView sendBtn = boldText(ctx, submitIdleLabel, 12.5f,
            onAcpTakeover != null ? theme.INK : theme.ON_BLUE);
        sendBtn.setPadding(Theme.dp(ctx, onAcpTakeover != null ? 12 : 16), Theme.dp(ctx, 8),
            Theme.dp(ctx, onAcpTakeover != null ? 12 : 16), Theme.dp(ctx, 8));
        sendBtn.setBackground(onAcpTakeover != null
            ? Theme.hoverBorderedBg(theme.SURFACE, theme.SURFACE_HOVER, theme.BORDER,
                Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 9))
            : Theme.rect(theme.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
        sendBtn.setClickable(true);
        Spring.attachPressSpring(sendBtn, 0.95f);

        final TextView acpBtn = onAcpTakeover != null ? boldText(ctx, "Run in ACP", 12.5f, theme.ON_BLUE) : null;
        if (acpBtn != null) {
            acpBtn.setPadding(Theme.dp(ctx, 13), Theme.dp(ctx, 8), Theme.dp(ctx, 13), Theme.dp(ctx, 8));
            acpBtn.setBackground(Theme.rect(theme.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            acpBtn.setClickable(true);
            Spring.attachPressSpring(acpBtn, 0.95f);
        }

        final Runnable[] dispatchAction = new Runnable[2]; // 0 = queue/submit, 1 = ACP
        dispatchAction[0] = () -> {
            if (inFlight[0] || submitted[0]) return;
            StringBuilder out = new StringBuilder();
            Map<String, List<String>> ansMap = collectQuestionAnswersMap(questions, form, out);
            if (ansMap.isEmpty() || out.length() == 0) {
                Toast.makeText(ctx, "Select an option or enter an answer", Toast.LENGTH_SHORT).show();
                return;
            }
            hideSoftKeyboardFrom(ctx, card);
            inFlight[0] = true;
            sendBtn.setText("Sending\u2026");
            sendBtn.setAlpha(0.72f);
            if (acpBtn != null) acpBtn.setAlpha(0.55f);
            hintNote.setText("Submitting answer\u2026");
            hintNote.setTextColor(theme.MUTED);
            if (haptics != null) haptics.confirm(sendBtn);
            if (listener != null) {
                listener.onSubmitAnswer(out.toString(), ansMap, (success, msg) -> {
                    inFlight[0] = false;
                    if (acpBtn != null) acpBtn.setAlpha(1f);
                    if (success) {
                        submitted[0] = true;
                        sendBtn.setText("Submitted \u2713");
                        sendBtn.setAlpha(0.72f);
                        if (msg != null && !msg.isEmpty()) {
                            hintNote.setText(msg);
                            hintNote.setTextColor(theme.AMBER);
                        } else {
                            hintNote.setText("Answer delivered.");
                            hintNote.setTextColor(theme.GREEN);
                        }
                    } else {
                        submitted[0] = false;
                        sendBtn.setText(submitIdleLabel);
                        sendBtn.setAlpha(1f);
                        hintNote.setText((msg != null && !msg.isEmpty()) ? msg : "Submit failed \u2014 tap to retry.");
                        hintNote.setTextColor(theme.RED);
                    }
                });
            }
        };
        sendBtn.setOnClickListener(v -> dispatchAction[0].run());
        footer.addView(sendBtn);

        if (acpBtn != null) {
            dispatchAction[1] = () -> {
                if (inFlight[0] || submitted[0]) return;
                StringBuilder out = new StringBuilder();
                Map<String, List<String>> ansMap = collectQuestionAnswersMap(questions, form, out);
                if (ansMap.isEmpty() || out.length() == 0) {
                    Toast.makeText(ctx, "Select an option or enter an answer", Toast.LENGTH_SHORT).show();
                    return;
                }
                hideSoftKeyboardFrom(ctx, card);
                inFlight[0] = true;
                acpBtn.setText("Starting ACP\u2026");
                acpBtn.setAlpha(0.72f);
                sendBtn.setAlpha(0.55f);
                hintNote.setText("Continuing conversation in ACP\u2026");
                hintNote.setTextColor(theme.BLUE_TEXT);
                if (haptics != null) haptics.confirm(acpBtn);
                onAcpTakeover.onSubmitAnswer(out.toString(), ansMap, (success, msg) -> {
                    inFlight[0] = false;
                    sendBtn.setAlpha(1f);
                    if (success) {
                        submitted[0] = true;
                        acpBtn.setText("Started \u2713");
                    } else {
                        acpBtn.setText("Run in ACP");
                        acpBtn.setAlpha(1f);
                        hintNote.setText((msg != null && !msg.isEmpty()) ? msg : "ACP handoff failed");
                        hintNote.setTextColor(theme.RED);
                    }
                });
            };
            acpBtn.setOnClickListener(v -> dispatchAction[1].run());
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.leftMargin = Theme.dp(ctx, 8);
            footer.addView(acpBtn, aLp);
        }
        card.addView(footer, fLp);

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = Theme.dp(ctx, 6);
        cLp.bottomMargin = Theme.dp(ctx, 10);
        card.setLayoutParams(cLp);
        return card;
    }

    static LinearLayout buildProviderChip(Context ctx, Theme theme, String provider, boolean compact) {
        String p = provider != null ? provider.toLowerCase(Locale.US) : "gemini";
        String label = "codex".equals(p) ? "Codex" : (("claude".equals(p) || "claude-code".equals(p)) ? "Claude" : "Gemini");
        String icon = "codex".equals(p) ? "codex" : (("claude".equals(p) || "claude-code".equals(p)) ? "claude" : "gemini");
        int fg = "codex".equals(p) ? theme.GREEN : (("claude".equals(p) || "claude-code".equals(p)) ? theme.AMBER : theme.BLUE_TEXT);
        int bg = "codex".equals(p) ? theme.GREEN_BG : (("claude".equals(p) || "claude-code".equals(p)) ? theme.AMBER_BG : theme.BLUE_SUBTLE);

        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setPadding(Theme.dp(ctx, compact ? 5 : 7), Theme.dp(ctx, compact ? 1.5f : 2.5f),
            Theme.dp(ctx, compact ? 6 : 8), Theme.dp(ctx, compact ? 1.5f : 2.5f));
        chip.setBackground(Theme.rect(bg, Theme.withAlpha(fg, 55), Math.max(1, Theme.dp(ctx, 0.75f)), Theme.dp(ctx, 99)));

        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(icon, fg).size(Theme.dp(ctx, compact ? 10 : 12)));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(Theme.dp(ctx, compact ? 10 : 12), Theme.dp(ctx, compact ? 10 : 12));
        iLp.rightMargin = Theme.dp(ctx, 4);
        chip.addView(iv, iLp);
        chip.addView(boldText(ctx, label, compact ? 9.5f : 10.5f, fg));
        return chip;
    }

    static TextView buildLoadEarlierPill(Context ctx, Theme theme, View.OnClickListener onClick) {
        TextView btn = text(ctx, "Load earlier turns", 12f, theme.BLUE_TEXT, true);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Theme.dp(ctx, 16), Theme.dp(ctx, 7), Theme.dp(ctx, 16), Theme.dp(ctx, 7));
        btn.setBackground(Theme.hoverBorderedBg(theme.SURFACE, theme.SURFACE_HOVER,
            theme.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 99)));
        btn.setClickable(true);
        Spring.attachPressSpring(btn, 0.95f);
        btn.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        lp.topMargin = Theme.dp(ctx, 6);
        lp.bottomMargin = Theme.dp(ctx, 14);
        btn.setLayoutParams(lp);
        return btn;
    }

    static View buildPermissionCard(final Context ctx, final Theme theme,
                                    final Models.PermissionRequestItem perm,
                                    final PermissionActionListener listener,
                                    final Haptics haptics) {
        if (perm == null || perm.requestId.isEmpty()) return null;
        final boolean isQuestion = !perm.questions.isEmpty() || "question".equalsIgnoreCase(perm.kind);
        int accentFg = isQuestion ? theme.BLUE_TEXT : theme.AMBER;
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 12), Theme.dp(ctx, 14), Theme.dp(ctx, 12));
        card.setBackground(Theme.rect(theme.SURFACE, Theme.withAlpha(accentFg, 130),
            Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(ctx);
        icon.setImageDrawable(new AgIcons(isQuestion ? "info" : "warning", accentFg).size(Theme.dp(ctx, 15)));
        hdr.addView(icon, new LinearLayout.LayoutParams(Theme.dp(ctx, 15), Theme.dp(ctx, 15)));
        TextView ht = boldText(ctx, isQuestion ? "Input requested" : "Approval needed", 13f, accentFg);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hLp.leftMargin = Theme.dp(ctx, 7);
        hdr.addView(ht, hLp);
        if (perm.pendingTotal > 1) {
            TextView qBadge = boldText(ctx, "1 of " + perm.pendingTotal, 10.5f, accentFg);
            qBadge.setPadding(Theme.dp(ctx, 7), Theme.dp(ctx, 2), Theme.dp(ctx, 7), Theme.dp(ctx, 2));
            qBadge.setBackground(Theme.rect(isQuestion ? theme.BLUE_SUBTLE : theme.AMBER_BG, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
            hdr.addView(qBadge);
        }
        card.addView(hdr);

        TextView titleTv = text(ctx, perm.title, 13.5f, theme.INK, true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = Theme.dp(ctx, 6);
        card.addView(titleTv, tLp);

        if (perm.description != null && !perm.description.isEmpty() && !isQuestion) {
            TextView descTv = text(ctx, perm.description, 11.5f, theme.MUTED, false);
            descTv.setMaxLines(4);
            descTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.topMargin = Theme.dp(ctx, 4);
            card.addView(descTv, dLp);
        }

        if (isQuestion && !perm.questions.isEmpty()) {
            final QuestionFormBinding form = populateQuestionForm(ctx, theme, card, perm.questions, perm.title, haptics);

            final TextView statusTv = text(ctx, "", 11f, theme.MUTED, false);
            statusTv.setVisibility(View.GONE);
            LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            stLp.topMargin = Theme.dp(ctx, 6);
            card.addView(statusTv, stLp);

            LinearLayout qBtnRow = new LinearLayout(ctx);
            qBtnRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams qbrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            qbrLp.topMargin = Theme.dp(ctx, 10);

            final boolean[] inFlight = { false };
            final boolean[] completed = { false };
            final TextView dismissBtn = boldText(ctx, "Dismiss", 12.5f, theme.RED);
            dismissBtn.setGravity(Gravity.CENTER);
            dismissBtn.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 8), Theme.dp(ctx, 12), Theme.dp(ctx, 8));
            dismissBtn.setBackground(Theme.rect(theme.RED_BG, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            dismissBtn.setClickable(true);
            Spring.attachPressSpring(dismissBtn, 0.95f);
            LinearLayout.LayoutParams dbLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.4f);
            dbLp.rightMargin = Theme.dp(ctx, 8);

            final TextView submitBtn = boldText(ctx, "Submit Answer", 12.5f, theme.ON_BLUE);
            submitBtn.setGravity(Gravity.CENTER);
            submitBtn.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 8), Theme.dp(ctx, 12), Theme.dp(ctx, 8));
            submitBtn.setBackground(Theme.rect(theme.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            submitBtn.setClickable(true);
            Spring.attachPressSpring(submitBtn, 0.95f);

            dismissBtn.setOnClickListener(v -> {
                if (inFlight[0] || completed[0]) return;
                hideSoftKeyboardFrom(ctx, card);
                inFlight[0] = true;
                dismissBtn.setText("Dismissing\u2026");
                dismissBtn.setAlpha(0.65f);
                submitBtn.setAlpha(0.55f);
                statusTv.setVisibility(View.GONE);
                if (haptics != null) haptics.dismiss(v);
                if (listener != null) {
                    listener.onResolvePermission(perm.requestId, "decline", true, null, (success, msg) -> {
                        inFlight[0] = false;
                        if (success) {
                            completed[0] = true;
                            dismissBtn.setText("Dismissed");
                        } else {
                            dismissBtn.setText("Dismiss");
                            dismissBtn.setAlpha(1f);
                            submitBtn.setAlpha(1f);
                            statusTv.setText((msg != null && !msg.isEmpty()) ? msg : "Dismiss failed \u2014 tap to retry.");
                            statusTv.setTextColor(theme.RED);
                            statusTv.setVisibility(View.VISIBLE);
                        }
                    });
                }
            });
            qBtnRow.addView(dismissBtn, dbLp);

            submitBtn.setOnClickListener(v -> {
                if (inFlight[0] || completed[0]) return;
                Map<String, List<String>> ansMap = collectQuestionAnswersMap(perm.questions, form, null);
                if (ansMap.isEmpty()) {
                    Toast.makeText(ctx, "Select an option or type a response", Toast.LENGTH_SHORT).show();
                    return;
                }
                hideSoftKeyboardFrom(ctx, card);
                inFlight[0] = true;
                submitBtn.setText("Sending\u2026");
                submitBtn.setAlpha(0.72f);
                dismissBtn.setAlpha(0.55f);
                statusTv.setVisibility(View.GONE);
                if (haptics != null) haptics.confirm(v);
                if (listener != null) {
                    listener.onResolvePermission(perm.requestId, "accept", false, ansMap, (success, msg) -> {
                        inFlight[0] = false;
                        if (success) {
                            completed[0] = true;
                            submitBtn.setText("Submitted \u2713");
                            if (msg != null && !msg.isEmpty()) {
                                statusTv.setText(msg);
                                statusTv.setTextColor(theme.AMBER);
                                statusTv.setVisibility(View.VISIBLE);
                            }
                        } else {
                            submitBtn.setText("Submit Answer");
                            submitBtn.setAlpha(1f);
                            dismissBtn.setAlpha(1f);
                            statusTv.setText((msg != null && !msg.isEmpty()) ? msg : "Submit failed \u2014 tap Submit Answer to retry.");
                            statusTv.setTextColor(theme.RED);
                            statusTv.setVisibility(View.VISIBLE);
                        }
                    });
                }
            });
            qBtnRow.addView(submitBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f));
            card.addView(qBtnRow, qbrLp);

            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.topMargin = Theme.dp(ctx, 6);
            cLp.bottomMargin = Theme.dp(ctx, 10);
            card.setLayoutParams(cLp);
            return card;
        }

        final TextView permStatusTv = text(ctx, "", 11f, theme.RED, false);
        permStatusTv.setVisibility(View.GONE);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.topMargin = Theme.dp(ctx, 6);
        card.addView(permStatusTv, psLp);

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = Theme.dp(ctx, 10);

        final boolean[] inFlight = { false };
        final boolean[] completed = { false };
        final List<TextView> btns = new ArrayList<>();
        final List<String> origLabels = new ArrayList<>();
        for (int i = 0; i < perm.options.size(); i++) {
            final Models.PermissionOption opt = perm.options.get(i);
            String kLower = opt.kind != null ? opt.kind.toLowerCase(Locale.US) : "";
            String idLower = opt.optionId.toLowerCase(Locale.US);
            final boolean isReject = kLower.contains("reject") || idLower.contains("reject") || idLower.contains("decline") || idLower.contains("deny");
            boolean isPrimary = !isReject && (i == 0 || kLower.contains("allow_once"));

            int fg = isPrimary ? theme.ON_BLUE : (isReject ? theme.RED : theme.BLUE_TEXT);
            int bg = isPrimary ? theme.BLUE : (isReject ? theme.RED_BG : theme.BLUE_SUBTLE);

            final TextView btn = boldText(ctx, opt.name, 12.5f, fg);
            btn.setGravity(Gravity.CENTER);
            btn.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 8), Theme.dp(ctx, 12), Theme.dp(ctx, 8));
            btn.setBackground(Theme.rect(bg, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            btn.setClickable(true);
            Spring.attachPressSpring(btn, 0.95f);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) bLp.leftMargin = Theme.dp(ctx, 7);
            btn.setLayoutParams(bLp);
            origLabels.add(opt.name);
            btn.setOnClickListener(v -> {
                if (inFlight[0] || completed[0]) return;
                inFlight[0] = true;
                for (TextView b : btns) b.setAlpha(0.55f);
                btn.setAlpha(0.85f);
                btn.setText("Sending\u2026");
                permStatusTv.setVisibility(View.GONE);
                if (haptics != null) {
                    if (isReject) haptics.dismiss(v);
                    else haptics.confirm(v);
                }
                if (listener != null) {
                    listener.onResolvePermission(perm.requestId, opt.optionId, isReject, null, (success, msg) -> {
                        inFlight[0] = false;
                        if (success) {
                            completed[0] = true;
                            btn.setText(opt.name + " \u2713");
                        } else {
                            for (int k = 0; k < btns.size(); k++) {
                                btns.get(k).setAlpha(1f);
                                btns.get(k).setText(origLabels.get(k));
                            }
                            permStatusTv.setText((msg != null && !msg.isEmpty()) ? msg : "Request failed \u2014 tap to retry.");
                            permStatusTv.setVisibility(View.VISIBLE);
                        }
                    });
                }
            });
            btns.add(btn);
            btnRow.addView(btn);
        }
        card.addView(btnRow, brLp);

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = Theme.dp(ctx, 6);
        cLp.bottomMargin = Theme.dp(ctx, 10);
        card.setLayoutParams(cLp);
        return card;
    }

    static View buildUserBubble(Context ctx, Theme theme, String rawText) {
        LinearLayout outer = new LinearLayout(ctx);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.RIGHT);

        String display = rawText != null ? rawText.trim() : "";
        String continuedNote = "";
        int fuIdx = display.indexOf("\nUser follow-up:");
        if (fuIdx > 0 && display.startsWith("Continuing from conversation")) {
            int firstEnd = display.indexOf('\n');
            if (firstEnd > 0) continuedNote = display.substring(0, firstEnd).trim();
            display = display.substring(fuIdx + "\nUser follow-up:".length()).trim();
        }

        if (!continuedNote.isEmpty()) {
            TextView noteTv = text(ctx, continuedNote, 11f, theme.FAINT, false);
            noteTv.setSingleLine(true);
            noteTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            nLp.bottomMargin = Theme.dp(ctx, 4);
            outer.addView(noteTv, nLp);
        }

        LinearLayout bubble = new LinearLayout(ctx);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 11), Theme.dp(ctx, 14), Theme.dp(ctx, 11));
        bubble.setBackground(Theme.rect(theme.SURFACE_ALT, theme.BORDER_SUBTLE,
            Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 16)));

        SpannableStringBuilder ssb = new SpannableStringBuilder();
        if (display.startsWith("/") && display.indexOf(' ') > 1 && display.indexOf(' ') < 22) {
            int sp = display.indexOf(' ');
            String cmd = display.substring(1, sp);
            ssb.append(" ").append(cmd).append(" ");
            ssb.setSpan(new BackgroundColorSpan(theme.CHIP_BG), 0, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ssb.setSpan(new ForegroundColorSpan(theme.INK), 0, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ssb.setSpan(new StyleSpan(Typeface.BOLD), 0, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ssb.setSpan(new RelativeSizeSpan(0.88f), 0, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ssb.append("  ").append(display.substring(sp + 1).trim());
        } else {
            ssb.append(display);
        }

        TextView msgTv = new TextView(ctx);
        msgTv.setText(ssb);
        msgTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        msgTv.setTextColor(theme.INK);
        msgTv.setLineSpacing(Theme.dp(ctx, 3.5f), 1.06f);
        msgTv.setTextIsSelectable(true);
        bubble.addView(msgTv);

        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.leftMargin = Theme.dp(ctx, 48);
        outer.addView(bubble, bLp);

        LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        oLp.topMargin = Theme.dp(ctx, 4);
        oLp.bottomMargin = Theme.dp(ctx, 16);
        outer.setLayoutParams(oLp);
        return outer;
    }

    static View buildTurnActivityView(final Context ctx, final Theme theme,
                                      final ApiClient api, final String convId,
                                      final Models.TimelineItem item,
                                      final String latestFocus,
                                      final boolean showThinking,
                                      final boolean showTools,
                                      final Set<Integer> expandedSteps,
                                      final Set<String> expandedExplores,
                                      final Runnable onToggleRefresh,
                                      final ToolClickListener toolClickListener,
                                      final StepActionListener stepActionListener,
                                      final Haptics haptics) {
        return buildTurnActivityView(ctx, theme, api, convId, item, latestFocus,
            showThinking, showTools, expandedSteps, expandedExplores,
            onToggleRefresh, toolClickListener, stepActionListener, haptics, null);
    }

    static View buildTurnActivityView(final Context ctx, final Theme theme,
                                      final ApiClient api, final String convId,
                                      final Models.TimelineItem item,
                                      final String latestFocus,
                                      final boolean showThinking,
                                      final boolean showTools,
                                      final Set<Integer> expandedSteps,
                                      final Set<String> expandedExplores,
                                      final Runnable onToggleRefresh,
                                      final ToolClickListener toolClickListener,
                                      final StepActionListener stepActionListener,
                                      final Haptics haptics,
                                      final Map<String, Models.SubagentItem> subagentMap) {
        final Models.TurnActivity act = item.activity;
        if (act == null && !item.isLive) return null;

        boolean hasThoughts = act != null && showThinking && !act.thoughts.isEmpty();
        boolean hasTools = act != null && showTools && !act.steps.isEmpty();
        if (!hasThoughts && !hasTools && !item.isLive) return null;

        final boolean isExpanded = expandedSteps.contains(item.stepIndex) || item.isLive;
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.VERTICAL);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, Theme.dp(ctx, 4), Theme.dp(ctx, 4), Theme.dp(ctx, 6));
        header.setClickable(true);
        Spring.attachPressSpring(header, 0.985f);
        FlipAnimator.tag(header, "act_hdr:" + item.stepIndex);
        header.setOnClickListener(v -> {
            if (haptics != null) haptics.tick(v);
            if (expandedSteps.contains(item.stepIndex)) expandedSteps.remove(item.stepIndex);
            else expandedSteps.add(item.stepIndex);
            onToggleRefresh.run();
        });

        if (item.isLive) {
            View dot = new View(ctx);
            dot.setBackground(Theme.circle(theme.GREEN, Color.TRANSPARENT, 0));
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 6), Theme.dp(ctx, 6));
            dLp.rightMargin = dpPx(ctx, 7);
            header.addView(dot, dLp);
        } else if (item.wasStopped) {
            ImageView si = new ImageView(ctx);
            si.setImageDrawable(new AgIcons("stop_circle", theme.STOPPED).size(Theme.dp(ctx, 13)));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 13), Theme.dp(ctx, 13));
            sLp.rightMargin = Theme.dp(ctx, 6);
            header.addView(si, sLp);
        }

        String label;
        if (item.isLive) {
            label = (latestFocus != null && !latestFocus.isEmpty()) ? latestFocus : "Working\u2026";
        } else if (item.wasStopped) {
            label = (act != null && act.durationSec > 0)
                ? ("Stopped \u00b7 Worked for " + Models.formatDuration(act.durationSec))
                : "Stopped";
        } else if (!hasTools && hasThoughts && act != null) {
            label = "Thought for " + Models.formatDuration(act.durationSec);
        } else {
            label = "Worked for " + Models.formatDuration(act != null ? act.durationSec : 1);
        }
        int lblColor = item.isLive ? theme.INK : (item.wasStopped ? theme.STOPPED : theme.MUTED);
        TextView lblTv = text(ctx, label, 13f, lblColor, item.isLive || item.wasStopped);
        lblTv.setSingleLine(true);
        lblTv.setEllipsize(TextUtils.TruncateAt.END);
        header.addView(lblTv, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        if (hasThoughts || hasTools) {
            ImageView chev = new ImageView(ctx);
            chev.setImageDrawable(new AgIcons("chevron_right", theme.FAINT).size(Theme.dp(ctx, 13)));
            chev.setRotation(isExpanded ? 90f : 0f);
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 14), Theme.dp(ctx, 14));
            cLp.leftMargin = Theme.dp(ctx, 4);
            header.addView(chev, cLp);
        }

        wrap.addView(header);

        // Live active task cards for RUNNING / DAEMON steps or live browser/subagents
        if (item.isLive && act != null && !act.steps.isEmpty()) {
            for (Models.ToolCallItem st : act.steps) {
                Models.SubagentItem linkedSa = (subagentMap != null && st.subagentConvId != null && !st.subagentConvId.isEmpty())
                    ? subagentMap.get(st.subagentConvId) : null;
                boolean saLive = linkedSa != null && "running".equalsIgnoreCase(linkedSa.derivedState);
                if ("RUNNING".equalsIgnoreCase(st.status) || "DAEMON".equalsIgnoreCase(st.status) || saLive) {
                    View card = buildLiveTaskCard(ctx, theme, st, linkedSa, toolClickListener, stepActionListener, haptics);
                    if (card != null) wrap.addView(card);
                }
            }
        }

        if (isExpanded && (hasThoughts || hasTools)) {
            LinearLayout tree = new LinearLayout(ctx);
            tree.setOrientation(LinearLayout.HORIZONTAL);
            FlipAnimator.tag(tree, "act_tree:" + item.stepIndex);

            View guide = new View(ctx);
            guide.setBackgroundColor(theme.BORDER_SUBTLE);
            LinearLayout.LayoutParams gLp = new LinearLayout.LayoutParams(
                Math.max(1, Theme.dp(ctx, 1.5f)), ViewGroup.LayoutParams.MATCH_PARENT);
            gLp.leftMargin = Theme.dp(ctx, 4);
            gLp.rightMargin = Theme.dp(ctx, 12);
            gLp.topMargin = Theme.dp(ctx, 2);
            gLp.bottomMargin = Theme.dp(ctx, 4);
            tree.addView(guide, gLp);

            LinearLayout body = new LinearLayout(ctx);
            body.setOrientation(LinearLayout.VERTICAL);
            tree.addView(body, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            if (hasThoughts) {
                String combined = String.join("\n\n", act.thoughts);
                if (combined.length() > 1400) {
                    combined = combined.substring(0, 1400) + "\u2026";
                }
                TextView thinkTv = text(ctx, combined, 12.5f, theme.FAINT, false);
                thinkTv.setLineSpacing(Theme.dp(ctx, 3), 1.06f);
                thinkTv.setTextIsSelectable(true);
                FlipAnimator.tag(thinkTv, "act_think:" + item.stepIndex);
                LinearLayout.LayoutParams thLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                thLp.bottomMargin = Theme.dp(ctx, 8);
                body.addView(thinkTv, thLp);
            }

            if (hasTools) {
                int idx = 0;
                int groupSeq = 0;
                while (idx < act.steps.size()) {
                    Models.ToolCallItem step = act.steps.get(idx);
                    if (step.isReadOnly && step.media.isEmpty()) {
                        int batchStart = idx;
                        List<Models.ToolCallItem> batch = new ArrayList<>();
                        while (idx < act.steps.size() && act.steps.get(idx).isReadOnly && act.steps.get(idx).media.isEmpty()) {
                            batch.add(act.steps.get(idx));
                            idx++;
                        }
                        if (batch.size() >= 2) {
                            final String expKey = item.stepIndex + ":" + (groupSeq++);
                            final boolean expOpen = expandedExplores.contains(expKey);
                            LinearLayout expRow = new LinearLayout(ctx);
                            expRow.setOrientation(LinearLayout.HORIZONTAL);
                            expRow.setGravity(Gravity.CENTER_VERTICAL);
                            expRow.setPadding(0, Theme.dp(ctx, 3), 0, Theme.dp(ctx, 3));
                            expRow.setClickable(true);
                            Spring.attachPressSpring(expRow, 0.985f);
                            FlipAnimator.tag(expRow, "act_exp_hdr:" + expKey);
                            expRow.setOnClickListener(v -> {
                                if (haptics != null) haptics.tick(v);
                                if (expOpen) expandedExplores.remove(expKey);
                                else expandedExplores.add(expKey);
                                onToggleRefresh.run();
                            });
                            expRow.addView(text(ctx, "Explored " + batch.size() + " files", 12.5f, theme.MUTED, false));
                            ImageView ec = new ImageView(ctx);
                            ec.setImageDrawable(new AgIcons("chevron_right", theme.FAINT)
                                .size(Theme.dp(ctx, 12)));
                            ec.setRotation(expOpen ? 90f : 0f);
                            LinearLayout.LayoutParams ecLp = new LinearLayout.LayoutParams(
                                Theme.dp(ctx, 13), Theme.dp(ctx, 13));
                            ecLp.leftMargin = Theme.dp(ctx, 4);
                            expRow.addView(ec, ecLp);
                            body.addView(expRow);

                            if (expOpen) {
                                LinearLayout sub = new LinearLayout(ctx);
                                sub.setOrientation(LinearLayout.VERTICAL);
                                sub.setPadding(Theme.dp(ctx, 12), 0, 0, Theme.dp(ctx, 4));
                                FlipAnimator.tag(sub, "act_exp_sub:" + expKey);
                                for (int bIdx = 0; bIdx < batch.size(); bIdx++) {
                                    View sr = buildSingleStepRow(ctx, theme, api, convId, batch.get(bIdx),
                                        toolClickListener, stepActionListener, haptics);
                                    FlipAnimator.tag(sr, "act_step:" + item.stepIndex + ":" + batchStart + ":" + bIdx);
                                    sub.addView(sr);
                                }
                                body.addView(sub);
                            }
                        } else {
                            View sr = buildSingleStepRow(ctx, theme, api, convId, batch.get(0),
                                toolClickListener, stepActionListener, haptics);
                            FlipAnimator.tag(sr, "act_step:" + item.stepIndex + ":" + batchStart);
                            body.addView(sr);
                        }
                    } else {
                        View sr = buildSingleStepRow(ctx, theme, api, convId, step,
                            toolClickListener, stepActionListener, haptics);
                        FlipAnimator.tag(sr, "act_step:" + item.stepIndex + ":" + idx);
                        body.addView(sr);
                        idx++;
                    }
                }
            }

            LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trLp.bottomMargin = Theme.dp(ctx, 8);
            wrap.addView(tree, trLp);
        }

        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wLp.bottomMargin = Theme.dp(ctx, 4);
        wrap.setLayoutParams(wLp);
        return wrap;
    }

    static View buildInlineMediaStrip(Context ctx, Theme theme, ApiClient api, String convId,
                                      List<Models.MediaItem> mediaList, int thumbWdp, int thumbHdp,
                                      StepActionListener actionListener, Haptics haptics) {
        if (mediaList == null || mediaList.isEmpty()) return null;
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout strip = new LinearLayout(ctx);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setPadding(0, Theme.dp(ctx, 4), 0, Theme.dp(ctx, 4));

        for (int i = 0; i < mediaList.size(); i++) {
            final Models.MediaItem mi = mediaList.get(i);
            final int idx = i;
            final boolean isVid = mi.isVideo();
            final boolean isAud = !isVid && mi.isAudio();

            FrameLayout tile = new FrameLayout(ctx);
            tile.setBackground(Theme.rect(isVid ? 0xFF0E1015 : theme.SURFACE, theme.BORDER,
                Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
            tile.setClipToOutline(true);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                Theme.dp(ctx, thumbWdp), Theme.dp(ctx, thumbHdp));
            tLp.rightMargin = Theme.dp(ctx, 7);
            tile.setLayoutParams(tLp);

            final ImageView iv = new ImageView(ctx);
            iv.setScaleType(isAud ? ImageView.ScaleType.CENTER : ImageView.ScaleType.CENTER_CROP);
            iv.setImageDrawable(new AgIcons(isVid ? "video" : (isAud ? "audio" : "image"),
                isAud ? theme.GREEN : theme.FAINT).size(Theme.dp(ctx, isAud ? 22 : 18)));
            tile.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            if (isVid) {
                FrameLayout playRing = new FrameLayout(ctx);
                playRing.setBackground(Theme.circle(0xB80A0B0E, 0x66FFFFFF, Math.max(1, Theme.dp(ctx, 1f))));
                ImageView playIc = new ImageView(ctx);
                playIc.setImageDrawable(new AgIcons("play", 0xFFFFFFFF).size(Theme.dp(ctx, 14)));
                playRing.addView(playIc, new FrameLayout.LayoutParams(Theme.dp(ctx, 14), Theme.dp(ctx, 14), Gravity.CENTER));
                tile.addView(playRing, new FrameLayout.LayoutParams(
                    Theme.dp(ctx, 30), Theme.dp(ctx, 30), Gravity.CENTER));

                TextView vidPill = boldText(ctx, "VID", 8.5f, 0xFFF4F4F5);
                vidPill.setPadding(Theme.dp(ctx, 5), Theme.dp(ctx, 1.5f), Theme.dp(ctx, 5), Theme.dp(ctx, 1.5f));
                vidPill.setBackground(Theme.rect(0xC00A0B0E, Color.TRANSPARENT, 0, Theme.dp(ctx, 4)));
                FrameLayout.LayoutParams vLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
                vLp.topMargin = Theme.dp(ctx, 4);
                vLp.rightMargin = Theme.dp(ctx, 4);
                tile.addView(vidPill, vLp);
            } else if (isAud) {
                TextView audPill = boldText(ctx, "AUD", 8.5f, theme.GREEN);
                audPill.setPadding(Theme.dp(ctx, 5), Theme.dp(ctx, 1.5f), Theme.dp(ctx, 5), Theme.dp(ctx, 1.5f));
                audPill.setBackground(Theme.rect(theme.GREEN_BG, Color.TRANSPARENT, 0, Theme.dp(ctx, 4)));
                FrameLayout.LayoutParams aLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
                aLp.topMargin = Theme.dp(ctx, 4);
                aLp.rightMargin = Theme.dp(ctx, 4);
                tile.addView(audPill, aLp);

                TextView fnTv = text(ctx, mi.name, 9.5f, theme.MUTED, false);
                fnTv.setSingleLine(true);
                fnTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                fnTv.setGravity(Gravity.CENTER_HORIZONTAL);
                fnTv.setPadding(Theme.dp(ctx, 4), 0, Theme.dp(ctx, 4), Theme.dp(ctx, 4));
                tile.addView(fnTv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
            }

            tile.setClickable(true);
            Spring.attachPressSpring(tile, 0.96f);
            tile.setOnClickListener(v -> {
                if (haptics != null) haptics.tick(v);
                if (actionListener != null) actionListener.onMediaClick(mediaList, idx);
            });

            strip.addView(tile);

            final String thumbUrl = isVid
                ? ((mi.thumbUrlPath != null && !mi.thumbUrlPath.isEmpty())
                    ? mi.thumbUrlPath
                    : MarkdownRenderer.resolveVideoThumbUrl(convId, !mi.path.isEmpty() ? mi.path : mi.urlPath))
                : (isAud ? "" : ((mi.urlPath != null && !mi.urlPath.isEmpty())
                    ? mi.urlPath
                    : MarkdownRenderer.resolveImageUrl(convId, mi.path)));
            if (api != null && !thumbUrl.isEmpty()) {
                iv.setTag(thumbUrl);
                THUMB_EXEC.execute(() -> {
                    try {
                        Bitmap bmp = api.fetchBitmap(thumbUrl, 360);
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
        hsv.addView(strip);
        return hsv;
    }

    private static View buildSingleStepRow(final Context ctx, Theme theme, ApiClient api, String convId,
                                           final Models.ToolCallItem tc,
                                           final ToolClickListener clickListener,
                                           final StepActionListener stepActionListener,
                                           final Haptics haptics) {
        LinearLayout outer = new LinearLayout(ctx);
        outer.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, Theme.dp(ctx, 3.5f), Theme.dp(ctx, 4), Theme.dp(ctx, 3.5f));
        row.setBackground(Theme.hoverBg(Color.TRANSPARENT, theme.SURFACE_HOVER, Theme.dp(ctx, 6)));
        row.setClickable(true);
        Spring.attachPressSpring(row, 0.985f);
        row.setOnClickListener(v -> {
            if (haptics != null) haptics.tick(v);
            if (clickListener != null) clickListener.onToolClick(tc);
        });

        String verb = (tc.label != null && !tc.label.isEmpty()) ? tc.label : tc.name;
        TextView verbTv = text(ctx, verb, 12.5f, theme.FAINT, false);
        row.addView(verbTv);

        if ("edit".equals(tc.kind) || "write".equals(tc.kind) || "read".equals(tc.kind) || "artifact".equals(tc.kind)) {
            View badge = fileExtensionBadge(ctx, tc.fileName.isEmpty() ? tc.summary : tc.fileName, theme);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.leftMargin = Theme.dp(ctx, 6);
            row.addView(badge, bLp);
        } else {
            String icName = stepKindIcon(tc.kind);
            if (!icName.isEmpty()) {
                ImageView si = new ImageView(ctx);
                si.setImageDrawable(new AgIcons(icName, stepKindIconColor(theme, tc.kind)).size(Theme.dp(ctx, 13)));
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 13), Theme.dp(ctx, 13));
                sLp.leftMargin = Theme.dp(ctx, 6);
                row.addView(si, sLp);
            }
        }

        String target = tc.summary;
        TextView tgtTv = text(ctx, target, 12.5f,
            "edit".equals(tc.kind) || "write".equals(tc.kind) ? theme.INK : theme.MUTED, false);
        tgtTv.setSingleLine(true);
        tgtTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams tgLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tgLp.leftMargin = Theme.dp(ctx, 5);
        row.addView(tgtTv, tgLp);

        if (tc.subagentConvId != null && !tc.subagentConvId.isEmpty() && stepActionListener != null) {
            TextView openSa = text(ctx, "Inspect \u203a", 11.5f, theme.BLUE_TEXT, true);
            openSa.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 2), Theme.dp(ctx, 2), Theme.dp(ctx, 2));
            openSa.setOnClickListener(v -> {
                if (haptics != null) haptics.tick(v);
                stepActionListener.onSubagentClick(tc.subagentConvId, tc.summary);
            });
            row.addView(openSa);
        }
        if (tc.addedLines > 0) {
            TextView addTv = text(ctx, "+" + tc.addedLines, 11.5f, theme.GREEN, true);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.leftMargin = Theme.dp(ctx, 6);
            row.addView(addTv, aLp);
        }
        if (tc.removedLines > 0) {
            TextView remTv = text(ctx, "-" + tc.removedLines, 11.5f, theme.RED, true);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.leftMargin = Theme.dp(ctx, 4);
            row.addView(remTv, rLp);
        }
        if ("RUNNING".equalsIgnoreCase(tc.status)) {
            String liveTxt = "LIVE";
            if (tc.startedMs > 0) {
                int sec = (int) Math.max(0L, (System.currentTimeMillis() - tc.startedMs) / 1000L);
                liveTxt = "LIVE \u00b7 " + Models.formatDuration(sec);
            }
            TextView livePill = text(ctx, liveTxt, 9.5f, theme.GREEN, true);
            if (tc.startedMs > 0) livePill.setTag("live_timer:" + tc.startedMs);
            livePill.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 1.5f), Theme.dp(ctx, 6), Theme.dp(ctx, 1.5f));
            livePill.setBackground(Theme.rect(theme.GREEN_BG, Color.TRANSPARENT, 0, Theme.dp(ctx, 5)));
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.leftMargin = Theme.dp(ctx, 6);
            row.addView(livePill, dLp);
        } else if ("STOPPED".equalsIgnoreCase(tc.status)) {
            ImageView st = new ImageView(ctx);
            st.setImageDrawable(new AgIcons("stop_circle", theme.STOPPED).size(Theme.dp(ctx, 11)));
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 11), Theme.dp(ctx, 11));
            sLp.leftMargin = Theme.dp(ctx, 6);
            row.addView(st, sLp);
        } else if ("WAITING".equalsIgnoreCase(tc.status)) {
            ImageView wi = new ImageView(ctx);
            wi.setImageDrawable(new AgIcons("info", theme.BLUE_TEXT).size(Theme.dp(ctx, 12)));
            LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 12), Theme.dp(ctx, 12));
            wLp.leftMargin = Theme.dp(ctx, 6);
            row.addView(wi, wLp);
        } else if ("DAEMON".equalsIgnoreCase(tc.status)) {
            TextView dmPill = text(ctx, "DAEMON", 9.5f, theme.BLUE_TEXT, true);
            dmPill.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 1.5f), Theme.dp(ctx, 6), Theme.dp(ctx, 1.5f));
            dmPill.setBackground(Theme.rect(theme.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 5)));
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.leftMargin = Theme.dp(ctx, 6);
            row.addView(dmPill, dLp);
        }

        outer.addView(row);

        if (!tc.media.isEmpty()) {
            View strip = buildInlineMediaStrip(ctx, theme, api, convId, tc.media, 76, 56, stepActionListener, haptics);
            if (strip != null) {
                LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                stLp.leftMargin = Theme.dp(ctx, 4);
                stLp.bottomMargin = Theme.dp(ctx, 4);
                outer.addView(strip, stLp);
            }
        }
        return outer;
    }

    private static String stepKindIcon(String kind) {
        if ("browser".equals(kind) || "web_search".equals(kind)) return "globe";
        if ("workflow".equals(kind)) return "workflow";
        if ("command".equals(kind)) return "terminal";
        if ("subagent".equals(kind)) return "subagent";
        if ("search".equals(kind)) return "search";
        if ("image".equals(kind)) return "image";
        if ("question".equals(kind)) return "info";
        return "";
    }

    private static int stepKindIconColor(Theme theme, String kind) {
        if ("browser".equals(kind) || "subagent".equals(kind) || "image".equals(kind) || "question".equals(kind)) {
            return theme.BLUE_TEXT;
        }
        if ("workflow".equals(kind)) return theme.PURPLE;
        return theme.FAINT;
    }

    private static View buildLiveTaskCard(final Context ctx, final Theme theme,
                                        final Models.ToolCallItem tc,
                                        final Models.SubagentItem subagent,
                                        final ToolClickListener clickListener,
                                        final StepActionListener stepActionListener,
                                        final Haptics haptics) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 9), Theme.dp(ctx, 12), Theme.dp(ctx, 9));
        int liveBorder = "RUNNING".equalsIgnoreCase(tc.status) && !"browser".equals(tc.kind) ? theme.GREEN : theme.BLUE;
        card.setBackground(Theme.rect(theme.SURFACE, Theme.withAlpha(liveBorder, 130),
            Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        card.setClickable(true);
        Spring.attachPressSpring(card, 0.985f);
        card.setOnClickListener(v -> {
            if (haptics != null) haptics.tick(v);
            if (tc.subagentConvId != null && !tc.subagentConvId.isEmpty() && stepActionListener != null) {
                stepActionListener.onSubagentClick(tc.subagentConvId, tc.summary);
            } else if (clickListener != null) {
                clickListener.onToolClick(tc);
            }
        });

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        String icName = stepKindIcon(tc.kind);
        if (icName.isEmpty()) icName = "clock";
        int icCol = "browser".equals(tc.kind) ? theme.BLUE_TEXT
            : ("command".equals(tc.kind) ? theme.GREEN : stepKindIconColor(theme, tc.kind));
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(icName, icCol).size(Theme.dp(ctx, 14)));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 14), Theme.dp(ctx, 14));
        iLp.rightMargin = Theme.dp(ctx, 8);
        top.addView(iv, iLp);

        String titleText = (tc.label != null && !tc.label.isEmpty()) ? tc.label : tc.name;
        TextView titleTv = text(ctx, titleText, 13f, theme.INK, true);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(titleTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        boolean isDaemon = "DAEMON".equalsIgnoreCase(tc.status);
        String pillLabel = isDaemon ? "Daemon" : "Live";
        if (!isDaemon && tc.startedMs > 0) {
            int sec = (int) Math.max(0L, (System.currentTimeMillis() - tc.startedMs) / 1000L);
            pillLabel = "Live \u00b7 " + Models.formatDuration(sec);
        }
        int pillFg = isDaemon ? theme.BLUE_TEXT : theme.GREEN;
        int pillBg = isDaemon ? theme.BLUE_SUBTLE : theme.GREEN_BG;
        TextView pill = text(ctx, pillLabel, 10.5f, pillFg, true);
        if (!isDaemon && tc.startedMs > 0) pill.setTag("live_timer:" + tc.startedMs);
        pill.setPadding(Theme.dp(ctx, 7), Theme.dp(ctx, 2), Theme.dp(ctx, 7), Theme.dp(ctx, 2));
        pill.setBackground(Theme.rect(pillBg, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pLp.leftMargin = Theme.dp(ctx, 8);
        top.addView(pill, pLp);

        card.addView(top);

        String detail = "";
        if (subagent != null && subagent.focus != null && !subagent.focus.isEmpty()) {
            detail = subagent.focus;
            if (subagent.stepCount > 0) detail += " (" + subagent.stepCount + " steps)";
        } else if (tc.summary != null && !tc.summary.isEmpty()) {
            detail = tc.summary;
        }
        if (!detail.isEmpty()) {
            TextView dTv = text(ctx, detail, 12f, theme.MUTED, false);
            dTv.setMaxLines(2);
            dTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dLp.topMargin = Theme.dp(ctx, 4);
            card.addView(dTv, dLp);
        }

        String tailPreview = extractTailLines(tc.output, 2);
        if (!tailPreview.isEmpty()) {
            TextView logTv = text(ctx, tailPreview, 11f, theme.FAINT, false);
            logTv.setTypeface(Typeface.MONOSPACE);
            logTv.setMaxLines(2);
            logTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lLp.topMargin = Theme.dp(ctx, 4);
            card.addView(logTv, lLp);
        }

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = Theme.dp(ctx, 7);
        card.setLayoutParams(cLp);
        return card;
    }

    private static String extractTailLines(String text, int maxLines) {
        if (text == null || text.trim().isEmpty()) return "";
        String[] raw = text.split("\\r?\\n");
        List<String> useful = new ArrayList<>();
        for (String line : raw) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (t.startsWith("Tool is running as a background task")) continue;
            if (t.startsWith("Task logs are available at:")) continue;
            if (t.startsWith("YOU MUST TAKE ONE OF THE FOLLOWING")) continue;
            if (t.equals("DO NOTHING ELSE.")) continue;
            useful.add(t);
        }
        if (useful.isEmpty()) return "";
        int start = Math.max(0, useful.size() - maxLines);
        StringBuilder sb = new StringBuilder();
        for (int i = start; i < useful.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(useful.get(i));
        }
        return sb.toString();
    }

    private static int dpPx(Context ctx, int dp) {
        return Theme.dp(ctx, dp);
    }

    static View buildArtifactCard(final Context ctx, Theme theme,
                                  final Models.ArtifactMeta am,
                                  boolean showProceed,
                                  final ArtifactClickListener listener,
                                  final Haptics haptics) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 12), Theme.dp(ctx, 14), Theme.dp(ctx, 12));
        card.setBackground(Theme.rect(theme.SURFACE, theme.BORDER,
            Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        card.setClickable(true);
        Spring.attachPressSpring(card, 0.98f);
        card.setOnClickListener(v -> {
            if (haptics != null) haptics.tick(v);
            if (listener != null) listener.onOpenArtifact(am);
        });

        LinearLayout top = new LinearLayout(ctx);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(top);

        String iconName = "doc";
        int iconCol = theme.INK;
        if ("walkthrough".equals(am.kind)) iconName = "book";
        else if ("image".equals(am.kind)) { iconName = "image"; iconCol = theme.BLUE_TEXT; }
        else if ("video".equals(am.kind)) { iconName = "video"; iconCol = theme.PURPLE; }
        else if ("audio".equals(am.kind)) { iconName = "audio"; iconCol = theme.GREEN; }
        else if ("task".equals(am.kind)) iconName = "check_circle";
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, iconCol).size(Theme.dp(ctx, 16)));
        top.addView(iv, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));

        String title = (am.title != null && !am.title.isEmpty()) ? am.title : am.name;
        TextView titleTv = boldText(ctx, title, 14f, theme.INK);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = Theme.dp(ctx, 8);
        tLp.rightMargin = Theme.dp(ctx, 6);
        top.addView(titleTv, tLp);

        if ("image".equals(am.kind) || "video".equals(am.kind) || "audio".equals(am.kind)
                || "pdf".equals(am.kind) || "plan".equals(am.kind)) {
            String badge = "image".equals(am.kind) ? "IMG"
                : ("video".equals(am.kind) ? "VID"
                : ("audio".equals(am.kind) ? "AUD"
                : ("pdf".equals(am.kind) ? "PDF" : "PLAN")));
            int bFg = "video".equals(am.kind) ? theme.PURPLE
                : ("audio".equals(am.kind) ? theme.GREEN : theme.BLUE_TEXT);
            int bBg = "video".equals(am.kind) ? theme.PURPLE_BG
                : ("audio".equals(am.kind) ? theme.GREEN_BG : theme.BLUE_SUBTLE);
            TextView bTv = boldText(ctx, badge, 10f, bFg);
            bTv.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 2), Theme.dp(ctx, 6), Theme.dp(ctx, 2));
            bTv.setBackground(Theme.rect(bBg, Color.TRANSPARENT, 0, Theme.dp(ctx, 5)));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            bLp.rightMargin = Theme.dp(ctx, 6);
            top.addView(bTv, bLp);
        }

        ImageView chev = new ImageView(ctx);
        chev.setImageDrawable(new AgIcons("chevron_right", theme.FAINT).size(Theme.dp(ctx, 14)));
        top.addView(chev, new LinearLayout.LayoutParams(Theme.dp(ctx, 14), Theme.dp(ctx, 14)));

        if (am.summary != null && !am.summary.isEmpty()) {
            TextView sumTv = text(ctx, am.summary, 13f, theme.MUTED, false);
            sumTv.setMaxLines(2);
            sumTv.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = Theme.dp(ctx, 5);
            card.addView(sumTv, sLp);
        }

        if (showProceed) {
            LinearLayout actions = new LinearLayout(ctx);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.topMargin = Theme.dp(ctx, 10);

            TextView proceedBtn = boldText(ctx, "Proceed", 13f, theme.ON_BLUE);
            proceedBtn.setGravity(Gravity.CENTER);
            proceedBtn.setPadding(Theme.dp(ctx, 18), Theme.dp(ctx, 8), Theme.dp(ctx, 18), Theme.dp(ctx, 8));
            proceedBtn.setBackground(Theme.rect(theme.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
            proceedBtn.setClickable(true);
            Spring.attachPressSpring(proceedBtn, 0.95f);
            proceedBtn.setOnClickListener(v -> {
                if (haptics != null) haptics.confirm(v);
                if (listener != null) listener.onProceedPlan(am);
            });
            actions.addView(proceedBtn);

            TextView reqBtn = text(ctx, "Request Changes", 12.5f, theme.INK, true);
            reqBtn.setGravity(Gravity.CENTER);
            reqBtn.setPadding(Theme.dp(ctx, 14), Theme.dp(ctx, 8), Theme.dp(ctx, 14), Theme.dp(ctx, 8));
            reqBtn.setBackground(Theme.hoverBorderedBg(theme.SURFACE, theme.SURFACE_HOVER,
                theme.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 99)));
            reqBtn.setClickable(true);
            Spring.attachPressSpring(reqBtn, 0.95f);
            reqBtn.setOnClickListener(v -> {
                if (haptics != null) haptics.tick(v);
                if (listener != null) listener.onRequestChangesPlan(am);
            });
            LinearLayout.LayoutParams rqLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rqLp.leftMargin = Theme.dp(ctx, 8);
            actions.addView(reqBtn, rqLp);

            card.addView(actions, aLp);
        }

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = Theme.dp(ctx, 6);
        cLp.bottomMargin = Theme.dp(ctx, 6);
        card.setLayoutParams(cLp);
        return card;
    }

    static View buildFilesChangedBar(Context ctx, Theme theme,
                                     List<Models.FileChangeItem> changes,
                                     final View.OnClickListener onReview,
                                     final Haptics haptics) {
        int totalAdded = 0;
        int totalRemoved = 0;
        for (Models.FileChangeItem fc : changes) {
            totalAdded += fc.added;
            totalRemoved += fc.removed;
        }
        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 9), Theme.dp(ctx, 9), Theme.dp(ctx, 9));
        bar.setBackground(Theme.rect(theme.SURFACE, theme.BORDER,
            Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        bar.setClickable(true);
        Spring.attachPressSpring(bar, 0.985f);
        bar.setOnClickListener(v -> {
            if (haptics != null) haptics.tick(v);
            onReview.onClick(v);
        });

        int count = changes.size();
        String label = count + (count == 1 ? " file changed" : " files changed");
        bar.addView(text(ctx, label, 13f, theme.MUTED, false));

        if (totalAdded > 0) {
            TextView addTv = text(ctx, "+" + totalAdded, 12.5f, theme.GREEN, true);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            aLp.leftMargin = Theme.dp(ctx, 8);
            bar.addView(addTv, aLp);
        }
        if (totalRemoved > 0) {
            TextView remTv = text(ctx, "-" + totalRemoved, 12.5f, theme.RED, true);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.leftMargin = Theme.dp(ctx, 5);
            bar.addView(remTv, rLp);
        }

        ImageView chev = new ImageView(ctx);
        chev.setImageDrawable(new AgIcons("chevron_right", theme.FAINT).size(Theme.dp(ctx, 13)));
        LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 13), Theme.dp(ctx, 13));
        chLp.leftMargin = Theme.dp(ctx, 4);
        bar.addView(chev, chLp);

        bar.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

        LinearLayout reviewBtn = new LinearLayout(ctx);
        reviewBtn.setOrientation(LinearLayout.HORIZONTAL);
        reviewBtn.setGravity(Gravity.CENTER_VERTICAL);
        reviewBtn.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
        reviewBtn.setBackground(Theme.hoverBorderedBg(theme.SURFACE, theme.SURFACE_HOVER,
            theme.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 7)));
        ImageView ri = new ImageView(ctx);
        ri.setImageDrawable(new AgIcons("diff", theme.MUTED).size(Theme.dp(ctx, 13)));
        reviewBtn.addView(ri, new LinearLayout.LayoutParams(Theme.dp(ctx, 13), Theme.dp(ctx, 13)));
        TextView rt = text(ctx, "Review", 12f, theme.INK, true);
        LinearLayout.LayoutParams rtLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rtLp.leftMargin = Theme.dp(ctx, 5);
        reviewBtn.addView(rt, rtLp);
        bar.addView(reviewBtn);

        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = Theme.dp(ctx, 6);
        bLp.bottomMargin = Theme.dp(ctx, 4);
        bar.setLayoutParams(bLp);
        return bar;
    }

    static View buildTurnFooter(final Context ctx, Theme theme, String timestamp, final String copyText,
                                final QuoteClickListener quoteListener, final Haptics haptics) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.RIGHT | Gravity.CENTER_VERTICAL);
        row.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 20));

        String ago = Models.formatIsoAgo(timestamp);
        if (!ago.isEmpty()) {
            TextView tv = text(ctx, ago, 11.5f, theme.FAINT, false);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tLp.rightMargin = Theme.dp(ctx, 8);
            row.addView(tv, tLp);
        }

        if (copyText != null && !copyText.isEmpty() && quoteListener != null) {
            FrameLayout qt = framelessIconBtn(ctx, theme, "quote", theme.FAINT, 15, 28, v -> {
                if (haptics != null) haptics.tick(v);
                String sn = copyText.trim();
                if (sn.length() > 360) sn = sn.substring(0, 360) + "\u2026";
                quoteListener.onQuote("Reply excerpt", sn);
            });
            row.addView(qt);
        }

        if (copyText != null && !copyText.isEmpty()) {
            FrameLayout cp = framelessIconBtn(ctx, theme, "copy", theme.FAINT, 15, 28, v -> {
                if (haptics != null) haptics.tick(v);
                copyText(ctx, copyText);
            });
            row.addView(cp);
        }
        return row;
    }

    static void updateLiveTimers(View root) {
        if (root == null) return;
        Object tag = root.getTag();
        if (tag instanceof String && ((String) tag).startsWith("live_timer:") && root instanceof TextView) {
            try {
                long startedMs = Long.parseLong(((String) tag).substring(11));
                if (startedMs > 0L) {
                    int sec = (int) Math.max(0L, (System.currentTimeMillis() - startedMs) / 1000L);
                    TextView tv = (TextView) root;
                    String cur = tv.getText() != null ? tv.getText().toString() : "";
                    String prefix = cur.startsWith("LIVE") ? "LIVE \u00b7 " : "Live \u00b7 ";
                    tv.setText(prefix + Models.formatDuration(sec));
                }
            } catch (Exception ignored) {}
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                updateLiveTimers(vg.getChildAt(i));
            }
        }
    }

    static void copyText(Context ctx, String txt) {
        ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Antigravity", txt != null ? txt : ""));
            Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show();
        }
    }
}
