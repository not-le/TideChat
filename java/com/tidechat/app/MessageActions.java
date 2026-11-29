package com.tidechat.app;

import android.view.View;

public interface MessageActions {
    void onCopy(Message m);
    void onRegenerate(Message m);
    void onLike(Message m, boolean up);
    void onReadAloud(Message m);
    void onShare(Message m);
    void onMore(Message m);
    void onRetry(Message m);
    void onOpenUrl(String url);
    void onCitation(Message m, int index);
    void onUserLongPress(Message m, View anchor);

    /**
     * 长按菜单里的「引用」回调（被引用的消息作为参数）。
     *
     * <p>用 Java 8 默认空实现，保证已有实现类不改也能编译；未接线的实现点「引用」不会有反应。
     */
    default void onQuote(Message m) {
    }

    /**
     * 构造长按菜单里的「引用」项，供 MainActivity 的 onMore / onUserLongPress
     * 在「复制」之后插入：actions.add(MessageActions.quoteAction(m, this));
     *
     * <p>图标复用现有的 {@link IconView.Glyph#COPY}，不新增图标资源。
     */
    static Sheets.Action quoteAction(Message m, MessageActions target) {
        return new Sheets.Action(IconView.Glyph.COPY, "引用", null, false, () -> {
            if (target != null) target.onQuote(m);
        });
    }
}