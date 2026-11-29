package com.tidechat.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** Lightweight stroke icon set drawn on a 24x24 grid, so no bitmap assets are needed. */
public class IconView extends View {
    public enum Glyph {
        MENU, PLUS, PLUS_CIRCLE, MIC, SEND, STOP, COPY, REFRESH, SHARE, SETTINGS, SEARCH,
        BACK, CHEVRON_RIGHT, CHEVRON_DOWN, CLOSE, CHECK, ATOM, GLOBE, SUN, FONT, USER,
        TRASH, EDIT, DOWNLOAD, KEY, SPARKLE, THUMB_UP, THUMB_DOWN, MORE, BOOK, LINK,
        CLOCK, INFO, SHIELD, SPEAKER, IMAGE, FILE, ARROW_UP_RIGHT, DOT, WAVE, WARNING, PIN
    }

    private Glyph glyph = Glyph.DOT;
    private int color = Color.BLACK;
    private float stroke = 1.75f;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    public IconView(Context c) {
        super(c);
        init();
    }

    public IconView(Context c, AttributeSet a) {
        super(c, a);
        init();
    }

    private void init() {
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
        setLayerType(LAYER_TYPE_SOFTWARE, null);
    }

    public IconView glyph(Glyph g) {
        this.glyph = g;
        invalidate();
        return this;
    }

    public IconView color(int c) {
        this.color = c;
        invalidate();
        return this;
    }

    public IconView stroke(float value) {
        this.stroke = value;
        invalidate();
        return this;
    }

    public Glyph glyph() {
        return glyph;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float s = Math.min(getWidth(), getHeight()) / 24f;
        if (s <= 0) return;
        canvas.save();
        canvas.translate((getWidth() - 24 * s) / 2f, (getHeight() - 24 * s) / 2f);
        canvas.scale(s, s);
        paint.setColor(color);
        fill.setColor(color);
        paint.setStrokeWidth(stroke);
        drawGlyph(canvas, glyph);
        canvas.restore();
    }

    private void line(Canvas c, float x1, float y1, float x2, float y2) {
        c.drawLine(x1, y1, x2, y2, paint);
    }

    private void circle(Canvas c, float cx, float cy, float r) {
        c.drawCircle(cx, cy, r, paint);
    }

    private void dot(Canvas c, float cx, float cy, float r) {
        c.drawCircle(cx, cy, r, fill);
    }

    private void roundRect(Canvas c, float l, float t, float r, float b, float rad) {
        rect.set(l, t, r, b);
        c.drawRoundRect(rect, rad, rad, paint);
    }

    private void arc(Canvas c, float l, float t, float r, float b, float start, float sweep) {
        rect.set(l, t, r, b);
        c.drawArc(rect, start, sweep, false, paint);
    }

    private void drawGlyph(Canvas c, Glyph g) {
        switch (g) {
            case MENU:
                line(c, 3.5f, 9, 20.5f, 9);
                line(c, 3.5f, 15, 13, 15);
                break;
            case PLUS:
                line(c, 12, 5, 12, 19);
                line(c, 5, 12, 19, 12);
                break;
            case PLUS_CIRCLE:
                circle(c, 12, 12, 8.6f);
                line(c, 12, 8, 12, 16);
                line(c, 8, 12, 16, 12);
                break;
            case MIC:
                rect.set(9, 3, 15, 13.2f);
                c.drawRoundRect(rect, 3, 3, paint);
                path.reset();
                path.moveTo(5, 11);
                path.cubicTo(5, 17, 8, 19, 12, 19);
                path.cubicTo(16, 19, 19, 17, 19, 11);
                c.drawPath(path, paint);
                line(c, 12, 19, 12, 22);
                line(c, 8, 22, 16, 22);
                break;
            case SEND:
                line(c, 12, 19.5f, 12, 5);
                line(c, 6, 11, 12, 5);
                line(c, 18, 11, 12, 5);
                break;
            case STOP:
                rect.set(7, 7, 17, 17);
                c.drawRoundRect(rect, 2.4f, 2.4f, fill);
                break;
            case COPY:
                roundRect(c, 4, 4, 15, 15, 2.2f);
                path.reset();
                path.moveTo(9, 15);
                path.lineTo(9, 18.2f);
                path.cubicTo(9, 19, 9.5f, 19.5f, 10.3f, 19.5f);
                path.lineTo(18.2f, 19.5f);
                path.cubicTo(19, 19.5f, 19.5f, 19, 19.5f, 18.2f);
                path.lineTo(19.5f, 10.3f);
                path.cubicTo(19.5f, 9.5f, 19, 9, 18.2f, 9);
                path.lineTo(15, 9);
                c.drawPath(path, paint);
                break;
            case REFRESH: {
                float r = 8f;
                float start = 40f;
                float sweep = 280f;
                arc(c, 12 - r, 12 - r, 12 + r, 12 + r, start, sweep);
                double endRad = Math.toRadians(start + sweep);
                float px = (float) (12 + r * Math.cos(endRad));
                float py = (float) (12 + r * Math.sin(endRad));
                float tx = (float) -Math.sin(endRad);
                float ty = (float) Math.cos(endRad);
                float nx = -ty;
                float ny = tx;
                float head = 4.2f;
                float half = 2.4f;
                path.reset();
                path.moveTo(px + tx * head, py + ty * head);
                path.lineTo(px + nx * half, py + ny * half);
                path.lineTo(px - nx * half, py - ny * half);
                path.close();
                c.drawPath(path, paint);
                break;
            }
            case SHARE:
                dot(c, 6, 12, 2.2f);
                dot(c, 17.5f, 5.5f, 2.2f);
                dot(c, 17.5f, 18.5f, 2.2f);
                line(c, 8, 11, 15.4f, 6.6f);
                line(c, 8, 13, 15.4f, 17.4f);
                break;
            case SETTINGS:
                circle(c, 12, 12, 3.3f);
                for (int i = 0; i < 8; i++) {
                    double a = Math.toRadians(i * 45);
                    line(c, (float) (12 + Math.cos(a) * 5.6), (float) (12 + Math.sin(a) * 5.6),
                            (float) (12 + Math.cos(a) * 8.4), (float) (12 + Math.sin(a) * 8.4));
                }
                break;
            case SEARCH:
                circle(c, 10.5f, 10.5f, 6.4f);
                line(c, 15.3f, 15.3f, 20.5f, 20.5f);
                break;
            case BACK:
                line(c, 15, 4.5f, 7.5f, 12);
                line(c, 7.5f, 12, 15, 19.5f);
                break;
            case CHEVRON_RIGHT:
                line(c, 9, 4.5f, 16.5f, 12);
                line(c, 16.5f, 12, 9, 19.5f);
                break;
            case CHEVRON_DOWN:
                line(c, 4.5f, 9, 12, 16.5f);
                line(c, 12, 16.5f, 19.5f, 9);
                break;
            case CLOSE:
                line(c, 6, 6, 18, 18);
                line(c, 18, 6, 6, 18);
                break;
            case CHECK:
                line(c, 4.5f, 12.5f, 9.5f, 17.5f);
                line(c, 9.5f, 17.5f, 20, 6);
                break;
            case ATOM:
                for (int i = 0; i < 3; i++) {
                    canvasSaveRotate(c, i * 60);
                    rect.set(3.5f, 8.6f, 20.5f, 15.4f);
                    c.drawOval(rect, paint);
                    canvasRestore(c);
                }
                dot(c, 12, 12, 1.6f);
                break;
            case GLOBE:
                circle(c, 12, 12, 8.6f);
                rect.set(8, 3.4f, 16, 20.6f);
                c.drawOval(rect, paint);
                line(c, 3.6f, 12, 20.4f, 12);
                break;
            case SUN:
                circle(c, 12, 12, 3.8f);
                for (int i = 0; i < 8; i++) {
                    double a = Math.toRadians(i * 45);
                    line(c, (float) (12 + Math.cos(a) * 6.6), (float) (12 + Math.sin(a) * 6.6),
                            (float) (12 + Math.cos(a) * 9), (float) (12 + Math.sin(a) * 9));
                }
                break;
            case FONT:
                line(c, 6, 19, 12, 5);
                line(c, 12, 5, 18, 19);
                line(c, 8.6f, 13.4f, 15.4f, 13.4f);
                break;
            case USER:
                circle(c, 12, 8, 3.9f);
                path.reset();
                path.moveTo(4.5f, 20.5f);
                path.cubicTo(4.5f, 15.8f, 8, 14, 12, 14);
                path.cubicTo(16, 14, 19.5f, 15.8f, 19.5f, 20.5f);
                c.drawPath(path, paint);
                break;
            case TRASH:
                line(c, 4, 7, 20, 7);
                line(c, 9.5f, 4, 14.5f, 4);
                path.reset();
                path.moveTo(6, 7);
                path.lineTo(7, 20.5f);
                path.lineTo(17, 20.5f);
                path.lineTo(18, 7);
                c.drawPath(path, paint);
                line(c, 10, 11, 10, 17);
                line(c, 14, 11, 14, 17);
                break;
            case EDIT:
                path.reset();
                path.moveTo(4, 20);
                path.lineTo(4.6f, 15.4f);
                path.lineTo(15.6f, 4.4f);
                path.lineTo(19.6f, 8.4f);
                path.lineTo(8.6f, 19.4f);
                path.close();
                c.drawPath(path, paint);
                line(c, 13.4f, 6.6f, 17.4f, 10.6f);
                break;
            case DOWNLOAD:
                line(c, 12, 3.5f, 12, 15);
                line(c, 6.5f, 9.5f, 12, 15);
                line(c, 17.5f, 9.5f, 12, 15);
                path.reset();
                path.moveTo(4.5f, 17);
                path.lineTo(4.5f, 20.5f);
                path.lineTo(19.5f, 20.5f);
                path.lineTo(19.5f, 17);
                c.drawPath(path, paint);
                break;
            case KEY:
                circle(c, 8, 12, 4);
                line(c, 12, 12, 21, 12);
                line(c, 17.5f, 12, 17.5f, 15);
                line(c, 20.5f, 12, 20.5f, 14.4f);
                break;
            case SPARKLE:
                path.reset();
                path.moveTo(12, 2.6f);
                path.lineTo(14.2f, 9.8f);
                path.lineTo(21.4f, 12);
                path.lineTo(14.2f, 14.2f);
                path.lineTo(12, 21.4f);
                path.lineTo(9.8f, 14.2f);
                path.lineTo(2.6f, 12);
                path.lineTo(9.8f, 9.8f);
                path.close();
                c.drawPath(path, paint);
                break;
            case THUMB_UP:
                path.reset();
                path.moveTo(7, 20.5f);
                path.lineTo(7, 11);
                path.lineTo(9.8f, 11);
                path.lineTo(12.8f, 4.4f);
                path.cubicTo(13.2f, 3.5f, 14.8f, 3.5f, 15.2f, 4.8f);
                path.lineTo(14.4f, 10);
                path.lineTo(19.4f, 10);
                path.cubicTo(20.6f, 10, 21.4f, 11, 21.1f, 12.2f);
                path.lineTo(19.7f, 18.5f);
                path.cubicTo(19.5f, 19.4f, 18.7f, 20.5f, 17.8f, 20.5f);
                path.close();
                c.drawPath(path, paint);
                break;
            case THUMB_DOWN:
                c.save();
                c.translate(0, 24);
                c.scale(1, -1);
                drawGlyph(c, Glyph.THUMB_UP);
                c.restore();
                break;
            case MORE:
                dot(c, 5.2f, 12, 1.7f);
                dot(c, 12, 12, 1.7f);
                dot(c, 18.8f, 12, 1.7f);
                break;
            case BOOK:
                path.reset();
                path.moveTo(4, 5);
                path.cubicTo(7, 3, 10, 4, 12, 6);
                path.cubicTo(14, 4, 17, 3, 20, 5);
                path.lineTo(20, 19);
                path.cubicTo(17, 17, 14, 18, 12, 20);
                path.cubicTo(10, 18, 7, 17, 4, 19);
                path.close();
                c.drawPath(path, paint);
                line(c, 12, 6, 12, 20);
                break;
            case LINK:
                path.reset();
                path.moveTo(9.5f, 14.5f);
                path.lineTo(14.5f, 9.5f);
                c.drawPath(path, paint);
                path.reset();
                path.moveTo(8, 11);
                path.lineTo(5.8f, 13.2f);
                path.cubicTo(4.1f, 14.9f, 4.1f, 17.6f, 5.8f, 19.3f);
                path.cubicTo(7.5f, 21, 10.2f, 21, 11.9f, 19.3f);
                path.lineTo(13, 18.2f);
                c.drawPath(path, paint);
                path.reset();
                path.moveTo(16, 13);
                path.lineTo(18.2f, 10.8f);
                path.cubicTo(19.9f, 9.1f, 19.9f, 6.4f, 18.2f, 4.7f);
                path.cubicTo(16.5f, 3, 13.8f, 3, 12.1f, 4.7f);
                path.lineTo(11, 5.8f);
                c.drawPath(path, paint);
                break;
            case CLOCK:
                circle(c, 12, 12, 8.6f);
                line(c, 12, 7, 12, 12);
                line(c, 12, 12, 16, 14);
                break;
            case INFO:
                circle(c, 12, 12, 8.6f);
                line(c, 12, 11, 12, 16.5f);
                dot(c, 12, 7.6f, 1.15f);
                break;
            case PIN:
            circle(c, 12, 9.4f, 6f);
            dot(c, 12, 9.4f, 1.7f);
            line(c, 12, 15.4f, 12, 21.2f);
            break;
        case SHIELD:
                path.reset();
                path.moveTo(12, 2.8f);
                path.lineTo(20, 6);
                path.lineTo(20, 12);
                path.cubicTo(20, 17, 16.4f, 20, 12, 21.4f);
                path.cubicTo(7.6f, 20, 4, 17, 4, 12);
                path.lineTo(4, 6);
                path.close();
                c.drawPath(path, paint);
                line(c, 8.4f, 12, 11, 14.6f);
                line(c, 11, 14.6f, 15.8f, 9.4f);
                break;
            case SPEAKER:
                path.reset();
                path.moveTo(4, 9);
                path.lineTo(8, 9);
                path.lineTo(13, 4.5f);
                path.lineTo(13, 19.5f);
                path.lineTo(8, 15);
                path.lineTo(4, 15);
                path.close();
                c.drawPath(path, paint);
                arc(c, 13, 8, 20, 16, -55, 110);
                arc(c, 13, 4.5f, 23, 19.5f, -55, 110);
                break;
            case IMAGE:
                roundRect(c, 3, 5, 21, 19, 2.4f);
                dot(c, 8.4f, 9.6f, 1.4f);
                path.reset();
                path.moveTo(4.5f, 17);
                path.lineTo(9.8f, 11.8f);
                path.lineTo(14, 16);
                path.lineTo(16.8f, 13.2f);
                path.lineTo(19.5f, 16.8f);
                c.drawPath(path, paint);
                break;
            case FILE:
                path.reset();
                path.moveTo(6, 2.8f);
                path.lineTo(14, 2.8f);
                path.lineTo(19, 7.8f);
                path.lineTo(19, 21.2f);
                path.lineTo(6, 21.2f);
                path.close();
                c.drawPath(path, paint);
                line(c, 14, 2.8f, 14, 7.8f);
                line(c, 14, 7.8f, 19, 7.8f);
                line(c, 9, 12, 16, 12);
                line(c, 9, 16, 16, 16);
                break;
            case ARROW_UP_RIGHT:
                line(c, 6, 18, 18, 6);
                line(c, 9, 6, 18, 6);
                line(c, 18, 6, 18, 15);
                break;
            case DOT:
                dot(c, 12, 12, 3.4f);
                break;
            case WAVE:
                line(c, 6, 10, 6, 14);
                line(c, 9.8f, 7, 9.8f, 17);
                line(c, 13.6f, 9.5f, 13.6f, 14.5f);
                line(c, 17.4f, 6, 17.4f, 18);
                break;
            case WARNING:
                path.reset();
                path.moveTo(12, 3);
                path.lineTo(21.5f, 20);
                path.lineTo(2.5f, 20);
                path.close();
                c.drawPath(path, paint);
                line(c, 12, 9, 12, 14);
                dot(c, 12, 17, 1.1f);
                break;
        }
    }

    private void canvasSaveRotate(Canvas c, float degrees) {
        c.save();
        c.rotate(degrees, 12, 12);
    }

    private void canvasRestore(Canvas c) {
        c.restore();
    }
}
