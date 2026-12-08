package com.cybrdelic.antigravity;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.RenderEffect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ScrollView;

/**
 * Live hardware-accelerated backdrop blur surface placed behind floating Liquid Glass bars.
 * Captures the underlying GI backdrop and scrolling container on demand, boosts vibrancy,
 * runs GPU RenderEffect blur, and feathers the inner edge seamlessly with AGSL on API 33+.
 */
final class LiveBlurBackdropView extends View {
    private static final String AGSL_FEATHER =
        "uniform shader uContent;\n" +
        "uniform float2 uResolution;\n" +
        "uniform float  uFadeBottom;\n" +
        "\n" +
        "half4 main(float2 fragCoord) {\n" +
        "    half4 c = uContent.eval(fragCoord);\n" +
        "    float h = max(uResolution.y, 1.0);\n" +
        "    float mask;\n" +
        "    if (uFadeBottom > 0.5) {\n" +
        "        mask = smoothstep(h, h * 0.54, fragCoord.y);\n" +
        "    } else {\n" +
        "        mask = smoothstep(0.0, h * 0.18, fragCoord.y);\n" +
        "    }\n" +
        "    half m = half(clamp(mask, 0.0, 1.0));\n" +
        "    return half4(c.rgb * m, c.a * m);\n" +
        "}\n";

    private GiBackdropView giSource;
    private View scrollSource;
    private boolean fadeBottomEdge = true;
    private float blurRadiusPx = 28f;
    private float appliedBlurPx = -1f;
    private boolean drawing = false;

    private final int[] selfLoc = new int[2];
    private final int[] srcLoc = new int[2];
    private final int[] vpLoc = new int[2];
    private RuntimeShader featherShader;
    private int lastShaderW = -1;
    private int lastShaderH = -1;
    private int lastDrawnScrollY = Integer.MIN_VALUE;
    private int lastDrawnWinY = Integer.MIN_VALUE;
    private int lastDrawnContentH = Integer.MIN_VALUE;
    private boolean preDrawAttached = false;

    static boolean hasBackdropMoved(View hostView, View scrollSource, int[] srcLoc,
                                    int lastScrollY, int lastWinY, int lastContentH) {
        if (!hostView.isShown() || scrollSource == null || !scrollSource.isShown()) return false;
        View target = (scrollSource instanceof ScrollView && ((ViewGroup) scrollSource).getChildCount() > 0)
            ? ((ViewGroup) scrollSource).getChildAt(0)
            : scrollSource;
        target.getLocationInWindow(srcLoc);
        int sy = scrollSource.getScrollY();
        int wy = srcLoc[1];
        int ch = target.getHeight();
        return sy != lastScrollY || wy != lastWinY || ch != lastContentH;
    }

    static void drawBackdropSlice(Canvas canvas, View hostView, int viewW, int viewH,
                                  int[] selfLoc, View backdropSource, int[] vpLoc, int[] srcLoc,
                                  int[] drawnStateOut) {
        if (backdropSource == null || !backdropSource.isShown()
                || backdropSource.getWidth() <= 0 || backdropSource.getHeight() <= 0) {
            return;
        }
        View content = (backdropSource instanceof ScrollView && ((ViewGroup) backdropSource).getChildCount() > 0)
            ? ((ViewGroup) backdropSource).getChildAt(0)
            : backdropSource;
        backdropSource.getLocationInWindow(vpLoc);
        content.getLocationInWindow(srcLoc);
        drawnStateOut[0] = backdropSource.getScrollY();
        drawnStateOut[1] = srcLoc[1];
        drawnStateOut[2] = content.getHeight();

        int vpL = vpLoc[0] - selfLoc[0];
        int vpT = vpLoc[1] - selfLoc[1];
        int vpR = vpL + backdropSource.getWidth();
        int vpB = vpT + backdropSource.getHeight();
        int clipL = Math.max(0, vpL);
        int clipT = Math.max(0, vpT);
        int clipR = Math.min(viewW, vpR);
        int clipB = Math.min(viewH, vpB);
        if (clipR <= clipL || clipB <= clipT) return;

        int originX = srcLoc[0] - selfLoc[0];
        int originY = srcLoc[1] - selfLoc[1];
        int save = canvas.save();
        canvas.clipRect(clipL, clipT, clipR, clipB);
        canvas.translate(originX, originY);

        if (backdropSource instanceof ScrollView && content instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) content;
            int localTop = (clipT - originY) - 64;
            int localBot = (clipB - originY) + 64;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View child = vg.getChildAt(i);
                if (child.getVisibility() != VISIBLE) continue;
                float cTop = child.getTop() + child.getTranslationY();
                float cBot = child.getBottom() + child.getTranslationY();
                if (cBot < localTop || cTop > localBot) continue;
                int cs = canvas.save();
                canvas.translate(child.getLeft() + child.getTranslationX(), child.getTop() + child.getTranslationY());
                child.draw(canvas);
                canvas.restoreToCount(cs);
            }
        } else {
            content.draw(canvas);
        }
        canvas.restoreToCount(save);
    }

    private final ViewTreeObserver.OnPreDrawListener preDrawListener = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            if (!drawing && hasBackdropMoved(LiveBlurBackdropView.this, scrollSource, srcLoc,
                    lastDrawnScrollY, lastDrawnWinY, lastDrawnContentH)) {
                invalidate();
            }
            return true;
        }
    };

    LiveBlurBackdropView(Context ctx) {
        super(ctx);
        setWillNotDraw(false);
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                featherShader = new RuntimeShader(AGSL_FEATHER);
            } catch (Throwable ignored) {
                featherShader = null;
            }
        }
    }

    void setSources(GiBackdropView gi, View scrollContent, boolean fadeBottomEdge) {
        this.giSource = gi;
        this.scrollSource = scrollContent;
        this.fadeBottomEdge = fadeBottomEdge;
        this.appliedBlurPx = -1f;
        this.lastShaderW = -1;
        updateRenderEffect(getWidth(), getHeight());
        invalidate();
    }

    void setBlurRadiusPx(float px) {
        float clamped = Math.max(0f, Math.min(48f, px));
        if (Math.abs(clamped - blurRadiusPx) >= 0.4f) {
            blurRadiusPx = clamped;
            appliedBlurPx = -1f;
            updateRenderEffect(getWidth(), getHeight());
            invalidate();
        }
    }

    void requestRefresh() {
        if (!drawing && getVisibility() == VISIBLE && isAttachedToWindow()) {
            invalidate();
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!preDrawAttached) {
            getViewTreeObserver().addOnPreDrawListener(preDrawListener);
            preDrawAttached = true;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        if (preDrawAttached) {
            getViewTreeObserver().removeOnPreDrawListener(preDrawListener);
            preDrawAttached = false;
        }
        super.onDetachedFromWindow();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        setMeasuredDimension(
            resolveSizeAndState(0, widthMeasureSpec, 0),
            resolveSizeAndState(0, heightMeasureSpec, 0)
        );
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateRenderEffect(w, h);
    }

    private void updateRenderEffect(int w, int h) {
        if (Build.VERSION.SDK_INT < 31) return;
        float q = Math.round(blurRadiusPx * 2f) / 2f;
        boolean sizeChanged = (w != lastShaderW || h != lastShaderH);
        if (!sizeChanged && Math.abs(q - appliedBlurPx) < 0.4f) return;

        appliedBlurPx = q;
        lastShaderW = w;
        lastShaderH = h;

        if (q <= 0.5f) {
            setRenderEffect(null);
            return;
        }

        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(1.38f);
        RenderEffect satFx = RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(cm));
        RenderEffect blurFx = RenderEffect.createBlurEffect(q, q, Shader.TileMode.CLAMP);
        RenderEffect chain = RenderEffect.createChainEffect(blurFx, satFx);

        if (Build.VERSION.SDK_INT >= 33 && featherShader != null && w > 0 && h > 0) {
            try {
                featherShader.setFloatUniform("uResolution", (float) w, (float) h);
                featherShader.setFloatUniform("uFadeBottom", fadeBottomEdge ? 1f : 0f);
                RenderEffect featherFx = RenderEffect.createRuntimeShaderEffect(featherShader, "uContent");
                setRenderEffect(RenderEffect.createChainEffect(featherFx, chain));
                return;
            } catch (Throwable ignored) {
                featherShader = null;
            }
        }
        setRenderEffect(chain);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (drawing) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        drawing = true;
        try {
            getLocationInWindow(selfLoc);

            if (giSource != null && giSource.getWidth() > 0 && giSource.getHeight() > 0) {
                giSource.getLocationInWindow(srcLoc);
                int save = canvas.save();
                canvas.translate(srcLoc[0] - selfLoc[0], srcLoc[1] - selfLoc[1]);
                giSource.drawStaticInto(canvas);
                canvas.restoreToCount(save);
            }

            if (scrollSource != null) {
                int[] stateOut = new int[3];
                drawBackdropSlice(canvas, this, w, h, selfLoc, scrollSource, vpLoc, srcLoc, stateOut);
                lastDrawnScrollY = stateOut[0];
                lastDrawnWinY = stateOut[1];
                lastDrawnContentH = stateOut[2];
            }
        } finally {
            drawing = false;
        }
    }
}
