package com.cybrdelic.antigravity;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.ReplacementSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Rich native Markdown renderer supporting GitHub alerts, tables, checklists, numbered lists,
 * carousels, inline images, diff highlighting, clickable file badges, and web links.
 */
final class MarkdownRenderer {
    interface RichCallbacks {
        void onImageClick(String urlOrPath, String title);
        void onFileClick(String pathOrUrl, String title);
        void onLinkClick(String url);
    }

    private static final Pattern RX_LINK_OR_IMG = Pattern.compile("(!?)\\[([^\\]]*)\\]\\(([^)]+)\\)");
    private static final Pattern RX_BARE_URL = Pattern.compile("https?://[^\\s<>)\"]+[^\\s<>)\".,!?:;']");
    private static final Pattern RX_NUMBERED = Pattern.compile("^(\\d+)\\.\\s+(.*)$");
    private static final Pattern RX_CHECKBOX = Pattern.compile("^[-*]\\s+\\[([ xX])\\]\\s+(.*)$");

    private static final ExecutorService IMG_EXEC = Executors.newFixedThreadPool(5);
    private static final Handler MAIN_HANDLER = new Handler(Looper.getMainLooper());

    private MarkdownRenderer() {}

    static void renderInto(final Context ctx, LinearLayout target, String markdown,
                           Theme theme, float density, final Haptics haptics) {
        renderInto(ctx, target, null, null, markdown, theme, density, haptics, null);
    }

    static void renderInto(final Context ctx, LinearLayout target, String convId, ApiClient api,
                           String markdown, Theme theme, float density, final Haptics haptics,
                           RichCallbacks callbacks) {
        target.removeAllViews();
        if (markdown == null || markdown.trim().isEmpty()) return;

        String[] lines = markdown.replace("\r\n", "\n").split("\n", -1);
        StringBuilder proseBuf = new StringBuilder();
        StringBuilder codeBuf = new StringBuilder();
        StringBuilder carouselBuf = new StringBuilder();
        boolean inCode = false;
        boolean inCarousel = false;
        String codeLang = "";

        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            String t = line.trim();

            if (!inCode && !inCarousel && t.startsWith("````") && t.toLowerCase(Locale.US).contains("carousel")) {
                flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                proseBuf.setLength(0);
                inCarousel = true;
                carouselBuf.setLength(0);
                continue;
            }
            if (inCarousel) {
                if (t.startsWith("````")) {
                    addCarousel(ctx, target, convId, api, carouselBuf.toString(), theme, density, haptics, callbacks);
                    inCarousel = false;
                    carouselBuf.setLength(0);
                } else {
                    if (carouselBuf.length() > 0) carouselBuf.append('\n');
                    carouselBuf.append(line);
                }
                continue;
            }

            if (t.startsWith("```")) {
                if (!inCode) {
                    flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                    proseBuf.setLength(0);
                    inCode = true;
                    codeLang = t.substring(3).trim();
                    codeBuf.setLength(0);
                } else {
                    addCodeBlock(ctx, target, codeLang, codeBuf.toString(), theme, density, haptics);
                    inCode = false;
                    codeLang = "";
                    codeBuf.setLength(0);
                }
                continue;
            }
            if (inCode) {
                if (codeBuf.length() > 0) codeBuf.append('\n');
                codeBuf.append(line);
                continue;
            }

            // Standalone or inline markdown media embeds ![alt](src) and video/audio links [label](video/audio)
            Matcher inlineImgM = RX_LINK_OR_IMG.matcher(line);
            if (inlineImgM.find()) {
                int segStart = 0;
                boolean emittedAnyImg = false;
                do {
                    boolean isBang = "!".equals(inlineImgM.group(1));
                    String altText = inlineImgM.group(2);
                    String mediaSrc = inlineImgM.group(3);
                    if (!isBang && !looksLikeVideo(mediaSrc) && !looksLikeAudio(mediaSrc)) continue;
                    int backticksBefore = 0;
                    for (int k = 0; k < inlineImgM.start(); k++) {
                        if (line.charAt(k) == '`') backticksBefore++;
                    }
                    if ((backticksBefore & 1) == 1) continue;
                    String beforeSeg = line.substring(segStart, inlineImgM.start()).trim();
                    if ("-".equals(beforeSeg) || "*".equals(beforeSeg)) beforeSeg = "";
                    if (!beforeSeg.isEmpty()) {
                        if (proseBuf.length() > 0) proseBuf.append('\n');
                        proseBuf.append(beforeSeg);
                    }
                    flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                    proseBuf.setLength(0);
                    if (looksLikeVideo(mediaSrc)) {
                        addVideoCard(ctx, target, convId, api, altText, mediaSrc, theme, density, haptics, callbacks, false);
                    } else if (looksLikeAudio(mediaSrc)) {
                        addAudioCard(ctx, target, convId, altText, mediaSrc, theme, density, haptics, callbacks);
                    } else {
                        addImageCard(ctx, target, convId, api, altText, mediaSrc, theme, density, haptics, callbacks, false);
                    }
                    segStart = inlineImgM.end();
                    emittedAnyImg = true;
                } while (inlineImgM.find());
                if (emittedAnyImg) {
                    String afterSeg = line.substring(segStart).trim();
                    if (!afterSeg.isEmpty()) {
                        if (proseBuf.length() > 0) proseBuf.append('\n');
                        proseBuf.append(afterSeg);
                    }
                    continue;
                }
            }

            Matcher imgM = RX_LINK_OR_IMG.matcher(t);
            if (imgM.matches()) {
                boolean isBang = "!".equals(imgM.group(1));
                String altOrLabel = imgM.group(2);
                String mediaSrc = imgM.group(3);
                if (looksLikeVideo(mediaSrc)) {
                    flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                    proseBuf.setLength(0);
                    addVideoCard(ctx, target, convId, api, altOrLabel, mediaSrc, theme, density, haptics, callbacks, false);
                    continue;
                } else if (looksLikeAudio(mediaSrc)) {
                    flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                    proseBuf.setLength(0);
                    addAudioCard(ctx, target, convId, altOrLabel, mediaSrc, theme, density, haptics, callbacks);
                    continue;
                } else if (isBang) {
                    flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                    proseBuf.setLength(0);
                    addImageCard(ctx, target, convId, api, altOrLabel, mediaSrc, theme, density, haptics, callbacks, false);
                    continue;
                }
            }

            // Blockquote or GitHub Alert group (> ...)
            if (t.startsWith(">") && (t.length() == 1 || t.charAt(1) == ' ')) {
                flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                proseBuf.setLength(0);
                List<String> quoteLines = new ArrayList<>();
                quoteLines.add(t.length() > 1 ? t.substring(1).trim() : "");
                while (i + 1 < lines.length) {
                    String nextT = lines[i + 1].trim();
                    if (nextT.startsWith(">") && (nextT.length() == 1 || nextT.charAt(1) == ' ')) {
                        quoteLines.add(nextT.length() > 1 ? nextT.substring(1).trim() : "");
                        i++;
                    } else {
                        break;
                    }
                }
                addBlockquoteOrAlert(ctx, target, convId, quoteLines, theme, density, callbacks);
                continue;
            }

            // Markdown table block
            if (t.startsWith("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1].trim())) {
                flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                proseBuf.setLength(0);
                List<String> tableLines = new ArrayList<>();
                tableLines.add(t);
                tableLines.add(lines[i + 1].trim());
                i += 2;
                while (i < lines.length && lines[i].trim().startsWith("|")) {
                    tableLines.add(lines[i].trim());
                    i++;
                }
                i--;
                addTable(ctx, target, convId, tableLines, theme, density, callbacks);
                continue;
            }

            // Horizontal rule
            if ("---".equals(t) || "***".equals(t) || "___".equals(t)) {
                flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
                proseBuf.setLength(0);
                View hr = new View(ctx);
                hr.setBackgroundColor(theme.BORDER);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(density, 1f)));
                lp.topMargin = dp(density, 8);
                lp.bottomMargin = dp(density, 10);
                target.addView(hr, lp);
                continue;
            }

            if (proseBuf.length() > 0) proseBuf.append('\n');
            proseBuf.append(line);
        }

        if (inCarousel && carouselBuf.length() > 0) {
            addCarousel(ctx, target, convId, api, carouselBuf.toString(), theme, density, haptics, callbacks);
        } else if (inCode && codeBuf.length() > 0) {
            addCodeBlock(ctx, target, codeLang, codeBuf.toString(), theme, density, haptics);
        } else if (proseBuf.length() > 0) {
            flushProse(ctx, target, convId, api, proseBuf.toString(), theme, density, callbacks);
        }
    }

    private static void addCarousel(Context ctx, LinearLayout target, String convId, ApiClient api,
                                    String raw, Theme theme, float density, Haptics haptics,
                                    RichCallbacks callbacks) {
        String[] slides = raw.split("<!--\\s*slide\\s*-->");
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout strip = new LinearLayout(ctx);
        strip.setOrientation(LinearLayout.HORIZONTAL);

        for (int i = 0; i < slides.length; i++) {
            String slideMd = slides[i].trim();
            if (slideMd.isEmpty()) continue;
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(density, 12), dp(density, 10), dp(density, 12), dp(density, 10));
            card.setBackground(Theme.rect(theme.SURFACE_ALT, theme.BORDER, Math.max(1, dp(density, 1f)), dp(density, 12)));
            LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(dp(density, 270), ViewGroup.LayoutParams.WRAP_CONTENT);
            cLp.rightMargin = dp(density, 10);
            card.setLayoutParams(cLp);

            LinearLayout body = new LinearLayout(ctx);
            body.setOrientation(LinearLayout.VERTICAL);
            renderInto(ctx, body, convId, api, slideMd, theme, density, haptics, callbacks);
            card.addView(body);
            strip.addView(card);
        }
        hsv.addView(strip);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(density, 4);
        lp.bottomMargin = dp(density, 10);
        target.addView(hsv, lp);
    }

    private static void addImageCard(Context ctx, LinearLayout target, String convId, ApiClient api,
                                     String alt, String src, Theme theme, float density, Haptics haptics,
                                     RichCallbacks callbacks, boolean compact) {
        final String resolvedUrl = resolveImageUrl(convId, src);
        final String title = (alt != null && !alt.trim().isEmpty()) ? alt.trim() : basename(src);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Theme.rect(theme.SURFACE_ALT, theme.BORDER, Math.max(1, dp(density, 1f)), dp(density, 10)));
        card.setClipToOutline(true);

        final FrameLayout imgWrap = new FrameLayout(ctx);
        imgWrap.setBackgroundColor(theme.SURFACE);
        int phH = dp(density, compact ? 130 : 180);
        LinearLayout.LayoutParams iwLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, phH);

        final ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setVisibility(View.GONE);
        imgWrap.addView(iv, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final LinearLayout placeholder = new LinearLayout(ctx);
        placeholder.setOrientation(LinearLayout.HORIZONTAL);
        placeholder.setGravity(Gravity.CENTER);
        ImageView phIcon = new ImageView(ctx);
        phIcon.setImageDrawable(new AgIcons("image", theme.MUTED).size(dp(density, 20)));
        placeholder.addView(phIcon);
        final TextView phText = new TextView(ctx);
        phText.setText(api != null ? "  Loading image\u2026" : "  " + title);
        phText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        phText.setTextColor(theme.MUTED);
        placeholder.addView(phText);
        imgWrap.addView(placeholder, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        card.addView(imgWrap, iwLp);

        if (title != null && !title.isEmpty()) {
            TextView cap = new TextView(ctx);
            cap.setText(title);
            cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            cap.setTextColor(theme.MUTED);
            cap.setMaxLines(2);
            cap.setEllipsize(TextUtils.TruncateAt.END);
            cap.setPadding(dp(density, 10), dp(density, 6), dp(density, 10), dp(density, 7));
            card.addView(cap);
        }

        if (callbacks != null && !resolvedUrl.isEmpty()) {
            card.setOnClickListener(v -> {
                if (haptics != null) haptics.tick(v);
                callbacks.onImageClick(resolvedUrl, title);
            });
        }

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(density, 4);
        cLp.bottomMargin = dp(density, 8);
        target.addView(card, cLp);

        if (api != null && !resolvedUrl.isEmpty()) {
            IMG_EXEC.execute(() -> {
                try {
                    Bitmap bmp = api.fetchBitmap(resolvedUrl, 1080);
                    MAIN_HANDLER.post(() -> {
                        placeholder.setVisibility(View.GONE);
                        iv.setAlpha(0f);
                        iv.setVisibility(View.VISIBLE);
                        iv.setImageBitmap(bmp);
                        Spring.springAlpha(iv, 1f, 640f, 34f, null);
                        float ratio = bmp.getHeight() / (float) Math.max(1, bmp.getWidth());
                        int targetH = Math.min(dp(density, compact ? 200 : 280), Math.max(dp(density, 110), Math.round(dp(density, 320) * ratio)));
                        Spring.springHeight(imgWrap, targetH, 560f, 34f, null);
                    });
                } catch (Exception e) {
                    MAIN_HANDLER.post(() -> phText.setText("  Tap to preview " + title));
                }
            });
        }
    }

    private static void addVideoCard(Context ctx, LinearLayout target, String convId, ApiClient api,
                                     String alt, String src, Theme theme, float density, Haptics haptics,
                                     RichCallbacks callbacks, boolean compact) {
        final String resolvedUrl = resolveImageUrl(convId, src);
        final String thumbUrl = resolveVideoThumbUrl(convId, src);
        final String title = (alt != null && !alt.trim().isEmpty()) ? alt.trim() : basename(src);
        String ext = extUpper(src, "VID");

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Theme.rect(theme.SURFACE_ALT, theme.BORDER, Math.max(1, dp(density, 1f)), dp(density, 10)));
        card.setClipToOutline(true);

        final FrameLayout stage = new FrameLayout(ctx);
        stage.setBackgroundColor(0xFF0E1015);
        int phH = dp(density, compact ? 136 : 188);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, phH);

        final ImageView iv = new ImageView(ctx);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setVisibility(View.GONE);
        stage.addView(iv, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final ImageView fallbackIcon = new ImageView(ctx);
        fallbackIcon.setImageDrawable(new AgIcons("video", Theme.withAlpha(theme.MUTED, 140)).size(dp(density, 34)));
        stage.addView(fallbackIcon, new FrameLayout.LayoutParams(
            dp(density, 34), dp(density, 34), Gravity.CENTER));

        // Centered translucent Play button
        FrameLayout playRing = new FrameLayout(ctx);
        playRing.setBackground(Theme.circle(0xB80A0B0E, 0x66FFFFFF, Math.max(1, dp(density, 1f))));
        ImageView playIv = new ImageView(ctx);
        playIv.setImageDrawable(new AgIcons("play", 0xFFFFFFFF).size(dp(density, 20)));
        playRing.addView(playIv, new FrameLayout.LayoutParams(dp(density, 20), dp(density, 20), Gravity.CENTER));
        stage.addView(playRing, new FrameLayout.LayoutParams(
            dp(density, 48), dp(density, 48), Gravity.CENTER));

        // Top-right format pill
        TextView badge = new TextView(ctx);
        badge.setText(ext);
        badge.setTextColor(0xFFF4F4F5);
        badge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f);
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setPadding(dp(density, 7), dp(density, 3), dp(density, 7), dp(density, 3));
        badge.setBackground(Theme.rect(0xC00A0B0E, 0x44FFFFFF, Math.max(1, dp(density, 0.8f)), dp(density, 6)));
        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END);
        bLp.topMargin = dp(density, 8);
        bLp.rightMargin = dp(density, 8);
        stage.addView(badge, bLp);

        card.addView(stage, stLp);

        LinearLayout capRow = new LinearLayout(ctx);
        capRow.setOrientation(LinearLayout.HORIZONTAL);
        capRow.setGravity(Gravity.CENTER_VERTICAL);
        capRow.setPadding(dp(density, 10), dp(density, 7), dp(density, 10), dp(density, 8));
        ImageView vIc = new ImageView(ctx);
        vIc.setImageDrawable(new AgIcons("video", theme.PURPLE).size(dp(density, 14)));
        capRow.addView(vIc, new LinearLayout.LayoutParams(dp(density, 14), dp(density, 14)));
        TextView cap = new TextView(ctx);
        cap.setText(title);
        cap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        cap.setTextColor(theme.INK);
        cap.setMaxLines(1);
        cap.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cpLp.leftMargin = dp(density, 7);
        capRow.addView(cap, cpLp);
        TextView tapHint = new TextView(ctx);
        tapHint.setText("Play");
        tapHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tapHint.setTypeface(Typeface.DEFAULT_BOLD);
        tapHint.setTextColor(theme.BLUE_TEXT);
        capRow.addView(tapHint);
        card.addView(capRow);

        if (callbacks != null && !resolvedUrl.isEmpty()) {
            card.setClickable(true);
            Spring.attachPressSpring(card, 0.985f);
            card.setOnClickListener(v -> {
                if (haptics != null) haptics.tick(v);
                callbacks.onImageClick(resolvedUrl, title);
            });
        }

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(density, 4);
        cLp.bottomMargin = dp(density, 8);
        target.addView(card, cLp);

        if (api != null && !thumbUrl.isEmpty()) {
            IMG_EXEC.execute(() -> {
                try {
                    Bitmap bmp = api.fetchBitmap(thumbUrl, 720);
                    MAIN_HANDLER.post(() -> {
                        fallbackIcon.setVisibility(View.GONE);
                        iv.setAlpha(0f);
                        iv.setVisibility(View.VISIBLE);
                        iv.setImageBitmap(bmp);
                        Spring.springAlpha(iv, 1f, 640f, 34f, null);
                    });
                } catch (Exception ignored) {}
            });
        }
    }

    private static void addAudioCard(Context ctx, LinearLayout target, String convId,
                                     String alt, String src, Theme theme, float density, Haptics haptics,
                                     RichCallbacks callbacks) {
        final String resolvedUrl = resolveImageUrl(convId, src);
        final String title = (alt != null && !alt.trim().isEmpty()) ? alt.trim() : basename(src);
        String ext = extUpper(src, "AUD");

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(density, 12), dp(density, 10), dp(density, 12), dp(density, 10));
        card.setBackground(Theme.rect(theme.SURFACE_ALT, theme.BORDER, Math.max(1, dp(density, 1f)), dp(density, 10)));

        FrameLayout playDot = new FrameLayout(ctx);
        playDot.setBackground(Theme.circle(theme.BLUE_SUBTLE, Theme.withAlpha(theme.BLUE, 120), Math.max(1, dp(density, 1f))));
        ImageView playIv = new ImageView(ctx);
        playIv.setImageDrawable(new AgIcons("play", theme.BLUE_TEXT).size(dp(density, 16)));
        playDot.addView(playIv, new FrameLayout.LayoutParams(dp(density, 16), dp(density, 16), Gravity.CENTER));
        card.addView(playDot, new LinearLayout.LayoutParams(dp(density, 36), dp(density, 36)));

        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colLp.leftMargin = dp(density, 10);
        colLp.rightMargin = dp(density, 8);
        col.setLayoutParams(colLp);

        TextView tTv = new TextView(ctx);
        tTv.setText(title);
        tTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
        tTv.setTypeface(Typeface.DEFAULT_BOLD);
        tTv.setTextColor(theme.INK);
        tTv.setSingleLine(true);
        tTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        col.addView(tTv);

        TextView sTv = new TextView(ctx);
        sTv.setText("AUDIO \u00b7 " + ext);
        sTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        sTv.setTextColor(theme.MUTED);
        col.addView(sTv);
        card.addView(col);

        ImageView eqIv = new ImageView(ctx);
        eqIv.setImageDrawable(new AgIcons("audio", theme.GREEN).size(dp(density, 18)));
        card.addView(eqIv, new LinearLayout.LayoutParams(dp(density, 18), dp(density, 18)));

        if (callbacks != null && !resolvedUrl.isEmpty()) {
            card.setClickable(true);
            Spring.attachPressSpring(card, 0.985f);
            card.setOnClickListener(v -> {
                if (haptics != null) haptics.tick(v);
                callbacks.onImageClick(resolvedUrl, title);
            });
        }

        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.topMargin = dp(density, 4);
        cLp.bottomMargin = dp(density, 8);
        target.addView(card, cLp);
    }

    private static String extUpper(String path, String fallback) {
        String low = Models.extractExtPath(path);
        int dot = low.lastIndexOf('.');
        if (dot >= 0 && dot + 1 < low.length()) {
            String ext = low.substring(dot + 1).toUpperCase(Locale.US);
            if (!ext.isEmpty() && ext.length() <= 5) return ext;
        }
        return fallback;
    }

    private static void addBlockquoteOrAlert(Context ctx, LinearLayout target, String convId,
                                             List<String> lines, Theme theme, float density,
                                             RichCallbacks callbacks) {
        if (lines.isEmpty()) return;
        String first = lines.get(0).trim();
        String alertType = null;
        String firstRest = first;
        if (first.startsWith("[!")) {
            int close = first.indexOf(']');
            if (close > 2) {
                String tag = first.substring(2, close).trim().toUpperCase(Locale.US);
                if ("NOTE".equals(tag) || "TIP".equals(tag) || "IMPORTANT".equals(tag)
                        || "WARNING".equals(tag) || "CAUTION".equals(tag)) {
                    alertType = tag;
                    firstRest = first.substring(close + 1).trim();
                }
            }
        }

        if (alertType != null) {
            int accent = theme.BLUE_TEXT;
            int bg = theme.BLUE_SUBTLE;
            String icon = "info";
            String label = "Note";
            if ("TIP".equals(alertType)) {
                accent = theme.GREEN;
                bg = theme.GREEN_BG;
                icon = "spark";
                label = "Tip";
            } else if ("IMPORTANT".equals(alertType)) {
                accent = theme.PURPLE;
                bg = theme.PURPLE_BG;
                icon = "info";
                label = "Important";
            } else if ("WARNING".equals(alertType)) {
                accent = theme.AMBER;
                bg = theme.AMBER_BG;
                icon = "warning";
                label = "Warning";
            } else if ("CAUTION".equals(alertType)) {
                accent = theme.RED;
                bg = theme.RED_BG;
                icon = "warning";
                label = "Caution";
            }

            LinearLayout box = new LinearLayout(ctx);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setBackground(Theme.rect(bg, theme.BORDER_SUBTLE, Math.max(1, dp(density, 1f)), dp(density, 10)));
            box.setPadding(0, dp(density, 8), dp(density, 12), dp(density, 9));

            View bar = new View(ctx);
            bar.setBackgroundColor(accent);
            box.addView(bar, new LinearLayout.LayoutParams(dp(density, 3.5f), ViewGroup.LayoutParams.MATCH_PARENT));

            LinearLayout content = new LinearLayout(ctx);
            content.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.leftMargin = dp(density, 10);
            content.setLayoutParams(clp);

            LinearLayout hdr = new LinearLayout(ctx);
            hdr.setOrientation(LinearLayout.HORIZONTAL);
            hdr.setGravity(Gravity.CENTER_VERTICAL);
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(new AgIcons(icon, accent).size(dp(density, 14)));
            hdr.addView(iv);
            TextView lblTv = new TextView(ctx);
            lblTv.setText("  " + label);
            lblTv.setTextColor(accent);
            lblTv.setTypeface(null, Typeface.BOLD);
            lblTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            hdr.addView(lblTv);
            content.addView(hdr);

            SpannableStringBuilder ssb = new SpannableStringBuilder();
            if (!firstRest.isEmpty()) appendInline(ssb, convId, firstRest, theme, callbacks);
            for (int i = 1; i < lines.size(); i++) {
                String l = lines.get(i);
                if (l.isEmpty()) continue;
                if (ssb.length() > 0) ssb.append('\n');
                appendInline(ssb, convId, l, theme, callbacks);
            }
            if (ssb.length() > 0) {
                TextView bodyTv = new TextView(ctx);
                bodyTv.setTextColor(theme.INK);
                bodyTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f);
                bodyTv.setLineSpacing(dp(density, 3.5f), 1.08f);
                bodyTv.setPadding(0, dp(density, 4), 0, 0);
                setLinksAndSelectable(bodyTv, ssb);
                content.addView(bodyTv);
            }
            box.addView(content);

            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(density, 4);
            lp.bottomMargin = dp(density, 8);
            target.addView(box, lp);
            return;
        }

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(density, 2), 0, dp(density, 2));

        View bar = new View(ctx);
        bar.setBackgroundColor(theme.BORDER);
        row.addView(bar, new LinearLayout.LayoutParams(dp(density, 2.5f), ViewGroup.LayoutParams.MATCH_PARENT));

        SpannableStringBuilder ssb = new SpannableStringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) ssb.append('\n');
            appendInline(ssb, convId, lines.get(i), theme, callbacks);
        }
        TextView tv = new TextView(ctx);
        tv.setTextColor(theme.MUTED);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setLineSpacing(dp(density, 4), 1.08f);
        setLinksAndSelectable(tv, ssb);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(density, 10);
        row.addView(tv, tLp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(density, 4);
        lp.bottomMargin = dp(density, 6);
        target.addView(row, lp);
    }

    private static boolean isTableSeparator(String line) {
        if (!line.contains("|")) return false;
        String stripped = line.replace("|", "").replace("-", "").replace(":", "").trim();
        return stripped.isEmpty() && line.contains("---");
    }

    private static List<String> splitTableRow(String line) {
        String s = line.trim();
        if (s.startsWith("|")) s = s.substring(1);
        if (s.endsWith("|")) s = s.substring(0, s.length() - 1);
        String[] parts = s.split("\\|", -1);
        List<String> cells = new ArrayList<>();
        for (String p : parts) cells.add(p.trim());
        return cells;
    }

    private static void addTable(Context ctx, LinearLayout target, String convId, List<String> lines,
                                 Theme theme, float density, RichCallbacks callbacks) {
        if (lines.size() < 2) return;
        List<String> headers = splitTableRow(lines.get(0));
        int cols = headers.size();
        if (cols == 0) return;

        List<List<String>> rows = new ArrayList<>();
        for (int i = 2; i < lines.size(); i++) {
            List<String> r = splitTableRow(lines.get(i));
            while (r.size() < cols) r.add("");
            rows.add(r);
        }

        // Compute rough column widths (capped so tables stay readable)
        int[] colWidthsPx = new int[cols];
        for (int c = 0; c < cols; c++) {
            int maxChars = headers.get(c).length();
            for (List<String> r : rows) {
                maxChars = Math.max(maxChars, r.get(c).length());
            }
            colWidthsPx[c] = dp(density, Math.min(240, Math.max(78, maxChars * 8 + 24)));
        }

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);

        LinearLayout table = new LinearLayout(ctx);
        table.setOrientation(LinearLayout.VERTICAL);
        table.setBackground(Theme.rect(theme.BG, theme.BORDER, Math.max(1, dp(density, 1f)), dp(density, 10)));
        table.setClipToOutline(true);

        // Header row
        LinearLayout hdrRow = new LinearLayout(ctx);
        hdrRow.setOrientation(LinearLayout.HORIZONTAL);
        hdrRow.setBackgroundColor(theme.SURFACE_ALT);
        for (int c = 0; c < cols; c++) {
            TextView tv = new TextView(ctx);
            SpannableStringBuilder ssb = new SpannableStringBuilder();
            appendInline(ssb, convId, headers.get(c), theme, callbacks);
            tv.setText(ssb);
            tv.setTypeface(null, Typeface.BOLD);
            tv.setTextColor(theme.INK);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            tv.setPadding(dp(density, 10), dp(density, 8), dp(density, 10), dp(density, 8));
            hdrRow.addView(tv, new LinearLayout.LayoutParams(colWidthsPx[c], ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        table.addView(hdrRow);

        for (int r = 0; r < rows.size(); r++) {
            View div = new View(ctx);
            div.setBackgroundColor(theme.BORDER_SUBTLE);
            table.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(density, 1f))));

            LinearLayout dataRow = new LinearLayout(ctx);
            dataRow.setOrientation(LinearLayout.HORIZONTAL);
            List<String> cells = rows.get(r);
            for (int c = 0; c < cols; c++) {
                TextView tv = new TextView(ctx);
                SpannableStringBuilder ssb = new SpannableStringBuilder();
                appendInline(ssb, convId, cells.get(c), theme, callbacks);
                tv.setTextColor(theme.INK);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                tv.setPadding(dp(density, 10), dp(density, 7), dp(density, 10), dp(density, 7));
                setLinksAndSelectable(tv, ssb);
                dataRow.addView(tv, new LinearLayout.LayoutParams(colWidthsPx[c], ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            table.addView(dataRow);
        }

        hsv.addView(table);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(density, 4);
        lp.bottomMargin = dp(density, 10);
        target.addView(hsv, lp);
    }

    private static void flushProse(Context ctx, LinearLayout target, String convId, ApiClient api,
                                   String text, Theme theme, float density, RichCallbacks callbacks) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) return;

        SpannableStringBuilder ssb = new SpannableStringBuilder();
        String[] rawLines = trimmed.split("\n", -1);

        for (int idx = 0; idx < rawLines.length; idx++) {
            String raw = rawLines[idx];
            String t = raw.trim();

            Matcher cbM = RX_CHECKBOX.matcher(t);
            if (cbM.matches()) {
                if (ssb.length() > 0) {
                    emitProseTv(ctx, target, ssb, theme, density);
                    ssb.clear();
                }
                boolean checked = !" ".equals(cbM.group(1));
                addChecklistLine(ctx, target, convId, checked, cbM.group(2), theme, density, callbacks);
                continue;
            }

            if (ssb.length() > 0) ssb.append('\n');

            if (t.startsWith("#### ") || t.startsWith("### ") || t.startsWith("## ") || t.startsWith("# ")) {
                int lvl = t.startsWith("#### ") ? 4 : (t.startsWith("### ") ? 3 : (t.startsWith("## ") ? 2 : 1));
                String heading = t.substring(lvl + 1).trim();
                int start = ssb.length();
                appendInline(ssb, convId, heading, theme, callbacks);
                ssb.setSpan(new StyleSpan(Typeface.BOLD), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                float rel = lvl == 1 ? 1.18f : (lvl == 2 ? 1.10f : (lvl == 3 ? 1.04f : 1.01f));
                ssb.setSpan(new RelativeSizeSpan(rel), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new ForegroundColorSpan(theme.INK), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (t.startsWith("- ") || t.startsWith("* ")) {
                int indentSpaces = 0;
                while (indentSpaces < raw.length() && raw.charAt(indentSpaces) == ' ') indentSpaces++;
                String pad = indentSpaces >= 2 ? "    " : "";
                ssb.append(pad).append("\u2022  ");
                appendInline(ssb, convId, t.substring(2).trim(), theme, callbacks);
            } else {
                Matcher numM = RX_NUMBERED.matcher(t);
                if (numM.matches()) {
                    int indentSpaces = 0;
                    while (indentSpaces < raw.length() && raw.charAt(indentSpaces) == ' ') indentSpaces++;
                    String pad = indentSpaces >= 2 ? "    " : "";
                    int nStart = ssb.length();
                    ssb.append(pad).append(numM.group(1)).append(".  ");
                    ssb.setSpan(new ForegroundColorSpan(theme.MUTED), nStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    appendInline(ssb, convId, numM.group(2).trim(), theme, callbacks);
                } else {
                    appendInline(ssb, convId, raw, theme, callbacks);
                }
            }
        }

        if (ssb.length() > 0) {
            emitProseTv(ctx, target, ssb, theme, density);
        }
    }

    private static void emitProseTv(Context ctx, LinearLayout target, SpannableStringBuilder ssb, Theme theme, float density) {
        TextView tv = new TextView(ctx);
        tv.setTextColor(theme.INK);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f);
        tv.setLineSpacing(dp(density, 4.5f), 1.12f);
        setLinksAndSelectable(tv, new SpannableStringBuilder(ssb));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(density, 8);
        target.addView(tv, lp);
    }

    private static void addChecklistLine(Context ctx, LinearLayout target, String convId, boolean checked,
                                         String text, Theme theme, float density, RichCallbacks callbacks) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(dp(density, 2), dp(density, 3), 0, dp(density, 3));

        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(checked ? "check_circle" : "circle_outline",
            checked ? theme.GREEN : theme.FAINT).size(dp(density, 16)));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(density, 18), dp(density, 18));
        iLp.topMargin = dp(density, 2);
        row.addView(iv, iLp);

        SpannableStringBuilder ssb = new SpannableStringBuilder();
        appendInline(ssb, convId, text, theme, callbacks);
        if (checked) {
            ssb.setSpan(new ForegroundColorSpan(theme.MUTED), 0, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        TextView tv = new TextView(ctx);
        tv.setTextColor(checked ? theme.MUTED : theme.INK);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f);
        tv.setLineSpacing(dp(density, 3.5f), 1.08f);
        setLinksAndSelectable(tv, ssb);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(density, 8);
        row.addView(tv, tLp);
        target.addView(row);
    }

    static void appendInline(SpannableStringBuilder ssb, String raw, Theme theme) {
        appendInline(ssb, null, raw, theme, null);
    }

    static void appendInline(SpannableStringBuilder ssb, String convId, String raw, Theme theme, RichCallbacks callbacks) {
        if (raw == null || raw.isEmpty()) return;

        // First tokenize markdown links/images so brackets inside code don't get confused? Simple left-to-right scan handles backticks first!
        int i = 0;
        int n = raw.length();
        while (i < n) {
            char c = raw.charAt(i);

            // Inline code span `...`
            if (c == '`') {
                int end = raw.indexOf('`', i + 1);
                if (end > i + 1) {
                    String inner = raw.substring(i + 1, end);
                    String extTag = detectFileBadge(inner);
                    if (extTag != null) {
                        int fStart = ssb.length();
                        appendFileBadgeSpan(ssb, extTag, inner, theme);
                        if (callbacks != null && looksLikeLocalPath(inner)) {
                            attachActionSpan(ssb, fStart, ssb.length(), false, theme.INK, () -> callbacks.onFileClick(inner, inner));
                        }
                    } else if (inner.length() <= 34) {
                        int start = ssb.length();
                        ssb.append(inner);
                        int fill = Theme.withAlpha(theme.SURFACE_HOVER, theme.lightMode ? 185 : 210);
                        int stroke = Theme.withAlpha(theme.BORDER, 110);
                        ssb.setSpan(new RoundedCodeSpan(fill, stroke, theme.INK), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    } else {
                        int start = ssb.length();
                        ssb.append("\u200A").append(inner).append("\u200A");
                        ssb.setSpan(new TypefaceSpan("monospace"), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        ssb.setSpan(new BackgroundColorSpan(Theme.withAlpha(theme.SURFACE_HOVER, 130)), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        ssb.setSpan(new ForegroundColorSpan(theme.INK), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        ssb.setSpan(new RelativeSizeSpan(0.86f), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = end + 1;
                    continue;
                }
            }

            // Markdown link [label](target) or inline image ![alt](target)
            if (c == '[' || (c == '!' && i + 1 < n && raw.charAt(i + 1) == '[')) {
                boolean isImg = (c == '!');
                int brOpen = isImg ? i + 1 : i;
                int brClose = raw.indexOf(']', brOpen + 1);
                if (brClose > brOpen && brClose + 1 < n && raw.charAt(brClose + 1) == '(') {
                    int parClose = raw.indexOf(')', brClose + 2);
                    if (parClose > brClose + 2) {
                        String label = raw.substring(brOpen + 1, brClose);
                        String href = raw.substring(brClose + 2, parClose).trim();
                        int start = ssb.length();
                        String display = label.isEmpty() ? basename(href) : label;
                        ssb.append(display);
                        if (callbacks != null) {
                            if (isImg || looksLikeImage(href) || looksLikeVideo(href) || looksLikeAudio(href)) {
                                String imgUrl = resolveImageUrl(convId, href);
                                attachActionSpan(ssb, start, ssb.length(), true, theme.BLUE_TEXT,
                                    () -> callbacks.onImageClick(imgUrl, display));
                            } else if (href.startsWith("http://") || href.startsWith("https://")) {
                                attachActionSpan(ssb, start, ssb.length(), true, theme.BLUE_TEXT,
                                    () -> callbacks.onLinkClick(href));
                            } else if (href.startsWith("file://") || looksLikeLocalPath(href)) {
                                String clean = stripFileScheme(href);
                                attachActionSpan(ssb, start, ssb.length(), true, theme.BLUE_TEXT,
                                    () -> callbacks.onFileClick(clean, display));
                            } else if (!href.startsWith("#")) {
                                attachActionSpan(ssb, start, ssb.length(), true, theme.BLUE_TEXT,
                                    () -> callbacks.onLinkClick(href));
                            }
                        } else {
                            ssb.setSpan(new ForegroundColorSpan(theme.BLUE_TEXT), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        }
                        i = parClose + 1;
                        continue;
                    }
                }
            }

            // Bare http(s) URL
            if ((c == 'h') && (raw.startsWith("https://", i) || raw.startsWith("http://", i))) {
                Matcher um = RX_BARE_URL.matcher(raw);
                um.region(i, n);
                if (um.lookingAt()) {
                    String url = um.group(0);
                    int start = ssb.length();
                    ssb.append(url);
                    if (callbacks != null) {
                        attachActionSpan(ssb, start, ssb.length(), true, theme.BLUE_TEXT, () -> callbacks.onLinkClick(url));
                    } else {
                        ssb.setSpan(new ForegroundColorSpan(theme.BLUE_TEXT), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    i = um.end();
                    continue;
                }
            }

            // **bold**
            if (c == '*' && i + 1 < n && raw.charAt(i + 1) == '*') {
                int end = raw.indexOf("**", i + 2);
                if (end > i + 2) {
                    int start = ssb.length();
                    appendInline(ssb, convId, raw.substring(i + 2, end), theme, callbacks);
                    ssb.setSpan(new StyleSpan(Typeface.BOLD), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(theme.INK), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2;
                    continue;
                }
            }

            // ~~strike~~
            if (c == '~' && i + 1 < n && raw.charAt(i + 1) == '~') {
                int end = raw.indexOf("~~", i + 2);
                if (end > i + 2) {
                    int start = ssb.length();
                    ssb.append(raw, i + 2, end);
                    ssb.setSpan(new StrikethroughSpan(), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(theme.MUTED), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2;
                    continue;
                }
            }

            // *italic* (single asterisk with non-space start)
            if (c == '*' && i + 1 < n && raw.charAt(i + 1) != ' ' && raw.charAt(i + 1) != '*') {
                int end = raw.indexOf('*', i + 1);
                if (end > i + 1 && raw.charAt(end - 1) != ' ') {
                    int start = ssb.length();
                    appendInline(ssb, convId, raw.substring(i + 1, end), theme, callbacks);
                    ssb.setSpan(new StyleSpan(Typeface.ITALIC), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1;
                    continue;
                }
            }

            ssb.append(c);
            i++;
        }
    }

    private static void attachActionSpan(SpannableStringBuilder ssb, int start, int end,
                                         boolean underline, int color, Runnable action) {
        ssb.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                action.run();
            }

            @Override
            public void updateDrawState(TextPaint ds) {
                ds.setColor(color);
                ds.setUnderlineText(underline);
            }
        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /**
     * Preserves TextView long-press selection while cleanly dispatching ClickableSpan taps on ACTION_UP.
     */
    static void setLinksAndSelectable(TextView tv, Spannable text) {
        tv.setText(text, TextView.BufferType.SPANNABLE);
        tv.setHighlightColor(Color.TRANSPARENT);
        tv.setTextIsSelectable(true);
        ClickableSpan[] spans = text.getSpans(0, text.length(), ClickableSpan.class);
        if (spans != null && spans.length > 0) {
            tv.setOnTouchListener(new View.OnTouchListener() {
                private float downX, downY;
                @Override
                public boolean onTouch(View v, MotionEvent event) {
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN) {
                        downX = event.getX();
                        downY = event.getY();
                    } else if (action == MotionEvent.ACTION_UP) {
                        float dx = Math.abs(event.getX() - downX);
                        float dy = Math.abs(event.getY() - downY);
                        if (dx < 20 && dy < 20 && v instanceof TextView) {
                            TextView widget = (TextView) v;
                            CharSequence cs = widget.getText();
                            if (cs instanceof Spanned) {
                                int x = (int) event.getX() - widget.getTotalPaddingLeft() + widget.getScrollX();
                                int y = (int) event.getY() - widget.getTotalPaddingTop() + widget.getScrollY();
                                Layout layout = widget.getLayout();
                                if (layout != null && y >= 0 && y < layout.getHeight()) {
                                    int line = layout.getLineForVertical(y);
                                    int off = layout.getOffsetForHorizontal(line, x);
                                    ClickableSpan[] link = ((Spanned) cs).getSpans(off, off, ClickableSpan.class);
                                    if (link != null && link.length > 0) {
                                        link[0].onClick(widget);
                                        return true;
                                    }
                                }
                            }
                        }
                    }
                    return false;
                }
            });
        }
    }

    static String resolveImageUrl(String convId, String rawSrc) {
        if (rawSrc == null) return "";
        String trimmed = rawSrc.trim();
        if (trimmed.startsWith("<") && trimmed.endsWith(">") && trimmed.length() > 2) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        String clean = stripFileScheme(trimmed);
        int hashIdx = clean.indexOf('#');
        if (hashIdx > 0 && !clean.startsWith("http://") && !clean.startsWith("https://")) {
            clean = clean.substring(0, hashIdx);
        }
        if (clean.startsWith("http://") || clean.startsWith("https://") || clean.startsWith("/api/")) {
            return clean;
        }
        if (convId != null && !convId.isEmpty() && !clean.isEmpty()) {
            try {
                return "/api/conversations/" + URLEncoder.encode(convId, "UTF-8")
                    + "/file?path=" + URLEncoder.encode(clean, "UTF-8") + "&raw=1";
            } catch (Exception ignored) {}
        }
        return clean;
    }

    static String resolveVideoThumbUrl(String convId, String rawSrc) {
        String url = resolveImageUrl(convId, rawSrc);
        if (url == null || url.isEmpty()) return "";
        if (url.contains("&raw=1")) return url.replace("&raw=1", "&thumb=1");
        if (url.contains("/file?path=") && !url.contains("&thumb=1")) return url + "&thumb=1";
        return url;
    }

    static String stripFileScheme(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        int hashIdx = s.indexOf("#L");
        if (hashIdx > 0) s = s.substring(0, hashIdx);
        if (s.startsWith("file:///")) {
            String rest = s.substring(8);
            if (rest.length() >= 2 && rest.charAt(1) == ':') return rest;
            return "/" + rest;
        }
        if (s.startsWith("file://")) {
            return s.substring(7);
        }
        return s;
    }

    static boolean looksLikeImage(String path) { return Models.looksLikeImage(path); }
    static boolean looksLikeVideo(String path) { return Models.looksLikeVideo(path); }
    static boolean looksLikeAudio(String path) { return Models.looksLikeAudio(path); }

    static boolean looksLikeLocalPath(String token) {
        if (token == null || token.trim().isEmpty()) return false;
        String t = token.trim();
        return t.contains("/") || t.contains("\\") || t.contains(".");
    }

    private static String basename(String path) {
        if (path == null) return "Image";
        String clean = stripFileScheme(path);
        int slash = Math.max(clean.lastIndexOf('/'), clean.lastIndexOf('\\'));
        String s = slash >= 0 ? clean.substring(slash + 1) : clean;
        int q = s.indexOf('?');
        if (q > 0) s = s.substring(0, q);
        return s.isEmpty() ? "Image" : s;
    }

    static String detectFileBadge(String token) {
        if (token == null || token.contains(" ") || token.length() > 80) return null;
        String low = token.toLowerCase(Locale.US);
        if (low.endsWith(".js") || low.endsWith(".mjs") || low.endsWith(".jsx")) return "JS";
        if (low.endsWith(".ts") || low.endsWith(".tsx")) return "TS";
        if (low.endsWith(".java") || low.endsWith(".kt")) return "JV";
        if (low.endsWith(".md")) return "M\u2193";
        if (low.endsWith(".json")) return "{}";
        if (low.endsWith(".py")) return "PY";
        if (low.endsWith(".css") || low.endsWith(".html") || low.endsWith(".xml")) return "<>";
        if (low.endsWith(".ps1") || low.endsWith(".sh")) return "$_";
        if (low.endsWith(".png") || low.endsWith(".jpg") || low.endsWith(".webp") || low.endsWith(".gif")) return "IMG";
        if (looksLikeVideo(low)) return "VID";
        if (looksLikeAudio(low)) return "AUD";
        if (low.endsWith(".pdf")) return "PDF";
        return null;
    }

    static int badgeColorFor(String tag, Theme theme) {
        if ("JS".equals(tag) || "{}".equals(tag)) return theme.AMBER;
        if ("TS".equals(tag) || "M\u2193".equals(tag) || "IMG".equals(tag)) return theme.BLUE_TEXT;
        if ("VID".equals(tag)) return theme.PURPLE;
        if ("JV".equals(tag) || "<>".equals(tag) || "PDF".equals(tag)) return theme.ORANGE;
        if ("PY".equals(tag) || "$_".equals(tag) || "AUD".equals(tag)) return theme.GREEN;
        return theme.MUTED;
    }

    private static void appendFileBadgeSpan(SpannableStringBuilder ssb, String tag, String name, Theme theme) {
        int bStart = ssb.length();
        ssb.append(tag).append(" ");
        ssb.setSpan(new StyleSpan(Typeface.BOLD), bStart, bStart + tag.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ssb.setSpan(new RelativeSizeSpan(0.76f), bStart, bStart + tag.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ssb.setSpan(new ForegroundColorSpan(badgeColorFor(tag, theme)), bStart, bStart + tag.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

        int nStart = ssb.length();
        ssb.append(name);
        ssb.setSpan(new StyleSpan(Typeface.BOLD), nStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        ssb.setSpan(new ForegroundColorSpan(theme.INK), nStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    static void addCodeBlock(final Context ctx, LinearLayout target, String lang, final String code,
                             Theme theme, float density, final Haptics haptics) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(Theme.rect(theme.SURFACE_ALT, theme.BORDER, Math.max(1, dp(density, 1f)), dp(density, 10)));

        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        hdr.setPadding(dp(density, 12), dp(density, 8), dp(density, 10), dp(density, 7));
        box.addView(hdr);

        TextView langTv = new TextView(ctx);
        langTv.setText(lang.isEmpty() ? "text" : lang.toLowerCase(Locale.US));
        langTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        langTv.setTextColor(theme.MUTED);
        hdr.addView(langTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final ImageView ci = new ImageView(ctx);
        ci.setImageDrawable(new AgIcons("copy", theme.MUTED).size(dp(density, 15)));
        ci.setPadding(dp(density, 6), dp(density, 4), dp(density, 6), dp(density, 4));
        ci.setClickable(true);
        ci.setOnClickListener(v -> {
            if (haptics != null) haptics.tick(v);
            Spring.pop(v, 0.82f);
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("Code", code));
                Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show();
            }
        });
        hdr.addView(ci, new LinearLayout.LayoutParams(dp(density, 28), dp(density, 24)));

        View div = new View(ctx);
        div.setBackgroundColor(theme.BORDER_SUBTLE);
        box.addView(div, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(density, 1f))));

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setPadding(dp(density, 12), dp(density, 10), dp(density, 12), dp(density, 10));

        boolean isDiff = "diff".equalsIgnoreCase(lang) || looksLikeDiff(code);
        TextView codeTv = new TextView(ctx);
        codeTv.setText(isDiff ? formatDiffSpans(code, theme) : code);
        codeTv.setTypeface(Typeface.MONOSPACE);
        codeTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        codeTv.setLineSpacing(dp(density, 3), 1.08f);
        codeTv.setTextColor(theme.INK);
        codeTv.setTextIsSelectable(true);
        hsv.addView(codeTv);
        box.addView(hsv);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(density, 4);
        lp.bottomMargin = dp(density, 10);
        target.addView(box, lp);
    }

    private static boolean looksLikeDiff(String code) {
        if (code == null) return false;
        int hits = 0;
        for (String l : code.split("\n")) {
            if (l.startsWith("+") || l.startsWith("-")) hits++;
            if (hits >= 2) return true;
        }
        return false;
    }

    static SpannableStringBuilder formatDiffSpans(String code, Theme theme) {
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        String[] lines = code.replace("\r\n", "\n").split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) ssb.append('\n');
            String l = lines[i];
            int start = ssb.length();
            ssb.append(l);
            if (l.startsWith("+") && !l.startsWith("+++")) {
                ssb.setSpan(new ForegroundColorSpan(theme.GREEN), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new BackgroundColorSpan(theme.GREEN_BG), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (l.startsWith("-") && !l.startsWith("---")) {
                ssb.setSpan(new ForegroundColorSpan(theme.RED), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new BackgroundColorSpan(theme.RED_BG), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (l.startsWith("@@")) {
                ssb.setSpan(new ForegroundColorSpan(theme.BLUE_TEXT), start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return ssb;
    }

    private static int dp(float density, float d) {
        return Math.round(d * density);
    }

    private static final class RoundedCodeSpan extends ReplacementSpan {
        private final int fillColor;
        private final int strokeColor;
        private final int textColor;
        private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();

        RoundedCodeSpan(int fillColor, int strokeColor, int textColor) {
            this.fillColor = fillColor;
            this.strokeColor = strokeColor;
            this.textColor = textColor;
            this.bgPaint.setStyle(Paint.Style.FILL);
            this.bgPaint.setColor(fillColor);
            this.strokePaint.setStyle(Paint.Style.STROKE);
            this.strokePaint.setColor(strokeColor);
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            float unit = paint.getTextSize() / 14.5f;
            float padH = 4.2f * unit;
            Typeface oldTf = paint.getTypeface();
            float oldSz = paint.getTextSize();
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(oldSz * 0.86f);
            float tw = paint.measureText(text, start, end);
            paint.setTypeface(oldTf);
            paint.setTextSize(oldSz);
            return Math.round(tw + padH * 2f + 2f * unit);
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            float unit = paint.getTextSize() / 14.5f;
            float padH = 4.2f * unit;
            float insetV = Math.max(1f, 2.0f * unit);
            float rad = 5.0f * unit;
            float margin = 1.0f * unit;

            Typeface oldTf = paint.getTypeface();
            float oldSz = paint.getTextSize();
            int oldCol = paint.getColor();

            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(oldSz * 0.86f);
            float tw = paint.measureText(text, start, end);

            Paint.FontMetrics fm = paint.getFontMetrics();
            float boxTop = Math.max(top, y + fm.ascent - 1.2f * unit + insetV * 0.2f);
            float boxBot = Math.min(bottom, y + fm.descent + 1.2f * unit - insetV * 0.2f);
            if (boxBot <= boxTop + 2f) {
                boxTop = top + insetV;
                boxBot = bottom - insetV;
            }
            rect.set(x + margin, boxTop, x + margin + tw + padH * 2f, boxBot);
            canvas.drawRoundRect(rect, rad, rad, bgPaint);
            strokePaint.setStrokeWidth(Math.max(1f, 0.7f * unit));
            canvas.drawRoundRect(rect, rad, rad, strokePaint);

            paint.setColor(textColor);
            canvas.drawText(text, start, end, x + margin + padH, y, paint);

            paint.setTypeface(oldTf);
            paint.setTextSize(oldSz);
            paint.setColor(oldCol);
        }
    }
}
