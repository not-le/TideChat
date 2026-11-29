package com.tidechat.app;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 会话内查找条：顶栏下方的一条横条，输入关键词、显示「当前/总数」并支持上一处/下一处跳转。
 *
 * <p>自包含组件：颜色全部取自 {@link Palette}，图标用 {@link IconView}，不依赖布局 XML 与资源文件。
 * 命中项的计算与滚动由外部负责——本组件只负责收集关键词与维护序号，并通过 {@link Listener}
 * 回调出来；外部算好命中数后调用 {@link #setMatches(int)} 回填。
 *
 * <p>典型接线（加进 MainActivity 的 content 纵向容器、紧贴顶栏下方）：
 * <pre>
 * findBar = new ChatFindBar(this, p);
 * content.addView(findBar, 1, new LinearLayout.LayoutParams(MATCH_PARENT, 0));
 * findBar.setListener(...);
 * </pre>
 * 初始高度 0 且 GONE，调用 {@link #show()} 时用简单高度动画展开；{@link #hide()} 收起。
 */
public class ChatFindBar extends FrameLayout {
    /** 外部回调。 */
    public interface Listener {
        /** 关闭查找条（点关闭按钮，或键盘弹出时按返回键）。 */
        void onClose();

        /** 跳到第 index 个命中项（0 起），由外部滚动到对应消息。 */
        void onJump(int index);

        /** 关键词变化（输入防抖 150ms；编程式 {@link #setQuery(String)} 立即回调）。 */
        default void onQueryChanged(String q) {}
    }

    /** 整条高度（含底部 1dp 分隔线）。 */
    private static final int BAR_HEIGHT_DP = 52;
    /** 输入防抖时长。 */
    private static final long DEBOUNCE_MS = 150L;
    /** 展开/收起动画时长。 */
    private static final long ANIM_MS = 160L;

    private final Context c;
    private final Palette p;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private final LinearLayout row;
    private final EditText input;
    private final TextView countLabel;

    private Listener listener;
    /** 当前命中序号（0 起）。 */
    private int index;
    /** 命中总数，由外部 {@link #setMatches(int)} 回填。 */
    private int count;
    /** show() 之后为 true，hide() 之后为 false。 */
    private boolean open;
    /** setQuery 写文字期间抑制 TextWatcher，避免重复派发。 */
    private boolean programmatic;
    private ValueAnimator heightAnimator;

    /** 输入防抖任务：150ms 没有新输入才通知外部重算命中。 */
    private final Runnable queryDebounce = () -> {
        if (listener != null) listener.onQueryChanged(getQuery());
    };

    public ChatFindBar(Context context, Palette palette) {
        super(context);
        c = context;
        p = palette;
        setVisibility(GONE);
        setBackgroundColor(p.surfaceAlt);

        // 内容行：搜索图标 + 无边框输入框 + 计数 + 上一处/下一处/关闭。
        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 4), 0);

        IconView searchIcon = new IconView(c).glyph(IconView.Glyph.SEARCH).color(p.text3);
        row.addView(searchIcon, new LinearLayout.LayoutParams(Ui.dp(c, 17), Ui.dp(c, 17)));

        input = new FindEditText(c);
        input.setBackground(null);
        input.setHint("在对话中查找");
        input.setHintTextColor(p.text3);
        input.setTextColor(p.text);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, Ui.textSize(c, 14.5f));
        input.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        input.setSingleLine(true);
        input.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        input.setIncludeFontPadding(false);
        input.setPadding(0, 0, 0, 0);
        input.setMinHeight(0);
        input.setMinWidth(0);
        input.setVerticalScrollBarEnabled(false);
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f);
        inputLp.leftMargin = Ui.dp(c, 8);
        inputLp.rightMargin = Ui.dp(c, 6);
        row.addView(input, inputLp);

        countLabel = Ui.text(c, "0/0", 12.5f, p.text3, false);
        countLabel.setGravity(Gravity.CENTER);
        countLabel.setSingleLine(true);
        countLabel.setMinWidth(Ui.dp(c, 40));
        LinearLayout.LayoutParams countLp = new LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        countLp.rightMargin = Ui.dp(c, 2);
        row.addView(countLabel, countLp);

        // 上一处：右箭头旋转 180°，凑成「左箭头」。
        IconButton prev = new IconButton(c, IconView.Glyph.CHEVRON_RIGHT, 34, p.text3);
        prev.setIconSize(17);
        prev.icon().setRotation(180f);
        prev.setContentDescription("上一处");
        prev.setOnClickListener(v -> jump(-1));
        row.addView(prev, new LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34)));

        IconButton next = new IconButton(c, IconView.Glyph.CHEVRON_RIGHT, 34, p.text3);
        next.setIconSize(17);
        next.setContentDescription("下一处");
        next.setOnClickListener(v -> jump(1));
        row.addView(next, new LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34)));

        IconButton close = new IconButton(c, IconView.Glyph.CLOSE, 34, p.text3);
        close.setIconSize(16);
        close.setContentDescription("关闭查找");
        close.setOnClickListener(v -> closeBar());
        row.addView(close, new LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34)));

        addView(row, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // 底部 1dp 分隔线，压在内容行之上。
        View divider = new View(c);
        divider.setBackgroundColor(p.divider);
        addView(divider, new FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(c, 1)), Gravity.BOTTOM));

        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {}

            @Override
            public void afterTextChanged(Editable s) {
                if (programmatic) return;
                // 关键词一变旧命中立即作废：序号、计数先归零，等外部重新 setMatches 回填。
                index = 0;
                count = 0;
                updateCountLabel();
                handler.removeCallbacks(queryDebounce);
                handler.postDelayed(queryDebounce, DEBOUNCE_MS);
            }
        });

        // 软键盘「搜索」键 / 回车：跳到下一个命中项。
        input.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = actionId == EditorInfo.IME_ACTION_SEARCH
                    || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_GO
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_DOWN);
            if (enter) {
                jump(1);
                return true;
            }
            return false;
        });
        // 物理键盘回车（部分输入法不派发 IME action）。
        input.setOnKeyListener((v, keyCode, event) -> {
            if (keyCode == KeyEvent.KEYCODE_ENTER && event.getAction() == KeyEvent.ACTION_DOWN) {
                jump(1);
                return true;
            }
            return false;
        });
    }

    public void setListener(Listener l) {
        this.listener = l;
    }

    /** 以编程方式设置关键词并刷新（不再等 150ms 防抖，立即回调 onQueryChanged）。 */
    public void setQuery(String q) {
        String value = q == null ? "" : q;
        programmatic = true;
        input.setText(value);
        input.setSelection(input.getText().length());
        programmatic = false;
        handler.removeCallbacks(queryDebounce);
        index = 0;
        count = 0;
        updateCountLabel();
        if (listener != null) listener.onQueryChanged(value);
    }

    public String getQuery() {
        return input.getText().toString();
    }

    /** 外部算好命中数后回填；当前序号越界时夹到 0..count-1。 */
    public void setMatches(int count) {
        this.count = Math.max(0, count);
        if (this.count == 0) {
            index = 0;
        } else {
            if (index < 0) index = 0;
            if (index > this.count - 1) index = this.count - 1;
        }
        updateCountLabel();
    }

    public int getIndex() {
        return index;
    }

    /** 展开查找条：高度从 0 动画到 52dp，展开后聚焦输入框并弹出键盘。 */
    public void show() {
        if (open) {
            focusInput();
            return;
        }
        open = true;
        setVisibility(VISIBLE);
        animateHeightTo(Ui.dp(c, BAR_HEIGHT_DP), null);
        // 等这一帧布局完成再请求焦点，避免动画期间焦点被顶掉。
        post(this::focusInput);
    }

    /** 收起查找条：先收键盘、清焦点，再把高度动画到 0 并置为 GONE。 */
    public void hide() {
        handler.removeCallbacks(queryDebounce);
        Ui.hideKeyboard(input);
        input.clearFocus();
        if (!open) {
            setVisibility(GONE);
            return;
        }
        open = false;
        if (getLayoutParams() == null) {
            setVisibility(GONE);
            return;
        }
        animateHeightTo(0, () -> {
            if (!open) setVisibility(GONE);
        });
    }

    public boolean isOpen() {
        return open;
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        // 避免 Handler 与动画在视图销毁后继续持有引用。
        handler.removeCallbacks(queryDebounce);
        cancelHeightAnim();
    }

    private void closeBar() {
        hide();
        if (listener != null) listener.onClose();
    }

    private void focusInput() {
        if (!open) return;
        input.requestFocus();
        Ui.showKeyboard(input);
    }

    /**
     * 上一处 / 下一处：按需求里的取模公式滚动序号，命中数为 0 时停留在 0 且不派发无意义的跳转。
     */
    private void jump(int delta) {
        int denom = Math.max(count, 1);
        index = ((index + delta) % denom + denom) % denom;
        updateCountLabel();
        if (count > 0 && listener != null) listener.onJump(index);
    }

    private void updateCountLabel() {
        if (count <= 0) {
            countLabel.setText("0/0");
        } else {
            countLabel.setText((index + 1) + "/" + count);
        }
    }

    /**
     * 把自身 layoutParams 的高度动画到目标值。父容器已给固定高度等拿不到 LayoutParams 的情况
     * 直接跳过动画（只靠 show/hide 的可见性切换）。
     */
    private void animateHeightTo(final int target, final Runnable end) {
        final ViewGroup.LayoutParams raw = getLayoutParams();
        if (raw == null) {
            if (end != null) end.run();
            return;
        }
        cancelHeightAnim();
        int from = raw.height > 0 ? raw.height : 0;
        if (from == target) {
            if (end != null) end.run();
            return;
        }
        ValueAnimator animator = ValueAnimator.ofInt(from, target);
        animator.setDuration(ANIM_MS);
        animator.setInterpolator(new DecelerateInterpolator());
        animator.addUpdateListener(a -> {
            ViewGroup.LayoutParams lp = getLayoutParams();
            if (lp == null) return;
            lp.height = (int) a.getAnimatedValue();
            setLayoutParams(lp);
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (heightAnimator == animation) heightAnimator = null;
                if (end != null) end.run();
            }
        });
        heightAnimator = animator;
        animator.start();
    }

    private void cancelHeightAnim() {
        if (heightAnimator != null) {
            heightAnimator.removeAllListeners();
            heightAnimator.cancel();
            heightAnimator = null;
        }
    }

    /**
     * 单行输入框：键盘弹出时按返回键先收查找条，而不是退出页面（onKeyPreIme 能先于
     * Activity 拿到返回键）。同时吞掉 ACTION_UP，避免返回键再被系统处理一次。
     */
    private final class FindEditText extends EditText {
        FindEditText(Context context) {
            super(context);
        }

        @Override
        public boolean onKeyPreIme(int keyCode, KeyEvent event) {
            if (keyCode == KeyEvent.KEYCODE_BACK) {
                if (event.getAction() == KeyEvent.ACTION_UP) closeBar();
                return true;
            }
            return super.onKeyPreIme(keyCode, event);
        }
    }
}