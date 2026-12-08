package com.cybrdelic.antigravity;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BlendMode;
import android.graphics.BlendModeColorFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.SurfaceTexture;
import android.graphics.Typeface;
import android.graphics.pdf.PdfRenderer;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.OutputStream;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * Full-screen native media viewer supporting:
 * - Pinch-to-zoom image gallery lightbox (Save, Share, swipe prev/next)
 * - Native PdfRenderer document viewer
 * - Streaming Video & Audio player (MediaPlayer + TextureView + HTTP Range seek/speed/loop/mute)
 */
final class MediaViewer {
    private static final int MODE_IMAGE = 0;
    private static final int MODE_PDF = 1;
    private static final int MODE_VIDEO = 2;
    private static final int MODE_AUDIO = 3;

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
    private FrameLayout videoStage;
    private TextureView videoTextureView;
    private ImageView videoPosterView;
    private ImageView centerPlayBtn;
    private LinearLayout audioStage;
    private FrameLayout audioDiscView;
    private TextView audioTitleTv;
    private TextView audioMetaTv;
    private ObjectAnimator audioPulseAnim;

    private LinearLayout topBar;
    private LinearLayout bottomBar;
    private LinearLayout mediaControlsBox;
    private SeekBar seekBar;
    private TextView elapsedTv;
    private TextView durationTv;
    private ImageView playPauseBtn;
    private ImageView loopBtn;
    private ImageView muteBtn;
    private TextView speedBtn;
    private LinearLayout navRow;

    private ProgressBar spinner;
    private LinearLayout errorBox;
    private TextView errorTxt;
    private TextView openExtBtn;
    private TextView titleTv;
    private TextView subtitleTv;
    private TextView captionTv;
    private TextView indexBadgeTv;
    private View prevBtn;
    private View nextBtn;
    private View zoomResetBtn;
    private TextView compareBtn;
    private boolean compareMode = false;
    private int compareGalleryIdx = -1;
    private boolean chromeVisible = true;

    // Gallery & active item state
    private int mode = MODE_IMAGE;
    private String activeConvId = "";
    private final List<Models.MediaItem> galleryItems = new ArrayList<>();
    private int galleryIdx = 0;
    private long activeLoadGen = 0L;
    private byte[] currentRawBytes = null;
    private String currentMediaUrl = "";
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

    // Video / Audio playback state
    private MediaPlayer mediaPlayer;
    private Surface videoSurface;
    private boolean mediaPrepared = false;
    private boolean mediaPlaying = false;
    private boolean mediaCompleted = false;
    private boolean userSeeking = false;
    private boolean looping = false;
    private boolean muted = false;
    private float playbackSpeed = 1.0f;
    private int mediaDurationMs = 0;
    private int videoWidth = 0;
    private int videoHeight = 0;

    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isVisible() || mediaPlayer == null || !mediaPrepared) return;
            try {
                if (!userSeeking) {
                    int pos = Math.max(0, mediaPlayer.getCurrentPosition());
                    if (mediaDurationMs > 0) {
                        seekBar.setProgress(Math.min(mediaDurationMs, pos));
                    }
                    elapsedTv.setText(Models.formatMediaTimeMs(pos));
                }
                if (mediaPlaying) {
                    mainHandler.postDelayed(this, 250L);
                }
            } catch (Exception ignored) {}
        }
    };

    private final Runnable autoHideChromeRunnable = new Runnable() {
        @Override
        public void run() {
            if (isVisible() && mode == MODE_VIDEO && mediaPlaying && chromeVisible) {
                setChromeVisible(false);
            }
        }
    };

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

    void onHostPause() {
        if (mediaPlayer != null && mediaPrepared && mediaPlaying) {
            try {
                mediaPlayer.pause();
            } catch (Exception ignored) {}
            mediaPlaying = false;
            mainHandler.removeCallbacks(progressRunnable);
            mainHandler.removeCallbacks(autoHideChromeRunnable);
            updatePlaybackUi();
        }
    }

    void release() {
        activeLoadGen++;
        mainHandler.removeCallbacks(progressRunnable);
        mainHandler.removeCallbacks(autoHideChromeRunnable);
        stopAudioPulse();
        releaseMediaPlayer();
        releaseVideoSurface();
        closePdf();
        if (overlay != null && overlay.getParent() != null) {
            rootFrame.removeView(overlay);
        }
        overlay = null;
    }

    void dismiss() {
        activeLoadGen++;
        mainHandler.removeCallbacks(progressRunnable);
        mainHandler.removeCallbacks(autoHideChromeRunnable);
        stopAudioPulse();
        releaseMediaPlayer();
        releaseVideoSurface();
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
        releaseMediaPlayer();
        mode = MODE_IMAGE;
        activeConvId = convId != null ? convId : "";
        galleryItems.clear();
        galleryItems.addAll(items);
        galleryIdx = Math.max(0, Math.min(startIndex, galleryItems.size() - 1));
        ensureOverlay();
        loadCurrentGalleryItem();
    }

    void showPdf(String convId, String title, String urlPath, String fileName) {
        closePdf();
        releaseMediaPlayer();
        mode = MODE_PDF;
        activeConvId = convId != null ? convId : "";
        pdfTitle = title != null && !title.isEmpty() ? title : (fileName != null ? fileName : "Document.pdf");
        pdfUrlPath = urlPath != null ? urlPath : "";
        currentMediaUrl = pdfUrlPath;
        currentFileName = fileName != null && !fileName.isEmpty() ? fileName : "document.pdf";
        currentMimeType = "application/pdf";
        currentRawBytes = null;
        ensureOverlay();
        applyModeChrome();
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
            if (mode == MODE_IMAGE && galleryItems.size() > 1) {
                stepGallery(delta);
            }
        });
        overlay.addView(zoomView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Video stage (TextureView + poster + center play/pause button)
        videoStage = new FrameLayout(ctx);
        videoStage.setVisibility(View.GONE);
        videoStage.setClickable(true);
        videoStage.setOnClickListener(v -> toggleChrome());
        videoStage.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                updateVideoAspect();
            }
        });

        videoTextureView = new TextureView(ctx);
        videoTextureView.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
            @Override
            public void onSurfaceTextureAvailable(SurfaceTexture surface, int width, int height) {
                releaseVideoSurface();
                videoSurface = new Surface(surface);
                if (mediaPlayer != null && mode == MODE_VIDEO) {
                    try {
                        mediaPlayer.setSurface(videoSurface);
                    } catch (Exception ignored) {}
                }
            }

            @Override
            public void onSurfaceTextureSizeChanged(SurfaceTexture surface, int width, int height) {
                updateVideoAspect();
            }

            @Override
            public boolean onSurfaceTextureDestroyed(SurfaceTexture surface) {
                if (mediaPlayer != null) {
                    try { mediaPlayer.setSurface(null); } catch (Exception ignored) {}
                }
                releaseVideoSurface();
                return true;
            }

            @Override
            public void onSurfaceTextureUpdated(SurfaceTexture surface) {}
        });
        videoStage.addView(videoTextureView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER));

        videoPosterView = new ImageView(ctx);
        videoPosterView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        videoPosterView.setVisibility(View.GONE);
        videoStage.addView(videoPosterView, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        centerPlayBtn = new ImageView(ctx);
        centerPlayBtn.setImageDrawable(new AgIcons("play", 0xFFF4F4F5).size(dp(26)));
        centerPlayBtn.setScaleType(ImageView.ScaleType.CENTER);
        centerPlayBtn.setBackground(Theme.circle(0xB8111318, 0x55FFFFFF, dp(1)));
        centerPlayBtn.setClickable(true);
        Spring.attachPressSpring(centerPlayBtn, 0.90f);
        centerPlayBtn.setOnClickListener(v -> {
            haptics.tick(v);
            togglePlayPause();
        });
        videoStage.addView(centerPlayBtn, new FrameLayout.LayoutParams(dp(62), dp(62), Gravity.CENTER));
        overlay.addView(videoStage, new FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Audio stage (glowing disc + title + format badge)
        audioStage = new LinearLayout(ctx);
        audioStage.setOrientation(LinearLayout.VERTICAL);
        audioStage.setGravity(Gravity.CENTER);
        audioStage.setPadding(dp(28), dp(24), dp(28), dp(24));
        audioStage.setVisibility(View.GONE);
        audioStage.setClickable(true);
        audioStage.setOnClickListener(v -> toggleChrome());

        audioDiscView = new FrameLayout(ctx);
        audioDiscView.setBackground(Theme.circle(0xFF151923, 0xFF2F7CF6, dp(2)));
        ImageView audioDiscIcon = new ImageView(ctx);
        audioDiscIcon.setImageDrawable(new AgIcons("audio", 0xFF60A5FA).size(dp(44)));
        audioDiscView.addView(audioDiscIcon, new FrameLayout.LayoutParams(dp(44), dp(44), Gravity.CENTER));
        audioDiscView.setClickable(true);
        Spring.attachPressSpring(audioDiscView, 0.94f);
        audioDiscView.setOnClickListener(v -> {
            haptics.tick(v);
            togglePlayPause();
        });
        audioStage.addView(audioDiscView, new LinearLayout.LayoutParams(dp(116), dp(116)));

        audioTitleTv = new TextView(ctx);
        audioTitleTv.setTextColor(0xFFF4F4F5);
        audioTitleTv.setTextSize(17);
        audioTitleTv.setTypeface(Typeface.DEFAULT_BOLD);
        audioTitleTv.setGravity(Gravity.CENTER);
        audioTitleTv.setMaxLines(2);
        audioTitleTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        atLp.topMargin = dp(18);
        audioStage.addView(audioTitleTv, atLp);

        audioMetaTv = new TextView(ctx);
        audioMetaTv.setTextColor(0xFF9CA3AF);
        audioMetaTv.setTextSize(12.5f);
        audioMetaTv.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams amLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        amLp.topMargin = dp(6);
        audioStage.addView(audioMetaTv, amLp);

        overlay.addView(audioStage, new FrameLayout.LayoutParams(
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

        LinearLayout errBtns = new LinearLayout(ctx);
        errBtns.setOrientation(LinearLayout.HORIZONTAL);
        errBtns.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ebLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ebLp.topMargin = dp(12);
        errBtns.setLayoutParams(ebLp);

        TextView retryBtn = new TextView(ctx);
        retryBtn.setText("Retry");
        retryBtn.setTextColor(0xFFFFFFFF);
        retryBtn.setTextSize(13.5f);
        retryBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        retryBtn.setBackground(Theme.rect(0xFF2F7CF6, Color.TRANSPARENT, 0, dp(8)));
        retryBtn.setOnClickListener(v -> {
            haptics.tick(v);
            if (mode == MODE_PDF) showPdf(activeConvId, pdfTitle, pdfUrlPath, currentFileName);
            else loadCurrentGalleryItem();
        });
        errBtns.addView(retryBtn);

        openExtBtn = new TextView(ctx);
        openExtBtn.setText("Open Externally");
        openExtBtn.setTextColor(0xFFE5E7EB);
        openExtBtn.setTextSize(13.5f);
        openExtBtn.setPadding(dp(14), dp(8), dp(14), dp(8));
        openExtBtn.setBackground(Theme.rect(0xFF1F222A, 0xFF323642, dp(1), dp(8)));
        openExtBtn.setVisibility(View.GONE);
        LinearLayout.LayoutParams oeLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        oeLp.leftMargin = dp(10);
        openExtBtn.setLayoutParams(oeLp);
        openExtBtn.setOnClickListener(v -> {
            haptics.tick(v);
            openExternallyFallback();
        });
        errBtns.addView(openExtBtn);
        errorBox.addView(errBtns);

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

        // Video / Audio transport controls
        mediaControlsBox = new LinearLayout(ctx);
        mediaControlsBox.setOrientation(LinearLayout.VERTICAL);
        mediaControlsBox.setVisibility(View.GONE);
        mediaControlsBox.setPadding(0, dp(2), 0, dp(6));

        LinearLayout scrubRow = new LinearLayout(ctx);
        scrubRow.setOrientation(LinearLayout.HORIZONTAL);
        scrubRow.setGravity(Gravity.CENTER_VERTICAL);

        elapsedTv = new TextView(ctx);
        elapsedTv.setText("0:00");
        elapsedTv.setTextColor(0xFFD1D5DB);
        elapsedTv.setTextSize(11.5f);
        elapsedTv.setTypeface(Typeface.MONOSPACE);
        scrubRow.addView(elapsedTv);

        seekBar = new SeekBar(ctx);
        seekBar.setMax(1000);
        if (seekBar.getProgressDrawable() != null) {
            seekBar.getProgressDrawable().setColorFilter(new BlendModeColorFilter(0xFF3B82F6, BlendMode.SRC_IN));
        }
        if (seekBar.getThumb() != null) {
            seekBar.getThumb().setColorFilter(new BlendModeColorFilter(0xFF60A5FA, BlendMode.SRC_IN));
        }
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    elapsedTv.setText(Models.formatMediaTimeMs(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
                userSeeking = true;
                mainHandler.removeCallbacks(autoHideChromeRunnable);
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                userSeeking = false;
                if (mediaPlayer != null && mediaPrepared) {
                    try {
                        mediaPlayer.seekTo(sb.getProgress());
                        mediaCompleted = false;
                    } catch (Exception ignored) {}
                }
                scheduleAutoHideChrome();
            }
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        sbLp.leftMargin = dp(8);
        sbLp.rightMargin = dp(8);
        scrubRow.addView(seekBar, sbLp);

        durationTv = new TextView(ctx);
        durationTv.setText("0:00");
        durationTv.setTextColor(0xFF9CA3AF);
        durationTv.setTextSize(11.5f);
        durationTv.setTypeface(Typeface.MONOSPACE);
        scrubRow.addView(durationTv);
        mediaControlsBox.addView(scrubRow);

        LinearLayout transportRow = new LinearLayout(ctx);
        transportRow.setOrientation(LinearLayout.HORIZONTAL);
        transportRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = dp(8);
        transportRow.setLayoutParams(trLp);

        loopBtn = makeTransportIconBtn("repeat", 34, 17, v -> {
            haptics.tick(v);
            looping = !looping;
            if (mediaPlayer != null && mediaPrepared) {
                try { mediaPlayer.setLooping(looping); } catch (Exception ignored) {}
            }
            updatePlaybackUi();
            scheduleAutoHideChrome();
        });
        transportRow.addView(loopBtn);

        ImageView rewBtn = makeTransportIconBtn("rewind", 38, 19, v -> {
            haptics.tick(v);
            seekBy(-10000);
            scheduleAutoHideChrome();
        });
        LinearLayout.LayoutParams rwLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        rwLp.leftMargin = dp(10);
        rewBtn.setLayoutParams(rwLp);
        transportRow.addView(rewBtn);

        playPauseBtn = new ImageView(ctx);
        playPauseBtn.setImageDrawable(new AgIcons("play", 0xFFFFFFFF).size(dp(22)));
        playPauseBtn.setScaleType(ImageView.ScaleType.CENTER);
        playPauseBtn.setBackground(Theme.circle(0xFF2F7CF6, Color.TRANSPARENT, 0));
        LinearLayout.LayoutParams ppLp = new LinearLayout.LayoutParams(dp(46), dp(46));
        ppLp.leftMargin = dp(14);
        ppLp.rightMargin = dp(14);
        playPauseBtn.setLayoutParams(ppLp);
        Spring.attachPressSpring(playPauseBtn, 0.90f);
        playPauseBtn.setOnClickListener(v -> {
            haptics.tick(v);
            togglePlayPause();
        });
        transportRow.addView(playPauseBtn);

        ImageView fwdBtn = makeTransportIconBtn("fast_forward", 38, 19, v -> {
            haptics.tick(v);
            seekBy(10000);
            scheduleAutoHideChrome();
        });
        LinearLayout.LayoutParams fwLp = new LinearLayout.LayoutParams(dp(38), dp(38));
        fwLp.rightMargin = dp(10);
        fwdBtn.setLayoutParams(fwLp);
        transportRow.addView(fwdBtn);

        muteBtn = makeTransportIconBtn("volume_on", 34, 17, v -> {
            haptics.tick(v);
            muted = !muted;
            applyVolume();
            updatePlaybackUi();
            scheduleAutoHideChrome();
        });
        transportRow.addView(muteBtn);

        speedBtn = new TextView(ctx);
        speedBtn.setText("1x");
        speedBtn.setTextColor(0xFFE5E7EB);
        speedBtn.setTextSize(11.5f);
        speedBtn.setTypeface(Typeface.DEFAULT_BOLD);
        speedBtn.setPadding(dp(9), dp(5), dp(9), dp(5));
        speedBtn.setBackground(Theme.rect(0xFF1B1D24, 0xFF2E323D, dp(1), dp(8)));
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        spLp.leftMargin = dp(10);
        speedBtn.setLayoutParams(spLp);
        Spring.attachPressSpring(speedBtn, 0.94f);
        speedBtn.setOnClickListener(v -> {
            haptics.tick(v);
            cycleSpeed();
            scheduleAutoHideChrome();
        });
        transportRow.addView(speedBtn);

        mediaControlsBox.addView(transportRow);
        bottomBar.addView(mediaControlsBox);

        navRow = new LinearLayout(ctx);
        navRow.setOrientation(LinearLayout.HORIZONTAL);
        navRow.setGravity(Gravity.CENTER_VERTICAL);

        prevBtn = makeNavPill("chevron_left", "Prev", v -> {
            haptics.tick(v);
            if (mode == MODE_PDF) stepPdf(-1);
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

        compareBtn = new TextView(ctx);
        compareBtn.setText("Compare");
        compareBtn.setTextColor(0xFFD1D5DB);
        compareBtn.setTextSize(12);
        compareBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        compareBtn.setBackground(Theme.rect(0xFF1B1D24, Color.TRANSPARENT, 0, dp(8)));
        LinearLayout.LayoutParams cmpLp = new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cmpLp.leftMargin = dp(8);
        compareBtn.setLayoutParams(cmpLp);
        compareBtn.setVisibility(View.GONE);
        Spring.attachPressSpring(compareBtn, 0.94f);
        compareBtn.setOnClickListener(v -> {
            haptics.tick(v);
            toggleCompareMode();
        });
        navRow.addView(compareBtn);

        View spacer2 = new View(ctx);
        navRow.addView(spacer2, new LinearLayout.LayoutParams(0, dp(1), 1f));

        nextBtn = makeNavPill("chevron_right", "Next", v -> {
            haptics.tick(v);
            if (mode == MODE_PDF) stepPdf(1);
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

    private ImageView makeTransportIconBtn(String iconName, int boxDp, int iconDp, View.OnClickListener onClick) {
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, 0xFFE5E7EB).size(dp(iconDp)));
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(Theme.circle(0xFF1B1D24, 0xFF2E323D, dp(1)));
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(boxDp), dp(boxDp)));
        Spring.attachPressSpring(iv, 0.90f);
        iv.setOnClickListener(onClick);
        return iv;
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
        setChromeVisible(!chromeVisible);
    }

    private void setChromeVisible(boolean show) {
        if (chromeVisible == show) return;
        chromeVisible = show;
        float target = show ? 1f : 0f;
        int vis = show ? View.VISIBLE : View.GONE;
        if (show) {
            topBar.setVisibility(View.VISIBLE);
            bottomBar.setVisibility(View.VISIBLE);
        }
        topBar.animate().alpha(target).setDuration(150).withEndAction(() -> topBar.setVisibility(vis)).start();
        bottomBar.animate().alpha(target).setDuration(150).withEndAction(() -> bottomBar.setVisibility(vis)).start();
        updateCenterPlayVisibility();
        if (show) {
            scheduleAutoHideChrome();
        } else {
            mainHandler.removeCallbacks(autoHideChromeRunnable);
        }
    }

    private void scheduleAutoHideChrome() {
        mainHandler.removeCallbacks(autoHideChromeRunnable);
        if (mode == MODE_VIDEO && mediaPlaying && chromeVisible) {
            mainHandler.postDelayed(autoHideChromeRunnable, 3200L);
        }
    }

    private void applyModeChrome() {
        if (overlay == null) return;
        boolean isMedia = (mode == MODE_VIDEO || mode == MODE_AUDIO);
        zoomView.setVisibility((mode == MODE_IMAGE || mode == MODE_PDF) ? View.VISIBLE : View.GONE);
        videoStage.setVisibility(mode == MODE_VIDEO ? View.VISIBLE : View.GONE);
        audioStage.setVisibility(mode == MODE_AUDIO ? View.VISIBLE : View.GONE);
        mediaControlsBox.setVisibility(isMedia ? View.VISIBLE : View.GONE);
        zoomResetBtn.setVisibility(isMedia ? View.GONE : View.VISIBLE);
        if (compareBtn != null) {
            boolean canCompare = (mode == MODE_IMAGE && countGalleryImages() >= 2);
            compareBtn.setVisibility(canCompare ? View.VISIBLE : View.GONE);
            updateCompareButtonUi();
        }
        if (openExtBtn != null) openExtBtn.setVisibility(View.GONE);
        if (isMedia) {
            navRow.setVisibility(galleryItems.size() > 1 ? View.VISIBLE : View.GONE);
        } else {
            navRow.setVisibility(View.VISIBLE);
        }
        setChromeVisible(true);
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
        releaseMediaPlayer();
        stopAudioPulse();

        Models.MediaItem item = galleryItems.get(galleryIdx);
        boolean isVid = item.isVideo();
        boolean isAud = !isVid && item.isAudio();
        mode = isVid ? MODE_VIDEO : (isAud ? MODE_AUDIO : MODE_IMAGE);

        String fallbackName = isVid ? "Video" : (isAud ? "Audio" : "Image");
        String name = !item.name.isEmpty() ? item.name : fallbackName;
        currentFileName = name;
        currentMimeType = !item.mimeType.isEmpty()
            ? item.mimeType
            : (isVid ? "video/mp4" : (isAud ? "audio/mpeg" : "image/png"));
        currentRawBytes = null;

        applyModeChrome();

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
        currentMediaUrl = url;
        if (url.isEmpty()) {
            showError("No preview path available for this file.");
            return;
        }

        if (isVid || isAud) {
            startMediaPlayback(item, url, isVid);
            return;
        }

        showSpinner(true);
        zoomView.setBitmap(null);
        zoomView.setCompareBitmap(null);
        final long gen = ++activeLoadGen;
        ioExecutor.execute(() -> {
            try {
                byte[] raw = api.fetchRawBytes(url);
                Bitmap bmp = ApiClient.decodeSampledBitmap(raw, 2200);
                Bitmap beforeBmp = null;
                int prevImgIdx = findCompareTargetIndex();
                if (compareMode && prevImgIdx >= 0 && prevImgIdx != galleryIdx) {
                    String bUrl = resolveMediaUrl(galleryItems.get(prevImgIdx));
                    if (!bUrl.isEmpty()) {
                        try {
                            beforeBmp = ApiClient.decodeSampledBitmap(api.fetchRawBytes(bUrl), 2200);
                        } catch (Exception ignored) {}
                    }
                }
                final Bitmap finalBeforeBmp = beforeBmp;
                final int finalPrevIdx = prevImgIdx;
                mainHandler.post(() -> {
                    if (gen != activeLoadGen || !isVisible()) return;
                    showSpinner(false);
                    currentRawBytes = raw;
                    zoomView.setBitmap(bmp);
                    if (compareMode && finalBeforeBmp != null) {
                        zoomView.setCompareBitmap(finalBeforeBmp);
                        compareGalleryIdx = finalPrevIdx;
                    } else {
                        compareMode = false;
                        zoomView.setCompareBitmap(null);
                    }
                    updateCompareButtonUi();
                    Spring.pop(zoomView, 0.95f);
                    StringBuilder sub = new StringBuilder();
                    sub.append(bmp.getWidth()).append(" \u00d7 ").append(bmp.getHeight());
                    if (raw.length > 0) sub.append(" \u00b7 ").append(Models.formatBytesCompact(raw.length));
                    if (item.mimeType != null && !item.mimeType.isEmpty()) {
                        String shortFmt = item.mimeType.replace("image/", "").toUpperCase(Locale.US);
                        sub.append(" \u00b7 ").append(shortFmt);
                    }
                    if (compareMode && finalPrevIdx >= 0) {
                        sub.append(" \u00b7 Split vs #").append(finalPrevIdx + 1);
                    }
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

    private int countGalleryImages() {
        int c = 0;
        for (Models.MediaItem m : galleryItems) {
            if (m != null && m.isImage()) c++;
        }
        return c;
    }

    private int findCompareTargetIndex() {
        if (compareGalleryIdx >= 0 && compareGalleryIdx < galleryItems.size()
                && compareGalleryIdx != galleryIdx && galleryItems.get(compareGalleryIdx).isImage()) {
            return compareGalleryIdx;
        }
        for (int step = galleryIdx - 1; step >= 0; step--) {
            if (galleryItems.get(step).isImage()) return step;
        }
        for (int step = galleryItems.size() - 1; step > galleryIdx; step--) {
            if (galleryItems.get(step).isImage()) return step;
        }
        return -1;
    }

    private void updateCompareButtonUi() {
        if (compareBtn == null) return;
        if (compareMode) {
            compareBtn.setText("Split On");
            compareBtn.setTextColor(0xFFFFFFFF);
            compareBtn.setBackground(Theme.rect(0xFF2F7CF6, Color.TRANSPARENT, 0, dp(8)));
        } else {
            compareBtn.setText("Compare");
            compareBtn.setTextColor(0xFFD1D5DB);
            compareBtn.setBackground(Theme.rect(0xFF1B1D24, Color.TRANSPARENT, 0, dp(8)));
        }
    }

    private void toggleCompareMode() {
        if (mode != MODE_IMAGE || countGalleryImages() < 2) return;
        compareMode = !compareMode;
        if (!compareMode) {
            compareGalleryIdx = -1;
        } else {
            compareGalleryIdx = findCompareTargetIndex();
        }
        updateCompareButtonUi();
        loadCurrentGalleryItem();
    }

    private void startMediaPlayback(Models.MediaItem item, String relOrFullUrl, boolean isVideo) {
        final long gen = ++activeLoadGen;
        mediaPrepared = false;
        mediaPlaying = false;
        mediaCompleted = false;
        mediaDurationMs = 0;
        videoWidth = 0;
        videoHeight = 0;
        seekBar.setMax(1000);
        seekBar.setProgress(0);
        seekBar.setSecondaryProgress(0);
        elapsedTv.setText("0:00");
        durationTv.setText("0:00");
        updatePlaybackUi();
        showSpinner(true);

        if (isVideo) {
            videoPosterView.setImageDrawable(null);
            videoPosterView.setVisibility(View.GONE);
            String thumbUrl = resolveThumbUrl(item);
            if (!thumbUrl.isEmpty()) {
                ioExecutor.execute(() -> {
                    try {
                        Bitmap bmp = api.fetchBitmap(thumbUrl, 900);
                        mainHandler.post(() -> {
                            if (gen == activeLoadGen && isVisible() && mode == MODE_VIDEO && !mediaPlaying) {
                                videoPosterView.setImageBitmap(bmp);
                                videoPosterView.setAlpha(1f);
                                videoPosterView.setVisibility(View.VISIBLE);
                            }
                        });
                    } catch (Exception ignored) {}
                });
            }
        } else {
            audioTitleTv.setText(currentFileName);
            StringBuilder meta = new StringBuilder();
            meta.append(currentMimeType.toUpperCase(Locale.US).replace("AUDIO/", ""));
            if (item.sizeBytes > 0) meta.append(" \u00b7 ").append(Models.formatBytesCompact(item.sizeBytes));
            audioMetaTv.setText(meta.toString());
        }

        final String fullUrl = api.resolveUrl(relOrFullUrl);
        final Map<String, String> headers = api.getAuthHeaders();

        try {
            MediaPlayer mp = new MediaPlayer();
            mediaPlayer = mp;
            mp.setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(isVideo ? AudioAttributes.CONTENT_TYPE_MOVIE : AudioAttributes.CONTENT_TYPE_MUSIC)
                .build());
            if (isVideo && videoSurface != null) {
                mp.setSurface(videoSurface);
            }

            mp.setOnVideoSizeChangedListener((player, width, height) -> {
                if (gen != activeLoadGen) return;
                videoWidth = width;
                videoHeight = height;
                mainHandler.post(() -> {
                    updateVideoAspect();
                    if (width > 0 && height > 0) {
                        StringBuilder sub = new StringBuilder();
                        sub.append(width).append(" \u00d7 ").append(height);
                        if (item.sizeBytes > 0) sub.append(" \u00b7 ").append(Models.formatBytesCompact(item.sizeBytes));
                        subtitleTv.setText(sub.toString());
                    }
                });
            });

            mp.setOnBufferingUpdateListener((player, percent) -> {
                if (gen != activeLoadGen || !mediaPrepared || mediaDurationMs <= 0) return;
                seekBar.setSecondaryProgress(Math.round(mediaDurationMs * (percent / 100f)));
            });

            mp.setOnInfoListener((player, what, extra) -> {
                if (gen != activeLoadGen) return false;
                if (what == MediaPlayer.MEDIA_INFO_BUFFERING_START) {
                    showSpinner(true);
                } else if (what == MediaPlayer.MEDIA_INFO_BUFFERING_END) {
                    showSpinner(false);
                } else if (what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    showSpinner(false);
                    if (videoPosterView.getVisibility() == View.VISIBLE) {
                        videoPosterView.animate().alpha(0f).setDuration(180)
                            .withEndAction(() -> videoPosterView.setVisibility(View.GONE)).start();
                    }
                }
                return false;
            });

            mp.setOnPreparedListener(player -> {
                if (gen != activeLoadGen || !isVisible() || mediaPlayer != player) return;
                mediaPrepared = true;
                mediaCompleted = false;
                mediaDurationMs = Math.max(0, player.getDuration());
                showSpinner(false);
                seekBar.setMax(Math.max(1, mediaDurationMs));
                seekBar.setProgress(0);
                durationTv.setText(Models.formatMediaTimeMs(mediaDurationMs));
                elapsedTv.setText("0:00");
                if (item.sizeBytes > 0 && videoWidth <= 0) {
                    subtitleTv.setText(Models.formatMediaTimeMs(mediaDurationMs)
                        + " \u00b7 " + Models.formatBytesCompact(item.sizeBytes));
                }
                try {
                    player.setLooping(looping);
                    applyVolume();
                    player.start();
                    mediaPlaying = true;
                    if (playbackSpeed != 1.0f) {
                        applySpeedWhilePlaying(player);
                    }
                } catch (Exception ignored) {}
                if (mode == MODE_AUDIO) {
                    startAudioPulse();
                } else if (videoPosterView.getVisibility() == View.VISIBLE) {
                    videoPosterView.postDelayed(() -> {
                        if (gen == activeLoadGen && mediaPlaying && videoPosterView.getVisibility() == View.VISIBLE) {
                            videoPosterView.setVisibility(View.GONE);
                        }
                    }, 350L);
                }
                updatePlaybackUi();
                mainHandler.removeCallbacks(progressRunnable);
                mainHandler.post(progressRunnable);
                scheduleAutoHideChrome();
            });

            mp.setOnCompletionListener(player -> {
                if (gen != activeLoadGen) return;
                if (!looping) {
                    mediaPlaying = false;
                    mediaCompleted = true;
                    mainHandler.removeCallbacks(progressRunnable);
                    mainHandler.removeCallbacks(autoHideChromeRunnable);
                    stopAudioPulse();
                    if (mediaDurationMs > 0) {
                        seekBar.setProgress(mediaDurationMs);
                        elapsedTv.setText(Models.formatMediaTimeMs(mediaDurationMs));
                    }
                    setChromeVisible(true);
                    updatePlaybackUi();
                }
            });

            mp.setOnErrorListener((player, what, extra) -> {
                if (gen != activeLoadGen) return true;
                mediaPlaying = false;
                mediaPrepared = false;
                mainHandler.removeCallbacks(progressRunnable);
                stopAudioPulse();
                showError("Cannot stream this " + (isVideo ? "video" : "audio")
                    + " codec (" + what + "/" + extra + ").");
                return true;
            });

            mp.setDataSource(ctx, Uri.parse(fullUrl), headers);
            mp.prepareAsync();
        } catch (Exception e) {
            showError("Playback failed: " + e.getMessage());
        }
    }

    private void togglePlayPause() {
        if (mediaPlayer == null || !mediaPrepared) return;
        try {
            if (mediaPlaying) {
                mediaPlayer.pause();
                mediaPlaying = false;
                mainHandler.removeCallbacks(progressRunnable);
                mainHandler.removeCallbacks(autoHideChromeRunnable);
                stopAudioPulse();
            } else {
                if (mediaCompleted || (mediaDurationMs > 0 && mediaPlayer.getCurrentPosition() >= mediaDurationMs - 250)) {
                    mediaPlayer.seekTo(0);
                    seekBar.setProgress(0);
                    elapsedTv.setText("0:00");
                }
                mediaCompleted = false;
                mediaPlayer.start();
                mediaPlaying = true;
                if (playbackSpeed != 1.0f) {
                    applySpeedWhilePlaying(mediaPlayer);
                }
                if (mode == MODE_AUDIO) startAudioPulse();
                mainHandler.removeCallbacks(progressRunnable);
                mainHandler.post(progressRunnable);
                scheduleAutoHideChrome();
            }
            updatePlaybackUi();
        } catch (Exception ignored) {}
    }

    private void seekBy(int deltaMs) {
        if (mediaPlayer == null || !mediaPrepared) return;
        try {
            int cur = mediaPlayer.getCurrentPosition();
            int max = mediaDurationMs > 0 ? mediaDurationMs : Math.max(cur, mediaPlayer.getDuration());
            int target = Math.max(0, Math.min(max, cur + deltaMs));
            mediaPlayer.seekTo(target);
            mediaCompleted = false;
            seekBar.setProgress(target);
            elapsedTv.setText(Models.formatMediaTimeMs(target));
        } catch (Exception ignored) {}
    }

    private void cycleSpeed() {
        if (playbackSpeed < 1.1f && playbackSpeed > 0.9f) playbackSpeed = 1.5f;
        else if (playbackSpeed > 1.4f && playbackSpeed < 1.6f) playbackSpeed = 2.0f;
        else if (playbackSpeed > 1.9f) playbackSpeed = 0.5f;
        else playbackSpeed = 1.0f;

        if (mediaPlayer != null && mediaPrepared && mediaPlaying) {
            applySpeedWhilePlaying(mediaPlayer);
        }
        updatePlaybackUi();
    }

    private void applySpeedWhilePlaying(MediaPlayer player) {
        try {
            PlaybackParams pp = player.getPlaybackParams();
            pp.setSpeed(playbackSpeed);
            player.setPlaybackParams(pp);
        } catch (Exception ignored) {}
    }

    private void applyVolume() {
        if (mediaPlayer == null) return;
        try {
            float vol = muted ? 0f : 1f;
            mediaPlayer.setVolume(vol, vol);
        } catch (Exception ignored) {}
    }

    private void updatePlaybackUi() {
        if (playPauseBtn != null) {
            playPauseBtn.setImageDrawable(new AgIcons(mediaPlaying ? "pause" : "play", 0xFFFFFFFF).size(dp(22)));
        }
        if (centerPlayBtn != null) {
            centerPlayBtn.setImageDrawable(new AgIcons(mediaPlaying ? "pause" : "play", 0xFFF4F4F5).size(dp(26)));
            updateCenterPlayVisibility();
        }
        if (loopBtn != null) {
            loopBtn.setImageDrawable(new AgIcons("repeat", looping ? 0xFF60A5FA : 0xFFE5E7EB).size(dp(17)));
            loopBtn.setBackground(Theme.circle(looping ? 0x332F7CF6 : 0xFF1B1D24,
                looping ? 0xFF3B82F6 : 0xFF2E323D, dp(1)));
        }
        if (muteBtn != null) {
            muteBtn.setImageDrawable(new AgIcons(muted ? "volume_off" : "volume_on",
                muted ? 0xFFF87171 : 0xFFE5E7EB).size(dp(17)));
        }
        if (speedBtn != null) {
            String spLabel = playbackSpeed == 1.0f ? "1x"
                : (playbackSpeed == 2.0f ? "2x" : String.format(Locale.US, "%.1fx", playbackSpeed));
            speedBtn.setText(spLabel);
        }
    }

    private void updateCenterPlayVisibility() {
        if (centerPlayBtn == null) return;
        if (mode != MODE_VIDEO) {
            centerPlayBtn.setVisibility(View.GONE);
            return;
        }
        boolean show = !mediaPlaying || chromeVisible;
        centerPlayBtn.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void updateVideoAspect() {
        if (videoStage == null || videoTextureView == null) return;
        int sw = videoStage.getWidth();
        int sh = videoStage.getHeight();
        if (sw <= 0 || sh <= 0) return;
        if (videoWidth <= 0 || videoHeight <= 0) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) videoTextureView.getLayoutParams();
            if (lp.width != FrameLayout.LayoutParams.MATCH_PARENT || lp.height != FrameLayout.LayoutParams.MATCH_PARENT) {
                lp.width = FrameLayout.LayoutParams.MATCH_PARENT;
                lp.height = FrameLayout.LayoutParams.MATCH_PARENT;
                lp.gravity = Gravity.CENTER;
                videoTextureView.setLayoutParams(lp);
            }
            return;
        }
        float stageRatio = sw / (float) sh;
        float videoRatio = videoWidth / (float) videoHeight;
        int targetW;
        int targetH;
        if (videoRatio > stageRatio) {
            targetW = sw;
            targetH = Math.max(1, Math.round(sw / videoRatio));
        } else {
            targetH = sh;
            targetW = Math.max(1, Math.round(sh * videoRatio));
        }
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) videoTextureView.getLayoutParams();
        if (lp.width != targetW || lp.height != targetH) {
            lp.width = targetW;
            lp.height = targetH;
            lp.gravity = Gravity.CENTER;
            videoTextureView.setLayoutParams(lp);
        }
    }

    private void startAudioPulse() {
        stopAudioPulse();
        if (audioDiscView == null) return;
        audioPulseAnim = ObjectAnimator.ofFloat(audioDiscView, View.ALPHA, 1f, 0.72f);
        audioPulseAnim.setDuration(900L);
        audioPulseAnim.setRepeatMode(ValueAnimator.REVERSE);
        audioPulseAnim.setRepeatCount(ValueAnimator.INFINITE);
        audioPulseAnim.start();
    }

    private void stopAudioPulse() {
        if (audioPulseAnim != null) {
            audioPulseAnim.cancel();
            audioPulseAnim = null;
        }
        if (audioDiscView != null) {
            audioDiscView.setAlpha(1f);
        }
    }

    private void releaseMediaPlayer() {
        mainHandler.removeCallbacks(progressRunnable);
        mainHandler.removeCallbacks(autoHideChromeRunnable);
        mediaPrepared = false;
        mediaPlaying = false;
        mediaCompleted = false;
        if (mediaPlayer != null) {
            releasePlayer(mediaPlayer);
            mediaPlayer = null;
        }
    }

    private static void releasePlayer(MediaPlayer player) {
        if (player == null) return;
        try { player.setSurface(null); } catch (Exception ignored) {}
        try { player.reset(); } catch (Exception ignored) {}
        try { player.release(); } catch (Exception ignored) {}
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c == null) return;
        try { c.close(); } catch (Exception ignored) {}
    }

    private void releaseVideoSurface() {
        if (videoSurface != null) {
            try { videoSurface.release(); } catch (Exception ignored) {}
            videoSurface = null;
        }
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

    private String resolveThumbUrl(Models.MediaItem item) {
        if (item.thumbUrlPath != null && !item.thumbUrlPath.isEmpty()) return item.thumbUrlPath;
        return MarkdownRenderer.resolveVideoThumbUrl(activeConvId,
            !item.path.isEmpty() ? item.path : item.urlPath);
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
        closeQuietly(pdfRenderer);
        pdfRenderer = null;
        closeQuietly(pdfFd);
        pdfFd = null;
        if (activePdfBitmap != null) {
            if (!activePdfBitmap.isRecycled()) activePdfBitmap.recycle();
            activePdfBitmap = null;
        }
    }

    private void openExternallyFallback() {
        final String url = currentMediaUrl;
        final String fileName = currentFileName;
        final String mime = currentMimeType;
        if (url == null || url.isEmpty()) return;
        Toast.makeText(ctx, "Downloading for external player\u2026", Toast.LENGTH_SHORT).show();
        ioExecutor.execute(() -> {
            try {
                Uri uri = saveToMediaStore(null, url, fileName, mime);
                mainHandler.post(() -> {
                    try {
                        Intent view = new Intent(Intent.ACTION_VIEW);
                        view.setDataAndType(uri, mime != null && !mime.isEmpty() ? mime : "*/*");
                        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        ctx.startActivity(Intent.createChooser(view, "Open " + fileName));
                    } catch (Exception ex) {
                        Toast.makeText(ctx, "No external app found", Toast.LENGTH_SHORT).show();
                    }
                });
            } catch (Exception e) {
                mainHandler.post(() -> Toast.makeText(ctx, "Download failed: " + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        });
    }

    private Uri saveToMediaStore(byte[] bytes, String streamUrl, String fileName, String mime) throws Exception {
        ContentResolver cr = ctx.getContentResolver();
        ContentValues cv = new ContentValues();
        cv.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
        cv.put(MediaStore.MediaColumns.MIME_TYPE, mime);
        String lowMime = mime != null ? mime.toLowerCase(Locale.US) : "";
        boolean isImg = lowMime.startsWith("image/");
        boolean isVid = lowMime.startsWith("video/");
        boolean isAud = lowMime.startsWith("audio/");
        Uri collection;
        if (isImg) {
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Antigravity");
            collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        } else if (isVid) {
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/Antigravity");
            collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI;
        } else if (isAud) {
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/Antigravity");
            collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI;
        } else {
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Antigravity");
            collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI;
        }
        Uri uri = cr.insert(collection, cv);
        if (uri == null) throw new Exception("MediaStore rejected insert");
        try (OutputStream os = cr.openOutputStream(uri)) {
            if (os == null) throw new Exception("Cannot open output stream");
            if (bytes != null && bytes.length > 0) {
                os.write(bytes);
            } else {
                api.downloadStreamToOutput(streamUrl, os, 256L * 1024L * 1024L);
            }
        }
        return uri;
    }

    private void saveOrShare(boolean shareAfterSave) {
        final byte[] bytes = currentRawBytes;
        final String streamUrl = currentMediaUrl;
        final String fileName = currentFileName;
        final String mime = currentMimeType;
        if ((bytes == null || bytes.length == 0) && (streamUrl == null || streamUrl.isEmpty())) {
            Toast.makeText(ctx, "Still loading\u2026", Toast.LENGTH_SHORT).show();
            return;
        }
        if (bytes == null || bytes.length == 0) {
            Toast.makeText(ctx, shareAfterSave ? "Preparing share\u2026" : "Saving\u2026", Toast.LENGTH_SHORT).show();
        }
        ioExecutor.execute(() -> {
            try {
                Uri uri = saveToMediaStore(bytes, streamUrl, fileName, mime);
                String lowMime = mime != null ? mime.toLowerCase(Locale.US) : "";
                String folderMsg = lowMime.startsWith("image/") ? "Saved to Pictures/Antigravity"
                    : (lowMime.startsWith("video/") ? "Saved to Movies/Antigravity"
                    : (lowMime.startsWith("audio/") ? "Saved to Music/Antigravity" : "Saved to Downloads/Antigravity"));
                mainHandler.post(() -> {
                    if (shareAfterSave) {
                        Intent send = new Intent(Intent.ACTION_SEND);
                        send.setType(mime != null && !mime.isEmpty() ? mime : "*/*");
                        send.putExtra(Intent.EXTRA_STREAM, uri);
                        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        ctx.startActivity(Intent.createChooser(send, "Share " + fileName));
                    } else {
                        Toast.makeText(ctx, folderMsg, Toast.LENGTH_SHORT).show();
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
        if (openExtBtn != null) {
            openExtBtn.setVisibility((mode == MODE_VIDEO || mode == MODE_AUDIO) ? View.VISIBLE : View.GONE);
        }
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
        private Bitmap compareBitmap;
        private float splitRatio = 0.5f;
        private boolean draggingSplit = false;
        private final Paint splitLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint splitKnobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint labelTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float baseScale = 1f;
        private float minScale = 1f;
        private float maxScale = 6f;
        private boolean scalingNow = false;
        private TapListener tapListener;
        private FlingNavListener flingNavListener;

        ZoomImageView(Context ctx) {
            super(ctx);
            splitLinePaint.setColor(0xEEFFFFFF);
            splitLinePaint.setStrokeWidth(ctx.getResources().getDisplayMetrics().density * 2f);
            splitKnobPaint.setColor(0xFF2F7CF6);
            splitKnobPaint.setStyle(Paint.Style.FILL);
            labelBgPaint.setColor(0xB00A0B0E);
            labelTextPaint.setColor(0xFFF4F4F5);
            labelTextPaint.setTextSize(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 10.5f, ctx.getResources().getDisplayMetrics()));
            labelTextPaint.setTypeface(Typeface.DEFAULT_BOLD);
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

        void setCompareBitmap(Bitmap beforeBmp) {
            this.compareBitmap = beforeBmp;
            this.splitRatio = 0.5f;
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
            if (compareBitmap != null && bitmap != null && getWidth() > 0 && event.getPointerCount() == 1) {
                float hitSlop = getResources().getDisplayMetrics().density * 28f;
                float splitX = getWidth() * splitRatio;
                int act = event.getActionMasked();
                if (act == MotionEvent.ACTION_DOWN && Math.abs(event.getX() - splitX) <= hitSlop) {
                    draggingSplit = true;
                    return true;
                }
                if (draggingSplit) {
                    if (act == MotionEvent.ACTION_MOVE) {
                        splitRatio = Math.max(0.05f, Math.min(0.95f, event.getX() / getWidth()));
                        invalidate();
                        return true;
                    }
                    if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                        draggingSplit = false;
                        return true;
                    }
                }
            } else if (draggingSplit && event.getPointerCount() > 1) {
                draggingSplit = false;
            }
            boolean s = scaleDetector.onTouchEvent(event);
            boolean g = gestureDetector.onTouchEvent(event);
            return s || g || super.onTouchEvent(event);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (bitmap == null || bitmap.isRecycled()) return;
            if (compareBitmap != null && !compareBitmap.isRecycled() && getWidth() > 0) {
                float splitX = getWidth() * splitRatio;
                Matrix beforeMatrix = new Matrix(drawMatrix);
                if (compareBitmap.getWidth() != bitmap.getWidth() || compareBitmap.getHeight() != bitmap.getHeight()) {
                    float sx = (float) bitmap.getWidth() / Math.max(1f, compareBitmap.getWidth());
                    float sy = (float) bitmap.getHeight() / Math.max(1f, compareBitmap.getHeight());
                    float s = Math.min(sx, sy);
                    beforeMatrix.preScale(s, s);
                }
                canvas.save();
                canvas.clipRect(0f, 0f, splitX, getHeight());
                canvas.drawBitmap(compareBitmap, beforeMatrix, bmpPaint);
                canvas.restore();

                canvas.save();
                canvas.clipRect(splitX, 0f, getWidth(), getHeight());
                canvas.drawBitmap(bitmap, drawMatrix, bmpPaint);
                canvas.restore();

                float d = getResources().getDisplayMetrics().density;
                canvas.drawLine(splitX, 0f, splitX, getHeight(), splitLinePaint);
                float cy = getHeight() * 0.5f;
                canvas.drawCircle(splitX, cy, 15f * d, splitKnobPaint);
                canvas.drawCircle(splitX, cy, 15f * d, splitLinePaint);
                float pillPad = 7f * d;
                float topY = getHeight() * 0.14f;
                RectF bRect = new RectF(12f * d, topY, 72f * d, topY + 22f * d);
                canvas.drawRoundRect(bRect, 6f * d, 6f * d, labelBgPaint);
                canvas.drawText("BEFORE", bRect.left + pillPad, bRect.top + 15f * d, labelTextPaint);
                RectF aRect = new RectF(getWidth() - 68f * d, topY, getWidth() - 12f * d, topY + 22f * d);
                canvas.drawRoundRect(aRect, 6f * d, 6f * d, labelBgPaint);
                canvas.drawText("AFTER", aRect.left + pillPad, aRect.top + 15f * d, labelTextPaint);
            } else {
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
