package com.tidechat.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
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
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Local plot renderer for structured specs: cartesian axes with nice ticks, sampled function
 * curves with break detection, series / scatter data and an optional legend. Everything is drawn
 * with Paint/Canvas in "design dp" units and then scaled to the view (or to an off-screen bitmap),
 * so on-screen output and {@link #renderBitmap(float)} share one layout.
 */
public class PlotView extends View {

    private static final float PAD_TOP = 10f;
    private static final float PAD_RIGHT = 12f;
    private static final float PAD_BOTTOM = 10f;
    private static final float MAX_BITMAP_PIXELS = 12000000f;

    // Legend geometry (design dp). The box is opaque so curves can never bleed through it.
    private static final float LEGEND_PAD = 7f;
    private static final float LEGEND_SAMPLE = 16f;
    private static final float LEGEND_GAP = 6f;
    private static final float LEGEND_ITEM_GAP = 12f;
    private static final float LEGEND_MARGIN = 6f;
    private static final float LEGEND_TEXT_CAP = 130f;
    private static final float LEGEND_MIN_ROW_TEXT = 22f;
    private static final float LEGEND_MAX_PLOT_SHARE = 0.4f;

    private static final Pattern POINT = Pattern.compile(
            "^\\s*\\(\\s*([-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?)\\s*,\\s*"
                    + "([-+]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][-+]?\\d+)?)\\s*\\)\\s*(.*)$");

    private final Palette p;
    private final float density;
    private final float scaledDensity;
    private final boolean scatterType;

    private boolean ok;
    private String title = "";
    private String xlabel = "";
    private String ylabel = "";
    private boolean showGrid = true;
    private boolean showLegend = true;
    private double xmin = -10d;
    private double xmax = 10d;
    private double ymin = -1d;
    private double ymax = 1d;
    private boolean fixedX;
    private boolean fixedY;
    private boolean xMinSet;
    private boolean xMaxSet;
    private boolean yMinSet;
    private boolean yMaxSet;

    private final List<Fn> fns = new ArrayList<>();
    private final List<Pt> pts = new ArrayList<>();
    private final List<Ser> series = new ArrayList<>();
    private final int[] ring = new int[6];

    // Legend placement resolved once in computeLayout(); the draw pass only reads it.
    private boolean legendBelow;
    private float legendBelowTop;
    private float legendBoxW;
    private float legendBoxH;
    private float legendTextCap = LEGEND_TEXT_CAP;
    private int legendCorner;
    private int legendCount;

    private float designW = 320f;
    private float designH = 240f;
    private float titleBlock;
    private float plotLeft;
    private float plotTop;
    private float plotRight;
    private float plotBottom;
    private double stepX = 1d;
    private double stepY = 1d;

    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint titlePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint framePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint axisPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint tickMarkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint curvePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dotRingPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint legendPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
    private final Paint legendLinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint legendBgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint legendBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path curvePath = new Path();
    private final Path arrowPath = new Path();
    private final RectF rect = new RectF();

    public PlotView(Context c, Palette palette, String type, String source) {
        super(c);
        p = palette != null ? palette : Palette.of(c);
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        density = dm.density > 0f ? dm.density : 1f;
        scaledDensity = dm.scaledDensity > 0f ? dm.scaledDensity : density;
        String t = type == null ? "" : type.trim();
        scatterType = "scatter".equalsIgnoreCase(t);
        float screenDp = dm.widthPixels / density;
        designW = Math.max(260f, Math.min(460f, screenDp - 40f));
        float ratio = screenDp >= 520f ? 0.82f : 0.78f;
        designH = Math.max(200f, Math.min(420f, Math.round(designW * ratio)));
        setupPaints();
        buildRing();
        try {
            ok = build(source == null ? "" : source);
        } catch (Exception ex) {
            ok = false;
        }
        if (!ok) designH = 0f;
        setWillNotDraw(false);
    }

    // ------------------------------------------------------------ public API

    /** False when the spec could not be parsed; callers should fall back to plain text. */
    public boolean isValid() {
        return ok;
    }

    /** Preferred height in dp (roughly 4:3 with the available width). */
    public int contentHeightDp() {
        if (!ok) return 0;
        return Math.max(120, Math.round(designH));
    }

    /**
     * 给定可用宽度（像素）时，这个视图应该占的高度（dp）。
     *
     * <p>{@link #onDraw(Canvas)} 按 {@code min(viewWidth/(designW*density),
     * viewHeight/(designH*density))} 等比缩放并居中，视口比设计宽度窄时实际绘制高度同比缩小、
     * 下方会留白。这里按同一个缩放比例折算高度，外层布局按可用宽度预留就不会多出空白。</p>
     *
     * @param availableWidthPx 父布局给的可用宽度，单位像素
     * @return {@code round(designH * min(1, availableWidthPx / (designW * density)))}，下限 120dp
     */
    public int contentHeightDp(int availableWidthPx) {
        if (!ok) return 0;
        float designWidthPx = designW * density;
        float k = designWidthPx > 0f
                ? Math.min(1f, availableWidthPx / designWidthPx)
                : 1f;
        if (!(k > 0f) || Float.isInfinite(k)) k = 0f; // NaN / junk width never inflates the height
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
        titlePaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        titlePaint.setTextAlign(Paint.Align.CENTER);
        tickPaint.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        curvePaint.setStyle(Paint.Style.STROKE);
        curvePaint.setStrokeCap(Paint.Cap.ROUND);
        curvePaint.setStrokeJoin(Paint.Join.ROUND);
        gridPaint.setStyle(Paint.Style.STROKE);
        framePaint.setStyle(Paint.Style.STROKE);
        axisPaint.setStyle(Paint.Style.STROKE);
        axisPaint.setStrokeCap(Paint.Cap.ROUND);
        tickMarkPaint.setStyle(Paint.Style.STROKE);
        dotPaint.setStyle(Paint.Style.FILL);
        dotRingPaint.setStyle(Paint.Style.FILL);
        arrowPaint.setStyle(Paint.Style.FILL);
        legendLinePaint.setStyle(Paint.Style.STROKE);
        legendLinePaint.setStrokeCap(Paint.Cap.ROUND);
        legendBgPaint.setStyle(Paint.Style.FILL);
        legendBorderPaint.setStyle(Paint.Style.STROKE);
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

    private void drawContent(Canvas c) {
        drawGrid(c);
        drawAxes(c);
        c.save();
        c.clipRect(plotLeft, plotTop, plotRight, plotBottom);
        for (int i = 0; i < fns.size(); i++) {
            drawFunction(c, fns.get(i), ring[i % 6]);
        }
        for (int i = 0; i < series.size(); i++) {
            drawSeries(c, series.get(i), ring[(fns.size() + i) % 6]);
        }
        int base = fns.size() + series.size();
        for (int i = 0; i < pts.size(); i++) {
            drawDataPoint(c, pts.get(i), ring[(base + i) % 6]);
        }
        c.restore();
        drawTickLabels(c);
        drawAxisLabels(c);
        drawLegend(c);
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
        int wantH = Math.max(1, Math.round((ok ? designH : 200f) * density));
        setMeasuredDimension(resolveSize(wantW, widthMeasureSpec), resolveSize(wantH, heightMeasureSpec));
    }

    // --------------------------------------------------------------- parsing

    private boolean build(String source) {
        String s = stripFences(source);
        if (s.isEmpty()) return false;
        resetSpec();
        boolean parsed = false;
        if (s.startsWith("{")) parsed = parseJson(s);
        if (!parsed) {
            resetSpec();
            parsed = parseText(s);
        }
        if (!parsed) return false;
        if (fns.isEmpty() && pts.isEmpty() && series.isEmpty()) return false;
        finalizeRanges();
        composeTitle();
        computeLayout();
        return true;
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

    private void resetSpec() {
        title = "";
        xlabel = "";
        ylabel = "";
        showGrid = true;
        showLegend = true;
        xmin = -10d;
        xmax = 10d;
        ymin = -1d;
        ymax = 1d;
        fixedX = false;
        fixedY = false;
        xMinSet = false;
        xMaxSet = false;
        yMinSet = false;
        yMaxSet = false;
        fns.clear();
        pts.clear();
        series.clear();
    }

    private boolean parseJson(String src) {
        try {
            JSONObject o = new JSONObject(src);
            title = o.optString("title", "").trim();
            xlabel = o.optString("xlabel", "").trim();
            ylabel = o.optString("ylabel", "").trim();
            showGrid = o.optBoolean("grid", true);
            showLegend = o.optBoolean("legend", true);
            double xa = o.optDouble("xmin", Double.NaN);
            double xb = o.optDouble("xmax", Double.NaN);
            if (Double.isFinite(xa) && Double.isFinite(xb) && xa != xb) {
                xmin = xa;
                xmax = xb;
                xMinSet = true;
                xMaxSet = true;
            }
            double ya = o.optDouble("ymin", Double.NaN);
            double yb = o.optDouble("ymax", Double.NaN);
            if (Double.isFinite(ya) && Double.isFinite(yb) && ya != yb) {
                ymin = ya;
                ymax = yb;
                yMinSet = true;
                yMaxSet = true;
            }
            JSONArray fa = o.optJSONArray("functions");
            if (fa != null) {
                for (int i = 0; i < fa.length() && fns.size() < 12; i++) {
                    Object raw = fa.opt(i);
                    if (raw instanceof JSONObject) {
                        JSONObject fo = (JSONObject) raw;
                        String expr = fo.optString("expr", fo.optString("expression", fo.optString("formula", "")));
                        addFunction(expr, fo.optString("label", ""));
                    } else if (raw instanceof String) {
                        addFunction((String) raw, "");
                    }
                }
            }
            JSONArray pa = o.optJSONArray("points");
            if (pa != null) {
                for (int i = 0; i < pa.length() && pts.size() < 200; i++) {
                    Object raw = pa.opt(i);
                    double x = Double.NaN;
                    double y = Double.NaN;
                    String label = "";
                    if (raw instanceof JSONObject) {
                        JSONObject po = (JSONObject) raw;
                        x = po.optDouble("x", Double.NaN);
                        y = po.optDouble("y", Double.NaN);
                        label = po.optString("label", "");
                    } else if (raw instanceof JSONArray) {
                        JSONArray arr = (JSONArray) raw;
                        if (arr.length() >= 2) {
                            x = arr.optDouble(0, Double.NaN);
                            y = arr.optDouble(1, Double.NaN);
                        }
                    }
                    if (Double.isFinite(x) && Double.isFinite(y)) {
                        pts.add(new Pt(x, y, label == null ? "" : label.trim()));
                    }
                }
            }
            JSONArray sa = o.optJSONArray("series");
            if (sa != null) {
                for (int i = 0; i < sa.length() && series.size() < 12; i++) {
                    JSONObject so = sa.optJSONObject(i);
                    if (so == null) continue;
                    JSONArray xs = so.optJSONArray("x");
                    JSONArray ys = so.optJSONArray("y");
                    if (xs == null || ys == null) continue;
                    int len = Math.min(xs.length(), ys.length());
                    if (len < 1) continue;
                    double[] vx = new double[len];
                    double[] vy = new double[len];
                    int n = 0;
                    for (int j = 0; j < len; j++) {
                        double a = xs.optDouble(j, Double.NaN);
                        double b = ys.optDouble(j, Double.NaN);
                        if (!Double.isFinite(a) || !Double.isFinite(b)) continue;
                        vx[n] = a;
                        vy[n] = b;
                        n++;
                    }
                    if (n == 0) continue;
                    if (n < len) {
                        vx = Arrays.copyOf(vx, n);
                        vy = Arrays.copyOf(vy, n);
                    }
                    boolean defaultLine = !scatterType;
                    boolean line = so.has("line") ? so.optBoolean("line", defaultLine) : defaultLine;
                    boolean points = so.has("points") ? so.optBoolean("points", true) : true;
                    series.add(new Ser(vx, vy, so.optString("label", ""), line, points));
                }
            }
            return true;
        } catch (Exception ex) {
            return false;
        }
    }

    private boolean parseText(String src) {
        String[] lines = src.split("\r?\n", -1);
        boolean any = false;
        for (String raw : lines) {
            String t = raw == null ? "" : raw.trim();
            if (t.isEmpty()) continue;
            if (t.startsWith("#") || t.startsWith("//") || t.startsWith("%%") || t.startsWith("```")) continue;
            int colon = t.indexOf(':');
            if (colon < 0) colon = t.indexOf('\uFF1A');
            if (colon > 0 && colon < 24
                    && applyKey(t.substring(0, colon).trim(), t.substring(colon + 1).trim())) {
                continue;
            }
            Matcher m = POINT.matcher(t);
            if (m.matches()) {
                double x = parseNum(m.group(1), Double.NaN);
                double y = parseNum(m.group(2), Double.NaN);
                if (Double.isFinite(x) && Double.isFinite(y)) {
                    String label = m.group(3) == null ? "" : m.group(3).trim();
                    pts.add(new Pt(x, y, label));
                    any = true;
                    continue;
                }
            }
            String expr = t;
            int eq = t.indexOf('=');
            if (eq > 0) {
                String left = t.substring(0, eq).trim();
                if (applyKey(left, t.substring(eq + 1).trim())) continue;
                String lower = left.toLowerCase(Locale.US);
                if (lower.equals("y") || lower.equals("f(x)") || lower.equals("\u51fd\u6570")
                        || lower.matches("y\\d+") || lower.matches("f\\d*\\(x\\)")) {
                    expr = t.substring(eq + 1).trim();
                }
            }
            if (addFunction(expr, "")) any = true;
        }
        return any;
    }

    private boolean applyKey(String rawKey, String val) {
        String key = rawKey == null ? "" : rawKey.trim().toLowerCase(Locale.US);
        switch (key) {
            case "title":
            case "\u6807\u9898":
                title = val;
                return true;
            case "xlabel":
            case "x\u8f74":
                xlabel = val;
                return true;
            case "ylabel":
            case "y\u8f74":
                ylabel = val;
                return true;
            case "xmin":
                xmin = parseNum(val, xmin);
                xMinSet = true;
                return true;
            case "xmax":
                xmax = parseNum(val, xmax);
                xMaxSet = true;
                return true;
            case "ymin":
                ymin = parseNum(val, ymin);
                yMinSet = true;
                return true;
            case "ymax":
                ymax = parseNum(val, ymax);
                yMaxSet = true;
                return true;
            case "grid":
                showGrid = isTruthy(val);
                return true;
            case "legend":
                showLegend = isTruthy(val);
                return true;
            default:
                return false;
        }
    }

    private boolean addFunction(String expr, String label) {
        if (expr == null) return false;
        String e = expr.trim();
        if (e.isEmpty() || e.length() > 400) return false;
        while (e.endsWith(";") || e.endsWith(",") || e.endsWith("\uFF0C") || e.endsWith("\u3002")) {
            e = e.substring(0, e.length() - 1).trim();
        }
        if (e.isEmpty()) return false;
        ExprEvaluator ev = ExprEvaluator.compile(e);
        if (ev == null) return false;
        if (fns.size() >= 12) return false;
        fns.add(new Fn(e, label == null ? "" : label.trim(), ev));
        return true;
    }

    private static double parseNum(String text, double fallback) {
        if (text == null) return fallback;
        String t = text.trim();
        if (t.isEmpty()) return fallback;
        if (t.endsWith("\uFF0C") || t.endsWith(",")) t = t.substring(0, t.length() - 1).trim();
        try {
            double v = Double.parseDouble(t);
            return Double.isFinite(v) ? v : fallback;
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }

    private static boolean isTruthy(String v) {
        String t = v == null ? "" : v.trim().toLowerCase(Locale.US);
        return t.equals("true") || t.equals("1") || t.equals("yes") || t.equals("\u662f");
    }

    // --------------------------------------------------------------- ranges

    private void finalizeRanges() {
        fixedX = xMinSet && xMaxSet;
        fixedY = yMinSet && yMaxSet;
        if (!(xmax > xmin)) {
            double lo = Math.min(xmin, xmax);
            double hi = Math.max(xmin, xmax);
            xmin = lo;
            xmax = hi;
        }
        if (!(xmax > xmin) || !Double.isFinite(xmin) || !Double.isFinite(xmax)) {
            xmin = -10d;
            xmax = 10d;
        }
        if (!fixedX) {
            double lo = xmin;
            double hi = xmax;
            for (Ser s : series) {
                for (double v : s.xs) {
                    if (!Double.isFinite(v)) continue;
                    lo = Math.min(lo, v);
                    hi = Math.max(hi, v);
                }
            }
            for (Pt pt : pts) {
                if (!Double.isFinite(pt.x)) continue;
                lo = Math.min(lo, pt.x);
                hi = Math.max(hi, pt.x);
            }
            if (lo < xmin || hi > xmax) {
                double span = Math.max(1e-9, hi - lo);
                xmin = lo - span * 0.06;
                xmax = hi + span * 0.06;
                double st = niceStep((xmax - xmin) / 4d);
                xmin = Math.floor(xmin / st + 1e-9) * st;
                xmax = Math.ceil(xmax / st - 1e-9) * st;
            }
        }
        if (!fixedY) {
            double[] vals = new double[4200];
            int vn = 0;
            for (Fn f : fns) {
                int samples = 320;
                for (int i = 0; i <= samples && vn < vals.length; i++) {
                    double xv = xmin + (xmax - xmin) * i / samples;
                    double yv = f.eval.eval(xv);
                    if (!Double.isFinite(yv) || Math.abs(yv) > 1e12) continue;
                    vals[vn++] = yv;
                }
            }
            for (Ser s : series) {
                for (double yv : s.ys) {
                    if (!Double.isFinite(yv) || Math.abs(yv) > 1e12 || vn >= vals.length) continue;
                    vals[vn++] = yv;
                }
            }
            for (Pt pt : pts) {
                if (!Double.isFinite(pt.y) || Math.abs(pt.y) > 1e12 || vn >= vals.length) continue;
                vals[vn++] = pt.y;
            }
            double lo;
            double hi;
            if (vn == 0) {
                lo = -1d;
                hi = 1d;
            } else {
                Arrays.sort(vals, 0, vn);
                lo = vals[0];
                hi = vals[vn - 1];
                if (vn > 8) {
                    double p2 = vals[(int) Math.floor(vn * 0.02)];
                    double p98 = vals[Math.min(vn - 1, (int) Math.floor(vn * 0.98))];
                    if (p98 - p2 > 1e-9 && (hi - lo) > 4d * (p98 - p2)) {
                        lo = p2;
                        hi = p98;
                    }
                }
            }
            if (!(hi > lo)) {
                lo = lo - 1d;
                hi = lo + 2d;
            }
            double span = hi - lo;
            if (span < 1e-9) {
                lo -= 1d;
                hi += 1d;
                span = hi - lo;
            }
            lo -= span * 0.08d;
            hi += span * 0.08d;
            double st = niceStep((hi - lo) / 4d);
            double nlo = Math.floor(lo / st + 1e-9) * st;
            double nhi = Math.ceil(hi / st - 1e-9) * st;
            if (nhi > nlo) {
                lo = nlo;
                hi = nhi;
            }
            ymin = lo;
            ymax = hi;
        }
        if (!(ymax > ymin)) {
            ymin = -1d;
            ymax = 1d;
        }
        if (!Double.isFinite(ymin) || !Double.isFinite(ymax)) {
            ymin = -1d;
            ymax = 1d;
        }
    }

    private void composeTitle() {
        if (title != null && !title.isEmpty()) return;
        if (fns.size() == 1) {
            title = "y = " + fns.get(0).expr;
        } else if (fns.size() == 2) {
            title = "y = " + fns.get(0).expr + " \u4e0e y = " + fns.get(1).expr;
        } else if (fns.size() > 2) {
            title = "\u51fd\u6570\u56fe\u50cf";
        } else {
            title = "";
        }
    }

    private void computeLayout() {
        float titleFs = spToDp(13.5f);
        float tickFs = spToDp(9f);
        titleBlock = (title == null || title.isEmpty()) ? 0f : titleFs * 1.3f + 6f;

        int xTicks = Math.max(3, (int) (designW / 62f));
        int yTicks = Math.max(3, (int) (designH / 46f));
        stepX = niceStep((xmax - xmin) / xTicks);
        stepY = niceStep((ymax - ymin) / yTicks);
        // Never let a "nice" step flood the axis: coarsen until the tick count is sane.
        for (int guard = 0; guard < 6 && (xmax - xmin) / stepX > 16d; guard++) {
            stepX = niceStep(stepX * 2.5d);
        }
        for (int guard = 0; guard < 6 && (ymax - ymin) / stepY > 12d; guard++) {
            stepY = niceStep(stepY * 2.5d);
        }
        if (!(stepX > 0d) || !Double.isFinite(stepX)) stepX = (xmax - xmin) / 5d;
        if (!(stepY > 0d) || !Double.isFinite(stepY)) stepY = (ymax - ymin) / 5d;

        tickPaint.setTextSize(tickFs);
        float maxYW = 0f;
        double startY = Math.ceil(ymin / stepY - 1e-9) * stepY;
        int count = (int) Math.floor((ymax - startY) / stepY + 1e-9) + 1;
        if (count > 80) count = 80;
        for (int i = 0; i < count; i++) {
            double v = startY + i * stepY;
            if (v > ymax + 1e-9) break;
            maxYW = Math.max(maxYW, tickPaint.measureText(fmtTick(v, stepY)));
        }
        float left = Math.max(30f, maxYW + 16f);
        if (!ylabel.isEmpty()) left = Math.max(left, 34f);
        float bottomLabels = tickFs * 1.25f + 6f;
        float axisLabelH = xlabel.isEmpty() ? 0f : spToDp(10f) * 1.45f;

        plotLeft = left;
        plotRight = Math.max(plotLeft + 80f, designW - PAD_RIGHT);
        plotTop = PAD_TOP + titleBlock;
        plotBottom = designH - PAD_BOTTOM - bottomLabels - axisLabelH;
        if (plotBottom < plotTop + 70f) {
            plotBottom = plotTop + 70f;
            designH = Math.max(designH, plotBottom + PAD_BOTTOM + bottomLabels + axisLabelH);
        }
        if (plotRight < plotLeft + 80f) {
            designW = plotLeft + 80f + PAD_RIGHT;
            plotRight = designW - PAD_RIGHT;
        }
        computeLegendLayout();
        if (legendBelow) {
            // Keep the axes where they are and grow the design downwards for the legend row.
            legendBelowTop = designH + 14f;
            designH = legendBelowTop + legendBoxH + 8f;
        }
    }

    private static double niceStep(double raw) {
        if (!(raw > 0d) || Double.isInfinite(raw) || Double.isNaN(raw)) return 1d;
        double exp = Math.floor(Math.log10(raw));
        double base = Math.pow(10d, exp);
        double f = raw / base;
        double nf;
        if (f <= 1.0000001d) nf = 1d;
        else if (f <= 2.0000001d) nf = 2d;
        else if (f <= 5.0000001d) nf = 5d;
        else nf = 10d;
        return nf * base;
    }

    private static String fmtTick(double v, double step) {
        if (!Double.isFinite(v)) return "";
        double magnitude = Math.abs(step) > 0d ? Math.abs(step) : 1d;
        if (Math.abs(v) < magnitude * 1e-6d) return "0";
        double av = Math.abs(v);
        if (av >= 1e6d || av < 1e-4d) {
            String s = String.format(Locale.US, "%.1e", v);
            return s.replace(".0e", "e");
        }
        int dec = 0;
        for (int d = 0; d <= 6; d++) {
            double scaled = magnitude * Math.pow(10d, d);
            dec = d;
            if (Math.abs(scaled - Math.rint(scaled)) < 1e-6d * Math.max(1d, Math.abs(scaled))) break;
        }
        String s = String.format(Locale.US, "%." + dec + "f", v);
        if (s.indexOf('.') >= 0) {
            while (s.endsWith("0")) s = s.substring(0, s.length() - 1);
            if (s.endsWith(".")) s = s.substring(0, s.length() - 1);
        }
        if (s.equals("-0")) s = "0";
        return s;
    }

    private float mapX(double x) {
        double span = xmax - xmin;
        if (!(span > 0d)) span = 1d;
        return (float) (plotLeft + (x - xmin) / span * (plotRight - plotLeft));
    }

    private float mapY(double y) {
        double span = ymax - ymin;
        if (!(span > 0d)) span = 1d;
        return (float) (plotBottom - (y - ymin) / span * (plotBottom - plotTop));
    }

    // --------------------------------------------------------------- drawing

    private void drawGrid(Canvas c) {
        if (showGrid) {
            gridPaint.setColor(Ui.alpha(p.divider, 0.6f));
            gridPaint.setStrokeWidth(0.8f);
            double start = Math.ceil(xmin / stepX - 1e-9) * stepX;
            int n = (int) Math.floor((xmax - start) / stepX + 1e-9) + 1;
            if (n > 80) n = 80;
            for (int i = 0; i < n; i++) {
                double v = start + i * stepX;
                if (v > xmax + 1e-9) break;
                if (Math.abs(v) < stepX * 1e-6) continue;
                float px = mapX(v);
                c.drawLine(px, plotTop, px, plotBottom, gridPaint);
            }
            start = Math.ceil(ymin / stepY - 1e-9) * stepY;
            n = (int) Math.floor((ymax - start) / stepY + 1e-9) + 1;
            if (n > 80) n = 80;
            for (int i = 0; i < n; i++) {
                double v = start + i * stepY;
                if (v > ymax + 1e-9) break;
                if (Math.abs(v) < stepY * 1e-6) continue;
                float py = mapY(v);
                c.drawLine(plotLeft, py, plotRight, py, gridPaint);
            }
        }
        framePaint.setColor(Ui.alpha(Ui.blend(p.divider, p.text3, 0.35f), 0.85f));
        framePaint.setStrokeWidth(0.9f);
        c.drawRect(plotLeft, plotTop, plotRight, plotBottom, framePaint);
    }

    private void drawAxes(Canvas c) {
        boolean zeroInY = ymin <= 0d && ymax >= 0d;
        boolean zeroInX = xmin <= 0d && xmax >= 0d;
        int axisColor = Ui.blend(p.text3, p.text, p.dark ? 0.45f : 0.3f);
        axisPaint.setColor(axisColor);
        axisPaint.setStrokeWidth(1.15f);
        float axisY = zeroInY ? mapY(0d) : (ymin > 0d ? plotBottom : plotTop);
        float axisX = zeroInX ? mapX(0d) : (xmin > 0d ? plotLeft : plotRight);
        axisY = clamp(axisY, plotTop, plotBottom);
        axisX = clamp(axisX, plotLeft, plotRight);
        c.drawLine(plotLeft, axisY, plotRight, axisY, axisPaint);
        c.drawLine(axisX, plotTop, axisX, plotBottom, axisPaint);
        arrowPaint.setColor(axisColor);
        drawAxisArrow(c, plotRight, axisY, 1f, 0f);
        drawAxisArrow(c, axisX, plotTop, 0f, -1f);
    }

    private void drawAxisArrow(Canvas c, float x, float y, float dx, float dy) {
        float size = 5.5f;
        float half = 3.2f;
        float px = -dy;
        float py = dx;
        arrowPath.reset();
        arrowPath.moveTo(x, y);
        arrowPath.lineTo(x - dx * size + px * half, y - dy * size + py * half);
        arrowPath.lineTo(x - dx * size - px * half, y - dy * size - py * half);
        arrowPath.close();
        c.drawPath(arrowPath, arrowPaint);
    }

    private void drawFunction(Canvas c, Fn f, int color) {
        buildCurve(f.eval);
        curvePaint.setColor(color);
        curvePaint.setStrokeWidth(1.9f);
        curvePaint.setPathEffect(null);
        c.drawPath(curvePath, curvePaint);
    }

    private void buildCurve(ExprEvaluator ev) {
        curvePath.reset();
        float x0 = plotLeft;
        float x1 = plotRight;
        float w = Math.max(1f, x1 - x0);
        float ph = Math.max(1f, plotBottom - plotTop);
        float step = Math.max(0.4f, w / 1400f);
        boolean started = false;
        float prevPy = 0f;
        int guard = 0;
        float px = x0;
        while (guard++ < 4000) {
            if (px > x1) px = x1;
            double xv = xmin + (px - x0) / w * (xmax - xmin);
            double yv = ev.eval(xv);
            boolean drawable = Double.isFinite(yv);
            float py = 0f;
            if (drawable) {
                py = mapY(yv);
                if (!Float.isFinite(py) || py < plotTop - ph * 1.5f || py > plotBottom + ph * 1.5f) {
                    drawable = false;
                }
            }
            if (drawable && started && Math.abs(py - prevPy) > ph * 1.8f) drawable = false;
            if (drawable) {
                if (!started) {
                    curvePath.moveTo(px, py);
                    started = true;
                } else {
                    curvePath.lineTo(px, py);
                }
                prevPy = py;
            } else {
                started = false;
            }
            if (px >= x1) break;
            px += step;
        }
    }

    private void drawSeries(Canvas c, Ser s, int color) {
        if (s.line) {
            curvePaint.setColor(color);
            curvePaint.setStrokeWidth(1.9f);
            curvePaint.setPathEffect(null);
            curvePath.reset();
            boolean started = false;
            float prevPy = 0f;
            float ph = Math.max(1f, plotBottom - plotTop);
            for (int i = 0; i < s.ys.length; i++) {
                double xv = s.xs[i];
                double yv = s.ys[i];
                if (!Double.isFinite(xv) || !Double.isFinite(yv)) {
                    started = false;
                    continue;
                }
                float px = mapX(xv);
                float py = mapY(yv);
                if (!Float.isFinite(px) || !Float.isFinite(py)) {
                    started = false;
                    continue;
                }
                if (started && Math.abs(py - prevPy) > ph * 1.8f) started = false;
                if (!started) {
                    curvePath.moveTo(px, py);
                    started = true;
                } else {
                    curvePath.lineTo(px, py);
                }
                prevPy = py;
            }
            c.drawPath(curvePath, curvePaint);
        }
        if (s.points) {
            dotPaint.setColor(color);
            dotRingPaint.setColor(Ui.alpha(p.bg, 0.9f));
            for (int i = 0; i < s.ys.length; i++) {
                float px = mapX(s.xs[i]);
                float py = mapY(s.ys[i]);
                if (!Float.isFinite(px) || !Float.isFinite(py)) continue;
                if (px < plotLeft - 6f || px > plotRight + 6f || py < plotTop - 6f || py > plotBottom + 6f) {
                    continue;
                }
                c.drawCircle(px, py, 4.1f, dotRingPaint);
                c.drawCircle(px, py, 2.9f, dotPaint);
            }
        }
    }

    private void drawDataPoint(Canvas c, Pt pt, int color) {
        float px = mapX(pt.x);
        float py = mapY(pt.y);
        if (!Float.isFinite(px) || !Float.isFinite(py)) return;
        if (px < plotLeft - 8f || px > plotRight + 8f || py < plotTop - 8f || py > plotBottom + 8f) {
            return;
        }
        dotPaint.setColor(color);
        dotRingPaint.setColor(Ui.alpha(p.bg, 0.9f));
        c.drawCircle(px, py, 4.7f, dotRingPaint);
        c.drawCircle(px, py, 3.4f, dotPaint);
        if (pt.label != null && !pt.label.isEmpty()) {
            textPaint.setTextSize(spToDp(9f));
            textPaint.setTextAlign(Paint.Align.LEFT);
            textPaint.setColor(p.text2);
            String label = ellipsize(textPaint, pt.label, 90f);
            float lx = Math.min(px + 6f, plotRight - 4f);
            float ly = Math.max(py - 5f, plotTop + spToDp(9f));
            float width = textPaint.measureText(label);
            if (lx + width > plotRight) lx = px - width - 6f;
            c.drawText(label, lx, ly, textPaint);
        }
    }

    private void drawTickLabels(Canvas c) {
        float tickFs = spToDp(9f);
        tickPaint.setTextSize(tickFs);
        tickPaint.setColor(p.text3);
        tickMarkPaint.setColor(Ui.alpha(p.text3, 0.85f));
        tickMarkPaint.setStrokeWidth(1f);

        tickPaint.setTextAlign(Paint.Align.CENTER);
        double start = Math.ceil(xmin / stepX - 1e-9) * stepX;
        int n = (int) Math.floor((xmax - start) / stepX + 1e-9) + 1;
        if (n > 120) n = 120;
        float lastRight = -1e9f;
        float baseline = plotBottom + tickFs * 1.15f + 2.5f;
        for (int i = 0; i < n; i++) {
            double v = start + i * stepX;
            if (v > xmax + 1e-9) break;
            float px = mapX(v);
            if (px < plotLeft - 0.5f || px > plotRight + 0.5f) continue;
            c.drawLine(px, plotBottom, px, plotBottom + 3f, tickMarkPaint);
            String label = fmtTick(v, stepX);
            float width = tickPaint.measureText(label);
            if (px - width / 2f < lastRight + 3f) continue;
            if (px + width / 2f > designW - 2f) continue;
            c.drawText(label, px, baseline, tickPaint);
            lastRight = px + width / 2f;
        }

        tickPaint.setTextAlign(Paint.Align.RIGHT);
        start = Math.ceil(ymin / stepY - 1e-9) * stepY;
        n = (int) Math.floor((ymax - start) / stepY + 1e-9) + 1;
        if (n > 120) n = 120;
        float lastTop = 1e9f;
        for (int i = 0; i < n; i++) {
            double v = start + i * stepY;
            if (v > ymax + 1e-9) break;
            float py = mapY(v);
            if (py < plotTop - 0.5f || py > plotBottom + 0.5f) continue;
            c.drawLine(plotLeft - 3f, py, plotLeft, py, tickMarkPaint);
            if (lastTop < 1e8f && py > lastTop - tickFs * 1.15f) continue;
            c.drawText(fmtTick(v, stepY), plotLeft - 6f, py + tickFs * 0.35f, tickPaint);
            lastTop = py;
        }
    }

    private void drawAxisLabels(Canvas c) {
        float fs = spToDp(10f);
        textPaint.setTextSize(fs);
        textPaint.setColor(p.text3);
        textPaint.setTextAlign(Paint.Align.CENTER);
        if (xlabel != null && !xlabel.isEmpty()) {
            String label = ellipsize(textPaint, xlabel, designW - 24f);
            // When the legend moved below the plot, the x label sits above it instead of on the edge.
            float baseline = legendBelow ? legendBelowTop - 9f : designH - 3f;
            c.drawText(label, (plotLeft + plotRight) / 2f, baseline, textPaint);
        }
        if (ylabel != null && !ylabel.isEmpty()) {
            String label = ellipsize(textPaint, ylabel, Math.max(40f, plotBottom - plotTop));
            c.save();
            c.translate(9f, (plotTop + plotBottom) / 2f);
            c.rotate(-90f);
            c.drawText(label, 0f, 3f, textPaint);
            c.restore();
        }
    }

    private void drawLegend(Canvas c) {
        if (!showLegend || legendCount <= 0) return;
        List<String> names = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        collectLegend(names, colors);
        int count = Math.min(legendCount, names.size());
        if (count <= 0) return;
        float fs = spToDp(9.5f);
        legendPaint.setTextSize(fs);
        float lineH = fs * 1.5f;
        if (legendBelow) {
            drawLegendRow(c, names, colors, count, fs, lineH);
        } else {
            drawLegendCorner(c, names, colors, count, fs, lineH);
        }
    }

    private void collectLegend(List<String> names, List<Integer> colors) {
        for (int i = 0; i < fns.size(); i++) {
            Fn f = fns.get(i);
            names.add(f.label.isEmpty() ? "y = " + f.expr : f.label);
            colors.add(ring[i % 6]);
        }
        for (int i = 0; i < series.size(); i++) {
            Ser s = series.get(i);
            names.add(s.label.isEmpty() ? "\u6570\u636e " + (i + 1) : s.label);
            colors.add(ring[(fns.size() + i) % 6]);
        }
    }

    /**
     * Resolves where the legend goes, once per layout: the emptiest of the four plot corners, or a
     * single horizontal row under the axes when the stacked box would cover too much of the plot.
     * The choice is stored in fields so drawing never re-runs the scoring.
     */
    private void computeLegendLayout() {
        legendBelow = false;
        legendBelowTop = 0f;
        legendBoxW = 0f;
        legendBoxH = 0f;
        legendTextCap = LEGEND_TEXT_CAP;
        legendCorner = 0;
        legendCount = 0;
        if (!showLegend) return;
        List<String> names = new ArrayList<>();
        List<Integer> colors = new ArrayList<>();
        collectLegend(names, colors);
        int total = names.size();
        if (total == 0) return;

        float fs = spToDp(9.5f);
        legendPaint.setTextSize(fs);
        float lineH = fs * 1.5f;
        float pad = LEGEND_PAD;
        float plotW = Math.max(1f, plotRight - plotLeft);
        float plotH = Math.max(1f, plotBottom - plotTop);

        // Stacked box: trim trailing entries until it fits the plot height (existing behaviour).
        int count = total;
        float boxW;
        float boxH;
        while (true) {
            float maxText = 0f;
            for (int i = 0; i < count; i++) {
                maxText = Math.max(maxText, legendPaint.measureText(
                        ellipsize(legendPaint, names.get(i), LEGEND_TEXT_CAP)));
            }
            boxW = pad * 2f + LEGEND_SAMPLE + LEGEND_GAP + maxText;
            boxH = pad * 2f + lineH * count;
            if (boxH <= plotH - 12f || count <= 1) break;
            count--;
        }
        boolean tooWide = boxW > plotW * LEGEND_MAX_PLOT_SHARE || boxW > plotW - 12f;
        if (tooWide) {
            // One horizontal row below the axes: it cannot occlude the plot at all.
            float cap = legendRowTextCap(total, pad);
            if (cap >= LEGEND_MIN_ROW_TEXT) {
                legendBelow = true;
                legendCount = total;
                legendTextCap = cap;
                legendBoxH = pad * 2f + lineH;
                float rowW = pad * 2f;
                for (int i = 0; i < total; i++) {
                    if (i > 0) rowW += LEGEND_ITEM_GAP;
                    rowW += LEGEND_SAMPLE + LEGEND_GAP
                            + legendPaint.measureText(ellipsize(legendPaint, names.get(i), cap));
                }
                legendBoxW = Math.min(rowW, designW - 2f * LEGEND_MARGIN);
                // computeLayout() finalises legendBelowTop and grows designH around this box.
                return;
            }
        }
        if (boxH <= 0f || boxH > plotH - 12f) return;
        legendCount = count;
        legendBoxW = boxW;
        legendBoxH = boxH;
        legendTextCap = LEGEND_TEXT_CAP;
        legendCorner = chooseLegendCorner(boxW, boxH);
    }

    /**
     * Picks the corner whose legend rectangle covers the fewest curve samples / series points /
     * data points (with a length penalty for covering an axis line). Ties keep top-right, i.e. the
     * historical position. Order: 0=top-right, 1=top-left, 2=bottom-right, 3=bottom-left.
     */
    private int chooseLegendCorner(float boxW, float boxH) {
        Samples samples = legendSamples();
        float m = LEGEND_MARGIN;
        float best = Float.MAX_VALUE;
        int bestIdx = 0;
        for (int i = 0; i < 4; i++) {
            float x0;
            float y0;
            switch (i) {
                case 1: // top-left
                    x0 = plotLeft + m;
                    y0 = plotTop + m;
                    break;
                case 2: // bottom-right
                    x0 = plotRight - boxW - m;
                    y0 = plotBottom - boxH - m;
                    break;
                case 3: // bottom-left
                    x0 = plotLeft + m;
                    y0 = plotBottom - boxH - m;
                    break;
                default: // top-right
                    x0 = plotRight - boxW - m;
                    y0 = plotTop + m;
                    break;
            }
            float score = legendOcclusion(samples, x0, y0, x0 + boxW, y0 + boxH);
            if (score < best - 1e-3f) {
                best = score;
                bestIdx = i;
            }
        }
        return bestIdx;
    }

    /** Weighted count of drawn marks under a rectangle; axes cost by the length they would lose. */
    private float legendOcclusion(Samples samples, float x0, float y0, float x1, float y1) {
        float pad = 4f;
        float left = x0 - pad;
        float right = x1 + pad;
        float top = y0 - pad;
        float bottom = y1 + pad;
        float score = 0f;
        for (int i = 0; i < samples.n; i++) {
            float px = samples.xs[i];
            float py = samples.ys[i];
            if (px >= left && px <= right && py >= top && py <= bottom) score += 1f;
        }
        boolean zeroInY = ymin <= 0d && ymax >= 0d;
        boolean zeroInX = xmin <= 0d && xmax >= 0d;
        float axisY = zeroInY ? mapY(0d) : (ymin > 0d ? plotBottom : plotTop);
        float axisX = zeroInX ? mapX(0d) : (xmin > 0d ? plotLeft : plotRight);
        if (y0 <= axisY && axisY <= y1) score += (x1 - x0) * 0.45f;
        if (x0 <= axisX && axisX <= x1) score += (y1 - y0) * 0.45f;
        return score;
    }

    /** Screen-space samples of every drawn mark: curve samples, series points and data points. */
    private Samples legendSamples() {
        Samples s = new Samples();
        float ph = Math.max(1f, plotBottom - plotTop);
        int samples = (int) Math.max(120f, Math.min(240f, (plotRight - plotLeft) / 1.5f));
        for (int fi = 0; fi < fns.size(); fi++) {
            ExprEvaluator ev = fns.get(fi).eval;
            for (int i = 0; i <= samples; i++) {
                double xv = xmin + (xmax - xmin) * i / (double) samples;
                double yv = ev.eval(xv);
                if (!Double.isFinite(yv)) continue;
                float px = mapX(xv);
                float py = mapY(yv);
                if (!Float.isFinite(px) || !Float.isFinite(py)) continue;
                if (py < plotTop - ph || py > plotBottom + ph) continue;
                s.add(px, py);
            }
        }
        for (int si = 0; si < series.size(); si++) {
            Ser ser = series.get(si);
            int n = ser.ys.length;
            int stride = Math.max(1, n / 240);
            for (int i = 0; i < n; i += stride) {
                double xv = ser.xs[i];
                double yv = ser.ys[i];
                if (!Double.isFinite(xv) || !Double.isFinite(yv)) continue;
                float px = mapX(xv);
                float py = mapY(yv);
                if (!Float.isFinite(px) || !Float.isFinite(py)) continue;
                if (py < plotTop - ph || py > plotBottom + ph) continue;
                s.add(px, py);
            }
        }
        for (int pi = 0; pi < pts.size(); pi++) {
            Pt pt = pts.get(pi);
            float px = mapX(pt.x);
            float py = mapY(pt.y);
            if (!Float.isFinite(px) || !Float.isFinite(py)) continue;
            if (px < plotLeft - 8f || px > plotRight + 8f) continue;
            if (py < plotTop - 8f || py > plotBottom + 8f) continue;
            s.add(px, py);
        }
        return s;
    }

    /** Widest text each entry may have in the single-row legend, or <= 0 when it cannot fit. */
    private float legendRowTextCap(int count, float pad) {
        if (count <= 0) return 0f;
        float avail = designW - 2f * LEGEND_MARGIN - pad * 2f;
        float fixed = count * (LEGEND_SAMPLE + LEGEND_GAP) + (count - 1) * LEGEND_ITEM_GAP;
        return (avail - fixed) / count;
    }

    private void drawLegendCorner(Canvas c, List<String> names, List<Integer> colors,
                                  int count, float fs, float lineH) {
        float bx;
        float by;
        switch (legendCorner) {
            case 1:
                bx = plotLeft + LEGEND_MARGIN;
                by = plotTop + LEGEND_MARGIN;
                break;
            case 2:
                bx = plotRight - legendBoxW - LEGEND_MARGIN;
                by = plotBottom - legendBoxH - LEGEND_MARGIN;
                break;
            case 3:
                bx = plotLeft + LEGEND_MARGIN;
                by = plotBottom - legendBoxH - LEGEND_MARGIN;
                break;
            default:
                bx = plotRight - legendBoxW - LEGEND_MARGIN;
                by = plotTop + LEGEND_MARGIN;
                break;
        }
        drawLegendBox(c, bx, by, legendBoxW, legendBoxH);
        legendPaint.setTextAlign(Paint.Align.LEFT);
        for (int i = 0; i < count; i++) {
            float ly = by + LEGEND_PAD + lineH * (i + 0.5f);
            drawLegendSample(c, colors.get(i), bx + LEGEND_PAD, ly);
            legendPaint.setColor(p.text2);
            c.drawText(ellipsize(legendPaint, names.get(i), legendTextCap),
                    bx + LEGEND_PAD + LEGEND_SAMPLE + LEGEND_GAP, ly + fs * 0.35f, legendPaint);
        }
    }

    private void drawLegendRow(Canvas c, List<String> names, List<Integer> colors,
                               int count, float fs, float lineH) {
        String[] shown = new String[count];
        float[] widths = new float[count];
        float rowW = LEGEND_PAD * 2f;
        for (int i = 0; i < count; i++) {
            shown[i] = ellipsize(legendPaint, names.get(i), legendTextCap);
            widths[i] = legendPaint.measureText(shown[i]);
            if (i > 0) rowW += LEGEND_ITEM_GAP;
            rowW += LEGEND_SAMPLE + LEGEND_GAP + widths[i];
        }
        float bx = Math.max(LEGEND_MARGIN, (designW - Math.min(rowW, legendBoxW)) / 2f);
        float by = legendBelowTop;
        float boxH = LEGEND_PAD * 2f + lineH;
        drawLegendBox(c, bx, by, Math.min(rowW, legendBoxW), boxH);
        legendPaint.setTextAlign(Paint.Align.LEFT);
        float x = bx + LEGEND_PAD;
        float ly = by + LEGEND_PAD + lineH * 0.5f;
        for (int i = 0; i < count; i++) {
            if (i > 0) x += LEGEND_ITEM_GAP;
            drawLegendSample(c, colors.get(i), x, ly);
            x += LEGEND_SAMPLE + LEGEND_GAP;
            legendPaint.setColor(p.text2);
            c.drawText(shown[i], x, ly + fs * 0.35f, legendPaint);
            x += widths[i];
        }
    }

    private void drawLegendBox(Canvas c, float x, float y, float w, float h) {
        if (!(w > 0f) || !(h > 0f)) return;
        rect.set(x, y, x + w, y + h);
        // Opaque enough that curves never show through: the legend must not look like plot content.
        legendBgPaint.setColor(Ui.alpha(p.surface, 0.96f));
        c.drawRoundRect(rect, 8f, 8f, legendBgPaint);
        legendBorderPaint.setColor(p.divider);
        legendBorderPaint.setStrokeWidth(1f);
        c.drawRoundRect(rect, 8f, 8f, legendBorderPaint);
    }

    private void drawLegendSample(Canvas c, int color, float x, float y) {
        legendLinePaint.setColor(color);
        legendLinePaint.setStrokeWidth(2f);
        c.drawLine(x, y, x + LEGEND_SAMPLE, y, legendLinePaint);
    }

    private void drawTitle(Canvas c) {
        if (title == null || title.isEmpty()) return;
        float fs = spToDp(13.5f);
        titlePaint.setTextSize(fs);
        titlePaint.setColor(p.text);
        String shown = ellipsize(titlePaint, title.replace("\n", " "), designW - 24f);
        c.drawText(shown, designW / 2f, PAD_TOP + fs * 1.05f, titlePaint);
    }

    private static float clamp(float v, float lo, float hi) {
        if (lo > hi) {
            float t = lo;
            lo = hi;
            hi = t;
        }
        return v < lo ? lo : (v > hi ? hi : v);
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

    // ---------------------------------------------------------------- models

    /** Growable list of screen-space sample points used for legend corner scoring. */
    private static final class Samples {
        float[] xs = new float[512];
        float[] ys = new float[512];
        int n;

        void add(float x, float y) {
            if (n == xs.length) {
                xs = Arrays.copyOf(xs, n * 2);
                ys = Arrays.copyOf(ys, n * 2);
            }
            xs[n] = x;
            ys[n] = y;
            n++;
        }
    }

    private static final class Fn {
        final String expr;
        final String label;
        final ExprEvaluator eval;

        Fn(String expr, String label, ExprEvaluator eval) {
            this.expr = expr;
            this.label = label;
            this.eval = eval;
        }
    }

    private static final class Pt {
        final double x;
        final double y;
        final String label;

        Pt(double x, double y, String label) {
            this.x = x;
            this.y = y;
            this.label = label == null ? "" : label;
        }
    }

    private static final class Ser {
        final double[] xs;
        final double[] ys;
        final String label;
        final boolean line;
        final boolean points;

        Ser(double[] xs, double[] ys, String label, boolean line, boolean points) {
            this.xs = xs;
            this.ys = ys;
            this.label = label == null ? "" : label.trim();
            this.line = line;
            this.points = points;
        }
    }
}