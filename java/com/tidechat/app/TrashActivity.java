package com.tidechat.app;

import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup.LayoutParams;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 回收站：查看被删除的对话，可恢复、彻底删除或清空。
 * 条目在 30 天后由 {@link Store#purgeExpired()} 自动清理。
 */
public class TrashActivity extends BaseActivity {
    private Store store;
    private LinearLayout list;
    private TextView countLabel;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        store = Store.get(this);
        store.purgeExpired();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(p.surfaceAlt);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setBackgroundColor(p.surfaceAlt);
        root.addView(column, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        column.addView(buildTopBar(), new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(this, 56)));

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 36));
        scroll.addView(list, new ScrollView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        column.addView(scroll, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        applyInsets(column, true, true);
        rebuild();
    }

    private View buildTopBar() {
        FrameLayout bar = new FrameLayout(this);
        bar.setBackgroundColor(p.surfaceAlt);
        FrameLayout back = new FrameLayout(this);
        back.setBackground(Ui.ripple(Ui.bg(p.surfaceAlt, 999, this), Ui.alpha(p.text, 0.08f)));
        back.setClickable(true);
        back.setOnClickListener(v -> finish());
        IconView arrow = new IconView(this).glyph(IconView.Glyph.BACK).color(p.text);
        back.addView(arrow, new FrameLayout.LayoutParams(Ui.dp(this, 18), Ui.dp(this, 18), Gravity.CENTER));
        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(Ui.dp(this, 36), Ui.dp(this, 36));
        blp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        blp.leftMargin = Ui.dp(this, 16);
        bar.addView(back, blp);
        TextView title = Ui.text(this, "回收站", 17, p.text, true);
        title.setGravity(Gravity.CENTER);
        bar.addView(title, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        return bar;
    }

    private void rebuild() {
        list.removeAllViews();
        List<Conversation> items = store.trashed();
        countLabel = null;

        TextView hint = Ui.label(this, "删除的对话会保留 " + Store.TRASH_KEEP_DAYS
                + " 天，到期后自动清理。这里的「彻底删除」不可恢复。", 12, p.text3);
        hint.setLineSpacing(Ui.dp(this, 3), 1f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        hlp.topMargin = Ui.dp(this, 8);
        hlp.bottomMargin = Ui.dp(this, 14);
        list.addView(hint, hlp);

        if (items.isEmpty()) {
            TextView empty = Ui.text(this, "回收站是空的", 14, p.text3, false);
            empty.setGravity(Gravity.CENTER);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
            elp.topMargin = Ui.dp(this, 80);
            list.addView(empty, elp);
            return;
        }

        long now = System.currentTimeMillis();
        SimpleDateFormat fmt = new SimpleDateFormat("M月d日 HH:mm", Locale.CHINA);
        for (Conversation c : items) {
            list.addView(buildRow(c, now, fmt));
        }

        View empty = new View(this);
        list.addView(empty, new LinearLayout.LayoutParams(1, Ui.dp(this, 12)));

        TextView clear = Ui.text(this, "清空回收站", 14, p.danger, true);
        clear.setGravity(Gravity.CENTER);
        clear.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        clear.setBackground(Ui.rippleBg(this, Ui.blend(p.surfaceAlt, p.dangerSoft, 0.35f), 14, Ui.alpha(p.danger, 0.10f)));
        clear.setOnClickListener(v -> confirmEmptyTrash());
        list.addView(clear, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    private View buildRow(Conversation c, long now, SimpleDateFormat fmt) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.rippleBg(this, p.surface, 14, Ui.alpha(p.text, 0.04f)));
        card.setPadding(Ui.dp(this, 14), Ui.dp(this, 12), Ui.dp(this, 14), Ui.dp(this, 8));

        TextView title = Ui.text(this, c.title, 15, p.text, true);
        title.setMaxLines(1);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(title, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        int left = Store.TRASH_KEEP_DAYS - (int) ((now - c.deletedAt) / (24L * 3600L * 1000L));
        if (left < 0) left = 0;
        String sub = "删除于 " + fmt.format(new Date(c.deletedAt)) + " · " + (left > 0 ? (left + " 天后自动清理") : "即将自动清理");
        TextView meta = Ui.label(this, sub, 11, p.text3);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        mlp.topMargin = Ui.dp(this, 3);
        card.addView(meta, mlp);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        alp.topMargin = Ui.dp(this, 4);

        TextView restore = chip("恢复", p.accent, Ui.blend(p.surface, p.accentSoft, 0.5f));
        restore.setOnClickListener(v -> {
            store.restore(c.id);
            Ui.toast(this, "已恢复“" + c.title + "”");
            rebuild();
        });
        actions.addView(restore);

        TextView del = chip("彻底删除", p.danger, Ui.blend(p.surface, p.dangerSoft, 0.45f));
        del.setOnClickListener(v -> confirmDeleteForever(c));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        dlp.leftMargin = Ui.dp(this, 8);
        actions.addView(del, dlp);

        card.addView(actions, alp);

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = Ui.dp(this, 10);
        card.setLayoutParams(clp);
        return card;
    }

    private TextView chip(String text, int color, int bgColor) {
        TextView tv = Ui.text(this, text, 12, color, true);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(Ui.dp(this, 14), Ui.dp(this, 7), Ui.dp(this, 14), Ui.dp(this, 7));
        tv.setBackground(Ui.rippleBg(this, bgColor, 999, Ui.alpha(color, 0.10f)));
        return tv;
    }

    private void confirmDeleteForever(Conversation c) {
        Sheets.confirm(this, p, "彻底删除",
                "“" + c.title + "”将被永久删除，无法再恢复。确定继续吗？",
                "彻底删除", true, () -> {
                    store.deleteForever(c.id);
                    Ui.toast(this, "已彻底删除");
                    rebuild();
                });
    }

    private void confirmEmptyTrash() {
        int n = store.trashedCount();
        if (n == 0) {
            Ui.toast(this, "回收站是空的");
            return;
        }
        Sheets.confirm(this, p, "清空回收站",
                "回收站里的 " + n + " 个对话将被永久删除，无法恢复。确定继续吗？",
                "全部删除", true, () -> {
                    int removed = store.emptyTrash();
                    Ui.toast(this, "已彻底删除 " + removed + " 个对话");
                    rebuild();
                });
    }
}