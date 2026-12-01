package com.cybrdelic.antigravity;

import android.animation.ValueAnimator;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;

/**
 * Full-screen native image gallery lightbox (pinch-to-zoom, pan, swipe, Save, Share)
 * and native PdfRenderer viewer for Antigravity artifacts, screenshots, and workspace files.
 */
final class MediaViewer {
    private final Context ctx;
    private final FrameLayout rootFrame;
    private final ApiClient api;
    private final Haptics haptics;
    private final Handler mainHandler;
    private final ExecutorService ioExecutor;
    private final float density;

    private int insetTop;
    private int insetBottom;

    private FrameLayout overlay;
    private ZoomImageView zoomView;
    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private ProgressBar spinner;
    private LinearLayout errorBox;
    private TextView errorTxt;
    private TextView titleTv;
    private TextView subtitleTv;
    private TextView captionTv;
    private TextView indexBadgeTv;
    private View prevBtn;
    private View nextBtn;
    private View zoomResetBtn;
    private boolean chromeVisible = true;

    // Gallery mode state
    private boolean pdfMode = false;
    private String activeConvId = "";
    private final List<Models.MediaItem> galleryItems = new ArrayList<>();
    private int galleryIdx = 0;
    private long activeLoadGen = 0L;
    private byte[] currentRawBytes = null;
    private String currentFileName = "image.png";
    private String currentMimeType = "image/png";

    // PDF mode state
    private ParcelFileDescriptor pdfFd;
    private PdfRenderer pdfRenderer;
    private int pdfPageIdx = 0;
    private int pdfPageCount = 0;
    private String pdfTitle = "";
    private String pdfUrlPath = "";
    private Bitmap activePdfBitmap;

    MediaViewer(Context ctx, FrameLayout rootFrame, ApiClient api, Haptics haptics,
                Handler mainHandler, ExecutorService ioExecutor, int insetTop, int insetBottom) {
        this.ctx = ctx;
        this.rootFrame = rootFrame;
        this.api = api;
        this.haptics = haptics;
        this.mainHandler = mainHandler;
        this.ioExecutor = ioExecutor;
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.insetTop = insetTop;
        this.insetBottom = insetBottom;
    }

    void updateInsets(int top, int bottom) {
        this.insetTop = top;
        this.insetBottom = bottom;
        if (topBar != null) {
            topBar.setPadding(dp(12), insetTop + dp(8), dp(12), dp(10));
        }
        if (bottomBar != null) {
            bottomBar.setPadding(dp(14), dp(10), dp(14), insetBottom + dp(12));
        }
    }

    boolean isVisible() {
        return overlay != null && overlay.getParent() != null;
    }

    void dismiss() {
        activeLoadGen++;
        closePdf();
        if (overlay == null) return;
        View removing = overlay;
        overlay = null;
        removing.animate()
            .alpha(0f)
            .setDuration(160)
            .withEndAction(() -> rootFrame.removeView(removing))
            .start();
    }

    void showSingleImage(String title, String urlPath, String mimeType, String caption) {
        Models.MediaItem item = new Models.MediaItem();
        item.name = title != null && !title.isEmpty() ? title : "Image";
        item.urlPath = urlPath != null ? urlPath : "";
        item.mimeType = mimeType != null && !mimeType.isEmpty() ? mimeType : "image/png";
        item.caption = caption != null ? caption : "";
        List<Models.MediaItem> list = new ArrayList<>();
        list.add(item);
        showImageGallery("", list, 0);
    }

    void showImageGallery(String convId, List<Models.MediaItem> items, int startIndex) {
        if (items == null || items.isEmpty()) return;
        closePdf();
        pdfMode = false;
        activeConvId = convId != null ? convId : "";
        galleryItems.clear();
        galleryItems.addAll(items);
        galleryIdx = Math.max(0, Math.min(startIndex, galleryItems.size() - 1));
        ensureOverlay();
        loadCurrentGalleryItem();
    }

    void showPdf(String convId, String title, String urlPath, String fileName) {
        closePdf();
        pdfMode = true;
        activeConvId = convId != null ? convId : "";
        pdfTitle = title != null && !title.isEmpty() ? title : (fileName != null ? fileName : "Document.pdf");
        pdfUrlPath = urlPath != null ? urlPath : "";
        currentFileName = fileName != null && !fileName.isEmpty() ? fileName : "document.pdf";
        currentMimeType = "application/pdf";
        currentRawBytes = null;
        ensureOverlay();
        titleTv.setText(pdfTitle);
        subtitleTv.setText("Loading PDF\u2026");
        captionTv.setText("");
        indexBadgeTv.setVisibility(View.GONE);
        prevBtn.setVisibility(View.VISIBLE);
        nextBtn.setVisibility(View.VISIBLE);
        zoomView.setBitmap(null);
        showSpinner(true);

        final long gen = ++activeLoadGen;
        ioExecutor.execute(() -> {
            try {
                byte[] bytes = api.fetchRawBytes(pdfUrlPath);
                File dir = new File(ctx.getCacheDir(), "ag_media");
                if (!dir.exists()) dir.mkdirs();
                String safe = currentFileName.replaceAll("[^a-zA-Z0-9._-]", "_");
                if (safe.isEmpty()) safe = "document.pdf";
                File cached = new File(dir, safe);
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(cached)) {
                    fos.write(bytes);
                }
                ParcelFileDescriptor pfd = ParcelFileDescriptor.open(cached, ParcelFileDescriptor.MODE_READ_ONLY);
                PdfRenderer renderer = new PdfRenderer(pfd);
                int count = renderer.getPageCount();
                if (count <= 0) {
                    renderer.close();
                    pfd.close();
                    throw new Exception("PDF has 0 pages");
                }
                mainHandler.post(() -> {
                    if (gen != activeLoadGen || !isVisible()) {
                        try { renderer.close(); } catch (Exception ignored) {}
                        try { pfd.close(); } catch (Exception ignored) {}
                        return;
                    }
                    pdfFd = pfd;
                    pdfRenderer = renderer;
                    pdfPageCount = count;
                    pdfPageIdx = 0;
                    currentRawBytes = bytes;
                    renderPdfPage(0);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (gen != activeLoadGen) return;
                    showError("Failed to open PDF: " + e.getMessage());
                });
            }
        });
    }

    private void ensureOverlay() {
        if (overlay != null && overlay.getParent() != null) {
            return;
        }
        chromeVisible = true;
        overlay = new FrameLayout(ctx);
        overlay.setBackgroundColor(0xFF0A0B0E);
        overlay.setClickable(true);
        overlay.setFocusable(true);
        overlay.setAlpha(0f);

        zoomView = new ZoomImageView(ctx);
        zoomView.setTapListener(this::toggleChrome);
        zoomView.setFlingNavListener(delta -> {
            if (!pdfMode && galleryItems.size() > 1) {
                stepGallery(delta);
            }
        });
        overlay.addView(zoomView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Center loading spinner
        spinner = new ProgressBar(ctx);
        FrameLayout.LayoutParams spinLp = new FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER);
        overlay.addView(spinner, spinLp);

        // Error box
        errorBox = new LinearLayout(ctx);
        errorBox.setOrientation(LinearLayout.VERTICAL);
        errorBox.setGravity(Gravity.CENTER_HORIZONTAL);
        errorBox.setPadding(dp(24), dp(24), dp(24), dp(24));
        errorBox.setVisibility(View.GONE);
        errorTxt = new TextView(ctx);
        errorTxt.setTextColor(0xFFF87171);
        errorTxt.setTextSize(14);
        errorTxt.setGravity(Gravity.CENTER);
        errorBox.addView(errorTxt);
        TextView retryBtn = new TextView(ctx);
        retryBtn.setText("Retry");
        retryBtn.setTextColor(0xFFFFFFFF);
        retryBtn.setTextSize(13.5f);
        retryBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        retryBtn.setBackground(Theme.rect(0xFF2F7CF6, Color.TRANSPARENT, 0, dp(8)));
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rLp.topMargin = dp(12);
        retryBtn.setLayoutParams(rLp);
        retryBtn.setOnClickListener(v -> {
            haptics.tick(v);
            if (pdfMode) showPdf(activeConvId, pdfTitle, pdfUrlPath, currentFileName);
            else loadCurrentGalleryItem();
        });
        errorBox.addView(retryBtn);
        overlay.addView(errorBox, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));

        // Top chrome bar
        topBar = new LinearLayout(ctx);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0xD80A0B0E);
        topBar.setPadding(dp(12), insetTop + dp(8), dp(12), dp(10));

        ImageView closeBtn = makeCircleIconBtn("close", v -> {
            haptics.dismiss(v);
            dismiss();
        });
        topBar.addView(closeBtn);

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.leftMargin = dp(10);
        tcLp.rightMargin = dp(8);
        titleCol.setLayoutParams(tcLp);

        titleTv = new TextView(ctx);
        titleTv.setTextColor(0xFFF4F4F5);
        titleTv.setTextSize(15);
        titleTv.setSingleLine(true);
        titleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        titleCol.addView(titleTv);

        subtitleTv = new TextView(ctx);
        subtitleTv.setTextColor(0xFF9CA3AF);
        subtitleTv.setTextSize(11.5f);
        subtitleTv.setSingleLine(true);
        titleCol.addView(subtitleTv);
        topBar.addView(titleCol);

        indexBadgeTv = new TextView(ctx);
        indexBadgeTv.setTextColor(0xFFE5E7EB);
        indexBadgeTv.setTextSize(12);
        indexBadgeTv.setPadding(dp(9), dp(4), dp(9), dp(4));
        indexBadgeTv.setBackground(Theme.rect(0xFF1F222A, 0xFF323642, dp(1), dp(6)));
        LinearLayout.LayoutParams ibLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ibLp.rightMargin = dp(6);
        indexBadgeTv.setLayoutParams(ibLp);
        topBar.addView(indexBadgeTv);

        ImageView saveBtn = makeCircleIconBtn("download", v -> {
            haptics.tick(v);
            saveOrShare(false);
        });
        topBar.addView(saveBtn);

        ImageView shareBtn = makeCircleIconBtn("share", v -> {
            haptics.tick(v);
            saveOrShare(true);
        });
        LinearLayout.LayoutParams shLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        shLp.leftMargin = dp(4);
        shareBtn.setLayoutParams(shLp);
        topBar.addView(shareBtn);

        overlay.addView(topBar, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // Bottom chrome bar
        bottomBar = new LinearLayout(ctx);
        bottomBar.setOrientation(LinearLayout.VERTICAL);
        bottomBar.setBackgroundColor(0xD80A0B0E);
        bottomBar.setPadding(dp(14), dp(10), dp(14), insetBottom + dp(12));

        captionTv = new TextView(ctx);
        captionTv.setTextColor(0xFFD1D5DB);
        captionTv.setTextSize(12.5f);
        captionTv.setMaxLines(2);
        captionTv.setEllipsize(TextUtils.TruncateAt.END);
        captionTv.setPadding(0, 0, 0, dp(6));
        bottomBar.addView(captionTv);

        LinearLayout navRow = new LinearLayout(ctx);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navRow.setGravity(Gravity.CENTER_VERTICAL);

        prevBtn = makeNavPill("chevron_left", "Prev", v -> {
            haptics.tick(v);
            if (pdfMode) stepPdf(-1);
            else stepGallery(-1);
        });
        navRow.addView(prevBtn);

        View spacer = new View(ctx);
        navRow.addView(spacer, new LinearLayout.LayoutParams(0, dp(1), 1f));

        TextView resetTv = new TextView(ctx);
        resetTv.setText("1x Reset");
        resetTv.setTextColor(0xFFD1D5DB);
        resetTv.setTextSize(12);
        resetTv.setPadding(dp(12), dp(6), dp(12), dp(6));
        resetTv.setBackground(Theme.rect(0xFF1B1D24, 0xFF2D313C, dp(1), dp(8)));
        resetTv.setOnClickListener(v -> {
            haptics.tick(v);
            zoomView.resetZoom();
        });
        zoomResetBtn = resetTv;
        navRow.addView(zoomResetBtn);

        View spacer2 = new View(ctx);
        navRow.addView(spacer2, new LinearLayout.LayoutParams(0, dp(1), 1f));

        nextBtn = makeNavPill("chevron_right", "Next", v -> {
            haptics.tick(v);
            if (pdfMode) stepPdf(1);
            else stepGallery(1);
        });
        navRow.addView(nextBtn);

        bottomBar.addView(navRow);
        overlay.addView(bottomBar, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));

        rootFrame.addView(overlay, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        overlay.animate().alpha(1f).setDuration(180).setInterpolator(new DecelerateInterpolator()).start();
    }

    private ImageView makeCircleIconBtn(String iconName, View.OnClickListener onClick) {
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, 0xFFF4F4F5).size(dp(20)));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(Theme.circle(0xFF1B1D24, 0xFF2E323D, dp(1)));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(38), dp(38)));
        Spring.attachPressSpring(iv, 0.90f);
        iv.setOnClickListener(onClick);
        return iv;
    }

    private LinearLayout makeNavPill(String icon, String text, View.OnClickListener onClick) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(12), dp(7), dp(12), dp(7));
        pill.setBackground(Theme.rect(0xFF1B1D24, 0xFF2E323D, dp(1), dp(8)));
        Spring.attachPressSpring(pill, 0.94f);
        pill.setOnClickListener(onClick);
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(icon, 0xFFF4F4F5).size(dp(16)));
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(0xFFF4F4F5);
        tv.setTextSize(12.5f);
        if ("chevron_left".equals(icon)) {
            pill.addView(iv);
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tl.leftMargin = dp(4);
            tv.setLayoutParams(tl);
            pill.addView(tv);
        } else {
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tl.rightMargin = dp(4);
            tv.setLayoutParams(tl);
            pill.addView(tv);
            pill.addView(iv);
        }
        return pill;
    }

    private void toggleChrome() {
        chromeVisible = !chromeVisible;
        float target = chromeVisible ? 1f : 0f;
        int vis = chromeVisible ? View.VISIBLE : View.GONE;
        if (chromeVisible) {
            topBar.setVisibility(View.VISIBLE);
            bottomBar.setVisibility(View.VISIBLE);
        }
        topBar.animate().alpha(target).setDuration(150).withEndAction(() -> topBar.setVisibility(vis)).start();
        bottomBar.animate().alpha(target).setDuration(150).withEndAction(() -> bottomBar.setVisibility(vis)).start();
    }

    private void stepGallery(int delta) {
        if (galleryItems.size() <= 1) return;
        int next = galleryIdx + delta;
        if (next < 0) next = galleryItems.size() - 1;
        if (next >= galleryItems.size()) next = 0;
        galleryIdx = next;
        loadCurrentGalleryItem();
    }

    private void stepPdf(int delta) {
        if (pdfRenderer == null || pdfPageCount <= 1) return;
        int next = Math.max(0, Math.min(pdfPageCount - 1, pdfPageIdx + delta));
        if (next == pdfPageIdx) return;
        renderPdfPage(next);
    }

    private void loadCurrentGalleryItem() {
        if (galleryIdx < 0 || galleryIdx >= galleryItems.size()) return;
        Models.MediaItem item = galleryItems.get(galleryIdx);
        String name = !item.name.isEmpty() ? item.name : "Image";
        currentFileName = name;
        currentMimeType = !item.mimeType.isEmpty() ? item.mimeType : "image/png";
        currentRawBytes = null;

        titleTv.setText(name);
        subtitleTv.setText(item.sizeBytes > 0 ? Models.formatBytesCompact(item.sizeBytes) : "Loading\u2026");
        if (item.caption != null && !item.caption.isEmpty()) {
            captionTv.setVisibility(View.VISIBLE);
            captionTv.setText(item.caption);
        } else if (item.path != null && !item.path.isEmpty()) {
            captionTv.setVisibility(View.VISIBLE);
            captionTv.setText(item.path);
        } else {
            captionTv.setVisibility(View.GONE);
        }

        if (galleryItems.size() > 1) {
            indexBadgeTv.setVisibility(View.VISIBLE);
            indexBadgeTv.setText((galleryIdx + 1) + " / " + galleryItems.size());
            prevBtn.setVisibility(View.VISIBLE);
            nextBtn.setVisibility(View.VISIBLE);
        } else {
            indexBadgeTv.setVisibility(View.GONE);
            prevBtn.setVisibility(View.INVISIBLE);
            nextBtn.setVisibility(View.INVISIBLE);
        }

        String url = resolveMediaUrl(item);
        if (url.isEmpty()) {
            showError("No preview path available for this image.");
            return;
        }

        showSpinner(true);
        zoomView.setBitmap(null);
        final long gen = ++activeLoadGen;
        ioExecutor.execute(() -> {
            try {
                byte[] raw = api.fetchRawBytes(url);
                Bitmap bmp = ApiClient.decodeSampledBitmap(raw, 2200);
                mainHandler.post(() -> {
                    if (gen != activeLoadGen || !isVisible()) return;
                    showSpinner(false);
                    currentRawBytes = raw;
                    zoomView.setBitmap(bmp);
                    Spring.pop(zoomView, 0.95f);
                    StringBuilder sub = new StringBuilder();
                    sub.append(bmp.getWidth()).append(" \u00d7 ").append(bmp.getHeight());
                    if (raw.length > 0) sub.append(" \u00b7 ").append(Models.formatBytesCompact(raw.length));
                    subtitleTv.setText(sub.toString());
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (gen != activeLoadGen) return;
                    showError("Failed to load image: " + e.getMessage());
                });
            }
        });
    }

    private String resolveMediaUrl(Models.MediaItem item) {
        if (item.urlPath != null && !item.urlPath.isEmpty()) return item.urlPath;
        if (!activeConvId.isEmpty() && item.path != null && !item.path.isEmpty()) {
            try {
                return "/api/conversations/" + URLEncoder.encode(activeConvId, "UTF-8")
                    + "/file?path=" + URLEncoder.encode(item.path, "UTF-8") + "&raw=1";
            } catch (Exception ignored) {}
        }
        return "";
    }

    private void renderPdfPage(int pageIdx) {
        if (pdfRenderer == null) return;
        pdfPageIdx = pageIdx;
        showSpinner(true);
        subtitleTv.setText("Page " + (pageIdx + 1) + " of " + pdfPageCount);
        prevBtn.setAlpha(pageIdx > 0 ? 1f : 0.35f);
        nextBtn.setAlpha(pageIdx < pdfPageCount - 1 ? 1f : 0.35f);
        indexBadgeTv.setVisibility(View.VISIBLE);
        indexBadgeTv.setText((pageIdx + 1) + " / " + pdfPageCount);

        final long gen = ++activeLoadGen;
        ioExecutor.execute(() -> {
            try {
                Bitmap rendered;
                synchronized (MediaViewer.this) {
                    if (pdfRenderer == null) return;
                    try (PdfRenderer.Page page = pdfRenderer.openPage(pageIdx)) {
                        int targetW = Math.min(2000, Math.max(1080, page.getWidth() * 2));
                        int targetH = Math.max(100, Math.round(targetW * (page.getHeight() / (float) Math.max(1, page.getWidth()))));
                        rendered = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888);
                        rendered.eraseColor(Color.WHITE);
                        page.render(rendered, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                    }
                }
                mainHandler.post(() -> {
                    if (gen != activeLoadGen || !isVisible()) {
                        rendered.recycle();
                        return;
                    }
                    Bitmap old = activePdfBitmap;
                    activePdfBitmap = rendered;
                    zoomView.setBitmap(rendered);
                    Spring.pop(zoomView, 0.96f);
                    if (old != null && old != rendered && !old.isRecycled()) old.recycle();
                    showSpinner(false);
                });
            } catch (Exception e) {
                mainHandler.post(() -> {
                    if (gen != activeLoadGen) return;
                    showError("Failed to render PDF page: " + e.getMessage());
                });
            }
        });
    }

    private synchronized void closePdf() {
        if (pdfRenderer != null) {
            try { pdfRenderer.close(); } catch (Exception ignored) {}
            pdfRenderer = null;
        }
        if (pdfFd != null) {
            try { pdfFd.close(); } catch (Exception ignored) {}
            pdfFd = null;
        }
        if (activePdfBitmap != null) {
            if (!activePdfBitmap.isRecycled()) activePdfBitmap.recycle();
            activePdfBitmap = null;
        }
    }

    private void saveOrShare(boolean shareAfterSave) {
        final byte[] bytes = currentRawBytes;
        final String fileName = currentFileName;
        final String mime = currentMimeType;
        if (bytes == null || bytes.length == 0) {
            Toast.makeText(ctx, "Still loading\u2026", Toast.LENGTH_SHORT).show();
            return;
        }
        ioExecutor.execute(() -> {
            try {
                ContentResolver cr = ctx.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                boolean isImg = mime != null && mime.startsWith("image/");
                Uri collection;
                if (isImg) {
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Antigravity");
                    collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
                } else {
                    cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Antigravity");
                    collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
                }
                Uri uri = cr.insert(collection, cv);
                if (uri == null) throw new Exception("MediaStore rejected insert");
                try (OutputStream os = cr.openOutputStream(uri)) {
                    if (os == null) throw new Exception("Cannot open output stream");
                    os.write(bytes);
                }
                mainHandler.post(() -> {
                    if (shareAfterSave) {
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType(mime != null && !mime.isEmpty() ? mime : "*/*");
                        send.putExtra(Intent.EXTRA_STREAM, uri);
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        ctx.startActivity(Intent.createChooser(send, "Share " + fileName));
                    } else {
                        Toast.makeText(ctx, isImg ? "Saved to Pictures/Antigravity" : "Saved to Downloads/Antigravity", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(ctx, "Save failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void showSpinner(boolean show) {
        spinner.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) errorBox.setVisibility(View.GONE);
    }

    private void showError(String msg) {
        spinner.setVisibility(View.GONE);
        errorBox.setVisibility(View.VISIBLE);
        errorTxt.setText(msg);
    }

    private int dp(int v) {
        return Math.round(v * density);
    }

    // -------------------------------------------------------------------------
    // Pinch-to-zoom, double-tap, drag-to-pan, swipe-to-navigate Canvas view
    // -------------------------------------------------------------------------

    interface TapListener { void onSingleTap(); }
    interface FlingNavListener { void onStep(int delta); }

    private static final class ZoomImageView extends View {
        private final Matrix drawMatrix = new Matrix();
        private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final float[] matrixVals = new float[9];
        private final RectF mappedBounds = new RectF();
        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector gestureDetector;

        private Bitmap bitmap;
        private float baseScale = 1f;
        private float minScale = 1f;
        private float maxScale = 6f;
        private boolean scalingNow = false;
        private TapListener tapListener;
        private FlingNavListener flingNavListener;

        ZoomImageView(Context ctx) {
            super(ctx);
            scaleDetector = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScaleBegin(ScaleGestureDetector detector) {
                    scalingNow = true;
                    return true;
                }

                @Override
                public boolean onScale(ScaleGestureDetector detector) {
                    float cur = currentScale();
                    float factor = detector.getScaleFactor();
                    float target = Math.max(minScale * 0.85f, Math.min(maxScale, cur * factor));
                    float applied = target / Math.max(0.0001f, cur);
                    drawMatrix.postScale(applied, applied, detector.getFocusX(), detector.getFocusY());
                    clampTranslation();
                    invalidate();
                    return true;
                }

                @Override
                public void onScaleEnd(ScaleGestureDetector detector) {
                    scalingNow = false;
                    if (currentScale() < minScale) {
                        animateToFit();
                    }
                }
            });

            gestureDetector = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDown(MotionEvent e) {
                    return true;
                }

                @Override
                public boolean onSingleTapConfirmed(MotionEvent e) {
                    if (tapListener != null) tapListener.onSingleTap();
                    return true;
                }

                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    if (bitmap == null) return false;
                    float cur = currentScale();
                    if (cur > minScale * 1.15f) {
                        animateToFit();
                    } else {
                        animateScaleAt(minScale * 2.5f, e.getX(), e.getY());
                    }
                    return true;
                }

                @Override
                public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                    if (scalingNow || bitmap == null) return false;
                    if (currentScale() > minScale * 1.03f) {
                        drawMatrix.postTranslate(-distanceX, -distanceY);
                        clampTranslation();
                        invalidate();
                        return true;
                    }
                    return false;
                }

                @Override
                public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                    if (bitmap == null || flingNavListener == null) return false;
                    if (currentScale() <= minScale * 1.05f && Math.abs(velocityX) > 1200f && Math.abs(velocityX) > Math.abs(velocityY) * 1.4f) {
                        flingNavListener.onStep(velocityX < 0 ? 1 : -1);
                        return true;
                    }
                    return false;
                }
            });
        }

        void setTapListener(TapListener l) { this.tapListener = l; }
        void setFlingNavListener(FlingNavListener l) { this.flingNavListener = l; }

        void setBitmap(Bitmap bmp) {
            this.bitmap = bmp;
            fitToView();
            invalidate();
        }

        void resetZoom() {
            animateToFit();
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            fitToView();
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            boolean s = scaleDetector.onTouchEvent(event);
            boolean g = gestureDetector.onTouchEvent(event);
            return s || g || super.onTouchEvent(event);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap != null && !bitmap.isRecycled()) {
                canvas.drawBitmap(bitmap, drawMatrix, bmpPaint);
            }
        }

        private float currentScale() {
            drawMatrix.getValues(matrixVals);
            return matrixVals[Matrix.MSCALE_X];
        }

        private void fitToView() {
            if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
            float vw = getWidth();
            float vh = getHeight();
            float bw = bitmap.getWidth();
            float bh = bitmap.getHeight();
            if (bw <= 0 || bh <= 0) return;

            baseScale = Math.min(vw / bw, vh / bh);
            minScale = baseScale;
            maxScale = Math.max(baseScale * 6f, 4f);

            float dx = (vw - bw * baseScale) * 0.5f;
            float dy = (vh - bh * baseScale) * 0.5f;
            drawMatrix.reset();
            drawMatrix.postScale(baseScale, baseScale);
            drawMatrix.postTranslate(dx, dy);
        }

        private void clampTranslation() {
            if (bitmap == null || getWidth() <= 0 || getHeight() <= 0) return;
            mappedBounds.set(0, 0, bitmap.getWidth(), bitmap.getHeight());
            drawMatrix.mapRect(mappedBounds);
            float vw = getWidth();
            float vh = getHeight();
            float dx = 0f;
            float dy = 0f;
            if (mappedBounds.width() <= vw) {
                dx = (vw - mappedBounds.width()) * 0.5f - mappedBounds.left;
            } else if (mappedBounds.left > 0) {
                dx = -mappedBounds.left;
            } else if (mappedBounds.right < vw) {
                dx = vw - mappedBounds.right;
            }
            if (mappedBounds.height() <= vh) {
                dy = (vh - mappedBounds.height()) * 0.5f - mappedBounds.top;
            } else if (mappedBounds.top > 0) {
                dy = -mappedBounds.top;
            } else if (mappedBounds.bottom < vh) {
                dy = vh - mappedBounds.bottom;
            }
            drawMatrix.postTranslate(dx, dy);
        }

        private void animateToFit() {
            if (bitmap == null) return;
            float startScale = currentScale();
            float endScale = minScale;
            float focalX = getWidth() * 0.5f;
            float focalY = getHeight() * 0.5f;
            ValueAnimator anim = ValueAnimator.ofFloat(startScale, endScale);
            anim.setDuration(190);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                float cur = currentScale();
                float val = (Float) a.getAnimatedValue();
                float ratio = val / Math.max(0.0001f, cur);
                drawMatrix.postScale(ratio, ratio, focalX, focalY);
                clampTranslation();
                invalidate();
            });
            anim.start();
        }

        private void animateScaleAt(float targetScale, float focalX, float focalY) {
            float startScale = currentScale();
            float clamped = Math.min(maxScale, targetScale);
            ValueAnimator anim = ValueAnimator.ofFloat(startScale, clamped);
            anim.setDuration(190);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                float cur = currentScale();
                float val = (Float) a.getAnimatedValue();
                float ratio = val / Math.max(0.0001f, cur);
                drawMatrix.postScale(ratio, ratio, focalX, focalY);
                clampTranslation();
                invalidate();
            });
            anim.start();
        }
    }
}
