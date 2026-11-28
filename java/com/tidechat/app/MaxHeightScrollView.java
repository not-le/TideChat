package com.tidechat.app;

import android.content.Context;
import android.widget.ScrollView;

/** ScrollView that caps its height so long reasoning stays compact. */
public class MaxHeightScrollView extends ScrollView {
    private int maxHeightPx;

    public MaxHeightScrollView(Context c) {
        super(c);
        setVerticalScrollBarEnabled(false);
        setOverScrollMode(OVER_SCROLL_NEVER);
    }

    public void setMaxHeight(int px) {
        maxHeightPx = px;
        requestLayout();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        if (maxHeightPx > 0 && getMeasuredHeight() > maxHeightPx) {
            setMeasuredDimension(getMeasuredWidth(), maxHeightPx);
        }
    }
}
