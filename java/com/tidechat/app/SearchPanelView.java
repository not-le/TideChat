package com.tidechat.app;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Collapsible web-search trace with source cards. */
public class SearchPanelView extends LinearLayout {
    public interface UrlOpener {
        void open(String url);
    }

    private final Context c;
    private final Palette p;
    private final UrlOpener opener;
    private final TextView headerText;
    private final IconView chevron;
    private final LinearLayout body;
    private final LinearLayout stepList;
    private final LinearLayout sourceList;
    private boolean expanded = true;
    private boolean userToggled;
    private boolean lastStreaming;
    private boolean showAll;
    private String signature = "";
    private List<SearchStep> lastSteps = new ArrayList<>();
    private boolean lastStreamingState;

    public SearchPanelView(Context context, Palette palette, UrlOpener opener) {
        super(context);
        c = context;
        p = palette;
        this.opener = opener;
        setOrientation(VERTICAL);
        setBackground(Ui.bg(p.surfaceSunken, 14, c));

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 10), Ui.dp(c, 10));
        header.setClickable(true);
        header.setOnClickListener(v -> {
            userToggled = true;
            setExpanded(!expanded);
        });
        IconView globe = new IconView(c).glyph(IconView.Glyph.GLOBE).color(p.accent);
        header.addView(globe, new LinearLayout.LayoutParams(Ui.dp(c, 15), Ui.dp(c, 15)));
        headerText = Ui.text(c, "联网搜索", 13, p.text2, false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        hlp.leftMargin = Ui.dp(c, 7);
        header.addView(headerText, hlp);
        chevron = new IconView(c).glyph(IconView.Glyph.CHEVRON_DOWN).color(p.text3);
        header.addView(chevron, new LinearLayout.LayoutParams(Ui.dp(c, 15), Ui.dp(c, 15)));
        addView(header, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        body = new LinearLayout(c);
        body.setOrientation(VERTICAL);
        body.setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 12), Ui.dp(c, 10));
        stepList = new LinearLayout(c);
        stepList.setOrientation(VERTICAL);
        body.addView(stepList, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        sourceList = new LinearLayout(c);
        sourceList.setOrientation(VERTICAL);
        body.addView(sourceList, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(body, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        setExpanded(false);
    }

    public void update(List<SearchStep> steps, boolean streaming) {
        if (steps == null || steps.isEmpty()) {
            setVisibility(GONE);
            return;
        }
        setVisibility(VISIBLE);
        lastSteps = steps;
        lastStreamingState = streaming;
        List<SearchResult> sources = collectSources(steps);
        int done = 0;
        for (SearchStep s : steps) if (s.done) done++;
        String header;
        if (streaming && done < steps.size()) {
            header = "正在联网搜索…";
        } else if (sources.isEmpty()) {
            header = "已搜索 " + steps.size() + " 次";
        } else {
            header = "已搜索 " + sources.size() + " 个网页";
        }
        if (!header.contentEquals(headerText.getText())) headerText.setText(header);

        String sig = steps.size() + "|" + done + "|" + sources.size() + "|" + showAll + "|" + expanded
                + "|" + (streaming ? 1 : 0) + "|" + labelHash(steps);
        if (sig.equals(signature)) {
            if (streaming && !lastStreaming && !userToggled) setExpanded(true);
            if (!streaming && lastStreaming && !userToggled) setExpanded(false);
            lastStreaming = streaming;
            return;
        }
        signature = sig;
        rebuild(steps, sources, streaming);
        if (streaming && !lastStreaming && !userToggled) setExpanded(true);
        if (!streaming && lastStreaming && !userToggled) setExpanded(false);
        lastStreaming = streaming;
    }

    private String labelHash(List<SearchStep> steps) {
        StringBuilder sb = new StringBuilder();
        for (SearchStep s : steps) sb.append(s.label).append(';').append(s.done ? 1 : 0);
        return String.valueOf(sb.toString().hashCode());
    }

    private List<SearchResult> collectSources(List<SearchStep> steps) {
        List<SearchResult> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (SearchStep s : steps) {
            for (SearchResult r : s.results) {
                if (TextUtils.isEmpty(r.url) || seen.contains(r.url)) continue;
                seen.add(r.url);
                out.add(r);
            }
            if (("read".equals(s.kind) || "read_link".equals(s.kind)) && !TextUtils.isEmpty(s.url) && !seen.contains(s.url)) {
                seen.add(s.url);
                SearchResult r = new SearchResult();
                r.url = s.url;
                r.title = s.label.replaceFirst("^已阅读：", "").replaceFirst("^阅读 ", "");
                r.site = ChatEngine.hostOf(s.url);
                out.add(r);
            }
        }
        return out;
    }

    private void rebuild(List<SearchStep> steps, List<SearchResult> sources, boolean streaming) {
        stepList.removeAllViews();
        sourceList.removeAllViews();
        int shownSteps = 0;
        for (SearchStep s : steps) {
            if (shownSteps >= 4) break;
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, Ui.dp(c, 3), 0, Ui.dp(c, 3));
            IconView icon = new IconView(c).color(p.text3);
            if ("search".equals(s.kind) || "deep_search".equals(s.kind)) icon.glyph(IconView.Glyph.SEARCH);
            else if ("read".equals(s.kind) || "read_link".equals(s.kind)) icon.glyph(IconView.Glyph.BOOK);
            else icon.glyph(IconView.Glyph.LINK);
            icon.setAlpha(0.8f);
            row.addView(icon, new LinearLayout.LayoutParams(Ui.dp(c, 13), Ui.dp(c, 13)));
            String suffix = "";
            if (!s.results.isEmpty()) suffix = " · " + s.results.size() + " 条结果";
            else if (!s.done && streaming) suffix = " · 进行中";
            else if (s.failed) suffix = " · 失败";
            TextView label = Ui.text(c, s.label + suffix, 12, p.text2, false);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
            llp.leftMargin = Ui.dp(c, 7);
            row.addView(label, llp);
            stepList.addView(row, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
            shownSteps++;
        }
        if (sources.isEmpty()) {
            TextView hint = Ui.text(c, streaming ? "正在检索可靠的网页来源…" : "本次没有找到可展示的网页来源",
                    12, p.text3, false);
            hint.setPadding(0, Ui.dp(c, 4), 0, Ui.dp(c, 2));
            sourceList.addView(hint);
        } else {
            int limit = showAll ? sources.size() : Math.min(3, sources.size());
            for (int i = 0; i < limit; i++) {
                sourceList.addView(sourceCard(i + 1, sources.get(i)));
            }
            if (sources.size() > 3) {
                TextView more = Ui.text(c, showAll ? "收起来源" : "展开全部 " + sources.size() + " 个来源",
                        12, p.accent, false);
                more.setPadding(0, Ui.dp(c, 8), 0, Ui.dp(c, 2));
                more.setOnClickListener(v -> {
                    showAll = !showAll;
                    signature = "";
                    rebuild(lastSteps, collectSources(lastSteps), lastStreamingState);
                    setExpanded(true);
                });
                sourceList.addView(more);
            }
        }
    }

    private View sourceCard(int index, SearchResult r) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(VERTICAL);
        card.setBackground(Ui.rippleBg(c, p.surface, 10, Ui.alpha(p.accent, 0.10f)));
        card.setPadding(Ui.dp(c, 10), Ui.dp(c, 8), Ui.dp(c, 10), Ui.dp(c, 8));
        card.setClickable(true);
        card.setOnClickListener(v -> {
            if (opener != null && !TextUtils.isEmpty(r.url)) opener.open(r.url);
        });
        LinearLayout top = new LinearLayout(c);
        top.setOrientation(HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView num = Ui.text(c, String.valueOf(index), 10, p.accent, true);
        num.setGravity(Gravity.CENTER);
        num.setBackground(Ui.bg(p.accentSoft, 7, c));
        num.setMinWidth(Ui.dp(c, 16));
        num.setPadding(Ui.dp(c, 3), Ui.dp(c, 1), Ui.dp(c, 3), Ui.dp(c, 1));
        top.addView(num);
        TextView title = Ui.text(c, r.title == null || r.title.isEmpty() ? r.url : r.title, 12.5f, p.text, true);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        tlp.leftMargin = Ui.dp(c, 7);
        top.addView(title, tlp);
        card.addView(top);
        String site = r.site == null || r.site.isEmpty() ? ChatEngine.hostOf(r.url) : r.site;
        if (!TextUtils.isEmpty(site)) {
            TextView s = Ui.text(c, site, 10.5f, p.text3, false);
            s.setPadding(Ui.dp(c, 23), Ui.dp(c, 1), 0, 0);
            card.addView(s);
        }
        if (!TextUtils.isEmpty(r.snippet)) {
            TextView sn = Ui.text(c, r.snippet, 11.5f, p.text2, false);
            sn.setMaxLines(2);
            sn.setEllipsize(TextUtils.TruncateAt.END);
            sn.setPadding(Ui.dp(c, 23), Ui.dp(c, 2), 0, 0);
            card.addView(sn);
        }
        LayoutParams lp = new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(c, 6);
        card.setLayoutParams(lp);
        return card;
    }

    private void setExpanded(boolean value) {
        expanded = value;
        body.setVisibility(value ? VISIBLE : GONE);
        chevron.setRotation(value ? 180 : 0);
    }
}
