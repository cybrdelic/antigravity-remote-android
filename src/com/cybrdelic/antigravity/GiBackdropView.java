package com.cybrdelic.antigravity;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Build;
import android.os.SystemClock;
import android.view.View;

/**
 * Full-screen volumetric Global Illumination backdrop.
 * Uses GPU AGSL RuntimeShader on Android 13+ (API 33+) with soft radial/linear
 * multi-pass illumination fallback on API 29-32.
 */
final class GiBackdropView extends View {
    private static final String AGSL_GI =
        "uniform float2 uResolution;\n" +
        "uniform float  uTime;\n" +
        "uniform float  uScroll;\n" +
        "uniform float2 uTouch;\n" +
        "uniform float  uTouchStrength;\n" +
        "uniform float  uActiveBoost;\n" +
        "uniform float  uIntensity;\n" +
        "uniform float4 uBg;\n" +
        "uniform float4 uKey;\n" +
        "uniform float4 uBounce;\n" +
        "uniform float4 uAmbient;\n" +
        "uniform float  uLightMode;\n" +
        "\n" +
        "half4 main(float2 fragCoord) {\n" +
        "    float2 res = max(uResolution, float2(1.0, 1.0));\n" +
        "    float2 uv = fragCoord / res;\n" +
        "    float aspect = res.x / res.y;\n" +
        "    float2 p = float2((uv.x - 0.5) * aspect, uv.y - 0.5);\n" +
        "\n" +
        "    float breath = 0.03 * sin(uTime * 0.40);\n" +
        "    float drift = 0.025 * cos(uTime * 0.27);\n" +
        "    float parallax = clamp(uScroll * 0.00014, -0.14, 0.14);\n" +
        "\n" +
        "    // 1. Tight upper skylight horizon + slow caustic ripple under floating header\n" +
        "    float w1 = sin(p.x * 5.2 + uTime * 0.35 + sin(uv.y * 4.0 - uTime * 0.22));\n" +
        "    float w2 = cos(p.x * 3.7 - uTime * 0.28 + cos(uv.y * 3.4 + uTime * 0.18));\n" +
        "    float caust = pow(clamp(0.5 + 0.5 * (w1 * w2), 0.0, 1.0), 2.2);\n" +
        "    float horizonLum = exp(-uv.y * 5.4) * (0.48 + 0.52 * caust + breath);\n" +
        "\n" +
        "    // 2. Localized upper-left directional corner key falloff\n" +
        "    float2 keyPos = float2(-0.38 * aspect + drift, -0.46 + parallax * 0.45);\n" +
        "    float2 dKey = p - keyPos;\n" +
        "    float keyLum = exp(-dot(dKey, dKey) * 6.8) * 0.88;\n" +
        "\n" +
        "    // 3. Localized bottom composer radiosity bounce (softly breathes when agent active)\n" +
        "    float bncMask = exp(-(1.0 - uv.y) * 5.8) * exp(-p.x * p.x * 2.6);\n" +
        "    float bncLum = bncMask * (0.52 + uActiveBoost * 0.46);\n" +
        "\n" +
        "    // 4. Crisp localized reactive touch illumination\n" +
        "    float2 tUv = uTouch / res;\n" +
        "    float2 dTouch = float2((uv.x - tUv.x) * aspect, uv.y - tUv.y);\n" +
        "    float touchLum = uTouchStrength * exp(-dot(dTouch, dTouch) * 16.0) * 0.42;\n" +
        "\n" +
        "    float scale = uIntensity * mix(0.115, 0.14, uLightMode);\n" +
        "    float3 base = uBg.rgb;\n" +
        "    float3 light = uKey.rgb * (keyLum + horizonLum * 0.45 + touchLum)\n" +
        "                 + uBounce.rgb * (bncLum * 0.78)\n" +
        "                 + uAmbient.rgb * (horizonLum * 0.55);\n" +
        "\n" +
        "    float vignette = 1.0 - 0.12 * clamp(dot(p, p), 0.0, 1.0);\n" +
        "    float3 col;\n" +
        "    if (uLightMode > 0.5) {\n" +
        "        col = mix(base, base + light * 0.18 - float3(0.015) * bncLum, clamp(scale * 1.6, 0.0, 0.40));\n" +
        "    } else {\n" +
        "        col = base * vignette + light * scale;\n" +
        "    }\n" +
        "\n" +
        "    // Sub-LSB ordered noise to prevent OLED banding\n" +
        "    float dither = (fract(sin(dot(fragCoord, float2(12.9898, 78.233))) * 43758.5453) - 0.5) * (1.5 / 255.0);\n" +
        "    col = clamp(col + float3(dither), 0.0, 1.0);\n" +
        "    return half4(half3(col), half(1.0));\n" +
        "}\n";

    private final Paint shaderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private RuntimeShader runtimeShader;
    private boolean useAgsl = false;

    private int bgColor = 0xFF0A0B0E;
    private int keyColor = 0xFF3B82F6;
    private int bounceColor = 0xFF8B5CF6;
    private int ambientColor = 0xFF1E293B;
    private boolean lightMode = false;
    private boolean pureBlack = false;

    private float intensity = 1.0f;
    private float scrollY = 0f;
    private float lastDrawnScrollY = Float.NaN;
    private float targetActive = 0f;
    private float activeBoost = 0f;
    private float touchX = 0f;
    private float touchY = 0f;
    private float touchStrength = 0f;
    private boolean touchDown = false;

    private boolean paused = false;
    private final long startMs = SystemClock.uptimeMillis();
    private long lastDrawMs = 0L;

    private final Runnable tickRunnable = new Runnable() {
        @Override
        public void run() {
            if (paused || !isAttachedToWindow() || !isShown()) return;
            invalidate();
        }
    };

    GiBackdropView(Context ctx) {
        super(ctx);
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                runtimeShader = new RuntimeShader(AGSL_GI);
                shaderPaint.setShader(runtimeShader);
                useAgsl = true;
            } catch (Throwable t) {
                runtimeShader = null;
                useAgsl = false;
            }
        }
    }

    @Override
    public boolean hasOverlappingRendering() {
        return false;
    }

    void applyTheme(Theme theme) {
        if (theme == null) return;
        this.bgColor = theme.BG;
        this.keyColor = theme.GI_KEY;
        this.bounceColor = theme.GI_BOUNCE;
        this.ambientColor = theme.GI_AMBIENT;
        this.lightMode = theme.lightMode;
        this.pureBlack = theme.pureBlack;
        invalidate();
    }

    void setIntensity(float intensity) {
        this.intensity = Math.max(0f, Math.min(1.2f, intensity));
        invalidate();
    }

    void setScrollParallax(float scrollY) {
        this.scrollY = scrollY;
        if (Float.isNaN(lastDrawnScrollY) || Math.abs(scrollY - lastDrawnScrollY) >= 48f) {
            if (!paused && isAttachedToWindow() && isShown()) invalidate();
        }
    }

    void setAgentActive(boolean active) {
        float next = active ? 1f : 0f;
        if (Math.abs(next - this.targetActive) > 0.01f) {
            this.targetActive = next;
            if (!paused && isAttachedToWindow() && isShown()) invalidate();
        }
    }

    void setTouchPoint(float x, float y, boolean down) {
        this.touchX = x;
        this.touchY = y;
        this.touchDown = down;
        if (down && this.touchStrength < 0.85f) {
            this.touchStrength = 1f;
        }
        invalidate();
    }

    void setPaused(boolean paused) {
        this.paused = paused;
        if (!paused) {
            removeCallbacks(tickRunnable);
            postOnAnimation(tickRunnable);
        } else {
            removeCallbacks(tickRunnable);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (!paused) postOnAnimation(tickRunnable);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(tickRunnable);
        super.onDetachedFromWindow();
    }

    void drawStaticInto(Canvas canvas) {
        // Fast low-frequency tint backing for blurred surfaces (blur smears away fine noise anyway)
        canvas.drawColor(bgColor);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        long now = SystemClock.uptimeMillis();
        float dt = lastDrawMs > 0 ? Math.min(0.05f, (now - lastDrawMs) / 1000f) : 0.016f;
        lastDrawMs = now;
        lastDrawnScrollY = scrollY;

        activeBoost += (targetActive - activeBoost) * Math.min(1f, dt * 4.5f);
        if (Math.abs(targetActive - activeBoost) <= 0.01f) activeBoost = targetActive;
        if (touchDown) {
            touchStrength = Math.min(1f, touchStrength + dt * 6f);
        } else {
            touchStrength = Math.max(0f, touchStrength - dt * 3.5f);
            if (touchStrength <= 0.01f) touchStrength = 0f;
        }

        float effectiveIntensity = intensity * (pureBlack ? 0.45f : 1.0f);
        if (effectiveIntensity <= 0.01f) {
            canvas.drawColor(bgColor);
            return;
        }

        // Render low-frequency ambient lighting at 0.25x resolution (~16x fewer fragment shader pixels)
        final float giScale = 0.25f;
        int sw = Math.max(2, Math.round(w * giScale));
        int sh = Math.max(2, Math.round(h * giScale));
        int save = canvas.save();
        canvas.scale(w / (float) sw, h / (float) sh);
        renderLayer(canvas, sw, sh, now, effectiveIntensity);
        canvas.restoreToCount(save);

        boolean animating = touchDown || touchStrength > 0.01f || Math.abs(targetActive - activeBoost) > 0.01f;
        if (!paused && isShown() && animating) {
            postOnAnimation(tickRunnable);
        }
    }

    private void renderLayer(Canvas canvas, int w, int h, long nowMs, float effectiveIntensity) {
        if (useAgsl && runtimeShader != null && Build.VERSION.SDK_INT >= 33) {
            try {
                float tSec = (nowMs - startMs) / 1000f;
                runtimeShader.setFloatUniform("uResolution", (float) w, (float) h);
                runtimeShader.setFloatUniform("uTime", tSec);
                runtimeShader.setFloatUniform("uScroll", scrollY);
                float touchScale = w / Math.max(1f, (float) getWidth());
                runtimeShader.setFloatUniform("uTouch", touchX > 0f ? touchX * touchScale : w * 0.5f,
                    touchY > 0f ? touchY * touchScale : h * 0.5f);
                runtimeShader.setFloatUniform("uTouchStrength", touchStrength);
                runtimeShader.setFloatUniform("uActiveBoost", activeBoost);
                runtimeShader.setFloatUniform("uIntensity", effectiveIntensity);
                setColorUniform("uBg", bgColor);
                setColorUniform("uKey", keyColor);
                setColorUniform("uBounce", bounceColor);
                setColorUniform("uAmbient", ambientColor);
                runtimeShader.setFloatUniform("uLightMode", lightMode ? 1f : 0f);
                canvas.drawRect(0f, 0f, w, h, shaderPaint);
                return;
            } catch (Throwable ignored) {}
        }
        drawFallbackCanvas(canvas, w, h, effectiveIntensity);
    }

    private void setColorUniform(String name, int color) {
        if (Build.VERSION.SDK_INT >= 33 && runtimeShader != null) {
            runtimeShader.setFloatUniform(
                name,
                Color.red(color) / 255f,
                Color.green(color) / 255f,
                Color.blue(color) / 255f,
                1f
            );
        }
    }

    private void drawFallbackCanvas(Canvas canvas, int w, int h, float effectiveIntensity) {
        canvas.drawColor(bgColor);
        int keyAlpha = Math.round((lightMode ? 20 : 22) * effectiveIntensity);
        int bncAlpha = Math.round((lightMode ? 14 : 18 + 14 * activeBoost) * effectiveIntensity);

        fallbackPaint.setShader(new RadialGradient(
            w * 0.14f, h * 0.06f, Math.max(w, h) * 0.52f,
            Theme.withAlpha(keyColor, keyAlpha), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, fallbackPaint);

        fallbackPaint.setShader(new RadialGradient(
            w * 0.50f, h * 0.96f, Math.max(w, h) * 0.46f,
            Theme.withAlpha(bounceColor, bncAlpha), Color.TRANSPARENT, Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h, fallbackPaint);

        fallbackPaint.setShader(new LinearGradient(
            0f, 0f, 0f, h * 0.24f,
            Theme.withAlpha(ambientColor, Math.round(12 * effectiveIntensity)), Color.TRANSPARENT,
            Shader.TileMode.CLAMP));
        canvas.drawRect(0f, 0f, w, h * 0.24f, fallbackPaint);
        fallbackPaint.setShader(null);
    }
}
