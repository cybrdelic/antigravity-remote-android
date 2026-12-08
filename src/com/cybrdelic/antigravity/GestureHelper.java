package com.cybrdelic.antigravity;

import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;

/**
 * Unified physical gesture helpers with VelocityTracker + Spring snapping:
 * - Drag-to-dismiss bottom sheets (with live backdrop blur scrubbing)
 * - Edge & chat-body swipe-back navigation from Chat to Home (with parallax reveal)
 * - Horizontal row swipe shortcuts on Home feed (Pin / Star)
 * - Pull-to-refresh floating Liquid Glass orb on Home
 */
final class GestureHelper {
    private GestureHelper() {}

    interface SheetDragListener {
        void onDragProgress(float openFraction);
        void onDismiss();
    }

    interface SwipeBackListener {
        void onCommitBack();
    }

    interface RowSwipeListener {
        void onSwipeRightPin();
        void onSwipeLeftStar();
    }

    static void attachSheetDragDismiss(final View sheetCard,
                                       final View dragHandleHeader,
                                       final ScrollView innerScroll,
                                       final Haptics haptics,
                                       final SheetDragListener listener) {
        if (sheetCard == null) return;
        final int slop = ViewConfiguration.get(sheetCard.getContext()).getScaledTouchSlop();
        final float maxDim = Theme.dp(sheetCard.getContext(), 280);

        if (dragHandleHeader != null) {
            final float[] hDown = new float[2];
            final boolean[] hHasDown = {false};
            final boolean[] hDragging = {false};
            final VelocityTracker[] hVt = {null};
            dragHandleHeader.setOnTouchListener((v, ev) -> {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        hDown[0] = ev.getRawX();
                        hDown[1] = ev.getRawY();
                        hHasDown[0] = true;
                        hDragging[0] = false;
                        if (hVt[0] != null) hVt[0].recycle();
                        hVt[0] = VelocityTracker.obtain();
                        hVt[0].addMovement(ev);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        if (!hHasDown[0]) {
                            hDown[0] = ev.getRawX();
                            hDown[1] = ev.getRawY();
                            hHasDown[0] = true;
                            if (hVt[0] != null) hVt[0].recycle();
                            hVt[0] = VelocityTracker.obtain();
                        }
                        if (hVt[0] != null) hVt[0].addMovement(ev);
                        float dy = ev.getRawY() - hDown[1];
                        float dx = ev.getRawX() - hDown[0];
                        if (!hDragging[0] && Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                            hDragging[0] = true;
                            Spring.cancelAll(sheetCard);
                            if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if (hDragging[0]) {
                            float ty = dy >= 0f ? dy : dy * 0.14f;
                            sheetCard.setTranslationY(ty);
                            float frac = 1f - Math.max(0f, Math.min(1f, ty / maxDim));
                            if (listener != null) listener.onDragProgress(frac);
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float curY = sheetCard.getTranslationY();
                        float vy = 0f;
                        if (hVt[0] != null) {
                            hVt[0].addMovement(ev);
                            hVt[0].computeCurrentVelocity(1000);
                            vy = hVt[0].getYVelocity();
                            hVt[0].recycle();
                            hVt[0] = null;
                        }
                        boolean wasDrag = hDragging[0];
                        hHasDown[0] = false;
                        hDragging[0] = false;
                        if (wasDrag) {
                            if (ev.getActionMasked() == MotionEvent.ACTION_UP
                                    && (curY > Theme.dp(sheetCard.getContext(), 110) || vy > 950f)) {
                                if (haptics != null) haptics.dismiss(sheetCard);
                                if (listener != null) listener.onDismiss();
                            } else {
                                Spring.springTranslate(sheetCard, 0f, 0f, 780f, 34f);
                                if (listener != null) listener.onDragProgress(1f);
                            }
                        }
                        return wasDrag;
                }
                return false;
            });
        }

        if (innerScroll != null) {
            final float[] sDown = new float[2];
            final int[] sStartY = {0};
            final boolean[] sHasDown = {false};
            final boolean[] sDragging = {false};
            final VelocityTracker[] sVt = {null};
            innerScroll.setOnTouchListener((v, ev) -> {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sDown[0] = ev.getRawX();
                        sDown[1] = ev.getRawY();
                        sStartY[0] = innerScroll.getScrollY();
                        sHasDown[0] = true;
                        sDragging[0] = false;
                        if (sVt[0] != null) sVt[0].recycle();
                        sVt[0] = VelocityTracker.obtain();
                        sVt[0].addMovement(ev);
                        return false; // Let ScrollView & child rows handle tap/scroll normally
                    case MotionEvent.ACTION_MOVE:
                        // Clickable rows inside ScrollView consume ACTION_DOWN before innerScroll.onTouch runs;
                        // initialize anchor cleanly on first MOVE so dy never computes against 0f.
                        if (!sHasDown[0]) {
                            sDown[0] = ev.getRawX();
                            sDown[1] = ev.getRawY();
                            sStartY[0] = innerScroll.getScrollY();
                            sHasDown[0] = true;
                            sDragging[0] = false;
                            if (sVt[0] != null) sVt[0].recycle();
                            sVt[0] = VelocityTracker.obtain();
                            sVt[0].addMovement(ev);
                            return false;
                        }
                        if (sVt[0] != null) sVt[0].addMovement(ev);
                        float dy = ev.getRawY() - sDown[1];
                        float dx = ev.getRawX() - sDown[0];
                        if (!sDragging[0]) {
                            if (sStartY[0] <= 0 && innerScroll.getScrollY() <= 0
                                    && dy > slop && dy > Math.abs(dx) * 1.35f) {
                                sDragging[0] = true;
                                Spring.cancelAll(sheetCard);
                                if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                            } else {
                                return false;
                            }
                        }
                        if (sDragging[0]) {
                            float ty = dy >= 0f ? dy : dy * 0.14f;
                            sheetCard.setTranslationY(ty);
                            float frac = 1f - Math.max(0f, Math.min(1f, ty / maxDim));
                            if (listener != null) listener.onDragProgress(frac);
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float curY = sheetCard.getTranslationY();
                        float vy = 0f;
                        if (sVt[0] != null) {
                            sVt[0].addMovement(ev);
                            sVt[0].computeCurrentVelocity(1000);
                            vy = sVt[0].getYVelocity();
                            sVt[0].recycle();
                            sVt[0] = null;
                        }
                        boolean wasDrag = sDragging[0];
                        sHasDown[0] = false;
                        sDragging[0] = false;
                        if (wasDrag) {
                            if (ev.getActionMasked() == MotionEvent.ACTION_UP
                                    && (curY > Theme.dp(sheetCard.getContext(), 110) || vy > 950f)) {
                                if (haptics != null) haptics.dismiss(sheetCard);
                                if (listener != null) listener.onDismiss();
                            } else {
                                Spring.springTranslate(sheetCard, 0f, 0f, 780f, 34f);
                                if (listener != null) listener.onDragProgress(1f);
                            }
                            return true;
                        }
                        return false;
                }
                return false;
            });
        }
    }

    static boolean handleEdgeSwipeBackTouch(MotionEvent ev,
                                            View chatScreen,
                                            View homeScreen,
                                            float[] state, // [0]=downX, [1]=downY, [2]=active(0/1), [3]=tracking(0/1)
                                            VelocityTracker[] vtHolder,
                                            Haptics haptics,
                                            SwipeBackListener listener) {
        if (chatScreen == null || chatScreen.getVisibility() != View.VISIBLE) return false;
        int slop = ViewConfiguration.get(chatScreen.getContext()).getScaledTouchSlop();
        float edgePx = Theme.dp(chatScreen.getContext(), 48);

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                state[0] = ev.getRawX();
                state[1] = ev.getRawY();
                state[2] = 0f;
                state[3] = (state[0] <= edgePx) ? 1f : 0f;
                if (state[3] > 0.5f) {
                    if (vtHolder[0] != null) vtHolder[0].recycle();
                    vtHolder[0] = VelocityTracker.obtain();
                    vtHolder[0].addMovement(ev);
                }
                return false;
            case MotionEvent.ACTION_MOVE:
                if (state[3] < 0.5f) return false;
                if (vtHolder[0] != null) vtHolder[0].addMovement(ev);
                float dx = ev.getRawX() - state[0];
                float dy = ev.getRawY() - state[1];
                if (state[2] < 0.5f && dx > slop && dx > Math.abs(dy) * 1.4f) {
                    state[2] = 1f;
                    Spring.cancelAll(chatScreen);
                    if (homeScreen != null) {
                        Spring.cancelAll(homeScreen);
                        homeScreen.setVisibility(View.VISIBLE);
                    }
                }
                if (state[2] > 0.5f) {
                    float w = Math.max(1f, chatScreen.getWidth());
                    float tx = Math.max(0f, dx);
                    float prog = Math.min(1f, tx / w);
                    chatScreen.setTranslationX(tx);
                    chatScreen.setAlpha(1f - prog * 0.25f);
                    if (homeScreen != null) {
                        homeScreen.setAlpha(0.35f + 0.65f * prog);
                        homeScreen.setTranslationX(-Theme.dp(chatScreen.getContext(), 28) * (1f - prog));
                    }
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (state[3] < 0.5f) return false;
                state[3] = 0f;
                float vx = 0f;
                if (vtHolder[0] != null) {
                    vtHolder[0].addMovement(ev);
                    vtHolder[0].computeCurrentVelocity(1000);
                    vx = vtHolder[0].getXVelocity();
                    vtHolder[0].recycle();
                    vtHolder[0] = null;
                }
                if (state[2] > 0.5f) {
                    state[2] = 0f;
                    float w = Math.max(1f, chatScreen.getWidth());
                    float tx = chatScreen.getTranslationX();
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP && (tx > w * 0.30f || vx > 950f)) {
                        if (haptics != null) haptics.dismiss(chatScreen);
                        if (listener != null) listener.onCommitBack();
                    } else {
                        Spring.springTranslate(chatScreen, 0f, 0f, 800f, 36f);
                        Spring.springAlpha(chatScreen, 1f, 760f, 36f, null);
                        if (homeScreen != null) {
                            Spring.springAlpha(homeScreen, 0f, 760f, 36f, () -> {
                                if (chatScreen.getVisibility() == View.VISIBLE && chatScreen.getTranslationX() < 2f) {
                                    homeScreen.setVisibility(View.GONE);
                                    homeScreen.setAlpha(1f);
                                    homeScreen.setTranslationX(0f);
                                }
                            });
                        }
                    }
                    return true;
                }
                return false;
        }
        return false;
    }

    static boolean isTouchInsideHorizontalScroll(View root, float rawX, float rawY) {
        if (root == null || root.getVisibility() != View.VISIBLE) return false;
        if (root instanceof HorizontalScrollView) {
            int[] loc = new int[2];
            root.getLocationOnScreen(loc);
            if (rawX >= loc[0] && rawX <= loc[0] + root.getWidth()
                    && rawY >= loc[1] && rawY <= loc[1] + root.getHeight()) {
                return true;
            }
        }
        if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (isTouchInsideHorizontalScroll(vg.getChildAt(i), rawX, rawY)) return true;
            }
        }
        return false;
    }

    static boolean handleChatBodySwipe(MotionEvent ev,
                                         View root,
                                         float[] state, // [0]=downX, [1]=downY, [2]=0 idle / 1 armed / 2 triggered
                                         Haptics haptics,
                                         Runnable onSwipeRightHome,
                                         Runnable onSwipeLeftOverview) {
        if (root == null) return false;
        int slop = ViewConfiguration.get(root.getContext()).getScaledTouchSlop();
        float leftEdgeExclude = Theme.dp(root.getContext(), 32);
        float bottomExcludeY = root.getHeight() - Theme.dp(root.getContext(), 132);
        float rightThresh = Math.max(Theme.dp(root.getContext(), 48), slop * 3f);
        float leftThresh = Math.max(Theme.dp(root.getContext(), 54), slop * 3f);

        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                state[0] = ev.getRawX();
                state[1] = ev.getRawY();
                boolean eligible = state[0] > leftEdgeExclude
                    && state[1] < bottomExcludeY
                    && state[1] > Theme.dp(root.getContext(), 80)
                    && !isTouchInsideHorizontalScroll(root, state[0], state[1]);
                state[2] = eligible ? 1f : 0f;
                return false;
            case MotionEvent.ACTION_MOVE:
                if (state[2] > 1.5f) return true;
                if (state[2] < 0.5f) return false;
                float dx = ev.getRawX() - state[0];
                float dy = ev.getRawY() - state[1];
                if (Math.abs(dy) > Theme.dp(root.getContext(), 28) && Math.abs(dy) > Math.abs(dx)) {
                    state[2] = 0f;
                    return false;
                }
                if (dx > rightThresh && dx > Math.abs(dy) * 1.85f) {
                    state[2] = 2f;
                    if (haptics != null) haptics.tick(root);
                    if (onSwipeRightHome != null) onSwipeRightHome.run();
                    return true;
                }
                if (dx < -leftThresh && Math.abs(dx) > Math.abs(dy) * 1.85f) {
                    state[2] = 2f;
                    if (haptics != null) haptics.tick(root);
                    if (onSwipeLeftOverview != null) onSwipeLeftOverview.run();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                boolean wasConsumed = state[2] > 1.5f;
                state[2] = 0f;
                return wasConsumed;
        }
        return false;
    }

    static void attachRowSwipeActions(final View row, final Haptics haptics, final RowSwipeListener listener) {
        attachRowSwipeActions(row, null, null, haptics, listener);
    }

    static void attachRowSwipeActions(final View row,
                                      final View leftReveal,
                                      final View rightReveal,
                                      final Haptics haptics,
                                      final RowSwipeListener listener) {
        if (row == null) return;
        final int slop = ViewConfiguration.get(row.getContext()).getScaledTouchSlop();
        final float thresh = Theme.dp(row.getContext(), 64);
        final float maxShift = Theme.dp(row.getContext(), 92);

        if (leftReveal != null) leftReveal.setVisibility(View.INVISIBLE);
        if (rightReveal != null) rightReveal.setVisibility(View.INVISIBLE);

        row.setOnTouchListener(new View.OnTouchListener() {
            float downX = 0f;
            float downY = 0f;
            boolean swiping = false;
            boolean buzzed = false;

            private void updateReveals(float tx) {
                if (leftReveal != null) {
                    if (tx > 2f) {
                        float p = Math.min(1f, tx / thresh);
                        if (leftReveal.getVisibility() != View.VISIBLE) leftReveal.setVisibility(View.VISIBLE);
                        leftReveal.setAlpha(0.25f + 0.75f * p);
                        leftReveal.setScaleX(0.84f + 0.16f * p);
                        leftReveal.setScaleY(0.84f + 0.16f * p);
                    } else if (leftReveal.getVisibility() != View.INVISIBLE) {
                        leftReveal.setVisibility(View.INVISIBLE);
                    }
                }
                if (rightReveal != null) {
                    if (tx < -2f) {
                        float p = Math.min(1f, Math.abs(tx) / thresh);
                        if (rightReveal.getVisibility() != View.VISIBLE) rightReveal.setVisibility(View.VISIBLE);
                        rightReveal.setAlpha(0.25f + 0.75f * p);
                        rightReveal.setScaleX(0.84f + 0.16f * p);
                        rightReveal.setScaleY(0.84f + 0.16f * p);
                    } else if (rightReveal.getVisibility() != View.INVISIBLE) {
                        rightReveal.setVisibility(View.INVISIBLE);
                    }
                }
            }

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        swiping = false;
                        buzzed = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        float dx = ev.getRawX() - downX;
                        float dy = ev.getRawY() - downY;
                        if (!swiping && Math.abs(dx) > slop * 1.4f && Math.abs(dx) > Math.abs(dy) * 1.65f) {
                            swiping = true;
                            Spring.cancelAll(row);
                            if (row.getParent() != null) row.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if (swiping) {
                            float damp = Math.max(-maxShift, Math.min(maxShift, dx * 0.72f));
                            row.setTranslationX(damp);
                            updateReveals(damp);
                            if (!buzzed && Math.abs(damp) >= thresh) {
                                buzzed = true;
                                if (haptics != null) haptics.tick(row);
                            } else if (buzzed && Math.abs(damp) < thresh * 0.8f) {
                                buzzed = false;
                            }
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (swiping) {
                            swiping = false;
                            float curX = row.getTranslationX();
                            Spring.springTranslate(row, 0f, 0f, 760f, 34f);
                            updateReveals(0f);
                            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                                if (curX >= thresh && listener != null) {
                                    if (haptics != null) haptics.confirm(row);
                                    listener.onSwipeRightPin();
                                } else if (curX <= -thresh && listener != null) {
                                    if (haptics != null) haptics.confirm(row);
                                    listener.onSwipeLeftStar();
                                }
                            }
                            return true;
                        }
                        return false;
                }
                return false;
            }
        });
    }

    static void attachPullToRefresh(final ScrollView scrollView,
                                    final View orbIndicator,
                                    final Haptics haptics,
                                    final Runnable onRefresh) {
        if (scrollView == null || orbIndicator == null) return;
        final int slop = ViewConfiguration.get(scrollView.getContext()).getScaledTouchSlop();
        final float triggerPx = Theme.dp(scrollView.getContext(), 68);
        final float maxPullPx = Theme.dp(scrollView.getContext(), 96);

        scrollView.setOnTouchListener(new View.OnTouchListener() {
            float downY = 0f;
            boolean pulling = false;
            boolean triggered = false;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downY = ev.getRawY();
                        pulling = false;
                        triggered = false;
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        float dy = ev.getRawY() - downY;
                        if (!pulling && scrollView.getScrollY() <= 0 && dy > slop * 1.4f) {
                            pulling = true;
                            Spring.cancelAll(orbIndicator);
                            orbIndicator.setVisibility(View.VISIBLE);
                        }
                        if (pulling) {
                            float damp = Math.max(0f, Math.min(maxPullPx, (dy - slop) * 0.38f));
                            float prog = Math.min(1f, damp / triggerPx);
                            orbIndicator.setAlpha(prog);
                            orbIndicator.setTranslationY(damp);
                            orbIndicator.setScaleX(0.68f + 0.32f * prog);
                            orbIndicator.setScaleY(0.68f + 0.32f * prog);
                            orbIndicator.setRotation(prog * 180f);
                            if (!triggered && damp >= triggerPx) {
                                triggered = true;
                                if (haptics != null) haptics.confirm(orbIndicator);
                            }
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (pulling) {
                            pulling = false;
                            boolean fire = triggered && ev.getActionMasked() == MotionEvent.ACTION_UP;
                            if (fire && onRefresh != null) {
                                Spring.springRotation(orbIndicator, orbIndicator.getRotation() + 360f, 520f, 26f);
                                onRefresh.run();
                            }
                            Spring.springAlpha(orbIndicator, 0f, 640f, 34f, () -> {
                                orbIndicator.setVisibility(View.GONE);
                                orbIndicator.setTranslationY(0f);
                            });
                        }
                        return false;
                }
                return false;
            }
        });
    }
}
