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
 * - Swipe-to-close left sidebar drawer (with live blur scrubbing)
 * - Edge swipe-back navigation from Chat to Home (with parallax reveal)
 * - Horizontal row swipe shortcuts on Home feed (Pin / Star)
 * - Pull-to-refresh floating Liquid Glass orb on Home
 */
final class GestureHelper {
    private GestureHelper() {}

    interface SheetDragListener {
        void onDragProgress(float openFraction);
        void onDismiss();
    }

    interface SidebarDragListener {
        void onDragProgress(float openFraction);
        void onClose();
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

        final View.OnTouchListener dragTouch = new View.OnTouchListener() {
            float downY = 0f;
            float downX = 0f;
            boolean dragging = false;
            boolean headerOriginated = false;
            VelocityTracker vt;

            private boolean startedInHeader(MotionEvent ev) {
                if (dragHandleHeader == null) return true;
                int[] loc = new int[2];
                dragHandleHeader.getLocationOnScreen(loc);
                return ev.getRawY() <= loc[1] + dragHandleHeader.getHeight() + Theme.dp(sheetCard.getContext(), 12);
            }

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        dragging = false;
                        headerOriginated = startedInHeader(ev);
                        if (vt != null) vt.recycle();
                        vt = VelocityTracker.obtain();
                        vt.addMovement(ev);
                        return headerOriginated;
                    case MotionEvent.ACTION_MOVE:
                        if (vt != null) vt.addMovement(ev);
                        float dy = ev.getRawY() - downY;
                        float dx = ev.getRawX() - downX;
                        if (!dragging) {
                            boolean scrollAtTop = innerScroll == null || innerScroll.getScrollY() <= 0;
                            if (Math.abs(dy) > slop && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                                if (headerOriginated || (scrollAtTop && dy > 0f)) {
                                    dragging = true;
                                    Spring.cancelAll(sheetCard);
                                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                                }
                            }
                        }
                        if (dragging) {
                            float ty = dy >= 0f ? dy : dy * 0.14f;
                            sheetCard.setTranslationY(ty);
                            float frac = 1f - Math.max(0f, Math.min(1f, ty / maxDim));
                            if (listener != null) listener.onDragProgress(frac);
                            return true;
                        }
                        return headerOriginated;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float curY = sheetCard.getTranslationY();
                        float vy = 0f;
                        if (vt != null) {
                            vt.addMovement(ev);
                            vt.computeCurrentVelocity(1000);
                            vy = vt.getYVelocity();
                            vt.recycle();
                            vt = null;
                        }
                        if (dragging) {
                            dragging = false;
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
            }
        };

        if (dragHandleHeader != null) {
            dragHandleHeader.setOnTouchListener(dragTouch);
        }
        if (innerScroll != null) {
            innerScroll.setOnTouchListener(dragTouch);
        }
    }

    static void attachSidebarDragClose(final View sidebarPanel,
                                       final View overlay,
                                       final int panelWidthPx,
                                       final Haptics haptics,
                                       final SidebarDragListener listener) {
        if (sidebarPanel == null || overlay == null) return;
        final int slop = ViewConfiguration.get(sidebarPanel.getContext()).getScaledTouchSlop();
        View.OnTouchListener tl = new View.OnTouchListener() {
            float downX = 0f;
            float downY = 0f;
            boolean dragging = false;
            VelocityTracker vt;

            @Override
            public boolean onTouch(View v, MotionEvent ev) {
                if (overlay.getVisibility() != View.VISIBLE) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getRawX();
                        downY = ev.getRawY();
                        dragging = false;
                        if (vt != null) vt.recycle();
                        vt = VelocityTracker.obtain();
                        vt.addMovement(ev);
                        return false;
                    case MotionEvent.ACTION_MOVE:
                        if (vt != null) vt.addMovement(ev);
                        float dx = ev.getRawX() - downX;
                        float dy = ev.getRawY() - downY;
                        if (!dragging && dx < -slop && Math.abs(dx) > Math.abs(dy) * 1.4f) {
                            dragging = true;
                            Spring.cancelAll(sidebarPanel);
                            v.getParent().requestDisallowInterceptTouchEvent(true);
                        }
                        if (dragging) {
                            float tx = Math.max(-panelWidthPx, Math.min(0f, dx));
                            sidebarPanel.setTranslationX(tx);
                            float frac = 1f - Math.abs(tx) / Math.max(1f, panelWidthPx);
                            if (listener != null) listener.onDragProgress(frac);
                            return true;
                        }
                        return false;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        float vx = 0f;
                        if (vt != null) {
                            vt.addMovement(ev);
                            vt.computeCurrentVelocity(1000);
                            vx = vt.getXVelocity();
                            vt.recycle();
                            vt = null;
                        }
                        if (dragging) {
                            dragging = false;
                            float curX = sidebarPanel.getTranslationX();
                            if (ev.getActionMasked() == MotionEvent.ACTION_UP
                                    && (Math.abs(curX) > panelWidthPx * 0.32f || vx < -800f)) {
                                if (haptics != null) haptics.dismiss(sidebarPanel);
                                if (listener != null) listener.onClose();
                            } else {
                                Spring.springTranslate(sidebarPanel, 0f, 0f, 820f, 36f);
                                if (listener != null) listener.onDragProgress(1f);
                            }
                            return true;
                        }
                        return false;
                }
                return false;
            }
        };
        sidebarPanel.setOnTouchListener(tl);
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
                                         float[] state, // [0]=downX, [1]=downY, [2]=armed(0/1)
                                         Haptics haptics,
                                         Runnable onSwipeRightChats,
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
                if (state[2] < 0.5f) return false;
                float dx = ev.getRawX() - state[0];
                float dy = ev.getRawY() - state[1];
                if (Math.abs(dy) > Theme.dp(root.getContext(), 28) && Math.abs(dy) > Math.abs(dx)) {
                    state[2] = 0f;
                    return false;
                }
                if (dx > rightThresh && dx > Math.abs(dy) * 1.85f) {
                    state[2] = 0f;
                    if (haptics != null) haptics.tick(root);
                    if (onSwipeRightChats != null) onSwipeRightChats.run();
                    return true;
                }
                if (dx < -leftThresh && Math.abs(dx) > Math.abs(dy) * 1.85f) {
                    state[2] = 0f;
                    if (haptics != null) haptics.tick(root);
                    if (onSwipeLeftOverview != null) onSwipeLeftOverview.run();
                    return true;
                }
                return false;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                state[2] = 0f;
                return false;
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
