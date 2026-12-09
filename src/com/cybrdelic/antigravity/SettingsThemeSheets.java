package com.cybrdelic.antigravity;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Settings, Bridge Diagnostics, and Theme & Colors Studio sheets. */
final class SettingsThemeSheets {
    private final SheetsController ctrl;
    private final Context ctx;
    private final SheetsController.Host host;

    SettingsThemeSheets(SheetsController ctrl) {
        this.ctrl = ctrl;
        this.ctx = ctrl.ctx;
        this.host = ctrl.host;
    }

    void showThemeSheet() {
        showThemeSheet(Theme.CAT_ALL, 0, true);
    }

    void showThemeSheet(final String initialCategory, final int restoreScrollY, boolean animateEntrance) {
        final Theme th = host.theme();
        final String[] activeCat = {
            (initialCategory != null && !initialCategory.isEmpty()) ? initialCategory : Theme.CAT_ALL
        };

        TextView badge = UiWidgets.boldText(ctx, th.themeName, 11f, th.BLUE_TEXT);
        badge.setPadding(Theme.dp(ctx, 9), Theme.dp(ctx, 4), Theme.dp(ctx, 9), Theme.dp(ctx, 4));
        badge.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 99)));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.rightMargin = Theme.dp(ctx, 6);
        badge.setLayoutParams(bLp);

        LinearLayout sheet = ctrl.openBottomSheet("Themes & Colors", badge, animateEntrance);

        // Category Tabs with sliding Spring indicator
        FrameLayout tabsHost = new FrameLayout(ctx);
        tabsHost.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams thLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 36));
        thLp.bottomMargin = Theme.dp(ctx, 10);
        sheet.addView(tabsHost, thLp);

        final View catIndicator = new View(ctx);
        catIndicator.setBackground(Theme.rect(th.SURFACE_HOVER, th.BORDER_SUBTLE,
            Math.max(1, Theme.dp(ctx, 0.8f)), Theme.dp(ctx, 8)));
        FrameLayout.LayoutParams ciLp = new FrameLayout.LayoutParams(
            Theme.dp(ctx, 60), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.LEFT | Gravity.CENTER_VERTICAL);
        ciLp.topMargin = Theme.dp(ctx, 3);
        ciLp.bottomMargin = Theme.dp(ctx, 3);
        tabsHost.addView(catIndicator, ciLp);

        final LinearLayout tabRow = new LinearLayout(ctx);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        tabRow.setGravity(Gravity.CENTER_VERTICAL);
        tabRow.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        tabsHost.addView(tabRow, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Scrollable Swatch Grid
        final ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 360)));

        // GUI Accent Swatch Strip (pinned above grid)
        TextView accHdr = UiWidgets.text(ctx, "GUI Accent Color", 11.5f, th.MUTED, true);
        accHdr.setPadding(0, 0, 0, Theme.dp(ctx, 6));
        sheet.addView(accHdr);

        HorizontalScrollView accScroll = new HorizontalScrollView(ctx);
        accScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        asLp.bottomMargin = Theme.dp(ctx, 12);
        sheet.addView(accScroll, asLp);

        LinearLayout accRow = new LinearLayout(ctx);
        accRow.setOrientation(LinearLayout.HORIZONTAL);
        accRow.setClipChildren(false);
        accRow.setPadding(Theme.dp(ctx, 2), Theme.dp(ctx, 2), Theme.dp(ctx, 2), Theme.dp(ctx, 2));
        accScroll.addView(accRow);

        for (final Theme.AccentSpec acc : Theme.ACCENTS) {
            boolean sel = acc.id.equals(th.accentId);
            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER_HORIZONTAL);
            item.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 2), Theme.dp(ctx, 4), Theme.dp(ctx, 2));
            item.setClickable(true);
            Spring.attachPressSpring(item, 0.90f);

            FrameLayout ring = new FrameLayout(ctx);
            ring.setBackground(Theme.circle(Color.TRANSPARENT, sel ? th.INK : th.BORDER,
                sel ? Theme.dp(ctx, 2) : Math.max(1, Theme.dp(ctx, 1f))));
            View dot = new View(ctx);
            int swatchCol = Theme.accentSwatchColor(acc, th.lightMode);
            dot.setBackground(Theme.circle(swatchCol, Color.TRANSPARENT, 0));
            ring.addView(dot, new FrameLayout.LayoutParams(Theme.dp(ctx, 22), Theme.dp(ctx, 22), Gravity.CENTER));
            if ("auto".equals(acc.id)) {
                TextView aTv = UiWidgets.boldText(ctx, "A", 10.5f, Theme.contrastOn(swatchCol));
                aTv.setGravity(Gravity.CENTER);
                ring.addView(aTv, new FrameLayout.LayoutParams(Theme.dp(ctx, 22), Theme.dp(ctx, 22), Gravity.CENTER));
            }
            item.addView(ring, new LinearLayout.LayoutParams(Theme.dp(ctx, 30), Theme.dp(ctx, 30)));

            TextView lbl = UiWidgets.text(ctx, acc.name, 10f, sel ? th.INK : th.FAINT, sel);
            lbl.setPadding(0, Theme.dp(ctx, 3), 0, 0);
            item.addView(lbl);

            item.setOnClickListener(v -> {
                host.haptics().tick(v);
                Spring.pop(ring, 0.84f);
                host.onSetTheme(th.themeId, acc.id, true, activeCat[0], sv.getScrollY());
            });
            accRow.addView(item);
        }

        TextView presetHdr = UiWidgets.text(ctx, "GUI Theme Presets", 11.5f, th.MUTED, true);
        presetHdr.setPadding(0, 0, 0, Theme.dp(ctx, 6));
        sheet.addView(presetHdr);

        sheet.addView(sv);

        final LinearLayout grid = new LinearLayout(ctx);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setClipChildren(false);
        grid.setPadding(0, Theme.dp(ctx, 2), 0, Theme.dp(ctx, 10));
        sv.addView(grid);

        final Runnable[] populateGrid = new Runnable[1];
        populateGrid[0] = () -> {
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot snap = FlipAnimator.capture(grid);
            grid.removeAllViews();

            List<Theme.ThemeSpec> matching = new ArrayList<>();
            for (Theme.ThemeSpec s : Theme.PRESETS) {
                if (Theme.CAT_ALL.equals(activeCat[0]) || s.category.equals(activeCat[0])) {
                    matching.add(s);
                }
            }

            LinearLayout row = null;
            for (int i = 0; i < matching.size(); i++) {
                if (i % 2 == 0) {
                    row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setClipChildren(false);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.bottomMargin = Theme.dp(ctx, 8);
                    grid.addView(row, rLp);
                }

                final Theme.ThemeSpec spec = matching.get(i);
                final Theme pv = new Theme(spec.id, th.accentId);
                final boolean sel = spec.id.equals(th.themeId);

                LinearLayout card = new LinearLayout(ctx);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 8), Theme.dp(ctx, 8), Theme.dp(ctx, 8));
                card.setBackground(Theme.rect(pv.SURFACE, sel ? pv.BLUE : pv.BORDER,
                    sel ? Theme.dp(ctx, 2) : Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
                card.setClickable(true);
                Spring.attachPressSpring(card, 0.96f);
                FlipAnimator.tag(card, "theme_card:" + spec.id);

                LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i % 2 == 0) cLp.rightMargin = Theme.dp(ctx, 8);
                card.setLayoutParams(cLp);

                // Mini live GUI preview frame
                LinearLayout miniGui = new LinearLayout(ctx);
                miniGui.setOrientation(LinearLayout.HORIZONTAL);
                miniGui.setBackground(Theme.rect(pv.BG, pv.BORDER_SUBTLE,
                    Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
                miniGui.setClipToOutline(true);
                LinearLayout.LayoutParams mgLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 48));
                mgLp.bottomMargin = Theme.dp(ctx, 7);
                card.addView(miniGui, mgLp);

                // Mini sidebar sliver
                LinearLayout miniSb = new LinearLayout(ctx);
                miniSb.setOrientation(LinearLayout.VERTICAL);
                miniSb.setBackgroundColor(pv.SIDEBAR_BG);
                miniSb.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 5), Theme.dp(ctx, 3), Theme.dp(ctx, 4));
                View sbDot = new View(ctx);
                sbDot.setBackground(Theme.rect(pv.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 2)));
                miniSb.addView(sbDot, new LinearLayout.LayoutParams(Theme.dp(ctx, 8), Theme.dp(ctx, 3)));
                View sbLine = new View(ctx);
                sbLine.setBackground(Theme.rect(pv.FAINT, Color.TRANSPARENT, 0, Theme.dp(ctx, 2)));
                LinearLayout.LayoutParams slLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 6), Theme.dp(ctx, 2));
                slLp.topMargin = Theme.dp(ctx, 4);
                miniSb.addView(sbLine, slLp);
                miniGui.addView(miniSb, new LinearLayout.LayoutParams(Theme.dp(ctx, 15), ViewGroup.LayoutParams.MATCH_PARENT));

                // Mini chat area
                LinearLayout miniMain = new LinearLayout(ctx);
                miniMain.setOrientation(LinearLayout.VERTICAL);
                miniMain.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 5), Theme.dp(ctx, 6), Theme.dp(ctx, 5));
                miniGui.addView(miniMain, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

                // Mini top dots
                LinearLayout miniTop = new LinearLayout(ctx);
                miniTop.setOrientation(LinearLayout.HORIZONTAL);
                miniTop.setGravity(Gravity.CENTER_VERTICAL);
                View mTitle = new View(ctx);
                mTitle.setBackground(Theme.rect(pv.INK, Color.TRANSPARENT, 0, Theme.dp(ctx, 2)));
                miniTop.addView(mTitle, new LinearLayout.LayoutParams(Theme.dp(ctx, 28), Theme.dp(ctx, 3)));
                miniTop.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
                View mGreen = new View(ctx);
                mGreen.setBackground(Theme.circle(pv.GREEN, Color.TRANSPARENT, 0));
                miniTop.addView(mGreen, new LinearLayout.LayoutParams(Theme.dp(ctx, 4), Theme.dp(ctx, 4)));
                miniMain.addView(miniTop);

                // Mini bubble + bottom bar
                miniMain.addView(new View(ctx), new LinearLayout.LayoutParams(1, 0, 1f));
                LinearLayout miniBot = new LinearLayout(ctx);
                miniBot.setOrientation(LinearLayout.HORIZONTAL);
                miniBot.setGravity(Gravity.CENTER_VERTICAL);
                View pill = new View(ctx);
                pill.setBackground(Theme.rect(pv.BLUE_SUBTLE, pv.BLUE, Math.max(1, Theme.dp(ctx, 0.8f)), Theme.dp(ctx, 99)));
                miniBot.addView(pill, new LinearLayout.LayoutParams(Theme.dp(ctx, 22), Theme.dp(ctx, 7)));
                miniBot.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));
                View sendDot = new View(ctx);
                sendDot.setBackground(Theme.circle(pv.SEND_BG, Color.TRANSPARENT, 0));
                miniBot.addView(sendDot, new LinearLayout.LayoutParams(Theme.dp(ctx, 10), Theme.dp(ctx, 10)));
                miniMain.addView(miniBot);

                // Label + checkmark footer
                LinearLayout foot = new LinearLayout(ctx);
                foot.setOrientation(LinearLayout.HORIZONTAL);
                foot.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout txtCol = new LinearLayout(ctx);
                txtCol.setOrientation(LinearLayout.VERTICAL);
                TextView nTv = UiWidgets.text(ctx, spec.name, 12.5f, pv.INK, true);
                nTv.setSingleLine(true);
                nTv.setEllipsize(TextUtils.TruncateAt.END);
                txtCol.addView(nTv);
                TextView sTv = UiWidgets.text(ctx, spec.subtitle, 10f, pv.FAINT, false);
                sTv.setSingleLine(true);
                sTv.setEllipsize(TextUtils.TruncateAt.END);
                txtCol.addView(sTv);
                foot.addView(txtCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                if (sel) {
                    ImageView ck = new ImageView(ctx);
                    ck.setImageDrawable(new AgIcons("check_circle", pv.BLUE_TEXT).size(Theme.dp(ctx, 15)));
                    foot.addView(ck, new LinearLayout.LayoutParams(Theme.dp(ctx, 15), Theme.dp(ctx, 15)));
                }
                card.addView(foot);

                card.setOnClickListener(v -> {
                    host.haptics().confirm(v);
                    Spring.flipSwap(card, null);
                    host.onSetTheme(spec.id, th.accentId, true, activeCat[0], sv.getScrollY());
                });

                row.addView(card);
            }
            if (matching.size() % 2 == 1 && row != null) {
                row.addView(new View(ctx), new LinearLayout.LayoutParams(0, Theme.dp(ctx, 10), 1f));
            }

            if (snap.isEmpty()) {
                FlipAnimator.staggerIn(grid, 14, 0f, Theme.dp(ctx, 10), 0.94f);
            } else {
                FlipAnimator.play(grid, snap, new FlipAnimator.Config()
                    .enter(0f, Theme.dp(ctx, 12), 0.92f)
                    .spring(760f, 34f)
                    .stagger(12, 8));
            }
        };

        final String[][] cats = {
            {Theme.CAT_ALL, "All"},
            {Theme.CAT_BLACK, "Black"},
            {Theme.CAT_COLOR, "Colored"},
            {Theme.CAT_LIGHT, "Light"}
        };
        final Map<String, TextView> catViews = new LinkedHashMap<>();
        final Runnable updateCatTabs = () -> {
            for (Map.Entry<String, TextView> e : catViews.entrySet()) {
                boolean s = e.getKey().equals(activeCat[0]);
                e.getValue().setTextColor(s ? th.INK : th.FAINT);
                e.getValue().setTypeface(s ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
            }
            final TextView actTv = catViews.get(activeCat[0]);
            if (actTv != null) {
                tabRow.post(() -> {
                    int w = actTv.getWidth();
                    if (w <= 0) return;
                    Spring.springWidth(catIndicator, w, 780f, 35f);
                    Spring.springTranslate(catIndicator, actTv.getLeft() + Theme.dp(ctx, 3), 0f, 780f, 35f);
                });
            }
        };

        for (final String[] c : cats) {
            TextView tv = UiWidgets.text(ctx, c[1], 12f, c[0].equals(activeCat[0]) ? th.INK : th.FAINT, true);
            tv.setGravity(Gravity.CENTER);
            tv.setClickable(true);
            tv.setOnClickListener(v -> {
                if (c[0].equals(activeCat[0])) return;
                host.haptics().tick(v);
                activeCat[0] = c[0];
                Spring.pop(v, 0.94f);
                updateCatTabs.run();
                populateGrid[0].run();
            });
            catViews.put(c[0], tv);
            tabRow.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        }

        updateCatTabs.run();
        populateGrid[0].run();
        if (restoreScrollY > 0) {
            sv.post(() -> sv.scrollTo(0, restoreScrollY));
        }
    }

    // --------------------------------------------------- SETTINGS SHEET ----

    void showSettingsSheet() {
        final Theme th = host.theme();
        LinearLayout sheet = ctrl.openBottomSheet("Settings", null, !ctrl.isModalAlive());

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 500)));
        sheet.addView(sv);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        // Appearance (Theme summary + quick preset pills + full Theme Studio button)
        body.addView(UiWidgets.text(ctx, "Appearance", 12.5f, th.MUTED, true));
        LinearLayout themeBox = new LinearLayout(ctx);
        themeBox.setOrientation(LinearLayout.VERTICAL);
        themeBox.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 10), Theme.dp(ctx, 12), Theme.dp(ctx, 10));
        themeBox.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams trLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trLp.topMargin = Theme.dp(ctx, 6);
        trLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(themeBox, trLp);

        LinearLayout themeTop = new LinearLayout(ctx);
        themeTop.setOrientation(LinearLayout.HORIZONTAL);
        themeTop.setGravity(Gravity.CENTER_VERTICAL);
        themeTop.setClickable(true);
        Spring.attachPressSpring(themeTop, 0.985f);
        themeTop.setOnClickListener(v -> {
            host.haptics().tick(v);
            showThemeSheet(Theme.CAT_ALL, 0, true);
        });

        LinearLayout swatchDots = new LinearLayout(ctx);
        swatchDots.setOrientation(LinearLayout.HORIZONTAL);
        swatchDots.setGravity(Gravity.CENTER_VERTICAL);
        swatchDots.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 5), Theme.dp(ctx, 6), Theme.dp(ctx, 5));
        swatchDots.setBackground(Theme.rect(th.BG, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
        View d1 = new View(ctx); d1.setBackground(Theme.circle(th.INK, Color.TRANSPARENT, 0));
        View d2 = new View(ctx); d2.setBackground(Theme.circle(th.BLUE, Color.TRANSPARENT, 0));
        LinearLayout.LayoutParams d2Lp = new LinearLayout.LayoutParams(Theme.dp(ctx, 10), Theme.dp(ctx, 10));
        d2Lp.leftMargin = Theme.dp(ctx, 4);
        swatchDots.addView(d1, new LinearLayout.LayoutParams(Theme.dp(ctx, 10), Theme.dp(ctx, 10)));
        swatchDots.addView(d2, d2Lp);
        themeTop.addView(swatchDots);

        LinearLayout tInfo = new LinearLayout(ctx);
        tInfo.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tiLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tiLp.leftMargin = Theme.dp(ctx, 10);
        tInfo.setLayoutParams(tiLp);
        tInfo.addView(UiWidgets.text(ctx, th.themeName, 13.5f, th.INK, true));
        Theme.AccentSpec activeAcc = Theme.findAccent(th.accentId);
        tInfo.addView(UiWidgets.text(ctx, "Accent: " + activeAcc.name + " \u00b7 " + Theme.PRESETS.length + " themes",
            11.5f, th.FAINT, false));
        themeTop.addView(tInfo);

        TextView customizeBtn = UiWidgets.boldText(ctx, "Themes & Colors \u203a", 12f, th.BLUE_TEXT);
        customizeBtn.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 6), Theme.dp(ctx, 10), Theme.dp(ctx, 6));
        customizeBtn.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
        themeTop.addView(customizeBtn);
        themeBox.addView(themeTop);

        // Quick 1-tap theme chips inside Settings
        HorizontalScrollView qScroll = new HorizontalScrollView(ctx);
        qScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout.LayoutParams qsLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        qsLp.topMargin = Theme.dp(ctx, 10);
        themeBox.addView(qScroll, qsLp);

        LinearLayout qRow = new LinearLayout(ctx);
        qRow.setOrientation(LinearLayout.HORIZONTAL);
        qScroll.addView(qRow);
        String[] quickIds = {"obsidian", "oled_black", "black_cyan", "black_crimson", "midnight", "aurora", "forest", "amethyst", "light", "warm_paper"};
        for (final String qid : quickIds) {
            final Theme.ThemeSpec sp = Theme.findPreset(qid);
            Theme pv = new Theme(sp.id, "auto");
            boolean act = sp.id.equals(th.themeId);
            LinearLayout chip = new LinearLayout(ctx);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
            chip.setBackground(Theme.rect(act ? pv.BLUE_SUBTLE : pv.BG,
                act ? pv.BLUE : th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 99)));
            LinearLayout.LayoutParams chLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            chLp.rightMargin = Theme.dp(ctx, 6);
            chip.setLayoutParams(chLp);
            Spring.attachPressSpring(chip, 0.94f);

            View cDot = new View(ctx);
            cDot.setBackground(Theme.circle(pv.BLUE, Color.TRANSPARENT, 0));
            LinearLayout.LayoutParams cdLp = new LinearLayout.LayoutParams(Theme.dp(ctx, 8), Theme.dp(ctx, 8));
            cdLp.rightMargin = Theme.dp(ctx, 5);
            chip.addView(cDot, cdLp);
            chip.addView(UiWidgets.text(ctx, sp.name, 11.5f, act ? th.INK : pv.INK, act));
            chip.setOnClickListener(v -> {
                host.haptics().tick(v);
                Spring.pop(v, 0.92f);
                host.onSetTheme(sp.id, "auto", false, Theme.CAT_ALL, 0);
            });
            qRow.addView(chip);
        }

        // Providers, YOLO Mode & Per-Provider Defaults
        body.addView(UiWidgets.text(ctx, "Providers & YOLO Mode", 12.5f, th.MUTED, true));
        LinearLayout provCard = new LinearLayout(ctx);
        provCard.setOrientation(LinearLayout.VERTICAL);
        provCard.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pvLp.topMargin = Theme.dp(ctx, 6);
        pvLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(provCard, pvLp);

        final TextView provSummaryTv = UiWidgets.text(ctx, buildAllProvidersSummary(), 11.5f, th.FAINT, false);
        provSummaryTv.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 10), Theme.dp(ctx, 12), Theme.dp(ctx, 2));
        provCard.addView(provSummaryTv);

        boolean allYoloNow = "yolo".equals(host.getProviderApprovalMode("gemini"))
            && "yolo".equals(host.getProviderApprovalMode("codex"))
            && "yolo".equals(host.getProviderApprovalMode("claude"));
        provCard.addView(ctrl.switchRow("\u26A1 YOLO Mode (All Providers)",
            "Auto-approve tools & edits on Codex, Claude & Gemini ACP",
            allYoloNow, newOn -> {
                host.setYoloAllProviders(newOn);
                provSummaryTv.setText(buildAllProvidersSummary());
            }));
        provCard.addView(UiWidgets.hairline(ctx, th, 12));

        LinearLayout allProvRow = new LinearLayout(ctx);
        allProvRow.setOrientation(LinearLayout.HORIZONTAL);
        allProvRow.setGravity(Gravity.CENTER_VERTICAL);
        allProvRow.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 11), Theme.dp(ctx, 12), Theme.dp(ctx, 11));
        allProvRow.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 10)));
        allProvRow.setClickable(true);
        Spring.attachPressSpring(allProvRow, 0.985f);
        allProvRow.setOnClickListener(v -> {
            host.haptics().tick(v);
            showProviderSettingsSheet(host.getSelectedProvider());
        });
        ImageView apIc = new ImageView(ctx);
        apIc.setImageDrawable(new AgIcons("settings", th.BLUE_TEXT).size(Theme.dp(ctx, 16)));
        allProvRow.addView(apIc, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));
        LinearLayout apCol = new LinearLayout(ctx);
        apCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams apcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        apcLp.leftMargin = Theme.dp(ctx, 10);
        apCol.addView(UiWidgets.text(ctx, "Configure Each Provider", 13.5f, th.INK, true));
        apCol.addView(UiWidgets.text(ctx, "Gemini ACP/Desktop, Codex & Claude models, effort & YOLO", 11.5f, th.FAINT, false));
        allProvRow.addView(apCol, apcLp);
        allProvRow.addView(UiWidgets.boldText(ctx, "Open \u203a", 12f, th.BLUE_TEXT));
        provCard.addView(allProvRow);

        // Liquid Glass & Global Illumination atmosphere control
        body.addView(UiWidgets.text(ctx, "Glass & GI Atmosphere", 12.5f, th.MUTED, true));
        LinearLayout glassSeg = new LinearLayout(ctx);
        glassSeg.setOrientation(LinearLayout.HORIZONTAL);
        glassSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        glassSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams gbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gbLp.topMargin = Theme.dp(ctx, 6);
        gbLp.bottomMargin = Theme.dp(ctx, 14);
        final String curGlass = host.getGlassMode();
        final String[][] glassModes = {{"full", "Full Glass & GI"}, {"subtle", "Subtle"}};
        final TextView[] glassSegTvs = new TextView[glassModes.length];
        for (int idx = 0; idx < glassModes.length; idx++) {
            final int pos = idx;
            final String[] gm = glassModes[idx];
            boolean act = gm[0].equals(curGlass);
            TextView tv = UiWidgets.text(ctx, gm[1], 12f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setGlassMode(gm[0]);
                for (int k = 0; k < glassSegTvs.length; k++) {
                    boolean a = (k == pos);
                    glassSegTvs[k].setTextColor(a ? th.INK : th.FAINT);
                    glassSegTvs[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    glassSegTvs[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)) : null);
                    if (a) Spring.pop(glassSegTvs[k], 0.94f);
                }
            });
            glassSegTvs[idx] = tv;
            glassSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.addView(glassSeg, gbLp);

        // Composer default inside chat (in-place FLIP!)
        body.addView(UiWidgets.text(ctx, "In-Chat Composer Default", 12.5f, th.MUTED, true));
        LinearLayout sendSeg = new LinearLayout(ctx);
        sendSeg.setOrientation(LinearLayout.HORIZONTAL);
        sendSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        sendSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams sgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sgLp.topMargin = Theme.dp(ctx, 6);
        sgLp.bottomMargin = Theme.dp(ctx, 14);
        String ct = host.getComposerTarget();
        final String[][] targets = {{"reply", "Reply here"}, {"new", "New chat"}, {"followup", "Follow-up"}};
        final TextView[] setSegTvs = new TextView[targets.length];
        for (int idx = 0; idx < targets.length; idx++) {
            final int pos = idx;
            final String[] tg = targets[idx];
            boolean act = tg[0].equals(ct);
            TextView tv = UiWidgets.text(ctx, tg[1], 12f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setComposerTarget(tg[0]);
                for (int k = 0; k < setSegTvs.length; k++) {
                    boolean a = (k == pos);
                    setSegTvs[k].setTextColor(a ? th.INK : th.FAINT);
                    setSegTvs[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    setSegTvs[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)) : null);
                    if (a) Spring.pop(setSegTvs[k], 0.94f);
                }
            });
            setSegTvs[idx] = tv;
            sendSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.addView(sendSeg, sgLp);

        // Chat Display switches (animated in-place without sheet reload!)
        body.addView(UiWidgets.text(ctx, "Agent Canvas", 12.5f, th.MUTED, true));
        LinearLayout prefsGroup = new LinearLayout(ctx);
        prefsGroup.setOrientation(LinearLayout.VERTICAL);
        prefsGroup.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams pgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pgLp.topMargin = Theme.dp(ctx, 6);
        pgLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(prefsGroup, pgLp);

        prefsGroup.addView(ctrl.switchRow("Keep Screen Awake", "Prevent sleep during live agent runs",
            host.isKeepAwake(), newOn -> {
                host.setKeepAwake(newOn);
                host.onPrefsChanged();
            }));
        prefsGroup.addView(UiWidgets.hairline(ctx, th, 12));
        prefsGroup.addView(ctrl.switchRow("Include Thought Process", "Show reasoning inside Worked disclosure",
            host.isShowThinking(), newOn -> {
                host.setShowThinking(newOn);
                host.onPrefsChanged();
            }));
        prefsGroup.addView(UiWidgets.hairline(ctx, th, 12));
        prefsGroup.addView(ctrl.switchRow("Include Tool Steps", "Show file reads, edits, and commands",
            host.isShowTools(), newOn -> {
                host.setShowTools(newOn);
                host.onPrefsChanged();
            }));
        prefsGroup.addView(UiWidgets.hairline(ctx, th, 12));
        prefsGroup.addView(ctrl.switchRow("Reply Completion Haptic", "Pulse gently when an active turn finishes",
            host.isNotifyOnComplete(), newOn -> {
                host.setNotifyOnComplete(newOn);
            }));
        prefsGroup.addView(UiWidgets.hairline(ctx, th, 12));
        prefsGroup.addView(ctrl.switchRow("Background Alert Monitor", "Foreground listener for finishes, approvals & low quota",
            host.isBackgroundMonitorEnabled(), newOn -> {
                host.setBackgroundMonitorEnabled(newOn);
            }));

        // Home Feed Order (keep created-time order by default so live agents don't jump around)
        body.addView(UiWidgets.text(ctx, "Home Feed Order", 12.5f, th.MUTED, true));
        LinearLayout sortSeg = new LinearLayout(ctx);
        sortSeg.setOrientation(LinearLayout.HORIZONTAL);
        sortSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        sortSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams srtLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srtLp.topMargin = Theme.dp(ctx, 6);
        srtLp.bottomMargin = Theme.dp(ctx, 14);
        final boolean sortRecentNow = host.isHomeSortByRecent();
        final String[] sortLabels = {"Newest created (Stable)", "Recent activity"};
        final TextView[] sortBtns = new TextView[2];
        for (int sIdx = 0; sIdx < 2; sIdx++) {
            final boolean isRecent = (sIdx == 1);
            boolean act = (isRecent == sortRecentNow);
            TextView tv = UiWidgets.text(ctx, sortLabels[sIdx], 12f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setHomeSortByRecent(isRecent);
                for (int k = 0; k < 2; k++) {
                    boolean a = ((k == 1) == isRecent);
                    sortBtns[k].setTextColor(a ? th.INK : th.FAINT);
                    sortBtns[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    sortBtns[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)) : null);
                    if (a) Spring.pop(sortBtns[k], 0.94f);
                }
            });
            sortBtns[sIdx] = tv;
            sortSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.addView(sortSeg, srtLp);

        // New Chat Engine toggle (Desktop Sync vs Official Interactive ACP)
        body.addView(UiWidgets.text(ctx, "New Chat Engine", 12.5f, th.MUTED, true));
        LinearLayout engSeg = new LinearLayout(ctx);
        engSeg.setOrientation(LinearLayout.HORIZONTAL);
        engSeg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        engSeg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams egLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        egLp.topMargin = Theme.dp(ctx, 6);
        egLp.bottomMargin = Theme.dp(ctx, 4);
        final boolean acpNow = "acp".equalsIgnoreCase(host.getChatEngine());
        final String[] engLabels = {"Desktop Sync", "Interactive ACP"};
        final TextView[] engBtns = new TextView[2];
        for (int eIdx = 0; eIdx < 2; eIdx++) {
            final boolean isAcp = (eIdx == 1);
            boolean act = (isAcp == acpNow);
            TextView tv = UiWidgets.text(ctx, engLabels[eIdx], 12f, act ? th.INK : th.FAINT, act);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
            if (act) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)));
            Spring.attachPressSpring(tv, 0.96f);
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                host.setChatEngine(isAcp ? "acp" : "desktop");
                for (int k = 0; k < 2; k++) {
                    boolean a = ((k == 1) == isAcp);
                    engBtns[k].setTextColor(a ? th.INK : th.FAINT);
                    engBtns[k].setTypeface(a ? Typeface.create("sans-serif-medium", Typeface.NORMAL) : Typeface.DEFAULT);
                    engBtns[k].setBackground(a ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 9)) : null);
                    if (a) Spring.pop(engBtns[k], 0.94f);
                }
            });
            engBtns[eIdx] = tv;
            engSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        body.addView(engSeg, egLp);
        String agyHint = host.api().isLastAgyReady()
            ? "Interactive ACP supports remote approvals & instant stop (agy ACP ready)"
            : (host.api().isLastAgyInstalled()
                ? "Run 'agy' once on PC to sign in for ACP & /btw"
                : "Official agy CLI not detected on host PC");
        TextView agyHintTv = UiWidgets.text(ctx, agyHint, 11f, th.FAINT, false);
        LinearLayout.LayoutParams ahLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ahLp.bottomMargin = Theme.dp(ctx, 14);
        agyHintTv.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 2), Theme.dp(ctx, 4), 0);
        body.addView(agyHintTv, ahLp);

        // Quick shortcut to Usage & Token Meters (keeps Home header uncluttered)
        LinearLayout usageCard = new LinearLayout(ctx);
        usageCard.setOrientation(LinearLayout.HORIZONTAL);
        usageCard.setGravity(Gravity.CENTER_VERTICAL);
        usageCard.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 10), Theme.dp(ctx, 12), Theme.dp(ctx, 10));
        usageCard.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        usageCard.setClickable(true);
        Spring.attachPressSpring(usageCard, 0.985f);
        usageCard.setOnClickListener(v -> {
            host.haptics().tick(v);
            host.onOpenUsageSheet();
        });
        ImageView ugIc = new ImageView(ctx);
        ugIc.setImageDrawable(new AgIcons("gauge", th.BLUE_TEXT).size(Theme.dp(ctx, 16)));
        usageCard.addView(ugIc, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));
        LinearLayout ugTextCol = new LinearLayout(ctx);
        ugTextCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams ugTLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        ugTLp.leftMargin = Theme.dp(ctx, 10);
        ugTextCol.addView(UiWidgets.text(ctx, "Usage & Token Meters", 13.5f, th.INK, true));
        ugTextCol.addView(UiWidgets.text(ctx, "Context window, 5h/7d & local totals", 11.5f, th.FAINT, false));
        usageCard.addView(ugTextCol, ugTLp);
        usageCard.addView(UiWidgets.boldText(ctx, "Open \u203a", 12f, th.BLUE_TEXT));
        LinearLayout.LayoutParams ucLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ucLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(usageCard, ucLp);

        // Bridge Connection
        body.addView(UiWidgets.text(ctx, "Bridge Connection", 12.5f, th.MUTED, true));
        LinearLayout bGroup = new LinearLayout(ctx);
        bGroup.setOrientation(LinearLayout.VERTICAL);
        bGroup.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 12), Theme.dp(ctx, 12), Theme.dp(ctx, 12));
        bGroup.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bgLp.topMargin = Theme.dp(ctx, 6);
        bgLp.bottomMargin = Theme.dp(ctx, 14);
        body.addView(bGroup, bgLp);

        String ep = host.api().getActiveLabel();
        long lat = host.api().getLastLatencyMs();
        bGroup.addView(UiWidgets.text(ctx, lat >= 0 ? (ep + " \u00B7 " + lat + "ms") : ep,
            12f, lat >= 0 ? th.GREEN : th.RED, true));

        bGroup.addView(ctrl.fieldTitle("LAN URL"));
        final EditText lanEt = ctrl.settingsInput(host.api().getLanUrl(), "http://192.168.1.100:4420");
        bGroup.addView(lanEt);

        bGroup.addView(ctrl.fieldTitle("Tailscale URL"));
        final EditText tsEt = ctrl.settingsInput(host.api().getTailscaleUrl(), "https://host.tailnet.ts.net or http://100.64.0.1:4420");
        bGroup.addView(tsEt);

        bGroup.addView(ctrl.fieldTitle("Bearer Token"));
        final EditText tokEt = ctrl.settingsInput(host.api().getToken(), "Bridge token");
        bGroup.addView(tokEt);

        TextView saveBtn = UiWidgets.boldText(ctx, "Save & Test Connection", 13f, th.ON_BLUE);
        saveBtn.setGravity(Gravity.CENTER);
        saveBtn.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
        saveBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        saveBtn.setClickable(true);
        Spring.attachPressSpring(saveBtn, 0.96f);
        saveBtn.setOnClickListener(v -> {
            host.haptics().confirm(v);
            host.hideKeyboard(tokEt);
            host.onTestBridge(lanEt.getText().toString(), tsEt.getText().toString(), tokEt.getText().toString());
        });
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sbLp.topMargin = Theme.dp(ctx, 12);
        bGroup.addView(saveBtn, sbLp);

        body.addView(ctrl.diagLine("Language Server", host.api().isLastLsConnected() ? "Connected" : "Unknown"));
        body.addView(ctrl.diagLine("Antigravity CLI (ACP)",
            host.api().isLastAgyReady() ? "Ready" : (host.api().isLastAgyInstalled() ? "Installed (Sign-in needed)" : "Not installed")));
        body.addView(ctrl.diagLine("Codex App-Server", host.api().isLastCodexEnabled() ? "Ready" : "Not configured"));
        body.addView(ctrl.diagLine("Claude Code SDK", host.api().isLastClaudeEnabled() ? "Ready" : "Not configured"));
        body.addView(ctrl.diagLine("Android", "API " + Build.VERSION.SDK_INT + " (" + Build.VERSION.RELEASE + ")"));
    }

    private String buildAllProvidersSummary() {
        return "Gemini: " + Models.approvalModeShortLabel(host.getProviderApprovalMode("gemini"))
            + ("acp".equalsIgnoreCase(host.getChatEngine()) ? " (ACP)" : " (Desktop)")
            + " \u00b7 Codex: " + Models.approvalModeShortLabel(host.getProviderApprovalMode("codex"))
            + " \u00b7 Claude: " + Models.approvalModeShortLabel(host.getProviderApprovalMode("claude"));
    }

    void showProviderSettingsSheet(final String focusProvider) {
        final Theme th = host.theme();
        boolean morph = ctrl.isModalAlive();
        FrameLayout refreshBtn = UiWidgets.framelessIconBtn(ctx, th, "refresh", th.MUTED, 16, 32, v -> {
            host.haptics().tick(v);
            Spring.springRotation(v, 360f, 520f, 28f);
            host.loadProviderSettings(() -> showProviderSettingsSheet(focusProvider));
        });
        LinearLayout sheet = ctrl.openBottomSheet("Provider Settings & YOLO", refreshBtn, !morph);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ctrl.capSheetBodyPx(520)));
        sheet.addView(sv);

        LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        boolean allYolo = "yolo".equals(host.getProviderApprovalMode("gemini"))
            && "yolo".equals(host.getProviderApprovalMode("codex"))
            && "yolo".equals(host.getProviderApprovalMode("claude"));
        LinearLayout masterCard = new LinearLayout(ctx);
        masterCard.setOrientation(LinearLayout.VERTICAL);
        masterCard.setBackground(Theme.rect(allYolo ? Theme.withAlpha(th.AMBER, 24) : th.SURFACE,
            allYolo ? th.AMBER : th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams mcLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mcLp.bottomMargin = Theme.dp(ctx, 12);
        body.addView(masterCard, mcLp);
        masterCard.addView(ctrl.switchRow("\u26A1 Global YOLO Mode (All Providers)",
            "Enable full auto-approval across Gemini ACP, Codex & Claude Code",
            allYolo, newOn -> {
                host.setYoloAllProviders(newOn);
                showProviderSettingsSheet(focusProvider);
            }));

        String normFocus = Models.normalizeProviderKey(focusProvider);
        String[] order;
        if ("codex".equals(normFocus)) order = new String[]{"codex", "claude", "gemini"};
        else if ("claude".equals(normFocus)) order = new String[]{"claude", "codex", "gemini"};
        else order = new String[]{"gemini", "codex", "claude"};

        for (String provKey : order) {
            body.addView(buildProviderSettingsCard(provKey, provKey.equals(normFocus), focusProvider));
        }
    }

    private View buildProviderSettingsCard(final String provKey, final boolean highlighted, final String focusProvider) {
        final Theme th = host.theme();
        final boolean isGemini = "gemini".equals(provKey);
        final boolean isCodex = "codex".equals(provKey);
        final String displayTitle = isGemini ? "Gemini (Antigravity)"
            : (isCodex ? "Codex App-Server" : "Claude Code SDK");
        final String iconName = isGemini ? "gemini" : (isCodex ? "codex" : "claude");
        final int iconColor = isGemini ? th.BLUE_TEXT : (isCodex ? th.GREEN : th.AMBER);
        final String pickerProvKey = "claude".equals(provKey) ? "claude-code" : provKey;

        Map<String, Models.ProviderSetting> cached = host.api().getCachedProviderSettings();
        Models.ProviderSetting remote = cached != null ? cached.get(provKey) : null;

        final String curModel = host.getProviderModelId(provKey);
        final String curEff = host.getProviderEffort(provKey);
        final String curAppr = Models.normalizeApprovalMode(host.getProviderApprovalMode(provKey));
        final String curEngine = isGemini
            ? ("acp".equalsIgnoreCase(host.getChatEngine()) ? "acp" : "desktop") : "";
        final boolean isYolo = "yolo".equals(curAppr);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 11), Theme.dp(ctx, 12), Theme.dp(ctx, 11));
        int borderCol = isYolo ? th.AMBER : (highlighted ? th.BLUE : th.BORDER);
        card.setBackground(Theme.rect(th.SURFACE, borderCol,
            Math.max(1, Theme.dp(ctx, isYolo || highlighted ? 1.2f : 1f)), Theme.dp(ctx, 12)));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cLp.bottomMargin = Theme.dp(ctx, 12);
        card.setLayoutParams(cLp);

        // Card header: Icon + Name + Status badge + Default Model button
        LinearLayout hdr = new LinearLayout(ctx);
        hdr.setOrientation(LinearLayout.HORIZONTAL);
        hdr.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(new AgIcons(iconName, iconColor).size(Theme.dp(ctx, 16)));
        hdr.addView(iv, new LinearLayout.LayoutParams(Theme.dp(ctx, 16), Theme.dp(ctx, 16)));

        LinearLayout titleCol = new LinearLayout(ctx);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tcLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tcLp.leftMargin = Theme.dp(ctx, 8);
        titleCol.addView(UiWidgets.text(ctx, displayTitle, 14f, th.INK, true));
        String statusStr;
        if (isGemini) {
            statusStr = (host.api().isLastAgyReady() ? "ACP Ready" : "ACP CLI")
                + (host.api().isLastLsConnected() ? " \u00b7 Desktop Live" : "");
        } else if (isCodex) {
            statusStr = host.api().isLastCodexEnabled() ? "App-Server Ready" : "Not configured";
        } else {
            statusStr = host.api().isLastClaudeEnabled()
                ? ("SDK Ready" + (remote != null && !remote.authMode.isEmpty() ? " \u00b7 " + remote.authMode : ""))
                : "Not configured";
        }
        titleCol.addView(UiWidgets.text(ctx, statusStr, 11f, th.FAINT, false));
        hdr.addView(titleCol, tcLp);

        TextView modelPill = UiWidgets.boldText(ctx, Models.formatModelHuman(curModel) + " \u203a", 11f, th.BLUE_TEXT);
        modelPill.setPadding(Theme.dp(ctx, 9), Theme.dp(ctx, 5), Theme.dp(ctx, 9), Theme.dp(ctx, 5));
        modelPill.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
        modelPill.setClickable(true);
        Spring.attachPressSpring(modelPill, 0.94f);
        modelPill.setOnClickListener(v -> {
            host.haptics().tick(v);
            host.setSelectedProvider("claude".equals(provKey) ? "claude" : provKey);
            ctrl.showModelPicker(false, pickerProvKey, false);
        });
        hdr.addView(modelPill);
        card.addView(hdr);

        if (isGemini) {
            card.addView(UiWidgets.text(ctx, "Execution Engine", 11.5f, th.MUTED, true));
            ((ViewGroup.MarginLayoutParams) card.getChildAt(card.getChildCount() - 1).getLayoutParams()).topMargin = Theme.dp(ctx, 9);
            String[][] engOpts = {{"desktop", "Desktop Sync"}, {"acp", "Interactive ACP"}};
            card.addView(buildSettingChipRow(engOpts, curEngine, false, picked -> {
                host.setChatEngine(picked);
                host.setProviderSettings("gemini", picked, curModel, curEff, curAppr);
                showProviderSettingsSheet(focusProvider);
            }));
        }

        // Default Thinking / Reasoning Effort
        TextView effLbl = UiWidgets.text(ctx, isGemini ? "Thinking Level (ACP)" : "Reasoning Effort", 11.5f, th.MUTED, true);
        LinearLayout.LayoutParams elLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elLp.topMargin = Theme.dp(ctx, 9);
        elLp.bottomMargin = Theme.dp(ctx, 4);
        card.addView(effLbl, elLp);
        String[][] effOpts = "claude".equals(provKey)
            ? new String[][]{{"low", "Low"}, {"medium", "Medium"}, {"high", "High"}, {"max", "Max"}}
            : new String[][]{{"low", "Low"}, {"medium", "Medium"}, {"high", "High"}, {"xhigh", "XHigh"}};
        String activeEff = (curEff == null || curEff.isEmpty()) ? "high" : curEff;
        card.addView(buildSettingChipRow(effOpts, activeEff, false, picked -> {
            host.setProviderSettings(provKey, curEngine, curModel, picked, curAppr);
            showProviderSettingsSheet(focusProvider);
        }));

        // Execution & YOLO Permission Mode
        TextView modeLbl = UiWidgets.text(ctx, "Permission & YOLO Mode", 11.5f, th.MUTED, true);
        LinearLayout.LayoutParams mlLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlLp.topMargin = Theme.dp(ctx, 9);
        mlLp.bottomMargin = Theme.dp(ctx, 4);
        card.addView(modeLbl, mlLp);
        String[][] apprOpts = {
            {"ask", "Ask"},
            {"auto", "Auto Edits"},
            {"plan", "Plan"},
            {"yolo", "\u26A1 YOLO"}
        };
        card.addView(buildSettingChipRow(apprOpts, curAppr, true, picked -> {
            host.setProviderApprovalMode(provKey, picked);
            showProviderSettingsSheet(focusProvider);
        }));

        String desc;
        if (isCodex) {
            desc = isYolo ? "Codex policy: approvalPolicy=never \u00b7 sandbox=danger-full-access"
                : ("plan".equals(curAppr) ? "Codex policy: on-request \u00b7 read-only sandbox"
                : ("auto".equals(curAppr) ? "Codex policy: never \u00b7 workspace-write sandbox"
                : "Codex policy: on-request \u00b7 workspace-write sandbox"));
        } else if (isGemini) {
            if ("acp".equals(curEngine)) {
                desc = isYolo ? "Interactive ACP auto-approves tool requests & shell commands (questions still ask)."
                    : "Interactive ACP mode: " + Models.approvalModeHumanLabel(curAppr);
            } else {
                desc = "Desktop Sync follows your PC Antigravity IDE approval policy; switch Engine above to Interactive ACP for YOLO.";
            }
        } else {
            desc = isYolo ? "Claude permissionMode=bypassPermissions (auto-approves tools & skips questions)"
                : "Claude permissionMode=" + ("auto".equals(curAppr) ? "acceptEdits" : ("plan".equals(curAppr) ? "plan" : "default"));
        }
        TextView descTv = UiWidgets.text(ctx, desc, 11f, isYolo ? th.AMBER : th.FAINT, false);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dLp.topMargin = Theme.dp(ctx, 6);
        card.addView(descTv, dLp);

        return card;
    }

    private View buildSettingChipRow(final String[][] opts, final String activeKey,
                                     final boolean highlightYolo, final SheetsController.TextSubmitCallback onPick) {
        final Theme th = host.theme();
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        for (final String[] opt : opts) {
            final boolean sel = opt[0].equalsIgnoreCase(activeKey);
            final boolean isYolo = highlightYolo && "yolo".equals(opt[0]);
            int fg = sel ? (isYolo ? Color.WHITE : th.ON_BLUE) : (isYolo ? th.AMBER : th.MUTED);
            int bg = sel ? (isYolo ? th.AMBER : th.BLUE) : th.BG;
            int border = isYolo && !sel ? th.AMBER : th.BORDER;
            TextView ch = UiWidgets.text(ctx, opt[1], 11.5f, fg, sel || isYolo);
            ch.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 5.5f), Theme.dp(ctx, 10), Theme.dp(ctx, 5.5f));
            ch.setBackground(Theme.rect(bg, border, sel ? 0 : Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 8)));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            clp.rightMargin = Theme.dp(ctx, 6);
            ch.setLayoutParams(clp);
            Spring.attachPressSpring(ch, 0.94f);
            ch.setOnClickListener(v -> {
                host.haptics().tick(v);
                onPick.onSubmit(opt[0]);
            });
            row.addView(ch);
        }
        hsv.addView(row);
        return hsv;
    }
}
