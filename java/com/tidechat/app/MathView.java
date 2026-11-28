package com.tidechat.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;

/**
 * A transparent, self-measuring view that paints one LaTeX formula.
 *
 * <p>The view is intended for block ("display") math inside a chat bubble: the bubble supplies the
 * background, this view only draws the formula centred in its bounds. When the formula is wider
 * than the available width it is scaled down uniformly so a long line is always fully visible on a
 * phone.</p>
 */
public final class MathView extends View {
    private final Context context;
    private final Palette palette;
    private final Paint fallbackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private String latex;
    private MathFormula formula;
    private float textSizePx;

    public MathView(Context c, Palette p) {
        super(c);
        context = c;
        palette = p;
        textSizePx = Ui.sp(c, Ui.textSize(c, 16f));
        fallbackPaint.setAntiAlias(true);
        fallbackPaint.setTypeface(android.graphics.Typeface.create("serif", android.graphics.Typeface.NORMAL));
        fallbackPaint.setTextSize(textSizePx);
        setPadding(Ui.dp(c, 2f), Ui.dp(c, 3f), Ui.dp(c, 2f), Ui.dp(c, 3f));
        setBackground(null);
    }

    public void setLatex(String latex) {
        this.latex = latex;
        String trimmed = latex == null ? "" : latex.trim();
        this.formula = trimmed.isEmpty() ? null : MathFormula.parse(trimmed);
        requestLayout();
        invalidate();
    }

    /** Current LaTeX source (may be null). */
    public String latex() {
        return latex;
    }

    /** Parsed formula, or null when the source is empty / unparsable. */
    public MathFormula formula() {
        return formula;
    }

    /** Base formula font size in pixels. */
    public float textSizePx() {
        return textSizePx;
    }

    /** Changes the base formula font size from a sp value, honouring the app font scale. */
    public void setTextSizeSp(float sp) {
        if (sp <= 0f) return;
        textSizePx = Ui.sp(context, Ui.textSize(context, sp));
        fallbackPaint.setTextSize(textSizePx);
        requestLayout();
        invalidate();
    }

    /** Colour used for the formula (theme text colour). */
    public int formulaColor() {
        return palette == null ? 0xFF000000 : palette.text;
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int desiredWidth;
        int desiredHeight;
        if (formula != null) {
            desiredWidth = formula.width(textSizePx);
            desiredHeight = formula.height(textSizePx);
        } else {
            String raw = latex == null ? "" : latex;
            desiredWidth = (int) Math.ceil(fallbackPaint.measureText(raw));
            Paint.FontMetrics fm = fallbackPaint.getFontMetrics();
            desiredHeight = (int) Math.ceil(-fm.ascent + fm.descent);
        }
        desiredWidth = Math.max(0, desiredWidth) + getPaddingLeft() + getPaddingRight();
        desiredHeight = Math.max(0, desiredHeight) + getPaddingTop() + getPaddingBottom();
        setMeasuredDimension(resolveSize(desiredWidth, widthMeasureSpec),
                resolveSize(desiredHeight, heightMeasureSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (canvas == null) return;
        int color = formulaColor();
        float availW = getWidth() - getPaddingLeft() - getPaddingRight();
        float availH = getHeight() - getPaddingTop() - getPaddingBottom();
        if (availW <= 0f || availH <= 0f) return;
        if (formula == null) {
            String raw = latex == null ? "" : latex;
            if (raw.isEmpty()) return;
            float rawW = fallbackPaint.measureText(raw);
            float scale = rawW > availW && rawW > 0f ? availW / rawW : 1f;
            Paint.FontMetrics fm = fallbackPaint.getFontMetrics();
            float rawH = -fm.ascent + fm.descent;
            canvas.save();
            canvas.translate(getPaddingLeft() + (availW - rawW * scale) * 0.5f,
                    getPaddingTop() + (availH - rawH * scale) * 0.5f);
            if (scale < 0.999f) canvas.scale(scale, scale);
            fallbackPaint.setColor(color);
            canvas.drawText(raw, 0f, -fm.ascent, fallbackPaint);
            canvas.restore();
            return;
        }
        float fw = formula.width(textSizePx);
        float fh = formula.height(textSizePx);
        float base = formula.baseline(textSizePx);
        if (fw <= 0f || fh <= 0f) return;
        float scale = 1f;
        if (fw > availW) scale = availW / fw;
        if (fh * scale > availH) {
            float byHeight = availH / fh;
            if (byHeight < scale) scale = byHeight;
        }
        if (scale <= 0.01f) return;
        canvas.save();
        canvas.translate(getPaddingLeft() + (availW - fw * scale) * 0.5f,
                getPaddingTop() + (availH - fh * scale) * 0.5f);
        if (scale < 0.999f) canvas.scale(scale, scale);
        formula.draw(canvas, 0f, base, textSizePx, color);
        canvas.restore();
    }
}