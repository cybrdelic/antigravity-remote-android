package com.cybrdelic.antigravity;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;

/**
 * Clean 1.5dp outline vector icons for CybrRemote UI controls.
 */
final class AgIcons extends Drawable {
    private final String name;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillP = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int intrinsic = -1;

    AgIcons(String name, int color) {
        this.name = name != null ? name : "";
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);

        fillP.setColor(color);
        fillP.setStyle(Paint.Style.FILL);
    }

    AgIcons size(int px) {
        this.intrinsic = px;
        return this;
    }

    @Override public int getIntrinsicWidth() { return intrinsic; }
    @Override public int getIntrinsicHeight() { return intrinsic; }
    @Override public void setAlpha(int a) { p.setAlpha(a); fillP.setAlpha(a); }
    @Override public void setColorFilter(ColorFilter cf) { p.setColorFilter(cf); fillP.setColorFilter(cf); }
    @SuppressWarnings("deprecation")
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override
    public void draw(Canvas c) {
        Rect b = getBounds();
        float s = Math.min(b.width(), b.height());
        if (s <= 0f) return;
        c.save();
        c.translate(b.left + (b.width() - s) * 0.5f, b.top + (b.height() - s) * 0.5f);
        p.setStrokeWidth(Math.max(1.25f, s * 0.068f));
        p.setPathEffect(null);

        switch (name) {
            case "brand": {
                float origSw = p.getStrokeWidth();
                p.setStrokeWidth(Math.max(1.5f, s * 0.115f));
                c.drawArc(new RectF(s * 0.15f, s * 0.15f, s * 0.85f, s * 0.85f), -35f, 255f, false, p);
                p.setStrokeWidth(Math.max(1.25f, s * 0.085f));
                c.drawArc(new RectF(s * 0.30f, s * 0.30f, s * 0.70f, s * 0.70f), 145f, 150f, false, p);
                c.drawCircle(s * 0.50f, s * 0.50f, Math.max(1.4f, s * 0.10f), fillP);
                p.setStrokeWidth(origSw);
                break;
            }
            case "back": {
                c.drawLine(s * 0.80f, s * 0.50f, s * 0.20f, s * 0.50f, p);
                Path head = new Path();
                head.moveTo(s * 0.45f, s * 0.24f);
                head.lineTo(s * 0.19f, s * 0.50f);
                head.lineTo(s * 0.45f, s * 0.76f);
                c.drawPath(head, p);
                break;
            }
            case "send_up": {
                c.drawLine(s * 0.50f, s * 0.78f, s * 0.50f, s * 0.22f, p);
                Path head = new Path();
                head.moveTo(s * 0.26f, s * 0.45f);
                head.lineTo(s * 0.50f, s * 0.21f);
                head.lineTo(s * 0.74f, s * 0.45f);
                c.drawPath(head, p);
                break;
            }
            case "arrow_down": {
                c.drawLine(s * 0.50f, s * 0.22f, s * 0.50f, s * 0.78f, p);
                Path head = new Path();
                head.moveTo(s * 0.26f, s * 0.55f);
                head.lineTo(s * 0.50f, s * 0.79f);
                head.lineTo(s * 0.74f, s * 0.55f);
                c.drawPath(head, p);
                break;
            }
            case "stop": {
                float r = s * 0.12f;
                c.drawRoundRect(new RectF(s * 0.27f, s * 0.27f, s * 0.73f, s * 0.73f), r, r, fillP);
                break;
            }
            case "stop_circle": {
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.36f, p);
                float r = s * 0.08f;
                c.drawRoundRect(new RectF(s * 0.36f, s * 0.36f, s * 0.64f, s * 0.64f), r, r, fillP);
                break;
            }
            case "sidebar": {
                float r = s * 0.14f;
                c.drawRoundRect(new RectF(s * 0.14f, s * 0.18f, s * 0.86f, s * 0.82f), r, r, p);
                c.drawLine(s * 0.39f, s * 0.19f, s * 0.39f, s * 0.81f, p);
                break;
            }
            case "overview": {
                float r = s * 0.14f;
                c.drawRoundRect(new RectF(s * 0.14f, s * 0.18f, s * 0.86f, s * 0.82f), r, r, p);
                c.drawLine(s * 0.61f, s * 0.19f, s * 0.61f, s * 0.81f, p);
                c.drawLine(s * 0.70f, s * 0.36f, s * 0.77f, s * 0.36f, p);
                c.drawLine(s * 0.70f, s * 0.50f, s * 0.77f, s * 0.50f, p);
                c.drawLine(s * 0.70f, s * 0.64f, s * 0.77f, s * 0.64f, p);
                break;
            }
            case "search": {
                c.drawCircle(s * 0.43f, s * 0.43f, s * 0.25f, p);
                c.drawLine(s * 0.62f, s * 0.62f, s * 0.82f, s * 0.82f, p);
                break;
            }
            case "plus": {
                c.drawLine(s * 0.50f, s * 0.22f, s * 0.50f, s * 0.78f, p);
                c.drawLine(s * 0.22f, s * 0.50f, s * 0.78f, s * 0.50f, p);
                break;
            }
            case "close": {
                c.drawLine(s * 0.26f, s * 0.26f, s * 0.74f, s * 0.74f, p);
                c.drawLine(s * 0.74f, s * 0.26f, s * 0.26f, s * 0.74f, p);
                break;
            }
            case "more": {
                float r = Math.max(1.8f, s * 0.068f);
                c.drawCircle(s * 0.50f, s * 0.24f, r, fillP);
                c.drawCircle(s * 0.50f, s * 0.50f, r, fillP);
                c.drawCircle(s * 0.50f, s * 0.76f, r, fillP);
                break;
            }
            case "chevron_right": {
                Path pt = new Path();
                pt.moveTo(s * 0.36f, s * 0.24f);
                pt.lineTo(s * 0.64f, s * 0.50f);
                pt.lineTo(s * 0.36f, s * 0.76f);
                c.drawPath(pt, p);
                break;
            }
            case "chevron_left": {
                Path pt = new Path();
                pt.moveTo(s * 0.64f, s * 0.24f);
                pt.lineTo(s * 0.36f, s * 0.50f);
                pt.lineTo(s * 0.64f, s * 0.76f);
                c.drawPath(pt, p);
                break;
            }
            case "chevron_down": {
                Path pt = new Path();
                pt.moveTo(s * 0.24f, s * 0.37f);
                pt.lineTo(s * 0.50f, s * 0.63f);
                pt.lineTo(s * 0.76f, s * 0.37f);
                c.drawPath(pt, p);
                break;
            }
            case "chevron_up": {
                Path pt = new Path();
                pt.moveTo(s * 0.24f, s * 0.63f);
                pt.lineTo(s * 0.50f, s * 0.37f);
                pt.lineTo(s * 0.76f, s * 0.63f);
                c.drawPath(pt, p);
                break;
            }
            case "copy": {
                float r = s * 0.10f;
                c.drawRoundRect(new RectF(s * 0.36f, s * 0.36f, s * 0.82f, s * 0.82f), r, r, p);
                Path back = new Path();
                back.moveTo(s * 0.26f, s * 0.64f);
                back.lineTo(s * 0.20f, s * 0.64f);
                back.quadTo(s * 0.18f, s * 0.64f, s * 0.18f, s * 0.60f);
                back.lineTo(s * 0.18f, s * 0.22f);
                back.quadTo(s * 0.18f, s * 0.18f, s * 0.22f, s * 0.18f);
                back.lineTo(s * 0.60f, s * 0.18f);
                back.quadTo(s * 0.64f, s * 0.18f, s * 0.64f, s * 0.24f);
                c.drawPath(back, p);
                break;
            }
            case "check": {
                Path pt = new Path();
                pt.moveTo(s * 0.22f, s * 0.52f);
                pt.lineTo(s * 0.42f, s * 0.72f);
                pt.lineTo(s * 0.78f, s * 0.30f);
                c.drawPath(pt, p);
                break;
            }
            case "check_circle": {
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.34f, p);
                Path pt = new Path();
                pt.moveTo(s * 0.34f, s * 0.51f);
                pt.lineTo(s * 0.46f, s * 0.63f);
                pt.lineTo(s * 0.68f, s * 0.38f);
                c.drawPath(pt, p);
                break;
            }
            case "circle_outline": {
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.34f, p);
                break;
            }
            case "skipped_circle": {
                p.setPathEffect(new DashPathEffect(new float[]{s * 0.16f, s * 0.12f}, 0f));
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.34f, p);
                p.setPathEffect(null);
                break;
            }
            case "doc": {
                Path doc = new Path();
                doc.moveTo(s * 0.24f, s * 0.15f);
                doc.lineTo(s * 0.60f, s * 0.15f);
                doc.lineTo(s * 0.76f, s * 0.31f);
                doc.lineTo(s * 0.76f, s * 0.85f);
                doc.lineTo(s * 0.24f, s * 0.85f);
                doc.close();
                c.drawPath(doc, p);
                c.drawLine(s * 0.36f, s * 0.48f, s * 0.64f, s * 0.48f, p);
                c.drawLine(s * 0.36f, s * 0.64f, s * 0.58f, s * 0.64f, p);
                break;
            }
            case "book": {
                Path bk = new Path();
                bk.moveTo(s * 0.50f, s * 0.28f);
                bk.quadTo(s * 0.35f, s * 0.20f, s * 0.16f, s * 0.26f);
                bk.lineTo(s * 0.16f, s * 0.76f);
                bk.quadTo(s * 0.35f, s * 0.70f, s * 0.50f, s * 0.78f);
                bk.quadTo(s * 0.65f, s * 0.70f, s * 0.84f, s * 0.76f);
                bk.lineTo(s * 0.84f, s * 0.26f);
                bk.quadTo(s * 0.65f, s * 0.20f, s * 0.50f, s * 0.28f);
                c.drawPath(bk, p);
                c.drawLine(s * 0.50f, s * 0.28f, s * 0.50f, s * 0.78f, p);
                break;
            }
            case "terminal": {
                float r = s * 0.12f;
                c.drawRoundRect(new RectF(s * 0.14f, s * 0.20f, s * 0.86f, s * 0.80f), r, r, p);
                Path gt = new Path();
                gt.moveTo(s * 0.28f, s * 0.38f);
                gt.lineTo(s * 0.43f, s * 0.50f);
                gt.lineTo(s * 0.28f, s * 0.62f);
                c.drawPath(gt, p);
                c.drawLine(s * 0.50f, s * 0.62f, s * 0.70f, s * 0.62f, p);
                break;
            }
            case "folder": {
                Path fld = new Path();
                fld.moveTo(s * 0.14f, s * 0.26f);
                fld.lineTo(s * 0.40f, s * 0.26f);
                fld.lineTo(s * 0.48f, s * 0.34f);
                fld.lineTo(s * 0.86f, s * 0.34f);
                fld.lineTo(s * 0.86f, s * 0.76f);
                fld.lineTo(s * 0.14f, s * 0.76f);
                fld.close();
                c.drawPath(fld, p);
                break;
            }
            case "code": {
                Path l = new Path();
                l.moveTo(s * 0.36f, s * 0.30f);
                l.lineTo(s * 0.16f, s * 0.50f);
                l.lineTo(s * 0.36f, s * 0.70f);
                c.drawPath(l, p);
                Path r = new Path();
                r.moveTo(s * 0.64f, s * 0.30f);
                r.lineTo(s * 0.84f, s * 0.50f);
                r.lineTo(s * 0.64f, s * 0.70f);
                c.drawPath(r, p);
                c.drawLine(s * 0.55f, s * 0.26f, s * 0.45f, s * 0.74f, p);
                break;
            }
            case "diff": {
                c.drawLine(s * 0.50f, s * 0.20f, s * 0.50f, s * 0.54f, p);
                c.drawLine(s * 0.33f, s * 0.37f, s * 0.67f, s * 0.37f, p);
                c.drawLine(s * 0.33f, s * 0.74f, s * 0.67f, s * 0.74f, p);
                break;
            }
            case "clock": {
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.34f, p);
                c.drawLine(s * 0.50f, s * 0.32f, s * 0.50f, s * 0.52f, p);
                c.drawLine(s * 0.50f, s * 0.52f, s * 0.64f, s * 0.60f, p);
                break;
            }
            case "lock": {
                float r = s * 0.10f;
                c.drawRoundRect(new RectF(s * 0.22f, s * 0.44f, s * 0.78f, s * 0.82f), r, r, p);
                RectF arc = new RectF(s * 0.33f, s * 0.18f, s * 0.67f, s * 0.52f);
                c.drawArc(arc, 180f, 180f, false, p);
                break;
            }
            case "settings": {
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.15f, p);
                for (int i = 0; i < 8; i++) {
                    double a = i * Math.PI / 4.0;
                    float ca = (float) Math.cos(a), sa = (float) Math.sin(a);
                    c.drawLine(s * 0.5f + ca * s * 0.24f, s * 0.5f + sa * s * 0.24f,
                               s * 0.5f + ca * s * 0.36f, s * 0.5f + sa * s * 0.36f, p);
                }
                break;
            }
            case "pin":
            case "pin_filled": {
                Path pt = new Path();
                pt.moveTo(s * 0.32f, s * 0.20f);
                pt.lineTo(s * 0.68f, s * 0.20f);
                pt.lineTo(s * 0.62f, s * 0.48f);
                pt.lineTo(s * 0.74f, s * 0.60f);
                pt.lineTo(s * 0.26f, s * 0.60f);
                pt.lineTo(s * 0.38f, s * 0.48f);
                pt.close();
                c.drawPath(pt, "pin_filled".equals(name) ? fillP : p);
                c.drawLine(s * 0.50f, s * 0.60f, s * 0.50f, s * 0.84f, p);
                break;
            }
            case "star":
            case "star_filled": {
                Path st = new Path();
                for (int i = 0; i < 10; i++) {
                    double a = -Math.PI / 2.0 + i * Math.PI / 5.0;
                    float rad = (i % 2 == 0) ? s * 0.36f : s * 0.16f;
                    float x = s * 0.50f + (float) Math.cos(a) * rad;
                    float y = s * 0.52f + (float) Math.sin(a) * rad;
                    if (i == 0) st.moveTo(x, y); else st.lineTo(x, y);
                }
                st.close();
                c.drawPath(st, "star_filled".equals(name) ? fillP : p);
                break;
            }
            case "archive": {
                float r = s * 0.08f;
                c.drawRoundRect(new RectF(s * 0.16f, s * 0.20f, s * 0.84f, s * 0.36f), r, r, p);
                c.drawRoundRect(new RectF(s * 0.22f, s * 0.36f, s * 0.78f, s * 0.80f), r, r, p);
                c.drawLine(s * 0.40f, s * 0.52f, s * 0.60f, s * 0.52f, p);
                break;
            }
            case "trash": {
                c.drawLine(s * 0.20f, s * 0.28f, s * 0.80f, s * 0.28f, p);
                c.drawLine(s * 0.38f, s * 0.28f, s * 0.40f, s * 0.18f, p);
                c.drawLine(s * 0.40f, s * 0.18f, s * 0.60f, s * 0.18f, p);
                c.drawLine(s * 0.60f, s * 0.18f, s * 0.62f, s * 0.28f, p);
                c.drawRoundRect(new RectF(s * 0.28f, s * 0.28f, s * 0.72f, s * 0.82f), s * 0.08f, s * 0.08f, p);
                break;
            }
            case "edit": {
                Path ed = new Path();
                ed.moveTo(s * 0.68f, s * 0.18f);
                ed.lineTo(s * 0.82f, s * 0.32f);
                ed.lineTo(s * 0.36f, s * 0.78f);
                ed.lineTo(s * 0.20f, s * 0.80f);
                ed.lineTo(s * 0.22f, s * 0.64f);
                ed.close();
                c.drawPath(ed, p);
                break;
            }
            case "mic": {
                c.drawRoundRect(new RectF(s * 0.38f, s * 0.16f, s * 0.62f, s * 0.56f), s * 0.12f, s * 0.12f, p);
                c.drawArc(new RectF(s * 0.26f, s * 0.30f, s * 0.74f, s * 0.68f), 0f, 180f, false, p);
                c.drawLine(s * 0.50f, s * 0.68f, s * 0.50f, s * 0.84f, p);
                c.drawLine(s * 0.36f, s * 0.84f, s * 0.64f, s * 0.84f, p);
                break;
            }
            case "refresh": {
                c.drawArc(new RectF(s * 0.20f, s * 0.20f, s * 0.80f, s * 0.80f), -60f, 280f, false, p);
                Path ar = new Path();
                ar.moveTo(s * 0.66f, s * 0.16f);
                ar.lineTo(s * 0.78f, s * 0.28f);
                ar.lineTo(s * 0.62f, s * 0.34f);
                c.drawPath(ar, p);
                break;
            }
            case "spark": {
                Path sp = new Path();
                sp.moveTo(s * 0.50f, s * 0.14f);
                sp.quadTo(s * 0.52f, s * 0.48f, s * 0.86f, s * 0.50f);
                sp.quadTo(s * 0.52f, s * 0.52f, s * 0.50f, s * 0.86f);
                sp.quadTo(s * 0.48f, s * 0.52f, s * 0.14f, s * 0.50f);
                sp.quadTo(s * 0.48f, s * 0.48f, s * 0.50f, s * 0.14f);
                sp.close();
                c.drawPath(sp, p);
                break;
            }
            case "image": {
                float r = s * 0.12f;
                c.drawRoundRect(new RectF(s * 0.14f, s * 0.20f, s * 0.86f, s * 0.80f), r, r, p);
                c.drawCircle(s * 0.34f, s * 0.38f, s * 0.065f, fillP);
                Path mt = new Path();
                mt.moveTo(s * 0.20f, s * 0.74f);
                mt.lineTo(s * 0.44f, s * 0.52f);
                mt.lineTo(s * 0.58f, s * 0.65f);
                mt.lineTo(s * 0.70f, s * 0.50f);
                mt.lineTo(s * 0.82f, s * 0.74f);
                c.drawPath(mt, p);
                break;
            }
            case "attach": {
                Path clip = new Path();
                clip.moveTo(s * 0.66f, s * 0.34f);
                clip.lineTo(s * 0.38f, s * 0.62f);
                clip.quadTo(s * 0.30f, s * 0.70f, s * 0.38f, s * 0.78f);
                clip.quadTo(s * 0.46f, s * 0.86f, s * 0.54f, s * 0.78f);
                clip.lineTo(s * 0.80f, s * 0.52f);
                clip.quadTo(s * 0.90f, s * 0.40f, s * 0.78f, s * 0.28f);
                clip.quadTo(s * 0.66f, s * 0.16f, s * 0.54f, s * 0.28f);
                clip.lineTo(s * 0.28f, s * 0.54f);
                clip.quadTo(s * 0.16f, s * 0.66f, s * 0.26f, s * 0.78f);
                c.drawPath(clip, p);
                break;
            }
            case "quote": {
                c.drawLine(s * 0.22f, s * 0.24f, s * 0.22f, s * 0.76f, p);
                c.drawLine(s * 0.38f, s * 0.34f, s * 0.82f, s * 0.34f, p);
                c.drawLine(s * 0.38f, s * 0.50f, s * 0.74f, s * 0.50f, p);
                c.drawLine(s * 0.38f, s * 0.66f, s * 0.62f, s * 0.66f, p);
                break;
            }
            case "link": {
                c.drawLine(s * 0.42f, s * 0.58f, s * 0.78f, s * 0.22f, p);
                Path ar = new Path();
                ar.moveTo(s * 0.52f, s * 0.22f);
                ar.lineTo(s * 0.78f, s * 0.22f);
                ar.lineTo(s * 0.78f, s * 0.48f);
                c.drawPath(ar, p);
                Path box = new Path();
                box.moveTo(s * 0.46f, s * 0.26f);
                box.lineTo(s * 0.22f, s * 0.26f);
                box.lineTo(s * 0.22f, s * 0.78f);
                box.lineTo(s * 0.74f, s * 0.78f);
                box.lineTo(s * 0.74f, s * 0.54f);
                c.drawPath(box, p);
                break;
            }
            case "gauge": {
                c.drawArc(new RectF(s * 0.14f, s * 0.22f, s * 0.86f, s * 0.94f), 195f, 150f, false, p);
                c.drawCircle(s * 0.50f, s * 0.66f, s * 0.07f, fillP);
                c.drawLine(s * 0.50f, s * 0.66f, s * 0.70f, s * 0.42f, p);
                break;
            }
            case "subagent": {
                c.drawCircle(s * 0.28f, s * 0.28f, s * 0.12f, p);
                c.drawCircle(s * 0.72f, s * 0.72f, s * 0.12f, p);
                c.drawCircle(s * 0.72f, s * 0.28f, s * 0.10f, p);
                Path br = new Path();
                br.moveTo(s * 0.28f, s * 0.40f);
                br.lineTo(s * 0.28f, s * 0.72f);
                br.lineTo(s * 0.60f, s * 0.72f);
                c.drawPath(br, p);
                c.drawLine(s * 0.40f, s * 0.28f, s * 0.62f, s * 0.28f, p);
                break;
            }
            case "download": {
                c.drawLine(s * 0.50f, s * 0.18f, s * 0.50f, s * 0.64f, p);
                Path ar = new Path();
                ar.moveTo(s * 0.30f, s * 0.46f);
                ar.lineTo(s * 0.50f, s * 0.66f);
                ar.lineTo(s * 0.70f, s * 0.46f);
                c.drawPath(ar, p);
                Path tr = new Path();
                tr.moveTo(s * 0.20f, s * 0.68f);
                tr.lineTo(s * 0.20f, s * 0.82f);
                tr.lineTo(s * 0.80f, s * 0.82f);
                tr.lineTo(s * 0.80f, s * 0.68f);
                c.drawPath(tr, p);
                break;
            }
            case "share": {
                c.drawLine(s * 0.50f, s * 0.64f, s * 0.50f, s * 0.18f, p);
                Path ar = new Path();
                ar.moveTo(s * 0.32f, s * 0.36f);
                ar.lineTo(s * 0.50f, s * 0.18f);
                ar.lineTo(s * 0.68f, s * 0.36f);
                c.drawPath(ar, p);
                Path bx = new Path();
                bx.moveTo(s * 0.32f, s * 0.48f);
                bx.lineTo(s * 0.20f, s * 0.48f);
                bx.lineTo(s * 0.20f, s * 0.82f);
                bx.lineTo(s * 0.80f, s * 0.82f);
                bx.lineTo(s * 0.80f, s * 0.48f);
                bx.lineTo(s * 0.68f, s * 0.48f);
                c.drawPath(bx, p);
                break;
            }
            case "warning": {
                Path tri = new Path();
                tri.moveTo(s * 0.50f, s * 0.18f);
                tri.lineTo(s * 0.86f, s * 0.82f);
                tri.lineTo(s * 0.14f, s * 0.82f);
                tri.close();
                c.drawPath(tri, p);
                c.drawLine(s * 0.50f, s * 0.42f, s * 0.50f, s * 0.60f, p);
                c.drawCircle(s * 0.50f, s * 0.71f, s * 0.032f, fillP);
                break;
            }
            case "info": {
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.34f, p);
                c.drawLine(s * 0.50f, s * 0.46f, s * 0.50f, s * 0.68f, p);
                c.drawCircle(s * 0.50f, s * 0.33f, s * 0.035f, fillP);
                break;
            }
            case "play": {
                Path pl = new Path();
                pl.moveTo(s * 0.32f, s * 0.22f);
                pl.lineTo(s * 0.78f, s * 0.50f);
                pl.lineTo(s * 0.32f, s * 0.78f);
                pl.close();
                c.drawPath(pl, fillP);
                break;
            }
            case "pause": {
                float r = s * 0.04f;
                c.drawRoundRect(new RectF(s * 0.27f, s * 0.22f, s * 0.43f, s * 0.78f), r, r, fillP);
                c.drawRoundRect(new RectF(s * 0.57f, s * 0.22f, s * 0.73f, s * 0.78f), r, r, fillP);
                break;
            }
            case "video": {
                c.drawRoundRect(new RectF(s * 0.14f, s * 0.26f, s * 0.64f, s * 0.74f), s * 0.09f, s * 0.09f, p);
                Path cam = new Path();
                cam.moveTo(s * 0.64f, s * 0.40f);
                cam.lineTo(s * 0.86f, s * 0.29f);
                cam.lineTo(s * 0.86f, s * 0.71f);
                cam.lineTo(s * 0.64f, s * 0.60f);
                cam.close();
                c.drawPath(cam, p);
                break;
            }
            case "audio": {
                c.drawLine(s * 0.20f, s * 0.42f, s * 0.20f, s * 0.58f, p);
                c.drawLine(s * 0.40f, s * 0.24f, s * 0.40f, s * 0.76f, p);
                c.drawLine(s * 0.60f, s * 0.34f, s * 0.60f, s * 0.66f, p);
                c.drawLine(s * 0.80f, s * 0.20f, s * 0.80f, s * 0.80f, p);
                break;
            }
            case "volume_on": {
                Path spk = new Path();
                spk.moveTo(s * 0.18f, s * 0.39f);
                spk.lineTo(s * 0.34f, s * 0.39f);
                spk.lineTo(s * 0.52f, s * 0.22f);
                spk.lineTo(s * 0.52f, s * 0.78f);
                spk.lineTo(s * 0.34f, s * 0.61f);
                spk.lineTo(s * 0.18f, s * 0.61f);
                spk.close();
                c.drawPath(spk, p);
                c.drawArc(new RectF(s * 0.52f, s * 0.34f, s * 0.70f, s * 0.66f), -55f, 110f, false, p);
                c.drawArc(new RectF(s * 0.56f, s * 0.20f, s * 0.86f, s * 0.80f), -55f, 110f, false, p);
                break;
            }
            case "volume_off": {
                Path spk = new Path();
                spk.moveTo(s * 0.16f, s * 0.39f);
                spk.lineTo(s * 0.32f, s * 0.39f);
                spk.lineTo(s * 0.50f, s * 0.22f);
                spk.lineTo(s * 0.50f, s * 0.78f);
                spk.lineTo(s * 0.32f, s * 0.61f);
                spk.lineTo(s * 0.16f, s * 0.61f);
                spk.close();
                c.drawPath(spk, p);
                c.drawLine(s * 0.62f, s * 0.38f, s * 0.84f, s * 0.62f, p);
                c.drawLine(s * 0.84f, s * 0.38f, s * 0.62f, s * 0.62f, p);
                break;
            }
            case "rewind": {
                Path a1 = new Path();
                a1.moveTo(s * 0.48f, s * 0.26f);
                a1.lineTo(s * 0.22f, s * 0.50f);
                a1.lineTo(s * 0.48f, s * 0.74f);
                c.drawPath(a1, p);
                Path a2 = new Path();
                a2.moveTo(s * 0.78f, s * 0.26f);
                a2.lineTo(s * 0.52f, s * 0.50f);
                a2.lineTo(s * 0.78f, s * 0.74f);
                c.drawPath(a2, p);
                break;
            }
            case "fast_forward": {
                Path a1 = new Path();
                a1.moveTo(s * 0.22f, s * 0.26f);
                a1.lineTo(s * 0.48f, s * 0.50f);
                a1.lineTo(s * 0.22f, s * 0.74f);
                c.drawPath(a1, p);
                Path a2 = new Path();
                a2.moveTo(s * 0.52f, s * 0.26f);
                a2.lineTo(s * 0.78f, s * 0.50f);
                a2.lineTo(s * 0.52f, s * 0.74f);
                c.drawPath(a2, p);
                break;
            }
            case "repeat": {
                Path r1 = new Path();
                r1.moveTo(s * 0.20f, s * 0.46f);
                r1.lineTo(s * 0.20f, s * 0.30f);
                r1.lineTo(s * 0.78f, s * 0.30f);
                c.drawPath(r1, p);
                Path ar1 = new Path();
                ar1.moveTo(s * 0.66f, s * 0.18f);
                ar1.lineTo(s * 0.80f, s * 0.30f);
                ar1.lineTo(s * 0.66f, s * 0.42f);
                c.drawPath(ar1, p);
                Path r2 = new Path();
                r2.moveTo(s * 0.80f, s * 0.54f);
                r2.lineTo(s * 0.80f, s * 0.70f);
                r2.lineTo(s * 0.22f, s * 0.70f);
                c.drawPath(r2, p);
                Path ar2 = new Path();
                ar2.moveTo(s * 0.34f, s * 0.58f);
                ar2.lineTo(s * 0.20f, s * 0.70f);
                ar2.lineTo(s * 0.34f, s * 0.82f);
                c.drawPath(ar2, p);
                break;
            }
            case "palette": {
                Path pal = new Path();
                pal.moveTo(s * 0.50f, s * 0.14f);
                pal.cubicTo(s * 0.76f, s * 0.14f, s * 0.86f, s * 0.34f, s * 0.85f, s * 0.54f);
                pal.cubicTo(s * 0.84f, s * 0.67f, s * 0.72f, s * 0.68f, s * 0.64f, s * 0.65f);
                pal.cubicTo(s * 0.57f, s * 0.62f, s * 0.52f, s * 0.67f, s * 0.55f, s * 0.75f);
                pal.cubicTo(s * 0.58f, s * 0.82f, s * 0.52f, s * 0.86f, s * 0.44f, s * 0.85f);
                pal.cubicTo(s * 0.24f, s * 0.83f, s * 0.14f, s * 0.67f, s * 0.14f, s * 0.49f);
                pal.cubicTo(s * 0.14f, s * 0.28f, s * 0.29f, s * 0.14f, s * 0.50f, s * 0.14f);
                pal.close();
                c.drawPath(pal, p);
                float dr = Math.max(1.4f, s * 0.052f);
                c.drawCircle(s * 0.34f, s * 0.44f, dr, fillP);
                c.drawCircle(s * 0.48f, s * 0.31f, dr, fillP);
                c.drawCircle(s * 0.66f, s * 0.40f, dr, fillP);
                c.drawCircle(s * 0.36f, s * 0.64f, dr, fillP);
                break;
            }
            case "globe": {
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.36f, p);
                c.drawOval(new RectF(s * 0.33f, s * 0.14f, s * 0.67f, s * 0.86f), p);
                c.drawLine(s * 0.15f, s * 0.50f, s * 0.85f, s * 0.50f, p);
                break;
            }
            case "workflow": {
                float r = s * 0.08f;
                c.drawRoundRect(new RectF(s * 0.16f, s * 0.18f, s * 0.42f, s * 0.42f), r, r, p);
                c.drawRoundRect(new RectF(s * 0.58f, s * 0.58f, s * 0.84f, s * 0.82f), r, r, p);
                c.drawCircle(s * 0.71f, s * 0.30f, s * 0.11f, p);
                c.drawLine(s * 0.42f, s * 0.30f, s * 0.60f, s * 0.30f, p);
                Path wf = new Path();
                wf.moveTo(s * 0.29f, s * 0.42f);
                wf.lineTo(s * 0.29f, s * 0.70f);
                wf.lineTo(s * 0.58f, s * 0.70f);
                c.drawPath(wf, p);
                break;
            }
            case "codex": {
                Path hex = new Path();
                hex.moveTo(s * 0.50f, s * 0.14f);
                hex.lineTo(s * 0.82f, s * 0.32f);
                hex.lineTo(s * 0.82f, s * 0.68f);
                hex.lineTo(s * 0.50f, s * 0.86f);
                hex.lineTo(s * 0.18f, s * 0.68f);
                hex.lineTo(s * 0.18f, s * 0.32f);
                hex.close();
                c.drawPath(hex, p);
                Path ch = new Path();
                ch.moveTo(s * 0.38f, s * 0.42f);
                ch.lineTo(s * 0.50f, s * 0.52f);
                ch.lineTo(s * 0.38f, s * 0.62f);
                c.drawPath(ch, p);
                c.drawLine(s * 0.54f, s * 0.62f, s * 0.66f, s * 0.62f, p);
                break;
            }
            case "claude": {
                for (int i = 0; i < 6; i++) {
                    double ang = i * Math.PI / 3.0;
                    float x1 = s * (0.50f + 0.12f * (float) Math.cos(ang));
                    float y1 = s * (0.50f + 0.12f * (float) Math.sin(ang));
                    float x2 = s * (0.50f + 0.35f * (float) Math.cos(ang));
                    float y2 = s * (0.50f + 0.35f * (float) Math.sin(ang));
                    c.drawLine(x1, y1, x2, y2, p);
                }
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.08f, fillP);
                break;
            }
            case "gemini": {
                Path gem = new Path();
                gem.moveTo(s * 0.50f, s * 0.14f);
                gem.quadTo(s * 0.54f, s * 0.46f, s * 0.86f, s * 0.50f);
                gem.quadTo(s * 0.54f, s * 0.54f, s * 0.50f, s * 0.86f);
                gem.quadTo(s * 0.46f, s * 0.54f, s * 0.14f, s * 0.50f);
                gem.quadTo(s * 0.46f, s * 0.46f, s * 0.50f, s * 0.14f);
                gem.close();
                c.drawPath(gem, p);
                break;
            }
            case "fork": {
                c.drawCircle(s * 0.32f, s * 0.24f, s * 0.09f, p);
                c.drawCircle(s * 0.68f, s * 0.24f, s * 0.09f, p);
                c.drawCircle(s * 0.32f, s * 0.76f, s * 0.09f, p);
                c.drawLine(s * 0.32f, s * 0.33f, s * 0.32f, s * 0.67f, p);
                Path fp = new Path();
                fp.moveTo(s * 0.68f, s * 0.33f);
                fp.quadTo(s * 0.68f, s * 0.54f, s * 0.32f, s * 0.54f);
                c.drawPath(fp, p);
                break;
            }
            default: {
                c.drawCircle(s * 0.50f, s * 0.50f, s * 0.22f, p);
                break;
            }
        }
        c.restore();
    }
}
