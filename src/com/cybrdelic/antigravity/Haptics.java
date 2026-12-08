package com.cybrdelic.antigravity;

import android.content.Context;
import android.os.Build;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.view.HapticFeedbackConstants;
import android.view.View;

/**
 * Composed linear-actuator haptic signatures matching Opportunity Radar.
 */
final class Haptics {
    private final Vibrator vibrator;
    private final boolean hasPrimitives;

    Haptics(Context ctx) {
        Vibrator v = null;
        if (Build.VERSION.SDK_INT >= 31) {
            VibratorManager vm = (VibratorManager) ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE);
            if (vm != null) v = vm.getDefaultVibrator();
        } else {
            v = resolveLegacyVibrator(ctx);
        }
        vibrator = (v != null && v.hasVibrator()) ? v : null;
        boolean prims = false;
        if (vibrator != null && Build.VERSION.SDK_INT >= 30) {
            try {
                boolean[] sup = vibrator.arePrimitivesSupported(
                    VibrationEffect.Composition.PRIMITIVE_CLICK,
                    VibrationEffect.Composition.PRIMITIVE_TICK);
                prims = sup != null && sup.length >= 2 && (sup[0] || sup[1]);
            } catch (Exception ignored) {}
        }
        hasPrimitives = prims;
    }

    void touchDown(View v) {
        if (!playPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.34f)) {
            fallback(v, HapticFeedbackConstants.CLOCK_TICK);
        }
    }

    void tick(View v) {
        if (!playPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.56f)) {
            fallback(v, HapticFeedbackConstants.VIRTUAL_KEY);
        }
    }

    void confirm(View v) {
        if (vibrator != null && hasPrimitives && Build.VERSION.SDK_INT >= 30) {
            try {
                VibrationEffect.Composition c = VibrationEffect.startComposition();
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.45f, 0);
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_RISE, 0.65f, 18);
                vibrate(c.compose());
                return;
            } catch (Exception ignored) {}
        }
        fallback(v, HapticFeedbackConstants.CONFIRM);
    }

    void dismiss(View v) {
        if (vibrator != null && hasPrimitives && Build.VERSION.SDK_INT >= 30) {
            try {
                VibrationEffect.Composition c = VibrationEffect.startComposition();
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_QUICK_FALL, 0.52f, 0);
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.36f, 14);
                vibrate(c.compose());
                return;
            } catch (Exception ignored) {}
        }
        fallback(v, HapticFeedbackConstants.VIRTUAL_KEY);
    }

    void connected(View v) {
        if (vibrator != null && hasPrimitives && Build.VERSION.SDK_INT >= 30) {
            try {
                VibrationEffect.Composition c = VibrationEffect.startComposition();
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, 0.35f, 0);
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.62f, 24);
                vibrate(c.compose());
                return;
            } catch (Exception ignored) {}
        }
        fallback(v, HapticFeedbackConstants.CONFIRM);
    }

    void launch(View v) {
        if (vibrator != null && hasPrimitives && Build.VERSION.SDK_INT >= 30) {
            try {
                VibrationEffect.Composition c = VibrationEffect.startComposition();
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_TICK, 0.48f, 0);
                c.addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.66f, 16);
                vibrate(c.compose());
                return;
            } catch (Exception ignored) {}
        }
        fallback(v, HapticFeedbackConstants.VIRTUAL_KEY);
    }

    private boolean playPrimitive(int primitive, float scale) {
        if (vibrator == null || !hasPrimitives || Build.VERSION.SDK_INT < 30) return false;
        try {
            VibrationEffect fx = VibrationEffect.startComposition()
                .addPrimitive(primitive, Math.max(0.1f, Math.min(1f, scale)), 0)
                .compose();
            vibrate(fx);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void vibrate(VibrationEffect fx) {
        if (vibrator == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                vibrator.vibrate(fx, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH));
            } else {
                vibrator.vibrate(fx);
            }
        } catch (Exception ignored) {}
    }

    @SuppressWarnings("deprecation")
    private static Vibrator resolveLegacyVibrator(Context ctx) {
        return (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
    }

    private void fallback(View v, int code) {
        if (v != null) {
            v.performHapticFeedback(code, HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING);
        }
    }
}
