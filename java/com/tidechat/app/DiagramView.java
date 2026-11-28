package com.tidechat.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.DisplayMetrics;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Draws structured diagrams locally (no images assets, no WebView): flowcharts and mind maps
 * come from a small JSON spec or from a Mermaid-style text subset and are laid out with a plain
 * Paint/Canvas pipeline.
 *
 * <p>The view lays itself out once in "design dp" units, reports the height it wants through
 * {@link #contentHeightDp()} / {@link #contentHeightDp(int)} and scales that design to whatever
 * size the parent gives it, so the same layout is used on screen and in
 * {@link #renderBitmap(float)}.</p>
 */
public class DiagramView extends View {

    private static final int SHAPE_RECT = 0;
    private static final int SHAPE_ROUND = 1;
    private static final int SHAPE_STADIUM = 2;
    private static final int SHAPE_DIAMOND = 3;
    private static final int SHAPE_CIRCLE = 4;

    private static final int MAX_NODES = 160;
    private static final int MAX_EDGES = 480;
    private static final float PAD = 16f;
    private static final float MAX_BITMAP_PIXELS = 12000000f;
    /** Mindmap breathing room: sibling subtree bands and depth-column routing gutters. */
    private static final float MIND_VGAP = 12f;
    private static final float MIND_HGAP = 30f;

    private final Palette p;
    private final String kind;
    private final float density;
    private final float scaledDensity;

    private boolean ok;
    private boolean vertical = true;
    private String title = "";
    private float designW = 320f;
    private float designH = 200f;
    private float titleBlock;

    private final List<FNode> fNodes = new ArrayList<>();
    private final List<FEdge> fEdges = new ArrayList<>();
    private final Map<String, Integer> fIndex = new HashMap<>();
    private List<List<Integer>> fLayers = new ArrayList<>();

    private MNode root;
    private int mindCount;
    private final int[] ring = new int[6];

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint linePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final RectF rect = new RectF();

    public DiagramView(Context c, Palette palette, String type, String source) {
        super(c);
        p = palette != null ? palette : Palette.of(c);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        density = dm.density > 0f ? dm.density : 1f;
        scaledDensity = dm.scaledDensity > 0f ? dm.scaledDensity : density;
        String t = type == null ? "" : type.trim();
        kind = "mindmap".equalsIgnoreCase(t) ? "mindmap" : "flowchart";
        float screenDp = dm.widthPixels / density;
        designW = Math.max(240f, Math.min(420f, screenDp - 40f));
        setupPaints();
        buildRing();

        try {
            String src = source == null ? "" : source;
            if ("mindmap".equals(kind)) {
                ok = buildMindmap(src);
            } else {
                ok = buildFlowchart(src);
            }
        } catch (Exception ex) {
            ok = false;
        }
        if (!ok) {
            designH = 0f;
        }
        if (ok) {
            float[] bounds = contentBounds();
            designW = Math.max(designW, bounds[0] + PAD);
            designH = Math.max(designH, bounds[1] + PAD);
        }
        setWillNotDraw(false);
    }

    /** Real painted extent, so a layout that overshoots its nominal box is never clipped. */
    private float[] contentBounds() {
        float[] max = new float[]{0f, 0f};
        if ("mindmap".equals(kind)) {
            collectMindBounds(root, max);
        } else {
            for (FNode n : fNodes) {
                max[0] = Math.max(max[0], n.cx + n.w / 2f);
                max[1] = Math.max(max[1], n.cy + n.h / 2f);
            }
        }
        return max;
    }

    private void collectMindBounds(MNode n, float[] max) {
        if (n == null) return;
        max[0] = Math.max(max[0], n.cx + n.w / 2f);
        max[1] = Math.max(max[1], n.cy + n.h / 2f);
        for (MNode c : n.children) collectMindBounds(c, max);
    }

    // ------------------------------------------------------------ public API

    /** False when the source could not be parsed; callers should fall back to plain text. */
    public boolean isValid() {
        return ok;
    }

    /** Preferred height in dp so the hosting layout can reserve room before drawing. */
    public int contentHeightDp() {
        if (!ok) return 0;
        return Math.max(48, Math.round(designH));
    }

    /**
     * Preferred height in dp when the hosting layout offers {@code availableWidthPx} pixels of width.
     *
     * <p>{@link #onDraw(Canvas)} keeps the design's aspect ratio, so a view narrower than the design
     * width draws a proportionally shorter diagram and leaves the rest of the reserved height blank.
     * This variant shrinks the reported height by the same factor the draw pass will apply, so a
     * caller that sizes the view from its available width reserves just the painted height.</p>
     *
     * @param availableWidthPx width offered by the parent, in physical pixels
     * @return {@code round(designH * min(1, availableWidthPx / (designW * density)))}, at least 120dp
     */
    public int contentHeightDp(int availableWidthPx) {
        if (!ok) return 0;
        float designWidthPx = designW * density;
        float k = designWidthPx > 0f
                ? Math.min(1f, availableWidthPx / designWidthPx)
                : 1f;
        if (!(k > 0f) || Float.isInfinite(k)) k = 0f; // NaN or junk input never inflates the height
        return Math.max(120, Math.round(designH * k));
    }

    /** Off-screen render; {@code scale} = 2 means a 2x bitmap. Returns null on failure. */
    public Bitmap renderBitmap(float scale) {
        if (!ok || !(scale > 0f) || Float.isNaN(scale) || designW <= 0f || designH <= 0f) return null;
        float s = Math.min(scale, 6f);
        float px = designW * density * designH * density;
        if (px * s * s > MAX_BITMAP_PIXELS) {
            s = Math.max(0.5f, (float) Math.sqrt(MAX_BITMAP_PIXELS / Math.max(1f, px)));
        }
        int w = Math.max(1, Math.round(designW * density * s));
        int h = Math.max(1, Math.round(designH * density * s));
        try {
            Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bm);
            canvas.drawColor(p.bg);
            canvas.scale(density * s, density * s);
            drawContent(canvas);
            return bm;
        } catch (Throwable t) {
            return null;
        }
    }

    // -------------------------------------------------------------- painting

    private void setupPaints() {
        textPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        textPaint.setTextAlign(Paint.Align.CENTER);
        titlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titlePaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        labelPaint.setTextAlign(Paint.Align.CENTER);
        linePaint.setStyle(Paint.Style.STROKE);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setStrokeJoin(Paint.Join.ROUND);
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        arrowPaint.setStyle(Paint.Style.FILL);
        bgPaint.setStyle(Paint.Style.FILL);
    }

    private void buildRing() {
        float[] hsv = new float[3];
        Color.colorToHSV(p.accent, hsv);
        float sat = p.dark ? Math.max(0.55f, hsv[1]) : Math.max(0.6f, hsv[1]);
        float val = p.dark ? 0.96f : 0.8f;
        for (int i = 0; i < 6; i++) {
            if (i == 0) {
                ring[0] = p.accent;
                continue;
            }
            float hue = (hsv[0] + i * 58f) % 360f;
            ring[i] = Color.HSVToColor(new float[]{hue, sat, val});
        }
    }

    private float spToDp(float sp) {
        return sp * scaledDensity / density;
    }

    private float titleHeight() {
        if (title == null || title.isEmpty()) return 0f;
        return spToDp(14.5f) * 1.25f + 14f;
    }

    private void drawTitle(Canvas c) {
        if (title == null || title.isEmpty()) return;
        float fs = spToDp(14.5f);
        titlePaint.setTextSize(fs);
        titlePaint.setColor(p.text);
        float maxW = designW - PAD * 2f;
        String shown = ellipsize(titlePaint, title.replace("\n", " "), maxW);
        c.drawText(shown, designW / 2f, PAD + fs * 1.05f, titlePaint);
    }

    private void drawContent(Canvas c) {
        if ("mindmap".equals(kind)) {
            drawMindmap(c);
        } else {
            drawFlowchart(c);
        }
        drawTitle(c);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (!ok || designW <= 0f || designH <= 0f) return;
        float w = getWidth();
        float h = getHeight();
        if (w <= 0f || h <= 0f) return;
        float k = Math.min(w / (designW * density), h / (designH * density));
        if (!(k > 0f) || Float.isInfinite(k)) return;
        float drawnW = designW * density * k;
        canvas.save();
        canvas.translate((w - drawnW) / 2f, 0f);
        canvas.scale(density * k, density * k);
        drawContent(canvas);
        canvas.restore();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int wantW = Math.max(1, Math.round(designW * density));
        int wantH = Math.max(1, Math.round((ok ? designH : 80f) * density));
        setMeasuredDimension(resolveSize(wantW, widthMeasureSpec), resolveSize(wantH, heightMeasureSpec));
    }

    // ------------------------------------------------------------- helpers

    private static int fittingPrefix(Paint paint, String s, float maxWidth) {
        int len = s.length();
        if (len == 0) return 0;
        int lo = 1;
        int hi = len;
        int best = 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (paint.measureText(s, 0, mid) <= maxWidth) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    private static String ellipsize(Paint paint, String s, float maxWidth) {
        if (s == null) return "";
        if (maxWidth <= 0f || paint.measureText(s) <= maxWidth) return s;
        String cut = s;
        while (cut.length() > 0) {
            cut = cut.substring(0, cut.length() - 1);
            String candidate = cut + "\u2026";
            if (paint.measureText(candidate) <= maxWidth) return candidate;
        }
        return "\u2026";
    }

    private static String[] wrapLines(Paint paint, String text, float maxWidth, int maxLines) {
        String src = text == null ? "" : text.replace("\r", "");
        if (src.length() > 240) src = src.substring(0, 240);
        int limit = Math.max(1, maxLines);
        List<String> lines = new ArrayList<>();
        boolean truncated = false;
        String[] paragraphs = src.split("\n", -1);
        for (int pi = 0; pi < paragraphs.length && lines.size() < limit; pi++) {
            String rest = paragraphs[pi].trim();
            if (rest.isEmpty()) {
                if (lines.isEmpty()) lines.add("");
                continue;
            }
            int guard = 0;
            while (!rest.isEmpty() && lines.size() < limit && guard++ < 240) {
                int fit = fittingPrefix(paint, rest, maxWidth);
                if (fit >= rest.length()) {
                    lines.add(rest);
                    rest = "";
                    break;
                }
                int space = rest.lastIndexOf(' ', fit);
                String line;
                if (space > 0) {
                    line = rest.substring(0, space).trim();
                    rest = rest.substring(space + 1).trim();
                } else {
                    line = rest.substring(0, fit).trim();
                    rest = rest.substring(fit).trim();
                }
                if (line.isEmpty()) {
                    int take = Math.min(1, rest.length());
                    line = rest.substring(0, take);
                    rest = rest.substring(take);
                }
                lines.add(line);
            }
            if (!rest.isEmpty() && lines.size() >= limit) truncated = true;
        }
        if (lines.isEmpty()) lines.add("");
        while (lines.size() > limit) lines.remove(lines.size() - 1);
        if (truncated && !lines.isEmpty()) {
            int last = lines.size() - 1;
            lines.set(last, ellipsize(paint, lines.get(last), maxWidth));
        }
        return lines.toArray(new String[0]);
    }

    private void drawLines(Canvas c, Paint paint, String[] lines, float cx, float cy, float lineH) {
        if (lines == null || lines.length == 0) return;
        Paint.FontMetrics fm = paint.getFontMetrics();
        float textH = fm.descent - fm.ascent;
        float total = lines.length * lineH;
        float y = cy - total / 2f + (lineH - textH) / 2f - fm.ascent;
        for (String line : lines) {
            if (line != null && !line.isEmpty()) c.drawText(line, cx, y, paint);
            y += lineH;
        }
    }

    private static String cleanLabel(String raw) {
        String s = raw == null ? "" : raw.trim();
        if (s.length() >= 2) {
            char a = s.charAt(0);
            char b = s.charAt(s.length() - 1);
            if ((a == '"' && b == '"') || (a == '\'' && b == '\'')) {
                s = s.substring(1, s.length() - 1).trim();
            }
        }
        s = s.replace("\\n", "\n")
                .replace("<br />", "\n")
                .replace("<br/>", "\n")
                .replace("<br>", "\n");
        return s.trim();
    }

    /** Removes a surrounding ``` / ~~~ fenced block (models often wrap JSON in one). */
    private static String stripFences(String src) {
        String t = src == null ? "" : src.trim();
        if (!t.startsWith("```") && !t.startsWith("~~~")) return t;
        int nl = t.indexOf('\n');
        if (nl < 0) return t;
        String body = t.substring(nl + 1).trim();
        int cut = Math.max(body.lastIndexOf("```"), body.lastIndexOf("~~~"));
        if (cut >= 0) body = body.substring(0, cut).trim();
        return body;
    }

    private static String stripBullet(String s) {
        String t = s == null ? "" : s.trim();
        while (t.length() > 1 && (t.startsWith("- ") || t.startsWith("* ") || t.startsWith("+ "))) {
            t = t.substring(2).trim();
        }
        if (t.startsWith("**") && t.endsWith("**") && t.length() > 4) {
            t = t.substring(2, t.length() - 2).trim();
        }
        if (t.endsWith(":") && t.length() > 1) t = t.substring(0, t.length() - 1).trim();
        return t;
    }

    // ============================================================== FLOWCHART

    private boolean buildFlowchart(String src) {
        String s = stripFences(src);
        if (s.isEmpty()) return false;
        fNodes.clear();
        fEdges.clear();
        fIndex.clear();
        title = "";
        vertical = true;
        boolean parsed = false;
        if (s.startsWith("{")) parsed = parseFlowJson(s);
        if (!parsed) {
            fNodes.clear();
            fEdges.clear();
            fIndex.clear();
            title = "";
            vertical = true;
            if (!parseMermaid(s)) return false;
        }
        if (fNodes.isEmpty()) return false;
        layoutFlowchart();
        return true;
    }

    private boolean parseFlowJson(String src) {
        try {
            JSONObject o = new JSONObject(src);
            if (!o.has("nodes") && !o.has("edges")) return false;
            String t = o.optString("title", "");
            title = cleanLabel(t);
            String dir = o.optString("direction", "TD");
            vertical = !"LR".equalsIgnoreCase(dir.trim());
            JSONArray ns = o.optJSONArray("nodes");
            if (ns != null) {
                for (int i = 0; i < ns.length() && fNodes.size() < MAX_NODES; i++) {
                    JSONObject n = ns.optJSONObject(i);
                    if (n == null) continue;
                    String id = n.optString("id", "").trim();
                    if (id.isEmpty()) id = "n" + i;
                    if (fIndex.containsKey(id)) continue;
                    String label = cleanLabel(n.optString("label", ""));
                    if (label.isEmpty()) label = id;
                    int shape = shapeOf(n.optString("shape", "rect"));
                    int idx = fNodes.size();
                    fNodes.add(new FNode(id, label, shape));
                    fIndex.put(id, idx);
                }
            }
            JSONArray es = o.optJSONArray("edges");
            if (es != null) {
                for (int i = 0; i < es.length() && fEdges.size() < MAX_EDGES; i++) {
                    JSONObject e = es.optJSONObject(i);
                    if (e == null) continue;
                    String from = e.optString("from", "").trim();
                    String to = e.optString("to", "").trim();
                    if (from.isEmpty() || to.isEmpty()) continue;
                    int fi = nodeIndex(from);
                    int ti = nodeIndex(to);
                    if (fi < 0 || ti < 0) continue;
                    String label = cleanLabel(e.optString("label", ""));
                    fEdges.add(new FEdge(fi, ti, label, e.optBoolean("dashed", false)));
                }
            }
            return !fNodes.isEmpty();
        } catch (Exception ex) {
            return false;
        }
    }

    private int nodeIndex(String id) {
        Integer known = fIndex.get(id);
        if (known != null) return known;
        if (fNodes.size() >= MAX_NODES) return -1;
        int idx = fNodes.size();
        fNodes.add(new FNode(id, id, SHAPE_RECT));
        fIndex.put(id, idx);
        return idx;
    }

    private static int shapeOf(String raw) {
        if (raw == null) return SHAPE_RECT;
        switch (raw.trim().toLowerCase(Locale.US)) {
            case "round":
            case "rounded":
                return SHAPE_ROUND;
            case "stadium":
            case "pill":
            case "start":
                return SHAPE_STADIUM;
            case "diamond":
            case "rhombus":
            case "decision":
            case "question":
                return SHAPE_DIAMOND;
            case "circle":
            case "dot":
                return SHAPE_CIRCLE;
            default:
                return SHAPE_RECT;
        }
    }

    private boolean parseMermaid(String src) {
        String[] lines = src.split("\r?\n", -1);
        boolean sawHeader = false;
        boolean sawShape = false;
        boolean sawEdge = false;
        for (String raw : lines) {
            if (raw == null) continue;
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("%%") || line.startsWith("#")) continue;
            if (line.startsWith("```") || line.startsWith("~~~")) continue;
            String low = line.toLowerCase(Locale.US);
            if (!sawHeader && (low.startsWith("flowchart") || low.startsWith("graph"))) {
                sawHeader = true;
                vertical = !(low.contains(" lr") || low.contains(" rl") || low.endsWith("lr")
                        || low.endsWith("rl"));
                continue;
            }
            if (low.startsWith("classdef") || low.startsWith("class ") || low.startsWith("style ")
                    || low.startsWith("linkstyle") || low.startsWith("click ") || low.startsWith("subgraph")
                    || low.equals("end") || low.startsWith("direction ") || low.startsWith("acctitle")
                    || low.startsWith("accdescr") || low.startsWith("title ")) {
                continue;
            }
            int before = fNodes.size();
            int edgesBefore = fEdges.size();
            parseMermaidLine(line);
            if (fNodes.size() > before && line.indexOf('[') < 0 && line.indexOf('(') < 0
                    && line.indexOf('{') < 0) {
                // plain node without shape brackets, keep going
            }
            if (line.indexOf('[') >= 0 || line.indexOf('(') >= 0 || line.indexOf('{') >= 0) sawShape = true;
            if (fEdges.size() > edgesBefore) sawEdge = true;
        }
        if (fNodes.isEmpty()) return false;
        return sawEdge || sawShape || fNodes.size() >= 2;
    }

    private void parseMermaidLine(String line) {
        int[] pos = {0};
        int guard = 0;
        int prev = parseNodeSpec(line, pos);
        if (prev < 0) return;
        while (guard++ < 120) {
            skipSpaces(line, pos);
            if (pos[0] >= line.length()) break;
            String[] arrow = parseArrow(line, pos);
            if (arrow == null) break;
            String label = arrow[0];
            boolean dashed = "1".equals(arrow[1]);
            skipSpaces(line, pos);
            if (pos[0] < line.length() && line.charAt(pos[0]) == '|') {
                int close = line.indexOf('|', pos[0] + 1);
                if (close > 0) {
                    String piped = line.substring(pos[0] + 1, close).trim();
                    if (!piped.isEmpty()) label = piped;
                    pos[0] = close + 1;
                }
            }
            int next = parseNodeSpec(line, pos);
            if (next < 0) break;
            if (fEdges.size() < MAX_EDGES) {
                fEdges.add(new FEdge(prev, next, cleanLabel(label), dashed));
            }
            prev = next;
        }
    }

    private static void skipSpaces(String s, int[] pos) {
        while (pos[0] < s.length() && Character.isWhitespace(s.charAt(pos[0]))) pos[0]++;
    }

    /** Parses one node definition at {@code pos}, returns its index or -1. */
    private int parseNodeSpec(String line, int[] pos) {
        skipSpaces(line, pos);
        int start = pos[0];
        while (pos[0] < line.length()) {
            char c = line.charAt(pos[0]);
            if (Character.isLetterOrDigit(c) || c == '_' || c == '.') pos[0]++;
            else break;
        }
        if (pos[0] == start) return -1;
        String id = line.substring(start, pos[0]);
        String label = null;
        int shape = SHAPE_RECT;
        boolean shaped = false;
        char c = pos[0] < line.length() ? line.charAt(pos[0]) : '\0';
        if (c == '[') {
            int end = line.indexOf(']', pos[0] + 1);
            if (end < 0) return updateNodeLabel(id, null, shape, false);
            label = line.substring(pos[0] + 1, end);
            pos[0] = end + 1;
            shape = SHAPE_RECT;
            shaped = true;
        } else if (c == '(') {
            if (pos[0] + 1 < line.length() && line.charAt(pos[0] + 1) == '[') {
                int end = line.indexOf("])", pos[0] + 2);
                if (end < 0) return updateNodeLabel(id, null, shape, false);
                label = line.substring(pos[0] + 2, end);
                pos[0] = end + 2;
                shape = SHAPE_STADIUM;
                shaped = true;
            } else if (pos[0] + 1 < line.length() && line.charAt(pos[0] + 1) == '(') {
                int end = line.indexOf("))", pos[0] + 2);
                if (end < 0) return updateNodeLabel(id, null, shape, false);
                label = line.substring(pos[0] + 2, end);
                pos[0] = end + 2;
                shape = SHAPE_CIRCLE;
                shaped = true;
            } else {
                int end = line.indexOf(')', pos[0] + 1);
                if (end < 0) return updateNodeLabel(id, null, shape, false);
                label = line.substring(pos[0] + 1, end);
                pos[0] = end + 1;
                shape = SHAPE_ROUND;
                shaped = true;
            }
        } else if (c == '{') {
            int end = line.indexOf('}', pos[0] + 1);
            if (end < 0) return updateNodeLabel(id, null, shape, false);
            label = line.substring(pos[0] + 1, end);
            pos[0] = end + 1;
            shape = SHAPE_DIAMOND;
            shaped = true;
        }
        if (label != null && !label.isEmpty()) label = cleanLabel(label);
        return updateNodeLabel(id, label, shape, shaped);
    }

    private int updateNodeLabel(String id, String label, int shape, boolean shaped) {
        Integer known = fIndex.get(id);
        if (known != null) {
            FNode n = fNodes.get(known);
            if (label != null && !label.isEmpty()) n.label = label;
            if (shaped) n.shape = shape;
            return known;
        }
        if (fNodes.size() >= MAX_NODES) return -1;
        String text = label == null || label.isEmpty() ? id : label;
        int idx = fNodes.size();
        fNodes.add(new FNode(id, text, shaped ? shape : SHAPE_RECT));
        fIndex.put(id, idx);
        return idx;
    }

    /** Returns {label, "1" if dashed} or null when the text at {@code pos} is not an arrow. */
    private static String[] parseArrow(String line, int[] pos) {
        int q = pos[0];
        if (line.startsWith("-.->", q)) {
            pos[0] = q + 4;
            return new String[]{"", "1"};
        }
        if (line.startsWith("-->", q)) {
            pos[0] = q + 3;
            return new String[]{"", "0"};
        }
        if (line.startsWith("==>", q)) {
            pos[0] = q + 3;
            return new String[]{"", "0"};
        }
        if (line.startsWith("---", q)) {
            pos[0] = q + 3;
            return new String[]{"", "0"};
        }
        if (line.startsWith("->", q)) {
            pos[0] = q + 2;
            return new String[]{"", "0"};
        }
        if (line.startsWith("-.", q)) {
            int end = line.indexOf(".->", q + 2);
            int skip = 3;
            if (end < 0) {
                end = line.indexOf("->", q + 2);
                skip = 2;
            }
            if (end < 0) return null;
            String label = line.substring(q + 2, end).trim();
            pos[0] = end + skip;
            return new String[]{label, "1"};
        }
        if (line.startsWith("--", q)) {
            int end = line.indexOf("-->", q + 2);
            int skip = 3;
            if (end < 0) {
                end = line.indexOf("->", q + 2);
                skip = 2;
            }
            if (end < 0) return null;
            String label = line.substring(q + 2, end).trim();
            pos[0] = end + skip;
            return new String[]{label, "0"};
        }
        if (line.startsWith("==", q)) {
            int end = line.indexOf("==>", q + 2);
            int skip = 3;
            if (end < 0) {
                end = line.indexOf('>', q + 2);
                skip = 1;
            }
            if (end < 0) return null;
            String label = line.substring(q + 2, end).trim();
            pos[0] = end + skip;
            return new String[]{label, "0"};
        }
        return null;
    }

    // ---------------------------------------------------------- flow layout

    private void layoutFlowchart() {
        prepareFlowLayers();
        titleBlock = titleHeight();
        float[] cands = {13f, 12f, 11f, 10.5f, 10f};
        float[] ext = measureFlow(10f);
        for (float f : cands) {
            ext = measureFlow(f);
            if (ext[0] <= designW + 0.5f && ext[1] <= 900f) break;
        }
        float contentW = Math.max(designW, ext[0]);
        designW = contentW;
        float gapH = vertical ? 22f : 30f;
        float gapV = vertical ? 28f : 16f;

        if (vertical) {
            float y = PAD + titleBlock;
            for (List<Integer> layer : fLayers) {
                float layerH = 0f;
                float totalW = 0f;
                for (int idx : layer) {
                    FNode nd = fNodes.get(idx);
                    layerH = Math.max(layerH, nd.h);
                    totalW += nd.w;
                }
                totalW += gapH * Math.max(0, layer.size() - 1);
                float x = PAD + Math.max(0f, (contentW - PAD * 2f - totalW) / 2f);
                for (int idx : layer) {
                    FNode nd = fNodes.get(idx);
                    nd.cx = x + nd.w / 2f;
                    nd.cy = y + layerH / 2f;
                    x += nd.w + gapH;
                }
                y += layerH + gapV;
            }
            designH = Math.max(80f, y - gapV + PAD);
        } else {
            float colH = 0f;
            for (List<Integer> layer : fLayers) {
                float totalH = 0f;
                for (int idx : layer) totalH += fNodes.get(idx).h;
                totalH += gapV * Math.max(0, layer.size() - 1);
                colH = Math.max(colH, totalH);
            }
            float colX = PAD;
            float y0 = PAD + titleBlock;
            for (List<Integer> layer : fLayers) {
                float maxW = 0f;
                float totalH = 0f;
                for (int idx : layer) {
                    FNode nd = fNodes.get(idx);
                    maxW = Math.max(maxW, nd.w);
                    totalH += nd.h;
                }
                totalH += gapV * Math.max(0, layer.size() - 1);
                float y = y0 + (colH - totalH) / 2f;
                for (int idx : layer) {
                    FNode nd = fNodes.get(idx);
                    nd.cx = colX + maxW / 2f;
                    nd.cy = y + nd.h / 2f;
                    y += nd.h + gapV;
                }
                colX += maxW + gapH;
            }
            designH = Math.max(80f, titleBlock + colH + PAD * 2f);
        }
    }

    private void prepareFlowLayers() {
        int n = fNodes.size();
        if (n == 0) {
            fLayers = new ArrayList<>();
            return;
        }
        List<List<Integer>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) out.add(new ArrayList<Integer>());
        for (int i = 0; i < fEdges.size(); i++) {
            FEdge e = fEdges.get(i);
            e.back = false;
            e.selfLoop = false;
            if (e.from < 0 || e.from >= n || e.to < 0 || e.to >= n) continue;
            out.get(e.from).add(i);
        }
        // 1. DFS to mark edges that close a cycle; those get drawn as reversed arrows.
        int[] color = new int[n];
        int[] iter = new int[n];
        int[] stack = new int[n + 1];
        for (int s = 0; s < n; s++) {
            if (color[s] != 0) continue;
            int sp = 0;
            stack[sp++] = s;
            color[s] = 1;
            int guard = 0;
            while (sp > 0 && guard++ < n * 10 + 64) {
                int u = stack[sp - 1];
                List<Integer> oe = out.get(u);
                if (iter[u] < oe.size()) {
                    FEdge e = fEdges.get(oe.get(iter[u]++));
                    int v = e.to;
                    if (v < 0 || v >= n) continue;
                    if (v == u) {
                        e.selfLoop = true;
                    } else if (color[v] == 0) {
                        color[v] = 1;
                        stack[sp++] = v;
                    } else if (color[v] == 1) {
                        e.back = true;
                    }
                } else {
                    color[u] = 2;
                    sp--;
                }
            }
            while (sp > 0) color[stack[--sp]] = 2;
        }
        // 2. Kahn topological pass to assign layers.
        int[] indeg = new int[n];
        for (FEdge e : fEdges) {
            if (e.from < 0 || e.from >= n || e.to < 0 || e.to >= n) continue;
            if (e.back || e.selfLoop || e.from == e.to) continue;
            indeg[e.to]++;
        }
        int[] level = new int[n];
        int[] queue = new int[n + 1];
        int qh = 0;
        int qt = 0;
        for (int i = 0; i < n; i++) {
            if (indeg[i] == 0 && qt < queue.length) queue[qt++] = i;
        }
        boolean[] done = new boolean[n];
        int guard = 0;
        while (qh < qt && guard++ < n * 4 + 64) {
            int u = queue[qh++];
            if (done[u]) continue;
            done[u] = true;
            for (int eid : out.get(u)) {
                FEdge e = fEdges.get(eid);
                if (e.back || e.selfLoop || e.from == e.to) continue;
                if (e.to < 0 || e.to >= n) continue;
                if (level[e.to] < level[u] + 1) level[e.to] = level[u] + 1;
                if (--indeg[e.to] == 0 && qt < queue.length) queue[qt++] = e.to;
            }
        }
        int maxLevel = 0;
        for (int i = 0; i < n; i++) maxLevel = Math.max(maxLevel, level[i]);
        for (int i = 0; i < n; i++) {
            if (!done[i]) level[i] = maxLevel;
            fNodes.get(i).level = Math.max(0, level[i]);
        }
        fLayers = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int lv = fNodes.get(i).level;
            while (fLayers.size() <= lv) fLayers.add(new ArrayList<Integer>());
            fLayers.get(lv).add(i);
        }
        orderLayersByBarycenter();
    }

    private void orderLayersByBarycenter() {
        int n = fNodes.size();
        if (fLayers.size() < 2) return;
        List<List<Integer>> preds = new ArrayList<>();
        for (int i = 0; i < n; i++) preds.add(new ArrayList<Integer>());
        for (FEdge e : fEdges) {
            if (e.from < 0 || e.from >= n || e.to < 0 || e.to >= n) continue;
            if (e.back || e.selfLoop || e.from == e.to) continue;
            preds.get(e.to).add(e.from);
        }
        for (int L = 1; L < fLayers.size(); L++) {
            List<Integer> prev = fLayers.get(L - 1);
            Map<Integer, Integer> posOfPrev = new HashMap<>();
            for (int i = 0; i < prev.size(); i++) posOfPrev.put(prev.get(i), i);
            List<Integer> cur = fLayers.get(L);
            final Map<Integer, Float> key = new HashMap<>();
            for (int node : cur) {
                float sum = 0f;
                int count = 0;
                for (int pnode : preds.get(node)) {
                    Integer at = posOfPrev.get(pnode);
                    if (at != null) {
                        sum += at;
                        count++;
                    }
                }
                key.put(node, count == 0 ? Float.MAX_VALUE : sum / count);
            }
            Integer[] arr = cur.toArray(new Integer[0]);
            Arrays.sort(arr, (a, b) -> {
                int cmp = Float.compare(key.get(a), key.get(b));
                return cmp != 0 ? cmp : Integer.compare(a, b);
            });
            cur.clear();
            for (Integer v : arr) cur.add(v);
        }
    }

    private float[] measureFlow(float fontSp) {
        float gapH = vertical ? 22f : 30f;
        float gapV = vertical ? 28f : 16f;
        float fontDp = spToDp(fontSp);
        textPaint.setTextSize(fontDp);
        float baseTextW = vertical
                ? Math.min(158f, Math.max(84f, designW - 96f))
                : Math.min(130f, Math.max(76f, designW * 0.34f));
        for (FNode node : fNodes) {
            node.fontDp = fontDp;
            node.lineH = fontDp * 1.3f;
            float textW = baseTextW;
            if (node.shape == SHAPE_DIAMOND) textW = baseTextW * 0.6f;
            else if (node.shape == SHAPE_CIRCLE) textW = baseTextW * 0.52f;
            textW = Math.max(36f, textW);
            node.lines = wrapLines(textPaint, node.label, textW, 5);
            float tw = 0f;
            for (String ln : node.lines) tw = Math.max(tw, textPaint.measureText(ln));
            float th = node.lines.length * node.lineH;
            float w;
            float h;
            switch (node.shape) {
                case SHAPE_DIAMOND:
                    w = tw * 1.9f + 18f;
                    h = th * 2.2f + 16f;
                    break;
                case SHAPE_CIRCLE: {
                    float d = Math.max(tw, th) * 1.45f + 14f;
                    w = d;
                    h = d;
                    break;
                }
                case SHAPE_STADIUM:
                    w = tw + 26f;
                    h = Math.max(th + 12f, fontDp + 16f);
                    w = Math.max(w, h * 1.5f);
                    break;
                default:
                    w = tw + 22f;
                    h = Math.max(th + 15f, fontDp + 16f);
                    w = Math.max(w, 44f);
                    break;
            }
            float maxW = Math.max(64f, Math.min(designW - 36f, 320f));
            node.w = Math.min(w, maxW);
            node.h = Math.min(h, 220f);
        }
        float[] ext = new float[2];
        if (fLayers.isEmpty()) {
            ext[0] = designW;
            ext[1] = titleBlock + PAD * 2f;
            return ext;
        }
        if (vertical) {
            float maxW = 0f;
            float total = 0f;
            for (List<Integer> layer : fLayers) {
                float layerW = 0f;
                float layerH = 0f;
                for (int idx : layer) {
                    FNode nd = fNodes.get(idx);
                    layerW += nd.w;
                    layerH = Math.max(layerH, nd.h);
                }
                layerW += gapH * Math.max(0, layer.size() - 1);
                maxW = Math.max(maxW, layerW);
                total += layerH;
            }
            total += gapV * Math.max(0, fLayers.size() - 1);
            ext[0] = maxW + PAD * 2f;
            ext[1] = titleBlock + total + PAD * 2f;
        } else {
            float sumW = 0f;
            float maxH = 0f;
            for (List<Integer> layer : fLayers) {
                float maxW = 0f;
                float totalH = 0f;
                for (int idx : layer) {
                    FNode nd = fNodes.get(idx);
                    maxW = Math.max(maxW, nd.w);
                    totalH += nd.h;
                }
                totalH += gapV * Math.max(0, layer.size() - 1);
                sumW += maxW;
                maxH = Math.max(maxH, totalH);
            }
            sumW += gapH * Math.max(0, fLayers.size() - 1);
            ext[0] = sumW + PAD * 2f;
            ext[1] = titleBlock + maxH + PAD * 2f;
        }
        return ext;
    }

    // ----------------------------------------------------------- flow draw

    private int edgeColor() {
        return Ui.blend(p.text3, p.bg, p.dark ? 0.16f : 0.06f);
    }

    private void drawFlowchart(Canvas c) {
        for (FEdge e : fEdges) drawFlowEdge(c, e);
        for (FNode nd : fNodes) drawFlowNode(c, nd);
        labelPaint.setTextSize(spToDp(10f));
        for (FEdge e : fEdges) {
            if (e.label == null || e.label.isEmpty()) continue;
            if (e.from == e.to) continue;
            if (e.hasLabelPoint) {
                drawEdgeLabel(c, e.label, e.lx, e.ly);
            }
        }
    }

    private void drawEdgeLabel(Canvas c, String label, float mx, float my) {
        float fs = spToDp(10f);
        labelPaint.setTextSize(fs);
        String text = ellipsize(labelPaint, label.replace("\n", " "), 120f);
        if (text.isEmpty()) return;
        float tw = labelPaint.measureText(text);
        float padX = 4f;
        float boxH = fs * 1.5f;
        rect.set(mx - tw / 2f - padX, my - boxH / 2f, mx + tw / 2f + padX, my + boxH / 2f);
        bgPaint.setColor(Ui.alpha(p.bg, 0.94f));
        c.drawRoundRect(rect, 4f, 4f, bgPaint);
        labelPaint.setColor(p.text2);
        c.drawText(text, mx, my + fs * 0.35f, labelPaint);
    }

    private void drawFlowEdge(Canvas c, FEdge e) {
        int n = fNodes.size();
        if (e.from < 0 || e.from >= n || e.to < 0 || e.to >= n) return;
        FNode a = fNodes.get(e.from);
        FNode b = fNodes.get(e.to);
        int color = edgeColor();
        if (e.from == e.to) {
            drawSelfLoop(c, a, color, e.dashed);
            return;
        }
        float[] p1 = borderPoint(a, b.cx, b.cy);
        float[] p2 = borderPoint(b, a.cx, a.cy);
        boolean labelled = e.label != null && !e.label.isEmpty();
        float dx = p2[0] - p1[0];
        float dy = p2[1] - p1[1];
        float len = (float) Math.hypot(dx, dy);
        linePaint.setColor(color);
        linePaint.setStrokeWidth(1.3f);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setPathEffect(e.dashed ? new DashPathEffect(new float[]{5f, 4f}, 0f) : null);
        if (labelled && len > 1f) {
            // Bend the edge sideways so the "是/否" label does not sit on top of the line.
            float nx = -dy / len;
            float ny = dx / len;
            float bend = Math.min(16f, 5f + Math.max(a.w, b.w) * 0.08f);
            float cx = (p1[0] + p2[0]) / 2f + nx * bend;
            float cy = (p1[1] + p2[1]) / 2f + ny * bend;
            path.reset();
            path.moveTo(p1[0], p1[1]);
            path.quadTo(cx, cy, p2[0], p2[1]);
            c.drawPath(path, linePaint);
            linePaint.setPathEffect(null);
            // Tip tangent of the quadratic is control -> end.
            float tx = p2[0] - cx;
            float ty = p2[1] - cy;
            float tl = (float) Math.hypot(tx, ty);
            float fromX = tl < 0.01f ? p1[0] : p2[0] - tx / tl * 7f;
            float fromY = tl < 0.01f ? p1[1] : p2[1] - ty / tl * 7f;
            drawArrowHead(c, fromX, fromY, p2[0], p2[1], color);
            e.lx = (p1[0] + 2f * cx + p2[0]) / 4f;
            e.ly = (p1[1] + 2f * cy + p2[1]) / 4f;
            e.hasLabelPoint = true;
        } else {
            c.drawLine(p1[0], p1[1], p2[0], p2[1], linePaint);
            linePaint.setPathEffect(null);
            drawArrowHead(c, p1[0], p1[1], p2[0], p2[1], color);
            e.lx = (p1[0] + p2[0]) / 2f;
            e.ly = (p1[1] + p2[1]) / 2f;
            e.hasLabelPoint = true;
        }
    }

    private void drawSelfLoop(Canvas c, FNode n, int color, boolean dashed) {
        float right = n.cx + Math.max(1f, n.w / 2f);
        float hh = Math.max(1f, n.h / 2f);
        float up = n.cy - Math.min(10f, hh * 0.4f);
        float down = n.cy + Math.min(12f, hh * 0.5f);
        float rise = Math.min(24f, Math.max(14f, n.h * 0.5f));
        float reach = rise * 0.62f;
        rect.set(right - 2f, up - rise, right + 2f + reach * 2f, down + rise);
        linePaint.setColor(color);
        linePaint.setStrokeWidth(1.3f);
        linePaint.setPathEffect(dashed ? new DashPathEffect(new float[]{5f, 4f}, 0f) : null);
        c.drawArc(rect, -58f, 300f, false, linePaint);
        linePaint.setPathEffect(null);
        float endX = right + 0.5f;
        float endY = down + 3f;
        drawArrowHead(c, endX + 6f, endY + 6f, endX, endY, color);
    }

    private float[] borderPoint(FNode n, float towardX, float towardY) {
        float hw = Math.max(1f, n.w / 2f);
        float hh = Math.max(1f, n.h / 2f);
        float dx = towardX - n.cx;
        float dy = towardY - n.cy;
        float len = (float) Math.hypot(dx, dy);
        if (len < 0.001f) return new float[]{n.cx, n.cy};
        dx /= len;
        dy /= len;
        float t;
        if (n.shape == SHAPE_DIAMOND) {
            float d = Math.abs(dx) / hw + Math.abs(dy) / hh;
            t = d <= 0.0001f ? hh : 1f / d;
        } else if (n.shape == SHAPE_CIRCLE) {
            t = Math.min(hw, hh);
        } else {
            float tx = Math.abs(dx) < 0.0001f ? Float.MAX_VALUE : hw / Math.abs(dx);
            float ty = Math.abs(dy) < 0.0001f ? Float.MAX_VALUE : hh / Math.abs(dy);
            t = Math.min(tx, ty);
            if (!Float.isFinite(t)) t = hh;
        }
        return new float[]{n.cx + dx * t, n.cy + dy * t};
    }

    private void drawArrowHead(Canvas c, float x1, float y1, float x2, float y2, int color) {
        float dx = x2 - x1;
        float dy = y2 - y1;
        float len = (float) Math.hypot(dx, dy);
        if (len < 0.01f) return;
        dx /= len;
        dy /= len;
        float size = 7f;
        float half = 3.9f;
        float bx = x2 - dx * size;
        float by = y2 - dy * size;
        float px = -dy;
        float py = dx;
        arrowPaint.setColor(color);
        path.reset();
        path.moveTo(x2, y2);
        path.lineTo(bx + px * half, by + py * half);
        path.lineTo(bx - px * half, by - py * half);
        path.close();
        c.drawPath(path, arrowPaint);
    }

    private void drawFlowNode(Canvas c, FNode n) {
        int fill;
        int stroke;
        switch (n.shape) {
            case SHAPE_STADIUM:
            case SHAPE_CIRCLE:
                fill = p.accentSoft;
                stroke = p.accentBorder;
                break;
            case SHAPE_DIAMOND:
                fill = Ui.blend(p.bg, p.accent, p.dark ? 0.16f : 0.08f);
                stroke = Ui.blend(p.bg, p.accent, 0.52f);
                break;
            default:
                fill = Ui.blend(p.bg, p.accent, p.dark ? 0.1f : 0.05f);
                stroke = Ui.blend(p.bg, p.accent, 0.38f);
                break;
        }
        path.reset();
        if (n.shape == SHAPE_DIAMOND) {
            float hw = n.w / 2f;
            float hh = n.h / 2f;
            path.moveTo(n.cx, n.cy - hh);
            path.lineTo(n.cx + hw, n.cy);
            path.lineTo(n.cx, n.cy + hh);
            path.lineTo(n.cx - hw, n.cy);
            path.close();
        } else if (n.shape == SHAPE_CIRCLE) {
            path.addCircle(n.cx, n.cy, Math.min(n.w, n.h) / 2f, Path.Direction.CW);
        } else {
            float radius;
            if (n.shape == SHAPE_STADIUM) radius = Math.min(n.w, n.h) / 2f;
            else if (n.shape == SHAPE_ROUND) radius = 10f;
            else radius = 6f;
            rect.set(n.cx - n.w / 2f, n.cy - n.h / 2f, n.cx + n.w / 2f, n.cy + n.h / 2f);
            path.addRoundRect(rect, radius, radius, Path.Direction.CW);
        }
        fillPaint.setColor(fill);
        c.drawPath(path, fillPaint);
        strokePaint.setColor(stroke);
        strokePaint.setStrokeWidth(1.2f);
        c.drawPath(path, strokePaint);

        textPaint.setTextSize(n.fontDp);
        textPaint.setColor(p.text);
        drawLines(c, textPaint, n.lines, n.cx, n.cy, n.lineH);
    }

    // =============================================================== MINDMAP

    private boolean buildMindmap(String src) {
        String s = stripFences(src);
        if (s.isEmpty()) return false;
        root = null;
        title = "";
        mindCount = 0;
        boolean looksJson = s.startsWith("{");
        boolean parsed = looksJson && parseMindJson(s);
        if (!parsed && looksJson) return false;
        if (!parsed) {
            root = null;
            title = "";
            mindCount = 0;
            if (!parseMindText(s)) return false;
        }
        if (root == null) return false;
        assignMindColors();
        layoutMindmap();
        return true;
    }

    private boolean parseMindJson(String src) {
        try {
            JSONObject o = new JSONObject(src);
            String rootLabel = cleanLabel(o.optString("root", ""));
            if (rootLabel.isEmpty()) rootLabel = cleanLabel(o.optString("title", ""));
            if (rootLabel.isEmpty()) rootLabel = cleanLabel(o.optString("label", ""));
            if (rootLabel.isEmpty()) return false;
            title = cleanLabel(o.optString("title", ""));
            root = new MNode(rootLabel, 0);
            mindCount = 1;
            JSONArray kids = o.optJSONArray("children");
            addMindChildren(root, kids, 1);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private void addMindChildren(MNode parent, JSONArray arr, int depth) {
        if (arr == null || depth > 6 || mindCount >= 200) return;
        for (int i = 0; i < arr.length() && mindCount < 200; i++) {
            Object raw = arr.opt(i);
            String label = null;
            JSONArray kids = null;
            if (raw instanceof JSONObject) {
                JSONObject o = (JSONObject) raw;
                label = cleanLabel(o.optString("label", o.optString("text", o.optString("name", ""))));
                kids = o.optJSONArray("children");
            } else if (raw instanceof String) {
                label = cleanLabel((String) raw);
            }
            if (label == null || label.isEmpty()) continue;
            MNode child = new MNode(label, depth);
            parent.children.add(child);
            mindCount++;
            addMindChildren(child, kids, depth + 1);
        }
    }

    private boolean parseMindText(String src) {
        String[] lines = src.split("\r?\n", -1);
        String rootLabel = null;
        List<String> body = new ArrayList<>();
        for (String raw : lines) {
            if (raw == null) continue;
            String t = raw.trim();
            if (t.isEmpty() || t.startsWith("```")) continue;
            if (rootLabel == null) {
                rootLabel = stripBullet(t);
                if (rootLabel.startsWith("#")) {
                    while (rootLabel.startsWith("#")) rootLabel = rootLabel.substring(1).trim();
                }
            } else {
                body.add(raw);
            }
        }
        if (rootLabel == null || rootLabel.isEmpty()) return false;
        root = new MNode(rootLabel, 0);
        mindCount = 1;
        List<MNode> stack = new ArrayList<>();
        stack.add(root);
        for (String raw : body) {
            if (mindCount >= 200) break;
            int indent = 0;
            int i = 0;
            while (i < raw.length()) {
                char ch = raw.charAt(i);
                if (ch == ' ') indent++;
                else if (ch == '\t') indent += 2;
                else break;
                i++;
            }
            String text = stripBullet(raw.trim());
            if (text.isEmpty()) continue;
            int level = Math.max(1, Math.min(6, indent / 2));
            while (stack.size() > level) stack.remove(stack.size() - 1);
            if (stack.isEmpty()) stack.add(root);
            MNode parent = stack.get(stack.size() - 1);
            MNode node = new MNode(text, parent.depth + 1);
            parent.children.add(node);
            stack.add(node);
            mindCount++;
        }
        return !root.children.isEmpty() || !root.label.isEmpty();
    }

    private void assignMindColors() {
        if (root == null) return;
        root.colorIdx = -1;
        for (int i = 0; i < root.children.size(); i++) {
            applyMindColor(root.children.get(i), i % 6);
        }
    }

    private void applyMindColor(MNode n, int colorIdx) {
        n.colorIdx = colorIdx;
        for (MNode c : n.children) applyMindColor(c, colorIdx);
    }

    private void layoutMindmap() {
        titleBlock = titleHeight();
        float[] result = null;
        for (int iter = 0; iter < 7; iter++) {
            float factor = 1f - iter * 0.06f;
            sizeMindNodes(root, factor);
            result = placeMindTree(MIND_VGAP);
            boolean fitsH = result[1] <= 760f;
            boolean fitsW = result[0] <= designW + 0.5f;
            if ((fitsH && fitsW) || factor <= 0.7f) break;
        }
        if (result != null) {
            designW = Math.max(designW, result[0]);
            designH = Math.max(80f, result[1]);
        }
    }

    private void sizeMindNodes(MNode n, float factor) {
        if (n == null) return;
        float base;
        if (n.depth == 0) base = 14f;
        else if (n.depth == 1) base = 12.2f;
        else base = 11.2f;
        float sp = Math.max(10f, base * factor);
        float fontDp = spToDp(sp);
        n.fontDp = fontDp;
        n.lineH = fontDp * 1.3f;
        float wrapW;
        if (n.depth == 0) wrapW = Math.min(150f, Math.max(90f, designW * 0.4f));
        else if (n.depth == 1) wrapW = Math.min(118f, Math.max(80f, designW * 0.32f));
        else wrapW = Math.min(104f, Math.max(70f, designW * 0.28f));
        textPaint.setTextSize(fontDp);
        n.lines = wrapLines(textPaint, n.label, wrapW, n.depth == 0 ? 3 : 4);
        float tw = 0f;
        for (String ln : n.lines) tw = Math.max(tw, textPaint.measureText(ln));
        float th = n.lines.length * n.lineH;
        float padX = n.depth == 0 ? 15f : 11f;
        float padY = n.depth == 0 ? 9f : 7f;
        n.w = Math.min(190f, Math.max(36f, tw + padX * 2f));
        n.h = Math.max(fontDp + padY * 2f, th + padY * 2f);
        for (MNode c : n.children) sizeMindNodes(c, factor);
    }

    /**
     * Bottom-up vertical reservation for one subtree.
     *
     * <p>{@code n.childSpan} is the exact height the children are later stacked into
     * ({@code sum(child.subH) + vgap * (k - 1)}); {@code n.subH} is the slot the parent reserves for
     * this whole subtree and must never be smaller than the node itself.  Both the height of a leaf
     * and the deepest child subtree are therefore part of the slot, so a parent can never start the
     * next sibling before this subtree has really finished.</p>
     */
    private void computeMindSubH(MNode n, float vgap) {
        if (n.children.isEmpty()) {
            n.childSpan = 0f;
            n.subH = n.h;
            return;
        }
        for (MNode c : n.children) computeMindSubH(c, vgap);
        float total = 0f;
        for (MNode c : n.children) total += c.subH;
        total += vgap * (n.children.size() - 1);
        n.childSpan = total;
        n.subH = Math.max(n.h, total);
    }

    /**
     * Single-column tidy-tree layout (Reingold-Tilford style): every subtree owns one contiguous
     * vertical band, sibling bands are stacked in order with {@code vgap} in between, and a node sits
     * in the middle of its own band.  Bands never interleave, so a parent's connectors stay inside
     * its own band (see {@link #drawMindCurve(Canvas, MNode, MNode, int)}) and two different
     * subtrees can never paint over each other.
     *
     * <p>There is exactly one depth-column table for the whole tree (no side-by-side waterfall
     * groups): depth {@code d} owns the column whose width is the widest node at that depth, and the
     * gap between two columns is a routing gutter reserved for connectors only.  That is what makes
     * "connector crosses a node" geometrically impossible instead of merely unlikely.</p>
     */
    private float[] placeMindTree(float vgap) {
        computeMindSubH(root, vgap);
        MindColumns cols = new MindColumns(MIND_HGAP);
        collectMindColumnWidths(root, 0, cols);
        placeMindBands(root, cols, PAD, PAD + titleBlock, 0, vgap);
        float width = Math.max(PAD * 2f + cols.width(), PAD * 2f + root.w);
        float height = titleBlock + root.subH + PAD * 2f;
        return new float[]{width, height};
    }

    /** Records the widest node at every depth of the tree (drives the single depth-column table). */
    private void collectMindColumnWidths(MNode n, int rel, MindColumns cols) {
        cols.addWidest(rel, n.w);
        for (MNode c : n.children) collectMindColumnWidths(c, rel + 1, cols);
    }

    /**
     * Places one subtree inside its vertical band.  {@code bandTop} is the top of the band and the
     * node is centred in it; children are stacked into the very same {@code childSpan} measured in
     * {@link #computeMindSubH(MNode, float)}, which is never taller than the band, so each child band
     * is a contiguous sub-interval of the parent band and sibling bands never overlap.
     */
    private void placeMindBands(MNode n, MindColumns cols, float colX, float bandTop, int rel, float vgap) {
        n.cx = colX + cols.xAt(rel, n.w) + n.w / 2f;
        n.cy = bandTop + n.subH / 2f;
        if (n.children.isEmpty()) return;
        float y = n.cy - n.childSpan / 2f;
        for (MNode c : n.children) {
            placeMindBands(c, cols, colX, y, rel + 1, vgap);
            y += c.subH + vgap;
        }
    }

    /**
     * Depth -> column geometry for the whole tree.  A column is as wide as the widest node at that
     * depth, and nodes are left-aligned inside their column so that:
     * <ul>
     *   <li>a node's right edge never passes its column's right edge, and</li>
     *   <li>every child's left edge sits exactly on the next column's left edge, i.e. the whole gap
     *       between two depth columns is a node-free gutter.</li>
     * </ul>
     * The table is built from the real depth of the tree and appends a column if a deeper node ever
     * appears, so a deep node can never be clamped onto its parent's x.
     */
    private static final class MindColumns {
        final float hGap;
        private final List<Float> widths = new ArrayList<>();

        MindColumns(float hGap) {
            this.hGap = hGap;
        }

        void addWidest(int rel, float w) {
            while (widths.size() <= rel) widths.add(0f);
            if (w > widths.get(rel)) widths.set(rel, w);
        }

        /** Left edge of the column for {@code rel}, relative to the table's left edge. */
        float xAt(int rel, float nodeW) {
            if (rel >= widths.size()) addWidest(rel, nodeW);
            float x = 0f;
            for (int d = 0; d < rel; d++) x += widths.get(d) + hGap;
            return x;
        }

        /** Total width of the column block (all widths must be known; call after collecting). */
        float width() {
            float total = 0f;
            for (float w : widths) total += w + hGap;
            return Math.max(0f, total - hGap);
        }
    }

    // ------------------------------------------------------------ mind draw

    private void drawMindmap(Canvas c) {
        if (root == null) return;
        drawMindEdges(c, root);
        drawMindNodes(c, root);
    }

    private void drawMindEdges(Canvas c, MNode n) {
        for (MNode ch : n.children) {
            int color = ring[Math.max(0, ch.colorIdx) % 6];
            drawMindCurve(c, n, ch, color);
            drawMindEdges(c, ch);
        }
    }

    /**
     * Draws one parent -> child connector as a horizontal-enter / horizontal-exit cubic.
     *
     * <p>Routing invariant: the curve's x only ever spans [{@code parent}'s right edge, {@code child}'s
     * left edge] and its y only spans [{@code parent.cy}, {@code child.cy}].  Because nodes are
     * left-aligned in their depth column, the child's left edge <em>is</em> the next column's left
     * edge, so everything to the right of the parent's column and left of the child's column is a
     * gutter with no nodes at all.  Vertically the curve stays inside the parent's own band, and
     * bands of different subtrees never interleave, so the connector cannot touch any node and two
     * connectors cannot cross:
     * <ul>
     *   <li>connectors of different parent depths live in different gutters (disjoint x ranges);</li>
     *   <li>connectors of the same parent share their start point but diverge immediately (same
     *       x(t), strictly different y(t) for every t &gt; 0);</li>
     *   <li>connectors of different parents at the same depth live in disjoint vertical bands.</li>
     * </ul>
     * Both cubic control points sit on the gutter mid-line, with y at the parent / child centre, so
     * the line leaves and enters the pills horizontally.</p>
     */
    private void drawMindCurve(Canvas c, MNode parent, MNode child, int color) {
        float x1 = parent.cx + parent.w / 2f;
        float y1 = parent.cy;
        float x2 = child.cx - child.w / 2f;
        float y2 = child.cy;
        // Gutter mid-line: between the parent's column right edge and the child's column left edge.
        // (child's left edge == next column's left edge because nodes are left-aligned in-column.)
        float gx = x2 - MIND_HGAP * 0.5f;
        if (!(gx > x1)) gx = (x1 + x2) / 2f; // degenerate widths: never steer the curve backwards
        linePaint.setColor(Ui.alpha(color, 0.8f));
        linePaint.setStrokeWidth(parent.depth == 0 ? 1.7f : 1.3f);
        linePaint.setStrokeCap(Paint.Cap.ROUND);
        linePaint.setPathEffect(null);
        path.reset();
        path.moveTo(x1, y1);
        path.cubicTo(gx, y1, gx, y2, x2, y2);
        c.drawPath(path, linePaint);
    }

    private void drawMindNodes(Canvas c, MNode n) {
        drawMindNode(c, n);
        for (MNode ch : n.children) drawMindNodes(c, ch);
    }

    private void drawMindNode(Canvas c, MNode n) {
        boolean isRoot = n.depth == 0;
        int color = ring[Math.max(0, n.colorIdx) % 6];
        float radius = Math.min(12f, n.h / 2f);
        rect.set(n.cx - n.w / 2f, n.cy - n.h / 2f, n.cx + n.w / 2f, n.cy + n.h / 2f);
        path.reset();
        path.addRoundRect(rect, radius, radius, Path.Direction.CW);
        if (isRoot) {
            fillPaint.setColor(p.accent);
            c.drawPath(path, fillPaint);
        } else {
            fillPaint.setColor(Ui.blend(p.bg, color, p.dark ? 0.22f : 0.12f));
            c.drawPath(path, fillPaint);
            strokePaint.setColor(Ui.blend(p.bg, color, p.dark ? 0.9f : 0.62f));
            strokePaint.setStrokeWidth(1.1f);
            c.drawPath(path, strokePaint);
        }
        textPaint.setTextSize(n.fontDp);
        if (isRoot) {
            textPaint.setColor(p.dark ? 0xFF11131A : 0xFFFFFFFF);
        } else {
            textPaint.setColor(p.text);
        }
        drawLines(c, textPaint, n.lines, n.cx, n.cy, n.lineH);
    }

    // ------------------------------------------------------------- models

    private static final class FNode {
        final String id;
        String label;
        int shape;
        int level;
        float cx;
        float cy;
        float w;
        float h;
        float fontDp = 13f;
        float lineH = 17f;
        String[] lines = new String[0];

        FNode(String id, String label, int shape) {
            this.id = id;
            this.label = label;
            this.shape = shape;
        }
    }

    private static final class FEdge {
        final int from;
        final int to;
        final String label;
        final boolean dashed;
        boolean back;
        boolean selfLoop;
        boolean hasLabelPoint;
        float lx;
        float ly;

        FEdge(int from, int to, String label, boolean dashed) {
            this.from = from;
            this.to = to;
            this.label = label == null ? "" : label;
            this.dashed = dashed;
        }
    }

    private static final class MNode {
        String label;
        int depth;
        List<MNode> children = new ArrayList<>();
        float cx;
        float cy;
        float w;
        float h;
        float fontDp = 13f;
        float lineH = 17f;
        float subH;
        /** Height the children are actually stacked into; part of {@link #subH}. */
        float childSpan;
        int colorIdx;
        String[] lines = new String[0];

        MNode(String label, int depth) {
            this.label = label == null ? "" : label;
            this.depth = depth;
        }
    }
}