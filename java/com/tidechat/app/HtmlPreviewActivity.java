package com.tidechat.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 全屏 HTML 预览：56dp 顶栏（返回 / 标题 / 分享 / 在浏览器打开）+ WebView 占满剩余空间。
 *
 * <p>HTML 通过 Intent extra（{@code html}、{@code title}）传入，只用于展示，不回写任何数据；
 * 页面内链接同样交给外部浏览器，WebView 自身不保留可导航的浏览历史。</p>
 */
public class HtmlPreviewActivity extends BaseActivity {

    /** 要预览的 HTML 源码（String）。 */
    public static final String EXTRA_HTML = "html";
    /** 顶栏标题（String），为空时用「网页预览」。 */
    public static final String EXTRA_TITLE = "title";

    private WebView webView;
    private String html = "";
    private String title = "网页预览";

    /** 构造启动 Intent；html 可能接近 1MB，直接走 extra 传 String。 */
    public static Intent intent(Context c, String html, String title) {
        Intent it = new Intent(c, HtmlPreviewActivity.class);
        it.putExtra(EXTRA_HTML, html == null ? "" : html);
        if (title != null) it.putExtra(EXTRA_TITLE, title);
        return it;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent source = getIntent();
        String rawHtml = source == null ? null : source.getStringExtra(EXTRA_HTML);
        html = rawHtml == null ? "" : rawHtml;
        String rawTitle = source == null ? null : source.getStringExtra(EXTRA_TITLE);
        if (rawTitle != null && !rawTitle.trim().isEmpty()) title = rawTitle.trim();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(p.bg);

        root.addView(buildTopBar(),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 56)));

        webView = new WebView(this);
        HtmlPreviewView.configureWebView(webView);
        webView.setWebViewClient(new PreviewClient());
        webView.setBackgroundColor(Color.TRANSPARENT);
        root.addView(webView,
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
        applyInsets(root, true, true);

        // 深色主题下没有自带背景的页面会补一层透明背景和正文颜色，和卡片里的处理保持一致。
        webView.loadDataWithBaseURL(null, HtmlPreviewView.prepareHtml(html, p), "text/html", "utf-8", null);
    }

    // --------------------------------------------------------------- 顶栏

    private View buildTopBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setBackgroundColor(p.surfaceAlt);

        FrameLayout back = new FrameLayout(this);
        back.setBackground(Ui.ripple(Ui.bg(p.surfaceAlt, 999, this), Ui.alpha(p.text, 0.08f)));
        back.setClickable(true);
        back.setContentDescription("返回");
        back.setOnClickListener(v -> finish());
        back.addView(new IconView(this).glyph(IconView.Glyph.BACK).color(p.text),
                new FrameLayout.LayoutParams(Ui.dp(this, 18), Ui.dp(this, 18), Gravity.CENTER));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36));
        blp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        blp.leftMargin = Ui.dp(this, 14);
        bar.addView(back, blp);

        TextView heading = Ui.text(this, title, 16, p.text, true);
        heading.setSingleLine(true);
        heading.setGravity(Gravity.CENTER);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        hlp.leftMargin = Ui.dp(this, 56);
        hlp.rightMargin = Ui.dp(this, 96);
        bar.addView(heading, hlp);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        IconButton share = new IconButton(this, IconView.Glyph.SHARE, 40, p.text2);
        share.setContentDescription("分享");
        share.setOnClickListener(v -> shareHtml());
        actions.addView(share);

        IconButton browser = new IconButton(this, IconView.Glyph.GLOBE, 40, p.text2);
        browser.setContentDescription("在浏览器打开");
        browser.setOnClickListener(v -> openInBrowser());
        actions.addView(browser);

        FrameLayout.LayoutParams alp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        alp.gravity = Gravity.END | Gravity.CENTER_VERTICAL;
        alp.rightMargin = Ui.dp(this, 8);
        bar.addView(actions, alp);
        return bar;
    }

    // ----------------------------------------------------------- 分享 / 打开

    private void shareHtml() {
        if (html.isEmpty()) {
            Ui.toast(this, "没有可分享的网页");
            return;
        }
        new Thread(() -> {
            File f = writeInternalHtml(html);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (f == null) {
                    Ui.toast(this, "分享失败");
                    return;
                }
                FileShare.shareFile(this, f, "text/html", "分享网页");
            });
        }, "html-share").start();
    }

    private void openInBrowser() {
        if (html.isEmpty()) {
            Ui.toast(this, "没有可打开的网页");
            return;
        }
        new Thread(() -> {
            File f = writeInternalHtml(html);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (f == null) {
                    Ui.toast(this, "无法写入临时网页文件");
                    return;
                }
                // 文件在 App 私有目录，由 LocalFilesProvider 换成 content:// 再交给系统浏览器；
                // FileShare.viewFile 内部已对「没有可打开的应用」做了 toast，这里只兜住写入失败。
                FileShare.viewFile(this, f, "text/html");
            });
        }, "html-open").start();
    }

    /**
     * 写入 App 私有目录（files/html），LocalFilesProvider 会把它暴露成 content:// 供分享/打开。
     * 顺手清理一天前的临时网页，避免文件堆积。
     */
    private File writeInternalHtml(String data) {
        File dir = FileShare.internalDir(this, "html");
        long cutoff = System.currentTimeMillis() - 24L * 3600L * 1000L;
        File[] old = dir.listFiles();
        if (old != null) {
            for (File f : old) {
                if (f.lastModified() < cutoff) {
                    //noinspection ResultOfMethodCallIgnored
                    f.delete();
                }
            }
        }
        try {
            return FileShare.saveInternal(this, FileShare.timestampName("网页", "html"),
                    data.getBytes(StandardCharsets.UTF_8), "html");
        } catch (IOException e) {
            return null;
        }
    }

    // --------------------------------------------------------------- 生命周期

    private final class PreviewClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            if (request == null) return true;
            if (!request.isForMainFrame()) return false;
            return HtmlPreviewView.openExternal(HtmlPreviewActivity.this, request.getUrl());
        }

        @SuppressWarnings("deprecation")
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            return HtmlPreviewView.openExternal(HtmlPreviewActivity.this,
                    url == null ? null : Uri.parse(url));
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (webView != null) webView.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (webView != null) webView.onResume();
    }

    @Override
    protected void onDestroy() {
        releaseWebView();
        super.onDestroy();
    }

    /** 先从视图树摘掉 WebView 再 destroy（官方建议顺序），避免页面销毁后泄漏。 */
    private void releaseWebView() {
        WebView w = webView;
        webView = null;
        if (w == null) return;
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
}