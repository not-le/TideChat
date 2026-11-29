package com.tidechat.app;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * 单文件 HTML 卡片：标题栏（复制 / 存文件 / 分享）+ 自适应高度的 WebView。
 *
 * <p>{@link #render(String)} 装载模型给出的 HTML 围栏内容，{@link #isValid()} 判定内容是否值得渲染。
 * WebView 只做展示：不暴露地址栏、不读本地文件、页面内跳转一律交给外部浏览器；
 * 卡片高度跟随正文高度（140dp~900dp），超出后由 WebView 自己内部滚动。</p>
 *
 * <p>注意：WebView 必须用 Activity 之类的界面 Context 创建，不要传 Application Context。</p>
 */
public class HtmlPreviewView extends LinearLayout {

    /** 内容区最小高度。 */
    private static final int MIN_HEIGHT_DP = 140;
    /** 内容区最大高度，超过后 WebView 内部滚动。 */
    private static final int MAX_HEIGHT_DP = 900;
    /** 取不到正文高度时的兜底高度。 */
    private static final int DEFAULT_HEIGHT_DP = 360;
    /** 高度变化超过这个差值才真正更新，避免页面重排时抖动。 */
    private static final int HEIGHT_TOLERANCE_DP = 24;

    /** 取正文高度：整页 scrollHeight 的最大值（按需求固定这段脚本）。 */
    private static final String HEIGHT_JS =
            "(function(){return Math.max(document.body.scrollHeight, document.documentElement.scrollHeight);})()";
    /** 取布局视口宽度：用来把 CSS px 换算成 WebView 的物理像素（宽视口页面会被整体缩小）。 */
    private static final String WIDTH_JS =
            "(function(){return window.innerWidth||document.documentElement.clientWidth||0;})()";

    private final Context context;
    private final Palette p;
    private final FrameLayout contentFrame;
    private final Handler main = new Handler(Looper.getMainLooper());

    private WebView webView;
    private String html = "";
    private String pageTitle = "网页";
    private int currentHeightPx;
    private boolean measuredOnce;
    private boolean released;
    private int measureRetry;

    public HtmlPreviewView(Context c, Palette palette) {
        super(c);
        context = c;
        p = palette != null ? palette : Palette.of(c);
        setOrientation(VERTICAL);
        // 和 DiagramView 卡片一致：下沉底色 + 细描边 + 14dp 圆角。
        setBackground(Ui.bgStroke(p.surfaceSunken, p.divider, 0.8f, 14, c));

        addView(buildHeader(), new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        contentFrame = new FrameLayout(c);
        // 只裁内容区底部两个圆角，避免网页自己的背景盖住卡片圆角；底色与卡片一致，透明页面自然融合。
        contentFrame.setBackground(Ui.bg(p.surfaceSunken, new float[]{0, 0, 0, 0, 12, 12, 12, 12}, c));
        contentFrame.setClipToOutline(true);

        currentHeightPx = Ui.dp(c, DEFAULT_HEIGHT_DP);

        // 右下角「全屏」小按钮，叠在网页右下角，避开常见的内容顶部标题。
        IconButton full = new IconButton(c, IconView.Glyph.ARROW_UP_RIGHT, 30, p.text2);
        full.setIconSize(15f);
        full.setContentDescription("全屏预览");
        full.setBackground(Ui.rippleBg(c, Ui.blend(p.surfaceSunken, p.text, 0.06f), 999,
                Ui.alpha(p.text, 0.12f)));
        full.setOnClickListener(v -> openFullscreen());
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(Ui.dp(c, 30), Ui.dp(c, 30));
        flp.gravity = Gravity.END | Gravity.BOTTOM;
        flp.setMargins(0, 0, Ui.dp(c, 8), Ui.dp(c, 8));
        contentFrame.addView(full, flp);

        addView(contentFrame, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    // ------------------------------------------------------------ public API

    /**
     * 装载 / 更新 HTML。重复调用会重新加载并重新量高度；
     * 内容为空或不合格时不做任何事，调用方应先 {@link #isValid()} 判断。
     */
    public void render(String html) {
        this.html = html == null ? "" : html;
        this.pageTitle = pageTitleOf(this.html);
        if (released || !isValid()) return;
        ensureWebView();
        if (webView == null) return;
        measuredOnce = false;
        measureRetry = 0;
        if (currentHeightPx != Ui.dp(context, DEFAULT_HEIGHT_DP)) {
            setWebViewHeight(Ui.dp(context, DEFAULT_HEIGHT_DP));
        }
        webView.loadDataWithBaseURL(null, prepareHtml(this.html, p), "text/html", "utf-8", null);
    }

    /** 懒创建 WebView：内容不合格时不初始化 Chromium，避免无效围栏造成浪费。 */
    private void ensureWebView() {
        if (released || webView != null) return;
        WebView w = new WebView(context);
        configureWebView(w);
        w.setWebViewClient(new CardClient());
        webView = w;
        // 放在 index 0，保证右下角的「全屏」按钮始终盖在网页之上。
        contentFrame.addView(w, 0,
                new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, currentHeightPx));
    }

    /** 至少含 {@code <html>}/{@code <body>}，或者去掉首尾空白后长度大于 20，才算可渲染的内容。 */
    public boolean isValid() {
        String source = html == null ? "" : html.trim();
        if (source.length() > 20) return true;
        String lower = source.toLowerCase(Locale.ROOT);
        return lower.contains("<html") || lower.contains("<body") || lower.contains("<!doctype");
    }

    /** 复制网页源码到剪贴板，供外部（消息操作菜单等）复用。 */
    public static void copyToClipboard(Context c, String html) {
        if (c == null) return;
        ClipboardManager cm = (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            Ui.toast(c, "无法访问剪贴板");
            return;
        }
        try {
            cm.setPrimaryClip(ClipData.newPlainText("网页", html == null ? "" : html));
            Ui.toast(c, "已复制网页源码");
        } catch (Exception e) {
            Ui.toast(c, "复制失败");
        }
    }

    /**
     * 深色主题下给「没有自带 background/bgcolor」的 HTML 补一层透明背景和正文颜色，
     * 让它贴合卡片底色。只注入一段 style，不改动模型给出的 HTML 结构；自带样式的页面原样渲染。
     */
    public static String prepareHtml(String html, Palette palette) {
        String source = html == null ? "" : html;
        if (palette == null || !palette.dark || source.isEmpty()) return source;
        String lower = source.toLowerCase(Locale.ROOT);
        if (lower.contains("background") || lower.contains("bgcolor")) return source;
        String css = "html,body{background:transparent;color:" + hex(palette.text) + ";}";
        return injectStyle(source, css);
    }

    /** 卡片和全屏页共用的 WebView 安全 / 视口配置。 */
    static void configureWebView(WebView w) {
        if (w == null) return;
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        // 这两项只在 file:// 场景生效，这里一并关掉，杜绝本地文件越权读取。
        s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        w.setVerticalScrollBarEnabled(false);
        w.setHorizontalScrollBarEnabled(false);
        // 内容超出 900dp 后由 WebView 自己滚，不把滚动手势交给外层 ScrollView。
        w.setNestedScrollingEnabled(false);
        w.setOverScrollMode(View.OVER_SCROLL_NEVER);
        w.setBackgroundColor(Color.TRANSPARENT);
    }

    /**
     * 拦截页面跳转：about:blank / 锚点放行，其余链接用系统浏览器打开并吞掉这次导航。
     *
     * @return true 表示 WebView 不再处理该地址
     */
    static boolean openExternal(Context c, Uri uri) {
        if (c == null || uri == null) return true;
        String scheme = uri.getScheme();
        if (scheme == null || "about".equalsIgnoreCase(scheme)) return false;
        boolean viewable = "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme)
                || "mailto".equalsIgnoreCase(scheme) || "tel".equalsIgnoreCase(scheme);
        if (!viewable) return true; // data:/javascript:/file: 等一律拦截
        try {
            Intent view = new Intent(Intent.ACTION_VIEW, uri);
            if (!(c instanceof Activity)) view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(view);
        } catch (Exception e) {
            Ui.toast(c, "无法打开这个链接");
        }
        return true;
    }

    // --------------------------------------------------------------- 标题栏

    private View buildHeader() {
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(context, 12), Ui.dp(context, 8), Ui.dp(context, 6), Ui.dp(context, 4));

        // 字体大小跟随设置里的字号缩放，和 MarkdownView 里的卡片标题保持一致。
        TextView label = Ui.text(context, "网页", 12.5f, p.text2, true);
        label.setSingleLine(true);
        header.addView(label, new LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

        TextView copy = actionLabel("复制");
        copy.setOnClickListener(v -> copyToClipboard(context, html));
        header.addView(copy);

        TextView save = actionLabel("存文件");
        save.setOnClickListener(v -> saveHtml());
        header.addView(save);

        TextView share = actionLabel("分享");
        share.setOnClickListener(v -> shareHtml());
        header.addView(share);
        return header;
    }

    /** 和 DiagramView 卡片右上角一致的 12sp 文字动作按钮。 */
    private TextView actionLabel(String text) {
        TextView v = Ui.text(context, text, 12, p.text2, false);
        v.setPadding(Ui.dp(context, 8), Ui.dp(context, 4), Ui.dp(context, 8), Ui.dp(context, 4));
        v.setBackground(Ui.rippleBg(context, 0x00000000, 8, Ui.alpha(p.text, 0.08f)));
        v.setClickable(true);
        return v;
    }

    // ------------------------------------------------------------- 高度测量

    /** onPageFinished 后取正文高度；宽度还没布局好时短延迟重试几次。 */
    private void measureHeight() {
        final WebView w = webView;
        if (released || w == null) return;
        if (w.getWidth() <= 0) {
            if (measureRetry < 5) {
                measureRetry++;
                w.postDelayed(this::measureHeight, 120);
            }
            return;
        }
        measureRetry = 0;
        w.evaluateJavascript(HEIGHT_JS, heightRaw -> {
            if (released || webView == null) return;
            double cssHeight = parseNumber(heightRaw);
            if (cssHeight <= 0) {
                fallbackHeight();
                return;
            }
            final WebView view = webView;
            view.evaluateJavascript(WIDTH_JS, widthRaw -> {
                if (released || webView == null) return;
                double cssWidth = parseNumber(widthRaw);
                int widthPx = view.getWidth();
                int heightPx;
                if (cssWidth > 0 && widthPx > 0) {
                    // CSS px -> WebView 物理 px：宽视口页面（无 viewport meta）会被整体缩小，按宽度比换算。
                    heightPx = (int) Math.round(cssHeight * (widthPx / cssWidth));
                } else {
                    heightPx = Ui.dp(context, (float) cssHeight);
                }
                applyMeasuredHeight(heightPx);
            });
        });
    }

    private void applyMeasuredHeight(int heightPx) {
        if (released || webView == null) return;
        int minPx = Ui.dp(context, MIN_HEIGHT_DP);
        int maxPx = Ui.dp(context, MAX_HEIGHT_DP);
        int target = Math.max(minPx, Math.min(maxPx, heightPx));
        measuredOnce = true;
        // 只有变化超过 24dp 才重新布局，避免图片/字体晚到时反复抖动。
        if (Math.abs(target - currentHeightPx) > Ui.dp(context, HEIGHT_TOLERANCE_DP)) {
            setWebViewHeight(target);
        }
    }

    /** 取不到正文高度时用 360dp 兜底（构造和 render 已设过默认高度），只做一次。 */
    private void fallbackHeight() {
        if (released || webView == null || measuredOnce) return;
        measuredOnce = true;
        setWebViewHeight(Ui.dp(context, DEFAULT_HEIGHT_DP));
    }

    private void setWebViewHeight(int px) {
        if (released || webView == null) return;
        int minPx = Ui.dp(context, MIN_HEIGHT_DP);
        int maxPx = Ui.dp(context, MAX_HEIGHT_DP);
        int safe = Math.max(minPx, Math.min(maxPx, px));
        currentHeightPx = safe;
        ViewGroup.LayoutParams lp = webView.getLayoutParams();
        if (lp == null) {
            webView.setLayoutParams(new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, safe));
            return;
        }
        lp.height = safe;
        webView.setLayoutParams(lp);
    }

    private static double parseNumber(String raw) {
        if (raw == null) return 0;
        String s = raw.trim();
        if (s.isEmpty() || "null".equals(s) || "undefined".equals(s)) return 0;
        if (s.length() >= 2 && s.startsWith("\"") && s.endsWith("\"")) {
            s = s.substring(1, s.length() - 1).trim();
        }
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // --------------------------------------------------------- 保存与分享

    private void saveHtml() {
        final String data = html;
        if (data.isEmpty()) {
            Ui.toast(context, "没有可保存的网页");
            return;
        }
        new Thread(() -> {
            byte[] bytes = data.getBytes(StandardCharsets.UTF_8);
            String name = FileShare.timestampName("网页", "html");
            String where = FileShare.saveDownloads(context, name, "text/html", bytes);
            if (where == null) {
                try {
                    File f = FileShare.saveInternal(context, name, bytes, "html");
                    where = f.getAbsolutePath();
                } catch (IOException e) {
                    where = null;
                }
            }
            final String at = where;
            // 用独立 Handler 回到主线程：卡片被重新渲染（detach）也不吞掉保存结果提示。
            new Handler(Looper.getMainLooper())
                    .post(() -> Ui.toast(context, at == null ? "保存失败" : "已保存到 " + at));
        }, "html-save").start();
    }

    private void shareHtml() {
        final String data = html;
        if (data.isEmpty()) {
            Ui.toast(context, "没有可分享的网页");
            return;
        }
        new Thread(() -> {
            try {
                // FileShare.shareFile 只接受 File，先落到 App 私有目录（LocalFilesProvider 可读）。
                File f = FileShare.saveInternal(context, FileShare.timestampName("网页", "html"),
                        data.getBytes(StandardCharsets.UTF_8), "html");
                new Handler(Looper.getMainLooper())
                        .post(() -> FileShare.shareFile(context, f, "text/html", "分享网页"));
            } catch (IOException e) {
                new Handler(Looper.getMainLooper()).post(() -> Ui.toast(context, "分享失败"));
            }
        }, "html-share").start();
    }

    private void openFullscreen() {
        if (released || !isValid()) return;
        Intent it = HtmlPreviewActivity.intent(context, html, pageTitle);
        if (!(context instanceof Activity)) it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            context.startActivity(it);
        } catch (Exception e) {
            Ui.toast(context, "无法打开全屏预览");
        }
    }

    // ----------------------------------------------------------- WebView 生命周期

    private final class CardClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (request == null) return true;
            // 只拦主框架导航，页面内部的 iframe 继续留在卡片里。
            if (!request.isForMainFrame()) return false;
            return openExternal(context, request.getUrl());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return openExternal(context, url == null ? null : Uri.parse(url));
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            super.onPageFinished(view, url);
            measureHeight();
            // 图片/字体晚到时高度可能还会变，补一次测量；差值 < 24dp 时上面会忽略，不会抖动。
            main.postDelayed(HtmlPreviewView.this::measureHeight, 400);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        releaseWebView();
        super.onDetachedFromWindow();
    }

    /** 先从视图树摘掉 WebView 再 destroy（官方建议顺序），避免离开页面后泄漏或回调。 */
    private void releaseWebView() {
        if (released) return;
        released = true;
        main.removeCallbacksAndMessages(null);
        WebView w = webView;
        webView = null;
        if (w != null) {
            ViewGroup parent = (ViewGroup) w.getParent();
            if (parent != null) parent.removeView(w);
            try {
                w.stopLoading();
                w.setWebViewClient(null);
                w.setWebChromeClient(null);
                w.destroy();
            } catch (Throwable ignored) {
                // destroy 失败不影响后续回收
            }
        }
        if (contentFrame != null) contentFrame.removeAllViews();
    }

    // --------------------------------------------------------------- 工具方法

    /** 取 HTML 里的 title 作为全屏页标题，取不到就用「网页」。 */
    private static String pageTitleOf(String source) {
        if (source == null || source.isEmpty()) return "网页";
        String lower = source.toLowerCase(Locale.ROOT);
        int start = lower.indexOf("<title");
        if (start < 0) return "网页";
        int open = source.indexOf('>', start);
        if (open < 0) return "网页";
        int close = lower.indexOf("</title", open + 1);
        if (close < 0) return "网页";
        String title = source.substring(open + 1, close).replaceAll("\\s+", " ").trim();
        if (title.isEmpty()) return "网页";
        return title.length() > 60 ? title.substring(0, 60) + "\u2026" : title;
    }

    /** 把 <style> 插到 </head> / <body> / doctype 后面的合适位置，尽量不改动原有结构。 */
    private static String injectStyle(String html, String css) {
        String style = "<style>" + css + "</style>";
        String lower = html.toLowerCase(Locale.ROOT);
        int head = lower.lastIndexOf("</head>");
        if (head >= 0) return html.substring(0, head) + style + html.substring(head);
        int body = lower.indexOf("<body");
        if (body >= 0) return html.substring(0, body) + style + html.substring(body);
        int doctype = lower.indexOf("<!doctype");
        if (doctype >= 0) {
            int close = html.indexOf('>', doctype);
            if (close >= 0) return html.substring(0, close + 1) + style + html.substring(close + 1);
        }
        return style + html;
    }

    /** 调色板颜色转 #RRGGBB，供注入的 CSS 使用。 */
    private static String hex(int color) {
        return String.format(Locale.US, "#%06X", color & 0xFFFFFF);
    }
}