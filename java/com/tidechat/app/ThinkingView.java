package com.tidechat.app;

import android.content.Context;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewParent;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Collapsible chain-of-thought panel with a bounded, independently scrollable body. */
public class ThinkingView extends LinearLayout {
    /** Body viewport never exceeds this share of the screen height; longer text scrolls inside. */
    private static final float BODY_MAX_SCREEN_RATIO = 0.40f;

    private final Palette p;
    private final TextView headerText;
    private final IconView chevron;
    private final TextView body;
    private final LinearLayout bodyWrap;
    private final MaxHeightScrollView scroll;
    private final int touchSlop;
    private final int bottomSlack;
    private final int minFlingVelocity;
    private final int maxFlingVelocity;

    private boolean expanded;
    private boolean userToggled;
    private boolean lastStreaming;

    /** True while the body should stick to the newest line of a live stream. */
    private boolean autoFollow = true;
    /** Set while a finger is down on the body; live updates must not fight the gesture. */
    private boolean touching;
    /** True while the body is frozen and the chat ScrollView is scrolled by this view. */
    private boolean drivingParent;
    /** Finger direction of the current hand-drive: +1 pushing down, -1 pushing up. */
    private int driveFingerDirection;
    /** Direction baseline used to decide when to re-enter / leave the hand-drive mode. */
    private float touchDownY;
    /** Y of the previous move: baseline for the 1:1 hand-driven scroll delta. */
    private float lastTouchY;
    /** Sub-pixel carry so slow hand-driven drags lose no movement. */
    private float scrollRemainder;
    /** Nearest ScrollView above us: the chat list that edge drags are handed to. */
    private ScrollView parentScroll;
    /** Platform velocity tracker; its fling velocity is handed to the chat list on release. */
    private VelocityTracker velocityTracker;
    private int activePointerId;
    /** True while a hand-started chat-list fling is watched for the scroll boundary. */
    private boolean watchingParentFling;
    private int flingWatchDirection;
    private int lastWatchedScrollY;
    private int flingStallFrames;

    private String lastDisplay = "";

    public ThinkingView(Context c, Palette palette) {
        super(c);
        p = palette;
        setOrientation(VERTICAL);
        setBackground(Ui.bg(p.surfaceSunken, 14, c));
        ViewConfiguration vc = ViewConfiguration.get(c);
        touchSlop = vc.getScaledTouchSlop();
        minFlingVelocity = vc.getScaledMinimumFlingVelocity();
        maxFlingVelocity = vc.getScaledMaximumFlingVelocity();
        bottomSlack = Ui.dp(c, 2);

        LinearLayout header = new LinearLayout(c);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 10), Ui.dp(c, 10));
        header.setClickable(true);
        header.setOnClickListener(v -> {
            userToggled = true;
            setExpanded(!expanded, true);
        });

        IconView atom = new IconView(c).glyph(IconView.Glyph.ATOM).color(p.accent);
        header.addView(atom, new LinearLayout.LayoutParams(Ui.dp(c, 15), Ui.dp(c, 15)));
        headerText = Ui.text(c, "深度思考", 13, p.text2, false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        hlp.leftMargin = Ui.dp(c, 7);
        header.addView(headerText, hlp);
        chevron = new IconView(c).glyph(IconView.Glyph.CHEVRON_DOWN).color(p.text3);
        header.addView(chevron, new LinearLayout.LayoutParams(Ui.dp(c, 15), Ui.dp(c, 15)));
        addView(header, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        bodyWrap = new LinearLayout(c);
        bodyWrap.setOrientation(VERTICAL);
        bodyWrap.setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 12), Ui.dp(c, 10));

        scroll = new MaxHeightScrollView(c);
        int screenHeight = c.getResources().getDisplayMetrics().heightPixels;
        int maxBody = Math.max(Ui.dp(c, 120), (int) (screenHeight * BODY_MAX_SCREEN_RATIO));
        scroll.setMaxHeight(maxBody);
        body = Ui.text(c, "", 14, p.text2, false);
        body.setLineSpacing(Ui.dp(c, 4), 1.18f);
        scroll.addView(body, new ScrollView.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        scroll.setOnTouchListener(this::onBodyTouch);
        scroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (scrollY == oldScrollY) return;
            if (touching) {
                // Finger-driven move away from the bottom means the user took over.
                if (!isAtBottom()) autoFollow = false;
            } else if (!autoFollow && isAtBottom()) {
                // Fling / settle landed back on the newest line.
                autoFollow = true;
            }
        });
        bodyWrap.addView(scroll, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        addView(bodyWrap, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        expanded = false;
        bodyWrap.setVisibility(GONE);
        chevron.setRotation(0);
    }

    public void update(String text, int seconds, boolean streaming) {
        if (TextUtils.isEmpty(text)) {
            setVisibility(GONE);
            lastStreaming = streaming;
            return;
        }
        setVisibility(VISIBLE);

        String label;
        if (streaming) {
            label = "深度思考中…";
        } else if (seconds > 0) {
            label = "已深度思考（用时 " + seconds + " 秒）";
        } else {
            label = "深度思考";
        }
        if (!label.contentEquals(headerText.getText())) headerText.setText(label);

        // Only touch the body when the reasoning text itself changed. A seconds-only
        // or label-only refresh must not trigger a re-layout that yanks the scroll.
        String display = plain(text);
        boolean bodyChanged = !display.equals(lastDisplay);
        if (bodyChanged) {
            lastDisplay = display;
            body.setText(display);
        }

        boolean wasStreaming = lastStreaming;
        lastStreaming = streaming;
        if (streaming && !wasStreaming) {
            autoFollow = true;
            if (!userToggled) setExpanded(true, true);
        } else if (!streaming && wasStreaming) {
            if (!userToggled) setExpanded(false, true);
        }
        if (streaming && bodyChanged && autoFollow) followLatest();
    }

    public void resetUserToggle() {
        userToggled = false;
        autoFollow = true;
    }

    public boolean isExpanded() {
        return expanded;
    }

    /** Keeps the viewport on the newest line unless the user is reading older lines. */
    private void followLatest() {
        if (!expanded || !autoFollow) return;
        scroll.post(() -> {
            if (!expanded || !autoFollow || touching) return;
            scroll.fullScroll(View.FOCUS_DOWN);
        });
    }

    private boolean onBodyTouch(View v, MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                stopWatchingParentFling();
                recycleVelocityTracker();
                velocityTracker = VelocityTracker.obtain();
                velocityTracker.addMovement(ev);
                activePointerId = ev.getPointerId(0);
                touching = true;
                drivingParent = false;
                scrollRemainder = 0f;
                touchDownY = ev.getY();
                lastTouchY = touchDownY;
                parentScroll = findParentScroll();
                if (canScrollBody()) {
                    // The body is a ScrollView nested in the chat ScrollView; keep the outer
                    // list from stealing the drag so the body scrolls first. At its edges the
                    // body itself drives the chat list (never relying on late interception).
                    ViewParent parent = getParent();
                    if (parent != null) parent.requestDisallowInterceptTouchEvent(true);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                addVelocityMovement(ev);
                return trackBodyDrag(ev);
            case MotionEvent.ACTION_UP:
                addVelocityMovement(ev);
                endGesture(true);
                break;
            case MotionEvent.ACTION_CANCEL:
                addVelocityMovement(ev);
                endGesture(false);
                break;
            default:
                break;
        }
        return false;
    }

    /**
     * Turns the drag into either inner scrolling (left to the nested ScrollView) or, once the
     * body sits on the edge the finger pushes against, into a direct 1:1 scroll of the chat
     * ScrollView above. Everything is measured against the chat list's remaining scroll range:
     * scrolling it past that edge is what visually reads as damping and as bounce-back when the
     * overscroll snaps home, so a boundary is never crossed here. Returns true while the body
     * must not handle the move itself.
     */
    private boolean trackBodyDrag(MotionEvent ev) {
        float y = ev.getY();
        // Half a touch slop so the transition feels immediate instead of "sticky" (damped).
        float threshold = touchSlop * 0.5f;

        if (!drivingParent) {
            if (!canScrollBody()) {
                // Nothing scrolls inside: the chat list handles this drag natively.
                lastTouchY = y;
                return false;
            }
            float dy = y - touchDownY;
            if (dy > threshold && atBodyTop() && parentRemaining(-1) > 0) {
                startDriving(1, y);
            } else if (dy < -threshold && atBodyBottom() && parentRemaining(1) > 0) {
                startDriving(-1, y);
            } else {
                // The nested ScrollView consumes this move and scrolls the body itself.
                lastTouchY = y;
                return false;
            }
        } else if ((y - touchDownY) * driveFingerDirection < -threshold) {
            // Finger reversed: hand the drag back to the body, which can scroll that way again.
            stopDriving(y);
            return false;
        }

        // Feed the chat list 1:1, clamped to what it can still scroll; never over-scroll it.
        float delta = lastTouchY - y + scrollRemainder;
        lastTouchY = y;
        int direction = delta > 0 ? 1 : (delta < 0 ? -1 : 0);
        if (direction != 0) {
            int remaining = parentRemaining(direction);
            if (remaining <= 0) {
                // Chat list is at its boundary: no scroll at all, give the event back intact.
                stopDriving(y);
                return false;
            }
            int scrollBy = (int) delta;
            int clamped = Math.max(-remaining, Math.min(remaining, scrollBy));
            scrollRemainder = delta - scrollBy;
            if (clamped != 0 && parentScroll != null) parentScroll.scrollBy(0, clamped);
        } else {
            scrollRemainder = 0f;
        }
        return true;
    }

    /** Starts hand-driving the chat list; direction is the finger's, y the current position. */
    private void startDriving(int fingerDirection, float y) {
        drivingParent = true;
        driveFingerDirection = fingerDirection;
        scrollRemainder = 0f;
        touchDownY = y;   // reversal is measured from the edge, not from the gesture start
    }

    /** Leaves the hand-drive mode and re-baselines so a further reversal is measured here. */
    private void stopDriving(float y) {
        drivingParent = false;
        scrollRemainder = 0f;
        touchDownY = y;
        lastTouchY = y;
    }

    /**
     * Resets the gesture state. A gesture that hand-drove the chat list hands the tracker's
     * velocity to it as a fling, but only when the fling direction still has scroll range left;
     * a watcher then stops that inertia exactly on the boundary. CANCEL only resets.
     */
    private void endGesture(boolean allowFling) {
        boolean wasDriving = drivingParent;
        touching = false;
        drivingParent = false;
        scrollRemainder = 0f;
        if (allowFling && wasDriving && parentScroll != null && velocityTracker != null) {
            velocityTracker.computeCurrentVelocity(1000, maxFlingVelocity);
            // Positive when the chat list should still move towards newer content.
            float scrollVelocity = -velocityTracker.getYVelocity(activePointerId);
            int direction = scrollVelocity >= 0 ? 1 : -1;
            if (Math.abs(scrollVelocity) > minFlingVelocity && parentRemaining(direction) > 0) {
                int velocity = (int) Math.max(-maxFlingVelocity, Math.min(maxFlingVelocity, scrollVelocity));
                if (velocity != 0) {
                    parentScroll.fling(velocity);
                    watchParentFling(direction);
                }
            }
        }
        recycleVelocityTracker();
        scroll.post(() -> {
            if (touching) return;
            if (!autoFollow && isAtBottom()) autoFollow = true;
            if (autoFollow) followLatest();
        });
    }

    private void addVelocityMovement(MotionEvent ev) {
        if (velocityTracker != null) velocityTracker.addMovement(ev);
    }

    private void recycleVelocityTracker() {
        if (velocityTracker != null) {
            velocityTracker.recycle();
            velocityTracker = null;
        }
    }

    /**
     * Watches a hand-started chat-list fling frame by frame and stops it the moment the list
     * reaches its boundary, so the inertia can never stretch past it and spring back. Also
     * stops once the fling has come to rest by itself.
     */
    private void watchParentFling(int direction) {
        if (parentScroll == null) return;
        flingWatchDirection = direction;
        watchingParentFling = true;
        lastWatchedScrollY = Integer.MIN_VALUE;
        flingStallFrames = 0;
        parentScroll.postOnAnimation(parentFlingWatcher);
    }

    private final Runnable parentFlingWatcher = new Runnable() {
        @Override
        public void run() {
            if (!watchingParentFling || parentScroll == null) return;
            int scrollY = parentScroll.getScrollY();
            if (parentRemaining(flingWatchDirection) <= 0) {
                // Boundary reached: cancel the remaining inertia without moving any further, so
                // it can never stretch past the edge and spring back. ScrollView.scrollTo()
                // clamps, so the position is already inside the range at this point.
                parentScroll.fling(0);
                stopWatchingParentFling();
                return;
            }
            if (scrollY == lastWatchedScrollY) {
                if (++flingStallFrames > 2) {
                    stopWatchingParentFling();
                    return;
                }
            } else {
                flingStallFrames = 0;
                lastWatchedScrollY = scrollY;
            }
            parentScroll.postOnAnimation(this);
        }
    };

    private void stopWatchingParentFling() {
        watchingParentFling = false;
        if (parentScroll != null) parentScroll.removeCallbacks(parentFlingWatcher);
    }

    /** Nearest ScrollView above the thinking panel: the chat list edge drags are handed to. */
    private ScrollView findParentScroll() {
        for (ViewParent parent = getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof ScrollView) return (ScrollView) parent;
        }
        return null;
    }

    private boolean canScrollBody() {
        return scroll.canScrollVertically(-1) || scroll.canScrollVertically(1);
    }

    /** True when the body cannot show any earlier reasoning. */
    private boolean atBodyTop() {
        return !scroll.canScrollVertically(-1);
    }

    /** True when the body cannot show any newer reasoning. */
    private boolean atBodyBottom() {
        return !scroll.canScrollVertically(1);
    }

    /** Total distance the chat ScrollView can scroll (0 when its content already fits). */
    private int parentScrollRange() {
        if (parentScroll == null) return 0;
        View child = parentScroll.getChildAt(0);
        if (child == null) return 0;
        return Math.max(0, child.getHeight() - parentScroll.getHeight());
    }

    /**
     * Distance the chat ScrollView can still scroll in that direction: negative means towards
     * older content, positive towards newer content. Never negative, so callers can clamp.
     */
    private int parentRemaining(int direction) {
        if (parentScroll == null) return 0;
        int range = parentScrollRange();
        if (range <= 0) return 0;
        int scrollY = Math.max(0, Math.min(range, parentScroll.getScrollY()));
        return direction < 0 ? scrollY : range - scrollY;
    }

    private boolean isAtBottom() {
        View child = scroll.getChildAt(0);
        if (child == null) return true;
        int max = child.getMeasuredHeight() - scroll.getHeight();
        if (max <= 0) return true;
        return scroll.getScrollY() >= max - bottomSlack;
    }

    private void setExpanded(boolean value, boolean animate) {
        boolean changed = expanded != value;
        expanded = value;
        if (value) {
            bodyWrap.setVisibility(VISIBLE);
            // Re-opening starts from the first line unless we are following a live stream.
            scroll.scrollTo(0, 0);
            if (animate && changed) {
                bodyWrap.animate().cancel();
                bodyWrap.setAlpha(0f);
                bodyWrap.animate().alpha(1f).setDuration(160).start();
            }
            if (lastStreaming && autoFollow) followLatest();
        } else {
            bodyWrap.setVisibility(GONE);
        }
        chevron.setRotation(value ? 180 : 0);
    }

    private static String plain(String s) {
        String out = s.replace("**", "").replace("`", "");
        out = out.replaceAll("(?m)^#{1,6}\\s*", "");
        out = out.replaceAll("(?m)^>\\s?", "");
        return out.trim();
    }
}