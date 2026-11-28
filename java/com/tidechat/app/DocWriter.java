package com.tidechat.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 本地文档生成器：把模型输出的 JSON 文档规格渲染为真正的二进制文档。
 *
 * <p>支持 docx / xlsx / pptx / pdf / md / txt / csv。docx/xlsx/pptx 用
 * {@link ZipOutputStream} 手写 OOXML；pdf 用手写 PDF 1.4 对象 + xref 表，
 * 页面内容先用 Canvas 渲染成 Bitmap，再以 JPEG (DCTDecode) 嵌入。</p>
 *
 * <p>不访问网络、不写文件系统，输出完全由输入规格决定。</p>
 */
public final class DocWriter {

    private DocWriter() {
    }

    /** 生成结果：文件名（含扩展名）、MIME、二进制内容。 */
    public static final class Result {
        public final String fileName;
        public final String mime;
        public final byte[] data;

        public Result(String fileName, String mime, byte[] data) {
            this.fileName = fileName;
            this.mime = mime;
            this.data = data;
        }
    }

    private static final String MIME_DOCX =
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
    private static final String MIME_XLSX =
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    private static final String MIME_PPTX =
            "application/vnd.openxmlformats-officedocument.presentationml.presentation";
    private static final String MIME_PDF = "application/pdf";
    private static final String MIME_MD = "text/markdown";
    private static final String MIME_TXT = "text/plain";
    private static final String MIME_CSV = "text/csv";

    private static final int MAX_SPEC_BYTES = 200 * 1024;
    private static final int MAX_SECTIONS = 60;
    private static final int MAX_TABLE_ROWS = 60;
    private static final int MAX_TABLE_COLS = 8;
    private static final String TOO_LARGE = "文档内容过大，请缩小规模";

    private static final String XML_DECL =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n";
    private static final String W_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String R_NS =
            "http://schemas.openxmlformats.org/officeDocument/2006/relationships";
    private static final String PKG_REL_NS =
            "http://schemas.openxmlformats.org/package/2006/relationships";
    private static final String CT_NS =
            "http://schemas.openxmlformats.org/package/2006/content-types";
    private static final String A_NS = "http://schemas.openxmlformats.org/drawingml/2006/main";
    private static final String P_NS =
            "http://schemas.openxmlformats.org/presentationml/2006/main";

    /** Word 正文可用宽度：A4 宽 11906 - 左右边距 1440*2。 */
    private static final int DOCX_TEXT_WIDTH = 11906 - 1440 * 2;

    // =====================================================================
    // 公开 API
    // =====================================================================

    /** 返回该格式是否受支持（忽略大小写与首尾空白）。 */
    public static boolean isSupported(String format) {
        if (format == null) {
            return false;
        }
        String f = format.trim().toLowerCase(Locale.ROOT);
        return "docx".equals(f) || "xlsx".equals(f) || "pptx".equals(f)
                || "pdf".equals(f) || "md".equals(f) || "txt".equals(f) || "csv".equals(f);
    }

    /**
     * 根据 JSON 规格生成文档。
     *
     * @param c         Android Context（当前实现不依赖资源，可为 null）
     * @param format    docx|xlsx|pptx|pdf|md|txt|csv，忽略大小写
     * @param jsonSpec  文档规格 JSON
     * @return 文件名、MIME 与二进制内容
     * @throws Exception 格式不支持、规格非法/超限、生成失败（message 为中文）
     */
    public static Result generate(Context c, String format, String jsonSpec) throws Exception {
        if (!isSupported(format)) {
            String f = format == null ? "" : format.trim();
            throw new Exception("不支持的文档格式：" + f);
        }
        String fmt = format.trim().toLowerCase(Locale.ROOT);
        Doc doc = parseSpec(jsonSpec);
        byte[] data;
        try {
            if ("docx".equals(fmt)) {
                data = buildDocx(doc);
            } else if ("xlsx".equals(fmt)) {
                data = buildXlsx(doc);
            } else if ("pptx".equals(fmt)) {
                data = buildPptx(doc);
            } else if ("pdf".equals(fmt)) {
                data = buildPdf(doc);
            } else if ("md".equals(fmt)) {
                data = buildMarkdown(doc);
            } else if ("txt".equals(fmt)) {
                data = buildText(doc);
            } else {
                data = buildCsv(doc);
            }
        } catch (OutOfMemoryError e) {
            throw new Exception("文档内容过大，请缩小规模");
        } catch (IOException e) {
            throw new Exception("文档生成失败，请重试");
        } catch (RuntimeException e) {
            throw new Exception("文档生成失败，请重试");
        }
        String name = safeFileName(doc.title) + "." + fmt;
        return new Result(name, mimeOf(fmt), data);
    }

    private static String mimeOf(String fmt) {
        if ("docx".equals(fmt)) {
            return MIME_DOCX;
        }
        if ("xlsx".equals(fmt)) {
            return MIME_XLSX;
        }
        if ("pptx".equals(fmt)) {
            return MIME_PPTX;
        }
        if ("pdf".equals(fmt)) {
            return MIME_PDF;
        }
        if ("md".equals(fmt)) {
            return MIME_MD;
        }
        if ("csv".equals(fmt)) {
            return MIME_CSV;
        }
        return MIME_TXT;
    }

    // =====================================================================
    // 文档模型
    // =====================================================================

    private static final int BLOCK_HEADING = 1;
    private static final int BLOCK_TEXT = 2;
    private static final int BLOCK_BULLETS = 3;
    private static final int BLOCK_NUMBERS = 4;
    private static final int BLOCK_TABLE = 5;
    private static final int BLOCK_QUOTE = 6;
    private static final int BLOCK_CODE = 7;
    private static final int BLOCK_PAGEBREAK = 8;

    private static final class Block {
        final int type;
        final String text;
        final String lang;
        final List<String> items;
        final List<String> header;
        final List<List<String>> rows;

        Block(int type, String text, String lang, List<String> items,
              List<String> header, List<List<String>> rows) {
            this.type = type;
            this.text = text;
            this.lang = lang;
            this.items = items;
            this.header = header;
            this.rows = rows;
        }
    }

    private static final class Doc {
        String title;
        String subtitle;
        String author;
        final List<Block> blocks = new ArrayList<Block>();
    }

    private static final class Run {
        final String text;
        final boolean bold;

        Run(String text, boolean bold) {
            this.text = text;
            this.bold = bold;
        }
    }

    // =====================================================================
    // 规格解析
    // =====================================================================

    private static Doc parseSpec(String jsonSpec) throws Exception {
        if (jsonSpec == null) {
            throw new Exception("文档内容为空，无法生成");
        }
        if (jsonSpec.getBytes(StandardCharsets.UTF_8).length > MAX_SPEC_BYTES) {
            throw new Exception(TOO_LARGE);
        }
        Object rootObj;
        try {
            rootObj = new JsonReader(jsonSpec).readDocument();
        } catch (RuntimeException e) {
            throw new Exception("文档规格 JSON 解析失败");
        }
        if (!(rootObj instanceof Map)) {
            throw new Exception("文档规格 JSON 解析失败");
        }
        Map<?, ?> root = (Map<?, ?>) rootObj;
        Doc doc = new Doc();
        doc.title = optionalString(root.get("title"));
        doc.subtitle = optionalString(root.get("subtitle"));
        doc.author = optionalString(root.get("author"));

        Object sectionsObj = root.get("sections");
        if (sectionsObj instanceof List) {
            List<?> sections = (List<?>) sectionsObj;
            if (sections.size() > MAX_SECTIONS) {
                throw new Exception(TOO_LARGE);
            }
            for (Object item : sections) {
                if (!(item instanceof Map)) {
                    continue;
                }
                parseSectionBlocks((Map<?, ?>) item, doc.blocks);
            }
        }
        if (isEmpty(doc.title) && doc.blocks.isEmpty()
                && isEmpty(doc.subtitle) && isEmpty(doc.author)) {
            throw new Exception("文档缺少标题或内容，无法生成");
        }
        return doc;
    }

    private static final String[] BLOCK_KEYS = {
            "heading", "text", "bullets", "numbers", "table", "quote", "code", "pagebreak"
    };

    /**
     * One section object may carry several keys (e.g. {"heading": "...", "table": {...}}).
     * Expand it in reading order so nothing is silently dropped.
     */
    private static void parseSectionBlocks(Map<?, ?> m, List<Block> out) throws Exception {
        boolean any = false;
        for (String key : BLOCK_KEYS) {
            if (!m.containsKey(key)) {
                continue;
            }
            Map<String, Object> single = new LinkedHashMap<String, Object>();
            single.put(key, m.get(key));
            Block block = parseBlock(single);
            if (block != null) {
                out.add(block);
                any = true;
            }
        }
        if (!any) {
            Block block = parseBlock(m);
            if (block != null) {
                out.add(block);
            }
        }
    }

    private static Block parseBlock(Map<?, ?> m) throws Exception {
        if (m.get("heading") instanceof String) {
            String v = cleanText((String) m.get("heading"));
            if (!v.isEmpty()) {
                return new Block(BLOCK_HEADING, v, null, null, null, null);
            }
        }
        if (m.get("text") instanceof String) {
            String v = cleanText((String) m.get("text"));
            if (!v.isEmpty()) {
                return new Block(BLOCK_TEXT, v, null, null, null, null);
            }
        }
        if (m.get("bullets") instanceof List) {
            List<String> items = stringList(m.get("bullets"));
            if (!items.isEmpty()) {
                return new Block(BLOCK_BULLETS, null, null, items, null, null);
            }
        }
        if (m.get("numbers") instanceof List) {
            List<String> items = stringList(m.get("numbers"));
            if (!items.isEmpty()) {
                return new Block(BLOCK_NUMBERS, null, null, items, null, null);
            }
        }
        if (m.get("table") instanceof Map) {
            Map<?, ?> t = (Map<?, ?>) m.get("table");
            List<String> header = stringList(t.get("header"));
            boolean headerGiven = !header.isEmpty();
            List<List<String>> rows = new ArrayList<List<String>>();
            Object rowsObj = t.get("rows");
            if (rowsObj instanceof List) {
                List<?> rawRows = (List<?>) rowsObj;
                if (rawRows.size() > MAX_TABLE_ROWS) {
                    throw new Exception(TOO_LARGE);
                }
                for (Object rowObj : rawRows) {
                    if (!(rowObj instanceof List)) {
                        continue;
                    }
                    List<?> rawCells = (List<?>) rowObj;
                    if (rawCells.size() > MAX_TABLE_COLS) {
                        throw new Exception(TOO_LARGE);
                    }
                    List<String> cells = new ArrayList<String>();
                    for (Object cell : rawCells) {
                        cells.add(scalarText(cell));
                    }
                    rows.add(cells);
                }
            }
            if (header.size() > MAX_TABLE_COLS) {
                throw new Exception(TOO_LARGE);
            }
            int cols = header.size();
            for (List<String> row : rows) {
                cols = Math.max(cols, row.size());
            }
            if (cols == 0) {
                return null;
            }
            if (headerGiven) {
                while (header.size() < cols) {
                    header.add("");
                }
            } else {
                header.clear();
            }
            for (List<String> row : rows) {
                while (row.size() < cols) {
                    row.add("");
                }
            }
            return new Block(BLOCK_TABLE, null, null, null, header, rows);
        }
        if (m.get("quote") instanceof String) {
            String v = cleanText((String) m.get("quote"));
            if (!v.isEmpty()) {
                return new Block(BLOCK_QUOTE, v, null, null, null, null);
            }
        }
        if (m.get("code") instanceof Map) {
            Map<?, ?> code = (Map<?, ?>) m.get("code");
            String body = optionalString(code.get("text"));
            if (!isEmpty(body)) {
                String lang = optionalString(code.get("lang"));
                return new Block(BLOCK_CODE, cleanText(body), isEmpty(lang) ? "" : cleanText(lang),
                        null, null, null);
            }
        }
        Object pb = m.get("pagebreak");
        if (Boolean.TRUE.equals(pb)) {
            return new Block(BLOCK_PAGEBREAK, null, null, null, null, null);
        }
        return null;
    }

    private static List<String> stringList(Object obj) {
        List<String> out = new ArrayList<String>();
        if (obj instanceof List) {
            for (Object o : (List<?>) obj) {
                String v = scalarText(o);
                if (!v.isEmpty()) {
                    out.add(v);
                }
            }
        }
        return out;
    }

    /** 把 JSON 标量转成文本；数组/对象等非标量返回空串（调用方跳过）。 */
    private static String scalarText(Object obj) {
        if (obj instanceof String) {
            return cleanText((String) obj);
        }
        if (obj instanceof Number) {
            double d = ((Number) obj).doubleValue();
            if (d == Math.rint(d) && Math.abs(d) < 1e15) {
                return Long.toString((long) d);
            }
            return Double.toString(d);
        }
        if (obj instanceof Boolean) {
            return String.valueOf(obj);
        }
        return "";
    }

    private static String optionalString(Object obj) {
        return scalarText(obj);
    }

    private static String cleanText(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\r\n", "\n").replace('\r', '\n').trim();
    }

    private static boolean isEmpty(String s) {
        return s == null || s.isEmpty();
    }

    // =====================================================================
    // 极简 JSON 解析器（只依赖 java.*，避免额外依赖，且可在桌面 JVM 验证）
    // =====================================================================

    private static final class JsonReader {
        private final String src;
        private int pos;
        private int depth;

        JsonReader(String src) {
            this.src = src;
        }

        Object readDocument() {
            Object v = readValue();
            skipWhitespace();
            if (pos != src.length()) {
                throw fail();
            }
            return v;
        }

        private Object readValue() {
            skipWhitespace();
            if (pos >= src.length()) {
                throw fail();
            }
            char c = src.charAt(pos);
            if (c == '{') {
                return readObject();
            }
            if (c == '[') {
                return readArray();
            }
            if (c == '"') {
                return readString();
            }
            if (c == 't') {
                expect("true");
                return Boolean.TRUE;
            }
            if (c == 'f') {
                expect("false");
                return Boolean.FALSE;
            }
            if (c == 'n') {
                expect("null");
                return null;
            }
            if (c == '-' || (c >= '0' && c <= '9')) {
                return readNumber();
            }
            throw fail();
        }

        private Map<String, Object> readObject() {
            enter();
            Map<String, Object> map = new LinkedHashMap<String, Object>();
            pos++;
            skipWhitespace();
            if (peek() == '}') {
                pos++;
                depth--;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (peek() != '"') {
                    throw fail();
                }
                String key = readString();
                skipWhitespace();
                if (peek() != ':') {
                    throw fail();
                }
                pos++;
                map.put(key, readValue());
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == '}') {
                    pos++;
                    depth--;
                    return map;
                }
                throw fail();
            }
        }

        private List<Object> readArray() {
            enter();
            List<Object> list = new ArrayList<Object>();
            pos++;
            skipWhitespace();
            if (peek() == ']') {
                pos++;
                depth--;
                return list;
            }
            while (true) {
                list.add(readValue());
                skipWhitespace();
                char c = peek();
                if (c == ',') {
                    pos++;
                    continue;
                }
                if (c == ']') {
                    pos++;
                    depth--;
                    return list;
                }
                throw fail();
            }
        }

        private String readString() {
            pos++;
            StringBuilder sb = new StringBuilder();
            while (pos < src.length()) {
                char c = src.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= src.length()) {
                        throw fail();
                    }
                    char e = src.charAt(pos++);
                    if (e == '"') {
                        sb.append('"');
                    } else if (e == '\\') {
                        sb.append('\\');
                    } else if (e == '/') {
                        sb.append('/');
                    } else if (e == 'b') {
                        sb.append('\b');
                    } else if (e == 'f') {
                        sb.append('\f');
                    } else if (e == 'n') {
                        sb.append('\n');
                    } else if (e == 'r') {
                        sb.append('\r');
                    } else if (e == 't') {
                        sb.append('\t');
                    } else if (e == 'u') {
                        if (pos + 4 > src.length()) {
                            throw fail();
                        }
                        int cp = 0;
                        for (int i = 0; i < 4; i++) {
                            int d = Character.digit(src.charAt(pos++), 16);
                            if (d < 0) {
                                throw fail();
                            }
                            cp = (cp << 4) | d;
                        }
                        sb.append((char) cp);
                    } else {
                        throw fail();
                    }
                    continue;
                }
                if (c < 0x20) {
                    throw fail();
                }
                sb.append(c);
            }
            throw fail();
        }

        private Double readNumber() {
            int start = pos;
            if (peek() == '-') {
                pos++;
            }
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E'
                        || c == '+' || c == '-') {
                    pos++;
                } else {
                    break;
                }
            }
            try {
                return Double.valueOf(src.substring(start, pos));
            } catch (NumberFormatException e) {
                throw fail();
            }
        }

        private void expect(String literal) {
            if (!src.startsWith(literal, pos)) {
                throw fail();
            }
            pos += literal.length();
        }

        private void enter() {
            depth++;
            if (depth > 64) {
                throw fail();
            }
        }

        private void skipWhitespace() {
            while (pos < src.length()) {
                char c = src.charAt(pos);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    pos++;
                } else {
                    break;
                }
            }
        }

        private char peek() {
            if (pos >= src.length()) {
                throw fail();
            }
            return src.charAt(pos);
        }

        private RuntimeException fail() {
            return new IllegalArgumentException("invalid json");
        }
    }

    // =====================================================================
    // 通用工具
    // =====================================================================

    private static String xml(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '&') {
                sb.append("&amp;");
            } else if (c == '<') {
                sb.append("&lt;");
            } else if (c == '>') {
                sb.append("&gt;");
            } else if (c == '"') {
                sb.append("&quot;");
            } else if (c == '\'') {
                sb.append("&apos;");
            } else if (c == '\t' || c == '\n' || c == '\r') {
                sb.append(c);
            } else if (c < 0x20 || c == 0x7F) {
                // XML 1.0 非法控制字符：丢弃
            } else if (c == 0xFFFE || c == 0xFFFF) {
                // 非法非字符
            } else if (Character.isHighSurrogate(c)) {
                if (i + 1 < s.length() && Character.isLowSurrogate(s.charAt(i + 1))) {
                    sb.append(c).append(s.charAt(++i));
                }
            } else if (Character.isLowSurrogate(c)) {
                // 孤立低代理项：丢弃
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static List<Run> parseInline(String text) {
        List<Run> runs = new ArrayList<Run>();
        if (text == null || text.isEmpty()) {
            runs.add(new Run("", false));
            return runs;
        }
        int i = 0;
        while (i <= text.length()) {
            int open = text.indexOf("**", i);
            if (open < 0) {
                if (i < text.length()) {
                    runs.add(new Run(text.substring(i), false));
                }
                break;
            }
            int close = text.indexOf("**", open + 2);
            if (close < 0) {
                if (i < text.length()) {
                    runs.add(new Run(text.substring(i), false));
                }
                break;
            }
            if (open > i) {
                runs.add(new Run(text.substring(i, open), false));
            }
            if (close > open + 2) {
                runs.add(new Run(text.substring(open + 2, close), true));
            }
            i = close + 2;
        }
        if (runs.isEmpty()) {
            runs.add(new Run("", false));
        }
        return runs;
    }

    private static String stripBold(String text) {
        StringBuilder sb = new StringBuilder();
        for (Run r : parseInline(text)) {
            sb.append(r.text);
        }
        return normalizeInline(sb.toString());
    }

    /**
     * Removes stray Markdown noise the model may leave inside JSON strings:
     * leading list markers, single-* emphasis, inline backticks. Bold markers
     * are preserved so the docx/pdf writers can still emit real bold runs.
     */
    private static String normalizeInline(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        String out = s.replace("`", "");
        out = out.replace("**", "\u0000");
        out = out.replaceAll("(?m)^[ \\t]*[-*+•][ \\t]+", "");
        out = out.replaceAll("\\*([^*\\n]+)\\*", "$1");
        out = out.replaceAll("__([^_\\n]+)__", "$1");
        out = out.replaceAll("(?<![A-Za-z0-9_])_([^_\\n]+)_(?![A-Za-z0-9_])", "$1");
        out = out.replace("\u0000", "**");
        return out;
    }

    private static String safeFileName(String raw) {
        String s = raw == null ? "" : raw;
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' || c == '/' || c == ':' || c == '*' || c == '?'
                    || c == '"' || c == '<' || c == '>' || c == '|') {
                continue;
            }
            if (c < 0x20 || c == 0x7F) {
                continue;
            }
            sb.append(c);
        }
        String out = sb.toString().trim();
        int start = 0;
        int end = out.length();
        while (start < end && (out.charAt(start) == '.' || out.charAt(start) == ' ')) {
            start++;
        }
        while (end > start && (out.charAt(end - 1) == '.' || out.charAt(end - 1) == ' ')) {
            end--;
        }
        out = out.substring(start, end);
        if (out.length() > 60) {
            out = out.substring(0, 60);
            if (out.length() > 0 && Character.isHighSurrogate(out.charAt(out.length() - 1))) {
                out = out.substring(0, out.length() - 1);
            }
            out = out.trim();
        }
        if (out.isEmpty()) {
            out = "文档";
        }
        return out;
    }

    private static String colorHex(int color) {
        int rgb = color & 0xFFFFFF;
        String hex = Integer.toHexString(rgb).toUpperCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(6);
        for (int i = hex.length(); i < 6; i++) {
            sb.append('0');
        }
        return sb.append(hex).toString();
    }

    private static String repeat(char c, int count) {
        StringBuilder sb = new StringBuilder(Math.max(0, count));
        for (int i = 0; i < count; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    private static String padLeft(String s, int width, char pad) {
        StringBuilder sb = new StringBuilder();
        for (int i = s.length(); i < width; i++) {
            sb.append(pad);
        }
        return sb.append(s).toString();
    }

    private static int displayUnits(String s) {
        if (s == null) {
            return 0;
        }
        int max = 0;
        int cur = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n') {
                max = Math.max(max, cur);
                cur = 0;
                continue;
            }
            if (c == '\r') {
                continue;
            }
            cur += (c >= 0x2E80) ? 2 : 1;
        }
        return Math.max(max, cur);
    }

    /** 1990-01-01 00:00 本地时间对应的纪元毫秒；写入 ZIP 时按本机时区偏移校正。 */
    private static final long ZIP_TIME_BASE = 631152000000L;

    private static byte[] zipParts(List<String[]> parts) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(64 * 1024);
        ZipOutputStream zos = new ZipOutputStream(bos, StandardCharsets.UTF_8);
        long fixedTime = ZIP_TIME_BASE - TimeZone.getDefault().getOffset(ZIP_TIME_BASE);
        try {
            for (String[] part : parts) {
                ZipEntry entry = new ZipEntry(part[0]);
                entry.setTime(fixedTime);
                zos.putNextEntry(entry);
                zos.write(part[1].getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();
            }
        } finally {
            zos.close();
        }
        return bos.toByteArray();
    }

    private static byte[] utf8(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // =====================================================================
    // DOCX
    // =====================================================================

    private static byte[] buildDocx(Doc doc) throws IOException {
        List<String[]> parts = new ArrayList<String[]>();
        parts.add(new String[]{"[Content_Types].xml", docxContentTypes()});
        parts.add(new String[]{"_rels/.rels", rootRels("word/document.xml")});
        parts.add(new String[]{"word/document.xml", docxDocument(doc)});
        parts.add(new String[]{"word/_rels/document.xml.rels",
                "<Relationships xmlns=\"" + PKG_REL_NS + "\">"
                        + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/"
                        + "officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/>"
                        + "</Relationships>"});
        parts.add(new String[]{"word/styles.xml", DOCX_STYLES});
        return zipParts(parts);
    }

    private static String docxContentTypes() {
        return XML_DECL
                + "<Types xmlns=\"" + CT_NS + "\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-"
                + "package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd."
                + "openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>"
                + "<Override PartName=\"/word/styles.xml\" ContentType=\"application/vnd."
                + "openxmlformats-officedocument.wordprocessingml.styles+xml\"/>"
                + "</Types>";
    }

    private static String rootRels(String mainTarget) {
        return XML_DECL
                + "<Relationships xmlns=\"" + PKG_REL_NS + "\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/"
                + "officeDocument/2006/relationships/officeDocument\" Target=\""
                + mainTarget + "\"/>"
                + "</Relationships>";
    }

    private static String docxDocument(Doc doc) {
        StringBuilder sb = new StringBuilder(16384);
        sb.append(XML_DECL);
        sb.append("<w:document xmlns:w=\"").append(W_NS).append("\" xmlns:r=\"")
                .append(R_NS).append("\"><w:body>");
        if (!isEmpty(doc.title)) {
            sb.append("<w:p><w:pPr><w:pStyle w:val=\"Title\"/>");
            sb.append("<w:spacing w:before=\"240\" w:after=\"120\"/>");
            sb.append("<w:jc w:val=\"center\"/></w:pPr>");
            docxRuns(sb, doc.title, true, 52, "1F3864", false);
            sb.append("</w:p>");
        }
        if (!isEmpty(doc.subtitle)) {
            sb.append("<w:p><w:pPr><w:pStyle w:val=\"Subtitle\"/>");
            sb.append("<w:spacing w:after=\"80\"/><w:jc w:val=\"center\"/></w:pPr>");
            docxRuns(sb, doc.subtitle, false, 28, "808080", false);
            sb.append("</w:p>");
        }
        if (!isEmpty(doc.author)) {
            sb.append("<w:p><w:pPr><w:spacing w:after=\"200\"/><w:jc w:val=\"center\"/></w:pPr>");
            docxRuns(sb, doc.author, false, 24, "808080", false);
            sb.append("</w:p>");
        }
        int number = 0;
        for (Block block : doc.blocks) {
            if (block.type == BLOCK_HEADING) {
                sb.append("<w:p><w:pPr><w:pStyle w:val=\"Heading1\"/>");
                sb.append("<w:keepNext/><w:spacing w:before=\"240\" w:after=\"120\"/>");
                sb.append("</w:pPr>");
                docxRuns(sb, block.text, true, 32, "1F3864", false);
                sb.append("</w:p>");
            } else if (block.type == BLOCK_TEXT) {
                sb.append("<w:p><w:pPr><w:pStyle w:val=\"Normal\"/></w:pPr>");
                docxRuns(sb, block.text, false, 22, null, false);
                sb.append("</w:p>");
            } else if (block.type == BLOCK_BULLETS) {
                for (String item : block.items) {
                    sb.append("<w:p><w:pPr><w:spacing w:after=\"60\"/>");
                    sb.append("<w:ind w:left=\"420\" w:hanging=\"420\"/>");
                    sb.append("</w:pPr>");
                    docxRuns(sb, "• " + item, false, 22, null, false);
                    sb.append("</w:p>");
                }
            } else if (block.type == BLOCK_NUMBERS) {
                number = 0;
                for (String item : block.items) {
                    number++;
                    sb.append("<w:p><w:pPr><w:spacing w:after=\"60\"/>");
                    sb.append("<w:ind w:left=\"420\" w:hanging=\"420\"/>");
                    sb.append("</w:pPr>");
                    docxRuns(sb, number + ". " + item, false, 22, null, false);
                    sb.append("</w:p>");
                }
            } else if (block.type == BLOCK_TABLE) {
                docxTable(sb, block);
            } else if (block.type == BLOCK_QUOTE) {
                sb.append("<w:p><w:pPr><w:pStyle w:val=\"Quote\"/>");
                sb.append("<w:pBdr><w:left w:val=\"single\" w:sz=\"12\" w:space=\"8\" "
                        + "w:color=\"BFBFBF\"/></w:pBdr>");
                sb.append("<w:spacing w:before=\"80\" w:after=\"160\"/><w:ind w:left=\"420\"/>");
                sb.append("</w:pPr>");
                docxRuns(sb, block.text, false, 22, "595959", false);
                sb.append("</w:p>");
            } else if (block.type == BLOCK_CODE) {
                String[] lines = block.text.split("\n", -1);
                for (int i = 0; i < lines.length; i++) {
                    sb.append("<w:p><w:pPr><w:pStyle w:val=\"Code\"/>");
                    sb.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F2F2F2\"/>");
                    sb.append("<w:spacing w:before=\"").append(i == 0 ? 80 : 0)
                            .append("\" w:after=\"").append(i == lines.length - 1 ? 160 : 0)
                            .append("\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>");
                    sb.append("<w:r>").append(docxRPr(false, 20, "404040", true));
                    if (lines[i].isEmpty()) {
                        sb.append("<w:t xml:space=\"preserve\"></w:t>");
                    } else {
                        sb.append("<w:t xml:space=\"preserve\">")
                                .append(xml(lines[i])).append("</w:t>");
                    }
                    sb.append("</w:r></w:p>");
                }
            } else if (block.type == BLOCK_PAGEBREAK) {
                sb.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>");
            }
        }
        sb.append("<w:sectPr>");
        sb.append("<w:pgSz w:w=\"11906\" w:h=\"16838\"/>");
        sb.append("<w:pgMar w:top=\"1440\" w:right=\"1440\" w:bottom=\"1440\" "
                + "w:left=\"1440\" w:header=\"720\" w:footer=\"720\" w:gutter=\"0\"/>");
        sb.append("<w:cols w:space=\"720\"/></w:sectPr>");
        sb.append("</w:body></w:document>");
        return sb.toString();
    }

    private static String docxRPr(boolean bold, int halfPoints, String color, boolean mono) {
        StringBuilder sb = new StringBuilder();
        sb.append("<w:rPr>");
        if (mono) {
            sb.append("<w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\" "
                    + "w:eastAsia=\"等线\" w:cs=\"Consolas\"/>");
        } else {
            sb.append("<w:rFonts w:eastAsia=\"等线\"/>");
        }
        if (bold) {
            sb.append("<w:b/><w:bCs/>");
        }
        if (color != null) {
            sb.append("<w:color w:val=\"").append(color).append("\"/>");
        }
        sb.append("<w:sz w:val=\"").append(halfPoints).append("\"/>");
        sb.append("<w:szCs w:val=\"").append(halfPoints).append("\"/>");
        sb.append("</w:rPr>");
        return sb.toString();
    }

    private static void docxRuns(StringBuilder sb, String text, boolean bold,
                                 int halfPoints, String color, boolean mono) {
        for (Run run : parseInline(text)) {
            if (run.text.isEmpty()) {
                continue;
            }
            sb.append("<w:r>");
            sb.append(docxRPr(bold || run.bold, halfPoints, color, mono));
            String[] lines = run.text.split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) {
                    sb.append("<w:br/>");
                }
                if (!lines[i].isEmpty()) {
                    sb.append("<w:t xml:space=\"preserve\">")
                            .append(xml(lines[i])).append("</w:t>");
                }
            }
            sb.append("</w:r>");
        }
    }

    private static void docxTable(StringBuilder sb, Block block) {
        int cols = block.header.size();
        for (List<String> row : block.rows) {
            cols = Math.max(cols, row.size());
        }
        cols = Math.max(cols, 1);
        int baseWidth = DOCX_TEXT_WIDTH / cols;
        sb.append("<w:tbl><w:tblPr>");
        sb.append("<w:tblW w:w=\"").append(DOCX_TEXT_WIDTH).append("\" w:type=\"dxa\"/>");
        sb.append("<w:jc w:val=\"center\"/>");
        sb.append("<w:tblBorders>");
        sb.append("<w:top w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>");
        sb.append("<w:left w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>");
        sb.append("<w:bottom w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>");
        sb.append("<w:right w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>");
        sb.append("<w:insideH w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>");
        sb.append("<w:insideV w:val=\"single\" w:sz=\"4\" w:space=\"0\" w:color=\"BFBFBF\"/>");
        sb.append("</w:tblBorders>");
        sb.append("</w:tblPr><w:tblGrid>");
        for (int i = 0; i < cols; i++) {
            int w = (i == cols - 1) ? (DOCX_TEXT_WIDTH - baseWidth * (cols - 1)) : baseWidth;
            sb.append("<w:gridCol w:w=\"").append(w).append("\"/>");
        }
        sb.append("</w:tblGrid>");
        if (block.header.size() > 0) {
            docxTableRow(sb, block.header, true);
        }
        for (List<String> row : block.rows) {
            docxTableRow(sb, row, false);
        }
        sb.append("</w:tbl>");
        sb.append("<w:p><w:pPr><w:spacing w:after=\"120\"/></w:pPr></w:p>");
    }

    private static void docxTableRow(StringBuilder sb, List<String> cells, boolean header) {
        sb.append("<w:tr>");
        for (String cell : cells) {
            sb.append("<w:tc><w:tcPr><w:tcW w:w=\"0\" w:type=\"auto\"/>");
            if (header) {
                sb.append("<w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F2F2F2\"/>");
            }
            sb.append("</w:tcPr><w:p><w:pPr>");
            sb.append("<w:spacing w:before=\"40\" w:after=\"40\" w:line=\"240\" "
                    + "w:lineRule=\"auto\"/>");
            sb.append("</w:pPr>");
            docxRuns(sb, cell, header, 20, header ? "1F3864" : "333333", false);
            sb.append("</w:p></w:tc>");
        }
        sb.append("</w:tr>");
    }

    private static final String DOCX_STYLES = XML_DECL
            + "<w:styles xmlns:w=\"" + W_NS + "\">"
            + "<w:docDefaults>"
            + "<w:rPrDefault><w:rPr>"
            + "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"等线\" "
            + "w:cs=\"Calibri\"/>"
            + "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/>"
            + "</w:rPr></w:rPrDefault>"
            + "<w:pPrDefault><w:pPr>"
            + "<w:spacing w:after=\"120\" w:line=\"360\" w:lineRule=\"auto\"/>"
            + "</w:pPr></w:pPrDefault>"
            + "</w:docDefaults>"
            + "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\">"
            + "<w:name w:val=\"Normal\"/><w:qFormat/></w:style>"
            + "<w:style w:type=\"paragraph\" w:styleId=\"Title\">"
            + "<w:name w:val=\"Title\"/><w:basedOn w:val=\"Normal\"/>"
            + "<w:next w:val=\"Normal\"/><w:qFormat/>"
            + "<w:pPr><w:spacing w:before=\"240\" w:after=\"120\"/>"
            + "<w:jc w:val=\"center\"/></w:pPr>"
            + "<w:rPr><w:rFonts w:eastAsia=\"等线\"/><w:b/><w:bCs/>"
            + "<w:color w:val=\"1F3864\"/><w:sz w:val=\"52\"/><w:szCs w:val=\"52\"/>"
            + "</w:rPr></w:style>"
            + "<w:style w:type=\"paragraph\" w:styleId=\"Subtitle\">"
            + "<w:name w:val=\"Subtitle\"/><w:basedOn w:val=\"Normal\"/>"
            + "<w:next w:val=\"Normal\"/><w:qFormat/>"
            + "<w:pPr><w:spacing w:after=\"80\"/><w:jc w:val=\"center\"/></w:pPr>"
            + "<w:rPr><w:color w:val=\"808080\"/><w:sz w:val=\"28\"/>"
            + "<w:szCs w:val=\"28\"/></w:rPr></w:style>"
            + "<w:style w:type=\"paragraph\" w:styleId=\"Heading1\">"
            + "<w:name w:val=\"heading 1\"/><w:basedOn w:val=\"Normal\"/>"
            + "<w:next w:val=\"Normal\"/><w:qFormat/>"
            + "<w:pPr><w:keepNext/><w:spacing w:before=\"240\" w:after=\"120\"/>"
            + "<w:outlineLvl w:val=\"0\"/></w:pPr>"
            + "<w:rPr><w:rFonts w:eastAsia=\"等线\"/><w:b/><w:bCs/>"
            + "<w:color w:val=\"1F3864\"/><w:sz w:val=\"32\"/><w:szCs w:val=\"32\"/>"
            + "</w:rPr></w:style>"
            + "<w:style w:type=\"paragraph\" w:styleId=\"Quote\">"
            + "<w:name w:val=\"Quote\"/><w:basedOn w:val=\"Normal\"/>"
            + "<w:next w:val=\"Normal\"/><w:qFormat/>"
            + "<w:pPr><w:pBdr><w:left w:val=\"single\" w:sz=\"12\" w:space=\"8\" "
            + "w:color=\"BFBFBF\"/></w:pBdr>"
            + "<w:spacing w:before=\"80\" w:after=\"160\"/><w:ind w:left=\"420\"/></w:pPr>"
            + "<w:rPr><w:i/><w:iCs/><w:color w:val=\"595959\"/>"
            + "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr></w:style>"
            + "<w:style w:type=\"paragraph\" w:styleId=\"Code\">"
            + "<w:name w:val=\"Code\"/><w:basedOn w:val=\"Normal\"/>"
            + "<w:next w:val=\"Normal\"/><w:qFormat/>"
            + "<w:pPr><w:shd w:val=\"clear\" w:color=\"auto\" w:fill=\"F2F2F2\"/>"
            + "<w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>"
            + "<w:rPr><w:rFonts w:ascii=\"Consolas\" w:hAnsi=\"Consolas\" "
            + "w:eastAsia=\"等线\" w:cs=\"Consolas\"/>"
            + "<w:color w:val=\"404040\"/><w:sz w:val=\"20\"/><w:szCs w:val=\"20\"/>"
            + "</w:rPr></w:style>"
            + "</w:styles>";

    // =====================================================================
    // XLSX
    // =====================================================================

    private static final class Table {
        final List<String> header;
        final List<List<String>> rows;

        Table(List<String> header, List<List<String>> rows) {
            this.header = header;
            this.rows = rows;
        }
    }

    private static final class Sheet {
        final String name;
        final List<List<String>> rows;
        final int headerRows;

        Sheet(String name, List<List<String>> rows, int headerRows) {
            this.name = name;
            this.rows = rows;
            this.headerRows = headerRows;
        }
    }

    private static byte[] buildXlsx(Doc doc) throws IOException {
        List<Table> tables = new ArrayList<Table>();
        for (Block block : doc.blocks) {
            if (block.type == BLOCK_TABLE) {
                tables.add(new Table(block.header, block.rows));
            }
        }
        List<Sheet> sheets = new ArrayList<Sheet>();
        int index = 0;
        for (Table table : tables) {
            index++;
            String name = "";
            if (!table.header.isEmpty()) {
                name = cleanSheetName(table.header.get(0));
            }
            if (name.isEmpty()) {
                name = "表" + index;
            }
            name = uniqueSheetName(sheets, name);
            List<List<String>> rows = new ArrayList<List<String>>();
            if (!table.header.isEmpty()) {
                rows.add(new ArrayList<String>(table.header));
            }
            for (List<String> row : table.rows) {
                rows.add(new ArrayList<String>(row));
            }
            sheets.add(new Sheet(name, rows, table.header.isEmpty() ? 0 : 1));
        }
        if (hasNarrative(doc)) {
            sheets.add(new Sheet(uniqueSheetName(sheets, "说明"), narrativeRows(doc), 1));
        }
        if (sheets.isEmpty()) {
            sheets.add(new Sheet("说明", narrativeRows(doc), 1));
        }

        List<String[]> parts = new ArrayList<String[]>();
        parts.add(new String[]{"[Content_Types].xml", xlsxContentTypes(sheets)});
        parts.add(new String[]{"_rels/.rels", rootRels("xl/workbook.xml")});
        parts.add(new String[]{"xl/workbook.xml", workbookXml(sheets)});
        parts.add(new String[]{"xl/_rels/workbook.xml.rels", workbookRels(sheets)});
        parts.add(new String[]{"xl/styles.xml", XLSX_STYLES});
        for (int i = 0; i < sheets.size(); i++) {
            parts.add(new String[]{"xl/worksheets/sheet" + (i + 1) + ".xml",
                    worksheetXml(sheets.get(i))});
        }
        return zipParts(parts);
    }

    private static boolean hasNarrative(Doc doc) {
        if (!isEmpty(doc.title) || !isEmpty(doc.subtitle) || !isEmpty(doc.author)) {
            return true;
        }
        for (Block block : doc.blocks) {
            if (block.type != BLOCK_TABLE && block.type != BLOCK_PAGEBREAK) {
                return true;
            }
        }
        return false;
    }

    private static List<List<String>> narrativeRows(Doc doc) {
        List<List<String>> rows = new ArrayList<List<String>>();
        List<String> head = new ArrayList<String>();
        head.add("类型");
        head.add("内容");
        rows.add(head);
        addPair(rows, "标题", doc.title);
        addPair(rows, "副标题", doc.subtitle);
        addPair(rows, "作者", doc.author);
        for (Block block : doc.blocks) {
            if (block.type == BLOCK_HEADING) {
                addPair(rows, "小节", block.text);
            } else if (block.type == BLOCK_TEXT) {
                addPair(rows, "正文", block.text);
            } else if (block.type == BLOCK_BULLETS) {
                for (String item : block.items) {
                    addPair(rows, "要点", item);
                }
            } else if (block.type == BLOCK_NUMBERS) {
                for (String item : block.items) {
                    addPair(rows, "步骤", item);
                }
            } else if (block.type == BLOCK_QUOTE) {
                addPair(rows, "引用", block.text);
            } else if (block.type == BLOCK_CODE) {
                addPair(rows, "代码", block.text);
            }
        }
        return rows;
    }

    private static void addPair(List<List<String>> rows, String type, String text) {
        if (isEmpty(text)) {
            return;
        }
        List<String> row = new ArrayList<String>();
        row.add(type);
        row.add(text);
        rows.add(row);
    }

    private static String cleanSheetName(String raw) {
        if (raw == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '[' || c == ']' || c == ':' || c == '*' || c == '?' || c == '/'
                    || c == '\\' || c < 0x20 || c == 0x7F) {
                continue;
            }
            sb.append(c);
        }
        String name = sb.toString().trim();
        while (name.startsWith("'")) {
            name = name.substring(1);
        }
        while (name.endsWith("'")) {
            name = name.substring(0, name.length() - 1);
        }
        name = name.trim();
        if (name.length() > 31) {
            name = name.substring(0, 31);
            if (Character.isHighSurrogate(name.charAt(name.length() - 1))) {
                name = name.substring(0, name.length() - 1);
            }
        }
        return name;
    }

    private static String uniqueSheetName(List<Sheet> sheets, String base) {
        String candidate = base;
        int suffix = 2;
        while (true) {
            boolean clash = false;
            for (Sheet sheet : sheets) {
                if (sheet.name.equalsIgnoreCase(candidate)) {
                    clash = true;
                    break;
                }
            }
            if (!clash) {
                return candidate;
            }
            String tail = "_" + suffix;
            String head = base;
            if (head.length() + tail.length() > 31) {
                head = head.substring(0, 31 - tail.length());
            }
            candidate = head + tail;
            suffix++;
        }
    }

    private static boolean looksNumeric(String s) {
        if (s == null) {
            return false;
        }
        String t = s.trim();
        if (t.isEmpty() || t.length() > 15) {
            return false;
        }
        int i = 0;
        if (t.charAt(0) == '-' || t.charAt(0) == '+') {
            i++;
        }
        if (i >= t.length()) {
            return false;
        }
        boolean dot = false;
        boolean digits = false;
        int intDigits = 0;
        for (; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '.') {
                if (dot) {
                    return false;
                }
                dot = true;
            } else if (c >= '0' && c <= '9') {
                digits = true;
                if (!dot) {
                    intDigits++;
                }
            } else {
                return false;
            }
        }
        if (!digits || intDigits < 1) {
            return false;
        }
        String unsigned = t.startsWith("-") || t.startsWith("+") ? t.substring(1) : t;
        return !(unsigned.length() > 1 && unsigned.charAt(0) == '0' && unsigned.charAt(1) != '.');
    }

    private static String numericValue(String s) {
        String t = s.trim();
        if (t.startsWith("+")) {
            t = t.substring(1);
        }
        if (t.endsWith(".")) {
            t = t.substring(0, t.length() - 1);
        }
        return t;
    }

    private static String xlsxContentTypes(List<Sheet> sheets) {
        StringBuilder sb = new StringBuilder();
        sb.append(XML_DECL).append("<Types xmlns=\"").append(CT_NS).append("\">");
        sb.append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-"
                + "package.relationships+xml\"/>");
        sb.append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>");
        sb.append("<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd."
                + "openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>");
        sb.append("<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd."
                + "openxmlformats-officedocument.spreadsheetml.styles+xml\"/>");
        for (int i = 0; i < sheets.size(); i++) {
            sb.append("<Override PartName=\"/xl/worksheets/sheet").append(i + 1)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-"
                            + "officedocument.spreadsheetml.worksheet+xml\"/>");
        }
        sb.append("</Types>");
        return sb.toString();
    }

    private static String workbookXml(List<Sheet> sheets) {
        StringBuilder sb = new StringBuilder();
        sb.append(XML_DECL);
        sb.append("<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\""
                + " xmlns:r=\"").append(R_NS).append("\">");
        sb.append("<sheets>");
        for (int i = 0; i < sheets.size(); i++) {
            sb.append("<sheet name=\"").append(xml(sheets.get(i).name))
                    .append("\" sheetId=\"").append(i + 1)
                    .append("\" r:id=\"rId").append(i + 1).append("\"/>");
        }
        sb.append("</sheets></workbook>");
        return sb.toString();
    }

    private static String workbookRels(List<Sheet> sheets) {
        StringBuilder sb = new StringBuilder();
        sb.append(XML_DECL).append("<Relationships xmlns=\"").append(PKG_REL_NS).append("\">");
        for (int i = 0; i < sheets.size(); i++) {
            sb.append("<Relationship Id=\"rId").append(i + 1)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/"
                            + "2006/relationships/worksheet\" Target=\"worksheets/sheet")
                    .append(i + 1).append(".xml\"/>");
        }
        int stylesId = sheets.size() + 1;
        sb.append("<Relationship Id=\"rId").append(stylesId)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/"
                        + "2006/relationships/styles\" Target=\"styles.xml\"/>");
        sb.append("</Relationships>");
        return sb.toString();
    }

    private static String worksheetXml(Sheet sheet) {
        int cols = 0;
        for (List<String> row : sheet.rows) {
            cols = Math.max(cols, row.size());
        }
        cols = Math.max(cols, 1);
        int[] widths = new int[cols];
        for (int c = 0; c < cols; c++) {
            int max = 0;
            for (List<String> row : sheet.rows) {
                if (c < row.size()) {
                    max = Math.max(max, displayUnits(row.get(c)));
                }
            }
            widths[c] = Math.min(60, Math.max(8, max + 2));
        }
        StringBuilder sb = new StringBuilder(8192);
        sb.append(XML_DECL);
        sb.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/"
                + "main\" xmlns:r=\"").append(R_NS).append("\">");
        sb.append("<sheetViews><sheetView workbookViewId=\"0\">");
        sb.append("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" "
                + "state=\"frozen\"/>");
        sb.append("</sheetView></sheetViews>");
        sb.append("<sheetFormatPr defaultRowHeight=\"15\"/>");
        sb.append("<cols>");
        for (int c = 0; c < cols; c++) {
            sb.append("<col min=\"").append(c + 1).append("\" max=\"").append(c + 1)
                    .append("\" width=\"").append(widths[c])
                    .append("\" customWidth=\"1\"/>");
        }
        sb.append("</cols><sheetData>");
        for (int r = 0; r < sheet.rows.size(); r++) {
            List<String> row = sheet.rows.get(r);
            boolean header = r < sheet.headerRows;
            int rowLines = 1;
            for (int c = 0; c < cols; c++) {
                String cell = c < row.size() ? row.get(c) : "";
                int units = displayUnits(cell);
                int perLine = Math.max(1, widths[c] - 2);
                rowLines = Math.max(rowLines, (units + perLine - 1) / perLine);
            }
            int height = Math.min(120, Math.max(header ? 20 : 15, rowLines * 15 + 2));
            sb.append("<row r=\"").append(r + 1).append("\" ht=\"").append(height)
                    .append("\" customHeight=\"1\">");
            for (int c = 0; c < cols; c++) {
                String value = c < row.size() ? row.get(c) : "";
                String ref = String.valueOf((char) ('A' + c)) + (r + 1);
                int style = header ? 1 : 2;
                if (!header && looksNumeric(value)) {
                    sb.append("<c r=\"").append(ref).append("\" s=\"").append(style)
                            .append("\"><v>").append(xml(numericValue(value)))
                            .append("</v></c>");
                } else {
                    sb.append("<c r=\"").append(ref).append("\" t=\"inlineStr\" s=\"")
                            .append(style).append("\"><is><t xml:space=\"preserve\">")
                            .append(xml(value)).append("</t></is></c>");
                }
            }
            sb.append("</row>");
        }
        sb.append("</sheetData></worksheet>");
        return sb.toString();
    }

    private static final String XLSX_STYLES = XML_DECL
            + "<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
            + "<fonts count=\"2\">"
            + "<font><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font>"
            + "<font><b/><sz val=\"11\"/><name val=\"Calibri\"/><family val=\"2\"/></font>"
            + "</fonts>"
            + "<fills count=\"3\">"
            + "<fill><patternFill patternType=\"none\"/></fill>"
            + "<fill><patternFill patternType=\"gray125\"/></fill>"
            + "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFF2F2F2\"/>"
            + "<bgColor indexed=\"64\"/></patternFill></fill>"
            + "</fills>"
            + "<borders count=\"2\">"
            + "<border><left/><right/><top/><bottom/><diagonal/></border>"
            + "<border><left style=\"thin\"><color rgb=\"FFBFBFBF\"/></left>"
            + "<right style=\"thin\"><color rgb=\"FFBFBFBF\"/></right>"
            + "<top style=\"thin\"><color rgb=\"FFBFBFBF\"/></top>"
            + "<bottom style=\"thin\"><color rgb=\"FFBFBFBF\"/></bottom><diagonal/></border>"
            + "</borders>"
            + "<cellStyleXfs count=\"1\">"
            + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/>"
            + "</cellStyleXfs>"
            + "<cellXfs count=\"3\">"
            + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\" xfId=\"0\"/>"
            + "<xf numFmtId=\"0\" fontId=\"1\" fillId=\"2\" borderId=\"1\" xfId=\"0\" "
            + "applyFont=\"1\" applyFill=\"1\" applyBorder=\"1\" applyAlignment=\"1\">"
            + "<alignment vertical=\"center\" wrapText=\"1\"/></xf>"
            + "<xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"1\" xfId=\"0\" "
            + "applyBorder=\"1\" applyAlignment=\"1\">"
            + "<alignment vertical=\"top\" wrapText=\"1\"/></xf>"
            + "</cellXfs>"
            + "<cellStyles count=\"1\">"
            + "<cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/>"
            + "</cellStyles>"
            + "</styleSheet>";

    // =====================================================================
    // PPTX
    // =====================================================================

    private static final class SlideLine {
        final String text;
        final boolean bullet;
        final boolean numbered;
        final boolean code;
        final boolean bold;
        final String color;
        final int size;
        final boolean center;

        SlideLine(String text, boolean bullet, boolean numbered, boolean code,
                  boolean bold, String color, int size, boolean center) {
            this.text = text;
            this.bullet = bullet;
            this.numbered = numbered;
            this.code = code;
            this.bold = bold;
            this.color = color;
            this.size = size;
            this.center = center;
        }
    }

    private static final class SlideData {
        String title;
        String subtitle;
        String author;
        boolean titleSlide;
        final List<SlideLine> lines = new ArrayList<SlideLine>();
    }

    private static final int SLIDE_MAX_LINES = 12;

    private static byte[] buildPptx(Doc doc) throws IOException {
        List<SlideData> slides = layoutSlides(doc);
        List<String[]> parts = new ArrayList<String[]>();
        parts.add(new String[]{"[Content_Types].xml", pptxContentTypes(slides)});
        parts.add(new String[]{"_rels/.rels", rootRels("ppt/presentation.xml")});
        parts.add(new String[]{"ppt/presentation.xml", presentationXml(slides)});
        parts.add(new String[]{"ppt/_rels/presentation.xml.rels",
                presentationRels(slides)});
        parts.add(new String[]{"ppt/theme/theme1.xml", PPTX_THEME});
        parts.add(new String[]{"ppt/slideMasters/slideMaster1.xml", PPTX_MASTER});
        parts.add(new String[]{"ppt/slideMasters/_rels/slideMaster1.xml.rels",
                PPTX_MASTER_RELS});
        parts.add(new String[]{"ppt/slideLayouts/slideLayout1.xml", PPTX_LAYOUT});
        parts.add(new String[]{"ppt/slideLayouts/_rels/slideLayout1.xml.rels",
                PPTX_LAYOUT_RELS});
        for (int i = 0; i < slides.size(); i++) {
            int n = i + 1;
            parts.add(new String[]{"ppt/slides/slide" + n + ".xml",
                    slideXml(slides.get(i), n)});
            parts.add(new String[]{"ppt/slides/_rels/slide" + n + ".xml.rels",
                    slideRels()});
        }
        return zipParts(parts);
    }

    private static List<SlideData> layoutSlides(Doc doc) {
        List<SlideData> slides = new ArrayList<SlideData>();
        boolean titleSlide = !isEmpty(doc.title) || !isEmpty(doc.subtitle)
                || !isEmpty(doc.author);
        if (titleSlide) {
            SlideData s = new SlideData();
            s.titleSlide = true;
            s.title = isEmpty(doc.title) ? "文档" : doc.title;
            s.subtitle = doc.subtitle;
            s.author = doc.author;
            slides.add(s);
        }
        SlideData current = null;
        for (Block block : doc.blocks) {
            if (block.type == BLOCK_PAGEBREAK) {
                current = null;
                continue;
            }
            if (block.type == BLOCK_HEADING) {
                current = new SlideData();
                current.title = block.text;
                slides.add(current);
                continue;
            }
            if (current == null) {
                current = new SlideData();
                current.title = isEmpty(doc.title) ? "内容" : doc.title;
                slides.add(current);
            }
            List<SlideLine> newLines = linesFor(block);
            for (SlideLine line : newLines) {
                if (current.lines.size() >= SLIDE_MAX_LINES) {
                    String contTitle = isEmpty(current.title)
                            ? "（续）" : current.title + "（续）";
                    current = new SlideData();
                    current.title = contTitle;
                    slides.add(current);
                }
                current.lines.add(line);
            }
        }
        if (slides.isEmpty()) {
            SlideData s = new SlideData();
            s.titleSlide = true;
            s.title = isEmpty(doc.title) ? "文档" : doc.title;
            slides.add(s);
        }
        return slides;
    }

    private static List<SlideLine> linesFor(Block block) {
        List<SlideLine> out = new ArrayList<SlideLine>();
        if (block.type == BLOCK_TEXT) {
            for (String line : block.text.split("\n", -1)) {
                out.add(new SlideLine(line, false, false, false, false, "333333", 1800, false));
            }
        } else if (block.type == BLOCK_BULLETS) {
            for (String item : block.items) {
                for (String line : stripBold(item).split("\n", -1)) {
                    out.add(new SlideLine(line, true, false, false, false, "333333",
                            1800, false));
                }
            }
        } else if (block.type == BLOCK_NUMBERS) {
            for (String item : block.items) {
                for (String line : stripBold(item).split("\n", -1)) {
                    out.add(new SlideLine(line, false, true, false, false, "333333",
                            1800, false));
                }
            }
        } else if (block.type == BLOCK_QUOTE) {
            for (String line : block.text.split("\n", -1)) {
                out.add(new SlideLine(line, false, false, false, false, "595959",
                        1600, false));
            }
        } else if (block.type == BLOCK_CODE) {
            for (String line : block.text.split("\n", -1)) {
                out.add(new SlideLine(line, false, false, true, false, "404040",
                        1400, false));
            }
        } else if (block.type == BLOCK_TABLE) {
            if (!block.header.isEmpty()) {
                out.add(new SlideLine(joinCells(block.header), false, false, false,
                        true, "1F3864", 1400, false));
            }
            for (List<String> row : block.rows) {
                out.add(new SlideLine(joinCells(row), false, false, false, false,
                        "333333", 1400, false));
            }
        }
        return out;
    }

    private static String joinCells(List<String> cells) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append("  |  ");
            }
            sb.append(stripBold(cells.get(i)).replace('\n', ' '));
        }
        return sb.toString();
    }

    private static String pptxContentTypes(List<SlideData> slides) {
        StringBuilder sb = new StringBuilder();
        sb.append(XML_DECL).append("<Types xmlns=\"").append(CT_NS).append("\">");
        sb.append("<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-"
                + "package.relationships+xml\"/>");
        sb.append("<Default Extension=\"xml\" ContentType=\"application/xml\"/>");
        sb.append("<Override PartName=\"/ppt/presentation.xml\" ContentType=\"application/vnd."
                + "openxmlformats-officedocument.presentationml.presentation.main+xml\"/>");
        sb.append("<Override PartName=\"/ppt/slideMasters/slideMaster1.xml\" ContentType=\""
                + "application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml\"/>");
        sb.append("<Override PartName=\"/ppt/slideLayouts/slideLayout1.xml\" ContentType=\""
                + "application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml\"/>");
        sb.append("<Override PartName=\"/ppt/theme/theme1.xml\" ContentType=\"application/vnd."
                + "openxmlformats-officedocument.theme+xml\"/>");
        for (int i = 0; i < slides.size(); i++) {
            sb.append("<Override PartName=\"/ppt/slides/slide").append(i + 1)
                    .append(".xml\" ContentType=\"application/vnd.openxmlformats-"
                            + "officedocument.presentationml.slide+xml\"/>");
        }
        sb.append("</Types>");
        return sb.toString();
    }

    private static String presentationXml(List<SlideData> slides) {
        StringBuilder sb = new StringBuilder();
        sb.append(XML_DECL);
        sb.append("<p:presentation xmlns:a=\"").append(A_NS).append("\" xmlns:r=\"")
                .append(R_NS).append("\" xmlns:p=\"").append(P_NS)
                .append("\" saveSubsetFonts=\"1\">");
        sb.append("<p:sldMasterIdLst>");
        sb.append("<p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/>");
        sb.append("</p:sldMasterIdLst>");
        sb.append("<p:sldIdLst>");
        for (int i = 0; i < slides.size(); i++) {
            sb.append("<p:sldId id=\"").append(256 + i).append("\" r:id=\"rId")
                    .append(2 + i).append("\"/>");
        }
        sb.append("</p:sldIdLst>");
        sb.append("<p:sldSz cx=\"12192000\" cy=\"6858000\"/>");
        sb.append("<p:notesSz cx=\"6858000\" cy=\"9144000\"/>");
        sb.append("</p:presentation>");
        return sb.toString();
    }

    private static String presentationRels(List<SlideData> slides) {
        StringBuilder sb = new StringBuilder();
        sb.append(XML_DECL).append("<Relationships xmlns=\"").append(PKG_REL_NS).append("\">");
        sb.append("<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/"
                + "officeDocument/2006/relationships/slideMaster\" "
                + "Target=\"slideMasters/slideMaster1.xml\"/>");
        for (int i = 0; i < slides.size(); i++) {
            sb.append("<Relationship Id=\"rId").append(2 + i)
                    .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/"
                            + "2006/relationships/slide\" Target=\"slides/slide")
                    .append(i + 1).append(".xml\"/>");
        }
        int themeId = slides.size() + 2;
        sb.append("<Relationship Id=\"rId").append(themeId)
                .append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/"
                        + "2006/relationships/theme\" Target=\"theme/theme1.xml\"/>");
        sb.append("</Relationships>");
        return sb.toString();
    }

    private static String slideRels() {
        return XML_DECL
                + "<Relationships xmlns=\"" + PKG_REL_NS + "\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/"
                + "officeDocument/2006/relationships/slideLayout\" "
                + "Target=\"../slideLayouts/slideLayout1.xml\"/>"
                + "</Relationships>";
    }

    private static String slideXml(SlideData slide, int index) {
        StringBuilder sb = new StringBuilder(8192);
        sb.append(XML_DECL);
        sb.append("<p:sld xmlns:a=\"").append(A_NS).append("\" xmlns:r=\"")
                .append(R_NS).append("\" xmlns:p=\"").append(P_NS).append("\">");
        sb.append("<p:cSld><p:spTree>");
        sb.append(pptxGroupTree());
        if (slide.titleSlide) {
            sb.append(pptxShape(2, "标题", 914400, 1600200, 10363200, 1600200, "ctr",
                    new SlideLine(slide.title == null ? "" : slide.title, false, false,
                            false, true, "1F3864", 4000, true), false));
            sb.append(pptxBar(3, "装饰线", 4800600, 3300000, 2590800, 54864, "2E5C8A"));
            if (!isEmpty(slide.subtitle)) {
                sb.append(pptxShape(4, "副标题", 914400, 3505200, 10363200, 914400,
                        "ctr", new SlideLine(slide.subtitle, false, false, false, false,
                                "595959", 2000, true), false));
            }
            if (!isEmpty(slide.author)) {
                sb.append(pptxShape(5, "作者", 914400, 4419600, 10363200, 640080,
                        "ctr", new SlideLine(slide.author, false, false, false, false,
                                "808080", 1600, true), false));
            }
        } else {
            String title = slide.title == null ? "" : slide.title;
            sb.append(pptxShape(2, "标题", 609600, 400050, 10972800, 800100, "t",
                    new SlideLine(title, false, false, false, true, "1F3864", 2800,
                            false), false));
            sb.append(pptxBar(3, "标题分隔线", 609600, 1249680, 10972800, 36576, "2E5C8A"));
            StringBuilder body = new StringBuilder();
            body.append("<p:sp><p:nvSpPr><p:cNvPr id=\"4\" name=\"正文\"/>")
                    .append("<p:cNvSpPr txBox=\"1\"/><p:nvPr/></p:nvSpPr>")
                    .append("<p:spPr><a:xfrm><a:off x=\"609600\" y=\"1463040\"/>")
                    .append("<a:ext cx=\"10972800\" cy=\"4937760\"/></a:xfrm>")
                    .append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom>")
                    .append("<a:noFill/></p:spPr>")
                    .append("<p:txBody><a:bodyPr wrap=\"square\" lIns=\"91440\" ")
                    .append("tIns=\"45720\" rIns=\"91440\" bIns=\"45720\" anchor=\"t\"/>")
                    .append("<a:lstStyle/>");
            if (slide.lines.isEmpty()) {
                body.append("<a:p><a:endParaRPr lang=\"zh-CN\" sz=\"1800\"/></a:p>");
            } else {
                for (SlideLine line : slide.lines) {
                    body.append(pptxParagraph(line));
                }
            }
            body.append("</p:txBody></p:sp>");
            sb.append(body);
        }
        sb.append("</p:spTree></p:cSld>");
        sb.append("<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>");
        sb.append("</p:sld>");
        return sb.toString();
    }

    private static String pptxGroupTree() {
        return "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/>"
                + "</p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/>"
                + "<a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/>"
                + "<a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>";
    }

    private static String pptxBar(int id, String name, int x, int y, int cx, int cy,
                                  String color) {
        return "<p:sp><p:nvSpPr><p:cNvPr id=\"" + id + "\" name=\"" + xml(name) + "\"/>"
                + "<p:cNvSpPr/><p:nvPr/></p:nvSpPr>"
                + "<p:spPr><a:xfrm><a:off x=\"" + x + "\" y=\"" + y + "\"/>"
                + "<a:ext cx=\"" + cx + "\" cy=\"" + cy + "\"/></a:xfrm>"
                + "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom>"
                + "<a:solidFill><a:srgbClr val=\"" + color + "\"/></a:solidFill>"
                + "<a:ln><a:noFill/></a:ln></p:spPr>"
                + "<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:endParaRPr lang=\"zh-CN\"/>"
                + "</a:p></p:txBody></p:sp>";
    }

    private static String pptxShape(int id, String name, int x, int y, int cx, int cy,
                                    String anchor, SlideLine line, boolean boldBody) {
        StringBuilder sb = new StringBuilder();
        sb.append("<p:sp><p:nvSpPr><p:cNvPr id=\"").append(id).append("\" name=\"")
                .append(xml(name)).append("\"/><p:cNvSpPr txBox=\"1\"/><p:nvPr/>")
                .append("</p:nvSpPr>");
        sb.append("<p:spPr><a:xfrm><a:off x=\"").append(x).append("\" y=\"").append(y)
                .append("\"/><a:ext cx=\"").append(cx).append("\" cy=\"").append(cy)
                .append("\"/></a:xfrm><a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom>")
                .append("<a:noFill/></p:spPr>");
        sb.append("<p:txBody><a:bodyPr wrap=\"square\" lIns=\"91440\" tIns=\"45720\" ")
                .append("rIns=\"91440\" bIns=\"45720\" anchor=\"").append(anchor)
                .append("\"><a:normAutofit/></a:bodyPr><a:lstStyle/>");
        sb.append(pptxParagraph(line));
        sb.append("</p:txBody></p:sp>");
        return sb.toString();
    }

    private static String pptxParagraph(SlideLine line) {
        StringBuilder sb = new StringBuilder();
        sb.append("<a:p>");
        sb.append("<a:pPr");
        if (line.bullet) {
            sb.append(" marL=\"342900\" indent=\"-342900\"");
        }
        if (line.center) {
            sb.append(" algn=\"ctr\"");
        }
        sb.append(">");
        sb.append("<a:lnSpc><a:spcPct val=\"120000\"/></a:lnSpc>");
        sb.append("<a:spcBef><a:spcPts val=\"600\"/></a:spcBef>");
        if (line.bullet) {
            sb.append("<a:buFont typeface=\"Arial\"/><a:buChar char=\"•\"/>");
        } else if (line.numbered) {
            sb.append("<a:buFont typeface=\"Arial\"/><a:buAutoNum type=\"arabicPeriod\"/>");
        } else {
            sb.append("<a:buNone/>");
        }
        sb.append("</a:pPr>");
        List<Run> runs = parseInline(line.text);
        for (Run run : runs) {
            if (run.text.isEmpty()) {
                continue;
            }
            sb.append("<a:r><a:rPr lang=\"zh-CN\" altLang=\"en-US\" sz=\"")
                    .append(line.size).append("\"");
            if (line.bold || run.bold) {
                sb.append(" b=\"1\"");
            }
            sb.append(" dirty=\"0\"><a:solidFill><a:srgbClr val=\"")
                    .append(line.color).append("\"/></a:solidFill>");
            if (line.code) {
                sb.append("<a:latin typeface=\"Consolas\"/><a:ea typeface=\"等线\"/>");
            } else {
                sb.append("<a:latin typeface=\"Calibri\"/><a:ea typeface=\"等线\"/>");
            }
            sb.append("</a:rPr><a:t xml:space=\"preserve\">")
                    .append(xml(run.text)).append("</a:t></a:r>");
        }
        sb.append("</a:p>");
        return sb.toString();
    }

    private static final String PPTX_MASTER_RELS = XML_DECL
            + "<Relationships xmlns=\"" + PKG_REL_NS + "\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/"
            + "officeDocument/2006/relationships/slideLayout\" "
            + "Target=\"../slideLayouts/slideLayout1.xml\"/>"
            + "<Relationship Id=\"rId2\" Type=\"http://schemas.openxmlformats.org/"
            + "officeDocument/2006/relationships/theme\" Target=\"../theme/theme1.xml\"/>"
            + "</Relationships>";

    private static final String PPTX_LAYOUT_RELS = XML_DECL
            + "<Relationships xmlns=\"" + PKG_REL_NS + "\">"
            + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/"
            + "officeDocument/2006/relationships/slideMaster\" "
            + "Target=\"../slideMasters/slideMaster1.xml\"/>"
            + "</Relationships>";

    private static final String PPTX_MASTER = XML_DECL
            + "<p:sldMaster xmlns:a=\"" + A_NS + "\" xmlns:r=\"" + R_NS
            + "\" xmlns:p=\"" + P_NS + "\">"
            + "<p:cSld><p:spTree>"
            + "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/>"
            + "</p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/>"
            + "<a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/>"
            + "<a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>"
            + "</p:spTree></p:cSld>"
            + "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" "
            + "accent1=\"accent1\" accent2=\"accent2\" accent3=\"accent3\" "
            + "accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" "
            + "hlink=\"hlink\" folHlink=\"folHlink\"/>"
            + "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/>"
            + "</p:sldLayoutIdLst>"
            + "<p:txStyles><p:titleStyle/><p:bodyStyle/><p:otherStyle/></p:txStyles>"
            + "</p:sldMaster>";

    private static final String PPTX_LAYOUT = XML_DECL
            + "<p:sldLayout xmlns:a=\"" + A_NS + "\" xmlns:r=\"" + R_NS
            + "\" xmlns:p=\"" + P_NS + "\" type=\"blank\" preserve=\"1\">"
            + "<p:cSld name=\"空白\"><p:spTree>"
            + "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/>"
            + "</p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x=\"0\" y=\"0\"/>"
            + "<a:ext cx=\"0\" cy=\"0\"/><a:chOff x=\"0\" y=\"0\"/>"
            + "<a:chExt cx=\"0\" cy=\"0\"/></a:xfrm></p:grpSpPr>"
            + "</p:spTree></p:cSld>"
            + "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>"
            + "</p:sldLayout>";

    private static final String PPTX_THEME = XML_DECL
            + "<a:theme xmlns:a=\"" + A_NS + "\" name=\"简洁深蓝\">"
            + "<a:themeElements>"
            + "<a:clrScheme name=\"简洁深蓝\">"
            + "<a:dk1><a:sysClr val=\"windowText\" lastClr=\"000000\"/></a:dk1>"
            + "<a:lt1><a:sysClr val=\"window\" lastClr=\"FFFFFF\"/></a:lt1>"
            + "<a:dk2><a:srgbClr val=\"1F3864\"/></a:dk2>"
            + "<a:lt2><a:srgbClr val=\"F2F2F2\"/></a:lt2>"
            + "<a:accent1><a:srgbClr val=\"2E5C8A\"/></a:accent1>"
            + "<a:accent2><a:srgbClr val=\"5B7FA6\"/></a:accent2>"
            + "<a:accent3><a:srgbClr val=\"8496B0\"/></a:accent3>"
            + "<a:accent4><a:srgbClr val=\"A6B8CC\"/></a:accent4>"
            + "<a:accent5><a:srgbClr val=\"C9D6E3\"/></a:accent5>"
            + "<a:accent6><a:srgbClr val=\"808080\"/></a:accent6>"
            + "<a:hlink><a:srgbClr val=\"0563C1\"/></a:hlink>"
            + "<a:folHlink><a:srgbClr val=\"954F72\"/></a:folHlink>"
            + "</a:clrScheme>"
            + "<a:fontScheme name=\"简洁深蓝\">"
            + "<a:majorFont><a:latin typeface=\"Calibri Light\"/>"
            + "<a:ea typeface=\"等线\"/><a:cs typeface=\"\"/></a:majorFont>"
            + "<a:minorFont><a:latin typeface=\"Calibri\"/>"
            + "<a:ea typeface=\"等线\"/><a:cs typeface=\"\"/></a:minorFont>"
            + "</a:fontScheme>"
            + "<a:fmtScheme name=\"简洁深蓝\">"
            + "<a:fillStyleLst>"
            + "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
            + "<a:solidFill><a:schemeClr val=\"phClr\"><a:tint val=\"40000\"/>"
            + "</a:schemeClr></a:solidFill>"
            + "<a:solidFill><a:schemeClr val=\"phClr\"><a:shade val=\"60000\"/>"
            + "</a:schemeClr></a:solidFill>"
            + "</a:fillStyleLst>"
            + "<a:lnStyleLst>"
            + "<a:ln w=\"6350\" cap=\"flat\" cmpd=\"sng\" algn=\"ctr\">"
            + "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
            + "<a:prstDash val=\"solid\"/><a:miter lim=\"800000\"/></a:ln>"
            + "<a:ln w=\"12700\" cap=\"flat\" cmpd=\"sng\" algn=\"ctr\">"
            + "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
            + "<a:prstDash val=\"solid\"/><a:miter lim=\"800000\"/></a:ln>"
            + "<a:ln w=\"19050\" cap=\"flat\" cmpd=\"sng\" algn=\"ctr\">"
            + "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
            + "<a:prstDash val=\"solid\"/><a:miter lim=\"800000\"/></a:ln>"
            + "</a:lnStyleLst>"
            + "<a:effectStyleLst>"
            + "<a:effectStyle><a:effectLst/></a:effectStyle>"
            + "<a:effectStyle><a:effectLst/></a:effectStyle>"
            + "<a:effectStyle><a:effectLst/></a:effectStyle>"
            + "</a:effectStyleLst>"
            + "<a:bgFillStyleLst>"
            + "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
            + "<a:solidFill><a:schemeClr val=\"phClr\"><a:tint val=\"95000\"/>"
            + "</a:schemeClr></a:solidFill>"
            + "<a:solidFill><a:schemeClr val=\"phClr\"><a:shade val=\"90000\"/>"
            + "</a:schemeClr></a:solidFill>"
            + "</a:bgFillStyleLst>"
            + "</a:fmtScheme>"
            + "</a:themeElements>"
            + "<a:objectDefaults/><a:extraClrSchemeLst/>"
            + "</a:theme>";

    // =====================================================================
    // PDF（Canvas 位图 + 手写 PDF 1.4）
    // =====================================================================

    private static final int PDF_PT_W = 595;
    private static final int PDF_PT_H = 842;
    private static final int PDF_PX_W = 952;
    private static final int PDF_PX_H = 1347;
    private static final float PDF_SCALE = PDF_PX_W / (float) PDF_PT_W;
    private static final float PDF_MARGIN = 56f * PDF_SCALE;
    private static final float PDF_CONTENT_W = PDF_PX_W - PDF_MARGIN * 2;
    private static final int PDF_COLOR_TEXT = 0xFF333333;
    private static final int PDF_COLOR_DARK = 0xFF1F3864;
    private static final int PDF_COLOR_GRAY = 0xFF595959;
    private static final int PDF_COLOR_LIGHT = 0xFF808080;

    private static Paint pdfPaint(int color, float size, boolean bold, boolean mono) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setTextSize(size);
        if (bold) {
            paint.setTypeface(Typeface.DEFAULT_BOLD);
        } else if (mono) {
            paint.setTypeface(Typeface.MONOSPACE);
        } else {
            paint.setTypeface(Typeface.DEFAULT);
        }
        return paint;
    }

    private static Paint pdfStroke(int color, float width) {
        Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(width);
        return paint;
    }

    private static Paint pdfFill(int color) {
        Paint paint = new Paint();
        paint.setColor(color);
        paint.setStyle(Paint.Style.FILL);
        return paint;
    }

    private static final class PdfRenderer {
        private final List<byte[]> images = new ArrayList<byte[]>();
        private Bitmap bitmap;
        private Canvas canvas;
        private float y;
        private int pageIndex;

        private final Paint titlePaint = pdfPaint(PDF_COLOR_DARK, 26f * PDF_SCALE, true, false);
        private final Paint subtitlePaint = pdfPaint(PDF_COLOR_GRAY, 15f * PDF_SCALE, false,
                false);
        private final Paint authorPaint = pdfPaint(PDF_COLOR_LIGHT, 12.5f * PDF_SCALE, false,
                false);
        private final Paint headingPaint = pdfPaint(PDF_COLOR_DARK, 17f * PDF_SCALE, true,
                false);
        private final Paint bodyPaint = pdfPaint(PDF_COLOR_TEXT, 12.5f * PDF_SCALE, false,
                false);
        private final Paint bodyBoldPaint = pdfPaint(PDF_COLOR_TEXT, 12.5f * PDF_SCALE, true,
                false);
        private final Paint quotePaint = pdfPaint(PDF_COLOR_GRAY, 12.5f * PDF_SCALE, false,
                false);
        private final Paint codePaint = pdfPaint(0xFF404040, 11f * PDF_SCALE, false, true);
        private final Paint tablePaint = pdfPaint(PDF_COLOR_TEXT, 10.5f * PDF_SCALE, false,
                false);
        private final Paint tableHeaderPaint = pdfPaint(PDF_COLOR_DARK, 10.5f * PDF_SCALE,
                true, false);
        private final Paint footerPaint = pdfPaint(PDF_COLOR_LIGHT, 9f * PDF_SCALE, false,
                false);
        private final Paint borderPaint = pdfStroke(0xFFBFBFBF, 1.2f);
        private final Paint headerFill = pdfFill(0xFFF2F2F2);
        private final Paint codeFill = pdfFill(0xFFF2F2F2);
        private final Paint quoteBar = pdfFill(0xFFBFBFBF);

        void start() {
            initPage();
        }

        private void initPage() {
            bitmap = Bitmap.createBitmap(PDF_PX_W, PDF_PX_H, Bitmap.Config.ARGB_8888);
            canvas = new Canvas(bitmap);
            canvas.drawColor(Color.WHITE);
            y = PDF_MARGIN;
            pageIndex++;
        }

        private void finishPage() {
            if (bitmap == null) {
                return;
            }
            String footer = "第 " + pageIndex + " 页";
            float width = footerPaint.measureText(footer);
            canvas.drawText(footer, (PDF_PX_W - width) / 2f, PDF_PX_H - 40f, footerPaint);
            ByteArrayOutputStream out = new ByteArrayOutputStream(128 * 1024);
            bitmap.compress(Bitmap.CompressFormat.JPEG, 78, out);
            images.add(out.toByteArray());
            bitmap.recycle();
            bitmap = null;
            canvas = null;
        }

        private void ensure(float needed) {
            if (y + needed > PDF_PX_H - PDF_MARGIN) {
                finishPage();
                initPage();
            }
        }

        void gap(float height) {
            y += height;
        }

        private void centered(String text, Paint paint, float lineFactor) {
            if (text == null || text.isEmpty()) {
                return;
            }
            float lineHeight = paint.getTextSize() * lineFactor;
            for (String line : wrap(text, paint, PDF_CONTENT_W)) {
                ensure(lineHeight);
                if (!line.isEmpty()) {
                    float width = paint.measureText(line);
                    canvas.drawText(line, PDF_MARGIN + (PDF_CONTENT_W - width) / 2f,
                            y + paint.getTextSize(), paint);
                }
                y += lineHeight;
            }
        }

        void title(String text) {
            centered(text, titlePaint, 1.25f);
            gap(10f);
        }

        void subtitle(String text) {
            centered(text, subtitlePaint, 1.45f);
            gap(4f);
        }

        void author(String text) {
            centered(text, authorPaint, 1.5f);
            gap(6f);
        }

        void heading(String text) {
            float size = headingPaint.getTextSize();
            float lineHeight = size * 1.45f;
            y += 12f;
            ensure(lineHeight);
            for (String line : wrap(text, headingPaint, PDF_CONTENT_W)) {
                ensure(lineHeight);
                canvas.drawText(line, PDF_MARGIN, y + size, headingPaint);
                y += lineHeight;
            }
            y += 4f;
        }

        void paragraph(String text) {
            float size = bodyPaint.getTextSize();
            float lineHeight = size * 1.7f;
            boolean[] bold = new boolean[]{false};
            for (String line : wrap(normalizeInline(text), bodyPaint, PDF_CONTENT_W)) {
                ensure(lineHeight);
                if (!line.isEmpty()) {
                    drawMixed(line, PDF_MARGIN, y + size, bodyPaint, bold);
                }
                y += lineHeight;
            }
            y += 6f;
        }

        /** Draws a line, honouring **bold** runs (state is carried across wrapped lines). */
        private void drawMixed(String line, float x, float baselineY, Paint normal, boolean[] bold) {
            float cursor = x;
            int i = 0;
            int n = line.length();
            while (i <= n) {
                int idx = line.indexOf("**", i);
                String part = idx < 0 ? line.substring(i) : line.substring(i, idx);
                if (!part.isEmpty()) {
                    Paint paint = bold[0] ? (normal == bodyPaint ? bodyBoldPaint : normal) : normal;
                    canvas.drawText(part, cursor, baselineY, paint);
                    cursor += paint.measureText(part);
                }
                if (idx < 0) break;
                bold[0] = !bold[0];
                i = idx + 2;
            }
        }

        void bullet(String text, int number) {
            float size = bodyPaint.getTextSize();
            float lineHeight = size * 1.7f;
            boolean[] bold = new boolean[]{false};
            List<String> lines = wrap(normalizeInline(text), bodyPaint, PDF_CONTENT_W - 34f);
            ensure(lineHeight);
            String marker = number > 0 ? number + ". " : "• ";
            canvas.drawText(marker, PDF_MARGIN + 6f, y + size, bodyPaint);
            drawMixed(lines.get(0), PDF_MARGIN + 34f, y + size, bodyPaint, bold);
            y += lineHeight;
            for (int i = 1; i < lines.size(); i++) {
                ensure(lineHeight);
                drawMixed(lines.get(i), PDF_MARGIN + 34f, y + size, bodyPaint, bold);
                y += lineHeight;
            }
            y += 2f;
        }

        void quote(String text) {
            float size = quotePaint.getTextSize();
            float lineHeight = size * 1.7f;
            float startY = y;
            for (String line : wrap(text, quotePaint, PDF_CONTENT_W - 30f)) {
                ensure(lineHeight);
                if (startY == y) {
                    startY = y;
                }
                canvas.drawText(line, PDF_MARGIN + 20f, y + size, quotePaint);
                y += lineHeight;
            }
            y += 6f;
        }

        void code(String text) {
            float size = codePaint.getTextSize();
            float lineHeight = size * 1.5f;
            for (String line : wrap(text, codePaint, PDF_CONTENT_W - 28f)) {
                ensure(lineHeight + 4f);
                canvas.drawRect(PDF_MARGIN, y - 1f, PDF_MARGIN + PDF_CONTENT_W,
                        y + lineHeight, codeFill);
                canvas.drawText(line, PDF_MARGIN + 10f, y + size, codePaint);
                y += lineHeight;
            }
            y += 8f;
        }

        private float tableRowHeight(List<String> cells, float[] widths) {
            int cols = widths.length;
            int maxLines = 1;
            for (int i = 0; i < cols; i++) {
                String cell = i < cells.size() ? cells.get(i) : "";
                float available = Math.max(20f, widths[i] - 12f);
                maxLines = Math.max(maxLines, wrap(cell, tablePaint, available).size());
            }
            return maxLines * (tablePaint.getTextSize() * 1.35f) + 10f;
        }

        private void drawTableRow(List<String> cells, float[] widths, float rowHeight,
                                  boolean header) {
            Paint paint = header ? tableHeaderPaint : tablePaint;
            float lineHeight = paint.getTextSize() * 1.35f;
            boolean hasHeader = header;
            float x = PDF_MARGIN;
            for (int i = 0; i < widths.length; i++) {
                float width = widths[i];
                if (header) {
                    canvas.drawRect(x, y, x + width, y + rowHeight, headerFill);
                }
                canvas.drawRect(x, y, x + width, y + rowHeight, borderPaint);
                String cell = i < cells.size() ? cells.get(i) : "";
                List<String> lines = wrap(cell, paint, Math.max(20f, width - 12f));
                float textY = y + 6f;
                for (String line : lines) {
                    canvas.drawText(line, x + 6f, textY + paint.getTextSize(), paint);
                    textY += lineHeight;
                }
                x += width;
            }
            if (!hasHeader) {
                // 保留：数据行是否需要额外处理由调用方决定
            }
        }

        void table(List<String> header, List<List<String>> rows) {
            int cols = 0;
            if (!header.isEmpty()) {
                cols = header.size();
            }
            for (List<String> row : rows) {
                cols = Math.max(cols, row.size());
            }
            cols = Math.max(cols, 1);
            float columnWidth = PDF_CONTENT_W / cols;
            float[] widths = new float[cols];
            for (int i = 0; i < cols; i++) {
                widths[i] = columnWidth;
            }
            boolean hasHeader = !header.isEmpty();
            float headerHeight = hasHeader ? tableRowHeight(header, widths) : 0f;
            if (hasHeader) {
                ensure(headerHeight);
                drawTableRow(header, widths, headerHeight, true);
                y += headerHeight;
            }
            for (List<String> row : rows) {
                float rowHeight = tableRowHeight(row, widths);
                if (y + rowHeight > PDF_PX_H - PDF_MARGIN) {
                    finishPage();
                    initPage();
                    if (hasHeader) {
                        drawTableRow(header, widths, headerHeight, true);
                        y += headerHeight;
                    }
                }
                drawTableRow(row, widths, rowHeight, false);
                y += rowHeight;
            }
            y += 8f;
        }

        void pageBreak() {
            finishPage();
            initPage();
        }

        List<byte[]> finish() {
            if (bitmap != null) {
                finishPage();
            }
            if (images.isEmpty()) {
                initPage();
                finishPage();
            }
            return images;
        }
    }

    private static List<String> wrap(String text, Paint paint, float maxWidth) {
        List<String> lines = new ArrayList<String>();
        if (text == null) {
            text = "";
        }
        String[] paragraphs = text.split("\n", -1);
        for (String paragraph : paragraphs) {
            if (paragraph.isEmpty()) {
                lines.add("");
                continue;
            }
            StringBuilder current = new StringBuilder();
            float width = 0f;
            int lastSpace = -1;
            for (int i = 0; i < paragraph.length(); i++) {
                char ch = paragraph.charAt(i);
                float charWidth = paint.measureText(String.valueOf(ch));
                if (width + charWidth > maxWidth && current.length() > 0) {
                    if (lastSpace >= 0 && lastSpace < current.length() - 1) {
                        String left = current.substring(0, lastSpace);
                        String right = current.substring(lastSpace + 1);
                        lines.add(left);
                        current.setLength(0);
                        current.append(right);
                        width = paint.measureText(right);
                    } else {
                        lines.add(current.toString());
                        current.setLength(0);
                        width = 0f;
                    }
                    lastSpace = -1;
                    if (ch == ' ') {
                        continue;
                    }
                }
                current.append(ch);
                width += charWidth;
                if (ch == ' ') {
                    lastSpace = current.length() - 1;
                }
            }
            lines.add(current.toString());
        }
        return lines;
    }

    private static byte[] buildPdf(Doc doc) throws IOException {
        PdfRenderer renderer = new PdfRenderer();
        renderer.start();
        if (!isEmpty(doc.title)) {
            renderer.title(doc.title);
        }
        if (!isEmpty(doc.subtitle)) {
            renderer.subtitle(doc.subtitle);
        }
        if (!isEmpty(doc.author)) {
            renderer.author(doc.author);
        }
        int number = 0;
        for (Block block : doc.blocks) {
            if (block.type == BLOCK_HEADING) {
                renderer.heading(block.text);
            } else if (block.type == BLOCK_TEXT) {
                renderer.paragraph(block.text);
            } else if (block.type == BLOCK_BULLETS) {
                for (String item : block.items) {
                    renderer.bullet(item, 0);
                }
                renderer.gap(4f);
            } else if (block.type == BLOCK_NUMBERS) {
                number = 0;
                for (String item : block.items) {
                    number++;
                    renderer.bullet(item, number);
                }
                renderer.gap(4f);
            } else if (block.type == BLOCK_TABLE) {
                renderer.table(block.header, block.rows);
            } else if (block.type == BLOCK_QUOTE) {
                renderer.quote(block.text);
            } else if (block.type == BLOCK_CODE) {
                renderer.code(block.text);
            } else if (block.type == BLOCK_PAGEBREAK) {
                renderer.pageBreak();
            }
        }
        List<byte[]> images = renderer.finish();
        return assemblePdf(images);
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String pad10(int value) {
        return padLeft(Integer.toString(value), 10, '0');
    }

    private static byte[] assemblePdf(List<byte[]> images) throws IOException {
        int count = images.size();
        ByteArrayOutputStream out = new ByteArrayOutputStream(256 * 1024 + count * 8192);
        List<Integer> offsets = new ArrayList<Integer>();
        writeAscii(out, "%PDF-1.4\n");
        out.write(new byte[]{0x25, (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, 0x0A});
        offsets.add(out.size());
        writeAscii(out, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                kids.append(' ');
            }
            kids.append(3 + i * 3).append(" 0 R");
        }
        offsets.add(out.size());
        writeAscii(out, "2 0 obj\n<< /Type /Pages /Kids [" + kids + "] /Count "
                + count + " >>\nendobj\n");
        for (int i = 0; i < count; i++) {
            byte[] jpeg = images.get(i);
            int pageId = 3 + i * 3;
            int contentId = pageId + 1;
            int imageId = pageId + 2;
            offsets.add(out.size());
            writeAscii(out, pageId + " 0 obj\n<< /Type /Page /Parent 2 0 R "
                    + "/MediaBox [0 0 " + PDF_PT_W + " " + PDF_PT_H + "] "
                    + "/Resources << /XObject << /Im0 " + imageId + " 0 R >> "
                    + "/ProcSet [/PDF /ImageC] >> /Contents " + contentId
                    + " 0 R >>\nendobj\n");
            String content = "q\n" + PDF_PT_W + " 0 0 " + PDF_PT_H + " 0 0 cm\n/Im0 Do\nQ\n";
            offsets.add(out.size());
            writeAscii(out, contentId + " 0 obj\n<< /Length " + content.length()
                    + " >>\nstream\n" + content + "endstream\nendobj\n");
            offsets.add(out.size());
            writeAscii(out, imageId + " 0 obj\n<< /Type /XObject /Subtype /Image /Width "
                    + PDF_PX_W + " /Height " + PDF_PX_H
                    + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode"
                    + " /Length " + jpeg.length + " >>\nstream\n");
            out.write(jpeg);
            writeAscii(out, "\nendstream\nendobj\n");
        }
        int xrefOffset = out.size();
        int total = offsets.size() + 1;
        StringBuilder xref = new StringBuilder();
        xref.append("xref\n0 ").append(total).append('\n');
        xref.append("0000000000 65535 f \n");
        for (Integer offset : offsets) {
            xref.append(pad10(offset)).append(" 00000 n \n");
        }
        xref.append("trailer\n<< /Size ").append(total).append(" /Root 1 0 R >>\n");
        xref.append("startxref\n").append(xrefOffset).append("\n%%EOF\n");
        writeAscii(out, xref.toString());
        return out.toByteArray();
    }

    // =====================================================================
    // Markdown / TXT / CSV
    // =====================================================================

    private static byte[] buildMarkdown(Doc doc) {
        StringBuilder sb = new StringBuilder(4096);
        if (!isEmpty(doc.title)) {
            sb.append("# ").append(doc.title).append("\n\n");
        }
        if (!isEmpty(doc.subtitle)) {
            sb.append(doc.subtitle).append("\n\n");
        }
        if (!isEmpty(doc.author)) {
            sb.append('*').append(doc.author).append('*').append("\n\n");
        }
        int number = 0;
        for (Block block : doc.blocks) {
            if (block.type == BLOCK_HEADING) {
                sb.append("## ").append(block.text).append("\n\n");
            } else if (block.type == BLOCK_TEXT) {
                sb.append(block.text).append("\n\n");
            } else if (block.type == BLOCK_BULLETS) {
                for (String item : block.items) {
                    sb.append("- ").append(item).append('\n');
                }
                sb.append('\n');
            } else if (block.type == BLOCK_NUMBERS) {
                number = 0;
                for (String item : block.items) {
                    number++;
                    sb.append(number).append(". ").append(item).append('\n');
                }
                sb.append('\n');
            } else if (block.type == BLOCK_TABLE) {
                markdownTable(sb, block);
                sb.append('\n');
            } else if (block.type == BLOCK_QUOTE) {
                for (String line : block.text.split("\n", -1)) {
                    sb.append("> ").append(line).append('\n');
                }
                sb.append('\n');
            } else if (block.type == BLOCK_CODE) {
                sb.append("```").append(block.lang == null ? "" : block.lang).append('\n');
                sb.append(block.text).append('\n');
                sb.append("```\n\n");
            } else if (block.type == BLOCK_PAGEBREAK) {
                sb.append("---\n\n");
            }
        }
        if (sb.length() == 0) {
            sb.append("# 文档\n");
        }
        return utf8(sb.toString());
    }

    private static void markdownTable(StringBuilder sb, Block block) {
        List<String> effectiveHeader = block.header;
        if (effectiveHeader.isEmpty()) {
            int cols = 0;
            for (List<String> row : block.rows) {
                cols = Math.max(cols, row.size());
            }
            effectiveHeader = new ArrayList<String>();
            for (int c = 0; c < cols; c++) {
                effectiveHeader.add("列" + (c + 1));
            }
        }
        StringBuilder header = new StringBuilder("|");
        StringBuilder separator = new StringBuilder("|");
        for (int i = 0; i < effectiveHeader.size(); i++) {
            header.append(' ').append(markdownCell(effectiveHeader.get(i))).append(" |");
            separator.append(" --- |");
        }
        sb.append(header).append('\n').append(separator).append('\n');
        for (List<String> row : block.rows) {
            sb.append('|');
            for (int c = 0; c < effectiveHeader.size(); c++) {
                String cell = c < row.size() ? row.get(c) : "";
                sb.append(' ').append(markdownCell(cell)).append(" |");
            }
            sb.append('\n');
        }
    }

    private static String markdownCell(String cell) {
        if (cell == null) {
            return "";
        }
        return cell.replace("|", "\\|").replace('\n', ' ').replace('\r', ' ');
    }

    private static byte[] buildText(Doc doc) {
        StringBuilder sb = new StringBuilder(4096);
        int rule = 56;
        if (!isEmpty(doc.title)) {
            sb.append(repeat('=', rule)).append('\n');
            sb.append("  ").append(doc.title).append('\n');
            sb.append(repeat('=', rule)).append("\n\n");
        }
        if (!isEmpty(doc.subtitle)) {
            sb.append(doc.subtitle).append("\n\n");
        }
        if (!isEmpty(doc.author)) {
            sb.append("作者：").append(doc.author).append("\n\n");
        }
        int number = 0;
        for (Block block : doc.blocks) {
            if (block.type == BLOCK_HEADING) {
                sb.append('\n').append(block.text).append('\n');
                sb.append(repeat('-', Math.max(6, displayUnits(block.text)))).append('\n');
            } else if (block.type == BLOCK_TEXT) {
                sb.append(stripBold(block.text)).append('\n');
            } else if (block.type == BLOCK_BULLETS) {
                for (String item : block.items) {
                    sb.append("• ").append(stripBold(item)).append('\n');
                }
            } else if (block.type == BLOCK_NUMBERS) {
                number = 0;
                for (String item : block.items) {
                    number++;
                    sb.append(number).append(". ").append(stripBold(item)).append('\n');
                }
            } else if (block.type == BLOCK_TABLE) {
                textTable(sb, block);
            } else if (block.type == BLOCK_QUOTE) {
                for (String line : block.text.split("\n", -1)) {
                    sb.append("> ").append(stripBold(line)).append('\n');
                }
            } else if (block.type == BLOCK_CODE) {
                sb.append(repeat('-', 32)).append('\n');
                for (String line : block.text.split("\n", -1)) {
                    sb.append("    ").append(line).append('\n');
                }
                sb.append(repeat('-', 32)).append('\n');
            } else if (block.type == BLOCK_PAGEBREAK) {
                sb.append('\n').append(repeat('-', rule)).append("\n\n");
            }
            sb.append('\n');
        }
        if (sb.length() == 0) {
            sb.append("文档\n");
        }
        return utf8(sb.toString());
    }

    private static void textTable(StringBuilder sb, Block block) {
        int cols = block.header.size();
        for (List<String> row : block.rows) {
            cols = Math.max(cols, row.size());
        }
        if (cols == 0) {
            return;
        }
        int[] widths = new int[cols];
        if (!block.header.isEmpty()) {
            for (int c = 0; c < cols && c < block.header.size(); c++) {
                widths[c] = displayUnits(block.header.get(c));
            }
        }
        for (List<String> row : block.rows) {
            for (int c = 0; c < cols && c < row.size(); c++) {
                widths[c] = Math.max(widths[c], displayUnits(row.get(c)));
            }
        }
        if (!block.header.isEmpty()) {
            appendTextRow(sb, block.header, widths);
        }
        StringBuilder ruler = new StringBuilder();
        for (int c = 0; c < cols; c++) {
            if (c > 0) {
                ruler.append(" + ");
            }
            ruler.append(repeat('-', Math.max(2, widths[c])));
        }
        sb.append(ruler).append('\n');
        for (List<String> row : block.rows) {
            appendTextRow(sb, row, widths);
        }
    }

    private static void appendTextRow(StringBuilder sb, List<String> cells, int[] widths) {
        for (int c = 0; c < widths.length; c++) {
            if (c > 0) {
                sb.append(" | ");
            }
            String cell = c < cells.size() ? cells.get(c) : "";
            String flat = stripBold(cell).replace('\n', ' ');
            sb.append(flat);
            int pad = widths[c] - displayUnits(flat);
            if (pad > 0 && c < widths.length - 1) {
                sb.append(repeat(' ', pad));
            }
        }
        sb.append('\n');
    }

    private static byte[] buildCsv(Doc doc) {
        List<Table> tables = new ArrayList<Table>();
        for (Block block : doc.blocks) {
            if (block.type == BLOCK_TABLE) {
                tables.add(new Table(block.header, block.rows));
            }
        }
        StringBuilder sb = new StringBuilder(4096);
        if (tables.isEmpty()) {
            List<String> rows = new ArrayList<String>();
            if (!isEmpty(doc.title)) {
                rows.add(doc.title);
            }
            for (Block block : doc.blocks) {
                if (block.type == BLOCK_HEADING) {
                    rows.add(block.text);
                } else if (block.type == BLOCK_TEXT) {
                    rows.add(stripBold(block.text));
                } else if (block.type == BLOCK_BULLETS) {
                    for (String item : block.items) {
                        rows.add("• " + stripBold(item));
                    }
                } else if (block.type == BLOCK_NUMBERS) {
                    int n = 0;
                    for (String item : block.items) {
                        n++;
                        rows.add(n + ". " + stripBold(item));
                    }
                } else if (block.type == BLOCK_QUOTE) {
                    rows.add(stripBold(block.text));
                } else if (block.type == BLOCK_CODE) {
                    for (String line : block.text.split("\n", -1)) {
                        rows.add("    " + line);
                    }
                }
            }
            if (rows.isEmpty() && !isEmpty(doc.title)) {
                rows.add(doc.title);
            }
            for (String row : rows) {
                sb.append(csvField(row)).append('\n');
            }
            return utf8(sb.toString());
        }
        for (int t = 0; t < tables.size(); t++) {
            Table table = tables.get(t);
            if (tables.size() > 1) {
                sb.append(csvField("# 表" + (t + 1))).append('\n');
            }
            if (!table.header.isEmpty()) {
                csvRow(sb, table.header);
            }
            for (List<String> row : table.rows) {
                csvRow(sb, row);
            }
            if (t < tables.size() - 1) {
                sb.append('\n');
            }
        }
        return utf8(sb.toString());
    }

    private static void csvRow(StringBuilder sb, List<String> cells) {
        for (int i = 0; i < cells.size(); i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(csvField(cells.get(i)));
        }
        sb.append('\n');
    }

    private static String csvField(String value) {
        if (value == null) {
            return "";
        }
        boolean quote = value.indexOf(',') >= 0 || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0;
        String escaped = value.replace("\"", "\"\"");
        if (!quote) {
            return escaped;
        }
        return '"' + escaped + '"';
    }
}