package com.tidechat.app;

import android.content.Context;
import android.text.Editable;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.style.StyleSpan;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Slide-in conversation drawer, styled after the official app. */
public class DrawerPanel extends FrameLayout {
    public interface Listener {
        void onOpen(Conversation c);
        void onLongPress(Conversation c);
        void onSettings();
    }

    private final Context c;
    private final Palette p;
    private final Listener listener;
    private final View scrim;
    private final LinearLayout panel;
    private final LinearLayout list;
    private final EditText search;
    private final TextView empty;
    private final TextView userSub;
    private final TextView userName;
    private List<Conversation> data = new ArrayList<>();
    private String currentId = "";
    private boolean open;
    private boolean apiReady;
    /** 停靠模式（平板双栏）：面板常驻左侧、遮罩隐藏，开合/拖拽 API 全部退化为维持展开态。 */
    private boolean docked;

    /** 内部会话列表的滚动容器，拖拽期间要禁止它（及其子 View）抢横向手势。 */
    private final ScrollView scrollView;
    /** 面板宽度（px）：构造时按现有规则算好，布局完成后以 getWidth() 为准。 */
    private int panelWidth;
    /** 当前展开进度 0..1（0=完全收起，1=完全展开），open()/close()/拖拽都会更新它。 */
    private float progress;
    /** 是否正处于手指拖拽中；true 时禁止使用属性动画（跟手阶段直接 setX/setAlpha）。 */
    private boolean dragging;

    /** 遮罩 View 的满 alpha：颜色本身已带 alpha（浅色 0x66 / 深色 0x99），View alpha 拉到 1 即现有遮罩效果。 */
    private static final float SCRIM_MAX_ALPHA = 1f;
    /** 甩手判定的速度阈值，单位 px/s。 */
    private static final float FLING_VELOCITY = 800f;
    /** 松手结算动画时长（ms）。 */
    private static final long SETTLE_DURATION = 200L;
    /** 覆盖模式：面板最多 340dp，且不超过屏幕宽 88%。 */
    private static final int OVERLAY_MAX_DP = 340;
    private static final float OVERLAY_SCREEN_RATIO = 0.88f;
    /** 停靠模式（双栏左栏）：面板最多 320dp，且不超过屏幕宽 30%。 */
    private static final int DOCKED_MAX_DP = 320;
    private static final float DOCKED_SCREEN_RATIO = 0.3f;

    public DrawerPanel(Context context, Palette palette, Listener listener) {
        super(context);
        c = context;
        p = palette;
        this.listener = listener;
        setVisibility(GONE);

        scrim = new View(c);
        scrim.setBackgroundColor(p.scrim);
        scrim.setOnClickListener(v -> close());
        addView(scrim, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        int width = overlayWidthPx();
        panelWidth = width;
        panel = new LinearLayout(c);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(p.surface);
        panel.setElevation(Ui.dp(c, 16));
        addView(panel, new FrameLayout.LayoutParams(width, LayoutParams.MATCH_PARENT));

        LinearLayout topBox = new LinearLayout(c);
        topBox.setOrientation(LinearLayout.VERTICAL);
        topBox.setPadding(Ui.dp(c, 16), Ui.dp(c, 14), Ui.dp(c, 16), Ui.dp(c, 8));
        panel.addView(topBox, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

        FrameLayout searchBox = new FrameLayout(c);
        searchBox.setBackground(Ui.bg(p.surfaceAlt, 22, c));
        topBox.addView(searchBox, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(c, 44)));
        IconView searchIcon = new IconView(c).glyph(IconView.Glyph.SEARCH).color(p.text3);
        FrameLayout.LayoutParams silp = new FrameLayout.LayoutParams(Ui.dp(c, 17), Ui.dp(c, 17), Gravity.START | Gravity.CENTER_VERTICAL);
        silp.leftMargin = Ui.dp(c, 15);
        searchBox.addView(searchIcon, silp);
        search = new EditText(c);
        search.setBackground(null);
        search.setHint(R.string.search_chats);
        search.setHintTextColor(p.text3);
        search.setTextColor(p.text);
        search.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f);
        search.setSingleLine(true);
        search.setPadding(Ui.dp(c, 42), 0, Ui.dp(c, 12), 0);
        search.setGravity(Gravity.CENTER_VERTICAL);
        searchBox.addView(search, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                rebuildList();
            }

            @Override
            public void afterTextChanged(Editable s) {}
        });

        scrollView = new ScrollView(c);
        scrollView.setVerticalScrollBarEnabled(false);
        scrollView.setOverScrollMode(OVER_SCROLL_NEVER);
        LinearLayout content = new LinearLayout(c);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(Ui.dp(c, 12), 0, Ui.dp(c, 12), Ui.dp(c, 12));
        list = new LinearLayout(c);
        list.setOrientation(LinearLayout.VERTICAL);
        content.addView(list, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        empty = Ui.text(c, "还没有对话\n在下方输入框中开始聊天吧", 13, p.text3, false);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(0, Ui.dp(c, 40), 0, 0);
        empty.setVisibility(GONE);
        content.addView(empty, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        scrollView.addView(content);
        panel.addView(scrollView, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        View divider = new View(c);
        divider.setBackgroundColor(p.divider);
        panel.addView(divider, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(c, 0.6f))));

        LinearLayout user = new LinearLayout(c);
        user.setOrientation(LinearLayout.HORIZONTAL);
        user.setGravity(Gravity.CENTER_VERTICAL);
        user.setPadding(Ui.dp(c, 18), Ui.dp(c, 12), Ui.dp(c, 14), Ui.dp(c, 14));
        user.setClickable(true);
        user.setOnClickListener(v -> {
            if (listener != null) listener.onSettings();
            close();
        });
        FrameLayout avatar = new FrameLayout(c);
        avatar.setBackground(Ui.bg(p.accentSoft, 999, c));
        TextView initial = Ui.text(c, "我", 14, p.accent, true);
        initial.setGravity(Gravity.CENTER);
        avatar.addView(initial, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        user.addView(avatar, new LinearLayout.LayoutParams(Ui.dp(c, 34), Ui.dp(c, 34)));
        LinearLayout nameBox = new LinearLayout(c);
        nameBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        nlp.leftMargin = Ui.dp(c, 10);
        user.addView(nameBox, nlp);
        userName = Ui.text(c, "我", 15, p.text, true);
        nameBox.addView(userName);
        userSub = Ui.text(c, "DeepSeek API", 11, p.text3, false);
        userSub.setPadding(0, Ui.dp(c, 2), 0, 0);
        nameBox.addView(userSub);
        IconView gear = new IconView(c).glyph(IconView.Glyph.SETTINGS).color(p.text3);
        user.addView(gear, new LinearLayout.LayoutParams(Ui.dp(c, 18), Ui.dp(c, 18)));
        panel.addView(user, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
    }

    public void setInsets(int top, int bottom) {
        panel.setPadding(0, top, 0, bottom);
    }

    // ------------------------------------------------------------------
    // 停靠模式（平板双栏）：面板常驻、遮罩隐藏，open/close/拖拽 API 全部 no-op
    // ------------------------------------------------------------------

    /**
     * 停靠/取消停靠。docked=true 时面板强制完全展开、遮罩永久隐藏且不拦截触摸，
     * 宽度按 min(320dp, 屏幕宽 30%) 计算；docked=false 时恢复原覆盖式抽屉行为。
     */
    public void setDocked(boolean docked) {
        if (this.docked == docked) {
            if (docked) applyDockedVisual();
            return;
        }
        this.docked = docked;
        dragging = false;
        panel.animate().cancel();
        scrim.animate().cancel();
        disallowChildIntercept(panel, false);
        if (docked) {
            panelWidth = dockedWidthPx();
            setPanelLayoutWidth(LayoutParams.MATCH_PARENT);
            panel.setElevation(0);
            applyDockedVisual();
        } else {
            open = false;
            progress = 0f;
            panelWidth = overlayWidthPx();
            setPanelLayoutWidth(panelWidth);
            panel.setElevation(Ui.dp(c, 16));
            panel.setTranslationX(-panelWidth);
            panel.setVisibility(INVISIBLE);
            panel.setClickable(false);
            scrim.setVisibility(VISIBLE);
            scrim.setClickable(true);
            scrim.setFocusable(false);
            scrim.setAlpha(0f);
            setVisibility(GONE);
        }
        requestLayout();
    }

    public boolean isDocked() {
        return docked;
    }

    /** 停靠模式左栏宽度：min(320dp, 屏幕宽 30%)。 */
    public int dockedWidthPx() {
        return Math.max(1, Math.min(Ui.dp(c, DOCKED_MAX_DP),
                (int) (Ui.screenWidth(c) * DOCKED_SCREEN_RATIO)));
    }

    /** 把面板对齐到"完全展开、遮罩隐藏"的停靠态（不播动画）。 */
    private void applyDockedVisual() {
        dragging = false;
        open = true;
        progress = 1f;
        setVisibility(VISIBLE);
        panel.setVisibility(VISIBLE);
        panel.setClickable(true);
        panel.setTranslationX(0f);
        scrim.setVisibility(GONE);
        scrim.setClickable(false);
        scrim.setFocusable(false);
        scrim.setAlpha(0f);
        requestLayout();
    }

    private void setPanelLayoutWidth(int width) {
        ViewGroup.LayoutParams raw = panel.getLayoutParams();
        if (raw != null) {
            raw.width = width;
            panel.setLayoutParams(raw);
        }
    }

    /** 覆盖模式面板宽度：min(340dp, 屏幕宽 88%)。 */
    private int overlayWidthPx() {
        return Math.min(Ui.dp(c, OVERLAY_MAX_DP), Math.round(Ui.screenWidth(c) * OVERLAY_SCREEN_RATIO));
    }

    public void setData(List<Conversation> conversations, String currentConversationId, String nickname, boolean apiReady) {
        data = conversations == null ? new ArrayList<>() : conversations;
        currentId = currentConversationId == null ? "" : currentConversationId;
        this.apiReady = apiReady;
        userName.setText(TextUtils.isEmpty(nickname) ? "我" : nickname);
        userSub.setText(apiReady ? "DeepSeek API · 已连接" : "尚未配置 API Key");
        rebuildList();
    }

    /** Shows the account balance on the footer row (empty text restores the default label). */
    public void setBalanceText(String balanceText) {
        if (userSub == null) return;
        if (TextUtils.isEmpty(balanceText)) {
            userSub.setText(apiReady ? "DeepSeek API · 已连接" : "尚未配置 API Key");
        } else {
            userSub.setText("DeepSeek API · " + balanceText + " · 已连接");
        }
    }

    private void rebuildList() {
        list.removeAllViews();
        String query = search.getText().toString().trim().toLowerCase();
        List<Conversation> filtered = new ArrayList<>();
        Map<String, String> snippets = new LinkedHashMap<>();
        for (Conversation conv : data) {
            if (query.isEmpty()) {
                filtered.add(conv);
                continue;
            }
            boolean match = conv.title != null && conv.title.toLowerCase().contains(query);
            if (!match) {
                String hit = findSnippet(conv, query);
                if (hit != null) {
                    match = true;
                    snippets.put(conv.id, hit);
                }
            }
            if (match) filtered.add(conv);
        }
        empty.setVisibility(filtered.isEmpty() ? VISIBLE : GONE);
        if (filtered.isEmpty()) {
            empty.setText(query.isEmpty() ? "还没有对话" : "没有找到匹配的对话");
        }
        String lastGroup = null;
        for (Conversation conv : filtered) {
            String group = conv.pinned ? "置顶" : Store.groupLabel(conv.updatedAt);
            if (!group.equals(lastGroup)) {
                TextView header = Ui.text(c, group, 12, p.text3, false);
                header.setPadding(Ui.dp(c, 8), Ui.dp(c, 14), Ui.dp(c, 8), Ui.dp(c, 6));
                list.addView(header);
                lastGroup = group;
            }
            boolean selected = conv.id.equals(currentId);
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 10), Ui.dp(c, 6));
            row.setBackground(Ui.rippleBg(c, selected ? p.accentSoft : 0x00000000, 10, Ui.alpha(p.accent, 0.08f)));

            LinearLayout topLine = new LinearLayout(c);
            topLine.setOrientation(LinearLayout.HORIZONTAL);
            topLine.setGravity(Gravity.CENTER_VERTICAL);
            topLine.setMinimumHeight(Ui.dp(c, 32));

            TextView title = Ui.text(c, conv.title, 15, selected ? p.accent : p.text, selected);
            title.setSingleLine(true);
            title.setEllipsize(TextUtils.TruncateAt.END);
            topLine.addView(title, new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1));

            if (conv.pinned) {
                IconView pin = new IconView(c).glyph(IconView.Glyph.PIN).color(p.accent);
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Ui.dp(c, 14), Ui.dp(c, 14));
                plp.leftMargin = Ui.dp(c, 6);
                topLine.addView(pin, plp);
            }
            row.addView(topLine, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));

            String snippet = snippets.get(conv.id);
            if (snippet != null && !snippet.isEmpty()) {
                TextView hit = Ui.label(c, "", 12, p.text3);
                hit.setText(highlight(snippet, query));
                hit.setSingleLine(true);
                hit.setEllipsize(TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                hlp.topMargin = Ui.dp(c, 2);
                row.addView(hit, hlp);
            } else if (query.isEmpty() && conv.messages != null && !conv.messages.isEmpty()) {
                TextView meta = Ui.label(c, conv.messages.size() + " 条消息", 11, p.text3);
                meta.setSingleLine(true);
                LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
                hlp.topMargin = Ui.dp(c, 1);
                row.addView(meta, hlp);
            }

            final float[] rowDownX = new float[1];
            final boolean[] rowMoved = new boolean[1];
            row.setOnTouchListener((v, e) -> {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        rowDownX[0] = e.getX();
                        rowMoved[0] = false;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        // 横向滑动不算长按/点击（避免右滑抽屉时弹出对话菜单）
                        if (Math.abs(e.getX() - rowDownX[0]) > Ui.dp(c, 10)) {
                            rowMoved[0] = true;
                            v.cancelLongPress();
                        }
                        break;
                    default:
                        break;
                }
                return false;
            });
            row.setOnClickListener(v -> {
                if (dragging || rowMoved[0]) return; // 正在跟手拖拽抽屉，不要把滑动误判成点击
                close();
                if (listener != null) listener.onOpen(conv);
            });
            row.setOnLongClickListener(v -> {
                if (dragging || rowMoved[0]) return true; // 拖拽/横向滑动时抑制长按菜单
                if (listener != null) listener.onLongPress(conv);
                return true;
            });
            list.addView(row, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        }
    }

    /** 把片段里命中的关键词加粗（大小写不敏感，命中多处以第一处为准）。 */
    private CharSequence highlight(String snippet, String query) {
        if (query == null || query.isEmpty()) return snippet;
        String lower = snippet.toLowerCase(java.util.Locale.ROOT);
        int idx = lower.indexOf(query);
        if (idx < 0) return snippet;
        SpannableString sp = new SpannableString(snippet);
        sp.setSpan(new StyleSpan(Typeface.BOLD), idx, Math.min(snippet.length(), idx + query.length()),
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
        return sp;
    }

    /** 返回会话里第一条命中关键词的消息片段（前后各取一段，最多 60 字），没有命中返回 null。 */
    private String findSnippet(Conversation conv, String query) {
        if (conv.messages == null) return null;
        for (Message m : conv.messages) {
            if (m.content == null) continue;
            int idx = m.content.toLowerCase().indexOf(query);
            if (idx < 0) continue;
            int start = Math.max(0, idx - 18);
            int end = Math.min(m.content.length(), idx + query.length() + 40);
            String s = m.content.substring(start, end).replace('\n', ' ').trim();
            if (start > 0) s = "…" + s;
            if (end < m.content.length()) s = s + "…";
            return s;
        }
        return null;
    }

    // ------------------------------------------------------------------
    // 跟手拖拽 API（由外部手势分发逻辑调用，当前只支持从左边缘向右拉出）
    // ------------------------------------------------------------------

    /** 手指开始拖动抽屉（fromRight=false 表示从左边缘向右拉出；当前只支持这个方向）。 */
    public void beginDrag() {
        if (docked) return; // 停靠态常驻展开，不参与拖拽
        dragging = true;
        open = true;
        // 跟手阶段必须停掉 open()/close() 可能还在跑的属性动画，否则 setTranslationX 会被动画覆盖
        panel.animate().cancel();
        scrim.animate().cancel();
        // 先把视觉状态对齐当前进度，避免从收起状态开始拖动时闪一帧"完全展开"
        int width = getPanelWidth();
        panel.setTranslationX(-width * (1f - progress));
        scrim.setAlpha(SCRIM_MAX_ALPHA * progress);
        setVisibility(VISIBLE);
        panel.setVisibility(VISIBLE);
        // 拖动期间不让抽屉内部列表（ScrollView、搜索框等）抢走横向手势
        disallowChildIntercept(panel, true);
    }

    /** 按进度拖动：fraction 0=完全收起，1=完全展开（内部直接 setTranslationX/setAlpha，不走动画）。 */
    public void dragTo(float fraction) {
        if (docked) return; // 停靠态常驻展开，不参与拖拽
        float f = Math.max(0f, Math.min(1f, fraction));
        progress = f;
        int width = getPanelWidth();
        // 面板：-panelWidth（收起） → 0（展开）
        panel.setTranslationX(-width * (1f - f));
        // 遮罩：0 → 现有遮罩 alpha（颜色自带 alpha，View alpha 拉满即现有遮罩效果）
        scrim.setAlpha(SCRIM_MAX_ALPHA * f);
        if (f > 0f) {
            open = true;
            setVisibility(VISIBLE);
            panel.setVisibility(VISIBLE);
        } else {
            // 完全收起时面板不可见、不可点击，避免挡住下层内容
            panel.setVisibility(INVISIBLE);
            panel.setClickable(false);
            if (!dragging) {
                open = false;
                setVisibility(GONE);
            }
        }
    }

    /** 松手结算：按当前位置与速度决定展开或收起（带 200ms 动画）。 */
    public void endDrag(float velocityX) {
        if (docked) return; // 停靠态常驻展开，不参与拖拽
        dragging = false;
        float f = progress;
        boolean targetOpen;
        if (Math.abs(velocityX) > FLING_VELOCITY) {
            // 向右甩（velocityX>0）= 展开方向；只有与当前进度一致（已拉开/未完全展开）才按甩手方向结算
            boolean towardOpen = velocityX > 0f;
            boolean consistent = towardOpen ? f > 0f : f < 1f;
            targetOpen = consistent ? towardOpen : f >= 0.5f;
        } else {
            // 无甩手：按位置结算，移动超过面板宽度的一半（fraction 0.5）即展开
            targetOpen = f >= 0.5f;
        }
        settle(targetOpen);
    }

    /** 当前进度 0..1。停靠模式恒为 1。 */
    public float dragProgress() {
        return docked ? 1f : progress;
    }

    public void open() {
        if (docked) {
            applyDockedVisual();
            return;
        }
        if (open && progress >= 1f && !dragging && getVisibility() == VISIBLE) return;
        dragging = false;
        open = true;
        progress = 1f;
        setVisibility(VISIBLE);
        panel.setVisibility(VISIBLE);
        disallowChildIntercept(panel, false);
        panel.post(() -> {
            // 若这期间已被 close()/settle() 接管，就不要再把收起动画拉回展开
            if (!open) return;
            int width = getPanelWidth();
            panel.animate().cancel();
            scrim.animate().cancel();
            panel.setTranslationX(-width);
            scrim.setAlpha(0f);
            panel.animate().translationX(0f).setDuration(240).setInterpolator(new DecelerateInterpolator()).start();
            scrim.animate().alpha(SCRIM_MAX_ALPHA).setDuration(200).start();
        });
    }

    public void close() {
        if (docked) return; // 停靠态常驻展开，不允许关闭
        if (!open && progress <= 0f) return;
        dragging = false;
        open = false;
        progress = 0f;
        disallowChildIntercept(panel, false);
        int width = getPanelWidth();
        panel.animate().cancel();
        scrim.animate().cancel();
        panel.setVisibility(VISIBLE);
        panel.animate().translationX(-width).setDuration(SETTLE_DURATION)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    panel.setVisibility(INVISIBLE);
                    panel.setClickable(false);
                    setVisibility(GONE);
                }).start();
        scrim.animate().alpha(0f).setDuration(180).start();
        Ui.hideKeyboard(search);
    }

    public boolean isOpen() {
        // 停靠态不算"打开中的覆盖抽屉"：返回 false，保证返回键等逻辑不会试图关闭左栏
        return !docked && open;
    }

    /** 按 200ms 动画结算到完全展开/收起，并同步进度与可见性。 */
    private void settle(boolean targetOpen) {
        int width = getPanelWidth();
        progress = targetOpen ? 1f : 0f;
        open = targetOpen;
        setVisibility(VISIBLE);
        panel.setVisibility(VISIBLE);
        panel.animate().cancel();
        scrim.animate().cancel();
        panel.animate().translationX(targetOpen ? 0f : -width)
                .setDuration(SETTLE_DURATION)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    disallowChildIntercept(panel, false);
                    if (!targetOpen) {
                        panel.setVisibility(INVISIBLE);
                        panel.setClickable(false);
                        setVisibility(GONE);
                    }
                })
                .start();
        scrim.animate().alpha(targetOpen ? SCRIM_MAX_ALPHA : 0f)
                .setDuration(SETTLE_DURATION)
                .setInterpolator(new DecelerateInterpolator())
                .start();
        if (!targetOpen) Ui.hideKeyboard(search);
    }

    /** 面板宽度：优先布局后的真实宽度，未布局时回退到当前模式的规则宽度。 */
    private int getPanelWidth() {
        if (docked) return dockedWidthPx();
        if (panel.getWidth() > 0) panelWidth = panel.getWidth();
        if (panelWidth <= 0) {
            panelWidth = overlayWidthPx();
        }
        return panelWidth;
    }

    /** 递归让子 View 设置/恢复"禁止父级拦截触摸"，避免拖拽时内部滚动容器抢横向手势。 */
    private void disallowChildIntercept(View v, boolean disallow) {
        if (v == null) return;
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            group.requestDisallowInterceptTouchEvent(disallow);
            for (int i = 0; i < group.getChildCount(); i++) {
                disallowChildIntercept(group.getChildAt(i), disallow);
            }
        } else {
            ViewParent parent = v.getParent();
            if (parent != null) parent.requestDisallowInterceptTouchEvent(disallow);
        }
    }
}
