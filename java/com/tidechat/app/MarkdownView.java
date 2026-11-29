package com.tidechat.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A small, dependency-free Markdown renderer tuned for chat answers. */
public class MarkdownView extends LinearLayout {
    public interface LinkHandler {
        void onLink(String url);
        void onCitation(int number);
    }

    private final Context context;
    private final Palette p;
    private final float scale;
    private final LinkHandler linkHandler;

    private static final Pattern ORDERED = Pattern.compile("^(\\s*)(\\d+)[.)]\\s+(.*)$");
    private static final Pattern BULLET = Pattern.compile("^(\\s*)[-*+]\\s+(.*)$");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]*)]\\(([^)\\s]+)\\)");
    private static final Pattern BARE_URL = Pattern.compile("(https?://[^\\s<>()\\]]+)");
    private static final Pattern CITATION = Pattern.compile("\\[(\\d{1,3})]");
    private String lastMathKey = "";

    public MarkdownView(Context c, Palette palette, LinkHandler handler) {
        super(c);
        context = c;
        p = palette;
        scale = new Prefs(c).fontScale();
        linkHandler = handler;
        setOrientation(VERTICAL);
    }

    public void render(String markdown) {
        removeAllViews();
        if (markdown == null) return;
        String text = markdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = text.split("\n", -1);
        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                i++;
                continue;
            }
            if (trimmed.startsWith("$$") || trimmed.startsWith("\\[")) {
                boolean bracket = trimmed.startsWith("\\[");
                String open = bracket ? "\\[" : "$$";
                String close = bracket ? "\\]" : "$$";
                List<String> math = new ArrayList<>();
                String first = trimmed.substring(open.length());
                if (first.endsWith(close) && first.length() >= close.length()) {
                    math.add(first.substring(0, first.length() - close.length()).trim());
                    i++;
                } else if (first.contains(close)) {
                    math.add(first.substring(0, first.indexOf(close)));
                    i++;
                } else {
                    math.add(first);
                    i++;
                    while (i < lines.length) {
                        String cur = lines[i].trim();
                        int at = cur.indexOf(close);
                        if (at >= 0) {
                            math.add(cur.substring(0, at));
                            i++;
                            break;
                        }
                        math.add(lines[i]);
                        i++;
                    }
                }
                addMathBlock(String.join("\n", math).trim());
                continue;
            }
            if (trimmed.startsWith("```") || trimmed.startsWith("~~~")) {
                String fence = trimmed.substring(0, 3);
                String lang = trimmed.substring(3).trim().toLowerCase(Locale.ROOT);
                int langEnd = lang.indexOf(' ');
                if (langEnd > 0) lang = lang.substring(0, langEnd);
                List<String> code = new ArrayList<>();
                i++;
                while (i < lines.length) {
                    String current = lines[i];
                    if (current.trim().startsWith(fence)) {
                        i++;
                        break;
                    }
                    code.add(current);
                    i++;
                }
                String body = String.join("\n", code);
                if (handleSpecialBlock(lang, body)) continue;
                lastMathKey = "";
                addCode(body, lang);
                continue;
            }
            lastMathKey = "";
            if (trimmed.startsWith("#")) {
                int level = 0;
                while (level < trimmed.length() && trimmed.charAt(level) == '#') level++;
                if (level <= 6 && level < trimmed.length() && trimmed.charAt(level) == ' ') {
                    addHeading(trimmed.substring(level).trim(), level);
                    i++;
                    continue;
                }
            }
            if (trimmed.equals("---") || trimmed.equals("***") || trimmed.equals("___")) {
                addRule();
                i++;
                continue;
            }
            if (trimmed.startsWith(">")) {
                List<String> quote = new ArrayList<>();
                while (i < lines.length && lines[i].trim().startsWith(">")) {
                    String q = lines[i].trim();
                    q = q.substring(1);
                    if (q.startsWith(" ")) q = q.substring(1);
                    quote.add(q);
                    i++;
                }
                addQuote(String.join("\n", quote));
                continue;
            }
            if (trimmed.startsWith("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1])) {
                List<String> table = new ArrayList<>();
                table.add(trimmed);
                i += 2;
                while (i < lines.length && lines[i].trim().startsWith("|")) {
                    table.add(lines[i].trim());
                    i++;
                }
                addTable(table);
                continue;
            }
            if (BULLET.matcher(line).matches() || ORDERED.matcher(line).matches()) {
                int consumed = addList(lines, i);
                i += consumed;
                continue;
            }
            // paragraph: stop at a blank line or at the start of another block
            List<String> para = new ArrayList<>();
            while (i < lines.length) {
                String pl = lines[i];
                String pt = pl.trim();
                if (pt.isEmpty()) break;
                if (pt.startsWith("```") || pt.startsWith("~~~") || pt.startsWith("#")
                        || pt.startsWith(">") || pt.startsWith("$$") || pt.startsWith("\\[")
                        || BULLET.matcher(pl).matches()
                        || ORDERED.matcher(pl).matches() || pt.equals("---")) break;
                if (pt.startsWith("|") && i + 1 < lines.length && isTableSeparator(lines[i + 1])) break;
                para.add(pl);
                i++;
            }
            if (!para.isEmpty()) addParagraph(String.join("\n", para));
        }
    }

    /** Renders blocks the app knows how to draw itself. Returns true when handled. */
    private boolean handleSpecialBlock(String lang, String body) {
        String l = lang == null ? "" : lang.trim().toLowerCase(Locale.ROOT);
        if (l.equals("math") || l.equals("latex") || l.equals("tex") || l.equals("katex")) {
            addMathBlock(body.trim());
            return true;
        }
        if (l.equals("docx") || l.equals("xlsx") || l.equals("pptx") || l.equals("pdf")) {
            return addDocument(l, body);
        }
        if (l.equals("html") || l.equals("htm") || l.equals("xhtml") || l.equals("web")) {
            return addHtml(body);
        }
        if (l.equals("flowchart") || l.equals("flow") || l.equals("diagram") || l.equals("mermaid")) {
            return addDiagram("flowchart", body);
        }
        if (l.equals("mindmap") || l.equals("mind")) {
            return addDiagram("mindmap", body);
        }
        if (l.equals("plot") || l.equals("function") || l.equals("curve")) {
            return addDiagram("plot", body);
        }
        if (l.equals("scatter") || l.equals("points")) {
            return addDiagram("scatter", body);
        }
        // The model sometimes labels its blocks json/yaml/plain: sniff the payload instead.
        if (l.isEmpty() || l.equals("json") || l.equals("jsonc") || l.equals("yaml")
                || l.equals("graph") || l.equals("chart") || l.equals("tree")
                || l.equals("js") || l.equals("javascript") || l.equals("mmd")) {
            String detected = detectBlockType(body);
            if (detected != null) {
                if (detected.startsWith("doc:")) return addDocument("", body);
                return addDiagram(detected, body);
            }
        }
        return false;
    }

    /** Figures out what a JSON/text payload is from its shape. */
    private static String detectBlockType(String body) {
        if (body == null) return null;
        String t = body.trim();
        if (t.isEmpty() || t.length() > 200_000) return null;
        if (!t.startsWith("{")) {
            if (t.startsWith("flowchart") || t.startsWith("graph ") || t.contains("-->")) return "flowchart";
            return null;
        }
        try {
            JSONObject o = new JSONObject(t);
            if (o.has("nodes") || o.has("edges")) return "flowchart";
            if (o.has("root") || (o.has("children") && !o.has("sections"))) return "mindmap";
            if (o.has("functions") || o.has("series") || o.has("points")
                    || (o.has("xmin") && o.has("xmax"))) {
                if (o.has("series") && !o.has("functions")) return "scatter";
                return "plot";
            }
            if (o.has("sections")) return "doc:";
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    /** 网页围栏：只认已经闭合的完整文档（流式过程中先按代码块显示，闭合后再换成卡片）。 */
    private boolean addHtml(String body) {
        String raw = body == null ? "" : body.trim();
        if (raw.isEmpty()) return false;
        String lower = raw.toLowerCase(Locale.ROOT);
        if (!lower.contains("</html>") && !lower.contains("</body>")) return false;
        HtmlPreviewView view = new HtmlPreviewView(context, p);
        view.render(raw);
        if (!view.isValid()) return false;
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, 10);
        lp.bottomMargin = Ui.dp(context, 4);
        addView(view, lp);
        return true;
    }

    private void addMathBlock(String latex) {
        if (latex.isEmpty()) return;
        String key = latex.replaceAll("\\\\[,;!:]", " ").replaceAll("\\s+", " ").trim();
        if (key.equals(lastMathKey)) return;
        lastMathKey = key;
        MathFormula parsed = MathFormula.parse(latex);
        if (parsed == null) {
            addCode(latex, "latex");
            return;
        }
        MathView view = new MathView(context, p);
        view.setTextSizeSp(17.5f * scale);
        view.setLatex(latex);
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(Ui.dp(context, 8), Ui.dp(context, 10), Ui.dp(context, 8), Ui.dp(context, 10));
        box.addView(view, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, 8);
        lp.bottomMargin = Ui.dp(context, 2);
        addView(box, lp);
    }

    private boolean addDiagram(String type, String source) {
        String trimmed = source == null ? "" : source.trim();
        if (trimmed.isEmpty()) return false;
        View view;
        String title;
        if ("flowchart".equals(type)) {
            DiagramView dv = new DiagramView(context, p, "flowchart", trimmed);
            if (!dv.isValid()) return false;
            view = dv;
            title = "流程图";
        } else if ("mindmap".equals(type)) {
            DiagramView dv = new DiagramView(context, p, "mindmap", trimmed);
            if (!dv.isValid()) return false;
            view = dv;
            title = "思维导图";
        } else if ("plot".equals(type)) {
            PlotView pv = new PlotView(context, p, "plot", trimmed);
            if (!pv.isValid()) return false;
            view = pv;
            title = "函数图像";
        } else {
            PlotView pv = new PlotView(context, p, "scatter", trimmed);
            if (!pv.isValid()) return false;
            view = pv;
            title = "数据图";
        }
        String heading = jsonTitle(trimmed);
        final String baseName = (heading == null || heading.isEmpty() ? title : heading);

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(VERTICAL);
        card.setBackground(Ui.bgStroke(p.surface, p.divider, 0.8f, 14, context));

        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 6), Ui.dp(context, 4));
        TextView label = Ui.text(context, baseName, 12.5f, p.text2, true);
        label.setSingleLine(true);
        header.addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        TextView copy = actionLabel("复制");
        copy.setOnClickListener(v -> copyText(trimmed));
        header.addView(copy);
        TextView save = actionLabel("存图");
        save.setOnClickListener(v -> exportDiagram(view, baseName));
        header.addView(save);
        card.addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        int availableWidthPx = Math.max(Ui.dp(context, 240), Ui.screenWidth(context) - Ui.dp(context, 32));
        int height = view instanceof DiagramView
                ? ((DiagramView) view).contentHeightDp(availableWidthPx)
                : ((PlotView) view).contentHeightDp(availableWidthPx);
        if (height <= 0) height = 220;
        view.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, height)));
        card.addView(view, new LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(context, height)));

        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, 10);
        addView(card, lp);
        return true;
    }

    private boolean addDocument(String format, String json) {
        String spec = json == null ? "" : json.trim();
        if (!spec.startsWith("{")) return false;
        String title = "文档";
        try {
            JSONObject obj = new JSONObject(spec);
            String t = obj.optString("title", "");
            if (!t.trim().isEmpty()) title = t.trim();
            if (!obj.has("sections") && !obj.has("title")) return false;
        } catch (Exception e) {
            return false;
        }
        final String specJson = spec;
        final String heading = title;

        LinearLayout card = new LinearLayout(context);
        card.setOrientation(VERTICAL);
        card.setBackground(Ui.bgStroke(p.surface, p.divider, 0.8f, 14, context));
        card.setPadding(Ui.dp(context, 12), Ui.dp(context, 11), Ui.dp(context, 12), Ui.dp(context, 11));

        LinearLayout top = new LinearLayout(context);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayoutBox iconBox = new FrameLayoutBox(context, p);
        IconView icon = new IconView(context).glyph(IconView.Glyph.FILE).color(p.accent);
        iconBox.add(icon, 18);
        top.addView(iconBox.view, new LayoutParams(Ui.dp(context, 34), Ui.dp(context, 34)));
        LinearLayout textBox = new LinearLayout(context);
        textBox.setOrientation(VERTICAL);
        LayoutParams tlp = new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = Ui.dp(context, 10);
        top.addView(textBox, tlp);
        TextView name = Ui.text(context, heading, 14.5f, p.text, true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        textBox.addView(name);
        TextView sub = Ui.text(context, format.isEmpty()
                ? "选择格式，在本地生成文件（不会上传）"
                : formatName(format) + " · 本地生成，不上传", 11.5f, p.text3, false);
        sub.setPadding(0, Ui.dp(context, 2), 0, 0);
        textBox.addView(sub);
        card.addView(top);

        final TextView status = Ui.text(context, "点下方按钮生成并保存", 12, p.text3, false);
        LayoutParams slp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(context, 9);
        card.addView(status, slp);

        final LinearLayout actions = new LinearLayout(context);
        actions.setOrientation(HORIZONTAL);
        actions.setPadding(0, Ui.dp(context, 10), 0, 0);
        if (format.isEmpty()) {
            String[] formats = {"docx", "xlsx", "pptx", "pdf"};
            for (int i = 0; i < formats.length; i++) {
                final String fmt = formats[i];
                TextView chip = secondaryButton(shortName(fmt));
                if (i == 0) {
                    LayoutParams noMargin = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                    chip.setLayoutParams(noMargin);
                }
                chip.setOnClickListener(v -> generateDocument(fmt, specJson, heading, status, actions));
                actions.addView(chip);
            }
        } else {
            TextView generate = primaryButton("生成并保存");
            generate.setOnClickListener(v -> generateDocument(format, specJson, heading, status, actions));
            actions.addView(generate);
        }
        card.addView(actions);

        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, 10);
        addView(card, lp);
        return true;
    }

    private void generateDocument(String format, String spec, String title,
                                  TextView status, LinearLayout actions) {
        status.setText("正在生成 " + formatName(format) + " …");
        new Thread(() -> {
            try {
                DocWriter.Result result = DocWriter.generate(context, format, spec);
                File internal = FileShare.saveInternal(context, result.fileName, result.data, "docs");
                String where = FileShare.saveDownloads(context, result.fileName, result.mime, result.data);
                post(() -> {
                    status.setText("已生成 " + result.fileName + "（"
                            + readableSize(result.data.length) + "）"
                            + (where == null ? "" : "\n已保存到 " + where));
                    status.setTextColor(p.accent);
                    actions.removeAllViews();
                    TextView open = primaryButton("打开");
                    open.setOnClickListener(v -> FileShare.viewFile(context, internal, result.mime));
                    actions.addView(open);
                    TextView share = secondaryButton("分享");
                    share.setOnClickListener(v -> FileShare.shareFile(context, internal, result.mime, "分享文档"));
                    actions.addView(share);
                });
            } catch (Throwable e) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                post(() -> {
                    status.setText("生成失败：" + msg);
                    status.setTextColor(p.danger);
                });
            }
        }, "doc-writer").start();
    }

    private static String formatName(String format) {
        switch (format) {
            case "docx": return "Word 文档";
            case "xlsx": return "Excel 表格";
            case "pptx": return "PPT 演示";
            case "pdf": return "PDF 文档";
            default: return format.toUpperCase(Locale.ROOT);
        }
    }

    private static String shortName(String format) {
        switch (format) {
            case "docx": return "Word";
            case "xlsx": return "Excel";
            case "pptx": return "PPT";
            case "pdf": return "PDF";
            default: return format.toUpperCase(Locale.ROOT);
        }
    }

    private static String readableSize(int bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return Math.max(1, bytes / 1024) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / 1024f / 1024f);
    }

    private static String jsonTitle(String spec) {
        try {
            JSONObject obj = new JSONObject(spec);
            String t = obj.optString("title", "");
            return t == null ? "" : t.trim();
        } catch (Exception e) {
            return "";
        }
    }

    private void exportDiagram(View view, String name) {
        Bitmap bmp = null;
        try {
            if (view instanceof DiagramView) bmp = ((DiagramView) view).renderBitmap(2f);
            else if (view instanceof PlotView) bmp = ((PlotView) view).renderBitmap(2f);
        } catch (Throwable ignored) {}
        if (bmp == null) {
            Ui.toast(context, "导出图片失败");
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 100, out);
        bmp.recycle();
        String fileName = FileShare.safeName(name) + ".png";
        String where = FileShare.saveDownloads(context, fileName, "image/png", out.toByteArray());
        if (where == null) {
            try {
                File f = FileShare.saveInternal(context, fileName, out.toByteArray(), "exports");
                Ui.toast(context, "已保存到 " + f.getAbsolutePath());
            } catch (Exception e) {
                Ui.toast(context, "保存图片失败");
            }
        } else {
            Ui.toast(context, "已保存到 " + where);
        }
    }

    private TextView actionLabel(String text) {
        TextView v = Ui.text(context, text, 12, p.text2, false);
        v.setPadding(Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4));
        v.setBackground(Ui.rippleBg(context, 0x00000000, 8, Ui.alpha(p.text, 0.08f)));
        v.setClickable(true);
        return v;
    }

    private TextView primaryButton(String text) {
        TextView v = Ui.text(context, text, 13, 0xFFFFFFFF, true);
        v.setPadding(Ui.dp(context, 16), Ui.dp(context, 8), Ui.dp(context, 16), Ui.dp(context, 8));
        v.setBackground(Ui.ripple(Ui.bg(p.accent, 10, context), Ui.alpha(0xFFFFFFFF, 0.18f)));
        return v;
    }

    private TextView secondaryButton(String text) {
        TextView v = Ui.text(context, text, 13, p.text2, false);
        v.setPadding(Ui.dp(context, 16), Ui.dp(context, 8), Ui.dp(context, 16), Ui.dp(context, 8));
        v.setBackground(Ui.ripple(Ui.bg(p.surfaceAlt, 10, context), Ui.alpha(p.text, 0.08f)));
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(context, 8);
        v.setLayoutParams(lp);
        return v;
    }

    private int addList(String[] lines, int start) {
        List<ListItem> items = new ArrayList<>();
        int i = start;
        while (i < lines.length) {
            String line = lines[i];
            Matcher bullet = BULLET.matcher(line);
            Matcher ordered = ORDERED.matcher(line);
            if (bullet.matches()) {
                int indent = indentOf(bullet.group(1));
                String body = bullet.group(2);
                String marker = "•";
                if (body.startsWith("[ ] ")) {
                    marker = "☐";
                    body = body.substring(4);
                } else if (body.toLowerCase().startsWith("[x] ")) {
                    marker = "☑";
                    body = body.substring(4);
                }
                items.add(new ListItem(indent, marker, body));
                i++;
            } else if (ordered.matches()) {
                int indent = indentOf(ordered.group(1));
                items.add(new ListItem(indent, ordered.group(2) + ".", ordered.group(3)));
                i++;
            } else if (!line.trim().isEmpty() && !items.isEmpty() && (line.startsWith("  ") || line.startsWith("\t"))) {
                ListItem last = items.get(items.size() - 1);
                last.text += "\n" + line.trim();
                i++;
            } else {
                break;
            }
        }
        LinearLayout list = new LinearLayout(context);
        list.setOrientation(VERTICAL);
        LayoutParams listLp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        listLp.topMargin = Ui.dp(context, 4);
        list.setLayoutParams(listLp);
        for (ListItem item : items) {
            LinearLayout row = new LinearLayout(context);
            row.setOrientation(HORIZONTAL);
            row.setPadding(Ui.dp(context, 2 + item.indent * 14), Ui.dp(context, 3), 0, Ui.dp(context, 3));
            TextView marker = Ui.text(context, item.marker, 15, p.text2, false);
            marker.setMinWidth(Ui.dp(context, 22));
            row.addView(marker);
            TextView body = Ui.text(context, "", 16, p.text, false);
            body.setLineSpacing(Ui.dp(context, 4), 1.18f);
            body.setText(inline(item.text, 16));
            body.setMovementMethod(LinkMovementMethod.getInstance());
            body.setHighlightColor(0x00000000);
            row.addView(body, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
            list.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        addView(list);
        return i - start;
    }

    private void addParagraph(String text) {
        TextView v = Ui.text(context, "", 16, p.text, false);
        v.setLineSpacing(Ui.dp(context, 5), 1.2f);
        v.setText(inline(text, 16));
        v.setMovementMethod(LinkMovementMethod.getInstance());
        v.setHighlightColor(0x00000000);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, 7);
        addView(v, lp);
    }

    private void addHeading(String text, int level) {
        float size = level == 1 ? 21 : level == 2 ? 19 : 17;
        TextView v = Ui.text(context, "", size, p.text, true);
        v.setText(inline(text, size));
        v.setMovementMethod(LinkMovementMethod.getInstance());
        v.setHighlightColor(0x00000000);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, level == 1 ? 16 : 13);
        lp.bottomMargin = Ui.dp(context, 1);
        addView(v, lp);
    }

    private void addQuote(String text) {
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(HORIZONTAL);
        View bar = new View(context);
        bar.setBackgroundColor(p.accent);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(Ui.dp(context, 3), LayoutParams.MATCH_PARENT);
        barLp.rightMargin = Ui.dp(context, 10);
        box.addView(bar, barLp);
        TextView v = Ui.text(context, "", 15, p.text2, false);
        v.setLineSpacing(Ui.dp(context, 4), 1.18f);
        v.setText(inline(text, 15));
        v.setMovementMethod(LinkMovementMethod.getInstance());
        v.setHighlightColor(0x00000000);
        box.addView(v, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));
        box.setPadding(0, Ui.dp(context, 2), 0, Ui.dp(context, 2));
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, 9);
        addView(box, lp);
    }

    private void addRule() {
        View v = new View(context);
        v.setBackgroundColor(p.divider);
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(context, 0.7f)));
        lp.topMargin = Ui.dp(context, 14);
        lp.bottomMargin = Ui.dp(context, 4);
        addView(v, lp);
    }

    private void addTable(List<String> lines) {
        if (lines.isEmpty()) return;
        LinearLayout box = new LinearLayout(context);
        box.setOrientation(VERTICAL);
        box.setBackground(Ui.bg(p.codeBg, 12, context));
        box.setPadding(Ui.dp(context, 12), Ui.dp(context, 10), Ui.dp(context, 12), Ui.dp(context, 10));

        String[] header = splitRow(lines.get(0));
        StringBuilder head = new StringBuilder();
        for (int i = 0; i < header.length; i++) {
            if (i > 0) head.append("  ·  ");
            head.append(header[i]);
        }
        TextView headView = Ui.text(context, "", 13, p.text, true);
        headView.setLineSpacing(Ui.dp(context, 3), 1.15f);
        headView.setText(inline(head.toString(), 13));
        box.addView(headView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        for (int r = 1; r < lines.size(); r++) {
            String[] cells = splitRow(lines.get(r));
            if (cells.length == 0) continue;
            View line = new View(context);
            line.setBackgroundColor(p.divider);
            LayoutParams lineLp = new LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(context, 0.5f)));
            lineLp.topMargin = Ui.dp(context, 7);
            lineLp.bottomMargin = Ui.dp(context, 7);
            box.addView(line, lineLp);

            StringBuilder row = new StringBuilder();
            row.append("**").append(cells[0].replace("**", "")).append("**");
            for (int i = 1; i < cells.length; i++) {
                if (cells[i].isEmpty()) continue;
                row.append("  ·  ").append(cells[i]);
            }
            TextView rowView = Ui.text(context, "", 12.5f, p.text, false);
            rowView.setLineSpacing(Ui.dp(context, 3), 1.18f);
            rowView.setText(inline(row.toString(), 12.5f));
            box.addView(rowView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, 10);
        addView(box, lp);
    }

    private static String[] splitRow(String line) {
        String row = line.trim();
        if (row.startsWith("|")) row = row.substring(1);
        if (row.endsWith("|")) row = row.substring(0, row.length() - 1);
        String[] raw = row.split("\\|", -1);
        String[] out = new String[raw.length];
        for (int i = 0; i < raw.length; i++) out[i] = raw[i].trim();
        return out;
    }

    private void addCode(String code, String lang) {
        CodeBlockView block = new CodeBlockView(context, p, lang, code);
        block.setOnSaveListener((blockLang, blockCode) -> saveCodeFile(blockLang, blockCode));
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(context, 10);
        addView(block, lp);
    }

    private void saveCodeFile(String lang, String code) {
        String ext = extensionFor(lang);
        String base = "DeepSeek-" + FileShare.timestampName("code", ext);
        String where = FileShare.saveDownloads(context, base, mimeForExt(ext),
                code.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        Ui.toast(context, where == null ? "保存失败" : "已保存到 " + where);
    }

    private static String extensionFor(String lang) {
        String l = lang == null ? "" : lang.toLowerCase(Locale.ROOT);
        if (l.isEmpty()) return "txt";
        if (l.startsWith("py")) return "py";
        if (l.startsWith("kt")) return "kt";
        if (l.startsWith("java")) return "java";
        if (l.startsWith("js")) return "js";
        if (l.startsWith("ts")) return "ts";
        if (l.startsWith("cs") || l.startsWith("c#")) return "cs";
        if (l.startsWith("c++") || l.startsWith("cpp")) return "cpp";
        if (l.startsWith("c")) return "c";
        if (l.startsWith("go")) return "go";
        if (l.startsWith("rs") || l.startsWith("rust")) return "rs";
        if (l.startsWith("rb") || l.startsWith("ruby")) return "rb";
        if (l.startsWith("php")) return "php";
        if (l.startsWith("swift")) return "swift";
        if (l.startsWith("sh") || l.startsWith("bash") || l.startsWith("zsh")
                || l.startsWith("shell") || l.startsWith("console")) return "sh";
        if (l.startsWith("sql")) return "sql";
        if (l.startsWith("json")) return "json";
        if (l.startsWith("xml") || l.startsWith("html")) return l.startsWith("html") ? "html" : "xml";
        if (l.startsWith("yaml") || l.startsWith("yml")) return "yaml";
        if (l.startsWith("css")) return "css";
        if (l.startsWith("csv")) return "csv";
        if (l.startsWith("md") || l.startsWith("markdown")) return "md";
        if (l.startsWith("diff") || l.startsWith("patch")) return "diff";
        if (l.startsWith("toml")) return "toml";
        if (l.startsWith("ini")) return "ini";
        if (l.startsWith("docker")) return "dockerfile";
        if (l.startsWith("yaml")) return "yaml";
        if (l.startsWith("lua")) return "lua";
        if (l.startsWith("dart")) return "dart";
        if (l.startsWith("scala")) return "scala";
        if (l.startsWith("tex") || l.startsWith("latex")) return "tex";
        return "txt";
    }

    private static String mimeForExt(String ext) {
        switch (ext) {
            case "json": return "application/json";
            case "xml": return "application/xml";
            case "html": return "text/html";
            case "csv": return "text/csv";
            case "md": return "text/markdown";
            case "yaml": return "text/yaml";
            case "sql": return "application/sql";
            default: return "text/plain";
        }
    }

    private CharSequence inline(String text, float sizeSp) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        int i = 0;
        int n = text.length();
        float textSizePx = Ui.sp(context, Ui.textSize(context, sizeSp));
        while (i < n) {
            char c = text.charAt(i);
            if (c == '\\' && i + 1 < n) {
                char next = text.charAt(i + 1);
                if (next == '(') {
                    int end = text.indexOf("\\)", i + 2);
                    if (end > i + 2) {
                        String math = text.substring(i + 2, end);
                        if (isInlineMath(math)) {
                            MathFormula formula = MathFormula.parse(math);
                            if (formula != null) {
                                int start = sb.length();
                                sb.append(math);
                                sb.setSpan(new LatexSpan(math, textSizePx, p.text), start, sb.length(),
                                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                                i = end + 2;
                                continue;
                            }
                        }
                    }
                } else if (next == '[' || next == ']' || next == ')' || next == '$') {
                    // stray display-math delimiter left in running text
                    i += 2;
                    continue;
                }
                sb.append(next);
                i += 2;
                continue;
            }
            if (c == '$') {
                int end = text.indexOf('$', i + 1);
                if (end > i + 1 && end - i < 320 && text.indexOf('\n', i) < 0) {
                    String math = text.substring(i + 1, end);
                    if (isInlineMath(math)) {
                        MathFormula formula = MathFormula.parse(math);
                        if (formula != null) {
                            int start = sb.length();
                            sb.append(math);
                            sb.setSpan(new LatexSpan(math, textSizePx, p.text), start, sb.length(),
                                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                            i = end + 1;
                            continue;
                        }
                    }
                }
            }
            if (c == '`') {
                int end = text.indexOf('`', i + 1);
                if (end > i) {
                    int start = sb.length();
                    sb.append(text, i + 1, end);
                    sb.setSpan(new TypefaceSpan("monospace"), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new BackgroundColorSpan(p.dark ? 0xFF2A2C31 : 0xFFF1F2F5), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new ForegroundColorSpan(p.text), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 1;
                    continue;
                }
            }
            if (c == '*' && i + 1 < n) {
                boolean bold = text.charAt(i + 1) == '*';
                String token = bold ? "**" : "*";
                int end = text.indexOf(token, i + token.length());
                if (end > i) {
                    int start = sb.length();
                    sb.append(inline(text.substring(i + token.length(), end), sizeSp));
                    sb.setSpan(new StyleSpan(bold ? Typeface.BOLD : Typeface.ITALIC), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + token.length();
                    continue;
                }
            }
            if (c == '~' && i + 1 < n && text.charAt(i + 1) == '~') {
                int end = text.indexOf("~~", i + 2);
                if (end > i) {
                    int start = sb.length();
                    sb.append(inline(text.substring(i + 2, end), sizeSp));
                    sb.setSpan(new StrikethroughSpan(), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = end + 2;
                    continue;
                }
            }
            if (c == '[') {
                Matcher cit = CITATION.matcher(text);
                cit.region(i, Math.min(n, i + 6));
                if (cit.lookingAt()) {
                    int num = Integer.parseInt(cit.group(1));
                    int start = sb.length();
                    sb.append(cit.group());
                    sb.setSpan(new RelativeSizeSpan(0.82f), start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sb.setSpan(new ClickableSpan() {
                        @Override
                        public void onClick(View widget) {
                            if (linkHandler != null) linkHandler.onCitation(num);
                        }

                        @Override
                        public void updateDrawState(TextPaint ds) {
                            ds.setColor(p.accent);
                            ds.setUnderlineText(false);
                        }
                    }, start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = cit.end();
                    continue;
                }
                Matcher link = LINK.matcher(text);
                link.region(i, n);
                if (link.lookingAt()) {
                    String label = link.group(1);
                    String url = link.group(2);
                    int start = sb.length();
                    sb.append(label.isEmpty() ? url : label);
                    addLinkSpan(sb, start, sb.length(), url);
                    i = link.end();
                    continue;
                }
            }
            if (c == 'h' && text.startsWith("http", i)) {
                Matcher m = BARE_URL.matcher(text);
                m.region(i, n);
                if (m.lookingAt()) {
                    String url = m.group();
                    int start = sb.length();
                    sb.append(trimUrl(url));
                    addLinkSpan(sb, start, sb.length(), url);
                    i = m.end();
                    continue;
                }
            }
            sb.append(c);
            i++;
        }
        return sb;
    }

    private static boolean isInlineMath(String math) {
        if (math == null) return false;
        String s = math.trim();
        if (s.isEmpty() || s.length() > 300) return false;
        if (s.startsWith(" ") || s.endsWith(" ")) return false;
        if (s.equals("$") || s.contains("\n")) return false;
        if (s.matches("^-?\\d+(\\.\\d+)?$")) return true;
        if (s.matches("^-?[A-Za-z]$")) return true;
        boolean greek = false;
        for (int i = 0; i < s.length(); i++) {
            Character.UnicodeBlock block = Character.UnicodeBlock.of(s.charAt(i));
            if (block == Character.UnicodeBlock.GREEK || block == Character.UnicodeBlock.GREEK_EXTENDED) {
                greek = true;
                break;
            }
        }
        if (greek) return true;
        return s.indexOf('\\') >= 0 || s.indexOf('^') >= 0 || s.indexOf('_') >= 0
                || s.indexOf('=') >= 0 || s.indexOf('<') >= 0 || s.indexOf('>') >= 0
                || s.indexOf('{') >= 0 || s.indexOf('}') >= 0
                || s.indexOf('+') >= 0 || s.indexOf('/') >= 0 || s.indexOf('|') >= 0
                || s.indexOf('(') >= 0;
    }

    private String trimUrl(String url) {
        int end = url.length();
        while (end > 0) {
            char c = url.charAt(end - 1);
            if (c == '.' || c == ',' || c == ';' || c == ')' || c == '，' || c == '。') end--;
            else break;
        }
        return end == url.length() ? url : url.substring(0, end);
    }

    private void addLinkSpan(SpannableStringBuilder sb, int start, int end, String url) {
        if (start >= end) return;
        sb.setSpan(new ClickableSpan() {
            @Override
            public void onClick(View widget) {
                if (linkHandler != null) linkHandler.onLink(url);
            }

            @Override
            public void updateDrawState(TextPaint ds) {
                ds.setColor(p.accent);
                ds.setUnderlineText(false);
            }
        }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private void copyText(String text) {
        ClipboardManager cm = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("DeepSeek", text));
            Ui.toast(context, "已复制");
        }
    }

    private static boolean isTableSeparator(String line) {
        String s = line.trim();
        if (!s.contains("-")) return false;
        if (!s.startsWith("|")) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c != '|' && c != '-' && c != ':' && c != ' ') return false;
        }
        return true;
    }

    private static int indentOf(String spaces) {
        if (spaces == null) return 0;
        int width = 0;
        for (int i = 0; i < spaces.length(); i++) width += spaces.charAt(i) == '\t' ? 4 : 1;
        return Math.min(3, width / 2);
    }

    private static class ListItem {
        final int indent;
        final String marker;
        String text;

        ListItem(int indent, String marker, String text) {
            this.indent = indent;
            this.marker = marker;
            this.text = text;
        }
    }

    /** Small helper that keeps the icon centred inside a tinted circle. */
    private static class FrameLayoutBox {
        final android.widget.FrameLayout view;

        FrameLayoutBox(Context c, Palette p) {
            view = new android.widget.FrameLayout(c);
            view.setBackground(Ui.bg(p.accentSoft, 999, c));
        }

        void add(View child, int dp) {
            android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(
                    Ui.dp(view.getContext(), dp), Ui.dp(view.getContext(), dp));
            lp.gravity = Gravity.CENTER;
            view.addView(child, lp);
        }
    }
}