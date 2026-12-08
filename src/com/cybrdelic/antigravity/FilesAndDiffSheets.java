package com.cybrdelic.antigravity;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Files browser, file/code preview, review changes, and Git action sheets. */
final class FilesAndDiffSheets {
    private final SheetsController ctrl;
    private final Context ctx;
    private final SheetsController.Host host;

    FilesAndDiffSheets(SheetsController ctrl) {
        this.ctrl = ctrl;
        this.ctx = ctrl.ctx;
        this.host = ctrl.host;
    }

    void showFilesBrowserSheet(final String rawConvId) {
        final String convId = (rawConvId != null && !rawConvId.isEmpty()) ? rawConvId : "_workspace";
        final Theme th = host.theme();
        final String[] curScope = {"all"};
        final String[] curDir = {""};
        final String[] activeWsRoot = {host.getSelectedWorkspace() != null ? host.getSelectedWorkspace() : ""};
        final Runnable[] reloadRef = new Runnable[1];

        LinearLayout hdrTrail = new LinearLayout(ctx);
        hdrTrail.setOrientation(LinearLayout.HORIZONTAL);
        hdrTrail.setGravity(Gravity.CENTER_VERTICAL);
        TextView uploadBtn = UiWidgets.text(ctx, "+ Upload", 12f, th.BLUE_TEXT, true);
        uploadBtn.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 5), Theme.dp(ctx, 10), Theme.dp(ctx, 5));
        uploadBtn.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
        Spring.attachPressSpring(uploadBtn, 0.94f);
        uploadBtn.setOnClickListener(v -> {
            host.haptics().tick(v);
            host.onUploadFilesRequested(convId, activeWsRoot[0], () -> {
                if (ctrl.isModalAlive() && reloadRef[0] != null) reloadRef[0].run();
            });
        });
        hdrTrail.addView(uploadBtn);

        LinearLayout sheet = ctrl.openBottomSheet("Files & Uploads", hdrTrail);

        // Clean borderless segmented scope filter: All | Uploads | Workspace
        LinearLayout seg = new LinearLayout(ctx);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        seg.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.bottomMargin = Theme.dp(ctx, 8);
        final String[] scopeIds = {"all", "uploads", "workspace"};
        final String[] scopeLabels = {"All", "Uploads", "Workspace"};
        final TextView[] scopeTabs = new TextView[3];
        for (int sIdx = 0; sIdx < 3; sIdx++) {
            final int i = sIdx;
            TextView tv = UiWidgets.text(ctx, scopeLabels[i], 12f, i == 0 ? th.INK : th.FAINT, i == 0);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
            if (i == 0) tv.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            tv.setOnClickListener(v -> {
                host.haptics().tick(v);
                curScope[0] = scopeIds[i];
                if ("uploads".equals(curScope[0])) curDir[0] = "";
                for (int j = 0; j < 3; j++) {
                    boolean active = (j == i);
                    scopeTabs[j].setBackground(active ? Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)) : null);
                    scopeTabs[j].setTextColor(active ? th.INK : th.FAINT);
                }
                if (reloadRef[0] != null) reloadRef[0].run();
            });
            scopeTabs[i] = tv;
            seg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        sheet.addView(seg, segLp);

        final EditText filterEt = ctrl.settingsInput("", "Filter files by name or path\u2026");
        sheet.addView(filterEt);

        final LinearLayout crumbRow = new LinearLayout(ctx);
        crumbRow.setOrientation(LinearLayout.HORIZONTAL);
        crumbRow.setGravity(Gravity.CENTER_VERTICAL);
        crumbRow.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 2));
        crumbRow.setVisibility(View.GONE);
        sheet.addView(crumbRow);

        final TextView wsTv = UiWidgets.text(ctx, "Loading workspaces\u2026", 11.5f, th.FAINT, false);
        wsTv.setPadding(0, Theme.dp(ctx, 5), 0, Theme.dp(ctx, 6));
        sheet.addView(wsTv);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Theme.dp(ctx, 410)));
        sheet.addView(sv);

        final LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);

        reloadRef[0] = () -> {
            final String q = filterEt.getText().toString().trim();
            final String reqDir = q.isEmpty() ? curDir[0] : "";
            final String reqScope = curScope[0];
            host.loadFilesListing(convId, q, activeWsRoot[0], reqDir, reqScope, (listing, error) -> {
                if (!ctrl.isModalAlive()) return;
                float dens = ctx.getResources().getDisplayMetrics().density;
                FlipAnimator.Snapshot snap = FlipAnimator.capture(list);
                list.removeAllViews();
                crumbRow.removeAllViews();

                if (error != null || listing == null) {
                    wsTv.setText("Error loading files");
                    list.addView(UiWidgets.text(ctx, error != null ? error : "Unknown error", 12.5f, th.RED, false));
                    TextView retryTv = UiWidgets.text(ctx, "Tap to retry", 13f, th.BLUE_TEXT, true);
                    retryTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
                    retryTv.setOnClickListener(rv -> {
                        host.haptics().tick(rv);
                        if (reloadRef[0] != null) reloadRef[0].run();
                    });
                    list.addView(retryTv);
                    FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
                    return;
                }

                if (activeWsRoot[0].isEmpty() && !listing.workspaces.isEmpty()) {
                    activeWsRoot[0] = listing.workspaces.get(0);
                }
                if (q.isEmpty() && !curDir[0].isEmpty()) {
                    crumbRow.setVisibility(View.VISIBLE);
                    TextView rootCrumb = UiWidgets.text(ctx, "Root", 11.5f, th.BLUE_TEXT, true);
                    rootCrumb.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 2), Theme.dp(ctx, 4), Theme.dp(ctx, 2));
                    rootCrumb.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        curDir[0] = "";
                        reloadRef[0].run();
                    });
                    crumbRow.addView(rootCrumb);
                    String[] parts = curDir[0].split("/");
                    StringBuilder acc = new StringBuilder();
                    for (int pIdx = 0; pIdx < parts.length; pIdx++) {
                        if (parts[pIdx].isEmpty()) continue;
                        if (acc.length() > 0) acc.append('/');
                        acc.append(parts[pIdx]);
                        final String targetRel = acc.toString();
                        crumbRow.addView(UiWidgets.text(ctx, " / ", 11.5f, th.FAINT, false));
                        boolean isLast = (pIdx == parts.length - 1);
                        TextView segTv = UiWidgets.text(ctx, parts[pIdx], 11.5f, isLast ? th.INK : th.BLUE_TEXT, isLast);
                        segTv.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 2), Theme.dp(ctx, 3), Theme.dp(ctx, 2));
                        if (!isLast) {
                            segTv.setOnClickListener(v -> {
                                host.haptics().tick(v);
                                curDir[0] = targetRel;
                                reloadRef[0].run();
                            });
                        }
                        crumbRow.addView(segTv);
                    }
                } else {
                    crumbRow.setVisibility(View.GONE);
                }

                List<String> wsNames = new ArrayList<>();
                for (String w : listing.workspaces) {
                    int sep = Math.max(w.lastIndexOf('/'), w.lastIndexOf('\\'));
                    wsNames.add(sep >= 0 && sep + 1 < w.length() ? w.substring(sep + 1) : w);
                }
                String wsDesc = wsNames.isEmpty() ? "" : (" \u00b7 " + TextUtils.join(", ", wsNames));
                wsTv.setText(listing.files.size() + " files"
                    + (listing.directories.isEmpty() ? "" : (" \u00b7 " + listing.directories.size() + " folders"))
                    + wsDesc);

                if (listing.directories.isEmpty() && listing.files.isEmpty()) {
                    list.addView(UiWidgets.text(ctx, "uploads".equals(reqScope)
                        ? "No uploaded files yet — tap + Upload above."
                        : "No matching files found.", 13f, th.FAINT, false));
                    FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
                    return;
                }

                for (final Models.FileEntry dirEntry : listing.directories) {
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 8), Theme.dp(ctx, 4), Theme.dp(ctx, 8));
                    row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
                    row.setClickable(true);
                    Spring.attachPressSpring(row, 0.985f);
                    FlipAnimator.tag(row, "dir:" + dirEntry.relPath);

                    ImageView fIc = new ImageView(ctx);
                    fIc.setImageDrawable(new AgIcons("folder", th.BLUE_TEXT).size(Theme.dp(ctx, 18)));
                    row.addView(fIc, new LinearLayout.LayoutParams(Theme.dp(ctx, 24), Theme.dp(ctx, 24)));

                    LinearLayout col = new LinearLayout(ctx);
                    col.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    cLp.leftMargin = Theme.dp(ctx, 10);
                    col.setLayoutParams(cLp);
                    TextView dTv = UiWidgets.text(ctx, dirEntry.name + "/", 13.5f, th.INK, true);
                    dTv.setSingleLine(true);
                    col.addView(dTv);
                    TextView rTv = UiWidgets.text(ctx, dirEntry.root + " folder", 11f, th.FAINT, false);
                    col.addView(rTv);
                    row.addView(col);

                    row.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        curDir[0] = dirEntry.relPath;
                        reloadRef[0].run();
                    });
                    list.addView(row);
                }

                for (final Models.FileEntry fe : listing.files) {
                    LinearLayout row = new LinearLayout(ctx);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(Theme.dp(ctx, 4), Theme.dp(ctx, 8), Theme.dp(ctx, 4), Theme.dp(ctx, 8));
                    row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
                    row.setClickable(true);
                    Spring.attachPressSpring(row, 0.985f);
                    FlipAnimator.tag(row, "file:" + fe.path);

                    if (!fe.thumbUrlPath.isEmpty()) {
                        final ImageView thumbIv = new ImageView(ctx);
                        thumbIv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        thumbIv.setClipToOutline(true);
                        thumbIv.setBackground(Theme.rect(th.SURFACE_ALT, Color.TRANSPARENT, 0, Theme.dp(ctx, 7)));
                        thumbIv.setImageDrawable(new AgIcons("image".equals(fe.kind) ? "image" : "file", th.FAINT).size(Theme.dp(ctx, 16)));
                        row.addView(thumbIv, new LinearLayout.LayoutParams(Theme.dp(ctx, 34), Theme.dp(ctx, 34)));
                        final String tUrl = fe.thumbUrlPath;
                        SheetsController.SHEET_THUMB_EXEC.execute(() -> {
                            try {
                                Bitmap bmp = host.api().fetchBitmap(tUrl, 128);
                                if (bmp != null) {
                                    SheetsController.MAIN_HANDLER.post(() -> {
                                        if (ctrl.isModalAlive() && thumbIv.isAttachedToWindow()) {
                                            thumbIv.setImageBitmap(bmp);
                                        }
                                    });
                                }
                            } catch (Exception ignored) {}
                        });
                    } else {
                        row.addView(UiWidgets.fileExtensionBadge(ctx, fe.name, th));
                    }

                    LinearLayout col = new LinearLayout(ctx);
                    col.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    cLp.leftMargin = Theme.dp(ctx, 10);
                    col.setLayoutParams(cLp);
                    TextView nTv = UiWidgets.text(ctx, fe.name, 13.5f, th.INK, true);
                    nTv.setSingleLine(true);
                    nTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
                    col.addView(nTv);
                    String prefixTag = fe.isUpload ? "Upload" : (fe.isArtifact ? "Artifact" : fe.root);
                    String detail = fe.isUpload ? (prefixTag + " \u00b7 " + Models.formatBytesCompact(fe.sizeBytes))
                        : (prefixTag + " \u00b7 " + fe.relPath + " \u00b7 " + Models.formatBytesCompact(fe.sizeBytes));
                    TextView pTv = UiWidgets.text(ctx, detail, 11f, fe.isUpload ? th.BLUE_TEXT : th.FAINT, false);
                    pTv.setSingleLine(true);
                    pTv.setEllipsize(TextUtils.TruncateAt.START);
                    col.addView(pTv);
                    row.addView(col);

                    row.addView(UiWidgets.framelessIconBtn(ctx, th, "attach", th.MUTED, 15, 30, av -> {
                        host.haptics().confirm(av);
                        ctrl.closeModal();
                        host.onAttachFileEntry(convId, fe);
                    }));

                    row.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        showFilePreviewSheet(convId, fe.path, fe.relPath);
                    });
                    row.setOnLongClickListener(v -> {
                        host.haptics().tick(v);
                        showFileItemActionsSheet(convId, fe, reloadRef[0]);
                        return true;
                    });
                    list.addView(row);
                }
                FlipAnimator.play(list, snap, FlipAnimator.listConfig(8f, dens));
            });
        };

        filterEt.addTextChangedListener(new TextWatcher() {
            private final Runnable deb = () -> { if (reloadRef[0] != null) reloadRef[0].run(); };
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                SheetsController.MAIN_HANDLER.removeCallbacks(deb);
                SheetsController.MAIN_HANDLER.postDelayed(deb, 220);
            }
        });
        reloadRef[0].run();
    }

    private void showFileItemActionsSheet(final String convId, final Models.FileEntry fe, final Runnable onReload) {
        final Theme th = host.theme();
        LinearLayout sheet = ctrl.openBottomSheet(fe.name, null);
        TextView pathTv = UiWidgets.text(ctx, fe.path, 11f, th.FAINT, false);
        pathTv.setPadding(0, 0, 0, Theme.dp(ctx, 10));
        sheet.addView(pathTv);

        sheet.addView(actionItemRow("Preview File", "Open reader / media viewer", th.INK, v -> {
            ctrl.closeModal();
            showFilePreviewSheet(convId, fe.path, fe.relPath);
        }));
        sheet.addView(actionItemRow("Attach to Composer", "Include as file attachment in your next prompt", th.BLUE_TEXT, v -> {
            ctrl.closeModal();
            host.onAttachFileEntry(convId, fe);
        }));
        sheet.addView(actionItemRow("Quote @path", "Insert inline file reference", th.INK, v -> {
            ctrl.closeModal();
            host.onQuoteIntoComposer("File: " + fe.name, fe.path);
        }));
        sheet.addView(actionItemRow("Copy Full Path", fe.path, th.INK, v -> {
            UiWidgets.copyText(ctx, fe.path);
            ctrl.closeModal();
        }));
        if (fe.canDelete) {
            sheet.addView(actionItemRow("Delete Upload", "Remove from bridge uploads folder", th.RED, v -> {
                host.onDeleteUploadedFile(convId, fe.path, () -> {
                    showFilesBrowserSheet(convId);
                });
            }));
        }
    }

    private View actionItemRow(String title, String sub, int color, View.OnClickListener onClick) {
        Theme th = host.theme();
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(Theme.dp(ctx, 6), Theme.dp(ctx, 11), Theme.dp(ctx, 6), Theme.dp(ctx, 11));
        row.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 8)));
        row.setClickable(true);
        Spring.attachPressSpring(row, 0.985f);
        row.addView(UiWidgets.text(ctx, title, 14f, color, true));
        if (sub != null && !sub.isEmpty()) {
            TextView sTv = UiWidgets.text(ctx, sub, 11.5f, th.FAINT, false);
            sTv.setSingleLine(true);
            sTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            row.addView(sTv);
        }
        row.setOnClickListener(v -> {
            host.haptics().tick(v);
            onClick.onClick(v);
        });
        return row;
    }

    void showFilePreviewSheet(final String convId, final String path, final String title) {
        final Theme th = host.theme();
        String displayTitle = (title != null && !title.isEmpty()) ? title : path;
        LinearLayout sheet = ctrl.openBottomSheet(displayTitle, null);
        final TextView loadingTv = UiWidgets.text(ctx, "Loading file\u2026", 13f, th.FAINT, false);
        sheet.addView(loadingTv);

        host.loadFilePreview(convId, path, (fp, error) -> {
            if (!ctrl.isModalAlive()) return;
            if (error != null || fp == null) {
                loadingTv.setText("Failed to open file: " + (error != null ? error : "unknown"));
                loadingTv.setTextColor(th.RED);
                TextView retryTv = UiWidgets.text(ctx, "Tap to retry", 13f, th.BLUE_TEXT, true);
                retryTv.setPadding(0, Theme.dp(ctx, 10), 0, Theme.dp(ctx, 10));
                retryTv.setOnClickListener(rv -> {
                    host.haptics().tick(rv);
                    showFilePreviewSheet(convId, path, title);
                });
                sheet.addView(retryTv);
                return;
            }
            if (fp.isImage || fp.isVideo || fp.isAudio) {
                Models.MediaItem mi = new Models.MediaItem();
                mi.name = fp.name;
                mi.path = fp.path;
                mi.mimeType = fp.mimeType;
                mi.mediaKind = fp.isVideo ? "video" : (fp.isAudio ? "audio" : "image");
                mi.sizeBytes = fp.sizeBytes;
                mi.urlPath = fp.urlPath;
                mi.thumbUrlPath = fp.thumbUrlPath;
                ctrl.closeModal();
                host.onOpenImageGallery(convId, Collections.singletonList(mi), 0);
                return;
            }
            if (fp.isPdf) {
                ctrl.closeModal();
                host.onOpenPdf(convId, fp.name, fp.urlPath, fp.name);
                return;
            }

            LinearLayout trail = new LinearLayout(ctx);
            trail.setOrientation(LinearLayout.HORIZONTAL);
            trail.setGravity(Gravity.CENTER_VERTICAL);
            trail.addView(UiWidgets.framelessIconBtn(ctx, th, "attach", th.BLUE_TEXT, 16, 30, av -> {
                host.haptics().confirm(av);
                Models.FileEntry entry = new Models.FileEntry();
                entry.name = fp.name;
                entry.relPath = displayTitle;
                entry.path = fp.path;
                entry.mimeType = fp.mimeType;
                entry.sizeBytes = fp.sizeBytes;
                entry.urlPath = fp.urlPath;
                ctrl.closeModal();
                host.onAttachFileEntry(convId, entry);
            }));
            final String lowerName = fp.name.toLowerCase(Locale.US);
            final boolean isMd = lowerName.endsWith(".md") || lowerName.endsWith(".txt");
            final boolean isHtml = lowerName.endsWith(".html") || lowerName.endsWith(".htm");
            final boolean[] wrapOn = {false};
            final boolean[] htmlPreviewOn = {false};
            final TextView[] codeTvRef = new TextView[1];
            final ScrollView sv = new ScrollView(ctx);
            final LinearLayout body = new LinearLayout(ctx);
            final Runnable[] renderCodeRef = new Runnable[1];

            final TextView wrapBtn = !isMd ? UiWidgets.text(ctx, "Wrap", 11.5f, th.MUTED, true) : null;
            if (wrapBtn != null) {
                wrapBtn.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 4), Theme.dp(ctx, 8), Theme.dp(ctx, 4));
                wrapBtn.setBackground(Theme.hoverBg(Color.TRANSPARENT, th.SURFACE_HOVER, Theme.dp(ctx, 7)));
                trail.addView(wrapBtn);
            }
            if (!isMd) {
                trail.addView(UiWidgets.framelessIconBtn(ctx, th, "search", th.MUTED, 15, 30, v -> {
                    host.haptics().tick(v);
                    ctrl.showTextInputSheet("Jump to Line", "Line number (1\u2026)", "", "Go", true, val -> {
                        try {
                            int lineNum = Math.max(1, Integer.parseInt(val.trim()));
                            TextView tv = codeTvRef[0];
                            if (tv != null && tv.getLayout() != null) {
                                int lineIdx = Math.min(tv.getLineCount() - 1, lineNum - 1);
                                int y = tv.getLayout().getLineTop(Math.max(0, lineIdx));
                                sv.smoothScrollTo(0, y);
                            }
                        } catch (Exception ignored) {}
                    });
                }));
            }
            trail.addView(UiWidgets.framelessIconBtn(ctx, th, "quote", th.MUTED, 16, 30, v -> {
                host.haptics().tick(v);
                String sn = fp.content.length() > 360 ? fp.content.substring(0, 360) + "\u2026" : fp.content;
                ctrl.closeModal();
                host.onQuoteIntoComposer("File: " + fp.name, sn);
            }));
            trail.addView(UiWidgets.framelessIconBtn(ctx, th, "copy", th.MUTED, 16, 30, v -> {
                host.haptics().tick(v);
                UiWidgets.copyText(ctx, fp.content);
            }));

            LinearLayout newSheet = ctrl.openBottomSheet(fp.name.isEmpty() ? displayTitle : fp.name, trail, false);
            TextView meta = UiWidgets.text(ctx,
                fp.path + " \u00b7 " + Models.formatBytesCompact(fp.sizeBytes) + (fp.truncated ? " (truncated)" : ""),
                11f, th.FAINT, false);
            meta.setSingleLine(true);
            meta.setEllipsize(TextUtils.TruncateAt.START);
            meta.setPadding(0, 0, 0, Theme.dp(ctx, 8));
            newSheet.addView(meta);

            if (fp.isBinary) {
                TextView bin = UiWidgets.text(ctx, "Binary file (" + fp.mimeType + ") cannot be displayed as text.",
                    13f, th.MUTED, false);
                newSheet.addView(bin);
                return;
            }

            if (isHtml) {
                LinearLayout seg = new LinearLayout(ctx);
                seg.setOrientation(LinearLayout.HORIZONTAL);
                seg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
                seg.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
                LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                segLp.bottomMargin = Theme.dp(ctx, 8);
                final TextView tabCode = UiWidgets.text(ctx, "Source", 12f, th.INK, true);
                final TextView tabHtml = UiWidgets.text(ctx, "Preview", 12f, th.FAINT, false);
                tabCode.setGravity(Gravity.CENTER);
                tabHtml.setGravity(Gravity.CENTER);
                tabCode.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
                tabHtml.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
                tabCode.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                seg.addView(tabCode, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                seg.addView(tabHtml, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                newSheet.addView(seg, segLp);

                tabCode.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    htmlPreviewOn[0] = false;
                    tabCode.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                    tabCode.setTextColor(th.INK);
                    tabHtml.setBackground(null);
                    tabHtml.setTextColor(th.FAINT);
                    if (renderCodeRef[0] != null) renderCodeRef[0].run();
                });
                tabHtml.setOnClickListener(v -> {
                    host.haptics().tick(v);
                    htmlPreviewOn[0] = true;
                    tabHtml.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                    tabHtml.setTextColor(th.INK);
                    tabCode.setBackground(null);
                    tabCode.setTextColor(th.FAINT);
                    if (renderCodeRef[0] != null) renderCodeRef[0].run();
                });
            }

            sv.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ctrl.capSheetBodyPx(430)));
            body.setOrientation(LinearLayout.VERTICAL);
            sv.addView(body);

            if (!isMd) {
                renderCodeRef[0] = () -> {
                    body.removeAllViews();
                    if (htmlPreviewOn[0]) {
                        WebView wv = new WebView(ctx);
                        WebSettings ws = wv.getSettings();
                        ws.setJavaScriptEnabled(false);
                        ws.setAllowFileAccess(false);
                        ws.setAllowContentAccess(false);
                        ws.setBuiltInZoomControls(true);
                        ws.setDisplayZoomControls(false);
                        wv.setLayoutParams(new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ctrl.capSheetBodyPx(400)));
                        wv.loadDataWithBaseURL("about:blank", fp.content != null ? fp.content : "", "text/html", "utf-8", null);
                        body.addView(wv);
                    } else {
                        codeTvRef[0] = addNumberedCodeView(body, fp.content, wrapOn[0]);
                    }
                };
                renderCodeRef[0].run();

                if (wrapBtn != null) {
                    wrapBtn.setOnClickListener(v -> {
                        host.haptics().tick(v);
                        wrapOn[0] = !wrapOn[0];
                        wrapBtn.setTextColor(wrapOn[0] ? th.BLUE_TEXT : th.MUTED);
                        wrapBtn.setBackground(Theme.hoverBg(wrapOn[0] ? th.BLUE_SUBTLE : Color.TRANSPARENT,
                            th.SURFACE_HOVER, Theme.dp(ctx, 7)));
                        if (renderCodeRef[0] != null) renderCodeRef[0].run();
                    });
                }
            } else {
                float dens = ctx.getResources().getDisplayMetrics().density;
                MarkdownRenderer.renderInto(ctx, body, convId, host.api(), fp.content, th, dens, host.haptics(),
                    ctrl.makeRichCallbacks(convId));
            }
            newSheet.addView(sv);
        });
    }

    private TextView addNumberedCodeView(LinearLayout target, String code) {
        return addNumberedCodeView(target, code, false);
    }

    private TextView addNumberedCodeView(LinearLayout target, String code, boolean wrapLines) {
        Theme th = host.theme();
        String[] lines = (code != null ? code : "").replace("\r\n", "\n").split("\n", -1);
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        int maxLines = Math.min(lines.length, 1500);
        int lineNumColor = th.FAINT;
        int kwColor = th.PURPLE;
        int strColor = th.GREEN;
        int cmtColor = th.FAINT;
        int numColor = th.AMBER;
        Pattern tokPat = Pattern.compile(
            "(//.*$|#.*$|\"(?:\\\\.|[^\"\\\\])*\"|'(?:\\\\.|[^'\\\\])*'|\\b(?:import|export|from|const|let|var|function|async|await|return|if|else|for|while|switch|case|break|class|final|private|public|static|void|int|long|boolean|float|double|def|try|catch|throw|new|null|true|false)\\b|\\b\\d+(?:\\.\\d+)?\\b)");

        for (int i = 0; i < maxLines; i++) {
            int lnStart = ssb.length();
            String prefix = String.format(Locale.US, "%4d  ", i + 1);
            ssb.append(prefix);
            ssb.setSpan(new ForegroundColorSpan(lineNumColor), lnStart, lnStart + prefix.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);

            int codeStart = ssb.length();
            String ln = lines[i];
            ssb.append(ln);
            Matcher m = tokPat.matcher(ln);
            while (m.find()) {
                String tok = m.group();
                int col;
                if (tok.startsWith("//") || tok.startsWith("#")) col = cmtColor;
                else if (tok.startsWith("\"") || tok.startsWith("'")) col = strColor;
                else if (Character.isDigit(tok.charAt(0))) col = numColor;
                else col = kwColor;
                ssb.setSpan(new ForegroundColorSpan(col), codeStart + m.start(), codeStart + m.end(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (i + 1 < maxLines) ssb.append('\n');
        }
        if (lines.length > maxLines) {
            ssb.append("\n\u2026 (" + (lines.length - maxLines) + " more lines)");
        }
        TextView tv = new TextView(ctx);
        tv.setText(ssb);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTextColor(th.INK);
        tv.setTextIsSelectable(true);

        if (wrapLines) {
            tv.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
            tv.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10));
            target.addView(tv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(ctx);
            hsv.setBackground(Theme.rect(th.SURFACE, Color.TRANSPARENT, 0, Theme.dp(ctx, 10)));
            hsv.setPadding(Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10), Theme.dp(ctx, 10));
            hsv.addView(tv);
            target.addView(hsv);
        }
        return tv;
    }

    void showReviewChangesSheet(final String convId, final List<Models.FileChangeItem> agentChanges) {
        final Theme th = host.theme();
        LinearLayout sheet = ctrl.openBottomSheet("Review Changes", null);

        // Two-tab segmented toggle: Agent Edits vs Git Uncommitted
        LinearLayout seg = new LinearLayout(ctx);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setPadding(Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3), Theme.dp(ctx, 3));
        seg.setBackground(Theme.rect(th.SURFACE, th.BORDER, Math.max(1, Theme.dp(ctx, 1f)), Theme.dp(ctx, 10)));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.bottomMargin = Theme.dp(ctx, 10);
        sheet.addView(seg, segLp);

        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ctrl.capSheetBodyPx(460)));
        sheet.addView(sv);

        final LinearLayout body = new LinearLayout(ctx);
        body.setOrientation(LinearLayout.VERTICAL);
        sv.addView(body);

        final TextView tabAgent = UiWidgets.text(ctx, "Agent Edits (" + agentChanges.size() + ")", 12.5f, th.INK, true);
        final TextView tabGit = UiWidgets.text(ctx, "Git Uncommitted", 12.5f, th.MUTED, false);
        tabAgent.setGravity(Gravity.CENTER);
        tabGit.setGravity(Gravity.CENTER);
        tabAgent.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
        tabGit.setPadding(0, Theme.dp(ctx, 7), 0, Theme.dp(ctx, 7));
        seg.addView(tabAgent, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        seg.addView(tabGit, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final Runnable renderAgent = () -> {
            tabAgent.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            tabAgent.setTextColor(th.INK);
            tabGit.setBackground(null);
            tabGit.setTextColor(th.FAINT);
            Spring.pop(tabAgent, 0.96f);
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot snap = FlipAnimator.capture(body);
            body.removeAllViews();
            if (agentChanges.isEmpty()) {
                body.addView(UiWidgets.text(ctx, "No agent file edits recorded in this conversation yet. Switch to Git Uncommitted to inspect working tree changes.",
                    13f, th.FAINT, false));
                FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
                return;
            }
            for (final Models.FileChangeItem fc : agentChanges) {
                addDiffItemBlock(body, convId, fc.name, fc.path, fc.added, fc.removed, fc.diff);
            }
            FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
        };

        final Runnable[] renderGitRef = new Runnable[1];
        renderGitRef[0] = () -> {
            tabGit.setBackground(Theme.rect(th.SURFACE_HOVER, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
            tabGit.setTextColor(th.INK);
            tabAgent.setBackground(null);
            tabAgent.setTextColor(th.FAINT);
            Spring.pop(tabGit, 0.96f);
            float dens = ctx.getResources().getDisplayMetrics().density;
            FlipAnimator.Snapshot loadSnap = FlipAnimator.capture(body);
            body.removeAllViews();
            body.addView(UiWidgets.text(ctx, "Inspecting git repository\u2026", 12.5f, th.FAINT, false));
            FlipAnimator.play(body, loadSnap, FlipAnimator.listConfig(8f, dens));

            final AtomicReference<List<Models.GitRepoChanges>> lastRepos = new AtomicReference<>();
            final SheetsController.GitDiffCallback[] applyRepos = new SheetsController.GitDiffCallback[1];
            applyRepos[0] = (repos, error) -> {
                if (!ctrl.isModalAlive()) return;
                if (error != null && lastRepos.get() != null) {
                    Toast.makeText(ctx, error, Toast.LENGTH_LONG).show();
                    repos = lastRepos.get();
                } else if (repos != null) {
                    lastRepos.set(repos);
                }
                FlipAnimator.Snapshot snap = FlipAnimator.capture(body);
                body.removeAllViews();
                if (repos == null) {
                    body.addView(UiWidgets.text(ctx, "Git error: " + (error != null ? error : "unknown"),
                        12.5f, th.RED, false));
                    FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
                    return;
                }
                if (repos.isEmpty()) {
                    body.addView(UiWidgets.text(ctx, "No git repositories linked to this conversation.", 13f, th.FAINT, false));
                    FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
                    return;
                }
                for (final Models.GitRepoChanges rc : repos) {
                    LinearLayout repoHdr = new LinearLayout(ctx);
                    repoHdr.setOrientation(LinearLayout.HORIZONTAL);
                    repoHdr.setGravity(Gravity.CENTER_VERTICAL);
                    repoHdr.setPadding(0, Theme.dp(ctx, 8), 0, Theme.dp(ctx, 6));
                    String hdr = rc.workspaceName + (rc.branch.isEmpty() ? "" : (" \u00b7 " + rc.branch));
                    if (rc.ahead > 0 || rc.behind > 0) {
                        hdr += " (" + (rc.ahead > 0 ? "\u2191" + rc.ahead : "")
                            + (rc.ahead > 0 && rc.behind > 0 ? " " : "")
                            + (rc.behind > 0 ? "\u2193" + rc.behind : "") + ")";
                    }
                    TextView rhTv = UiWidgets.boldText(ctx, hdr, 12.5f, th.INK);
                    repoHdr.addView(rhTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    if (!rc.files.isEmpty()) {
                        boolean anyUnstaged = rc.unstagedCount > 0 || rc.stagedCount < rc.files.size();
                        TextView stageAllBtn = UiWidgets.boldText(ctx, anyUnstaged ? "Stage All" : "Unstage All", 11.5f, th.BLUE_TEXT);
                        stageAllBtn.setPadding(Theme.dp(ctx, 9), Theme.dp(ctx, 4), Theme.dp(ctx, 9), Theme.dp(ctx, 4));
                        stageAllBtn.setBackground(Theme.rect(th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 7)));
                        Spring.attachPressSpring(stageAllBtn, 0.94f);
                        stageAllBtn.setOnClickListener(v -> {
                            host.haptics().tick(v);
                            stageAllBtn.setEnabled(false);
                            host.runGitAction(convId, rc.workspace, anyUnstaged ? "stage_all" : "unstage_all", "", "", false, applyRepos[0]);
                        });
                        repoHdr.addView(stageAllBtn);
                    }
                    repoHdr.addView(UiWidgets.framelessIconBtn(ctx, th, "more", th.MUTED, 15, 28, v -> {
                        host.haptics().tick(v);
                        showGitRepoActionsSheet(convId, rc, applyRepos[0]);
                    }));
                    body.addView(repoHdr);

                    if (!rc.files.isEmpty()) {
                        LinearLayout commitCard = ctrl.makeCardBox();
                        LinearLayout.LayoutParams ccLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        ccLp.bottomMargin = Theme.dp(ctx, 8);
                        body.addView(commitCard, ccLp);

                        final EditText commitEt = ctrl.settingsInput("", "Commit message (" + rc.stagedCount + " staged / " + rc.files.size() + " changed)");
                        commitCard.addView(commitEt);

                        LinearLayout cBtnRow = new LinearLayout(ctx);
                        cBtnRow.setOrientation(LinearLayout.HORIZONTAL);
                        cBtnRow.setGravity(Gravity.RIGHT);
                        LinearLayout.LayoutParams cbrLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                        cbrLp.topMargin = Theme.dp(ctx, 8);
                        commitCard.addView(cBtnRow, cbrLp);

                        TextView commitBtn = UiWidgets.boldText(ctx, rc.stagedCount > 0 ? "Commit Staged" : "Stage All & Commit", 12f, th.ON_BLUE);
                        commitBtn.setPadding(Theme.dp(ctx, 12), Theme.dp(ctx, 7), Theme.dp(ctx, 12), Theme.dp(ctx, 7));
                        commitBtn.setBackground(Theme.rect(th.BLUE, Color.TRANSPARENT, 0, Theme.dp(ctx, 8)));
                        Spring.attachPressSpring(commitBtn, 0.95f);
                        commitBtn.setOnClickListener(v -> {
                            String msg = commitEt.getText().toString().trim();
                            if (msg.isEmpty()) {
                                Toast.makeText(ctx, "Enter a commit message", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            host.haptics().confirm(v);
                            host.hideKeyboard(commitEt);
                            commitBtn.setEnabled(false);
                            commitBtn.setText("Committing\u2026");
                            host.runGitAction(convId, rc.workspace, "commit", "", msg, rc.stagedCount == 0, applyRepos[0]);
                        });
                        cBtnRow.addView(commitBtn);

                        for (final Models.GitFileChange gf : rc.files) {
                            addGitDiffItemBlock(body, convId, rc.workspace, gf, applyRepos[0]);
                        }
                    } else {
                        body.addView(UiWidgets.text(ctx, "Working tree clean.", 12.5f, th.FAINT, false));
                    }

                    if (!rc.recentCommits.isEmpty()) {
                        body.addView(ctrl.sectionHeader("Recent Commits"));
                        LinearLayout logCard = ctrl.makeCardBox();
                        body.addView(logCard);
                        for (int ci = 0; ci < rc.recentCommits.size(); ci++) {
                            if (ci > 0) logCard.addView(UiWidgets.hairline(ctx, th, 0));
                            Models.GitCommitItem cm = rc.recentCommits.get(ci);
                            LinearLayout crow = new LinearLayout(ctx);
                            crow.setOrientation(LinearLayout.VERTICAL);
                            crow.setPadding(0, Theme.dp(ctx, 6), 0, Theme.dp(ctx, 6));
                            crow.addView(UiWidgets.text(ctx, cm.message, 12.5f, th.INK, true));
                            crow.addView(UiWidgets.text(ctx, cm.hash + " \u00b7 " + cm.author + " \u00b7 " + cm.relativeTime, 11f, th.FAINT, false));
                            logCard.addView(crow);
                        }
                    }
                }
                FlipAnimator.play(body, snap, FlipAnimator.listConfig(10f, dens));
            };

            host.loadGitDiff(convId, applyRepos[0]);
        };
        final Runnable renderGit = renderGitRef[0];

        tabAgent.setOnClickListener(v -> { host.haptics().tick(v); renderAgent.run(); });
        tabGit.setOnClickListener(v -> { host.haptics().tick(v); renderGit.run(); });

        if (!agentChanges.isEmpty()) renderAgent.run();
        else renderGit.run();
    }

    private void addDiffItemBlock(LinearLayout body, final String convId, final String title, final String path,
                                  int added, int removed, final String diff) {
        final Theme th = host.theme();
        LinearLayout fHdr = new LinearLayout(ctx);
        fHdr.setOrientation(LinearLayout.HORIZONTAL);
        fHdr.setGravity(Gravity.CENTER_VERTICAL);
        fHdr.setPadding(0, Theme.dp(ctx, 8), 0, Theme.dp(ctx, 6));
        FlipAnimator.tag(fHdr, "diff_hdr:" + title);
        fHdr.addView(UiWidgets.fileExtensionBadge(ctx, title, th));

        TextView nTv = UiWidgets.boldText(ctx, title, 13f, th.INK);
        nTv.setSingleLine(true);
        nTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nLp.leftMargin = Theme.dp(ctx, 8);
        fHdr.addView(nTv, nLp);
        if (!path.isEmpty()) {
            nTv.setOnClickListener(v -> {
                host.haptics().tick(v);
                showFilePreviewSheet(convId, path, title);
            });
        }
        if (added > 0) fHdr.addView(UiWidgets.text(ctx, "+" + added + " ", 11.5f, th.GREEN, true));
        if (removed > 0) fHdr.addView(UiWidgets.text(ctx, "-" + removed + " ", 11.5f, th.RED, true));

        fHdr.addView(UiWidgets.framelessIconBtn(ctx, th, "copy", th.MUTED, 14, 26, v -> {
            host.haptics().tick(v);
            UiWidgets.copyText(ctx, (diff != null && !diff.isEmpty()) ? diff : title);
        }));

        fHdr.addView(UiWidgets.framelessIconBtn(ctx, th, "quote", th.BLUE_TEXT, 14, 26, v -> {
            host.haptics().tick(v);
            String sn = (diff != null && !diff.isEmpty())
                ? (diff.length() > 360 ? diff.substring(0, 360) + "\u2026" : diff)
                : path;
            ctrl.closeModal();
            host.onQuoteIntoComposer("Comment on " + title, sn);
        }));

        body.addView(fHdr);
        if (diff != null && !diff.isEmpty()) {
            MarkdownRenderer.addCodeBlock(ctx, body, "diff", diff, th,
                ctx.getResources().getDisplayMetrics().density, host.haptics());
        }
    }

    private void addGitDiffItemBlock(LinearLayout body, final String convId, final String workspace,
                                     final Models.GitFileChange gf, final SheetsController.GitDiffCallback refreshCb) {
        final Theme th = host.theme();
        final String title = "[" + gf.status + "] " + gf.relPath;
        LinearLayout fHdr = new LinearLayout(ctx);
        fHdr.setOrientation(LinearLayout.HORIZONTAL);
        fHdr.setGravity(Gravity.CENTER_VERTICAL);
        fHdr.setPadding(0, Theme.dp(ctx, 8), 0, Theme.dp(ctx, 6));
        fHdr.addView(UiWidgets.fileExtensionBadge(ctx, gf.name, th));

        TextView nTv = UiWidgets.boldText(ctx, title, 13f, th.INK);
        nTv.setSingleLine(true);
        nTv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams nLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        nLp.leftMargin = Theme.dp(ctx, 8);
        fHdr.addView(nTv, nLp);
        if (gf.path != null && !gf.path.isEmpty()) {
            nTv.setOnClickListener(v -> {
                host.haptics().tick(v);
                showFilePreviewSheet(convId, gf.path, title);
            });
        }
        if (gf.added > 0) fHdr.addView(UiWidgets.text(ctx, "+" + gf.added + " ", 11f, th.GREEN, true));
        if (gf.removed > 0) fHdr.addView(UiWidgets.text(ctx, "-" + gf.removed + " ", 11f, th.RED, true));

        TextView stageBtn = UiWidgets.boldText(ctx, gf.staged ? "Staged" : "Stage", 11f, gf.staged ? th.GREEN : th.BLUE_TEXT);
        stageBtn.setPadding(Theme.dp(ctx, 8), Theme.dp(ctx, 3), Theme.dp(ctx, 8), Theme.dp(ctx, 3));
        stageBtn.setBackground(Theme.rect(gf.staged ? th.GREEN_BG : th.BLUE_SUBTLE, Color.TRANSPARENT, 0, Theme.dp(ctx, 6)));
        Spring.attachPressSpring(stageBtn, 0.92f);
        stageBtn.setOnClickListener(v -> {
            host.haptics().tick(v);
            stageBtn.setEnabled(false);
            host.runGitAction(convId, workspace, gf.staged ? "unstage" : "stage", gf.relPath, "", false, refreshCb);
        });
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.leftMargin = Theme.dp(ctx, 4);
        sLp.rightMargin = Theme.dp(ctx, 2);
        fHdr.addView(stageBtn, sLp);

        fHdr.addView(UiWidgets.framelessIconBtn(ctx, th, "more", th.MUTED, 14, 26, v -> {
            host.haptics().tick(v);
            showFileDiffActionsSheet(convId, workspace, gf, refreshCb);
        }));

        body.addView(fHdr);
        if (gf.diff != null && !gf.diff.isEmpty()) {
            MarkdownRenderer.addCodeBlock(ctx, body, "diff", gf.diff, th,
                ctx.getResources().getDisplayMetrics().density, host.haptics());
        }
    }

    private void showGitRepoActionsSheet(final String convId, final Models.GitRepoChanges rc, final SheetsController.GitDiffCallback cb) {
        final Theme th = host.theme();
        LinearLayout sheet = ctrl.openBottomSheet(rc.workspaceName + " \u00b7 Git", null, false);
        if (!rc.branches.isEmpty()) {
            sheet.addView(ctrl.overviewRow("code", "Switch branch", rc.branch.isEmpty() ? "HEAD" : rc.branch, th.BLUE_TEXT, v -> {
                host.haptics().tick(v);
                showGitBranchSheet(convId, rc, cb);
            }));
            sheet.addView(UiWidgets.hairline(ctx, th, 8));
        }
        sheet.addView(ctrl.overviewRow("download", "Pull latest (fast-forward)", "", th.INK, v -> {
            host.haptics().confirm(v);
            ctrl.closeModal();
            host.runExtendedGitAction(convId, rc.workspace, "pull", "", "", false, "", false, cb);
        }));
        if (!rc.files.isEmpty()) {
            sheet.addView(UiWidgets.hairline(ctx, th, 8));
            sheet.addView(ctrl.overviewRow("archive", "Stash working changes", "", th.MUTED, v -> {
                host.haptics().confirm(v);
                ctrl.closeModal();
                host.runExtendedGitAction(convId, rc.workspace, "stash", "", "", false, "", false, cb);
            }));
        }
        if (rc.stashCount > 0) {
            sheet.addView(UiWidgets.hairline(ctx, th, 8));
            sheet.addView(ctrl.overviewRow("refresh", "Pop latest stash", rc.stashCount + " stashed", th.AMBER, v -> {
                host.haptics().confirm(v);
                ctrl.closeModal();
                host.runExtendedGitAction(convId, rc.workspace, "stash_pop", "", "", false, "", false, cb);
            }));
        }
    }

    private void showGitBranchSheet(final String convId, final Models.GitRepoChanges rc, final SheetsController.GitDiffCallback cb) {
        final Theme th = host.theme();
        LinearLayout sheet = ctrl.openBottomSheet("Switch Branch", null, false);
        ScrollView sv = new ScrollView(ctx);
        sv.setLayoutParams(new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ctrl.capSheetBodyPx(360)));
        sheet.addView(sv);
        LinearLayout list = new LinearLayout(ctx);
        list.setOrientation(LinearLayout.VERTICAL);
        sv.addView(list);
        for (int i = 0; i < rc.branches.size(); i++) {
            final String br = rc.branches.get(i);
            if (i > 0) list.addView(UiWidgets.hairline(ctx, th, 8));
            boolean cur = br.equals(rc.branch);
            list.addView(ctrl.overviewRow("code", br, cur ? "Current" : "", cur ? th.GREEN : th.FAINT, v -> {
                host.haptics().confirm(v);
                ctrl.closeModal();
                host.runExtendedGitAction(convId, rc.workspace, "checkout", "", "", false, br, false, cb);
            }));
        }
    }

    private void showFileDiffActionsSheet(final String convId, final String workspace,
                                          final Models.GitFileChange gf, final SheetsController.GitDiffCallback cb) {
        final Theme th = host.theme();
        LinearLayout sheet = ctrl.openBottomSheet(gf.name, null, false);
        if (gf.path != null && !gf.path.isEmpty()) {
            sheet.addView(ctrl.overviewRow("doc", "Open full file", gf.relPath, th.FAINT, v -> {
                host.haptics().tick(v);
                showFilePreviewSheet(convId, gf.path, gf.relPath);
            }));
            sheet.addView(UiWidgets.hairline(ctx, th, 8));
        }
        sheet.addView(ctrl.overviewRow("copy", "Copy diff patch", "", th.FAINT, v -> {
            host.haptics().tick(v);
            UiWidgets.copyText(ctx, (gf.diff != null && !gf.diff.isEmpty()) ? gf.diff : gf.relPath);
            ctrl.closeModal();
        }));
        sheet.addView(UiWidgets.hairline(ctx, th, 8));
        sheet.addView(ctrl.overviewRow("quote", "Comment on file in composer", "", th.BLUE_TEXT, v -> {
            host.haptics().tick(v);
            String sn = (gf.diff != null && !gf.diff.isEmpty())
                ? (gf.diff.length() > 360 ? gf.diff.substring(0, 360) + "\u2026" : gf.diff)
                : gf.path;
            ctrl.closeModal();
            host.onQuoteIntoComposer("Comment on " + gf.relPath, sn);
        }));
        sheet.addView(UiWidgets.hairline(ctx, th, 8));
        LinearLayout discRow = (LinearLayout) ctrl.overviewRow("trash", "Discard local changes", "", th.RED, v -> {
            host.haptics().dismiss(v);
            ctrl.showConfirmSheet("Discard Changes?",
                "Revert all local edits to " + gf.relPath + "? This cannot be undone.",
                "Discard", true, () -> {
                    host.runExtendedGitAction(convId, workspace, "discard", gf.relPath, "", false, "", true, cb);
                    Toast.makeText(ctx, "Discarded " + gf.name, Toast.LENGTH_SHORT).show();
                });
        });
        ((TextView) discRow.getChildAt(1)).setTextColor(th.RED);
        ((ImageView) discRow.getChildAt(0)).setImageDrawable(new AgIcons("trash", th.RED).size(Theme.dp(ctx, 16)));
        sheet.addView(discRow);
    }
}
