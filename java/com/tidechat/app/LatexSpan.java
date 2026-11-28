package com.tidechat.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.style.ReplacementSpan;

/**
 * Draws a LaTeX formula inline inside a {@link android.text.Spannable} (a TextView line).
 *
 * <p>The span reports the real formula box to the text layout, so line height grows to fit
 * fractions, matrices and limits. If the formula cannot be parsed the raw LaTeX is drawn with the
 * surrounding paint, so the text never disappears.</p>
 */
public final class LatexSpan extends ReplacementSpan {
    private final String latex;
    private final float textSizePx;
    private final int color;

    private MathFormula formula;
    private boolean parsed;

    /**
     * @param latex      LaTeX source, with or without surrounding {@code $}.
     * @param textSizePx base font size of the formula in pixels (usually the TextView text size).
     * @param color      paint colour for the formula.
     */
    public LatexSpan(String latex, float textSizePx, int color) {
        this.latex = latex == null ? "" : latex;
        this.textSizePx = textSizePx > 0f ? textSizePx : 16f;
        this.color = color;
    }

    private MathFormula formula() {
        if (!parsed) {
            parsed = true;
            formula = MathFormula.parse(latex);
        }
        return formula;
    }

    /** The LaTeX source of this span. */
    public String latex() {
        return latex;
    }

    /** The base font size, in pixels. */
    public float textSizePx() {
        return textSizePx;
    }

    /**
     * Lets the text of the enclosing TextView grow (extra line spacing) so the formula box fits the
     * line. Does not change the surrounding colour or typeface, which the TextView already sets.
     */
    @Override
    public void updateDrawState(android.text.TextPaint ds) {
        if (ds == null) return;
        try {
            ds.baselineShift = 0;
            float target = textSizePx * 1.52f;
            if (ds.getTextSize() < target) ds.setTextSize(target);
        } catch (Throwable ignored) {
            // Metrics are advisory only.
        }
    }

    /** Same growth for the measuring pass, so wrapping and line height agree with drawing. */
    @Override
    public void updateMeasureState(android.text.TextPaint ds) {
        updateDrawState(ds);
    }

    @Override
    public int getSize(Paint paint, CharSequence text, int start, int end,
                       Paint.FontMetricsInt fm) {
        MathFormula f = formula();
        try {
            if (f == null) {
                int raw = (int) Math.ceil(measureRaw(paint, text, start, end));
                if (fm != null) {
                    float rawSize = paint == null ? textSizePx : paint.getTextSize();
                    if (paint != null) {
                        Paint.FontMetricsInt pfm = paint.getFontMetricsInt();
                        fm.ascent = pfm.ascent;
                        fm.descent = pfm.descent;
                        fm.top = pfm.top;
                        fm.bottom = pfm.bottom;
                    } else {
                        fm.ascent = (int) -rawSize;
                        fm.descent = (int) (rawSize * 0.25f);
                        fm.top = fm.ascent;
                        fm.bottom = fm.descent;
                    }
                    if (fm.descent <= fm.ascent) fm.descent = fm.ascent + Math.max(1, (int) rawSize);
                }
                return Math.max(0, raw);
            }
            int w = Math.max(1, f.width(textSizePx));
            int h = Math.max(1, f.height(textSizePx));
            int base = f.baseline(textSizePx);
            if (base < 0) base = 0;
            if (base > h) base = h;
            if (fm != null) {
                fm.ascent = -base;
                fm.descent = h - base;
                int pad = Math.max(1, Math.round(textSizePx * 0.08f));
                fm.top = fm.ascent - pad;
                fm.bottom = fm.descent + pad;
                if (fm.descent <= fm.ascent) fm.descent = fm.ascent + h;
            }
            return w;
        } catch (Throwable t) {
            return 0;
        }
    }

    @Override
    public void draw(Canvas canvas, CharSequence text, int start, int end, float x, int top,
                     int y, int bottom, Paint paint) {
        if (canvas == null) return;
        try {
            MathFormula f = formula();
            if (f == null) {
                if (paint != null && text != null) {
                    canvas.drawText(text, start, end, x, y, paint);
                }
                return;
            }
            f.draw(canvas, x, y, textSizePx, color);
        } catch (Throwable ignored) {
            // Never let a rendering problem break a chat message.
        }
    }

    private static float measureRaw(Paint paint, CharSequence text, int start, int end) {
        if (paint == null || text == null) return 0f;
        if (start < 0) start = 0;
        if (end > text.length()) end = text.length();
        if (end <= start) return 0f;
        return paint.measureText(text, start, end);
    }
}