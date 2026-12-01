package com.cybrdelic.antigravity;

import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * First-Last-Invert-Play (FLIP) layout animation engine powered by 120 Hz Spring physics.
 * Supports both in-place layout/visibility mutations and full container rebuilds via stable flip keys.
 */
final class FlipAnimator {
    private FlipAnimator() {}

    static final class RectState {
        float left, top, width, height;
        boolean visible;
    }

    static final class Snapshot {
        final Map<String, RectState> keyed = new LinkedHashMap<>();
        final Map<View, RectState> byView = new LinkedHashMap<>();

        boolean isEmpty() {
            return keyed.isEmpty() && byView.isEmpty();
        }
    }

    static final class Config {
        float stiffness = 740f;
        float damping = 34f;
        float enterX = 0f;
        float enterY = 0f;
        float enterScale = 0.95f;
        int staggerMs = 14;
        int maxStagger = 8;
        boolean animateNew = true;
        boolean includeDirectChildren = true;

        Config() {}

        Config enter(float dx, float dy, float scale) {
            this.enterX = dx;
            this.enterY = dy;
            this.enterScale = scale;
            return this;
        }

        Config spring(float stiffness, float damping) {
            this.stiffness = stiffness;
            this.damping = damping;
            return this;
        }

        Config stagger(int staggerMs, int maxItems) {
            this.staggerMs = staggerMs;
            this.maxStagger = maxItems;
            return this;
        }

        Config animateNew(boolean enable) {
            this.animateNew = enable;
            return this;
        }

        Config directChildren(boolean enable) {
            this.includeDirectChildren = enable;
            return this;
        }
    }

    static Config listConfig(float enterYDp, float density) {
        return new Config()
            .enter(0f, enterYDp * density, 0.96f)
            .spring(760f, 35f)
            .stagger(14, 8);
    }

    static Config horizontalConfig(float enterXDp, float density) {
        return new Config()
            .enter(enterXDp * density, 0f, 0.90f)
            .spring(820f, 34f)
            .stagger(12, 6);
    }

    static Config layoutConfig(float enterYDp, float density) {
        return new Config()
            .enter(0f, enterYDp * density, 0.96f)
            .spring(780f, 35f)
            .stagger(0, 0);
    }

    static void tag(View v, String key) {
        if (v != null && key != null) {
            v.setTag(R.id.flip_key, key);
        }
    }

    static String keyOf(View v) {
        if (v == null) return null;
        Object t = v.getTag(R.id.flip_key);
        return (t instanceof String) ? (String) t : null;
    }

    private static int nextGen(ViewGroup root) {
        Object cur = root.getTag(R.id.flip_meta);
        int g = (cur instanceof Integer) ? ((Integer) cur) + 1 : 1;
        root.setTag(R.id.flip_meta, g);
        return g;
    }

    private static int currentGen(ViewGroup root) {
        Object cur = root.getTag(R.id.flip_meta);
        return (cur instanceof Integer) ? (Integer) cur : 0;
    }

    static Snapshot capture(ViewGroup root) {
        Snapshot snap = new Snapshot();
        if (root == null) return snap;
        // Direct children
        int n = root.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = root.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE && c.isLaidOut() && (c.getWidth() > 0 || c.getHeight() > 0)) {
                RectState rs = measureRelative(c, root, true);
                snap.byView.put(c, rs);
            }
        }
        // All keyed descendants recursively
        captureKeyedRecursive(root, root, snap);
        return snap;
    }

    private static void captureKeyedRecursive(ViewGroup node, ViewGroup root, Snapshot snap) {
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = node.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            String k = keyOf(c);
            if (k != null && c.isLaidOut() && (c.getWidth() > 0 || c.getHeight() > 0)) {
                if (!snap.keyed.containsKey(k)) {
                    snap.keyed.put(k, measureRelative(c, root, true));
                }
            }
            if (c instanceof ViewGroup) {
                captureKeyedRecursive((ViewGroup) c, root, snap);
            }
        }
    }

    private static RectState measureRelative(View v, ViewGroup root, boolean includeTranslations) {
        float x = includeTranslations ? v.getTranslationX() : 0f;
        float y = includeTranslations ? v.getTranslationY() : 0f;
        View cur = v;
        while (cur != null && cur != root) {
            x += cur.getLeft();
            y += cur.getTop();
            ViewParent p = cur.getParent();
            if (!(p instanceof View)) break;
            View pv = (View) p;
            if (pv != root) {
                x -= pv.getScrollX();
                y -= pv.getScrollY();
                if (includeTranslations) {
                    x += pv.getTranslationX();
                    y += pv.getTranslationY();
                }
            }
            cur = pv;
        }
        RectState rs = new RectState();
        rs.left = x;
        rs.top = y;
        rs.width = v.getWidth();
        rs.height = v.getHeight();
        rs.visible = true;
        return rs;
    }

    private static float ancestorTranslationX(View v, ViewGroup root) {
        float tx = 0f;
        ViewParent p = v.getParent();
        while (p instanceof View && p != root) {
            tx += ((View) p).getTranslationX();
            p = p.getParent();
        }
        return tx;
    }

    private static float ancestorTranslationY(View v, ViewGroup root) {
        float ty = 0f;
        ViewParent p = v.getParent();
        while (p instanceof View && p != root) {
            ty += ((View) p).getTranslationY();
            p = p.getParent();
        }
        return ty;
    }

    static void morph(ViewGroup root, Runnable mutation, Config cfg) {
        if (root == null || mutation == null) return;
        Snapshot snap = capture(root);
        mutation.run();
        play(root, snap, cfg);
    }

    static void play(final ViewGroup root, final Snapshot first, final Config cfg) {
        if (root == null) return;
        final int gen = nextGen(root);
        final ViewTreeObserver vto = root.getViewTreeObserver();
        vto.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                ViewTreeObserver curVto = root.getViewTreeObserver();
                if (curVto.isAlive()) curVto.removeOnPreDrawListener(this);
                if (currentGen(root) != gen || !root.isAttachedToWindow()) return true;

                List<View> targets = collectPlayTargets(root, cfg.includeDirectChildren);
                if ((first == null || first.isEmpty()) && targets.size() > 28) {
                    return true;
                }
                int newIdx = 0;
                for (final View v : targets) {
                    if (v.getVisibility() != View.VISIBLE) continue;
                    String k = keyOf(v);
                    RectState prev = (k != null && first != null) ? first.keyed.get(k) : null;
                    if (prev == null && first != null) prev = first.byView.get(v);

                    if (prev != null && prev.visible) {
                        RectState now = measureRelative(v, root, false);
                        float ancTx = ancestorTranslationX(v, root);
                        float ancTy = ancestorTranslationY(v, root);
                        float dx = prev.left - (now.left + ancTx);
                        float dy = prev.top - (now.top + ancTy);
                        if (Math.abs(dx) > 0.75f || Math.abs(dy) > 0.75f
                                || Math.abs(v.getTranslationX()) > 0.75f
                                || Math.abs(v.getTranslationY()) > 0.75f) {
                            v.setTranslationX(dx);
                            v.setTranslationY(dy);
                            Spring.springTranslate(v, 0f, 0f, cfg.stiffness, cfg.damping);
                        }
                        if (v.getAlpha() < 1f) {
                            Spring.springAlpha(v, 1f, 680f, 36f, null);
                        }
                        if (v.getScaleX() != 1f || v.getScaleY() != 1f) {
                            Spring.springScale(v, 1f, cfg.stiffness, cfg.damping);
                        }
                    } else if (cfg.animateNew) {
                        final int delay = (cfg.staggerMs > 0)
                            ? Math.min(newIdx, cfg.maxStagger) * cfg.staggerMs : 0;
                        newIdx++;
                        v.setAlpha(0f);
                        v.setTranslationX(cfg.enterX);
                        v.setTranslationY(cfg.enterY);
                        v.setScaleX(cfg.enterScale);
                        v.setScaleY(cfg.enterScale);
                        Runnable runEnter = () -> {
                            if (currentGen(root) != gen || !v.isAttachedToWindow()) return;
                            Spring.springAlpha(v, 1f, 640f, 34f, null);
                            Spring.springTranslate(v, 0f, 0f, cfg.stiffness, cfg.damping);
                            Spring.springScale(v, 1f, cfg.stiffness, cfg.damping);
                        };
                        if (delay <= 0) runEnter.run();
                        else v.postDelayed(runEnter, delay);
                    }
                }
                return true;
            }
        });
    }

    private static List<View> collectPlayTargets(ViewGroup root, boolean includeDirectChildren) {
        List<View> out = new ArrayList<>();
        Set<View> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        if (includeDirectChildren) {
            for (int i = 0; i < root.getChildCount(); i++) {
                View c = root.getChildAt(i);
                if (seen.add(c)) out.add(c);
            }
        }
        collectKeyedNotInList(root, out, seen, 0);
        return out;
    }

    private static void collectKeyedNotInList(ViewGroup node, List<View> out, Set<View> seen, int depth) {
        if (depth > 8) return;
        int n = node.getChildCount();
        for (int i = 0; i < n; i++) {
            View c = node.getChildAt(i);
            if (keyOf(c) != null && seen.add(c)) {
                out.add(c);
            }
            if (c instanceof ViewGroup && out.size() < 120) {
                collectKeyedNotInList((ViewGroup) c, out, seen, depth + 1);
            }
        }
    }

    /** Convenience for in-place layout mutations (expand/collapse/visibility/insert/remove). */
    static void animateLayoutChange(ViewGroup container, Config cfg, Runnable mutation) {
        if (container == null) {
            if (mutation != null) mutation.run();
            return;
        }
        Snapshot snap = capture(container);
        if (mutation != null) mutation.run();
        play(container, snap, cfg);
    }

    /** Toggles a view's visibility while FLIP-animating all siblings inside siblingRoot. */
    static void animateVisibility(ViewGroup siblingRoot, View target, boolean show,
                                  float enterX, float enterY, float enterScale) {
        if (target == null) return;
        boolean isVis = target.getVisibility() == View.VISIBLE;
        if (isVis == show) return;
        if (siblingRoot == null) {
            target.setVisibility(show ? View.VISIBLE : View.GONE);
            return;
        }
        Snapshot snap = capture(siblingRoot);
        target.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) {
            target.setAlpha(0f);
            target.setTranslationX(enterX);
            target.setTranslationY(enterY);
            target.setScaleX(enterScale);
            target.setScaleY(enterScale);
        }
        play(siblingRoot, snap, new Config().enter(enterX, enterY, enterScale).spring(780f, 35f).stagger(0, 0));
    }

    /** Staggers children of a newly populated container (e.g., empty state, sheets, grids). */
    static void staggerIn(ViewGroup container, int staggerMs, float enterX, float enterY, float enterScale) {
        if (container == null) return;
        int n = container.getChildCount();
        for (int i = 0; i < n; i++) {
            final View c = container.getChildAt(i);
            if (c.getVisibility() != View.VISIBLE) continue;
            c.setAlpha(0f);
            c.setTranslationX(enterX);
            c.setTranslationY(enterY);
            c.setScaleX(enterScale);
            c.setScaleY(enterScale);
            int delay = Math.min(i, 10) * staggerMs;
            Runnable go = () -> {
                if (!c.isAttachedToWindow()) return;
                Spring.springAlpha(c, 1f, 640f, 34f, null);
                Spring.springTranslate(c, 0f, 0f, 760f, 34f);
                Spring.springScale(c, 1f, 760f, 32f);
            };
            if (delay <= 0) c.post(go);
            else c.postDelayed(go, delay);
        }
    }

    /** Spring show/hide for floating overlay views that don't move siblings. */
    static void popShow(View v, float offsetY) {
        if (v == null) return;
        if (v.getVisibility() == View.VISIBLE && v.getAlpha() > 0.9f) return;
        v.setVisibility(View.VISIBLE);
        v.setAlpha(0f);
        v.setTranslationY(offsetY);
        v.setScaleX(0.76f);
        v.setScaleY(0.76f);
        Spring.springAlpha(v, 1f, 720f, 32f, null);
        Spring.springTranslate(v, 0f, 0f, 780f, 32f);
        Spring.springScale(v, 1f, 820f, 30f);
    }

    static void popHide(final View v, float offsetY) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        Spring.springScale(v, 0.78f, 820f, 34f);
        Spring.springTranslate(v, 0f, offsetY, 780f, 34f);
        Spring.springAlpha(v, 0f, 780f, 36f, () -> {
            if (v.getAlpha() <= 0.05f) {
                v.setVisibility(View.GONE);
                v.setScaleX(1f);
                v.setScaleY(1f);
                v.setTranslationY(0f);
                v.setAlpha(1f);
            }
        });
    }
}
