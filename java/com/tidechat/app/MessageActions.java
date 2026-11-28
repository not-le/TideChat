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
}
