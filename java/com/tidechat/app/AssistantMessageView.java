package com.tidechat.app;

import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** One assistant turn: thinking, search trace, markdown answer, sources and actions. */
public class AssistantMessageView extends LinearLayout {
    private final Context c;
    private final Palette p;
    private final MessageActions actions;
    private final boolean showReasoning;

    private final LinearLayout loadingRow;
    /** 分段渲染容器：按事件顺序放多个思考/搜索面板；老数据为空、隐藏。 */
    private final LinearLayout segmentBox;
    private final ThinkingView thinkingView;
    private final SearchPanelView searchPanel;
    private final MarkdownView markdown;
    /** 正文末尾的「继续生成」按钮容器（回答被 max_tokens 截断时才显示）。 */
    private final LinearLayout continueRow;
    private final LinearLayout errorCard;
    private final TextView errorText;
    private final TextView note;
    private final LinearLayout citationRow;
    private final LinearLayout actionRow;

    /** 与 segmentBox 子 View 一一对应的面板引用（非本类型的槽位为 null）。 */
    private final List<ThinkingView> segmentThinking = new ArrayList<>();
    private final List<SearchPanelView> segmentSearch = new ArrayList<>();
    /** 当前已构建的面板所对应的片段类型序列，用于判断何时重建。 */
    private String segmentTypes = "";

    private Message message;
    private String rendered = "";
    private String footerKey = "";
    private boolean footerBuilt;
    /** 当前「继续生成」按钮对应的键（消息 id + 内容长度），用于避免每帧重建、重复叠加。 */
    private String continueKey = "";
    private boolean continueBuilt;
    /** 单独注入的「继续生成」回调（优先级低于实现了 ContinueCallback 的 MessageActions）。 */
    private ContinueCallback continueCallback;

    public AssistantMessageView(Context context, Palette palette, MessageActions actions, boolean showReasoning) {
        super(context);
        c = context;
        p = palette;
        this.actions = actions;
        this.showReasoning = showReasoning;
        setOrientation(VERTICAL);
        setPadding(0, Ui.dp(c, 14), 0, Ui.dp(c, 2));

        ImageView logo = new ImageView(c);
        logo.setImageResource(R.drawable.ic_whale);
        LinearLayout head = new LinearLayout(c);
        head.setOrientation(HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(logo, new LinearLayout.LayoutParams(Ui.dp(c, 20), Ui.dp(c, 20)));
        addView(head, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        loadingRow = new LinearLayout(c);
        loadingRow.setOrientation(HORIZONTAL);
        loadingRow.setGravity(Gravity.CENTER_VERTICAL);
        loadingRow.setPadding(0, Ui.dp(c, 8), 0, 0);
        ProgressBar progress = new ProgressBar(c, null, android.R.attr.progressBarStyleSmall);
        progress.setIndeterminateTintList(ColorStateList.valueOf(p.accent));
        loadingRow.addView(progress, new LinearLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16)));
        TextView loadingText = Ui.text(c, "正在思考", 13, p.text2, false);
        LinearLayout.LayoutParams ltp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        ltp.leftMargin = Ui.dp(c, 8);
        loadingRow.addView(loadingText, ltp);
        addView(loadingRow, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        segmentBox = new LinearLayout(c);
        segmentBox.setOrientation(VERTICAL);
        LayoutParams sblp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        sblp.topMargin = Ui.dp(c, 8);
        addView(segmentBox, sblp);
        segmentBox.setVisibility(GONE);

        thinkingView = new ThinkingView(c, p);
        LayoutParams tlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dp(c, 8);
        addView(thinkingView, tlp);

        searchPanel = buildSearchPanel(null, false);
        LayoutParams slp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(c, 8);
        addView(searchPanel, slp);

        markdown = new MarkdownView(c, p, new MarkdownView.LinkHandler() {
            @Override
            public void onLink(String url) {
                if (actions != null) actions.onOpenUrl(url);
            }

            @Override
            public void onCitation(int number) {
                if (actions != null && message != null) actions.onCitation(message, number);
            }
        });
        addView(markdown, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        continueRow = new LinearLayout(c);
        continueRow.setOrientation(HORIZONTAL);
        continueRow.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams crlp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        crlp.topMargin = Ui.dp(c, 8);
        addView(continueRow, crlp);
        continueRow.setVisibility(GONE);

        errorCard = new LinearLayout(c);
        errorCard.setOrientation(HORIZONTAL);
        errorCard.setGravity(Gravity.CENTER_VERTICAL);
        errorCard.setBackground(Ui.bg(p.dangerSoft, 12, c));
        errorCard.setPadding(Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 10), Ui.dp(c, 10));
        IconView warn = new IconView(c).glyph(IconView.Glyph.WARNING).color(p.danger);
        errorCard.addView(warn, new LinearLayout.LayoutParams(Ui.dp(c, 16), Ui.dp(c, 16)));
        errorText = Ui.text(c, "", 13, p.danger, false);
        LinearLayout.LayoutParams etp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        etp.leftMargin = Ui.dp(c, 8);
        errorCard.addView(errorText, etp);
        TextView retry = Ui.text(c, "重试", 13, p.accent, true);
        retry.setPadding(Ui.dp(c, 8), Ui.dp(c, 4), Ui.dp(c, 2), Ui.dp(c, 4));
        retry.setOnClickListener(v -> {
            if (actions != null && message != null) actions.onRetry(message);
        });
        errorCard.addView(retry);
        LayoutParams elp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dp(c, 8);
        addView(errorCard, elp);
        errorCard.setVisibility(GONE);

        note = Ui.text(c, "", 12, p.text3, false);
        LayoutParams nlp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        nlp.topMargin = Ui.dp(c, 6);
        addView(note, nlp);
        note.setVisibility(GONE);

        HorizontalScrollView scroll = new HorizontalScrollView(c);
        scroll.setHorizontalScrollBarEnabled(false);
        citationRow = new LinearLayout(c);
        citationRow.setOrientation(HORIZONTAL);
        citationRow.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(citationRow);
        LayoutParams clp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        clp.topMargin = Ui.dp(c, 10);
        addView(scroll, clp);
        citationRow.setVisibility(GONE);

        actionRow = new LinearLayout(c);
        actionRow.setOrientation(HORIZONTAL);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);
        actionRow.setPadding(0, Ui.dp(c, 4), 0, 0);
        LayoutParams alp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        alp.topMargin = Ui.dp(c, 4);
        addView(actionRow, alp);
        actionRow.setVisibility(GONE);
    }

    /**
     * 「继续生成」按钮的回调扩展点。为不改动 MessageActions（避免破坏既有实现类），
     * 这里单独定义接口，onContinue 用 Java 8 default 空实现，未接入时按钮点击安全无动作。
     * 主代理两种接入方式任选：① 让传入的 MessageActions 实现本接口；
     * ② 创建视图后调用 {@link #setContinueCallback(ContinueCallback)} 注入。
     */
    public interface ContinueCallback {
        default void onContinue(Message m) {
        }
    }

    /** 注入「继续生成」回调；未注入时按钮仍照常渲染，点击不做事。 */
    public void setContinueCallback(ContinueCallback callback) {
        this.continueCallback = callback;
    }

    /** 分发「继续生成」点击：优先用实现了本接口的 MessageActions，其次用单独注入的回调。 */
    private void dispatchContinue(Message m) {
        if (actions instanceof ContinueCallback) {
            ((ContinueCallback) actions).onContinue(m);
        } else if (continueCallback != null) {
            continueCallback.onContinue(m);
        }
    }

    public Message message() {
        return message;
    }

    public void render(Message m, boolean streaming) {
        message = m;
        boolean hasContent = m.content != null && !m.content.isEmpty();
        boolean hasSegments = m.segments != null && !m.segments.isEmpty();
        boolean hasThinking = false;
        boolean hasSearch = false;
        if (hasSegments) {
            // 新数据：按事件顺序渲染 思考段 → 搜索步骤 → 思考段 → …，正文仍统一放最后。
            segmentBox.setVisibility(VISIBLE);
            renderSegments(m.segments, streaming, hasContent);
            thinkingView.setVisibility(GONE);
            searchPanel.setVisibility(GONE);
        } else {
            // 老会话 / 非流式导入的数据：回退到单个思考面板 + 单个搜索面板的旧渲染。
            segmentBox.setVisibility(GONE);
            clearSegments();
            hasThinking = showReasoning && !TextUtils.isEmpty(m.thinking);
            thinkingView.setVisibility(hasThinking ? VISIBLE : GONE);
            if (hasThinking) thinkingView.update(m.thinking, m.thinkingSeconds, streaming && !hasContent);

            hasSearch = m.searchSteps != null && !m.searchSteps.isEmpty();
            searchPanel.setVisibility(hasSearch ? VISIBLE : GONE);
            if (hasSearch) searchPanel.update(m.searchSteps, streaming);
        }

        boolean segmentContent = hasSegments && hasSegmentContent(m.segments, showReasoning);
        boolean showLoading = streaming && !hasContent && !hasThinking && !hasSearch && !segmentContent;
        loadingRow.setVisibility(showLoading ? VISIBLE : GONE);

        String text = m.content == null ? "" : m.content;
        String display = streaming && !text.isEmpty() ? text + " ▍" : text;
        if (!display.equals(rendered)) {
            markdown.render(display);
            rendered = display;
        }
        markdown.setVisibility(hasContent || streaming ? VISIBLE : GONE);

        boolean isError = Message.STATUS_ERROR.equals(m.status) && !streaming;
        errorCard.setVisibility(isError ? VISIBLE : GONE);
        if (isError) errorText.setText(TextUtils.isEmpty(m.error) ? "生成失败，请重试" : m.error);

        if (!streaming && "max_tokens".equals(m.stopReason) && !isError) {
            note.setVisibility(VISIBLE);
            note.setText("回答达到长度上限，可点击“继续生成”继续。");
        } else if (!streaming && Message.STATUS_STOPPED.equals(m.status) && !isError) {
            note.setVisibility(VISIBLE);
            note.setText("已停止生成");
        } else {
            note.setVisibility(GONE);
        }

        // 正文末尾的「继续生成」：仅当回答正常结束且 stop_reason 为 max_tokens（被截断）时显示；
        // 流式过程中、错误态都不显示。continueKey 保证同一帧重复 render 时不重复叠加。
        boolean showContinue = !streaming && Message.STATUS_DONE.equals(m.status)
                && "max_tokens".equals(m.stopReason);
        if (showContinue) {
            String ckey = m.id + "|" + text.length();
            if (!continueBuilt || !ckey.equals(continueKey)) {
                buildContinueRow(m);
                continueKey = ckey;
                continueBuilt = true;
            }
        } else {
            continueBuilt = false;
            continueKey = "";
        }
        continueRow.setVisibility(showContinue ? VISIBLE : GONE);

        boolean stopped = Message.STATUS_STOPPED.equals(m.status);
        boolean showFooter = !streaming && (hasContent || isError || stopped);
        if (showFooter) {
            String key = m.citations.size() + "|" + m.content.length() + "|" + m.status + "|"
                    + m.inputTokens + "|" + m.outputTokens + "|"
                    + m.cacheReadTokens + "|" + m.cacheCreateTokens;
            if (!key.equals(footerKey) || !footerBuilt) {
                footerKey = key;
                buildFooter(m);
                footerBuilt = true;
            }
            citationRow.setVisibility(m.citations.isEmpty() ? GONE : VISIBLE);
            actionRow.setVisibility(VISIBLE);
        } else {
            citationRow.setVisibility(GONE);
            actionRow.setVisibility(GONE);
            footerBuilt = false;
            footerKey = "";
        }
    }

    /**
     * 按事件顺序渲染各片段：思考段用可折叠的 ThinkingView，搜索段用 SearchPanelView，
     * 面板顺序与流事件到达顺序一致，不做重排。流式时只让最后一段自动展开，其余默认折叠。
     */
    private void renderSegments(List<Message.Segment> segments, boolean streaming, boolean hasContent) {
        String types = typesOf(segments);
        if (!types.equals(segmentTypes)) {
            // 片段类型序列变了（新段出现 / 整条消息重载）：重建面板，之后每帧只 update。
            rebuildSegments(segments);
            segmentTypes = types;
        }
        int last = segments.size() - 1;
        for (int i = 0; i <= last; i++) {
            Message.Segment seg = segments.get(i);
            boolean isLast = i == last;
            if (seg.isSearch()) {
                SearchPanelView panel = i < segmentSearch.size() ? segmentSearch.get(i) : null;
                if (panel != null) panel.update(seg.steps, streaming && isLast);
            } else {
                ThinkingView view = i < segmentThinking.size() ? segmentThinking.get(i) : null;
                if (view == null) continue;
                if (!showReasoning) {
                    view.setVisibility(GONE);
                    continue;
                }
                // 正文开始后不再展开思考面板（与原来单面板的行为一致），但最后一段在流式期间会展开。
                view.update(seg.text == null ? "" : seg.text, seg.seconds, streaming && isLast && !hasContent);
            }
        }
    }

    /** 面板与片段按索引一一对应；只在片段类型序列变化时调用。 */
    private void rebuildSegments(List<Message.Segment> segments) {
        segmentBox.removeAllViews();
        segmentThinking.clear();
        segmentSearch.clear();
        for (int i = 0; i < segments.size(); i++) {
            Message.Segment seg = segments.get(i);
            LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            if (i > 0) lp.topMargin = Ui.dp(c, 5); // 面板之间 5dp，避免卡片边距叠加
            if (seg.isSearch()) {
                SearchPanelView panel = buildSearchPanel(seg.steps, false);
                segmentThinking.add(null);
                segmentSearch.add(panel);
                segmentBox.addView(panel, lp);
            } else {
                ThinkingView view = new ThinkingView(c, p);
                segmentThinking.add(view);
                segmentSearch.add(null);
                segmentBox.addView(view, lp);
            }
        }
    }

    /** 老数据回退时清空分段容器，避免残留上一帧的面板。 */
    private void clearSegments() {
        if (segmentTypes.isEmpty() && segmentBox.getChildCount() == 0) return;
        segmentTypes = "";
        segmentBox.removeAllViews();
        segmentThinking.clear();
        segmentSearch.clear();
    }

    /**
     * 构建一个搜索步骤面板（复用原来渲染 searchSteps 的 SearchPanelView 逻辑）。
     * 流式期间不重建，只在片段类型变化时调用一次，后续帧交给 update。
     */
    private SearchPanelView buildSearchPanel(List<SearchStep> steps, boolean streaming) {
        SearchPanelView panel = new SearchPanelView(c, p, url -> {
            if (actions != null) actions.onOpenUrl(url);
        });
        panel.update(steps, streaming);
        return panel;
    }

    private static String typesOf(List<Message.Segment> segments) {
        StringBuilder sb = new StringBuilder();
        for (Message.Segment s : segments) {
            if (sb.length() > 0) sb.append(',');
            sb.append(s.type);
        }
        return sb.toString();
    }

    /** 有哪些片段会真正显示内容（关闭「显示思考」时思考段不算）。 */
    private static boolean hasSegmentContent(List<Message.Segment> segments, boolean reasoningVisible) {
        for (Message.Segment s : segments) {
            if (s.isSearch()) {
                if (s.steps != null && !s.steps.isEmpty()) return true;
            } else if (reasoningVisible && s.text != null && !s.text.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * 构建轻量的「继续生成」胶囊按钮：左侧 PLUS 小图标 + 文字，圆角浅色底，
     * 与底部图标操作栏区分；只在状态变化时重建一次，点击分发给 ContinueCallback。
     */
    private void buildContinueRow(Message m) {
        continueRow.removeAllViews();
        LinearLayout pill = new LinearLayout(c);
        pill.setOrientation(HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setClickable(true);
        pill.setFocusable(false);
        pill.setBackground(Ui.rippleBg(c, p.accentSoft, 999, Ui.alpha(p.accent, 0.12f)));
        pill.setPadding(Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 12), Ui.dp(c, 6));

        IconView icon = new IconView(c).glyph(IconView.Glyph.PLUS).color(p.accent).stroke(2.2f);
        pill.addView(icon, new LinearLayout.LayoutParams(Ui.dp(c, 12), Ui.dp(c, 12)));

        TextView label = Ui.text(c, "继续生成", 12.5f, p.accent, true);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT);
        llp.leftMargin = Ui.dp(c, 5);
        pill.addView(label, llp);

        final Message target = m;
        pill.setOnClickListener(v -> dispatchContinue(target));
        continueRow.addView(pill, new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                LayoutParams.WRAP_CONTENT));
    }

    private void buildFooter(Message m) {
        citationRow.removeAllViews();
        if (!m.citations.isEmpty()) {
            TextView label = Ui.text(c, "参考来源", 12, p.text3, false);
            label.setPadding(0, 0, Ui.dp(c, 8), 0);
            citationRow.addView(label);
            for (int i = 0; i < m.citations.size(); i++) {
                Citation cit = m.citations.get(i);
                int index = i + 1;
                String site = TextUtils.isEmpty(cit.site) ? ChatEngine.hostOf(cit.url) : cit.site;
                String text = index + "  " + (TextUtils.isEmpty(site) ? "网页" : site);
                TextView chip = Ui.text(c, text, 11.5f, p.accent, false);
                chip.setBackground(Ui.rippleBg(c, p.accentSoft, 999, Ui.alpha(p.accent, 0.12f)));
                chip.setPadding(Ui.dp(c, 9), Ui.dp(c, 5), Ui.dp(c, 9), Ui.dp(c, 5));
                chip.setSingleLine(true);
                chip.setOnClickListener(v -> {
                    if (actions != null) actions.onOpenUrl(cit.url);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
                lp.rightMargin = Ui.dp(c, 6);
                citationRow.addView(chip, lp);
            }
        }

        actionRow.removeAllViews();
        long tokenTotal = (long) m.inputTokens + m.cacheReadTokens + m.cacheCreateTokens + m.outputTokens;
        if (tokenTotal > 0) {
            // 圆角胶囊 + 1dp 描边 + 小箭头，明确这是可以点开用量详情的按钮。
            LinearLayout usagePill = new LinearLayout(c);
            usagePill.setOrientation(HORIZONTAL);
            usagePill.setGravity(Gravity.CENTER_VERTICAL);
            usagePill.setClickable(true);
            usagePill.setFocusable(false);
            usagePill.setBackground(Ui.ripple(
                    Ui.bgStroke(0x00000000, p.divider, 1f, 999, c), Ui.alpha(p.text3, 0.10f)));
            usagePill.setPadding(Ui.dp(c, 9), Ui.dp(c, 4), Ui.dp(c, 7), Ui.dp(c, 4));
            TextView usage = Ui.text(c, "用量 " + usageLabel(m), 11.5f, p.text2, false);
            usage.setSingleLine(true);
            usagePill.addView(usage);
            IconView usageArrow = new IconView(c).glyph(IconView.Glyph.CHEVRON_DOWN).color(p.text3);
            LinearLayout.LayoutParams arrowLp = new LinearLayout.LayoutParams(Ui.dp(c, 9), Ui.dp(c, 9));
            arrowLp.leftMargin = Ui.dp(c, 3);
            usagePill.addView(usageArrow, arrowLp);
            usagePill.setOnClickListener(v -> UsageSheet.show(c, p, modelName(m.model),
                    m.cacheReadTokens, (long) m.inputTokens + m.cacheCreateTokens,
                    m.outputTokens, m.createdAt, Account.text()));
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT);
            ulp.rightMargin = Ui.dp(c, 6);
            ulp.topMargin = Ui.dp(c, 2);
            ulp.bottomMargin = Ui.dp(c, 2);
            actionRow.addView(usagePill, ulp);
        }
        addAction(IconView.Glyph.COPY, p.text3, v -> {
            if (actions != null) actions.onCopy(m);
        });
        addAction(IconView.Glyph.REFRESH, p.text3, v -> {
            if (actions != null) actions.onRegenerate(m);
        });
        addAction(IconView.Glyph.SPEAKER, p.text3, v -> {
            if (actions != null) actions.onReadAloud(m);
        });
        addAction(IconView.Glyph.SHARE, p.text3, v -> {
            if (actions != null) actions.onShare(m);
        });
        addAction(IconView.Glyph.MORE, p.text3, v -> {
            if (actions != null) actions.onMore(m);
        });
    }

    private static String usageLabel(Message m) {
        long in = (long) m.inputTokens + m.cacheReadTokens + m.cacheCreateTokens;
        StringBuilder sb = new StringBuilder();
        sb.append('\u2191').append(compact(in)).append("  \u2193").append(compact(m.outputTokens));
        if (in > 0 && m.cacheReadTokens > 0) {
            int pct = Math.round(m.cacheReadTokens * 100f / in);
            sb.append(" · 缓存 ").append(pct).append('%');
        }
        return sb.toString();
    }

    private static String compact(long n) {
        if (n < 1000) return Long.toString(n);
        if (n < 1_000_000) {
            String s = String.format(java.util.Locale.US, "%.1fk", n / 1000f);
            return s.replace(".0k", "k");
        }
        String s = String.format(java.util.Locale.US, "%.1fM", n / 1_000_000f);
        return s.replace(".0M", "M");
    }

    static String modelName(String model) {
        String m = model == null ? "" : model.toLowerCase();
        if (m.contains("pro")) return "DeepSeek V4 Pro";
        return "DeepSeek V4.1 Flash";
    }

    private void addAction(IconView.Glyph glyph, int color, OnClickListener click) {
        IconButton b = new IconButton(c, glyph, 34, color);
        b.setIconSize(18);
        b.setOnClickListener(click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34));
        lp.rightMargin = Ui.dp(c, 2);
        actionRow.addView(b, lp);
    }

    /** Adds a compact source strip used after a reply finishes. */
    public void setSources(List<Citation> citations) {
        Set<String> seen = new HashSet<>();
        if (citations != null) {
            for (Citation cit : citations) {
                if (cit.url == null || seen.contains(cit.url)) continue;
                seen.add(cit.url);
            }
        }
    }
}
