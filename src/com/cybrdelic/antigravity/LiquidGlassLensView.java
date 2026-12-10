package com.cybrdelic.antigravity;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.RecordingCanvas;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.view.View;
import android.view.ViewTreeObserver;

/**
 * Hardware-accelerated Apple Liquid Glass optical lens View.
 * Samples the live backdrop pixels behind the floating glass element and applies:
 *  - Snappy GPU vibrancy + optical frosting (API 31+)
 *  - 3D curved meniscus SDF surface normals (AGSL API 33+)
 *  - Snell's Law interior magnification + curved-edge optical refraction
 *  - Multi-wavelength RGB chromatic dispersion + thin-film spectral diffraction
 *  - Schlick Fresnel specular reflection, studio overhead softbox arc, and edge caustics
 */
final class LiquidGlassLensView extends View {
    private static final String AGSL_LIQUID_LENS =
        "uniform shader uContent;\n" +
        "uniform float2 uSize;\n" +
        "uniform float4 uRadii;\n" + // tl, tr, br, bl
        "uniform float4 uTint;\n" +
        "uniform float4 uAccent;\n" +
        "uniform float  uDensity;\n" +
        "uniform float  uRefractPx;\n" +
        "uniform float  uDispersionPx;\n" +
        "uniform float  uPressed;\n" +
        "uniform float  uLightMode;\n" +
        "\n" +
        "float sdRoundBox(float2 p, float2 b, float4 r) {\n" +
        "    float2 rSide = (p.x > 0.0) ? float2(r.y, r.z) : float2(r.x, r.w);\n" +
        "    float rad = (p.y > 0.0) ? rSide.y : rSide.x;\n" +
        "    float2 q = abs(p) - b + rad;\n" +
        "    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - rad;\n" +
        "}\n" +
        "\n" +
        "half4 main(float2 fragCoord) {\n" +
        "    float2 size = max(uSize, float2(2.0, 2.0));\n" +
        "    float2 halfSize = size * 0.5;\n" +
        "    float2 p = fragCoord - halfSize;\n" +
        "    float maxR = min(halfSize.x, halfSize.y);\n" +
        "    float4 rr = clamp(uRadii, 0.0, maxR);\n" +
        "    float d = sdRoundBox(p, halfSize, rr);\n" +
        "\n" +
        "    float aa = smoothstep(0.9, -0.75, d);\n" +
        "    if (aa <= 0.001) return half4(0.0);\n" +
        "\n" +
        "    float2 uv = fragCoord / size;\n" +
        "    float rimDepth = max(0.0, -d);\n" +
        "    float bevelW = clamp(15.0 * uDensity, 4.0, maxR * 0.52);\n" +
        "    float t = clamp(rimDepth / max(bevelW, 1.0), 0.0, 1.0);\n" +
        "\n" +
        "    // Analytical SDF finite-difference outward gradient\n" +
        "    float eps = 1.6;\n" +
        "    float dx = sdRoundBox(p + float2(eps, 0.0), halfSize, rr) - sdRoundBox(p - float2(eps, 0.0), halfSize, rr);\n" +
        "    float dy = sdRoundBox(p + float2(0.0, eps), halfSize, rr) - sdRoundBox(p - float2(0.0, eps), halfSize, rr);\n" +
        "    float2 g = float2(dx, dy);\n" +
        "    float gLen = max(length(g), 0.0001);\n" +
        "    float2 grad = g / gLen;\n" +
        "\n" +
        "    // 3D hemispherical meniscus surface normal\n" +
        "    float edgeFactor = 1.0 - t;\n" +
        "    float slope = pow(edgeFactor, 1.15) * 0.92;\n" +
        "    float3 N = normalize(float3(grad * slope, mix(1.0, 0.34, pow(edgeFactor, 1.4))));\n" +
        "\n" +
        "    // 1. Optical Refraction: barrel/meniscus lens displacement + gentle interior magnification\n" +
        "    float2 maxCoord = max(size - float2(1.5, 1.5), float2(1.5, 1.5));\n" +
        "    float2 minCoord = float2(1.5, 1.5);\n" +
        "    float bend = pow(edgeFactor, 1.45) * (uRefractPx * (1.0 + uPressed * 0.25));\n" +
        "    float2 interiorMag = (fragCoord - halfSize) * 0.026;\n" +
        "    float2 baseSample = fragCoord - grad * bend - interiorMag;\n" +
        "\n" +
        "    // 2. Chromatic Dispersion (R / G / B split along curved meniscus bevel)\n" +
        "    float radialDisp = length(uv - 0.5) * 0.28;\n" +
        "    float disp = (pow(edgeFactor, 1.25) * 0.85 + radialDisp * 0.35) * uDispersionPx;\n" +
        "    float2 dispDir = grad * disp;\n" +
        "    half4 sR = uContent.eval(clamp(baseSample + dispDir, minCoord, maxCoord));\n" +
        "    half4 sG = uContent.eval(clamp(baseSample, minCoord, maxCoord));\n" +
        "    half4 sB = uContent.eval(clamp(baseSample - dispDir, minCoord, maxCoord));\n" +
        "    float3 refracted = float3(sR.r, sG.g, sB.b);\n" +
        "\n" +
        "    // Total-internal-reflection bounce sample from opposite inner edge\n" +
        "    half4 tirSample = uContent.eval(clamp(fragCoord + grad * (7.5 * uDensity), minCoord, maxCoord));\n" +
        "    float edgeBounce = exp(-pow((rimDepth - 3.0 * uDensity) / max(3.2 * uDensity, 1.0), 2.0));\n" +
        "    refracted = mix(refracted, max(refracted, float3(tirSample.rgb) * 1.04), edgeBounce * 0.26);\n" +
        "\n" +
        "    // Beer-Lambert smoked dark crystal absorption\n" +
        "    float3 transmitted = refracted * (uLightMode > 0.5 ? 1.0 : 0.72);\n" +
        "\n" +
        "    // 3. Schlick Fresnel + Studio Overhead Specular Reflection Arc\n" +
        "    float ndotv = clamp(N.z, 0.0, 1.0);\n" +
        "    float fresnel = 0.03 + 0.97 * pow(1.0 - ndotv, 2.9);\n" +
        "    float3 R = reflect(float3(0.0, 0.0, -1.0), N);\n" +
        "    float studioBand = exp(-pow((R.y + 0.36) * 3.6, 2.0)) * clamp(0.75 - abs(R.x) * 0.45, 0.0, 1.0);\n" +
        "    float specLobe = pow(max(dot(R, normalize(float3(-0.32, -0.78, 0.54))), 0.0), 18.0);\n" +
        "    float botBounceLobe = pow(max(dot(R, normalize(float3(0.45, 0.72, 0.52))), 0.0), 10.0);\n" +
        "\n" +
        "    // 4. Thin-film Spectral Diffraction iridescence along the grazing meniscus rim\n" +
        "    float phase = dot(grad, float2(1.35, 0.95)) * 4.2 + edgeFactor * 6.0 + (uv.x * 2.4 - uv.y * 1.6);\n" +
        "    float3 spectral = 0.5 + 0.5 * cos(phase + float3(0.0, 2.094, 4.188));\n" +
        "    float diffMask = pow(edgeFactor, 1.75) * fresnel;\n" +
        "    float sceneLum = dot(refracted, float3(0.299, 0.587, 0.114));\n" +
        "    float3 diffraction = spectral * diffMask * (0.14 + 0.30 * sceneLum);\n" +
        "\n" +
        "    // 5. Smoked optical tinting + subtle directional rim highlight\n" +
        "    float3 col = mix(transmitted, uTint.rgb, clamp(uTint.a + uPressed * 0.08, 0.0, 0.96));\n" +
        "    float topMeniscus = exp(-rimDepth / max(1.8 * uDensity, 1.0))\n" +
        "                      * exp(-pow(uv.y / 0.28, 2.0))\n" +
        "                      * (0.45 + 0.55 * sin(clamp(uv.x, 0.0, 1.0) * 3.14159));\n" +
        "    float3 refCol = mix(float3(0.88, 0.93, 1.0), uAccent.rgb, 0.28);\n" +
        "    col += refCol * (fresnel * (0.09 + 0.26 * studioBand) + specLobe * 0.20 + topMeniscus * (uLightMode > 0.5 ? 0.30 : 0.13));\n" +
        "    col += uAccent.rgb * (botBounceLobe * 0.12 * fresnel);\n" +
        "    col += diffraction;\n" +
        "\n" +
        "    // Soft refined Fresnel perimeter (subtle optical edge, never stark white)\n" +
        "    float strokeMask = smoothstep(0.9 * uDensity, 0.0, rimDepth);\n" +
        "    float rimDir = clamp(1.0 - (uv.x * 0.45 + uv.y * 0.60), 0.14, 1.0);\n" +
        "    float3 crispRim = mix(uAccent.rgb * 0.55 + 0.18, float3(0.84, 0.90, 0.98), rimDir * 0.68);\n" +
        "    col = mix(col, crispRim + diffraction * 0.35, strokeMask * mix(0.06, 0.24, rimDir));\n" +
        "\n" +
        "    float frostMask = smoothstep(0.78, 0.90, uTint.a);\n" +
        "    float grain = fract(sin(dot(fragCoord, float2(12.9898, 78.233))) * 43758.5453) - 0.5;\n" +
        "    col += grain * frostMask * (uLightMode > 0.5 ? 0.008 : 0.015);\n" +
        "    col = clamp(col, 0.0, 1.0);\n" +
        "    return half4(half3(col * aa), half(aa));\n" +
        "}\n";

    private final float density;
    private GiBackdropView giSource;
    private View backdropSource;
    private float[] radiiPx = new float[]{48f, 48f, 48f, 48f};
    private float blurPx = 14f;
    private float refractDp = 18f;
    private float dispersionDp = 3.6f;
    private int tintColor = 0xAA16181F;
    private int accentColor = 0xFF60A5FA;
    private boolean lightMode = false;
    private boolean pressedState = false;

    private boolean drawing = false;
    private boolean nodeDirty = true;
    private float appliedBlurPx = -1f;
    private int lastW = -1;
    private int lastH = -1;
    private int cachedNodeW = -1;
    private int cachedNodeH = -1;
    private static final float BLUR_DOWNSCALE = 0.35f;

    private final int[] selfLoc = new int[2];
    private final int[] srcLoc = new int[2];
    private final int[] vpLoc = new int[2];
    private RuntimeShader lensShader;
    private RenderNode blurBackdropNode;
    private int lastDrawnScrollY = Integer.MIN_VALUE;
    private int lastDrawnWinY = Integer.MIN_VALUE;
    private int lastDrawnContentH = Integer.MIN_VALUE;
    private long lastRecordAtMs = 0L;
    private boolean preDrawAttached = false;

    private final ViewTreeObserver.OnPreDrawListener preDrawListener = new ViewTreeObserver.OnPreDrawListener() {
        @Override
        public boolean onPreDraw() {
            if (!drawing && LiveBlurBackdropView.hasBackdropMoved(LiquidGlassLensView.this, backdropSource, srcLoc,
                    lastDrawnScrollY, lastDrawnWinY, lastDrawnContentH)) {
                invalidate();
            }
            return true;
        }
    };

    private final Paint fallbackFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path fallbackPath = new Path();
    private final RectF fallbackBounds = new RectF();

    LiquidGlassLensView(Context ctx) {
        super(ctx);
        this.density = ctx.getResources().getDisplayMetrics().density;
        setWillNotDraw(false);
        this.fallbackStrokePaint.setStyle(Paint.Style.STROKE);
        this.fallbackStrokePaint.setStrokeWidth(Math.max(1f, 1.15f * density));
        if (Build.VERSION.SDK_INT >= 31) {
            this.blurBackdropNode = new RenderNode("cybr-lens-blur");
        }
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                this.lensShader = new RuntimeShader(AGSL_LIQUID_LENS);
            } catch (Throwable ignored) {
                this.lensShader = null;
            }
        }
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    void setSources(GiBackdropView gi, View backdropSource) {
        this.giSource = gi;
        this.backdropSource = backdropSource;
        this.nodeDirty = true;
        invalidate();
    }

    void setOptics(float tlDp, float trDp, float brDp, float blDp,
                   float blurPx, float refractDp, float dispersionDp,
                   int tintColor, int accentColor, boolean lightMode) {
        this.radiiPx = new float[]{
            tlDp * density, trDp * density, brDp * density, blDp * density
        };
        this.blurPx = Math.max(0f, Math.min(64f, blurPx));
        this.refractDp = refractDp;
        this.dispersionDp = dispersionDp;
        this.tintColor = tintColor;
        this.accentColor = accentColor;
        this.lightMode = lightMode;
        this.appliedBlurPx = -1f;
        this.lastW = -1;
        this.nodeDirty = true;
        updateRenderEffect(getWidth(), getHeight());
        invalidate();
    }

    void setBlurRadiusPx(float px) {
        float c = Math.max(0f, Math.min(64f, px));
        if (Math.abs(c - blurPx) >= 0.4f) {
            blurPx = c;
            appliedBlurPx = -1f;
            nodeDirty = true;
            updateRenderEffect(getWidth(), getHeight());
            invalidate();
        }
    }

    void setPressedState(boolean pressed) {
        if (pressedState != pressed) {
            pressedState = pressed;
            if (Build.VERSION.SDK_INT >= 33 && lensShader != null) {
                updateRenderEffect(getWidth(), getHeight());
            }
            invalidate();
        }
    }

    void requestRefresh() {
        if (!drawing && getVisibility() == VISIBLE && isAttachedToWindow()) {
            nodeDirty = true;
            lastRecordAtMs = 0L;
            invalidate();
        }
    }

    void notifyScrollMoved() {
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
        nodeDirty = true;
        updateRenderEffect(w, h);
    }

    private static void setRgba(RuntimeShader sh, String name, int color) {
        if (Build.VERSION.SDK_INT >= 33 && sh != null) {
            sh.setFloatUniform(
                name,
                Color.red(color) / 255f,
                Color.green(color) / 255f,
                Color.blue(color) / 255f,
                Color.alpha(color) / 255f
            );
        }
    }

    private void updateRenderEffect(int w, int h) {
        if (Build.VERSION.SDK_INT < 31 || w <= 0 || h <= 0) return;

        float q = Math.round(blurPx * 2f) / 2f;
        boolean sizeChanged = (w != lastW || h != lastH);
        if (!sizeChanged && Math.abs(q - appliedBlurPx) < 0.4f && lensShader == null) return;

        appliedBlurPx = q;
        lastW = w;
        lastH = h;

        ColorMatrix cm = new ColorMatrix();
        cm.setSaturation(Color.alpha(tintColor) >= 205 ? 1.10f : 1.38f);
        RenderEffect satFx = RenderEffect.createColorFilterEffect(new ColorMatrixColorFilter(cm));
        float scaledBlur = Math.max(0.5f, q * BLUR_DOWNSCALE);
        RenderEffect blurChain = q > 0.5f
            ? RenderEffect.createChainEffect(
                RenderEffect.createBlurEffect(scaledBlur, scaledBlur, Shader.TileMode.CLAMP), satFx)
            : satFx;

        if (blurBackdropNode != null) {
            blurBackdropNode.setRenderEffect(blurChain);
        }

        if (Build.VERSION.SDK_INT >= 33 && lensShader != null) {
            try {
                lensShader.setFloatUniform("uSize", (float) w, (float) h);
                lensShader.setFloatUniform("uRadii", radiiPx[0], radiiPx[1], radiiPx[2], radiiPx[3]);
                setRgba(lensShader, "uTint", tintColor);
                setRgba(lensShader, "uAccent", accentColor);
                lensShader.setFloatUniform("uDensity", density);
                lensShader.setFloatUniform("uRefractPx", refractDp * density);
                lensShader.setFloatUniform("uDispersionPx", dispersionDp * density);
                lensShader.setFloatUniform("uPressed", pressedState ? 1f : 0f);
                lensShader.setFloatUniform("uLightMode", lightMode ? 1f : 0f);
                RenderEffect lensFx = RenderEffect.createRuntimeShaderEffect(lensShader, "uContent");
                setRenderEffect(lensFx);
                return;
            } catch (Throwable ignored) {
                lensShader = null;
            }
        }
        if (blurBackdropNode != null) {
            setRenderEffect(null);
        } else {
            setRenderEffect(blurChain);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        if (drawing) return;
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        if (Build.VERSION.SDK_INT >= 33 && lensShader != null) {
            if (blurBackdropNode != null && canvas.isHardwareAccelerated()) {
                int sw = Math.max(2, Math.round(w * BLUR_DOWNSCALE));
                int sh = Math.max(2, Math.round(h * BLUR_DOWNSCALE));
                long nowMs = android.os.SystemClock.uptimeMillis();
                boolean moved = LiveBlurBackdropView.hasBackdropMoved(
                    this, backdropSource, srcLoc, lastDrawnScrollY, lastDrawnWinY, lastDrawnContentH);
                boolean throttleOk = nodeDirty || cachedNodeW != sw || cachedNodeH != sh
                    || !blurBackdropNode.hasDisplayList() || (nowMs - lastRecordAtMs) >= 28L;
                if ((nodeDirty || moved || cachedNodeW != sw || cachedNodeH != sh || !blurBackdropNode.hasDisplayList()) && throttleOk) {
                    drawing = true;
                    try {
                        updateRenderEffect(w, h);
                        blurBackdropNode.setPosition(0, 0, sw, sh);
                        blurBackdropNode.setClipToBounds(true);
                        RecordingCanvas rc = blurBackdropNode.beginRecording(sw, sh);
                        try {
                            if (giSource != null) {
                                giSource.drawStaticInto(rc);
                            } else {
                                rc.drawColor(lightMode ? 0xFFF5F5F7 : 0xFF0A0B0E);
                            }
                            rc.scale(sw / (float) w, sh / (float) h);
                            if (backdropSource != null) {
                                getLocationInWindow(selfLoc);
                                int[] stateOut = new int[3];
                                LiveBlurBackdropView.drawBackdropSlice(
                                    rc, this, w, h, selfLoc, backdropSource, vpLoc, srcLoc, stateOut);
                                lastDrawnScrollY = stateOut[0];
                                lastDrawnWinY = stateOut[1];
                                lastDrawnContentH = stateOut[2];
                            }
                        } finally {
                            blurBackdropNode.endRecording();
                        }
                        cachedNodeW = sw;
                        cachedNodeH = sh;
                        lastRecordAtMs = nowMs;
                        nodeDirty = false;
                    } finally {
                        drawing = false;
                    }
                }
                int save = canvas.save();
                canvas.scale(w / (float) sw, h / (float) sh);
                canvas.drawRenderNode(blurBackdropNode);
                canvas.restoreToCount(save);
                return;
            }
            drawing = true;
            try {
                getLocationInWindow(selfLoc);
                if (giSource != null && giSource.getWidth() > 0 && giSource.getHeight() > 0) {
                    giSource.drawStaticInto(canvas);
                } else {
                    canvas.drawColor(lightMode ? 0xFFF5F5F7 : 0xFF0A0B0E);
                }

                if (backdropSource != null) {
                    int[] stateOut = new int[3];
                    LiveBlurBackdropView.drawBackdropSlice(canvas, this, w, h, selfLoc, backdropSource, vpLoc, srcLoc, stateOut);
                    lastDrawnScrollY = stateOut[0];
                    lastDrawnWinY = stateOut[1];
                    lastDrawnContentH = stateOut[2];
                }
            } finally {
                drawing = false;
            }
            return;
        }

        // Clean vector fallback on API 29-32
        fallbackBounds.set(0f, 0f, w, h);
        fallbackPath.reset();
        fallbackPath.addRoundRect(fallbackBounds, new float[]{
            radiiPx[0], radiiPx[0], radiiPx[1], radiiPx[1],
            radiiPx[2], radiiPx[2], radiiPx[3], radiiPx[3]
        }, Path.Direction.CW);
        fallbackFillPaint.setColor(tintColor);
        canvas.drawPath(fallbackPath, fallbackFillPaint);
        fallbackStrokePaint.setColor(Theme.blendColor(lightMode ? 0xD0FFFFFF : 0x60FFFFFF, accentColor, 0.25f));
        canvas.drawPath(fallbackPath, fallbackStrokePaint);
    }
}
