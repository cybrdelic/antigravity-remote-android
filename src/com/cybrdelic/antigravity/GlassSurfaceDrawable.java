package com.cybrdelic.antigravity;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.RecordingCanvas;
import android.graphics.RenderNode;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.Build;

/**
 * Photorealistic Apple Liquid Glass + ChatGPT mobile optical surface Drawable.
 * Evaluates exact per-corner rounded-rect SDF refraction in AGSL on Android 13+ (API 33+)
 * with layered internal depth, curved meniscus specular dome, chromatic inner bevel,
 * and directional Fresnel rim + bounce catchlight (Canvas multi-pass fallback on API 29-32).
 */
final class GlassSurfaceDrawable extends Drawable {
    private static final String AGSL_LIQUID_GLASS =
        "uniform float2 uSize;\n" +
        "uniform float4 uRadii;\n" + // tr, br, tl, bl mapped nicely below
        "uniform float4 uFill;\n" +
        "uniform float4 uHighlight;\n" +
        "uniform float4 uBounce;\n" +
        "uniform float4 uRimTop;\n" +
        "uniform float4 uRimBot;\n" +
        "uniform float  uDensity;\n" +
        "uniform float  uStrokePx;\n" +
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
        "    float2 halfSize = max(uSize * 0.5, float2(1.0, 1.0));\n" +
        "    float2 p = fragCoord - halfSize;\n" +
        "    float maxR = min(halfSize.x, halfSize.y);\n" +
        "    float4 rr = clamp(uRadii, 0.0, maxR);\n" +
        "    float d = sdRoundBox(p, halfSize, rr);\n" +
        "\n" +
        "    float aa = smoothstep(0.9, -0.75, d);\n" +
        "    if (aa <= 0.001) return half4(0.0);\n" +
        "\n" +
        "    float2 uv = fragCoord / max(uSize, float2(1.0, 1.0));\n" +
        "    float rimDepth = max(0.0, -d);\n" +
        "    float bevelW = clamp(12.0 * uDensity, 3.0, maxR * 0.5);\n" +
        "    float t = clamp(rimDepth / max(bevelW, 1.0), 0.0, 1.0);\n" +
        "    float edgeFactor = 1.0 - t;\n" +
        "\n" +
        "    float eps = 1.5;\n" +
        "    float dx = sdRoundBox(p + float2(eps, 0.0), halfSize, rr) - sdRoundBox(p - float2(eps, 0.0), halfSize, rr);\n" +
        "    float dy = sdRoundBox(p + float2(0.0, eps), halfSize, rr) - sdRoundBox(p - float2(0.0, eps), halfSize, rr);\n" +
        "    float2 g = float2(dx, dy);\n" +
        "    float2 grad = g / max(length(g), 0.0001);\n" +
        "    float3 N = normalize(float3(grad * pow(edgeFactor, 1.15) * 0.88, mix(1.0, 0.36, pow(edgeFactor, 1.4))));\n" +
        "\n" +
        "    // 1. Optical glass base body + vertical refraction depth\n" +
        "    float3 bodyCol = mix(uFill.rgb * (uLightMode > 0.5 ? 1.03 : 1.02),\n" +
        "                         uFill.rgb * (uLightMode > 0.5 ? 0.96 : 0.76),\n" +
        "                         clamp(uv.y, 0.0, 1.0));\n" +
        "    float bodyAlpha = clamp(uFill.a + uPressed * 0.09, 0.0, 0.98);\n" +
        "\n" +
        "    // 2. 3D Fresnel + Overhead studio softbox reflection arc + meniscus reflection\n" +
        "    float fresnel = 0.03 + 0.97 * pow(1.0 - clamp(N.z, 0.0, 1.0), 3.0);\n" +
        "    float3 R = reflect(float3(0.0, 0.0, -1.0), N);\n" +
        "    float studioBand = exp(-pow((R.y + 0.36) * 3.5, 2.0)) * clamp(0.72 - abs(R.x) * 0.45, 0.0, 1.0);\n" +
        "    float meniscus = exp(-rimDepth / max(2.0 * uDensity, 1.0))\n" +
        "                   * exp(-pow(uv.y / 0.26, 2.0))\n" +
        "                   * (0.45 + 0.55 * sin(clamp(uv.x, 0.0, 1.0) * 3.14159));\n" +
        "    float sheen = clamp(1.0 - (uv.x * 0.55 + uv.y * 0.92), 0.0, 1.0);\n" +
        "    sheen = pow(sheen, 2.2) * (uLightMode > 0.5 ? 0.16 : 0.06);\n" +
        "\n" +
        "    // 3. Thin-film spectral diffraction & chromatic inner bevel\n" +
        "    float phase = dot(grad, float2(1.3, 0.9)) * 4.2 + edgeFactor * 6.0 + (uv.x * 2.2 - uv.y * 1.4);\n" +
        "    float3 spectral = 0.5 + 0.5 * cos(phase + float3(0.0, 2.094, 4.188));\n" +
        "    float bevelBand = exp(-pow((rimDepth - 3.2 * uDensity) / max(3.0 * uDensity, 1.0), 2.0));\n" +
        "    float topLeftDir = clamp(0.68 - uv.x * 0.42 - uv.y * 0.54, 0.0, 1.0);\n" +
        "    float botRightDir = clamp(uv.x * 0.52 + uv.y * 0.48 - 0.36, 0.0, 1.0);\n" +
        "    float3 innerCaustic = (uHighlight.rgb + spectral * 0.12) * bevelBand * topLeftDir * (uLightMode > 0.5 ? 0.28 : 0.16)\n" +
        "                        + (uBounce.rgb + spectral * 0.10) * bevelBand * botRightDir * 0.16;\n" +
        "\n" +
        "    // 4. Refined Fresnel outer rim + soft specular diffraction\n" +
        "    float rimMask = smoothstep(uStrokePx * 0.82 + 0.6, 0.0, rimDepth);\n" +
        "    float rimDir = clamp(1.0 - (uv.x * 0.46 + uv.y * 0.62), 0.12, 1.0);\n" +
        "    float bounceRimDir = clamp((uv.x * 0.58 + uv.y * 0.68) - 0.58, 0.0, 1.0);\n" +
        "    float3 rimRgb = mix(uRimBot.rgb, uRimTop.rgb, rimDir) + uBounce.rgb * (bounceRimDir * 0.18) + spectral * (fresnel * 0.14);\n" +
        "    float rimAlpha = clamp(mix(uRimBot.a, uRimTop.a, rimDir) + bounceRimDir * 0.08, 0.0, 0.55);\n" +
        "\n" +
        "    float3 glassCol = bodyCol\n" +
        "                    + uHighlight.rgb * (sheen + fresnel * (0.12 + 0.28 * studioBand) + meniscus * uHighlight.a * (0.65 + uPressed * 0.30))\n" +
        "                    + innerCaustic\n" +
        "                    + spectral * (pow(edgeFactor, 1.8) * fresnel * 0.14)\n" +
        "                    + uBounce.rgb * (pow(clamp(uv.x * 0.45 + uv.y * 0.55, 0.0, 1.0), 2.2) * uBounce.a * 0.32);\n" +
        "    glassCol = mix(glassCol, rimRgb, rimMask * rimAlpha);\n" +
        "    float finalA = clamp(max(bodyAlpha, rimMask * rimAlpha) * aa, 0.0, 1.0);\n" +
        "    glassCol = clamp(glassCol, 0.0, 1.0);\n" +
        "    return half4(half3(glassCol * finalA), half(finalA));\n" +
        "}\n";

    private final int fillColor;
    private final int highlightColor;
    private final int bounceTintColor;
    private final int rimTopColor;
    private final int rimBotColor;
    private final float strokeWidthPx;
    private final float[] cornerRadii; // 8 values
    private final float density;
    private final boolean lightMode;

    private final Paint agslPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RuntimeShader runtimeShader;
    private boolean useAgsl = false;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sheenPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint meniscusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint rimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path clipPath = new Path();
    private final Path rimPath = new Path();
    private final RectF boundsF = new RectF();
    private final RectF rimBoundsF = new RectF();
    private final RectF meniscusF = new RectF();

    private boolean pressed = false;
    private int lastW = -1;
    private int lastH = -1;
    private RenderNode cachedAgslNode;
    private int cachedNodeW = -1;
    private int cachedNodeH = -1;
    private boolean cachedNodePressed = false;
    private int currentAlpha = 255;
    private boolean hasColorFilter = false;

    private GlassSurfaceDrawable(Context ctx,
                                 Theme th,
                                 int fillColor,
                                 int highlightColor,
                                 int bounceTintColor,
                                 int rimTopColor,
                                 int rimBotColor,
                                 float strokeDp,
                                 float[] radiiPx) {
        this.density = ctx.getResources().getDisplayMetrics().density;
        this.lightMode = th.lightMode;
        this.fillColor = fillColor;
        this.highlightColor = highlightColor;
        this.bounceTintColor = bounceTintColor;
        this.rimTopColor = rimTopColor;
        this.rimBotColor = rimBotColor;
        this.strokeWidthPx = Math.max(1f, strokeDp * density);
        this.cornerRadii = radiiPx;

        this.fillPaint.setStyle(Paint.Style.FILL);
        this.fillPaint.setColor(fillColor);
        this.sheenPaint.setStyle(Paint.Style.FILL);
        this.meniscusPaint.setStyle(Paint.Style.STROKE);
        this.meniscusPaint.setStrokeCap(Paint.Cap.ROUND);
        this.meniscusPaint.setStrokeWidth(Math.max(1f, 1.2f * density));
        this.rimPaint.setStyle(Paint.Style.STROKE);
        this.rimPaint.setStrokeWidth(this.strokeWidthPx);

        if (Build.VERSION.SDK_INT >= 33) {
            try {
                this.runtimeShader = new RuntimeShader(AGSL_LIQUID_GLASS);
                this.agslPaint.setShader(this.runtimeShader);
                this.useAgsl = true;
            } catch (Throwable ignored) {
                this.runtimeShader = null;
                this.useAgsl = false;
            }
        }
    }

    static GlassSurfaceDrawable pill(Context ctx, Theme th, float radiusDp, boolean accentHalo) {
        float r = Theme.dp(ctx, radiusDp);
        int topRim = accentHalo ? Theme.blendColor(th.GLASS_RIM_TOP, th.BLUE, 0.30f) : th.GLASS_RIM_TOP;
        int bounce = accentHalo ? Theme.withAlpha(th.GI_BOUNCE, th.lightMode ? 36 : 56)
                                : Theme.withAlpha(th.GI_BOUNCE, th.lightMode ? 18 : 28);
        return new GlassSurfaceDrawable(
            ctx, th, th.GLASS_FILL, th.GLASS_HIGHLIGHT, bounce, topRim, th.GLASS_RIM_BOT, 1.15f,
            new float[]{r, r, r, r, r, r, r, r}
        );
    }

    /**
     * Sculptural Liquid Glass capsule for floating header islands & Convo Title bar.
     */
    static GlassSurfaceDrawable capsule(Context ctx, Theme th, boolean accentHalo) {
        float r = Theme.dp(ctx, 99);
        int fill = Theme.withAlpha(th.GLASS_FILL, th.lightMode ? 184 : 138);
        int topRim = accentHalo ? Theme.blendColor(th.GLASS_RIM_TOP, th.BLUE, 0.34f) : th.GLASS_RIM_TOP;
        int bounce = Theme.withAlpha(accentHalo ? th.GI_KEY : th.GI_BOUNCE, th.lightMode ? 32 : 52);
        return new GlassSurfaceDrawable(
            ctx, th, fill, th.GLASS_HIGHLIGHT, bounce, topRim, th.GLASS_RIM_BOT, 1.25f,
            new float[]{r, r, r, r, r, r, r, r}
        );
    }

    /**
     * Frosted translucent capsule for bottom floating composers over live blurred backdrop.
     */
    static GlassSurfaceDrawable floatingComposer(Context ctx, Theme th, float radiusDp, boolean accentHalo) {
        float r = Theme.dp(ctx, radiusDp);
        int fill = Theme.withAlpha(th.GLASS_SHEET, th.lightMode ? 214 : 176);
        int topRim = accentHalo ? Theme.blendColor(th.GLASS_RIM_TOP, th.BLUE, 0.32f) : th.GLASS_RIM_TOP;
        int bounce = accentHalo ? Theme.withAlpha(th.GI_BOUNCE, th.lightMode ? 34 : 54)
                                : Theme.withAlpha(th.GI_BOUNCE, th.lightMode ? 20 : 30);
        return new GlassSurfaceDrawable(
            ctx, th, fill, th.GLASS_HIGHLIGHT, bounce, topRim, th.GLASS_RIM_BOT, 1.2f,
            new float[]{r, r, r, r, r, r, r, r}
        );
    }

    static GlassSurfaceDrawable card(Context ctx, Theme th, float radiusDp, int accentBorderOrZero) {
        float r = Theme.dp(ctx, radiusDp);
        int topRim = accentBorderOrZero != 0
            ? Theme.blendColor(th.GLASS_RIM_TOP, accentBorderOrZero, 0.48f)
            : th.GLASS_RIM_TOP;
        int botRim = accentBorderOrZero != 0
            ? Theme.withAlpha(accentBorderOrZero, th.lightMode ? 105 : 120)
            : th.GLASS_RIM_BOT;
        int bounce = accentBorderOrZero != 0
            ? Theme.withAlpha(accentBorderOrZero, th.lightMode ? 32 : 48)
            : Theme.withAlpha(th.GI_BOUNCE, th.lightMode ? 18 : 28);
        return new GlassSurfaceDrawable(
            ctx, th, th.GLASS_FILL, th.GLASS_HIGHLIGHT, bounce, topRim, botRim,
            accentBorderOrZero != 0 ? 1.25f : 1.1f,
            new float[]{r, r, r, r, r, r, r, r}
        );
    }

    static GlassSurfaceDrawable sheet(Context ctx, Theme th, float radiusDp) {
        float r = Theme.dp(ctx, radiusDp);
        return new GlassSurfaceDrawable(
            ctx, th, th.GLASS_SHEET, th.GLASS_HIGHLIGHT, Theme.withAlpha(th.GI_KEY, th.lightMode ? 24 : 38),
            th.GLASS_RIM_TOP, th.GLASS_RIM_BOT, 1.25f,
            new float[]{r, r, r, r, r * 0.65f, r * 0.65f, r * 0.65f, r * 0.65f}
        );
    }

    static GlassSurfaceDrawable drawer(Context ctx, Theme th, float rightRadiusDp) {
        float r = Theme.dp(ctx, rightRadiusDp);
        return new GlassSurfaceDrawable(
            ctx, th, th.GLASS_SHEET, Theme.withAlpha(th.GLASS_HIGHLIGHT, th.lightMode ? 96 : 56),
            Theme.withAlpha(th.GI_BOUNCE, th.lightMode ? 22 : 34),
            th.GLASS_RIM_TOP, th.GLASS_RIM_BOT, 1.2f,
            new float[]{0f, 0f, r, r, r, r, 0f, 0f}
        );
    }

    static Drawable floatingBar(Context ctx, final Theme th, final boolean topFade) {
        return new Drawable() {
            private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            private int prevH = -1;

            @Override
            public void draw(Canvas canvas) {
                Rect b = getBounds();
                if (b.width() <= 0 || b.height() <= 0) return;
                if (prevH != b.height()) {
                    prevH = b.height();
                    int cSolid = Theme.withAlpha(th.GLASS_BAR, th.lightMode ? 240 : 232);
                    int cMid = Theme.withAlpha(th.GLASS_BAR, th.lightMode ? 204 : 194);
                    int cEdge = Theme.withAlpha(th.GLASS_BAR, 0);
                    if (topFade) {
                        p.setShader(new LinearGradient(
                            0f, b.top, 0f, b.bottom,
                            new int[]{cSolid, cMid, cEdge},
                            new float[]{0f, 0.78f, 1f}, Shader.TileMode.CLAMP));
                    } else {
                        p.setShader(new LinearGradient(
                            0f, b.top, 0f, b.bottom,
                            new int[]{cEdge, cMid, cSolid},
                            new float[]{0f, 0.22f, 1f}, Shader.TileMode.CLAMP));
                    }
                }
                canvas.drawRect(b, p);
            }

            @Override public void setAlpha(int alpha) { p.setAlpha(alpha); }
            @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); }
            @SuppressWarnings("deprecation")
            @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        };
    }

    @Override
    public boolean isStateful() {
        return true;
    }

    @Override
    protected boolean onStateChange(int[] state) {
        boolean isPressed = false;
        if (state != null) {
            for (int s : state) {
                if (s == android.R.attr.state_pressed) {
                    isPressed = true;
                    break;
                }
            }
        }
        if (isPressed != pressed) {
            pressed = isPressed;
            invalidateSelf();
            return true;
        }
        return false;
    }

    @Override
    protected void onBoundsChange(Rect bounds) {
        super.onBoundsChange(bounds);
        lastW = -1;
        lastH = -1;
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

    private void rebuildShaders(int w, int h) {
        lastW = w;
        lastH = h;
        boundsF.set(0f, 0f, w, h);
        clipPath.reset();
        clipPath.addRoundRect(boundsF, cornerRadii, Path.Direction.CW);

        float halfStroke = strokeWidthPx * 0.5f;
        rimBoundsF.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke);
        rimPath.reset();
        rimPath.addRoundRect(rimBoundsF, cornerRadii, Path.Direction.CW);
        float mInset = strokeWidthPx + 0.6f * density;
        meniscusF.set(mInset, mInset, w - mInset, h - mInset);

        if (useAgsl && runtimeShader != null && Build.VERSION.SDK_INT >= 33) {
            runtimeShader.setFloatUniform("uSize", (float) w, (float) h);
            // uRadii: [tl, tr, br, bl] -> matches sdRoundBox corner selection (p.x>0 -> y/z=tr/br, p.x<=0 -> x/w=tl/bl)
            runtimeShader.setFloatUniform("uRadii", cornerRadii[0], cornerRadii[2], cornerRadii[4], cornerRadii[6]);
            setRgba(runtimeShader, "uFill", fillColor);
            setRgba(runtimeShader, "uHighlight", highlightColor);
            setRgba(runtimeShader, "uBounce", bounceTintColor);
            setRgba(runtimeShader, "uRimTop", rimTopColor);
            setRgba(runtimeShader, "uRimBot", rimBotColor);
            runtimeShader.setFloatUniform("uDensity", density);
            runtimeShader.setFloatUniform("uStrokePx", strokeWidthPx);
            runtimeShader.setFloatUniform("uLightMode", lightMode ? 1f : 0f);
        }

        sheenPaint.setShader(new LinearGradient(
            0f, 0f, w * 0.85f, h,
            new int[]{highlightColor, Color.TRANSPARENT, bounceTintColor},
            new float[]{0f, 0.48f, 1f}, Shader.TileMode.CLAMP));

        rimPaint.setShader(new LinearGradient(
            0f, 0f, w * 0.72f, h,
            new int[]{rimTopColor, Theme.withAlpha(rimTopColor, Math.round(Color.alpha(rimTopColor) * 0.30f)), rimBotColor},
            new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));

        int meniscusPeak = Theme.withAlpha(0xFFFFFFFF, Math.min(255, Color.alpha(highlightColor) + 40));
        meniscusPaint.setShader(new LinearGradient(
            w * 0.06f, 0f, w * 0.94f, 0f,
            new int[]{Color.TRANSPARENT, meniscusPeak, Color.TRANSPARENT},
            new float[]{0f, 0.35f, 1f}, Shader.TileMode.CLAMP));
    }

    @Override
    public void draw(Canvas canvas) {
        Rect b = getBounds();
        int w = b.width();
        int h = b.height();
        if (w <= 0 || h <= 0) return;

        if (w != lastW || h != lastH) {
            rebuildShaders(w, h);
        }

        if (useAgsl && runtimeShader != null && Build.VERSION.SDK_INT >= 33) {
            try {
                if (canvas.isHardwareAccelerated() && !hasColorFilter && currentAlpha == 255) {
                    if (cachedAgslNode == null) cachedAgslNode = new RenderNode("cybr-glass-surface");
                    if (cachedNodeW != w || cachedNodeH != h || cachedNodePressed != pressed || !cachedAgslNode.hasDisplayList()) {
                        runtimeShader.setFloatUniform("uPressed", pressed ? 1f : 0f);
                        cachedAgslNode.setPosition(0, 0, w, h);
                        RecordingCanvas rc = cachedAgslNode.beginRecording(w, h);
                        try {
                            rc.drawRect(0f, 0f, w, h, agslPaint);
                        } finally {
                            cachedAgslNode.endRecording();
                        }
                        cachedNodeW = w;
                        cachedNodeH = h;
                        cachedNodePressed = pressed;
                    }
                    int save = canvas.save();
                    canvas.translate(b.left, b.top);
                    canvas.drawRenderNode(cachedAgslNode);
                    canvas.restoreToCount(save);
                    return;
                }
                runtimeShader.setFloatUniform("uPressed", pressed ? 1f : 0f);
                int save = canvas.save();
                canvas.translate(b.left, b.top);
                canvas.drawRect(0f, 0f, w, h, agslPaint);
                canvas.restoreToCount(save);
                return;
            } catch (Throwable ignored) {
                useAgsl = false;
            }
        }

        int save = canvas.save();
        canvas.translate(b.left, b.top);
        canvas.clipPath(clipPath);

        fillPaint.setColor(fillColor);
        canvas.drawPath(clipPath, fillPaint);

        if (pressed) {
            sheenPaint.setAlpha(255);
            canvas.drawRect(boundsF, sheenPaint);
        } else {
            sheenPaint.setAlpha(215);
            canvas.drawRect(boundsF, sheenPaint);
        }

        float rTop = Math.max(0f, cornerRadii[0] - strokeWidthPx);
        if (w > rTop * 2.2f) {
            canvas.drawRoundRect(meniscusF, rTop, rTop, meniscusPaint);
        }

        canvas.restoreToCount(save);

        int rSave = canvas.save();
        canvas.translate(b.left, b.top);
        canvas.drawPath(rimPath, rimPaint);
        canvas.restoreToCount(rSave);
    }

    @Override public void setAlpha(int alpha) {
        currentAlpha = alpha;
        agslPaint.setAlpha(alpha);
        fillPaint.setAlpha(alpha);
        sheenPaint.setAlpha(alpha);
        rimPaint.setAlpha(alpha);
        meniscusPaint.setAlpha(alpha);
    }
    @Override public void setColorFilter(ColorFilter cf) {
        hasColorFilter = (cf != null);
        agslPaint.setColorFilter(cf);
        fillPaint.setColorFilter(cf);
        sheenPaint.setColorFilter(cf);
        rimPaint.setColorFilter(cf);
    }
    @SuppressWarnings("deprecation")
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
