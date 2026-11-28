package com.tidechat.app;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Zero-dependency LaTeX math renderer.
 *
 * <p>A formula is parsed into a small node tree (rows, atoms, fractions, radicals, scripts,
 * scalable fences, matrices, accents). Every node knows how to measure itself for a given
 * text size (width + ascent + descent above/below the baseline) and how to paint itself on a
 * {@link Canvas}. Measurements are cached per text size, because formulas are measured several
 * times per layout pass (width / height / baseline / draw).</p>
 *
 * <p>Parsing never throws: malformed input degrades to literal text, and
 * {@link #parse(String)} returns {@code null} when nothing renderable is left.</p>
 */
public final class MathFormula {
    private final String source;
    private final Node root;

    private MathFormula(String source, Node root) {
        this.source = source;
        this.root = root;
    }

    // ------------------------------------------------------------------------------------
    // Public API
    // ------------------------------------------------------------------------------------

    /** Parses LaTeX. Returns {@code null} when the input has no renderable content. */
    public static MathFormula parse(String latex) {
        try {
            if (latex == null) return null;
            String src = latex.trim();
            if (src.isEmpty()) return null;
            String norm = stripDelimiters(src);
            if (norm.isEmpty()) return null;
            Parser parser = new Parser(norm);
            Node node = parser.parseAll();
            if (node == null || isBlankNode(node, 0)) return null;
            return new MathFormula(src, node);
        } catch (Throwable t) {
            return null;
        }
    }

    /** Heuristic used by the Markdown layer to decide whether {@code $...$} looks like math. */
    public static boolean looksLikeMath(String s) {
        if (s == null) return false;
        String t = s.trim();
        if (t.isEmpty() || t.length() > 400) return false;
        if (t.indexOf('\\') >= 0) return true;
        if (t.indexOf('^') >= 0 || t.indexOf('_') >= 0) return true;
        if (t.indexOf('{') >= 0 || t.indexOf('}') >= 0) return true;
        boolean letters = false;
        boolean digits = false;
        boolean operators = false;
        boolean glyphs = false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (Character.isLetter(c)) {
                letters = true;
                if (isGreek(c)) glyphs = true;
            } else if (Character.isDigit(c)) {
                digits = true;
            } else if (MATH_OPERATORS.indexOf(c) >= 0) {
                operators = true;
            }
            if (isMathGlyph(c)) glyphs = true;
        }
        if (glyphs) return true;
        if (operators) return true;
        if (t.indexOf('/') >= 0 && (letters || digits)) return true;
        if (letters && t.indexOf('(') >= 0 && t.indexOf(')') > 0) return true;
        return false;
    }

    /** Formula width in pixels for the given base text size. */
    public int width(float textSizePx) {
        return Math.max(0, (int) Math.ceil(metrics(textSizePx).w));
    }

    /** Formula height in pixels (ascent + descent) for the given base text size. */
    public int height(float textSizePx) {
        M m = metrics(textSizePx);
        return Math.max(0, (int) Math.ceil(m.a + m.d));
    }

    /** Distance from the top of the formula to its baseline, for the given base text size. */
    public int baseline(float textSizePx) {
        M m = metrics(textSizePx);
        int h = Math.max(0, (int) Math.ceil(m.a + m.d));
        int b = Math.max(0, (int) Math.ceil(m.a));
        return Math.min(b, h);
    }

    /** Draws the formula; {@code baselineY} is the baseline of the surrounding line. */
    public void draw(Canvas canvas, float x, float baselineY, float textSizePx, int color) {
        if (canvas == null || root == null) return;
        float ts = textSizePx > 0.01f ? textSizePx : 12f;
        try {
            root.draw(canvas, x, baselineY, ts, color);
        } catch (Throwable ignored) {
            // A broken glyph must never crash a chat message.
        }
    }

    /** The source text this formula was built from. */
    public String source() {
        return source;
    }

    private M metrics(float textSizePx) {
        float ts = textSizePx > 0.01f ? textSizePx : 12f;
        if (root == null) return new M();
        return root.metrics(ts);
    }

    // ------------------------------------------------------------------------------------
    // Fonts and geometry constants
    // ------------------------------------------------------------------------------------

    private static final int ST_NORMAL = 0;
    private static final int ST_ITALIC = 1;
    private static final int ST_BOLD = 2;
    private static final int ST_BOLD_ITALIC = 3;

    private static final int ALIGN_LEFT = 0;
    private static final int ALIGN_CENTER = 1;
    private static final int ALIGN_RIGHT = 2;

    private static final int D_NONE = 0;
    private static final int D_PAREN_L = 1;
    private static final int D_PAREN_R = 2;
    private static final int D_BRACK_L = 3;
    private static final int D_BRACK_R = 4;
    private static final int D_BRACE_L = 5;
    private static final int D_BRACE_R = 6;
    private static final int D_BAR = 7;
    private static final int D_DBAR = 8;
    private static final int D_ANGLE_L = 9;
    private static final int D_ANGLE_R = 10;
    private static final int D_FLOOR_L = 11;
    private static final int D_FLOOR_R = 12;
    private static final int D_CEIL_L = 13;
    private static final int D_CEIL_R = 14;
    private static final int D_SLASH = 15;

    private static final int ACC_HAT = 1;
    private static final int ACC_VEC = 2;
    private static final int ACC_BAR = 3;
    private static final int ACC_TILDE = 4;
    private static final int ACC_DOT = 5;
    private static final int ACC_DDOT = 6;
    private static final int ACC_OVERLINE = 7;
    private static final int ACC_UNDERLINE = 8;
    private static final int ACC_WIDEHAT = 9;
    private static final int ACC_WIDETILDE = 10;

    private static final float AXIS = 0.26f;

    private static final Typeface[] FACES = new Typeface[4];
    private static final Paint TEXT = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint STROKE = new Paint(Paint.ANTI_ALIAS_FLAG);
    private static final Paint FILL = new Paint(Paint.ANTI_ALIAS_FLAG);

    static {
        FACES[ST_NORMAL] = Typeface.create("serif", Typeface.NORMAL);
        FACES[ST_ITALIC] = Typeface.create("serif", Typeface.ITALIC);
        FACES[ST_BOLD] = Typeface.create("serif", Typeface.BOLD);
        FACES[ST_BOLD_ITALIC] = Typeface.create("serif", Typeface.BOLD_ITALIC);
        TEXT.setTypeface(FACES[ST_NORMAL]);
        STROKE.setStyle(Paint.Style.STROKE);
        STROKE.setStrokeCap(Paint.Cap.ROUND);
        STROKE.setStrokeJoin(Paint.Join.ROUND);
        FILL.setStyle(Paint.Style.FILL);
    }

    private static Typeface face(int style) {
        Typeface f = FACES[style & 3];
        return f == null ? Typeface.SERIF : f;
    }

    private static Paint textPaint(float ts, int style, int color) {
        TEXT.setTypeface(face(style));
        TEXT.setTextSize(ts);
        TEXT.setColor(color);
        return TEXT;
    }

    private static void drawText(Canvas canvas, String s, float x, float y, float ts, int style, int color) {
        if (s == null || s.isEmpty()) return;
        canvas.drawText(s, x, y, textPaint(ts, style, color));
    }

    private static void stroke(Canvas canvas, Path path, float width, int color) {
        STROKE.setColor(color);
        STROKE.setStrokeWidth(Math.max(1f, width));
        canvas.drawPath(path, STROKE);
    }

    private static void line(Canvas canvas, float x1, float y1, float x2, float y2, float width, int color) {
        STROKE.setColor(color);
        STROKE.setStrokeWidth(Math.max(1f, width));
        canvas.drawLine(x1, y1, x2, y2, STROKE);
    }

    private static void fillCircle(Canvas canvas, float cx, float cy, float r, int color) {
        FILL.setColor(color);
        canvas.drawCircle(cx, cy, Math.max(1f, r), FILL);
    }

    // ------------------------------------------------------------------------------------
    // Measurement model
    // ------------------------------------------------------------------------------------

    /** Measured box: width, ascent above baseline, descent below baseline. */
    static final class M {
        float w;
        float a;
        float d;

        float h() {
            return a + d;
        }
    }

    /** Tree depth of a freshly parsed subtree (used to reject runaway fraction nesting). */
    private static int structureDepth(Node n, int guard) {
        if (n == null || guard > MAX_TREE_DEPTH + 2) return 0;
        if (n instanceof FracNode) {
            FracNode f = (FracNode) n;
            return 1 + Math.max(structureDepth(f.num, guard + 1), structureDepth(f.den, guard + 1));
        }
        if (n instanceof RadicalNode) {
            return 1 + structureDepth(((RadicalNode) n).body, guard + 1);
        }
        if (n instanceof AccentNode) {
            return 1 + structureDepth(((AccentNode) n).body, guard + 1);
        }
        if (n instanceof FenceNode) {
            return 1 + structureDepth(((FenceNode) n).inner, guard + 1);
        }
        if (n instanceof ScriptNode) {
            ScriptNode s = (ScriptNode) n;
            return 1 + Math.max(structureDepth(s.base, guard + 1),
                    Math.max(structureDepth(s.sup, guard + 1), structureDepth(s.sub, guard + 1)));
        }
        if (n instanceof RowNode) {
            int best = 0;
            List<Node> items = ((RowNode) n).items;
            for (int k = 0; k < items.size(); k++) {
                int v = structureDepth(items.get(k), guard + 1);
                if (v > best) best = v;
            }
            return best;
        }
        return 0;
    }

    /**
     * How far a node's ink reaches below its own baseline (descenders, and for stacked layouts the
     * space their lower halves take). Used to keep fraction rules clear of tall numerators and
     * denominators. Takes the box that is already measured for the node so it can never re-enter
     * the node that is currently being measured.
     */
    private static float nestedLineHeight(Node n, M measured, float ts) {
        if (n == null || n == EMPTY) return ts * 0.15f;
        M m = measured != null ? measured : n.metrics(ts);
        if (m == null) return ts * 0.15f;
        if (n instanceof DelimNode || n instanceof FenceNode || n instanceof MatrixNode) return m.d;
        return Math.max(m.d, ts * 0.15f);
    }

    /** Text measurement result. */
    static final class TM {
        float w;
        float a;
        float d;
    }

    static TM textMetrics(String s, float ts, int style) {
        TM t = new TM();
        if (s == null || s.isEmpty()) return t;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(face(style));
        p.setTextSize(ts);
        t.w = p.measureText(s);
        Paint.FontMetrics fm = p.getFontMetrics();
        t.a = -fm.ascent;
        t.d = fm.descent;
        if (t.a < 0f) t.a = 0f;
        if (t.d < 0f) t.d = 0f;
        return t;
    }

    // ------------------------------------------------------------------------------------
    // Node tree
    // ------------------------------------------------------------------------------------

    abstract static class Node {
        private M cache;

        /**
         * Cached metrics. The style parameter exists because a shared static paint is reused for
         * measurements; callers that re-entrantly measure with another style simply bypass the cache.
         */
        final M metrics(float ts, int style) {
            M m;
            try {
                m = calc(ts);
            } catch (Throwable t) {
                m = new M();
            }
            if (m == null) m = new M();
            cache = m;
            return m;
        }

        final M metrics(float ts) {
            return metrics(ts, ST_NORMAL);
        }

        abstract M calc(float ts);

        abstract void draw(Canvas canvas, float x, float y, float ts, int color);
    }

    private static final Node EMPTY = new Node() {
        @Override
        M calc(float ts) {
            return new M();
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
        }
    };

    /** Horizontal row of nodes sharing one baseline. */
    static final class RowNode extends Node {
        final List<Node> items;
        private float[] posCache;
        private float posCacheTs = Float.NaN;
        private M rowCache;
        private float rowCacheTs = Float.NaN;

        RowNode(List<Node> items) {
            this.items = items;
        }

        /** X offsets of every item, captured while measuring at {@code _ts} so draw never re-measures. */
        private float[] positions(float ts, M row) {
            if (posCache != null && posCacheTs == ts) return posCache;
            float[] pos = new float[items.size()];
            float x = 0f;
            for (int i = 0; i < items.size(); i++) {
                Node n = items.get(i);
                pos[i] = x;
                x += n.calc(ts).w;
            }
            posCache = pos;
            posCacheTs = ts;
            rowCache = row;
            rowCacheTs = ts;
            return pos;
        }

        @Override
        M calc(float ts) {
            M m = new M();
            float x = 0f;
            for (int i = 0; i < items.size(); i++) {
                M c = items.get(i).calc(ts);
                x += c.w;
                if (c.a > m.a) m.a = c.a;
                if (c.d > m.d) m.d = c.d;
            }
            m.w = Math.max(0f, x);
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            float[] pos = positions(ts, null);
            for (int i = 0; i < items.size(); i++) {
                items.get(i).draw(canvas, x + pos[i], y, ts, color);
            }
        }
    }

    /** A literal run of glyphs with one type style. */
    static final class TextNode extends Node {
        final String text;
        final int style;
        private M nodeCache;
        private float nodeTs = Float.NaN;

        TextNode(String text, int style) {
            this.text = text;
            this.style = style;
        }

        @Override
        M calc(float ts) {
            if (ts == nodeTs && nodeCache != null) return nodeCache;
            M m = new M();
            TM t = textMetrics(text, ts, style);
            m.w = t.w;
            m.a = t.a;
            m.d = t.d;
            nodeTs = ts;
            nodeCache = m;
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            drawText(canvas, text, x, y, ts, style, color);
        }
    }

    /** Explicit horizontal space, in em units (may be negative for \!). */
    static final class SpaceNode extends Node {
        final float em;

        SpaceNode(float em) {
            this.em = em;
        }

        @Override
        M calc(float ts) {
            M m = new M();
            m.w = em * ts;
            if (m.w < -0.25f * ts) m.w = -0.25f * ts;
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
        }
    }

    /** \frac family. */

static final class FracNode extends Node {
        final Node num;
        final Node den;
        final float childScale;

        FracNode(Node num, Node den, float childScale) {
            this.num = num == null ? EMPTY : num;
            this.den = den == null ? EMPTY : den;
            this.childScale = childScale;
        }

        private float childTs(float ts) {
            float v = ts * childScale;
            if (v < 6f) v = 6f;
            // Never larger than the node itself, so metrics cached while measuring stay valid.
            if (v > ts) v = ts;
            return v;
        }

        /**
         * Vertical geometry, all relative to the baseline. Units are absolute distances: ascents are
         * positive downwards, i.e. {@code ruleTop} is negative (above the baseline).
         */
        static final class Layout {
            float numBaseline;   // offset of the numerator's own baseline (negative: above ours)
            float ruleTop;       // top edge of the horizontal rule
            float denBaseline;   // offset of the denominator's baseline (positive: below ours)
            float ruleThickness;
        }

        private Layout layout(float ts, float numAsc, float numDesc, float numBarHang,
                              float denAsc, float denDesc, float denBarHang) {
            float cs = childTs(ts);
            float rule = Math.max(1f, 0.05f * cs);
            float gap = 0.11f * cs;
            Layout l = new Layout();
            l.ruleThickness = rule;
            // Rule y at the math axis by default; pushed down further if the numerator hangs low
            // (descenders and fraction rules nested inside it).
            float axisRuleTop = -AXIS * ts - rule * 0.5f;
            float numInkBottom = -numAsc + numDesc + numBarHang;
            float pushed = numInkBottom + gap;
            l.ruleTop = Math.max(axisRuleTop, pushed);
            // Numerator sits above the rule.
            l.numBaseline = l.ruleTop - gap - numDesc;
            // Denominator hangs below the rule, clear of any bars nested in it.
            float denInkTop = denAsc + denBarHang;
            l.denBaseline = l.ruleTop + rule + gap + denInkTop;
            return l;
        }

        private float childBarHang(Node child, M childMetrics, float cs) {
            if (child == null || child == EMPTY || childMetrics == null) return 0f;
            return Math.max(0f, nestedLineHeight(child, childMetrics, cs) - childMetrics.d);
        }

        @Override
        M calc(float ts) {
            float cs = childTs(ts);
            M nm = num.metrics(cs);
            M dm = den.metrics(cs);
            float numBarHang = childBarHang(num, nm, cs);
            float denBarHang = childBarHang(den, dm, cs);
            Layout l = layout(ts, nm.a, nm.d, numBarHang, dm.a, dm.d, denBarHang);
            M m = new M();
            m.a = -l.numBaseline + nm.a;
            m.d = l.denBaseline + dm.d;
            if (m.d < 0.10f * ts) m.d = 0.10f * ts; // empty / tiny denominator
            m.w = Math.max(Math.max(nm.w, dm.w) + 0.28f * cs, 0.95f * cs);
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            float cs = childTs(ts);
            M nm = num.metrics(cs);
            M dm = den.metrics(cs);
            float numBarHang = childBarHang(num, nm, cs);
            float denBarHang = childBarHang(den, dm, cs);
            Layout l = layout(ts, nm.a, nm.d, numBarHang, dm.a, dm.d, denBarHang);
            float w = metrics(ts).w;
            float nx = x + (w - nm.w) * 0.5f;
            float dx = x + (w - dm.w) * 0.5f;
            num.draw(canvas, nx, y + l.numBaseline, cs, color);
            den.draw(canvas, dx, y + l.denBaseline, cs, color);
            float barY = y + l.ruleTop;
            line(canvas, x + 0.02f * cs, barY, x + w - 0.02f * cs, barY, l.ruleThickness, color);
        }
    }

    /** \sqrt{...} with an optional index. */
    static final class RadicalNode extends Node {
        final Node body;
        final Node index;

        RadicalNode(Node body, Node index) {
            this.body = body == null ? EMPTY : body;
            this.index = index;
        }

        private float indexSize(float ts) {
            return Math.max(6f, ts * 0.55f);
        }

        @Override
        M calc(float ts) {
            M bm = body.metrics(ts);
            float bar = Math.max(1f, 0.055f * ts);
            float gap = 0.09f * ts;
            float idxW = 0f;
            if (index != null) idxW = index.metrics(indexSize(ts)).w * 0.82f;
            float radW = Math.max(0.36f * ts, 0.26f * (bm.a + bm.d + gap + bar));
            float minRadW = 0.36f * ts;
            M m = new M();
            m.a = bm.a + gap + bar;
            m.d = bm.d + 0.08f * ts;
            m.w = idxW + Math.max(radW, minRadW) + bm.w + 0.06f * ts;
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            M bm = body.metrics(ts);
            M m = metrics(ts);
            float bar = Math.max(1f, 0.055f * ts);
            float gap = 0.09f * ts;
            float idxW = 0f;
            if (index != null) idxW = index.metrics(indexSize(ts)).w * 0.82f;
            float radW = Math.max(0.36f * ts, 0.26f * (bm.a + bm.d + gap + bar));
            float topY = y - m.a;
            float bottomY = y + m.d - 0.02f * ts;
            float h = Math.max(1f, bottomY - topY);
            float x0 = x + idxW;
            float barY = topY + bar * 0.5f;
            Path path = new Path();
            path.moveTo(x0 + radW * 0.04f, barY + h * 0.56f);
            path.lineTo(x0 + radW * 0.30f, barY + h * 0.46f);
            path.lineTo(x0 + radW * 0.62f, topY + h * 0.98f);
            path.lineTo(x0 + radW, barY);
            path.lineTo(x0 + radW + bm.w + 0.05f * ts, barY);
            stroke(canvas, path, Math.max(1f, 0.05f * ts), color);
            if (index != null) {
                M im = index.metrics(indexSize(ts));
                index.draw(canvas, x, y - bm.a - gap * 0.4f, indexSize(ts), color);
            }
            body.draw(canvas, x0 + radW + 0.02f * ts, y, ts, color);
        }
    }

    /**
     * A prime mark attached to an atom. Rendered at superscript size just above the base glyph;
     * e.g. the {@code x \to 0} under a {@code \lim}.
     */
    static final class PrimeNode extends Node {
        /** Fraction of the glyph ascent the prime is lifted by above the baseline. */
        private static final float PRIME_LIFT = 0.45f;
        final String marks;

        PrimeNode(String marks) {
            this.marks = marks == null || marks.isEmpty() ? "\u2032" : marks;
        }

        private static float primeSize(float ts) {
            return Math.max(6f, ts * 0.62f);
        }

        @Override
        M calc(float ts) {
            float ps = primeSize(ts);
            TM t = textMetrics(marks, ps, ST_NORMAL);
            M m = new M();
            m.w = t.w;
            // Lift by a fraction of the glyph's own ascent: font independent, always clears the base.
            m.a = t.a * PRIME_LIFT + 0.02f * ts;
            m.d = 0f;
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            M m = metrics(ts);
            drawText(canvas, marks, x, y - m.a, primeSize(ts), ST_NORMAL, color);
        }
    }

    /** Big operator (\\sum, \\int, ...) or limit-bearing function name (\\lim, \\max, ...). */
    static final class OpNode extends Node {
        final String glyph;
        final boolean limits;
        final float scale;

        OpNode(String glyph, boolean limits, float scale) {
            this.glyph = glyph;
            this.limits = limits;
            this.scale = scale;
        }

        private float opSize(float ts) {
            return Math.max(6f, ts * scale);
        }

        @Override
        M calc(float ts) {
            TM t = textMetrics(glyph, opSize(ts), ST_NORMAL);
            M m = new M();
            m.w = t.w;
            m.a = Math.max(t.a, 0.64f * ts);
            m.d = Math.max(t.d, 0.18f * ts);
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            M m = metrics(ts);
            TM t = textMetrics(glyph, opSize(ts), ST_NORMAL);
            float ox = x + Math.max(0f, (m.w - t.w) * 0.5f);
            drawText(canvas, glyph, ox, y, opSize(ts), ST_NORMAL, color);
        }
    }

    /** Base with superscript and/or subscript; honours display-style limits for big operators. */
    static final class ScriptNode extends Node {
        final Node base;
        final Node sup;
        final Node sub;
        final boolean limits;

        ScriptNode(Node base, Node sup, Node sub) {
            this.base = base == null ? EMPTY : base;
            this.sup = sup;
            this.sub = sub;
            this.limits = this.base instanceof OpNode && ((OpNode) this.base).limits
                    && (sup != null || sub != null);
        }

        private static float scriptSize(float ts) {
            return Math.max(6f, ts * 0.68f);
        }

        private static float[] shifts(M bm, M sm, M tm, float ts) {
            float supShift = Math.max(0.40f * ts, Math.min(0.98f * ts, bm.a * 0.40f + 0.16f * ts));
            float subShift = Math.max(0.18f * ts, Math.min(0.60f * ts, bm.d * 0.55f + 0.16f * ts));
            if (sm != null && tm != null) {
                float supBottom = -supShift + sm.d;
                float subTop = subShift - tm.a;
                float gap = 0.06f * ts;
                if (supBottom > subTop - gap) supShift += supBottom - subTop + gap;
            }
            return new float[]{supShift, subShift};
        }

        @Override
        M calc(float ts) {
            M bm = base.metrics(ts);
            float ss = scriptSize(ts);
            M sm = sup == null ? null : sup.metrics(ss);
            M tm = sub == null ? null : sub.metrics(ss);
            M m = new M();
            if (limits) {
                float gap = 0.10f * ts;
                m.a = bm.a + (sm != null ? sm.h() + gap : 0f);
                m.d = bm.d + (tm != null ? tm.h() + gap : 0f);
                float w = bm.w;
                if (sm != null && sm.w > w) w = sm.w;
                if (tm != null && tm.w > w) w = tm.w;
                m.w = w + 0.08f * ts;
                return m;
            }
            float[] sh = shifts(bm, sm, tm, ts);
            float supShift = sh[0];
            float subShift = sh[1];
            // A fraction base pushes its rule down; raise the superscript/script clear of it.
            float[] extra = fractionClearance(ts, bm);
            if (sm != null) supShift += extra[0];
            if (tm != null) subShift += extra[1];
            m.a = bm.a;
            m.d = bm.d;
            if (sm != null) m.a = Math.max(m.a, supShift + sm.a);
            if (tm != null) m.d = Math.max(m.d, subShift + tm.d);
            float kw = Math.max(sm == null ? 0f : sm.w, tm == null ? 0f : tm.w);
            m.w = bm.w + kw * 0.92f + 0.02f * ts;
            return m;
        }

        /**
         * Extra vertical distance the scripts need so a script operating on a fraction does not sit
         * on top of the fraction bar or the denominator.
         *
         * @return {extraSupLift, extraSubDrop} (positive: further up / further down)
         */
        private float[] fractionClearance(float ts, M baseMetrics) {
            if (!(base instanceof FracNode) || baseMetrics == null) return new float[]{0f, 0f};
            // The fraction bar sits near the top of its own box, so a superscript would overlap it:
            // lift the superscript above the bar and drop the subscript below the denominator.
            float supLift = 0f;
            float subDrop = Math.max(0f, baseMetrics.d);
            return new float[]{supLift, subDrop};
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            M bm = base.metrics(ts);
            M m = metrics(ts);
            float ss = scriptSize(ts);
            M sm = sup == null ? null : sup.metrics(ss);
            M tm = sub == null ? null : sub.metrics(ss);
            if (limits) {
                float gap = 0.10f * ts;
                base.draw(canvas, x + (m.w - bm.w) * 0.5f, y, ts, color);
                if (sm != null) {
                    sup.draw(canvas, x + (m.w - sm.w) * 0.5f, y - bm.a - gap - sm.d, ss, color);
                }
                if (tm != null) {
                    sub.draw(canvas, x + (m.w - tm.w) * 0.5f, y + bm.d + gap + tm.a, ss, color);
                }
                return;
            }
            base.draw(canvas, x, y, ts, color);
            float[] sh = shifts(bm, sm, tm, ts);
            float[] extra = fractionClearance(ts, bm);
            float cx = x + bm.w * 0.97f;
            if (sup != null) sup.draw(canvas, cx, y - (sh[0] + extra[0]), ss, color);
            if (sub != null) sub.draw(canvas, cx, y + (sh[1] + extra[1]), ss, color);
        }
    }

    /** A plain delimiter used as an atom, e.g. the parenthesis in {@code f(x)}. */
    static final class DelimNode extends Node {
        final int kind;
        final float factor;

        DelimNode(int kind) {
            this(kind, 1f);
        }

        DelimNode(int kind, float factor) {
            this.kind = kind;
            this.factor = factor;
        }

        @Override
        M calc(float ts) {
            float h = 1.16f * ts * factor;
            float w = delimWidth(kind, h, ts);
            M m = new M();
            m.w = w;
            m.a = h * 0.70f;
            m.d = h - m.a;
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            M m = metrics(ts);
            drawDelim(canvas, kind, x, y - m.a, m.w, m.a + m.d, ts, color);
        }
    }

    /** \\left ... \\right pair, sized to the enclosed content. */
    static final class FenceNode extends Node {
        final Node inner;
        final int open;
        final int close;

        FenceNode(Node inner, int open, int close) {
            this.inner = inner == null ? EMPTY : inner;
            this.open = open;
            this.close = close;
        }

        @Override
        M calc(float ts) {
            M im = inner.metrics(ts);
            float baseH = 1.16f * ts;
            float pad = 0.055f * ts;
            M m = new M();
            m.a = Math.max(baseH * 0.70f, im.a + pad);
            m.d = Math.max(baseH * 0.30f, im.d + pad);
            float h = m.a + m.d;
            float ow = delimWidth(open, h, ts);
            float cw = delimWidth(close, h, ts);
            m.w = ow + cw + im.w + (ow > 0f ? 0.08f * ts : 0f) + (cw > 0f ? 0.08f * ts : 0f);
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            M m = metrics(ts);
            float h = m.a + m.d;
            float top = y - m.a;
            float ow = delimWidth(open, h, ts);
            float cw = delimWidth(close, h, ts);
            float innerX = x + ow + (ow > 0f ? 0.08f * ts : 0f);
            if (open != D_NONE) drawDelim(canvas, open, x, top, ow, h, ts, color);
            if (close != D_NONE) drawDelim(canvas, close, x + m.w - cw, top, cw, h, ts, color);
            inner.draw(canvas, innerX, y, ts, color);
        }
    }

    /** \\hat, \\vec, \\bar, \\overline, \\underline, ... */
    static final class AccentNode extends Node {
        final int kind;
        final Node body;

        AccentNode(int kind, Node body) {
            this.kind = kind;
            this.body = body == null ? EMPTY : body;
        }

        private float accentHeight(float ts) {
            switch (kind) {
                case ACC_HAT:
                case ACC_WIDEHAT:
                    return 0.20f * ts;
                case ACC_VEC:
                    return 0.24f * ts;
                case ACC_BAR:
                case ACC_OVERLINE:
                    return 0.09f * ts;
                case ACC_TILDE:
                case ACC_WIDETILDE:
                    return 0.18f * ts;
                case ACC_DOT:
                case ACC_DDOT:
                    return 0.14f * ts;
                default:
                    return 0.12f * ts;
            }
        }

        @Override
        M calc(float ts) {
            M bm = body.metrics(ts);
            float ah = accentHeight(ts);
            M m = new M();
            m.w = bm.w;
            if (kind == ACC_UNDERLINE) {
                m.a = bm.a;
                m.d = bm.d + ah + 0.10f * ts;
            } else {
                m.a = bm.a + ah + 0.05f * ts;
                m.d = bm.d;
            }
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            M bm = body.metrics(ts);
            M m = metrics(ts);
            body.draw(canvas, x, y, ts, color);
            float cx = x + bm.w * 0.5f;
            float sw = Math.max(1f, 0.052f * ts);
            float bottom = y - (m.a - bm.a) - 0.045f * ts;
            float top = y - m.a;
            float ah = accentHeight(ts);
            switch (kind) {
                case ACC_HAT: {
                    float hw = Math.min(Math.max(0.30f * ts, bm.w * 0.55f), Math.max(0.30f * ts, bm.w));
                    float base = bottom - ah;
                    Path p = new Path();
                    p.moveTo(cx - hw * 0.5f, base + ah);
                    p.lineTo(cx, base);
                    p.lineTo(cx + hw * 0.5f, base + ah);
                    stroke(canvas, p, sw, color);
                    break;
                }
                case ACC_WIDEHAT: {
                    float hw = Math.max(0.30f * ts, bm.w);
                    float base = bottom - ah;
                    Path p = new Path();
                    p.moveTo(cx - hw * 0.5f, base + ah);
                    p.lineTo(cx, base);
                    p.lineTo(cx + hw * 0.5f, base + ah);
                    stroke(canvas, p, sw, color);
                    break;
                }
                case ACC_VEC: {
                    float aw = Math.min(Math.max(0.36f * ts, bm.w * 0.9f), Math.max(0.40f * ts, bm.w));
                    float shaftY = bottom - ah * 0.60f;
                    float headH = ah * 0.50f;
                    line(canvas, cx - aw * 0.5f, shaftY, cx + aw * 0.5f - aw * 0.10f, shaftY, sw, color);
                    Path head = new Path();
                    head.moveTo(cx + aw * 0.5f, shaftY);
                    head.lineTo(cx + aw * 0.5f - aw * 0.24f, shaftY - headH);
                    head.lineTo(cx + aw * 0.5f - aw * 0.24f, shaftY + headH);
                    head.close();
                    FILL.setColor(color);
                    canvas.drawPath(head, FILL);
                    break;
                }
                case ACC_BAR: {
                    float bw = Math.min(Math.max(0.34f * ts, bm.w * 0.72f), Math.max(0.36f * ts, bm.w));
                    float barY = top + Math.max(0.04f * ts, bottom - ah);
                    line(canvas, cx - bw * 0.5f, barY, cx + bw * 0.5f, barY, sw, color);
                    break;
                }
                case ACC_OVERLINE: {
                    float barY = top + Math.max(0.035f * ts, (bottom + 0.045f * ts - ah) - top);
                    line(canvas, x, barY, x + bm.w, barY, sw, color);
                    break;
                }
                case ACC_TILDE:
                case ACC_WIDETILDE: {
                    float tw = kind == ACC_WIDETILDE
                            ? Math.max(0.34f * ts, bm.w)
                            : Math.min(Math.max(0.32f * ts, bm.w * 0.8f), Math.max(0.34f * ts, bm.w));
                    float th = ah * 0.55f;
                    float ty = top + ah * 0.62f;
                    Path p = new Path();
                    p.moveTo(cx - tw * 0.5f, ty + th);
                    p.cubicTo(cx - tw * 0.30f, ty - th, cx - tw * 0.12f, ty - th, cx, ty + th * 0.3f);
                    p.cubicTo(cx + tw * 0.12f, ty + th * 1.6f, cx + tw * 0.30f, ty + th * 1.6f, cx + tw * 0.5f, ty + th * 0.5f);
                    stroke(canvas, p, sw, color);
                    break;
                }
                case ACC_DOT: {
                    fillCircle(canvas, cx, top + ah * 0.55f, Math.max(1f, 0.048f * ts), color);
                    break;
                }
                case ACC_DDOT: {
                    fillCircle(canvas, cx - 0.12f * ts, top + ah * 0.55f, Math.max(1f, 0.045f * ts), color);
                    fillCircle(canvas, cx + 0.12f * ts, top + ah * 0.55f, Math.max(1f, 0.045f * ts), color);
                    break;
                }
                case ACC_UNDERLINE: {
                    float uy = y + bm.d + 0.09f * ts;
                    line(canvas, x, uy, x + bm.w, uy, sw, color);
                    break;
                }
                default:
                    break;
            }
        }
    }

    /** Matrix-like environment: matrix / pmatrix / cases / aligned / ... */
    static final class MatrixNode extends Node {
        final List<List<Node>> rows;
        final int open;
        final int close;
        final int[] align;
        final float colGapEm;

        MatrixNode(List<List<Node>> rows, int open, int close, int[] align, float colGapEm) {
            this.rows = rows;
            this.open = open;
            this.close = close;
            this.align = align;
            this.colGapEm = colGapEm;
        }

        static final class Layout {
            float[] colW;
            float[] rowA;
            float[] rowD;
            float totalW;
            float totalH;
            int cols;
            float gapX;
            float gapY;
        }

        Layout layout(float ts) {
            Layout l = new Layout();
            int nRows = rows.size();
            int cols = 1;
            for (int r = 0; r < nRows; r++) {
                int size = rows.get(r).size();
                if (size > cols) cols = size;
            }
            l.cols = cols;
            l.gapX = colGapEm * ts;
            l.gapY = 0.30f * ts;
            l.colW = new float[cols];
            l.rowA = new float[nRows];
            l.rowD = new float[nRows];
            for (int r = 0; r < nRows; r++) {
                List<Node> row = rows.get(r);
                for (int c = 0; c < row.size() && c < cols; c++) {
                    Node cell = row.get(c);
                    if (cell == null) continue;
                    M cm = cell.metrics(ts);
                    if (cm.w > l.colW[c]) l.colW[c] = cm.w;
                    if (cm.a > l.rowA[r]) l.rowA[r] = cm.a;
                    if (cm.d > l.rowD[r]) l.rowD[r] = cm.d;
                }
            }
            l.totalW = 0f;
            for (int c = 0; c < cols; c++) {
                l.totalW += l.colW[c];
                if (c > 0) l.totalW += l.gapX;
            }
            l.totalH = 0f;
            for (int r = 0; r < nRows; r++) {
                l.totalH += l.rowA[r] + l.rowD[r];
                if (r > 0) l.totalH += l.gapY;
            }
            return l;
        }

        @Override
        M calc(float ts) {
            Layout l = layout(ts);
            M m = new M();
            m.a = l.totalH * 0.5f + AXIS * ts;
            m.d = Math.max(l.totalH - m.a, 0.10f * ts);
            float oh = delimWidth(open, l.totalH, ts);
            float ch = delimWidth(close, l.totalH, ts);
            m.w = oh + ch + l.totalW
                    + (oh > 0f ? 0.08f * ts : 0f)
                    + (ch > 0f ? 0.08f * ts : 0f);
            return m;
        }

        @Override
        void draw(Canvas canvas, float x, float y, float ts, int color) {
            Layout l = layout(ts);
            M m = metrics(ts);
            float top = y - m.a;
            float oh = delimWidth(open, l.totalH, ts);
            float ch = delimWidth(close, l.totalH, ts);
            float cx = x + oh + (oh > 0f ? 0.08f * ts : 0f);
            float cy = top;
            for (int r = 0; r < rows.size(); r++) {
                List<Node> row = rows.get(r);
                float rowBase = cy + l.rowA[r];
                float colX = cx;
                for (int c = 0; c < l.cols; c++) {
                    if (c < row.size()) {
                        Node cell = row.get(c);
                        if (cell != null) {
                            M cm = cell.metrics(ts);
                            int al = align != null && c < align.length ? align[c] : ALIGN_CENTER;
                            float ox = colX;
                            if (al == ALIGN_RIGHT) {
                                ox = colX + l.colW[c] - cm.w;
                            } else if (al == ALIGN_CENTER) {
                                ox = colX + (l.colW[c] - cm.w) * 0.5f;
                            }
                            cell.draw(canvas, ox, rowBase, ts, color);
                        }
                    }
                    colX += l.colW[c] + l.gapX;
                }
                cy += l.rowA[r] + l.rowD[r] + l.gapY;
            }
            if (open != D_NONE) drawDelim(canvas, open, x, top, oh, l.totalH, ts, color);
            if (close != D_NONE) drawDelim(canvas, close, x + m.w - ch, top, ch, l.totalH, ts, color);
        }
    }

    // ------------------------------------------------------------------------------------
    // Delimiter geometry
    // ------------------------------------------------------------------------------------

    private static float delimWidth(int kind, float h, float ts) {
        switch (kind) {
            case D_NONE:
                return 0f;
            case D_BAR:
                return Math.max(ts * 0.075f, 1.6f);
            case D_DBAR:
                return Math.max(ts * 0.19f, 3.4f);
            case D_ANGLE_L:
            case D_ANGLE_R:
                return Math.max(ts * 0.34f, h * 0.30f);
            case D_BRACK_L:
            case D_BRACK_R:
            case D_FLOOR_L:
            case D_FLOOR_R:
            case D_CEIL_L:
            case D_CEIL_R:
                return Math.max(ts * 0.25f, h * 0.17f);
            case D_SLASH:
                return Math.max(ts * 0.34f, h * 0.26f);
            default:
                return Math.max(ts * 0.30f, h * 0.21f);
        }
    }

    private static float delimStroke(float h, float ts) {
        float sw = Math.max(1.05f, ts * 0.052f);
        if (h > ts * 2.4f) sw *= 1.12f;
        if (h > ts * 5f) sw *= 1.10f;
        return sw;
    }

    private static void drawDelim(Canvas canvas, int kind, float x, float top, float w, float h, float ts, int color) {
        if (kind == D_NONE || w <= 0.01f || h <= 0.01f) return;
        float sw = delimStroke(h, ts);
        float mid = top + h * 0.5f;
        Path path = new Path();
        switch (kind) {
            case D_PAREN_L:
                path.moveTo(x + w, top + sw * 0.6f);
                path.cubicTo(x + w * 0.16f, top + h * 0.26f, x + w * 0.16f, top + h * 0.74f,
                        x + w, top + h - sw * 0.6f);
                break;
            case D_PAREN_R:
                path.moveTo(x, top + sw * 0.6f);
                path.cubicTo(x + w * 0.84f, top + h * 0.26f, x + w * 0.84f, top + h * 0.74f,
                        x, top + h - sw * 0.6f);
                break;
            case D_BRACK_L:
                path.moveTo(x + w, top + sw * 0.5f);
                path.lineTo(x + sw * 0.5f, top + sw * 0.5f);
                path.lineTo(x + sw * 0.5f, top + h - sw * 0.5f);
                path.lineTo(x + w, top + h - sw * 0.5f);
                break;
            case D_BRACK_R:
                path.moveTo(x, top + sw * 0.5f);
                path.lineTo(x + w - sw * 0.5f, top + sw * 0.5f);
                path.lineTo(x + w - sw * 0.5f, top + h - sw * 0.5f);
                path.lineTo(x, top + h - sw * 0.5f);
                break;
            case D_BRACE_L: {
                float stem = x + w * 0.58f;
                path.moveTo(x + w, top);
                path.cubicTo(x + w * 0.36f, top, stem, top + h * 0.09f, stem, top + h * 0.22f);
                path.lineTo(stem, top + h * 0.40f);
                path.cubicTo(stem, top + h * 0.465f, x + w * 0.30f, mid, x, mid);
                path.cubicTo(x + w * 0.30f, mid, stem, top + h * 0.535f, stem, top + h * 0.60f);
                path.lineTo(stem, top + h * 0.78f);
                path.cubicTo(stem, top + h * 0.91f, x + w * 0.36f, top + h, x + w, top + h);
                break;
            }
            case D_BRACE_R: {
                float stem = x + w * 0.42f;
                path.moveTo(x, top);
                path.cubicTo(x + w * 0.64f, top, stem, top + h * 0.09f, stem, top + h * 0.22f);
                path.lineTo(stem, top + h * 0.40f);
                path.cubicTo(stem, top + h * 0.465f, x + w * 0.70f, mid, x + w, mid);
                path.cubicTo(x + w * 0.70f, mid, stem, top + h * 0.535f, stem, top + h * 0.60f);
                path.lineTo(stem, top + h * 0.78f);
                path.cubicTo(stem, top + h * 0.91f, x + w * 0.64f, top + h, x, top + h);
                break;
            }
            case D_BAR:
                line(canvas, x + w * 0.5f, top, x + w * 0.5f, top + h, Math.max(1.1f, ts * 0.055f), color);
                return;
            case D_DBAR:
                line(canvas, x + w * 0.28f, top, x + w * 0.28f, top + h, Math.max(1f, ts * 0.05f), color);
                line(canvas, x + w * 0.72f, top, x + w * 0.72f, top + h, Math.max(1f, ts * 0.05f), color);
                return;
            case D_ANGLE_L:
                path.moveTo(x + w, top);
                path.lineTo(x, mid);
                path.lineTo(x + w, top + h);
                break;
            case D_ANGLE_R:
                path.moveTo(x, top);
                path.lineTo(x + w, mid);
                path.lineTo(x, top + h);
                break;
            case D_FLOOR_L:
                path.moveTo(x + sw * 0.5f, top);
                path.lineTo(x + sw * 0.5f, top + h);
                path.lineTo(x + w, top + h);
                break;
            case D_FLOOR_R:
                path.moveTo(x + w - sw * 0.5f, top);
                path.lineTo(x + w - sw * 0.5f, top + h);
                path.lineTo(x, top + h);
                break;
            case D_CEIL_L:
                path.moveTo(x + w, top);
                path.lineTo(x + sw * 0.5f, top);
                path.lineTo(x + sw * 0.5f, top + h);
                break;
            case D_CEIL_R:
                path.moveTo(x, top);
                path.lineTo(x + w - sw * 0.5f, top);
                path.lineTo(x + w - sw * 0.5f, top + h);
                break;
            case D_SLASH:
                path.moveTo(x, top + h);
                path.lineTo(x + w, top);
                break;
            default:
                return;
        }
        stroke(canvas, path, sw, color);
    }

    // ------------------------------------------------------------------------------------
    // Symbol / command tables
    // ------------------------------------------------------------------------------------

    private static final Map<String, String> GREEK = new HashMap<>();
    private static final Map<String, String> SYMBOLS = new HashMap<>();
    private static final Map<String, String> FUNCTIONS = new HashMap<>();
    private static final Map<String, String> BIG_OPS = new HashMap<>();
    private static final Map<String, Integer> FENCES = new HashMap<>();
    private static final Set<String> LIMIT_FUNCS = new HashSet<>();
    private static final Set<String> LIMIT_OPS = new HashSet<>();

    private static void put(Map<String, String> map, String key, String value) {
        map.put(key, value);
    }

    private static void greek(String name, String glyph) {
        GREEK.put(name, glyph);
    }

    private static void sym(String name, String glyph) {
        SYMBOLS.put(name, glyph);
    }

    private static void fn(String name) {
        FUNCTIONS.put(name, name);
    }

    private static void fn(String name, String glyph) {
        FUNCTIONS.put(name, glyph);
    }

    private static void fence(String name, int kind) {
        FENCES.put(name, kind);
    }

    static {
        // Lower case Greek.
        greek("alpha", "\u03b1");
        greek("beta", "\u03b2");
        greek("gamma", "\u03b3");
        greek("delta", "\u03b4");
        greek("epsilon", "\u03f5");
        greek("varepsilon", "\u03b5");
        greek("zeta", "\u03b6");
        greek("eta", "\u03b7");
        greek("theta", "\u03b8");
        greek("vartheta", "\u03d1");
        greek("iota", "\u03b9");
        greek("kappa", "\u03ba");
        greek("varkappa", "\u03f0");
        greek("lambda", "\u03bb");
        greek("mu", "\u03bc");
        greek("nu", "\u03bd");
        greek("xi", "\u03be");
        greek("omicron", "\u03bf");
        greek("pi", "\u03c0");
        greek("varpi", "\u03d6");
        greek("rho", "\u03c1");
        greek("varrho", "\u03f1");
        greek("sigma", "\u03c3");
        greek("varsigma", "\u03c2");
        greek("tau", "\u03c4");
        greek("upsilon", "\u03c5");
        greek("phi", "\u03d5");
        greek("varphi", "\u03c6");
        greek("chi", "\u03c7");
        greek("psi", "\u03c8");
        greek("omega", "\u03c9");
        greek("digamma", "\u03dd");

        // Upper case Greek.
        greek("Gamma", "\u0393");
        greek("Delta", "\u0394");
        greek("Theta", "\u0398");
        greek("Lambda", "\u039b");
        greek("Xi", "\u039e");
        greek("Pi", "\u03a0");
        greek("Sigma", "\u03a3");
        greek("Upsilon", "\u03a5");
        greek("Phi", "\u03a6");
        greek("Psi", "\u03a8");
        greek("Omega", "\u03a9");

        // Relations.
        sym("leq", "\u2264");
        sym("le", "\u2264");
        sym("geq", "\u2265");
        sym("ge", "\u2265");
        sym("neq", "\u2260");
        sym("ne", "\u2260");
        sym("approx", "\u2248");
        sym("equiv", "\u2261");
        sym("sim", "\u223c");
        sym("simeq", "\u2243");
        sym("cong", "\u2245");
        sym("propto", "\u221d");
        sym("ll", "\u226a");
        sym("gg", "\u226b");
        sym("prec", "\u227a");
        sym("succ", "\u227b");
        sym("in", "\u2208");
        sym("notin", "\u2209");
        sym("ni", "\u220b");
        sym("subset", "\u2282");
        sym("supset", "\u2283");
        sym("subseteq", "\u2286");
        sym("supseteq", "\u2287");
        sym("subsetneq", "\u228a");
        sym("supsetneq", "\u228b");
        sym("perp", "\u22a5");
        sym("parallel", "\u2225");
        sym("mid", "\u2223");
        sym("nmid", "\u2224");
        sym("mapsto", "\u21a6");
        sym("iff", "\u21d4");
        sym("implies", "\u21d2");
        sym("impliedby", "\u21d0");

        // Arrows.
        sym("to", "\u2192");
        sym("rightarrow", "\u2192");
        sym("leftarrow", "\u2190");
        sym("Rightarrow", "\u21d2");
        sym("Leftarrow", "\u21d0");
        sym("Leftrightarrow", "\u21d4");
        sym("leftrightarrow", "\u2194");
        sym("longrightarrow", "\u27f6");
        sym("longleftarrow", "\u27f5");
        sym("Longleftrightarrow", "\u27fa");
        sym("uparrow", "\u2191");
        sym("downarrow", "\u2193");
        sym("updownarrow", "\u2195");
        sym("nearrow", "\u2197");
        sym("searrow", "\u2198");
        sym("hookrightarrow", "\u21aa");
        sym("rightarrownothing", "\u2192");

        // Operators and operators-as-symbols.
        sym("times", "\u00d7");
        sym("cdot", "\u00b7");
        sym("div", "\u00f7");
        sym("pm", "\u00b1");
        sym("mp", "\u2213");
        sym("ast", "\u2217");
        sym("star", "\u22c6");
        sym("bullet", "\u2022");
        sym("circ", "\u2218");
        sym("degree", "\u00b0");
        sym("oplus", "\u2295");
        sym("ominus", "\u2296");
        sym("otimes", "\u2297");
        sym("oslash", "\u2298");
        sym("odot", "\u2299");
        sym("setminus", "\u2216");
        sym("cup", "\u222a");
        sym("cap", "\u2229");
        sym("uplus", "\u228e");
        sym("sqcup", "\u2294");
        sym("sqcap", "\u2293");
        sym("wedge", "\u2227");
        sym("land", "\u2227");
        sym("vee", "\u2228");
        sym("lor", "\u2228");
        sym("neg", "\u00ac");
        sym("lnot", "\u00ac");
        sym("forall", "\u2200");
        sym("exists", "\u2203");
        sym("nexists", "\u2204");
        sym("emptyset", "\u2205");
        sym("varnothing", "\u2205");
        sym("angle", "\u2220");
        sym("triangle", "\u25b3");
        sym("square", "\u25a1");
        sym("infty", "\u221e");
        sym("partial", "\u2202");
        sym("nabla", "\u2207");
        sym("hbar", "\u210f");
        sym("ell", "\u2113");
        sym("aleph", "\u2135");
        sym("Re", "\u211c");
        sym("Im", "\u2111");
        sym("wp", "\u2118");
        sym("prime", "\u2032");
        sym("therefore", "\u2234");
        sym("because", "\u2235");
        sym("ldots", "\u2026");
        sym("dots", "\u2026");
        sym("cdots", "\u22ef");
        sym("vdots", "\u22ee");
        sym("ddots", "\u22f1");
        sym("colon", ":");
        sym("surd", "\u221a");

        // Function names (upright, no limits).
        fn("sin");
        fn("cos");
        fn("tan");
        fn("cot");
        fn("sec");
        fn("csc");
        fn("arcsin");
        fn("arccos");
        fn("arctan");
        fn("sinh");
        fn("cosh");
        fn("tanh");
        fn("coth");
        fn("log");
        fn("ln");
        fn("lg");
        fn("exp");
        fn("bmod", "mod");
        fn("pmod", "mod");
        fn("arg");
        fn("dim");
        fn("ker");
        fn("hom");
        fn("deg");
        fn("coth", "coth");

        // Function names rendered with limits above/below.
        LIMIT_FUNCS.add("lim");
        LIMIT_FUNCS.add("liminf");
        LIMIT_FUNCS.add("limsup");
        LIMIT_FUNCS.add("max");
        LIMIT_FUNCS.add("min");
        LIMIT_FUNCS.add("sup");
        LIMIT_FUNCS.add("inf");
        LIMIT_FUNCS.add("det");
        LIMIT_FUNCS.add("gcd");
        LIMIT_FUNCS.add("Pr");

        // Big operators.
        put(BIG_OPS, "sum", "\u2211");
        put(BIG_OPS, "prod", "\u220f");
        put(BIG_OPS, "coprod", "\u2210");
        put(BIG_OPS, "int", "\u222b");
        put(BIG_OPS, "iint", "\u222c");
        put(BIG_OPS, "iiint", "\u222d");
        put(BIG_OPS, "oint", "\u222e");
        put(BIG_OPS, "oiint", "\u222f");
        put(BIG_OPS, "bigcup", "\u22c3");
        put(BIG_OPS, "bigcap", "\u22c2");
        put(BIG_OPS, "bigvee", "\u22c1");
        put(BIG_OPS, "bigwedge", "\u22c0");
        put(BIG_OPS, "bigoplus", "\u2a01");
        put(BIG_OPS, "bigotimes", "\u2a02");
        put(BIG_OPS, "bigodot", "\u2a00");
        put(BIG_OPS, "biguplus", "\u2a04");

        LIMIT_OPS.add("sum");
        LIMIT_OPS.add("prod");
        LIMIT_OPS.add("coprod");
        LIMIT_OPS.add("bigcup");
        LIMIT_OPS.add("bigcap");
        LIMIT_OPS.add("bigvee");
        LIMIT_OPS.add("bigwedge");
        LIMIT_OPS.add("bigoplus");
        LIMIT_OPS.add("bigotimes");
        LIMIT_OPS.add("bigodot");
        LIMIT_OPS.add("biguplus");

        // Delimiter-shaped commands.
        fence("langle", D_ANGLE_L);
        fence("rangle", D_ANGLE_R);
        fence("lfloor", D_FLOOR_L);
        fence("rfloor", D_FLOOR_R);
        fence("lceil", D_CEIL_L);
        fence("rceil", D_CEIL_R);
        fence("lvert", D_BAR);
        fence("rvert", D_BAR);
        fence("vert", D_BAR);
        fence("lVert", D_DBAR);
        fence("rVert", D_DBAR);
        fence("Vert", D_DBAR);
        fence("lbrace", D_BRACE_L);
        fence("rbrace", D_BRACE_R);
        fence("backslash", D_SLASH);
    }

    // ------------------------------------------------------------------------------------
    // Parser
    // ------------------------------------------------------------------------------------

    private static final int K_ORD = 0;
    private static final int K_OP = 1;
    private static final int K_BIN = 2;
    private static final int K_REL = 3;
    private static final int K_OPEN = 4;
    private static final int K_CLOSE = 5;
    private static final int K_PUNCT = 6;
    private static final int K_FUNC = 7;
    private static final int K_INNER = 8;

    /** Maximum tree depth that a fraction may introduce by shrinking its children. */
    private static final int MAX_TREE_DEPTH = 12;

    /** Hard nesting limit, low enough that every node's measure/draw recursion stays shallow. */
    private static final int MAX_DEPTH = 40;

    /** Total parser steps allowed; guards against exponential backtracking on hostile input. */
    private static final int MAX_STEPS = 60000;

    private static final int STOP_RBRACE = 1;
    private static final int STOP_AMP = 2;
    private static final int STOP_BREAK = 4;
    private static final int STOP_END = 8;
    private static final int STOP_RIGHT = 16;
    private static final int STOP_BRACKET = 32;

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isGreek(char c) {
        return (c >= 0x0391 && c <= 0x03c9) || c == 0x03d1 || c == 0x03d5 || c == 0x03d6
                || c == 0x03f0 || c == 0x03f1 || c == 0x03f5;
    }

    private static boolean isMathGlyph(char c) {
        switch (c) {
            case '\u2211': case '\u220f': case '\u2210': case '\u222b': case '\u222c':
            case '\u222d': case '\u222e': case '\u221e': case '\u2202': case '\u2207':
            case '\u221a': case '\u00b1': case '\u00d7': case '\u00f7': case '\u2264':
            case '\u2265': case '\u2260': case '\u2248': case '\u2261': case '\u221d':
            case '\u2208': case '\u2209': case '\u2282': case '\u2283': case '\u2286':
            case '\u222a': case '\u2229': case '\u2200': case '\u2203': case '\u2220':
            case '\u22a5': case '\u2225': case '\u2192': case '\u2190': case '\u21d2':
            case '\u21d0': case '\u21d4': case '\u2234': case '\u2235': case '\u210f':
            case '\u2113':
                return true;
            default:
                return false;
        }
    }

    private static final String MATH_OPERATORS = "=+<>\u00b1\u00d7\u00f7\u00b7\u2264\u2265\u2260\u2248\u2261\u2208\u2209\u2282\u2283\u222a\u2229\u2192\u2190\u21d2\u21d0\u21d4\u2211\u220f\u222b\u221a\u221e\u2202\u2207";

    static final class Atom {
        final Node node;
        final int kind;

        Atom(Node node, int kind) {
            this.node = node;
            this.kind = kind;
        }
    }

    static Node makeRow(List<Node> items) {
        if (items == null || items.isEmpty()) return EMPTY;
        if (items.size() == 1) return items.get(0);
        return new RowNode(items);
    }

    static Node rowOf(Node a, Node b) {
        if (a == null || a == EMPTY) return b == null ? EMPTY : b;
        if (b == null || b == EMPTY) return a;
        List<Node> items = new ArrayList<>();
        if (a instanceof RowNode) {
            items.addAll(((RowNode) a).items);
        } else {
            items.add(a);
        }
        if (b instanceof RowNode) {
            items.addAll(((RowNode) b).items);
        } else {
            items.add(b);
        }
        return new RowNode(items);
    }

    private static boolean isBlankNode(Node n, int depth) {
        if (n == null || n == EMPTY) return true;
        if (depth > 10) return false;
        if (n instanceof RowNode) {
            List<Node> items = ((RowNode) n).items;
            for (int i = 0; i < items.size(); i++) {
                if (!isBlankNode(items.get(i), depth + 1)) return false;
            }
            return true;
        }
        if (n instanceof TextNode) {
            String s = ((TextNode) n).text;
            return s == null || s.trim().isEmpty();
        }
        return false;
    }

    private static int uprightStyle(int style) {
        return style == ST_BOLD || style == ST_BOLD_ITALIC ? ST_BOLD : ST_NORMAL;
    }

    private static int digitStyle(int style) {
        return uprightStyle(style);
    }

    private static String stripDelimiters(String src) {
        String t = src.trim();
        if (t.length() >= 4) {
            if (t.startsWith("$$") && t.endsWith("$$")) {
                String inner = t.substring(2, t.length() - 2).trim();
                if (!inner.isEmpty()) return inner;
            }
            if (t.startsWith("\\[") && t.endsWith("\\]")) {
                String inner = t.substring(2, t.length() - 2).trim();
                if (!inner.isEmpty()) return inner;
            }
            if (t.startsWith("\\(") && t.endsWith("\\)")) {
                String inner = t.substring(2, t.length() - 2).trim();
                if (!inner.isEmpty()) return inner;
            }
        }
        if (t.length() >= 2 && t.charAt(0) == '$' && t.charAt(t.length() - 1) == '$') {
            String inner = t.substring(1, t.length() - 1).trim();
            if (!inner.isEmpty()) return inner;
        }
        return t;
    }

    static final class Parser {
        private final String s;
        private final int n;
        private int i;
        private int depth;
        private int steps;
        private boolean bailOut;

        Parser(String src) {
            this.s = src == null ? "" : src;
            this.n = this.s.length();
        }

        Node parseAll() {
            Node node = parseRow(0, ST_ITALIC);
            return node == null ? EMPTY : node;
        }

        /** Abandons the rest of the input once the nesting budget is spent. */
        private void bailOut() {
            i = n;
        }

        private void skipSpaces() {
            if (i >= n) return;
            if (bailOut) {
                i = n;
                return;
            }
            while (i < n) {
                char c = s.charAt(i);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\u00a0' || c == '\u3000') {
                    i++;
                } else {
                    break;
                }
            }
        }

        private boolean boundary(int idx) {
            return idx >= n || !isAsciiLetter(s.charAt(idx));
        }

        private boolean startsWithCommand(String name) {
            int len = name.length();
            if (i + 1 + len > n) return false;
            if (s.charAt(i) != '\\') return false;
            if (!s.startsWith(name, i + 1)) return false;
            return boundary(i + 1 + len);
        }

        private void skipOptionalBracket() {
            skipSpaces();
            if (i < n && s.charAt(i) == '[') {
                int close = s.indexOf(']', i + 1);
                if (close > i) i = close + 1;
            }
        }

        // -- rows --------------------------------------------------------------------

        private Node parseRow(int stops, int style) {
            List<Node> items = new ArrayList<>();
            int prev = -1;
            while (true) {
                skipSpaces();
                if (i >= n) break;
                char c = s.charAt(i);
                if (c == '}' && (stops & STOP_RBRACE) != 0) break;
                if (c == ']' && (stops & STOP_BRACKET) != 0) break;
                if (c == '&' && (stops & STOP_AMP) != 0) break;
                if (c == '\\') {
                    if (s.startsWith("\\\\", i)) {
                        if ((stops & STOP_BREAK) != 0) break;
                        i += 2;
                        skipOptionalBracket();
                        if (!items.isEmpty()) items.add(new SpaceNode(0.55f));
                        prev = -1;
                        continue;
                    }
                    if ((stops & STOP_END) != 0 && s.startsWith("\\end", i) && boundary(i + 4)) break;
                    if ((stops & STOP_RIGHT) != 0 && s.startsWith("\\right", i) && boundary(i + 6)) break;
                }
                int before = i;
                Atom atom = parseAtom(style);
                if (atom == null) {
                    if (i == before) i++;
                    continue;
                }
                atom = parseScripts(atom, style);
                if (prev >= 0) {
                    float sp = spaceBetween(prev, atom.kind);
                    if (sp > 0.001f) items.add(new SpaceNode(sp));
                }
                items.add(atom.node);
                prev = atom.kind;
                if (i == before) i++;
            }
            return makeRow(items);
        }

        private Atom parseAtom(int style) {
            if (depth > MAX_DEPTH || bailOut) {
                // Too deep to trust: stop parsing entirely; the caller sees a truncated but valid
                // (shallow) tree, so measuring and drawing stay bounded too.
                i = n;
                return parseCharAtomGuard(style);
            }
            if (++steps > MAX_STEPS) {
                bailOut = true;
                i = n;
                return null;
            }
            depth++;
            try {
                skipSpaces();
                if (i >= n) return null;
                char c = s.charAt(i);
                if (c == '{') {
                    i++;
                    Node inner = parseRow(STOP_RBRACE, style);
                    if (i < n && s.charAt(i) == '}') i++;
                    return new Atom(inner, K_ORD);
                }
                if (c == '\\') return parseCommand(style);
                if (c == '^' || c == '_') {
                    return parseScripts(new Atom(EMPTY, K_ORD), style);
                }
                if (c == '\'') {
                    i++;
                    return new Atom(prime(1), K_ORD);
                }
                return parseCharAtom(style);
            } finally {
                depth--;
            }
        }

        /** Safe degradation when the nesting limit is hit: render the next character as text. */
        private Atom parseCharAtomGuard(int style) {
            if (i >= n) return null;
            char c = s.charAt(i);
            i++;
            return new Atom(new TextNode(String.valueOf(c), ST_NORMAL), K_ORD);
        }

        private Atom parseScripts(Atom base, int style) {
            Node sup = null;
            Node sub = null;
            boolean changed = false;
            while (true) {
                skipSpaces();
                if (i >= n) break;
                // Ignore style/limit modifiers that may sit between base and scripts.
                if (s.charAt(i) == '\\') {
                    if (startsWithCommand("limits") || startsWithCommand("nolimits")
                            || startsWithCommand("displaylimits") || startsWithCommand("displaystyle")
                            || startsWithCommand("textstyle") || startsWithCommand("scriptstyle")
                            || startsWithCommand("scriptscriptstyle")) {
                        i++;
                        while (i < n && isAsciiLetter(s.charAt(i))) i++;
                        continue;
                    }
                }
                char c = s.charAt(i);
                if (c == '\'') {
                    int count = 0;
                    while (i < n && s.charAt(i) == '\'') {
                        i++;
                        count++;
                    }
                    sup = rowOf(sup, new ScriptNode(EMPTY, prime(count), null));
                    changed = true;
                    continue;
                }
                if (c != '^' && c != '_') break;
                i++;
                Node arg = parseScriptArg(style);
                if (c == '^') {
                    sup = rowOf(sup, arg);
                } else {
                    sub = rowOf(sub, arg);
                }
                changed = true;
            }
            if (!changed) return base;
            Node node = attachScripts(base.node, sup, sub);
            int kind = base.kind == K_OP ? K_OP : K_ORD;
            return new Atom(node, kind);
        }

        /** Parses the inside of a plain {@code ( )} or {@code [ ]} pair up to the matching closer. */
        private Node parseFenced(int closeKind) {
            if (depth > MAX_DEPTH) return EMPTY;
            depth++;
            try {
                List<Atom> atoms = new ArrayList<>();
                int prev = -1;
                while (true) {
                    skipSpaces();
                    if (i >= n) break;
                    char ch = s.charAt(i);
                    if (ch == ')' && closeKind == D_PAREN_R) break;
                    if (ch == ']' && closeKind == D_BRACK_R) break;
                    if (ch == '}') break;
                    if (ch == '&' || ch == '^' || ch == '_') break;
                    if (ch == '\\' && (s.startsWith("\\\\", i) || s.startsWith("\\right", i))) break;
                    int before = i;
                    Atom atom = parseAtom(ST_ITALIC);
                    if (atom == null) {
                        if (i == before) i++;
                        continue;
                    }
                    atom = parseScripts(atom, ST_ITALIC);
                    if (!(atom.node instanceof SpaceNode) && prev >= 0) {
                        float sp = spaceBetween(prev, atom.kind);
                        if (sp > 0.001f) atoms.add(new Atom(new SpaceNode(sp), K_ORD));
                    }
                    atoms.add(atom);
                    prev = atom.kind;
                    if (i == before) i++;
                    if (atoms.size() > 260) break;
                }
                for (int a = atoms.size() - 1; a >= 0; a--) {
                    Atom candidate = atoms.get(a);
                    if (candidate.node instanceof ScriptNode) {
                        ScriptNode sc = (ScriptNode) candidate.node;
                        if (sc.sup != null && sc.sub == null && !(sc.base instanceof SpaceNode)) {
                            atoms.remove(a);
                            atoms.add(new Atom(new SpaceNode(0.05f), K_ORD));
                            atoms.add(new Atom(sc.sup, sc.base instanceof OpNode ? K_OP : K_ORD));
                            break;
                        }
                    }
                }
                List<Node> nodes = new ArrayList<>();
                for (int a = 0; a < atoms.size(); a++) nodes.add(atoms.get(a).node);
                return makeRow(nodes);
            } finally {
                depth--;
            }
        }

        private Node parseScriptArg(int style) {
            skipSpaces();
            if (i >= n) return EMPTY;
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Node inner = parseRow(STOP_RBRACE, style);
                if (i < n && s.charAt(i) == '}') i++;
                return inner;
            }
            if (c == '\\') {
                Atom a = parseCommand(style);
                return a == null ? EMPTY : a.node;
            }
            if ((c == '-' || c == '+') && i + 1 < n) {
                char next = s.charAt(i + 1);
                if (isDigit(next) || next == '.' || isAsciiLetter(next) || next == '\\' || next == '(') {
                    i++;
                    Node sign = new TextNode(c == '-' ? "\u2212" : "+", ST_NORMAL);
                    Node rest = parseScriptArg(style);
                    return rowOf(sign, rest);
                }
            }
            if (isDigit(c) || (c == '.' && i + 1 < n && isDigit(s.charAt(i + 1)))) {
                return parseNumber(style).node;
            }
            if (isAsciiLetter(c)) {
                i++;
                return new TextNode(String.valueOf(c), style);
            }
            Atom a = parseCharAtom(style);
            return a == null ? EMPTY : a.node;
        }

        private Atom parseCharAtom(int style) {
            char c = s.charAt(i);
            if (isDigit(c) || (c == '.' && i + 1 < n && isDigit(s.charAt(i + 1)))) {
                return parseNumber(style);
            }
            if (isAsciiLetter(c)) {
                int start = i;
                i++;
                while (i < n) {
                    char d = s.charAt(i);
                    if (isAsciiLetter(d)) {
                        i++;
                    } else {
                        break;
                    }
                }
                return new Atom(new TextNode(s.substring(start, i), style), K_ORD);
            }
            if (isGreek(c)) {
                i++;
                int st = Character.isUpperCase(c) ? uprightStyle(style) : style;
                return new Atom(new TextNode(String.valueOf(c), st), K_ORD);
            }
            if (Character.isLetter(c)) {
                i++;
                return new Atom(new TextNode(String.valueOf(c), ST_NORMAL), K_ORD);
            }
            i++;
            switch (c) {
                case '(':
                    Atom parenFence = new Atom(new FenceNode(parseFenced(D_PAREN_R), D_PAREN_L, D_PAREN_R), K_INNER);
                    if (i < n && s.charAt(i) == ')') i++;
                    return parenFence;
                case ')':
                    return new Atom(new DelimNode(D_PAREN_R), K_CLOSE);
                case '[':
                    Atom bracketFence = new Atom(new FenceNode(parseFenced(D_BRACK_R), D_BRACK_L, D_BRACK_R), K_INNER);
                    if (i < n && s.charAt(i) == ']') i++;
                    return bracketFence;
                case ']':
                    return new Atom(new DelimNode(D_BRACK_R), K_CLOSE);
                case '|':
                    return new Atom(new DelimNode(D_BAR), K_ORD);
                case '/':
                    return new Atom(new TextNode("/", ST_NORMAL), K_ORD);
                case '+':
                    return new Atom(new TextNode("+", ST_NORMAL), K_BIN);
                case '-':
                case '\u2212':
                    return new Atom(new TextNode("\u2212", ST_NORMAL), K_BIN);
                case '*':
                    return new Atom(new TextNode("\u2217", ST_NORMAL), K_BIN);
                case '=':
                    return new Atom(new TextNode("=", ST_NORMAL), K_REL);
                case '<':
                case '>':
                    return new Atom(new TextNode(String.valueOf(c), ST_NORMAL), K_REL);
                case ',':
                    return new Atom(new TextNode(",", ST_NORMAL), K_PUNCT);
                case ';':
                    return new Atom(new TextNode(";", ST_NORMAL), K_PUNCT);
                case ':':
                    return new Atom(new TextNode(":", ST_NORMAL), K_REL);
                case '!':
                    return new Atom(new TextNode("!", ST_NORMAL), K_ORD);
                case '?':
                    return new Atom(new TextNode("?", ST_NORMAL), K_ORD);
                case '~':
                    return new Atom(new SpaceNode(0.33f), K_ORD);
                case '&':
                    return new Atom(new SpaceNode(0.55f), K_ORD);
                case '}':
                    return new Atom(EMPTY, K_ORD);
                default:
                    return new Atom(new TextNode(String.valueOf(c), ST_NORMAL), K_ORD);
            }
        }

        private Atom parseNumber(int style) {
            int start = i;
            i++;
            while (i < n) {
                char d = s.charAt(i);
                if (isDigit(d)) {
                    i++;
                } else if (d == '.' && i + 1 < n && isDigit(s.charAt(i + 1))) {
                    i++;
                } else {
                    break;
                }
            }
            return new Atom(new TextNode(s.substring(start, i), digitStyle(style)), K_ORD);
        }

        private Node attachScripts(Node base, Node sup, Node sub) {
            if (base instanceof ScriptNode) {
                ScriptNode existing = (ScriptNode) base;
                if (!existing.limits
                        && ((existing.sup == null && sup != null) || (existing.sub == null && sub != null))) {
                    Node ns = sup == null ? existing.sup : rowOf(existing.sup, sup);
                    Node nt = sub == null ? existing.sub : rowOf(existing.sub, sub);
                    return new ScriptNode(existing.base, ns, nt);
                }
            }
            return new ScriptNode(base, sup, sub);
        }

        private static Node prime(int count) {
            int n = Math.max(1, Math.min(4, count));
            StringBuilder sb = new StringBuilder();
            for (int k = 0; k < n; k++) sb.append('\u2032');
            return new PrimeNode(sb.toString());
        }

        private static float spaceBetween(int prev, int cur) {
            boolean prevBin = prev == K_BIN;
            boolean curBin = cur == K_BIN;
            if (curBin && (prev == K_OPEN || prev == K_PUNCT || prev == K_REL)) return 0f;
            if (prev == K_REL || cur == K_REL) return 0.28f;
            if (prevBin || curBin) return 0.22f;
            if (prev == K_PUNCT) return 0.17f;
            if (prev == K_OP) return 0.12f;
            if (prev == K_FUNC) return 0.14f;
            if (cur == K_OPEN && (prev == K_OP || prev == K_FUNC)) return 0.10f;
            return 0f;
        }

        // -- commands ----------------------------------------------------------------

        private Atom parseCommand(int style) {
            i++; // backslash
            if (i >= n) return new Atom(new TextNode("\\", ST_NORMAL), K_ORD);
            char ch = s.charAt(i);
            if (isAsciiLetter(ch)) {
                int start = i;
                while (i < n && isAsciiLetter(s.charAt(i))) i++;
                String name = s.substring(start, i);
                return commandByName(name, style);
            }
            i++;
            return escapedChar(ch, style);
        }

        private Atom escapedChar(char ch, int style) {
            switch (ch) {
                case '%':
                    return new Atom(new TextNode("%", ST_NORMAL), K_ORD);
                case '$':
                    return new Atom(new TextNode("$", ST_NORMAL), K_ORD);
                case '&':
                    return new Atom(new TextNode("&", ST_NORMAL), K_ORD);
                case '#':
                    return new Atom(new TextNode("#", ST_NORMAL), K_ORD);
                case '_':
                    return new Atom(new TextNode("_", ST_NORMAL), K_ORD);
                case '{':
                    return new Atom(new DelimNode(D_BRACE_L), K_OPEN);
                case '}':
                    return new Atom(new DelimNode(D_BRACE_R), K_CLOSE);
                case '|':
                    return new Atom(new DelimNode(D_DBAR), K_ORD);
                case ',':
                    return new Atom(new SpaceNode(0.167f), K_ORD);
                case ';':
                    return new Atom(new SpaceNode(0.278f), K_ORD);
                case ':':
                    return new Atom(new SpaceNode(0.222f), K_ORD);
                case '!':
                    return new Atom(new SpaceNode(-0.167f), K_ORD);
                case ' ':
                    return new Atom(new SpaceNode(0.333f), K_ORD);
                case '\\':
                    return new Atom(new SpaceNode(0.30f), K_ORD);
                case '/':
                    return new Atom(EMPTY, K_ORD);
                default:
                    return new Atom(new TextNode(String.valueOf(ch), ST_NORMAL), K_ORD);
            }
        }

        private Atom commandByName(String name, int style) {
            // --- fractions and roots ---
            if (name.equals("frac") || name.equals("dfrac") || name.equals("tfrac") || name.equals("cfrac")) {
                float scale = name.equals("dfrac") ? 0.92f : name.equals("tfrac") ? 0.80f : 0.86f;
                Node num = parseArgNode(style);
                Node den = parseArgNode(style);
                if (scale < 1f && structureDepth(num, 0) > MAX_TREE_DEPTH
                        || scale < 1f && structureDepth(den, 0) > MAX_TREE_DEPTH) {
                    // Runaway nesting would blow up measuring; keep the content inline instead.
                    List<Node> flat = new ArrayList<>();
                    flat.add(num);
                    flat.add(new SpaceNode(0.2f));
                    flat.add(new TextNode("/", ST_NORMAL));
                    flat.add(new SpaceNode(0.2f));
                    flat.add(den);
                    return new Atom(makeRow(flat), K_INNER);
                }
                return new Atom(new FracNode(num, den, scale), K_INNER);
            }
            if (name.equals("binom") || name.equals("dbinom") || name.equals("tbinom")) {
                Node a = parseArgNode(style);
                Node b = parseArgNode(style);
                List<List<Node>> rows = new ArrayList<>();
                List<Node> first = new ArrayList<>();
                first.add(a);
                rows.add(first);
                List<Node> second = new ArrayList<>();
                second.add(b);
                rows.add(second);
                int[] centered = new int[]{ALIGN_CENTER};
                return new Atom(new MatrixNode(rows, D_PAREN_L, D_PAREN_R, centered, 0.55f), K_INNER);
            }
            if (name.equals("sqrt")) {
                skipSpaces();
                Node index = null;
                if (i < n && s.charAt(i) == '[') {
                    i++;
                    index = parseRow(STOP_BRACKET, style);
                    if (i < n && s.charAt(i) == ']') i++;
                }
                Node body = parseArgNode(style);
                return new Atom(new RadicalNode(body, index), K_INNER);
            }
            // --- fences ---
            if (name.equals("left")) {
                return parseLeft(style);
            }
            if (name.equals("right")) {
                readDelimiter();
                return new Atom(EMPTY, K_ORD);
            }
            Integer fenceKind = FENCES.get(name);
            if (fenceKind != null) {
                return new Atom(new DelimNode(fenceKind), fenceKind == D_BRACE_R || fenceKind == D_PAREN_R
                        || fenceKind == D_BRACK_R || fenceKind == D_ANGLE_R || fenceKind == D_FLOOR_R
                        || fenceKind == D_CEIL_R ? K_CLOSE : K_OPEN);
            }
            // --- environments ---
            if (name.equals("begin")) {
                return parseEnvironment(style);
            }
            if (name.equals("end")) {
                readRawGroup();
                return new Atom(EMPTY, K_ORD);
            }
            // --- text and font styles ---
            if (name.equals("text") || name.equals("textrm") || name.equals("mbox")
                    || name.equals("textnormal") || name.equals("textup") || name.equals("hbox")) {
                String raw = readRawGroup();
                return new Atom(new TextNode(raw, ST_NORMAL), K_ORD);
            }
            if (name.equals("textbf")) {
                return new Atom(new TextNode(readRawGroup(), ST_BOLD), K_ORD);
            }
            if (name.equals("textit") || name.equals("emph")) {
                return new Atom(new TextNode(readRawGroup(), ST_ITALIC), K_ORD);
            }
            if (name.equals("mathrm") || name.equals("mathup") || name.equals("textsf")) {
                return new Atom(parseArgNode(ST_NORMAL), K_ORD);
            }
            if (name.equals("mathbf") || name.equals("boldsymbol") || name.equals("bm")
                    || name.equals("pmb")) {
                return new Atom(parseArgNode(ST_BOLD), K_ORD);
            }
            if (name.equals("mathit")) {
                return new Atom(parseArgNode(ST_ITALIC), K_ORD);
            }
            if (name.equals("mathbb") || name.equals("mathcal") || name.equals("mathscr")
                    || name.equals("mathsf") || name.equals("mathtt") || name.equals("mathfrak")) {
                // No blackboard/script fonts in the platform serif face: use upright letters.
                return new Atom(parseArgNode(ST_NORMAL), K_ORD);
            }
            if (name.equals("operatorname") || name.equals("operatorname*") || name.equals("mathop")) {
                String raw = readRawGroup();
                return new Atom(new TextNode(raw.trim(), uprightStyle(style)), K_FUNC);
            }
            // --- accents ---
            if (name.equals("vec") || name.equals("overrightarrow")) {
                return new Atom(new AccentNode(ACC_VEC, parseArgNode(style)), K_ORD);
            }
            if (name.equals("hat") || name.equals("check")) {
                return new Atom(new AccentNode(ACC_HAT, parseArgNode(style)), K_ORD);
            }
            if (name.equals("widehat")) {
                return new Atom(new AccentNode(ACC_WIDEHAT, parseArgNode(style)), K_ORD);
            }
            if (name.equals("bar")) {
                return new Atom(new AccentNode(ACC_BAR, parseArgNode(style)), K_ORD);
            }
            if (name.equals("overline")) {
                return new Atom(new AccentNode(ACC_OVERLINE, parseArgNode(style)), K_ORD);
            }
            if (name.equals("underline")) {
                return new Atom(new AccentNode(ACC_UNDERLINE, parseArgNode(style)), K_ORD);
            }
            if (name.equals("tilde") || name.equals("widetilde")) {
                return new Atom(new AccentNode(name.equals("widetilde") ? ACC_WIDETILDE : ACC_TILDE,
                        parseArgNode(style)), K_ORD);
            }
            if (name.equals("dot")) {
                return new Atom(new AccentNode(ACC_DOT, parseArgNode(style)), K_ORD);
            }
            if (name.equals("ddot")) {
                return new Atom(new AccentNode(ACC_DDOT, parseArgNode(style)), K_ORD);
            }
            // --- spacing ---
            if (name.equals("quad")) return new Atom(new SpaceNode(1.0f), K_ORD);
            if (name.equals("qquad")) return new Atom(new SpaceNode(2.0f), K_ORD);
            if (name.equals("enspace")) return new Atom(new SpaceNode(0.5f), K_ORD);
            if (name.equals("thinspace")) return new Atom(new SpaceNode(0.167f), K_ORD);
            if (name.equals("medspace")) return new Atom(new SpaceNode(0.222f), K_ORD);
            if (name.equals("thickspace")) return new Atom(new SpaceNode(0.278f), K_ORD);
            if (name.equals("negthinspace")) return new Atom(new SpaceNode(-0.167f), K_ORD);
            if (name.equals("hspace") || name.equals("hspace*") || name.equals("kern")
                    || name.equals("mkern") || name.equals("mskip") || name.equals("hskip")) {
                skipHspaceArg();
                return new Atom(new SpaceNode(0.5f), K_ORD);
            }
            // --- delimiters written as commands ---
            if (name.equals("big") || name.equals("Big") || name.equals("bigg") || name.equals("Bigg")
                    || name.equals("bigl") || name.equals("bigr") || name.equals("Bigl")
                    || name.equals("Bigr") || name.equals("biggl") || name.equals("biggr")
                    || name.equals("Biggl") || name.equals("Biggr")) {
                float factor = name.endsWith("gg") ? 2.10f : name.endsWith("g") ? 1.72f
                        : name.equals("Big") || name.startsWith("Big") ? 1.48f : 1.20f;
                int kind = readDelimiter();
                return new Atom(new DelimNode(kind, factor), K_ORD);
            }
            // --- symbols from tables ---
            String greekGlyph = GREEK.get(name);
            if (greekGlyph != null) {
                char g = greekGlyph.charAt(0);
                int st = Character.isUpperCase(g) ? uprightStyle(style) : style;
                return new Atom(new TextNode(greekGlyph, st), K_ORD);
            }
            String fnGlyph = FUNCTIONS.get(name);
            if (fnGlyph != null) {
                return new Atom(new TextNode(fnGlyph, uprightStyle(style)), K_FUNC);
            }
            if (LIMIT_FUNCS.contains(name)) {
                return new Atom(new OpNode(name, true, 1.0f), K_OP);
            }
            String bigGlyph = BIG_OPS.get(name);
            if (bigGlyph != null) {
                boolean limits = LIMIT_OPS.contains(name);
                return new Atom(new OpNode(bigGlyph, limits, limits ? 1.18f : 1.28f), K_OP);
            }
            String symbol = SYMBOLS.get(name);
            if (symbol != null) {
                return new Atom(new TextNode(symbol, uprightStyle(style)), kindOfSymbol(symbol));
            }
            // --- no-ops and swallowed arguments ---
            if (name.equals("displaystyle") || name.equals("textstyle") || name.equals("scriptstyle")
                    || name.equals("scriptscriptstyle") || name.equals("limits")
                    || name.equals("nolimits") || name.equals("displaylimits")
                    || name.equals("nonumber") || name.equals("notag") || name.equals("hline")
                    || name.equals("hdashline") || name.equals("midrule") || name.equals("toprule")
                    || name.equals("bottomrule") || name.equals("mathstrut") || name.equals("strut")) {
                return new Atom(EMPTY, K_ORD);
            }
            if (name.equals("cline") || name.equals("label") || name.equals("tag") || name.equals("ref")
                    || name.equals("color") || name.equals("textcolor") || name.equals("phantom")
                    || name.equals("hphantom") || name.equals("vphantom") || name.equals("boxed")
                    || name.equals("fbox") || name.equals("colorbox")) {
                readRawGroup();
                return new Atom(EMPTY, K_ORD);
            }
            if (name.equals("not")) {
                return new Atom(EMPTY, K_ORD);
            }
            // --- safe degradation: show the unknown control sequence as text ---
            return new Atom(new TextNode("\\" + name, uprightStyle(style)), K_FUNC);
        }

        private int kindOfSymbol(String symbol) {
            if (symbol == null || symbol.isEmpty()) return K_ORD;
            char c = symbol.charAt(0);
            switch (c) {
                case '=': case '<': case '>': case '\u2264': case '\u2265': case '\u2260':
                case '\u2248': case '\u2261': case '\u223c': case '\u2243': case '\u2245':
                case '\u221d': case '\u226a': case '\u226b': case '\u227a': case '\u227b':
                case '\u2208': case '\u2209': case '\u220b': case '\u2282': case '\u2283':
                case '\u2286': case '\u2287': case '\u228a': case '\u228b': case '\u22a5':
                case '\u2225': case '\u2223': case '\u2224': case '\u21a6': case '\u21d4':
                case '\u21d2': case '\u21d0': case '\u2192': case '\u2190': case '\u2194':
                case '\u27f6': case '\u27f5': case '\u27fa': case '\u2191': case '\u2193':
                case '\u2195': case '\u2197': case '\u2198': case '\u21aa':
                    return K_REL;
                case '\u00d7': case '\u00b7': case '\u00f7': case '\u00b1': case '\u2213':
                case '\u2217': case '\u22c6': case '\u2218': case '\u2295': case '\u2296':
                case '\u2297': case '\u2298': case '\u2299': case '\u2216': case '\u222a':
                case '\u2229': case '\u228e': case '\u2294': case '\u2293': case '\u2227':
                case '\u2228':
                    return K_BIN;
                default:
                    return K_ORD;
            }
        }

        private void skipHspaceArg() {
            int save = i;
            skipSpaces();
            if (i < n && s.charAt(i) == '{') {
                readRawGroup();
                return;
            }
            i = save;
            while (i < n) {
                char c = s.charAt(i);
                if (isDigit(c) || c == '.' || c == '-' || c == '+' || isAsciiLetter(c)) {
                    i++;
                } else {
                    break;
                }
            }
        }

        private Atom parseLeft(int style) {
            int open = readDelimiter();
            Node inner = parseRow(STOP_RIGHT, style);
            int close = D_NONE;
            skipSpaces();
            if (i < n && s.charAt(i) == '\\' && s.startsWith("\\right", i) && boundary(i + 6)) {
                i += 6;
                close = readDelimiter();
            }
            return new Atom(new FenceNode(inner, open, close), K_INNER);
        }

        private int readDelimiter() {
            skipSpaces();
            if (i >= n) return D_NONE;
            char c = s.charAt(i);
            if (c == '\\') {
                i++;
                if (i >= n) return D_NONE;
                if (isAsciiLetter(s.charAt(i))) {
                    int start = i;
                    while (i < n && isAsciiLetter(s.charAt(i))) i++;
                    String name = s.substring(start, i);
                    if (name.equals("{")) return D_BRACE_L;
                    if (name.equals("}")) return D_BRACE_R;
                    if (name.equals("|")) return D_DBAR;
                    if (name.equals("vert") || name.equals("lvert") || name.equals("rvert")) return D_BAR;
                    if (name.equals("Vert") || name.equals("lVert") || name.equals("rVert")) return D_DBAR;
                    if (name.equals("langle")) return D_ANGLE_L;
                    if (name.equals("rangle")) return D_ANGLE_R;
                    if (name.equals("lfloor")) return D_FLOOR_L;
                    if (name.equals("rfloor")) return D_FLOOR_R;
                    if (name.equals("lceil")) return D_CEIL_L;
                    if (name.equals("rceil")) return D_CEIL_R;
                    if (name.equals("backslash")) return D_SLASH;
                    if (name.equals("lbrace")) return D_BRACE_L;
                    if (name.equals("rbrace")) return D_BRACE_R;
                    return D_NONE;
                }
                char e = s.charAt(i);
                i++;
                if (e == '|') return D_DBAR;
                if (e == '{') return D_BRACE_L;
                if (e == '}') return D_BRACE_R;
                return delimChar(e);
            }
            i++;
            return delimChar(c);
        }

        private static int delimChar(char c) {
            switch (c) {
                case '(':
                    return D_PAREN_L;
                case ')':
                    return D_PAREN_R;
                case '[':
                    return D_BRACK_L;
                case ']':
                    return D_BRACK_R;
                case '{':
                    return D_BRACE_L;
                case '}':
                    return D_BRACE_R;
                case '|':
                    return D_BAR;
                case '/':
                    return D_SLASH;
                default:
                    return D_NONE;
            }
        }

        // -- environments ------------------------------------------------------------

        private int[] parseAlignSpec(String spec) {
            if (spec == null || spec.isEmpty()) return null;
            StringBuilder clean = new StringBuilder();
            for (int k = 0; k < spec.length(); k++) {
                char c = spec.charAt(k);
                if (c == 'l' || c == 'c' || c == 'r') clean.append(c);
            }
            if (clean.length() == 0) return null;
            int[] al = new int[clean.length()];
            for (int k = 0; k < clean.length(); k++) {
                char c = clean.charAt(k);
                al[k] = c == 'l' ? ALIGN_LEFT : c == 'r' ? ALIGN_RIGHT : ALIGN_CENTER;
            }
            return al;
        }

        private Atom parseEnvironment(int style) {
            String env = readRawGroup();
            if (env == null) env = "";
            env = env.trim();
            if (env.endsWith("*")) env = env.substring(0, env.length() - 1);
            skipSpaces();
            if (i < n && s.charAt(i) == '[') {
                int close = s.indexOf(']', i);
                if (close > i) i = close + 1;
            }
            int[] alignSpec = null;
            if (env.equals("array") || env.equals("alignedat") || env.equals("alignat")) {
                skipSpaces();
                if (i < n && s.charAt(i) == '{') {
                    alignSpec = parseAlignSpec(readRawGroup());
                }
            }
            List<List<Node>> rows = new ArrayList<>();
            List<Node> current = new ArrayList<>();
            while (true) {
                Node cell = parseRow(STOP_AMP | STOP_BREAK | STOP_END, style);
                current.add(cell);
                skipSpaces();
                if (i >= n) break;
                if (s.charAt(i) == '&') {
                    i++;
                    continue;
                }
                if (s.startsWith("\\\\", i)) {
                    i += 2;
                    skipOptionalBracket();
                    rows.add(current);
                    current = new ArrayList<>();
                    continue;
                }
                if (s.startsWith("\\end", i) && boundary(i + 4)) {
                    i += 4;
                    readRawGroup();
                    break;
                }
                break;
            }
            if (!current.isEmpty()) rows.add(current);
            for (int r = 0; r < rows.size(); r++) {
                List<Node> row = rows.get(r);
                while (!row.isEmpty() && isBlankNode(row.get(row.size() - 1), 0)) {
                    row.remove(row.size() - 1);
                }
            }
            List<List<Node>> kept = new ArrayList<>();
            for (int r = 0; r < rows.size(); r++) {
                List<Node> row = rows.get(r);
                boolean blank = true;
                for (int c = 0; c < row.size(); c++) {
                    if (!isBlankNode(row.get(c), 0)) {
                        blank = false;
                        break;
                    }
                }
                if (!blank) kept.add(row);
            }
            if (kept.isEmpty()) return new Atom(EMPTY, K_ORD);
            int open = D_NONE;
            int close = D_NONE;
            if (env.equals("pmatrix")) {
                open = D_PAREN_L;
                close = D_PAREN_R;
            } else if (env.equals("bmatrix")) {
                open = D_BRACK_L;
                close = D_BRACK_R;
            } else if (env.equals("Bmatrix")) {
                open = D_BRACE_L;
                close = D_BRACE_R;
            } else if (env.equals("vmatrix")) {
                open = D_BAR;
                close = D_BAR;
            } else if (env.equals("Vmatrix")) {
                open = D_DBAR;
                close = D_DBAR;
            } else if (env.equals("cases")) {
                open = D_BRACE_L;
            } else if (env.equals("rcases")) {
                close = D_BRACE_R;
            }
            int cols = 1;
            for (int r = 0; r < kept.size(); r++) {
                int size = kept.get(r).size();
                if (size > cols) cols = size;
            }
            int[] align = new int[cols];
            boolean alternate = env.equals("aligned") || env.equals("align") || env.equals("alignedat")
                    || env.equals("alignat") || env.equals("split") || env.equals("eqnarray")
                    || env.equals("gathered") || env.equals("gather") || env.equals("multline");
            if (env.equals("cases") || env.equals("rcases") || env.equals("dcases")) {
                for (int k = 0; k < cols; k++) align[k] = ALIGN_LEFT;
            } else if (alignSpec != null) {
                for (int k = 0; k < cols; k++) {
                    align[k] = k < alignSpec.length ? alignSpec[k] : ALIGN_CENTER;
                }
            } else if (alternate) {
                for (int k = 0; k < cols; k++) {
                    align[k] = cols == 1 ? ALIGN_CENTER : (k % 2 == 0 ? ALIGN_RIGHT : ALIGN_LEFT);
                }
            } else {
                for (int k = 0; k < cols; k++) align[k] = ALIGN_CENTER;
            }
            float gap = (env.equals("cases") || env.equals("rcases") || env.equals("dcases")) ? 0.90f : 0.55f;
            return new Atom(new MatrixNode(kept, open, close, align, gap), K_INNER);
        }

        // -- arguments and raw text ---------------------------------------------------

        private Node parseArgNode(int style) {
            skipSpaces();
            if (i >= n) return EMPTY;
            char c = s.charAt(i);
            if (c == '{') {
                i++;
                Node inner = parseRow(STOP_RBRACE, style);
                if (i < n && s.charAt(i) == '}') i++;
                return inner;
            }
            if (c == '\\') {
                Atom a = parseCommand(style);
                return a == null ? EMPTY : a.node;
            }
            if (isAsciiLetter(c)) {
                i++;
                return new TextNode(String.valueOf(c), style);
            }
            if (isDigit(c) || (c == '.' && i + 1 < n && isDigit(s.charAt(i + 1)))) {
                return parseNumber(style).node;
            }
            Atom a = parseCharAtom(style);
            return a == null ? EMPTY : a.node;
        }

        private String readRawGroup() {
            skipSpaces();
            if (i >= n) return "";
            if (s.charAt(i) != '{') {
                if (s.charAt(i) == '\\') {
                    int start = i;
                    i++;
                    while (i < n && isAsciiLetter(s.charAt(i))) i++;
                    return s.substring(start, i);
                }
                char c = s.charAt(i);
                i++;
                return String.valueOf(c);
            }
            i++; // consume '{'
            int level = 1;
            StringBuilder sb = new StringBuilder();
            while (i < n) {
                char c = s.charAt(i);
                if (c == '\\' && i + 1 < n) {
                    char next = s.charAt(i + 1);
                    if (next == '{' || next == '}' || next == '%' || next == '$' || next == '&'
                            || next == '#' || next == '_' || next == '\\') {
                        sb.append(next);
                        i += 2;
                    } else {
                        sb.append(c).append(next);
                        i += 2;
                    }
                    continue;
                }
                if (c == '{') {
                    level++;
                    sb.append(c);
                    i++;
                    continue;
                }
                if (c == '}') {
                    level--;
                    i++;
                    if (level == 0) break;
                    sb.append(c);
                    continue;
                }
                sb.append(c);
                i++;
            }
            return sb.toString();
        }
    }
}
