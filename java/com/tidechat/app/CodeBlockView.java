package com.tidechat.app;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.LineBackgroundSpan;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 聊天消息里的代码块 / 终端命令 / 特殊文本卡片。
 *
 * <p>自绘卡片：语言标签 + 复制（已复制反馈）+ 保存（由上层写文件）+ 折叠 / 换行切换，
 * 代码区等宽字体、可选中、可横向滚动，自行实现的 tokenizer 做语法高亮（只加 Spannable，
 * 绝不改变文本长度，复制内容与原文完全一致）。终端命令使用深色终端风格，diff 使用红绿行底色。</p>
 */
public class CodeBlockView extends LinearLayout {

    /** “保存”动作回调，由上层负责真正写文件 / 弹 toast。 */
    public interface SaveListener {
        void onSave(String lang, String code);
    }

    private static final int MAX_COLLAPSED_LINES = 28;

    // 终端风格（浅色主题下也使用深色）
    private static final int TERMINAL_BG = 0xFF1E1F22;
    private static final int TERMINAL_HEADER_BG = 0xFF2A2B31;
    private static final int TERMINAL_HEADER_TEXT = 0xFFCFCFCF;
    private static final int TERMINAL_TEXT = 0xFFE6E6E6;
    private static final int TERMINAL_MUTED = 0xFF8B949E;
    private static final int TERMINAL_ARG = 0xFF9CDCFE;
    private static final int TERMINAL_STRING = 0xFF98C379;
    private static final int TERMINAL_PROMPT = 0xFF7EE787;

    private static final Set<String> TERMINAL_LANGS = set(
            "bash", "sh", "shell", "zsh", "console", "terminal", "powershell", "cmd", "ps1");

    /** 有语法高亮规则的“基础语言名”（见 base(...)）。 */
    private static final Set<String> SYNTAX_LANGS = set(
            "java", "kotlin", "scala", "c", "cpp", "csharp", "objectivec", "javascript",
            "typescript", "go", "rust", "swift", "dart", "php", "ruby", "python", "lua",
            "sql", "json", "yaml", "toml", "ini", "dockerfile", "makefile", "nginx", "css",
            "xml", "html");

    private static final Set<String> EMPTY = Collections.emptySet();

    // ---------------------------------------------------------------- 关键字表

    private static final Set<String> JAVA = set(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
            "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
            "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "native", "new", "package", "private", "protected", "public",
            "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "var", "void", "volatile", "while", "record",
            "sealed", "permits", "yield", "true", "false", "null");

    private static final Set<String> KOTLIN = set(
            "package", "import", "class", "interface", "object", "fun", "val", "var", "typealias",
            "constructor", "init", "this", "super", "if", "else", "when", "for", "while", "do",
            "try", "catch", "finally", "throw", "return", "break", "continue", "is", "in", "as",
            "null", "true", "false", "open", "final", "abstract", "sealed", "data", "enum",
            "annotation", "companion", "inner", "private", "protected", "public", "internal",
            "override", "lateinit", "const", "suspend", "inline", "noinline", "crossinline",
            "reified", "operator", "infix", "tailrec", "external", "by", "where", "out", "vararg",
            "dynamic", "actual", "expect", "get", "set");

    private static final Set<String> SCALA = set(
            "abstract", "case", "catch", "class", "def", "do", "else", "extends", "false", "final",
            "finally", "for", "forSome", "if", "implicit", "import", "lazy", "match", "new",
            "null", "object", "override", "package", "private", "protected", "return", "sealed",
            "super", "this", "throw", "trait", "try", "true", "type", "val", "var", "while",
            "with", "yield");

    private static final Set<String> C = set(
            "auto", "break", "case", "char", "const", "continue", "default", "do", "double",
            "else", "enum", "extern", "float", "for", "goto", "if", "inline", "int", "long",
            "register", "restrict", "return", "short", "signed", "sizeof", "static", "struct",
            "switch", "typedef", "union", "unsigned", "void", "volatile", "while", "true", "false",
            "NULL");

    private static final Set<String> CPP = set(
            "auto", "break", "case", "catch", "char", "class", "const", "constexpr", "const_cast",
            "continue", "decltype", "default", "delete", "do", "double", "dynamic_cast", "else",
            "enum", "explicit", "extern", "false", "final", "float", "for", "friend", "goto",
            "if", "inline", "int", "long", "mutable", "namespace", "new", "noexcept", "nullptr",
            "operator", "override", "private", "protected", "public", "register",
            "reinterpret_cast", "return", "short", "signed", "sizeof", "static",
            "static_cast", "struct", "switch", "template", "this", "throw", "true", "try",
            "typedef", "typename", "union", "unsigned", "using", "virtual", "void", "volatile",
            "while", "bool");

    private static final Set<String> CSHARP = set(
            "abstract", "as", "async", "await", "base", "bool", "break", "byte", "case", "catch",
            "char", "checked", "class", "const", "continue", "decimal", "default", "delegate",
            "do", "double", "else", "enum", "event", "explicit", "extern", "false", "finally",
            "fixed", "float", "for", "foreach", "get", "goto", "if", "implicit", "in", "init",
            "int", "interface", "internal", "is", "lock", "long", "nameof", "namespace", "new",
            "null", "object", "operator", "out", "override", "params", "partial", "private",
            "protected", "public", "readonly", "record", "ref", "return", "sbyte", "sealed",
            "set", "short", "sizeof", "stackalloc", "static", "string", "struct", "switch",
            "this", "throw", "true", "try", "typeof", "uint", "ulong", "unchecked", "unsafe",
            "ushort", "using", "value", "var", "virtual", "void", "volatile", "when", "where",
            "while", "yield");

    private static final Set<String> OBJC = set(
            "auto", "break", "case", "char", "const", "continue", "default", "do", "double",
            "else", "enum", "extern", "float", "for", "goto", "if", "inline", "int", "long",
            "register", "return", "short", "signed", "sizeof", "static", "struct", "switch",
            "typedef", "union", "unsigned", "void", "volatile", "while", "interface",
            "implementation", "property", "synthesize", "dynamic", "selector", "end", "nonatomic",
            "strong", "weak", "copy", "assign", "readonly", "readwrite", "instancetype", "id",
            "nil", "YES", "NO", "self", "super");

    private static final Set<String> JS = set(
            "break", "case", "catch", "class", "const", "continue", "debugger", "default",
            "delete", "do", "else", "export", "extends", "false", "finally", "for", "from",
            "function", "get", "if", "import", "in", "instanceof", "let", "new", "null", "of",
            "return", "set", "static", "super", "switch", "this", "throw", "true", "try",
            "typeof", "undefined", "var", "void", "while", "with", "yield", "async", "await",
            "NaN", "Infinity");

    private static final Set<String> TS = set(
            "break", "case", "catch", "class", "const", "continue", "debugger", "default",
            "delete", "do", "else", "export", "extends", "false", "finally", "for", "from",
            "function", "get", "if", "import", "in", "instanceof", "let", "new", "null", "of",
            "return", "set", "static", "super", "switch", "this", "throw", "true", "try",
            "typeof", "undefined", "var", "void", "while", "with", "yield", "async", "await",
            "interface", "type", "enum", "implements", "namespace", "declare", "abstract",
            "readonly", "public", "private", "protected", "keyof", "infer", "is", "asserts",
            "unknown", "never", "any", "string", "number", "boolean", "symbol", "bigint",
            "object", "satisfies", "override");

    private static final Set<String> GO = set(
            "package", "import", "func", "var", "const", "type", "struct", "interface", "map",
            "chan", "go", "defer", "select", "case", "default", "if", "else", "for", "range",
            "break", "continue", "return", "goto", "fallthrough", "switch", "nil", "true",
            "false", "iota", "make", "new", "len", "cap", "append", "copy", "delete", "panic",
            "recover");

    private static final Set<String> RUST = set(
            "fn", "let", "mut", "const", "static", "struct", "enum", "trait", "impl", "use",
            "pub", "mod", "crate", "super", "self", "Self", "match", "if", "else", "loop",
            "while", "for", "in", "return", "break", "continue", "move", "ref", "as", "where",
            "unsafe", "extern", "dyn", "async", "await", "type", "true", "false", "Some", "None",
            "Ok", "Err");

    private static final Set<String> SWIFT = set(
            "func", "let", "var", "class", "struct", "enum", "protocol", "extension", "import",
            "if", "else", "guard", "switch", "case", "default", "for", "in", "while", "repeat",
            "return", "break", "continue", "throw", "throws", "try", "catch", "do", "defer",
            "inout", "mutating", "static", "final", "public", "private", "fileprivate",
            "internal", "open", "override", "init", "deinit", "self", "Self", "super", "nil",
            "true", "false", "async", "await", "some", "any", "where", "typealias",
            "associatedtype", "subscript", "operator", "convenience", "required", "lazy",
            "weak", "unowned");

    private static final Set<String> DART = set(
            "class", "abstract", "extends", "implements", "with", "mixin", "final", "const",
            "var", "late", "static", "void", "int", "double", "num", "String", "bool", "List",
            "Map", "Set", "dynamic", "if", "else", "for", "while", "do", "switch", "case",
            "break", "continue", "return", "try", "catch", "finally", "throw", "async", "await",
            "yield", "import", "export", "library", "part", "typedef", "new", "this", "super",
            "null", "true", "false", "required", "factory", "get", "set", "is", "as", "in",
            "covariant");

    private static final Set<String> PHP = set(
            "function", "class", "interface", "trait", "extends", "implements", "public",
            "private", "protected", "static", "const", "var", "new", "return", "if", "else",
            "elseif", "for", "foreach", "while", "do", "switch", "case", "break", "continue",
            "try", "catch", "finally", "throw", "echo", "print", "include", "include_once",
            "require", "require_once", "namespace", "use", "as", "array", "null", "true",
            "false", "this", "self", "parent", "instanceof", "fn", "match", "yield", "abstract",
            "final", "global", "isset", "unset", "empty", "list", "declare", "clone");

    private static final Set<String> RUBY = set(
            "def", "end", "class", "module", "if", "elsif", "else", "unless", "while", "until",
            "for", "in", "do", "begin", "rescue", "ensure", "raise", "return", "yield", "break",
            "next", "redo", "retry", "self", "nil", "true", "false", "and", "or", "not", "then",
            "case", "when", "require", "require_relative", "attr_accessor", "attr_reader",
            "attr_writer", "puts", "print", "lambda", "proc", "new");

    private static final Set<String> PYTHON = set(
            "def", "class", "return", "if", "elif", "else", "for", "while", "break", "continue",
            "pass", "import", "from", "as", "try", "except", "finally", "raise", "with", "lambda",
            "global", "nonlocal", "assert", "del", "yield", "async", "await", "in", "is", "not",
            "and", "or", "None", "True", "False", "match", "case", "self", "print", "len",
            "range", "enumerate", "zip", "open", "super", "isinstance");

    private static final Set<String> LUA = set(
            "function", "end", "local", "if", "then", "else", "elseif", "for", "while", "repeat",
            "until", "do", "return", "break", "in", "nil", "true", "false", "and", "or", "not",
            "goto", "require", "print", "pairs", "ipairs", "type", "tostring", "tonumber");

    private static final Set<String> SQL = set(
            "select", "from", "where", "insert", "into", "values", "update", "set", "delete",
            "create", "table", "alter", "drop", "index", "view", "join", "left", "right",
            "inner", "outer", "full", "on", "group", "by", "order", "having", "limit", "offset",
            "as", "and", "or", "not", "null", "is", "in", "exists", "between", "like",
            "distinct", "union", "all", "case", "when", "then", "else", "end", "primary", "key",
            "foreign", "references", "default", "unique", "check", "count", "sum", "avg", "min",
            "max", "asc", "desc", "with", "returning", "begin", "commit", "rollback", "truncate",
            "constraint", "database", "schema", "describe", "explain", "int", "integer",
            "varchar", "text", "boolean", "date", "timestamp", "decimal", "float", "double",
            "serial", "grant", "revoke");

    private static final Set<String> JSON = set("true", "false", "null");

    private static final Set<String> YAML = set("true", "false", "null", "yes", "no", "on", "off");

    private static final Set<String> TOML = set("true", "false");

    private static final Set<String> INI = set("true", "false");

    private static final Set<String> DOCKER = set(
            "from", "run", "cmd", "label", "maintainer", "expose", "env", "add", "copy",
            "entrypoint", "volume", "user", "workdir", "arg", "onbuild", "stopsignal",
            "healthcheck", "shell");

    private static final Set<String> MAKE = set(
            "include", "define", "endef", "ifeq", "ifneq", "ifdef", "ifndef", "else", "endif",
            "export", "unexport", "override", "vpath", "sinclude");

    private static final Set<String> NGINX = set(
            "server", "location", "listen", "root", "index", "proxy_pass", "upstream", "http",
            "events", "worker_processes", "include", "rewrite", "return", "add_header",
            "try_files", "ssl_certificate", "ssl_certificate_key", "error_page",
            "client_max_body_size", "gzip", "expires", "access_log", "error_log", "if", "set");

    private static final Set<String> CSS = set(
            "important", "media", "supports", "keyframes", "import", "charset", "font-face");

    // ---------------------------------------------------------------- 实例字段

    private final Context ctx;
    private final Palette p;
    private final String lang;
    private final String rawCode;
    private final String displayCode;
    private final int totalLines;
    private final boolean terminal;
    private final boolean diff;
    private final float fontScale;
    private final int headerTextColor;
    private final int baseTextColor;
    private final int accentColor;
    private final int colorKeyword;
    private final int colorString;
    private final int colorComment;
    private final int colorNumber;
    private final int colorFunction;
    private final int colorType;

    private LinearLayout bodyRow;
    private FrameLayout codeArea;
    private TextView codeView;
    private HorizontalScrollView hScroll;
    private Gutter gutter;
    private SpannableStringBuilder fullSpans;

    private boolean wrap;
    private boolean expanded;

    private TextView wrapBtn;
    private TextView expandBtn;
    private TextView saveBtn;
    private TextView copyBtn;
    private TextView footerBtn;

    private SaveListener saveListener;
    private Runnable copyReset;

    // ---------------------------------------------------------------- 构造

    public CodeBlockView(Context c, Palette p, String lang, String code) {
        super(c);
        this.ctx = c;
        this.p = p != null ? p : Palette.of(c);
        this.lang = normLang(lang);
        this.rawCode = code == null ? "" : code;
        this.fontScale = new Prefs(c).fontScale();
        this.terminal = isTerminalLang(this.lang);
        this.diff = "diff".equals(this.lang) || "patch".equals(this.lang);

        String d = this.rawCode.replace("\r\n", "\n").replace('\r', '\n');
        if (d.endsWith("\n")) d = d.substring(0, d.length() - 1);
        this.displayCode = d;
        this.totalLines = countLines(d);

        this.headerTextColor = terminal ? TERMINAL_HEADER_TEXT : p.text2;
        this.baseTextColor = terminal ? TERMINAL_TEXT : p.text;
        this.accentColor = terminal ? TERMINAL_PROMPT : p.accent;
        this.colorKeyword = p.dark ? 0xFFFF7B72 : 0xFFCF222E;
        this.colorString = p.dark ? 0xFFA5D6FF : 0xFF0A3069;
        this.colorComment = p.dark ? 0xFF8B949E : 0xFF6E7781;
        this.colorNumber = p.dark ? 0xFF79C0FF : 0xFF0550AE;
        this.colorFunction = p.dark ? 0xFFD2A8FF : 0xFF8250DF;
        this.colorType = p.dark ? 0xFFFFA657 : 0xFF953800;

        this.wrap = terminal;
        this.expanded = false;

        setOrientation(VERTICAL);
        setBackground(Ui.bg(terminal ? TERMINAL_BG : p.codeBg, 12, c));
        setClipToOutline(true);

        buildHeader();
        buildBody();
        buildFooter();

        fullSpans = buildContent(displayCode);
        render();
    }

    // ---------------------------------------------------------------- 公开 API

    public void setOnSaveListener(SaveListener listener) {
        this.saveListener = listener;
    }

    /** bash / sh / shell / zsh / console / terminal / powershell / cmd / ps1（忽略大小写）。 */
    public static boolean isTerminalLang(String lang) {
        return TERMINAL_LANGS.contains(normLang(lang));
    }

    /** 是否是适合“保存为文件”的语言：所有能识别的语言（含终端命令 / diff / 纯文本）。 */
    public static boolean isTextLang(String lang) {
        String l = normLang(lang);
        if (l.isEmpty()) return false;
        return !"代码".equals(displayName(l));
    }

    // ---------------------------------------------------------------- 头部

    private void buildHeader() {
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        // 头部固定 34dp；动作按钮撑满 32dp 点击区（上下各 1dp），同时满足“≈34dp 高”与“≥32dp 点击区”。
        header.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 1), Ui.dp(ctx, 6), Ui.dp(ctx, 1));
        header.setBackground(Ui.bg(terminal ? TERMINAL_HEADER_BG : p.codeHeader,
                new float[]{12, 12, 12, 12, 0, 0, 0, 0}, ctx));

        TextView label = Ui.text(ctx, displayName(lang), 12,
                terminal ? TERMINAL_HEADER_TEXT : p.text2, false);
        label.setTypeface(Typeface.MONOSPACE);
        label.setSingleLine(true);
        if (terminal) {
            label.setBackground(Ui.bg(Ui.alpha(0xFFFFFFFF, 0.08f), 5, ctx));
            label.setPadding(Ui.dp(ctx, 7), Ui.dp(ctx, 1), Ui.dp(ctx, 7), Ui.dp(ctx, 1));
        } else {
            label.setPadding(0, 0, 0, 0);
        }
        header.addView(label, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        View spacer = new View(ctx);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        wrapBtn = actionButton(wrap ? "不换行" : "换行", headerTextColor, new Runnable() {
            @Override
            public void run() {
                toggleWrap();
            }
        });
        header.addView(wrapBtn, actionParams());

        if (totalLines > MAX_COLLAPSED_LINES) {
            expandBtn = actionButton(expanded ? "收起" : "展开", headerTextColor, new Runnable() {
                @Override
                public void run() {
                    toggleExpanded();
                }
            });
            header.addView(expandBtn, actionParams());
        }

        if (isTextLang(lang)) {
            saveBtn = actionButton("保存", headerTextColor, new Runnable() {
                @Override
                public void run() {
                    if (saveListener != null) saveListener.onSave(lang, rawCode);
                }
            });
            header.addView(saveBtn, actionParams());
        }

        copyBtn = actionButton("复制", headerTextColor, new Runnable() {
            @Override
            public void run() {
                copyToClipboard();
            }
        });
        header.addView(copyBtn, actionParams());

        addView(header, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(ctx, 34)));
    }

    private LinearLayout.LayoutParams actionParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT);
        lp.leftMargin = Ui.dp(ctx, 12);
        return lp;
    }

    private TextView actionButton(String text, int color, Runnable action) {
        TextView v = Ui.text(ctx, text, 12, color, false);
        v.setGravity(Gravity.CENTER);
        v.setSingleLine(true);
        v.setMinWidth(Ui.dp(ctx, 32));
        v.setMinHeight(Ui.dp(ctx, 32));
        v.setPadding(Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6), 0);
        int rippleColor = terminal ? Ui.alpha(0xFFFFFFFF, 0.08f) : Ui.alpha(p.text, 0.07f);
        v.setBackground(Ui.rippleBg(ctx, 0x00000000, 8, rippleColor));
        v.setClickable(true);
        v.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                action.run();
            }
        });
        return v;
    }

    // ---------------------------------------------------------------- 主体

    private void buildBody() {
        codeView = new TextView(ctx);
        codeView.setTypeface(Typeface.MONOSPACE);
        codeView.setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.textSize(ctx, 13));
        codeView.setTextColor(baseTextColor);
        codeView.setLineSpacing(Ui.dp(ctx, 3), 1.15f);
        codeView.setTextIsSelectable(true);
        codeView.setHighlightColor(0x00000000);
        codeView.setIncludeFontPadding(false);
        codeView.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 12));

        bodyRow = new LinearLayout(ctx);
        bodyRow.setOrientation(HORIZONTAL);
        bodyRow.setGravity(Gravity.TOP);

        if (lineNumbersEligible()) {
            Paint measure = new Paint();
            measure.setTypeface(Typeface.MONOSPACE);
            measure.setTextSize(Ui.sp(ctx, 11 * fontScale));
            int numWidth = (int) Math.ceil(measure.measureText(Integer.toString(totalLines)));
            int gutterWidth = Ui.dp(ctx, 8) + numWidth + Ui.dp(ctx, 10);
            gutter = new Gutter(ctx, codeView, p.text3, fontScale);
            bodyRow.addView(gutter, new LinearLayout.LayoutParams(gutterWidth, LayoutParams.WRAP_CONTENT));
        }

        codeArea = new FrameLayout(ctx);
        bodyRow.addView(codeArea, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f));
        addView(bodyRow, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        rebuildCodeArea();

        codeView.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override
            public void onLayoutChange(View v, int left, int top, int right, int bottom,
                                       int oldLeft, int oldTop, int oldRight, int oldBottom) {
                if (gutter == null) return;
                int height = bottom - top;
                if (height != gutter.getMeasuredHeight()) gutter.requestLayout();
                gutter.invalidate();
            }
        });
    }

    private boolean lineNumbersEligible() {
        return !terminal && !diff && totalLines >= 12;
    }

    private void rebuildCodeArea() {
        if (codeView.getParent() instanceof ViewGroup) {
            ((ViewGroup) codeView.getParent()).removeView(codeView);
        }
        codeArea.removeAllViews();
        codeView.setPadding(Ui.dp(ctx, 12), Ui.dp(ctx, 10), Ui.dp(ctx, 12), Ui.dp(ctx, 12));
        if (wrap) {
            codeView.setHorizontallyScrolling(false);
            codeArea.addView(codeView, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            hScroll = null;
        } else {
            codeView.setHorizontallyScrolling(true);
            HorizontalScrollView scroll = new HorizontalScrollView(ctx);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.setFillViewport(true);
            scroll.addView(codeView, new FrameLayout.LayoutParams(
                    LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            codeArea.addView(scroll, new FrameLayout.LayoutParams(
                    LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            hScroll = scroll;
        }
        if (gutter != null) gutter.setVisibility(wrap ? GONE : VISIBLE);
    }

    private void buildFooter() {
        if (totalLines <= MAX_COLLAPSED_LINES) return;
        LinearLayout foot = new LinearLayout(ctx);
        foot.setOrientation(HORIZONTAL);
        foot.setGravity(Gravity.CENTER_VERTICAL);
        foot.setPadding(Ui.dp(ctx, 12), 0, Ui.dp(ctx, 12), Ui.dp(ctx, 8));
        footerBtn = actionButton(footerLabel(), accentColor, new Runnable() {
            @Override
            public void run() {
                toggleExpanded();
            }
        });
        foot.addView(footerBtn, new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        addView(foot, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private String footerLabel() {
        return expanded ? "收起" : "展开全部（共 " + totalLines + " 行）";
    }

    // ---------------------------------------------------------------- 渲染 / 交互

    private void render() {
        int shown = expanded ? totalLines : Math.min(totalLines, MAX_COLLAPSED_LINES);
        CharSequence content;
        if (shown >= totalLines) {
            content = fullSpans;
        } else {
            content = fullSpans.subSequence(0, offsetOfLineEnd(displayCode, shown));
        }
        codeView.setText(content);
        if (gutter != null) {
            gutter.setLineCount(shown);
            gutter.requestLayout();
            gutter.invalidate();
        }
        updateLabels();
        codeView.post(new Runnable() {
            @Override
            public void run() {
                if (gutter != null) {
                    gutter.requestLayout();
                    gutter.invalidate();
                }
            }
        });
    }

    private void updateLabels() {
        if (wrapBtn != null) wrapBtn.setText(wrap ? "不换行" : "换行");
        if (expandBtn != null) expandBtn.setText(expanded ? "收起" : "展开");
        if (footerBtn != null) footerBtn.setText(footerLabel());
    }

    private void toggleWrap() {
        wrap = !wrap;
        rebuildCodeArea();
        updateLabels();
        codeView.post(new Runnable() {
            @Override
            public void run() {
                if (gutter != null) {
                    gutter.requestLayout();
                    gutter.invalidate();
                }
            }
        });
    }

    private void toggleExpanded() {
        expanded = !expanded;
        render();
        if (!expanded && hScroll != null) hScroll.scrollTo(0, 0);
    }

    private void copyToClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("code", rawCode));
        } catch (Exception ignored) {
            // 剪贴板不可用时静默失败，不影响展示
        }
        if (copyBtn == null) return;
        copyBtn.setText("已复制");
        copyBtn.setTextColor(accentColor);
        if (copyReset != null) copyBtn.removeCallbacks(copyReset);
        copyReset = new Runnable() {
            @Override
            public void run() {
                if (copyBtn == null) return;
                copyBtn.setText("复制");
                copyBtn.setTextColor(headerTextColor);
            }
        };
        copyBtn.postDelayed(copyReset, 1200);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        if (copyBtn != null && copyReset != null) copyBtn.removeCallbacks(copyReset);
    }

    // ---------------------------------------------------------------- 行号

    private static final class Gutter extends View {
        private final TextView code;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private int lineCount;

        Gutter(Context c, TextView code, int color, float fontScale) {
            super(c);
            this.code = code;
            paint.setTypeface(Typeface.MONOSPACE);
            paint.setTextSize(Ui.sp(c, 11 * fontScale));
            paint.setColor(color);
            paint.setTextAlign(Paint.Align.RIGHT);
        }

        void setLineCount(int value) {
            if (lineCount != value) {
                lineCount = value;
                invalidate();
            }
        }

        @Override
        protected void onMeasure(int widthSpec, int heightSpec) {
            int width = MeasureSpec.getSize(widthSpec);
            int height = code.getMeasuredHeight();
            if (height < 0) height = 0;
            setMeasuredDimension(width, height);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Layout layout = code.getLayout();
            if (layout == null || lineCount <= 0) return;
            float right = getWidth() - Ui.dp(getContext(), 8);
            int top = code.getPaddingTop();
            int count = Math.min(lineCount, layout.getLineCount());
            for (int i = 0; i < count; i++) {
                canvas.drawText(Integer.toString(i + 1), right,
                        top + layout.getLineBaseline(i), paint);
            }
        }
    }

    // ---------------------------------------------------------------- 高亮入口

    private SpannableStringBuilder buildContent(String text) {
        SpannableStringBuilder sb = new SpannableStringBuilder(text);
        if (text.length() == 0) return sb;
        if (diff) {
            applyDiff(sb);
            return sb;
        }
        if (terminal) {
            applyTerminal(sb);
            return sb;
        }
        String b = base(lang);
        if (!SYNTAX_LANGS.contains(b)) return sb;
        applyCode(sb, b);
        return sb;
    }

    private static void foreground(SpannableStringBuilder sb, int color, int start, int end) {
        if (end > start) {
            sb.setSpan(new ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    // ---------------------------------------------------------------- diff

    private void applyDiff(SpannableStringBuilder sb) {
        int n = sb.length();
        int addText = p.dark ? 0xFF3FB950 : 0xFF1A7F37;
        int delText = p.dark ? 0xFFFF7B72 : 0xFFCF222E;
        int hunkText = p.dark ? 0xFF56D4DD : 0xFF0B7285;
        int addBg = Ui.alpha(0xFF2EA043, 0.14f);
        int delBg = Ui.alpha(0xFFE5484D, 0.14f);
        int start = 0;
        while (start < n) {
            int end = start;
            while (end < n && sb.charAt(end) != '\n') end++;
            if (end > start) {
                char first = sb.charAt(start);
                if (first == '+') {
                    sb.setSpan(new LineBg(addBg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    foreground(sb, addText, start, end);
                } else if (first == '-') {
                    sb.setSpan(new LineBg(delBg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    foreground(sb, delText, start, end);
                } else if (first == '@' && end - start > 1 && sb.charAt(start + 1) == '@') {
                    foreground(sb, hunkText, start, end);
                    sb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            start = end + 1;
        }
    }

    /** 整行全宽底色（比 BackgroundColorSpan 更接近官方卡片的行底色）。 */
    private static final class LineBg implements LineBackgroundSpan {
        private final int color;

        LineBg(int color) {
            this.color = color;
        }

        @Override
        public void drawBackground(Canvas canvas, Paint paint, int left, int right, int top,
                                   int baseline, int bottom, CharSequence text, int start,
                                   int end, int lnum) {
            int old = paint.getColor();
            paint.setColor(color);
            canvas.drawRect(left - 100000f, top, right + 100000f, bottom, paint);
            paint.setColor(old);
        }
    }

    // ---------------------------------------------------------------- 终端

    private void applyTerminal(SpannableStringBuilder sb) {
        int n = sb.length();
        int start = 0;
        while (start < n) {
            int end = start;
            while (end < n && sb.charAt(end) != '\n') end++;
            terminalLine(sb, start, end);
            start = end + 1;
        }
    }

    private void terminalLine(SpannableStringBuilder sb, int start, int end) {
        int i = start;
        while (i < end && (sb.charAt(i) == ' ' || sb.charAt(i) == '\t')) i++;
        if (i >= end) return;
        char c = sb.charAt(i);
        boolean prompt = false;
        if (c == '$' || c == '>') {
            prompt = true;
        } else if (c == '#' && (i + 1 >= end || sb.charAt(i + 1) == ' ' || sb.charAt(i + 1) == '\t')) {
            prompt = true;
        }
        if (!prompt) {
            if (c == '#') foreground(sb, TERMINAL_MUTED, i, end);
            return;
        }
        foreground(sb, TERMINAL_PROMPT, i, i + 1);
        i++;
        while (i < end && (sb.charAt(i) == ' ' || sb.charAt(i) == '\t')) i++;
        // 命令名保持默认颜色
        while (i < end && !Character.isWhitespace(sb.charAt(i))) i++;
        while (i < end) {
            char ch = sb.charAt(i);
            if (ch == ' ' || ch == '\t') {
                i++;
                continue;
            }
            if (ch == '#') {
                foreground(sb, TERMINAL_MUTED, i, end);
                return;
            }
            if (ch == '"' || ch == '\'' || ch == '`') {
                int e = scanString(sb, i);
                if (e > end) e = end;
                foreground(sb, TERMINAL_STRING, i, e);
                i = e;
                continue;
            }
            int ts = i;
            while (i < end && !Character.isWhitespace(sb.charAt(i))
                    && sb.charAt(i) != '"' && sb.charAt(i) != '\'' && sb.charAt(i) != '`') {
                i++;
            }
            foreground(sb, TERMINAL_ARG, ts, i);
        }
    }

    // ---------------------------------------------------------------- 语法高亮

    private void applyCode(SpannableStringBuilder sb, String b) {
        Spec spec = specFor(b);
        int n = sb.length();
        int i = 0;
        boolean lineStart = true;
        while (i < n) {
            char c = sb.charAt(i);
            if (c == '\n') {
                lineStart = true;
                i++;
                continue;
            }
            if (c == ' ' || c == '\t' || c == '\r') {
                i++;
                continue;
            }
            if (spec.blockComment && c == '/' && i + 1 < n && sb.charAt(i + 1) == '*') {
                int e = indexOf(sb, "*/", i + 2);
                e = e < 0 ? n : e + 2;
                foreground(sb, colorComment, i, e);
                i = e;
                lineStart = false;
                continue;
            }
            if (spec.xmlComment && c == '<' && startsWith(sb, "<!--", i)) {
                int e = indexOf(sb, "-->", i + 4);
                e = e < 0 ? n : e + 3;
                foreground(sb, colorComment, i, e);
                i = e;
                lineStart = false;
                continue;
            }
            if (spec.slashComment && c == '/' && i + 1 < n && sb.charAt(i + 1) == '/') {
                int e = lineEndOf(sb, i);
                foreground(sb, colorComment, i, e);
                i = e;
                continue;
            }
            if (spec.hashComment && c == '#') {
                int e = lineEndOf(sb, i);
                foreground(sb, colorComment, i, e);
                i = e;
                continue;
            }
            if (spec.dashComment && c == '-' && i + 1 < n && sb.charAt(i + 1) == '-') {
                int e = lineEndOf(sb, i);
                foreground(sb, colorComment, i, e);
                i = e;
                continue;
            }
            if (spec.semicolonComment && c == ';') {
                int e = lineEndOf(sb, i);
                foreground(sb, colorComment, i, e);
                i = e;
                continue;
            }
            if (spec.strings && (c == '"' || c == '\'' || c == '`')) {
                int e = scanString(sb, i);
                int k = e;
                while (k < n && (sb.charAt(k) == ' ' || sb.charAt(k) == '\t')) k++;
                boolean key = (spec.json || spec.yamlKeys) && k < n && sb.charAt(k) == ':'
                        && (spec.json || lineStart);
                foreground(sb, key ? colorFunction : colorString, i, e);
                i = e;
                lineStart = false;
                continue;
            }
            if (spec.xmlTags && c == '<') {
                i = scanXmlTag(sb, i);
                lineStart = false;
                continue;
            }
            if (c == '@' && i + 1 < n && isIdentStart(sb.charAt(i + 1))) {
                int e = i + 1;
                while (e < n && isIdentPart(sb.charAt(e))) e++;
                foreground(sb, colorFunction, i, e);
                i = e;
                lineStart = false;
                continue;
            }
            if (c >= '0' && c <= '9' && (i == 0 || !isIdentPart(sb.charAt(i - 1)))) {
                int e = scanNumber(sb, i);
                foreground(sb, colorNumber, i, e);
                i = e;
                lineStart = false;
                continue;
            }
            if (isIdentStart(c)) {
                int s = i;
                while (i < n && isIdentPart(sb.charAt(i))) i++;
                String word = sb.subSequence(s, i).toString();
                int k = i;
                while (k < n && (sb.charAt(k) == ' ' || sb.charAt(k) == '\t')) k++;
                boolean keyword = spec.keywords.contains(word)
                        || (spec.ignoreCase && spec.keywords.contains(word.toLowerCase(Locale.ROOT)));
                if (keyword) {
                    foreground(sb, colorKeyword, s, i);
                } else if (spec.json && k < n && sb.charAt(k) == ':') {
                    foreground(sb, colorFunction, s, i);
                } else if (spec.yamlKeys && lineStart && k < n && sb.charAt(k) == ':') {
                    foreground(sb, colorType, s, i);
                } else if (k < n && sb.charAt(k) == '(') {
                    foreground(sb, colorFunction, s, i);
                } else if (word.length() > 1 && Character.isUpperCase(word.charAt(0)) && !isAllCaps(word)) {
                    foreground(sb, colorType, s, i);
                }
                lineStart = false;
                continue;
            }
            i++;
            lineStart = false;
        }
    }

    private int scanXmlTag(SpannableStringBuilder sb, int start) {
        int n = sb.length();
        int i = start + 1;
        if (i < n && (sb.charAt(i) == '/' || sb.charAt(i) == '?' || sb.charAt(i) == '!')) i++;
        int nameStart = i;
        while (i < n && isTagChar(sb.charAt(i))) i++;
        if (i > nameStart) foreground(sb, colorKeyword, nameStart, i);
        while (i < n) {
            char c = sb.charAt(i);
            if (c == '>') {
                i++;
                break;
            }
            if (c == '<') break;
            if (c == '"' || c == '\'') {
                int e = scanString(sb, i);
                foreground(sb, colorString, i, e);
                i = e;
                continue;
            }
            if (isIdentStart(c)) {
                int as = i;
                while (i < n && (isIdentPart(sb.charAt(i)) || sb.charAt(i) == '-' || sb.charAt(i) == ':')) i++;
                int k = i;
                while (k < n && (sb.charAt(k) == ' ' || sb.charAt(k) == '\t')) k++;
                if (k < n && sb.charAt(k) == '=') foreground(sb, colorType, as, i);
                continue;
            }
            i++;
        }
        return i;
    }

    // ---------------------------------------------------------------- tokenizer 工具

    private static int scanString(CharSequence t, int start) {
        int n = t.length();
        char q = t.charAt(start);
        int i = start + 1;
        boolean triple = (q == '"' || q == '\'')
                && i + 1 < n && t.charAt(i) == q && t.charAt(i + 1) == q;
        if (triple) {
            i += 2;
            while (i < n) {
                char ch = t.charAt(i);
                if (ch == '\\') {
                    i += 2;
                    continue;
                }
                if (ch == q && i + 2 < n && t.charAt(i + 1) == q && t.charAt(i + 2) == q) {
                    return i + 3;
                }
                i++;
            }
            return n;
        }
        while (i < n) {
            char ch = t.charAt(i);
            if (ch == '\\') {
                i += 2;
                continue;
            }
            if (ch == q) return i + 1;
            if (ch == '\n' && q != '`') return i;
            i++;
        }
        return n;
    }

    private static int scanNumber(CharSequence t, int start) {
        int n = t.length();
        int i = start;
        if (i + 1 < n && t.charAt(i) == '0' && (t.charAt(i + 1) == 'x' || t.charAt(i + 1) == 'X')) {
            i += 2;
            while (i < n && (isHex(t.charAt(i)) || t.charAt(i) == '_')) i++;
            return i;
        }
        if (i + 1 < n && t.charAt(i) == '0' && (t.charAt(i + 1) == 'b' || t.charAt(i + 1) == 'B')) {
            i += 2;
            while (i < n && (t.charAt(i) == '0' || t.charAt(i) == '1' || t.charAt(i) == '_')) i++;
            return i;
        }
        while (i < n && (isDigit(t.charAt(i)) || t.charAt(i) == '_')) i++;
        if (i < n && t.charAt(i) == '.' && i + 1 < n && isDigit(t.charAt(i + 1))) {
            i++;
            while (i < n && (isDigit(t.charAt(i)) || t.charAt(i) == '_')) i++;
        }
        if (i < n && (t.charAt(i) == 'e' || t.charAt(i) == 'E')) {
            int j = i + 1;
            if (j < n && (t.charAt(j) == '+' || t.charAt(j) == '-')) j++;
            if (j < n && isDigit(t.charAt(j))) {
                i = j;
                while (i < n && isDigit(t.charAt(i))) i++;
            }
        }
        while (i < n && isNumberSuffix(t.charAt(i))) i++;
        return i;
    }

    private static int lineEndOf(CharSequence s, int from) {
        int n = s.length();
        int i = from;
        while (i < n && s.charAt(i) != '\n') i++;
        return i;
    }

    private static int indexOf(CharSequence s, String needle, int from) {
        int n = s.length();
        int m = needle.length();
        for (int i = Math.max(0, from); i + m <= n; i++) {
            boolean ok = true;
            for (int j = 0; j < m; j++) {
                if (s.charAt(i + j) != needle.charAt(j)) {
                    ok = false;
                    break;
                }
            }
            if (ok) return i;
        }
        return -1;
    }

    private static boolean startsWith(CharSequence s, String prefix, int at) {
        if (at < 0 || at + prefix.length() > s.length()) return false;
        for (int i = 0; i < prefix.length(); i++) {
            if (s.charAt(at + i) != prefix.charAt(i)) return false;
        }
        return true;
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHex(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isNumberSuffix(char c) {
        return c == 'f' || c == 'F' || c == 'd' || c == 'D'
                || c == 'l' || c == 'L' || c == 'u' || c == 'U';
    }

    private static boolean isIdentStart(char c) {
        return Character.isLetter(c) || c == '_' || c == '$';
    }

    private static boolean isIdentPart(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '$';
    }

    private static boolean isTagChar(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-' || c == ':' || c == '.';
    }

    private static boolean isAllCaps(String w) {
        boolean hasLetter = false;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (Character.isLetter(c)) {
                hasLetter = true;
                if (Character.isLowerCase(c)) return false;
            }
        }
        return hasLetter;
    }

    // ---------------------------------------------------------------- 语言识别

    private static String normLang(String lang) {
        if (lang == null) return "";
        String l = lang.trim().toLowerCase(Locale.ROOT);
        if (l.startsWith("language-")) l = l.substring(9).trim();
        if (l.startsWith(".")) l = l.substring(1);
        return l;
    }

    /** 把别名收敛成基础语言名，用于选高亮规则。 */
    private static String base(String l) {
        switch (l) {
            case "py":
            case "python3":
            case "python":
                return "python";
            case "js":
            case "jsx":
            case "javascript":
                return "javascript";
            case "ts":
            case "tsx":
            case "typescript":
                return "typescript";
            case "kt":
            case "kts":
            case "kotlin":
                return "kotlin";
            case "scala":
                return "scala";
            case "c":
                return "c";
            case "cpp":
            case "c++":
            case "cc":
            case "cxx":
            case "h":
            case "hpp":
                return "cpp";
            case "cs":
            case "c#":
            case "csharp":
                return "csharp";
            case "m":
            case "mm":
            case "objc":
            case "objective-c":
                return "objectivec";
            case "rs":
            case "rust":
                return "rust";
            case "rb":
            case "ruby":
                return "ruby";
            case "php":
                return "php";
            case "go":
                return "go";
            case "swift":
                return "swift";
            case "dart":
                return "dart";
            case "lua":
                return "lua";
            case "sql":
                return "sql";
            case "json":
            case "jsonc":
                return "json";
            case "yaml":
            case "yml":
                return "yaml";
            case "toml":
                return "toml";
            case "ini":
                return "ini";
            case "dockerfile":
            case "docker":
                return "dockerfile";
            case "makefile":
            case "make":
                return "makefile";
            case "nginx":
                return "nginx";
            case "css":
            case "scss":
            case "sass":
            case "less":
                return "css";
            case "xml":
            case "svg":
                return "xml";
            case "html":
            case "htm":
            case "xhtml":
                return "html";
            default:
                return l;
        }
    }

    /** 语言标签（中文显示名）。 */
    private static String displayName(String lang) {
        String l = normLang(lang);
        switch (l) {
            case "java":
                return "Java";
            case "py":
            case "python":
                return "Python";
            case "js":
            case "jsx":
            case "javascript":
                return "JavaScript";
            case "ts":
            case "tsx":
            case "typescript":
                return "TypeScript";
            case "kt":
            case "kotlin":
                return "Kotlin";
            case "c":
            case "cpp":
            case "c++":
            case "cc":
            case "h":
            case "hpp":
                return "C/C++";
            case "cs":
            case "c#":
            case "csharp":
                return "C#";
            case "go":
                return "Go";
            case "rs":
            case "rust":
                return "Rust";
            case "rb":
            case "ruby":
                return "Ruby";
            case "php":
                return "PHP";
            case "swift":
                return "Swift";
            case "dart":
                return "Dart";
            case "scala":
                return "Scala";
            case "lua":
                return "Lua";
            case "sql":
                return "SQL";
            case "json":
            case "jsonc":
                return "JSON";
            case "xml":
            case "html":
                return "XML/HTML";
            case "css":
                return "CSS";
            case "scss":
                return "SCSS";
            case "yaml":
            case "yml":
                return "YAML";
            case "toml":
                return "TOML";
            case "ini":
                return "INI";
            case "diff":
            case "patch":
                return "Diff";
            case "dockerfile":
                return "Dockerfile";
            case "makefile":
                return "Makefile";
            case "nginx":
                return "Nginx";
            case "csv":
                return "CSV";
            case "md":
            case "markdown":
                return "Markdown";
            case "txt":
            case "plain":
            case "plaintext":
            case "text":
                return "纯文本";
            case "bash":
            case "sh":
            case "shell":
            case "zsh":
            case "console":
            case "terminal":
            case "powershell":
            case "cmd":
            case "ps1":
                return "终端";
            case "math":
            case "latex":
            case "tex":
                return "LaTeX";
            default:
                return "代码";
        }
    }

    private static final class Spec {
        Set<String> keywords = EMPTY;
        boolean slashComment;
        boolean hashComment;
        boolean dashComment;
        boolean blockComment;
        boolean xmlComment;
        boolean semicolonComment;
        boolean xmlTags;
        boolean json;
        boolean yamlKeys;
        boolean ignoreCase;
        boolean strings = true;
    }

    private static Spec specFor(String b) {
        Spec s = new Spec();
        switch (b) {
            case "java":
                s.keywords = JAVA;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "kotlin":
                s.keywords = KOTLIN;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "scala":
                s.keywords = SCALA;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "c":
                s.keywords = C;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "cpp":
                s.keywords = CPP;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "csharp":
                s.keywords = CSHARP;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "objectivec":
                s.keywords = OBJC;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "javascript":
                s.keywords = JS;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "typescript":
                s.keywords = TS;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "go":
                s.keywords = GO;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "rust":
                s.keywords = RUST;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "swift":
                s.keywords = SWIFT;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "dart":
                s.keywords = DART;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "php":
                s.keywords = PHP;
                s.slashComment = true;
                s.blockComment = true;
                s.hashComment = true;
                break;
            case "ruby":
                s.keywords = RUBY;
                s.hashComment = true;
                break;
            case "python":
                s.keywords = PYTHON;
                s.hashComment = true;
                break;
            case "lua":
                s.keywords = LUA;
                s.dashComment = true;
                break;
            case "sql":
                s.keywords = SQL;
                s.dashComment = true;
                s.blockComment = true;
                s.ignoreCase = true;
                break;
            case "json":
                s.keywords = JSON;
                s.json = true;
                break;
            case "yaml":
                s.keywords = YAML;
                s.hashComment = true;
                s.yamlKeys = true;
                break;
            case "toml":
                s.keywords = TOML;
                s.hashComment = true;
                break;
            case "ini":
                s.keywords = INI;
                s.hashComment = true;
                s.semicolonComment = true;
                break;
            case "dockerfile":
                s.keywords = DOCKER;
                s.hashComment = true;
                break;
            case "makefile":
                s.keywords = MAKE;
                s.hashComment = true;
                break;
            case "nginx":
                s.keywords = NGINX;
                s.hashComment = true;
                break;
            case "css":
                s.keywords = CSS;
                s.slashComment = true;
                s.blockComment = true;
                break;
            case "xml":
            case "html":
                s.xmlComment = true;
                s.xmlTags = true;
                break;
            default:
                break;
        }
        return s;
    }

    // ---------------------------------------------------------------- 杂项

    private static int countLines(String s) {
        if (s == null || s.isEmpty()) return 1;
        int lines = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') lines++;
        }
        return lines;
    }

    /** 保留前 lines 行时，截断位置（第 lines 行换行符处，避免末尾多出一个空行）。 */
    private static int offsetOfLineEnd(String s, int lines) {
        int seen = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') {
                seen++;
                if (seen == lines) return i;
            }
        }
        return s.length();
    }

    private static Set<String> set(String... values) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(values)));
    }
}