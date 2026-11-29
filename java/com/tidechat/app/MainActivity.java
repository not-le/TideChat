package com.tidechat.app;

import android.graphics.Bitmap;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.OpenableColumns;
import android.speech.tts.TextToSpeech;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewGroup.LayoutParams;
import android.view.WindowInsets;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class MainActivity extends BaseActivity implements ChatEngine.Listener {
    private static final int REQ_FILE = 41;
    private static final int REQ_SETTINGS = 43;
    private static final int REQ_PHOTO = 44;
    private static final int REQ_GALLERY = 45;
    private static final int REQ_EXPORT_CONV = 46;
    private static final int REQ_RECORD_AUDIO = 47;
    private static final int REQ_NOTIFY = 48;

    private Prefs prefs;
    private Store store;
    private ChatEngine engine;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private FrameLayout root;
    /** 横向容器：双栏时 [左会话栏][1dp 分隔线][右侧 content]；手机时只放 content。 */
    private LinearLayout shell;
    /** 顶栏汉堡按钮，双栏模式下隐藏（会话栏常驻）。 */
    private IconButton menuButton;
    /** 当前已应用的布局模式（true = 平板双栏）。 */
    private boolean twoPaneLayout;
    /** 双栏模式左栏宽度 px；手机模式为 0，用于 columnWidthPx() 计算右侧可用宽度。 */
    private int leftPaneWidthPx;
    /** 最近一次应用布局时的屏幕宽度 px，用于旋转后判断双栏宽度是否需要重排。 */
    private int layoutScreenWidthPx;
    /** 双栏模式下的 1dp 竖直分隔线。 */
    private View columnDivider;
    private LinearLayout content;
    private TextView topTitle;
    private FrameLayout chatArea;
    private ScrollView chatScroll;
    private LinearLayout messagesBox;
    private ChatFindBar findBar;
    private IconButton scrollDownButton;
    private final List<Message> findHits = new ArrayList<>();
    private WelcomeView welcome;
    private ComposerView composer;
    private DrawerPanel drawer;
    private LinearLayout attachBar;
    private TextView attachName;
    private IconView attachIcon;
    private ImageView attachThumb;

    private Conversation current;
    private Conversation pendingExport;
    private VoiceRecorder voiceRecorder;
    private boolean voiceRecording;
    private boolean voicePendingStart;
    /** 正在后台生成回答的会话：切换会话、离开应用都不会打断它。 */
    private Conversation streamConversation;
    private boolean appVisible = true;
    private final Map<String, View> messageViews = new HashMap<>();
    private boolean autoScroll = true;
    private boolean streaming;
    private String pendingSend;
    private String pendingAttachmentName = "";
    private String pendingAttachmentText = "";
    private File pendingImage;
    private File captureFile;
    private int appliedTheme = -1;
    private int appliedFont = -1;
    private TextToSpeech tts;
    private boolean ttsReady;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = new Prefs(this);
        store = Store.get(this);
        store.purgeExpired();
        engine = new ChatEngine(this, prefs, store);
        appliedTheme = prefs.themeMode();
        appliedFont = prefs.fontLevel();
        buildUi();
        initTts();
        refreshDrawer();
        welcome.animateIn();
        if (savedInstanceState != null) {
            String draft = savedInstanceState.getString("draft", "");
            if (!TextUtils.isEmpty(draft)) composer.setText(draft);
            String openId = savedInstanceState.getString("open_id", "");
            if (!TextUtils.isEmpty(openId)) {
                Conversation restored = store.get(openId);
                if (restored != null && !restored.messages.isEmpty()) {
                    openConversation(restored);
                }
            }
        }
        handleOpenIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleOpenIntent(intent);
    }

    /** 点通知回到对应会话。 */
    private void handleOpenIntent(Intent intent) {
        if (intent == null) return;
        String openId = intent.getStringExtra("open_id");
        if (TextUtils.isEmpty(openId)) return;
        intent.removeExtra("open_id");
        Conversation c = store.get(openId);
        if (c != null) {
            openConversation(c);
            Notifier.cancel(this);
        }
    }

    private void buildUi() {
        root = new FrameLayout(this);
        root.setBackgroundColor(p.bg);

        // 双栏/单栏共用同一个 shell；content 始终挂在 shell 上，切换模式时不重建消息区（保留滚动与输入焦点）。
        shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.HORIZONTAL);
        shell.setBackgroundColor(p.bg);
        root.addView(shell, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(p.bg);
        shell.addView(content, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        content.addView(buildTopBar(), new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, Ui.dp(this, 52)));

        findBar = new ChatFindBar(this, p);
        findBar.setListener(new ChatFindBar.Listener() {
            @Override
            public void onClose() {
                findHits.clear();
            }

            @Override
            public void onJump(int index) {
                jumpToFindHit(index);
            }

            @Override
            public void onQueryChanged(String q) {
                searchInConversation(q);
            }
        });
        content.addView(findBar, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0));

        chatArea = new FrameLayout(this);
        content.addView(chatArea, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1));

        chatScroll = new ScrollView(this);
        chatScroll.setFillViewport(false);
        chatScroll.setVerticalScrollBarEnabled(false);
        chatScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        chatScroll.setClipToPadding(false);
        messagesBox = new LinearLayout(this);
        messagesBox.setOrientation(LinearLayout.VERTICAL);
        messagesBox.setPadding(Ui.dp(this, 16), Ui.dp(this, 4), Ui.dp(this, 16), Ui.dp(this, 20));
        ScrollView.LayoutParams mbLp = new ScrollView.LayoutParams(columnWidthPx(), LayoutParams.WRAP_CONTENT);
        mbLp.gravity = Gravity.CENTER_HORIZONTAL;
        chatScroll.addView(messagesBox, mbLp);
        chatArea.addView(chatScroll, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        // 往上翻看历史时出现的「回到底部」浮动按钮
        scrollDownButton = new IconButton(this, IconView.Glyph.CHEVRON_DOWN, 40, p.text);
        scrollDownButton.setIconSize(20);
        scrollDownButton.setBackground(Ui.rippleBg(this, Ui.blend(p.bg, p.surface, 0.85f), 999, Ui.alpha(p.text, 0.08f)));
        scrollDownButton.setVisibility(View.GONE);
        scrollDownButton.setOnClickListener(v -> scrollToBottom(true));
        FrameLayout.LayoutParams sdLp = new FrameLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40));
        sdLp.gravity = Gravity.END | Gravity.BOTTOM;
        sdLp.rightMargin = Ui.dp(this, 18);
        sdLp.bottomMargin = Ui.dp(this, 14);
        chatArea.addView(scrollDownButton, sdLp);
        chatScroll.setVisibility(View.GONE);

        welcome = new WelcomeView(this, p);
        welcome.setOnApiHintClick(v -> showApiKeyDialog());
        chatArea.addView(welcome, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        attachBar = new LinearLayout(this);
        attachBar.setOrientation(LinearLayout.HORIZONTAL);
        attachBar.setGravity(Gravity.CENTER_VERTICAL);
        attachBar.setBackground(Ui.bg(p.surfaceAlt, 12, this));
        attachBar.setPadding(Ui.dp(this, 10), Ui.dp(this, 7), Ui.dp(this, 6), Ui.dp(this, 7));
        LinearLayout.LayoutParams ablp = new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT);
        ablp.leftMargin = Ui.dp(this, 12);
        ablp.rightMargin = Ui.dp(this, 12);
        ablp.bottomMargin = Ui.dp(this, 6);
        content.addView(attachBar, ablp);
        IconView fileIcon = new IconView(this).glyph(IconView.Glyph.FILE).color(p.text2);
        attachIcon = fileIcon;
        attachBar.addView(fileIcon, new LinearLayout.LayoutParams(Ui.dp(this, 16), Ui.dp(this, 16)));
        attachThumb = new ImageView(this);
        attachThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        attachThumb.setBackground(Ui.bg(p.surfaceSunken, 6, this));
        LinearLayout.LayoutParams thp = new LinearLayout.LayoutParams(Ui.dp(this, 30), Ui.dp(this, 30));
        thp.leftMargin = Ui.dp(this, 8);
        thp.rightMargin = Ui.dp(this, 4);
        attachBar.addView(attachThumb, thp);
        attachThumb.setVisibility(View.GONE);
        attachName = Ui.text(this, "", 12.5f, p.text2, false);
        attachName.setSingleLine(true);
        attachName.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        LinearLayout.LayoutParams anlp = new LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1);
        anlp.leftMargin = Ui.dp(this, 8);
        attachBar.addView(attachName, anlp);
        IconButton removeAttach = new IconButton(this, IconView.Glyph.CLOSE, 28, p.text3);
        removeAttach.setIconSize(15);
        removeAttach.setOnClickListener(v -> clearAttachment(true));
        attachBar.addView(removeAttach);
        attachBar.setVisibility(View.GONE);

        composer = new ComposerView(this, p, new ComposerView.Listener() {
            @Override
            public void onSend(String text) {
                sendMessage(text);
            }

            @Override
            public void onStop() {
                stopGeneration();
            }

            @Override
            public void onToggleThinking(boolean on) {
                prefs.setThinking(on);
                if (current != null) current.thinking = on;
            }

            @Override
            public void onToggleSearch(boolean on) {
                prefs.setSearch(on);
                if (current != null) current.search = on;
            }

            @Override
            public void onAttach() {
                showAttachSheet();
            }

            @Override
            public void onPickModel() {
                showModelSheet();
            }

            @Override
            public void onShowSessionStats() {
                UsageSheet.showSession(MainActivity.this, p, modelShortName(prefs.model()),
                        sessionHit, sessionMiss, sessionOut, System.currentTimeMillis(),
                        Account.text(), sessionCount, sessionCost);
            }

            @Override
            public void onHeightChanged() {
                if (autoScroll) scrollToBottom(false);
            }

            @Override
            public void onVoiceStart() {
                startVoiceRecording();
            }

            @Override
            public void onVoiceEnd() {
                stopVoiceRecording(false);
            }

            @Override
            public void onVoiceCancel() {
                stopVoiceRecording(true);
            }
        });
        composer.setThinking(prefs.thinking());
        composer.setSearch(prefs.search());
        composer.setModelName(modelShortName(prefs.model()));
        LinearLayout.LayoutParams composerLp = new LinearLayout.LayoutParams(columnWidthPx(), LayoutParams.WRAP_CONTENT);
        composerLp.gravity = Gravity.CENTER_HORIZONTAL;
        content.addView(composer, composerLp);

        drawer = new DrawerPanel(this, p, new DrawerPanel.Listener() {
            @Override
            public void onOpen(Conversation c) {
                openConversation(c);
            }

            @Override
            public void onLongPress(Conversation c) {
                showConversationOptions(c);
            }

            @Override
            public void onSettings() {
                openSettings();
            }
        });
        // 统一按当前屏幕宽度决定：平板双栏（左栏停靠）或手机单栏（覆盖式抽屉）
        applyPaneLayout();

        chatScroll.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            View child = chatScroll.getChildAt(0);
            if (child == null) return;
            int distance = child.getBottom() - (scrollY + chatScroll.getHeight());
            autoScroll = distance < Ui.dp(this, 90);
            if (scrollDownButton != null) {
                scrollDownButton.setVisibility(autoScroll ? View.GONE : View.VISIBLE);
            }
        });

        setContentView(root);
        applyWindowInsets();
    }

    private View buildTopBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(Ui.dp(this, 6), 0, Ui.dp(this, 6), 0);
        bar.setBackgroundColor(p.bg);

        menuButton = new IconButton(this, IconView.Glyph.MENU, 44, p.text);
        menuButton.setIconSize(21);
        menuButton.setOnClickListener(v -> {
            openDrawer();
            Ui.hideKeyboard(composer.editText());
        });
        bar.addView(menuButton);

        topTitle = Ui.text(this, "", 16, p.text, true);
        topTitle.setGravity(Gravity.CENTER);
        topTitle.setSingleLine(true);
        topTitle.setEllipsize(TextUtils.TruncateAt.END);
        topTitle.setPadding(Ui.dp(this, 8), 0, Ui.dp(this, 8), 0);
        topTitle.setOnClickListener(v -> {
            // 双栏模式会话栏常驻，标题点击不再需要拉出抽屉
            if (!isTwoPane()) openDrawer();
        });
        bar.addView(topTitle, new LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1));

        IconButton find = new IconButton(this, IconView.Glyph.SEARCH, 44, p.text);
        find.setIconSize(20);
        find.setOnClickListener(v -> {
            if (current == null) {
                Ui.toast(this, "先打开一个对话再查找");
                return;
            }
            if (findBar.isOpen()) {
                findBar.hide();
            } else {
                findBar.show();
            }
        });
        bar.addView(find);

        IconButton add = new IconButton(this, IconView.Glyph.PLUS_CIRCLE, 44, p.text);
        add.setIconSize(22);
        add.setOnClickListener(v -> newChat());
        bar.addView(add);
        return bar;
    }

    /** 平板/横屏双栏模式：宽屏（>=720dp），或大屏横屏（smallestScreenWidthDp >= 600 且横屏）。 */
    private boolean isTwoPane() {
        Configuration cfg = getResources().getConfiguration();
        if (cfg.screenWidthDp >= 720) return true;
        return cfg.smallestScreenWidthDp >= 600
                && cfg.orientation == Configuration.ORIENTATION_LANDSCAPE;
    }

    /**
     * 按当前屏幕尺寸应用布局形态。可重复调用（启动、onConfigurationChanged、recreate 后都会走这里）：
     * 双栏时把 DrawerPanel 停靠进 shell 左侧并加 1dp 分隔线；单栏时把抽屉还原成覆盖在 root 上的浮层。
     * content 始终留在 shell 中，切换模式不会重建消息列表，也不会丢输入框焦点/草稿。
     */
    private void applyPaneLayout() {
        if (root == null || shell == null || content == null || drawer == null) return;
        boolean two = isTwoPane();
        twoPaneLayout = two;
        layoutScreenWidthPx = getResources().getDisplayMetrics().widthPixels;

        if (two) {
            // 左栏宽度：min(320dp, 屏幕宽 30%)，由 DrawerPanel 统一计算，避免两处规则漂移
            leftPaneWidthPx = drawer.dockedWidthPx();
            drawer.setDocked(true);
            if (drawer.getParent() != shell) {
                if (drawer.getParent() instanceof ViewGroup) {
                    ((ViewGroup) drawer.getParent()).removeView(drawer);
                }
                shell.addView(drawer, 0, new LinearLayout.LayoutParams(leftPaneWidthPx, LayoutParams.MATCH_PARENT));
            } else {
                LinearLayout.LayoutParams dlp = (LinearLayout.LayoutParams) drawer.getLayoutParams();
                dlp.width = leftPaneWidthPx;
                dlp.height = LayoutParams.MATCH_PARENT;
                drawer.setLayoutParams(dlp);
            }
            if (columnDivider == null) {
                columnDivider = new View(this);
                columnDivider.setBackgroundColor(p.divider);
            }
            int dividerWidth = Math.max(1, Ui.dp(this, 1));
            if (columnDivider.getParent() != shell) {
                shell.addView(columnDivider, 1, new LinearLayout.LayoutParams(dividerWidth, LayoutParams.MATCH_PARENT));
            } else {
                LinearLayout.LayoutParams vlp = (LinearLayout.LayoutParams) columnDivider.getLayoutParams();
                vlp.width = dividerWidth;
                vlp.height = LayoutParams.MATCH_PARENT;
                columnDivider.setLayoutParams(vlp);
            }
            LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) content.getLayoutParams();
            clp.width = 0;
            clp.height = LayoutParams.MATCH_PARENT;
            clp.weight = 1f;
            content.setLayoutParams(clp);
        } else {
            leftPaneWidthPx = 0;
            if (drawer.getParent() == shell) shell.removeView(drawer);
            if (columnDivider != null && columnDivider.getParent() == shell) shell.removeView(columnDivider);
            drawer.setDocked(false);
            LinearLayout.LayoutParams clp = (LinearLayout.LayoutParams) content.getLayoutParams();
            clp.width = LayoutParams.MATCH_PARENT;
            clp.height = LayoutParams.MATCH_PARENT;
            clp.weight = 0f;
            content.setLayoutParams(clp);
            // 覆盖式抽屉必须盖在 content 之上
            root.removeView(drawer);
            root.addView(drawer, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        }

        if (menuButton != null) menuButton.setVisibility(two ? View.GONE : View.VISIBLE);
        applyColumnWidths();
        root.requestLayout();
    }

    /** 让消息区/输入框的居中列宽跟随当前模式（手机 780dp 上限，双栏右栏 860dp 上限）。 */
    private void applyColumnWidths() {
        int width = columnWidthPx();
        if (messagesBox != null && messagesBox.getLayoutParams() instanceof ScrollView.LayoutParams) {
            ScrollView.LayoutParams lp = (ScrollView.LayoutParams) messagesBox.getLayoutParams();
            lp.width = width;
            messagesBox.setLayoutParams(lp);
        }
        if (composer != null && composer.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) composer.getLayoutParams();
            lp.width = width;
            lp.gravity = Gravity.CENTER_HORIZONTAL;
            composer.setLayoutParams(lp);
        }
    }

    private void applyWindowInsets() {
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int top;
            int bottom;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
                android.graphics.Insets ime = insets.getInsets(WindowInsets.Type.ime());
                top = bars.top;
                bottom = Math.max(bars.bottom, ime.bottom);
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            insetTop = top;
            insetBottom = bottom;
            content.setPadding(0, top, 0, bottom);
            drawer.setInsets(top, bottom);
            return insets;
        });
        root.requestApplyInsets();
    }

    private void sendMessage(String text) {
        String key = prefs.apiKey();
        if (TextUtils.isEmpty(key)) {
            pendingSend = text;
            showApiKeyDialog();
            return;
        }
        if (streaming) return;
        boolean hasAttachment = !TextUtils.isEmpty(pendingAttachmentName) || pendingImage != null;
        if (TextUtils.isEmpty(text) && !hasAttachment) return;
        if (pendingImage != null && Prefs.MODEL_PRO.equals(prefs.model())) {
            prefs.setModel(Prefs.MODEL_FLASH);
            Ui.toast(this, "图片理解需要 DeepSeek V4.1 Flash，已自动切换模型");
        }

        if (current == null) {
            current = new Conversation();
            current.model = prefs.model();
            current.thinking = prefs.thinking();
            current.search = prefs.search();
            current.title = "新对话";
            store.put(current);
        }
        current.thinking = composer.thinkingOn();
        current.search = composer.searchOn();
        current.model = prefs.model();
        hideWelcome();
        streaming = true;
        autoScroll = true;
        composer.setStreaming(true);
        streamConversation = current;
        ensureNotificationPermission();
        String name = pendingAttachmentName;
        String attachment = pendingAttachmentText;
        String imagePath = pendingImage == null ? "" : pendingImage.getAbsolutePath();
        String quote = composer.getQuote();
        if (!TextUtils.isEmpty(quote)) {
            String shortQuote = quote.length() > 600 ? quote.substring(0, 600) + "…" : quote;
            text = "> " + shortQuote.replace("\n", "\n> ") + "\n\n" + (text == null ? "" : text);
        }
        clearAttachment(false);
        composer.clear();
        composer.clearQuote();
        Ui.hideKeyboard(composer.editText());
        engine.send(current, text, name, attachment, imagePath, this);
    }

    private void stopGeneration() {
        if (!streaming) return;
        engine.stop();
        composer.setStreaming(false);
    }

    // ------------------------------------------------------------------
    // 语音输入：输入框为空时按住右侧话筒说话，松手走 DeepSeek 官方 ASR 接口转写
    // ------------------------------------------------------------------

    private void startVoiceRecording() {
        if (voiceRecorder == null) buildVoiceRecorder();
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            voicePendingStart = true;
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
            return;
        }
        beginVoiceRecording();
    }

    private void beginVoiceRecording() {
        if (voiceRecorder == null || voiceRecording) return;
        // 权限弹窗期间用户可能已经松手：这时候不要再开始录音
        if (composer != null && !composer.isVoicePressing()) return;
        Ui.hideKeyboard(composer.editText());
        voiceRecorder.start();
    }

    private void buildVoiceRecorder() {
        voiceRecorder = new VoiceRecorder(this);
        voiceRecorder.setCallback(new VoiceRecorder.Callback() {
            @Override
            public void onStarted() {
                voiceRecording = true;
                if (composer != null) composer.setRecording(true);
            }

            @Override
            public void onFinished(File wav, int durationMs) {
                voiceRecording = false;
                if (composer != null) composer.setRecording(false);
                if (wav == null || !wav.isFile() || wav.length() <= 44) {
                    if (wav != null) wav.delete();
                    Ui.toast(MainActivity.this, "没有录到声音，请再试一次");
                    return;
                }
                if (durationMs < 500) {
                    wav.delete();
                    Ui.toast(MainActivity.this, "说话时间太短");
                    return;
                }
                transcribeVoice(wav);
            }

            @Override
            public void onError(String message) {
                voiceRecording = false;
                if (composer != null) composer.setRecording(false);
                Ui.toast(MainActivity.this, message == null ? "录音失败" : message);
            }

            @Override
            public void onCancelled() {
                voiceRecording = false;
                if (composer != null) composer.setRecording(false);
            }
        });
    }

    private void stopVoiceRecording(boolean cancel) {
        if (voiceRecorder == null) return;
        if (!voiceRecording) {
            // 还没真正开始录（例如权限弹窗还没回来）就松手：直接收尾
            if (cancel) voiceRecorder.cancel();
            return;
        }
        if (cancel) voiceRecorder.cancel();
        else voiceRecorder.stop();
    }

    private void transcribeVoice(File wav) {
        String key = prefs.apiKey();
        if (TextUtils.isEmpty(key)) {
            //noinspection ResultOfMethodCallIgnored
            wav.delete();
            Ui.toast(this, "请先在设置里填写 API Key");
            return;
        }
        if (composer != null) composer.setVoiceBusy(true);
        AsrClient.transcribe(this, prefs.baseUrl(), key, wav, new AsrClient.Callback() {
            @Override
            public void onResult(String text, int durationMs) {
                //noinspection ResultOfMethodCallIgnored
                wav.delete();
                if (composer != null) composer.setVoiceBusy(false);
                if (TextUtils.isEmpty(text) || text.trim().isEmpty()) {
                    Ui.toast(MainActivity.this, "没听清，请再说一次");
                    return;
                }
                if (composer != null) composer.appendDictation(text);
            }

            @Override
            public void onError(String message) {
                //noinspection ResultOfMethodCallIgnored
                wav.delete();
                if (composer != null) composer.setVoiceBusy(false);
                Ui.toast(MainActivity.this, message == null ? "语音识别失败" : message);
            }
        });
    }

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission("android.permission.POST_NOTIFICATIONS")
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIFY);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_RECORD_AUDIO) return;
        boolean granted = grantResults != null && grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        boolean pending = voicePendingStart;
        voicePendingStart = false;
        if (granted) {
            if (pending) beginVoiceRecording();
        } else {
            Ui.toast(this, "需要麦克风权限才能语音输入");
        }
    }

    private void regenerate(Message ignored) {
        if (current == null || streaming) return;
        Message lastUser = null;
        for (int i = current.messages.size() - 1; i >= 0; i--) {
            if (current.messages.get(i).isUser()) {
                lastUser = current.messages.get(i);
                break;
            }
        }
        if (lastUser == null) return;
        while (!current.messages.isEmpty() && !current.messages.get(current.messages.size() - 1).isUser()) {
            Message removed = current.messages.remove(current.messages.size() - 1);
            View v = messageViews.remove(removed.id);
            if (v != null) messagesBox.removeView(v);
        }
        streaming = true;
        autoScroll = true;
        composer.setStreaming(true);
        streamConversation = current;
        ensureNotificationPermission();
        engine.regenerate(current, this);
    }

    private void newChat() {
        // 后台还在生成时新建对话：不停生成，只是切到空白页
        streaming = engine != null && engine.isStreaming();
        if (findBar != null) findBar.hide();
        findHits.clear();
        if (composer != null) composer.clearQuote();
        composer.setStreaming(streaming);
        current = null;
        messageViews.clear();
        messagesBox.removeAllViews();
        chatScroll.setVisibility(View.GONE);
        welcome.setVisibility(View.VISIBLE);
        welcome.setApiReady(!TextUtils.isEmpty(prefs.apiKey()));
        welcome.animateIn();
        composer.clear();
        composer.setThinking(prefs.thinking());
        composer.setSearch(prefs.search());
        clearAttachment(false);
        topTitle.setText("");
        autoScroll = true;
        store.setLastOpenId("");
        refreshDrawer();
        updateSessionStats();
    }

    private void openConversation(Conversation c) {
        if (c == null) return;
        // 切换会话不打断正在进行的生成：它继续在后台跑，回到该会话时接着显示流式内容
        boolean live = engine != null && engine.isStreaming()
                && streamConversation != null && streamConversation.id.equals(c.id);
        streaming = live || (engine != null && engine.isStreaming());
        if (findBar != null) findBar.hide();
        findHits.clear();
        composer.setStreaming(streaming);
        current = c;
        messageViews.clear();
        messagesBox.removeAllViews();
        for (Message m : c.messages) {
            boolean msgStreaming = live && Message.STATUS_STREAMING.equals(m.status);
            if (!msgStreaming && Message.STATUS_STREAMING.equals(m.status)) {
                m.status = Message.STATUS_STOPPED;
            }
            addMessageView(m, msgStreaming);
        }
        if (c.messages.isEmpty()) {
            chatScroll.setVisibility(View.GONE);
            welcome.setVisibility(View.VISIBLE);
        } else {
            hideWelcome();
        }
        composer.setThinking(c.thinking);
        composer.setSearch(c.search);
        updateTitle();
        autoScroll = true;
        scrollToBottom(false);
        store.setLastOpenId(c.id);
        refreshDrawer();
        updateSessionStats();
    }

    private void hideWelcome() {
        welcome.setVisibility(View.GONE);
        chatScroll.setVisibility(View.VISIBLE);
    }

    private void addMessageView(Message m, boolean streamingNow) {
        View view;
        if (m.isUser()) {
            UserMessageView user = new UserMessageView(this, p, messageActions);
            user.render(m, streamingNow);
            view = user;
        } else {
            AssistantMessageView assistant = new AssistantMessageView(this, p, messageActions, prefs.showReasoning());
            assistant.setContinueCallback(new AssistantMessageView.ContinueCallback() {
                @Override
                public void onContinue(Message message) {
                    sendMessage("请从上次中断的地方继续，不要重复已经写过的内容。");
                }
            });
            assistant.render(m, streamingNow);
            view = assistant;
        }
        messagesBox.addView(view, new LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT));
        messageViews.put(m.id, view);
    }

    private void updateAssistantView(Message m, boolean streamingNow) {
        View v = messageViews.get(m.id);
        if (v instanceof AssistantMessageView) {
            ((AssistantMessageView) v).render(m, streamingNow);
        }
    }

    @Override
    public void onStarted(Conversation conversation, Message user, Message assistant) {
        streamConversation = conversation;
        if (current == null) current = conversation;
        if (!current.id.equals(conversation.id)) return; // 用户在另一个会话里看：继续后台生成
        if (!messageViews.containsKey(user.id)) {
            addMessageView(user, false);
        }
        addMessageView(assistant, true);
        updateTitle();
        if (autoScroll) scrollToBottom(true);
    }

    @Override
    public void onUpdate(Message assistant) {
        if (!owns(assistant)) return;
        // 只有正在看这条生成的会话时才刷新界面，切走了就让它继续在后台跑
        if (current == null || streamConversation == null || !current.id.equals(streamConversation.id)) return;
        updateAssistantView(assistant, true);
        if (autoScroll) scrollToBottom(false);
    }

    @Override
    public void onFinished(Message assistant) {
        Conversation done = streamConversation;
        streamConversation = null;
        streaming = false;
        composer.setStreaming(false);
        boolean viewing = current != null && done != null && current.id.equals(done.id);
        if (viewing) {
            updateAssistantView(assistant, false);
            updateTitle();
            if (autoScroll) scrollToBottom(false);
        }
        refreshDrawer();
        updateSessionStats();
        if (!appVisible && done != null) {
            Notifier.notifyDone(this, done, assistant, null);
        }
    }

    @Override
    public void onError(Message assistant, ApiException error) {
        Conversation failed = streamConversation;
        streamConversation = null;
        streaming = false;
        composer.setStreaming(false);
        boolean viewing = current != null && failed != null && current.id.equals(failed.id);
        if (viewing) {
            updateAssistantView(assistant, false);
            updateTitle();
            updateSessionStats();
        }
        refreshDrawer();
        if (!appVisible && failed != null) {
            String msg = error == null ? "网络异常" : error.friendly();
            Notifier.notifyDone(this, failed, assistant, msg);
        }
        if (error != null && error.isAuth() && (viewing || !appVisible)) {
            ui.postDelayed(() -> showApiKeyDialog(), 300);
        }
    }

    @Override
    public void onTitle(String title) {
        if (current != null && !TextUtils.isEmpty(title)) {
            topTitle.setText(title);
        }
        refreshDrawer();
    }

    private boolean owns(Message m) {
        if (m == null) return false;
        Conversation target = streamConversation != null ? streamConversation : current;
        if (target == null) return false;
        for (Message x : target.messages) {
            if (x.id.equals(m.id)) return true;
        }
        return false;
    }

    private void updateTitle() {
        if (current == null || current.messages.isEmpty()) {
            topTitle.setText("");
        } else {
            topTitle.setText(current.title == null ? "" : current.title);
        }
    }

    private void scrollToBottom(boolean smooth) {
        chatScroll.post(() -> {
            int target = Math.max(0, messagesBox.getHeight() - chatScroll.getHeight() + Ui.dp(this, 8));
            if (smooth) chatScroll.smoothScrollTo(0, target);
            else chatScroll.scrollTo(0, target);
        });
    }

    private final MessageActions messageActions = new MessageActions() {
        @Override
        public void onCopy(Message m) {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("DeepSeek", m.content == null ? "" : m.content));
                Ui.toast(MainActivity.this, "已复制");
            }
        }

        @Override
        public void onRegenerate(Message m) {
            regenerate(m);
        }

        @Override
        public void onQuote(Message m) {
            String quoted = m.content == null ? "" : m.content;
            composer.setQuote(quoted);
            composer.focus();
        }

        @Override
        public void onLike(Message m, boolean up) {
            Ui.toast(MainActivity.this, "感谢你的反馈");
        }

        @Override
        public void onReadAloud(Message m) {
            speak(m.content);
        }

        @Override
        public void onShare(Message m) {
            Intent intent = new Intent(Intent.ACTION_SEND);
            intent.setType("text/plain");
            intent.putExtra(Intent.EXTRA_TEXT, (m.content == null ? "" : m.content)
                    + "\n\n—— 由 DeepSeek API 生成");
            startActivity(Intent.createChooser(intent, "分享回答"));
        }

        @Override
        public void onMore(Message m) {
            List<Sheets.Action> actions = new ArrayList<>();
            actions.add(new Sheets.Action(IconView.Glyph.COPY, "复制", null, false, () -> onCopy(m)));
            actions.add(MessageActions.quoteAction(m, this));
            actions.add(new Sheets.Action(IconView.Glyph.REFRESH, "重新生成", null, false, () -> regenerate(m)));
            actions.add(new Sheets.Action(IconView.Glyph.SPEAKER, "朗读", null, false, () -> speak(m.content)));
            actions.add(new Sheets.Action(IconView.Glyph.SHARE, "分享", null, false, () -> onShare(m)));
            if (current != null) {
                actions.add(new Sheets.Action(IconView.Glyph.TRASH, "删除这条回答", null, true, () -> deleteMessage(m)));
            }
            Sheets.showActions(MainActivity.this, p, actions);
        }

        @Override
        public void onRetry(Message m) {
            regenerate(m);
        }

        @Override
        public void onOpenUrl(String url) {
            openUrl(url);
        }

        @Override
        public void onCitation(Message m, int index) {
            if (m.citations != null && index >= 1 && index <= m.citations.size()) {
                openUrl(m.citations.get(index - 1).url);
            } else {
                Ui.toast(MainActivity.this, "未找到该来源");
            }
        }

        @Override
        public void onUserLongPress(Message m, View anchor) {
            List<Sheets.Action> actions = new ArrayList<>();
            actions.add(new Sheets.Action(IconView.Glyph.COPY, "复制", null, false, () -> onCopy(m)));
            actions.add(MessageActions.quoteAction(m, this));
            actions.add(new Sheets.Action(IconView.Glyph.EDIT, "填入输入框", null, false, () -> {
                composer.setText(m.content);
                composer.focus();
            }));
            actions.add(new Sheets.Action(IconView.Glyph.TRASH, "删除这条消息", null, true, () -> deleteMessage(m)));
            Sheets.showActions(MainActivity.this, p, actions);
        }
    };

    private void deleteMessage(Message m) {
        if (current == null) return;
        current.messages.remove(m);
        View v = messageViews.remove(m.id);
        if (v != null) messagesBox.removeView(v);
        store.put(current);
        if (current.messages.isEmpty()) {
            newChat();
        } else {
            updateTitle();
            refreshDrawer();
        }
    }

    private void showConversationOptions(Conversation c) {
        boolean pinned = c.pinned;
        List<Sheets.Action> actions = new ArrayList<>();
        actions.add(new Sheets.Action(IconView.Glyph.PIN, pinned ? "取消置顶" : "置顶对话", null, false, () -> {
            store.setPinned(c.id, !pinned);
            refreshDrawer();
            Ui.toast(this, pinned ? "已取消置顶" : "已置顶");
        }));
        actions.add(new Sheets.Action(IconView.Glyph.EDIT, "重命名", null, false, () ->
                Sheets.input(this, p, "重命名对话", "输入新的标题", c.title, false, false, value -> {
                    if (!TextUtils.isEmpty(value.trim())) {
                        store.rename(c.id, value.trim());
                        if (current != null && current.id.equals(c.id)) updateTitle();
                        refreshDrawer();
                    }
                })));
        actions.add(new Sheets.Action(IconView.Glyph.DOWNLOAD, "导出为 Markdown", null, false,
                () -> exportConversation(c)));
        actions.add(new Sheets.Action(IconView.Glyph.TRASH, "删除对话", null, true, () -> deleteConversation(c)));
        Sheets.showActions(this, p, actions);
    }

    /** 把单个会话导出成 Markdown 文件（走系统另存为）。 */
    private void exportConversation(Conversation c) {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("text/markdown");
        String safe = c.title == null ? "conversation" : c.title.replaceAll("[\\\\/:*?\"<>|]", "_");
        intent.putExtra(Intent.EXTRA_TITLE, safe + ".md");
        pendingExport = c;
        try {
            startActivityForResult(intent, REQ_EXPORT_CONV);
        } catch (Exception e) {
            Ui.toast(this, "无法打开文件选择器");
        }
    }

    /** 在当前会话里按关键词遍历消息，收集命中消息并回填给查找条。 */
    private void searchInConversation(String q) {
        findHits.clear();
        if (current == null || q == null || q.trim().isEmpty()) {
            if (findBar != null) findBar.setMatches(0);
            return;
        }
        String needle = q.trim().toLowerCase(java.util.Locale.ROOT);
        for (Message m : current.messages) {
            StringBuilder sb = new StringBuilder();
            if (m.content != null) sb.append(m.content);
            if (m.attachmentText != null && !m.attachmentText.isEmpty()) {
                sb.append('\n').append(m.attachmentText);
            }
            if (sb.length() > 0 && sb.toString().toLowerCase(java.util.Locale.ROOT).contains(needle)) {
                findHits.add(m);
            }
        }
        findBar.setMatches(findHits.size());
        if (!findHits.isEmpty()) jumpToFindHit(0);
    }

    private void jumpToFindHit(int index) {
        if (index < 0 || index >= findHits.size()) return;
        View v = messageViews.get(findHits.get(index).id);
        if (v == null) return;
        int y = v.getTop() + messagesBox.getTop();
        chatScroll.smoothScrollTo(0, Math.max(0, y - Ui.dp(this, 72)));
    }

    private void deleteConversation(Conversation c) {
        Sheets.confirm(this, p, "删除对话", "“" + c.title + "”会移入回收站，"
                        + Store.TRASH_KEEP_DAYS + " 天内可恢复；超过 " + Store.TRASH_KEEP_DAYS + " 天自动清理。",
                "移入回收站", true, () -> {
                    store.softDelete(c.id);
                    if (current != null && current.id.equals(c.id)) {
                        newChat();
                    }
                    refreshDrawer();
                    Ui.toast(this, "已移入回收站");
                });
    }

    private void openUrl(String url) {
        if (TextUtils.isEmpty(url)) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            Ui.toast(this, "无法打开链接");
        }
    }

    private void refreshDrawer() {
        if (drawer == null) return;
        drawer.setData(store.all(), current == null ? "" : current.id,
                prefs.nickname(), !TextUtils.isEmpty(prefs.apiKey()));
        if (welcome != null) welcome.setApiReady(!TextUtils.isEmpty(prefs.apiKey()));
    }

    private void openSettings() {
        startActivityForResult(new Intent(this, SettingsActivity.class), REQ_SETTINGS);
    }

    private void showApiKeyDialog() {
        Sheets.input(this, p, "设置 API Key", "sk-...", prefs.apiKey(), false, true, value -> {
            String key = value == null ? "" : value.trim();
            if (key.isEmpty()) {
                Ui.toast(this, "API Key 不能为空");
                return;
            }
            prefs.setApiKey(key);
            refreshDrawer();
            Ui.toast(this, "已保存 API Key");
            if (pendingSend != null) {
                String text = pendingSend;
                pendingSend = null;
                sendMessage(text);
            }
        });
    }

    private void showAttachSheet() {
        List<Sheets.Action> actions = new ArrayList<>();
        actions.add(new Sheets.Action(IconView.Glyph.IMAGE, "拍照",
                "用相机拍一张，直接发给模型识别", false, this::takePhoto));
        actions.add(new Sheets.Action(IconView.Glyph.IMAGE, "从相册选择",
                "从相册挑一张图片发送", false, this::pickGalleryImage));
        actions.add(new Sheets.Action(IconView.Glyph.FILE, "上传文件",
                "支持 txt、md、代码、csv、json 等文本文件", false, this::pickFile));
        actions.add(new Sheets.Action(IconView.Glyph.LINK, "读取链接",
                "把网页链接粘贴到输入框，开启智能搜索后发送", false, () -> {
            composer.focus();
            Ui.toast(this, "粘贴链接后发送，模型会自动阅读网页");
        }));
        Sheets.showActions(this, p, actions);
    }

    private void takePhoto() {
        File out = ImagePicker.newCaptureFile(this);
        Intent intent = ImagePicker.cameraIntent(this, out);
        if (intent.resolveActivity(getPackageManager()) == null) {
            Ui.toast(this, "没有找到可用的相机应用");
            return;
        }
        captureFile = out;
        try {
            startActivityForResult(intent, REQ_PHOTO);
        } catch (Exception e) {
            captureFile = null;
            Ui.toast(this, "无法打开相机");
        }
    }

    private void pickGalleryImage() {
        try {
            startActivityForResult(ImagePicker.galleryIntent(), REQ_GALLERY);
        } catch (Exception e) {
            Ui.toast(this, "无法打开相册");
        }
    }

    private void importImageAsync(Uri uri, File cleanup) {
        Ui.toast(this, "正在处理图片…");
        new Thread(() -> {
            try {
                File saved = ImagePicker.importImage(this, uri);
                if (cleanup != null) {
                    //noinspection ResultOfMethodCallIgnored
                    cleanup.delete();
                }
                runOnUiThread(() -> attachImage(saved));
            } catch (Exception e) {
                if (cleanup != null) {
                    //noinspection ResultOfMethodCallIgnored
                    cleanup.delete();
                }
                runOnUiThread(() -> Ui.toast(this, "图片处理失败：" + e.getMessage()));
            }
        }, "image-import").start();
    }

    private void attachImage(File file) {
        pendingImage = file;
        pendingAttachmentName = "";
        pendingAttachmentText = "";
        Bitmap thumb = ImagePicker.loadThumbnail(file, Ui.dp(this, 96));
        attachThumb.setImageBitmap(thumb);
        attachThumb.setVisibility(View.VISIBLE);
        if (attachIcon != null) attachIcon.glyph(IconView.Glyph.IMAGE);
        attachName.setText("图片 · " + ImagePicker.sizeLabel(this, file));
        attachBar.setVisibility(View.VISIBLE);
        composer.setHasAttachment(true);
        Ui.toast(this, "已附加图片，可直接发送");
    }

    private void pickFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "text/*", "application/json", "application/xml", "application/javascript",
                "application/x-yaml", "application/x-sh"
        });
        try {
            startActivityForResult(intent, REQ_FILE);
        } catch (Exception e) {
            Ui.toast(this, "无法打开文件选择器");
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_FILE && resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) loadAttachment(uri);
        } else if (requestCode == REQ_PHOTO) {
            File shot = captureFile;
            captureFile = null;
            if (resultCode == Activity.RESULT_OK && shot != null && shot.isFile() && shot.length() > 0) {
                Uri uri = LocalFilesProvider.uriFor(this, shot);
                if (uri == null) {
                    Ui.toast(this, "无法读取照片");
                } else {
                    importImageAsync(uri, shot);
                }
            } else if (shot != null) {
                //noinspection ResultOfMethodCallIgnored
                shot.delete();
                if (resultCode == Activity.RESULT_OK) Ui.toast(this, "相机没有返回照片，请重试");
            }
        } else if (requestCode == REQ_GALLERY && resultCode == Activity.RESULT_OK && data != null) {
            Uri uri = data.getData();
            if (uri != null) importImageAsync(uri, null);
        } else if (requestCode == REQ_EXPORT_CONV && resultCode == Activity.RESULT_OK && data != null) {
            Conversation target = pendingExport;
            pendingExport = null;
            Uri uri = data.getData();
            if (target != null && uri != null) {
                try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out != null) {
                        out.write(target.asMarkdown().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        Ui.toast(this, "已导出「" + target.title + "」");
                    }
                } catch (Exception e) {
                    Ui.toast(this, "导出失败：" + e.getMessage());
                }
            }
        }
    }

    private void loadAttachment(Uri uri) {
        String name = "file.txt";
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = cursor.getString(idx);
            }
        } catch (Exception ignored) {}
        String lower = name.toLowerCase(Locale.ROOT);
        boolean supported = lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".markdown")
                || lower.endsWith(".json") || lower.endsWith(".csv") || lower.endsWith(".xml")
                || lower.endsWith(".html") || lower.endsWith(".htm") || lower.endsWith(".yaml")
                || lower.endsWith(".yml") || lower.endsWith(".log") || lower.endsWith(".java")
                || lower.endsWith(".kt") || lower.endsWith(".py") || lower.endsWith(".js")
                || lower.endsWith(".ts") || lower.endsWith(".css") || lower.endsWith(".c")
                || lower.endsWith(".cpp") || lower.endsWith(".h") || lower.endsWith(".go")
                || lower.endsWith(".rs") || lower.endsWith(".sql") || lower.endsWith(".sh")
                || lower.endsWith(".ini") || lower.endsWith(".toml") || lower.endsWith(".tex");
        if (!supported) {
            Ui.toast(this, "目前支持文本类文件（txt / md / 代码 / csv / json 等）");
            return;
        }
        StringBuilder sb = new StringBuilder();
        try (InputStream in = getContentResolver().openInputStream(uri);
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buf = new char[8192];
            int n;
            while ((n = reader.read(buf)) >= 0) {
                sb.append(buf, 0, n);
                if (sb.length() > 200_000) break;
            }
        } catch (Exception e) {
            Ui.toast(this, "读取文件失败");
            return;
        }
        String text = sb.toString();
        if (text.indexOf('\0') >= 0) {
            Ui.toast(this, "这个文件看起来不是文本文件");
            return;
        }
        if (text.length() > 200_000) text = text.substring(0, 200_000) + "\n\n（文件过长，已截断）";
        pendingImage = null;
        attachThumb.setVisibility(View.GONE);
        attachThumb.setImageDrawable(null);
        if (attachIcon != null) attachIcon.glyph(IconView.Glyph.FILE);
        pendingAttachmentName = name;
        pendingAttachmentText = text;
        attachName.setText(name);
        attachBar.setVisibility(View.VISIBLE);
        composer.setHasAttachment(true);
        Ui.toast(this, "已附加 " + name);
    }

    private void clearAttachment(boolean deletePendingImage) {
        if (deletePendingImage && pendingImage != null) {
            //noinspection ResultOfMethodCallIgnored
            pendingImage.delete();
        }
        pendingImage = null;
        pendingAttachmentName = "";
        pendingAttachmentText = "";
        if (attachBar != null) attachBar.setVisibility(View.GONE);
        if (attachThumb != null) {
            attachThumb.setVisibility(View.GONE);
            attachThumb.setImageDrawable(null);
        }
        if (composer != null) composer.setHasAttachment(false);
    }

    private void initTts() {
        tts = new TextToSpeech(this, status -> {
            if (status == TextToSpeech.SUCCESS) {
                int result = tts.setLanguage(Locale.CHINA);
                ttsReady = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED;
            }
        });
    }

    private void speak(String text) {
        if (tts == null || !ttsReady) {
            Ui.toast(this, "系统朗读暂不可用");
            return;
        }
        String plain = plainText(text);
        if (plain.isEmpty()) return;
        tts.stop();
        tts.speak(plain, TextToSpeech.QUEUE_FLUSH, null, "deepseek");
    }

    private static String plainText(String markdown) {
        if (markdown == null) return "";
        String s = markdown.replaceAll("```[\\s\\S]*?```", " 代码块已省略。 ");
        s = s.replaceAll("\\[([^\\]]*)]\\([^)]*\\)", "$1");
        s = s.replaceAll("[#*_>`~]", "");
        s = s.replaceAll("\\n{2,}", "\n");
        return s.trim();
    }

    @Override
    protected void onResume() {
        super.onResume();
        appVisible = true;
        if (prefs == null) return;
        if (prefs.themeMode() != appliedTheme || prefs.fontLevel() != appliedFont) {
            recreate();
            return;
        }
        if (current != null && store.get(current.id) == null) {
            newChat();
            return;
        }
        if (composer != null) {
            if (current == null) {
                composer.setThinking(prefs.thinking());
                composer.setSearch(prefs.search());
            } else {
                composer.setThinking(current.thinking);
                composer.setSearch(current.search);
            }
            composer.setModelName(modelShortName(prefs.model()));
        }
        refreshDrawer();
        Account.refresh(this, prefs, (text, amount, currency) -> {
            if (drawer != null) drawer.setBalanceText(text);
        });
    }

    private void openDrawer() {
        if (drawer == null || isTwoPane()) return; // 双栏会话栏常驻，无需打开抽屉
        drawer.open();
        if (prefs != null) {
            Account.refresh(this, prefs, (text, amount, currency) -> {
                if (drawer != null) drawer.setBalanceText(text);
            });
        }
    }

    /** Content column width: full width on phones (780dp cap), right pane of the two-pane layout (860dp cap). */
    private int columnWidthPx() {
        int screen = getResources().getDisplayMetrics().widthPixels;
        if (isTwoPane()) {
            int left = leftPaneWidthPx > 0
                    ? leftPaneWidthPx
                    : Math.min(Ui.dp(this, 320), (int) (screen * 0.3f));
            int available = screen - left - Math.max(1, Ui.dp(this, 1));
            if (available <= 0) available = screen;
            // 双栏模式右栏更宽，上限放宽到 860dp
            return Math.min(available, Ui.dp(this, 860));
        }
        return Math.min(screen, Ui.dp(this, 780));
    }

    private long sessionHit;
    private long sessionMiss;
    private long sessionOut;
    private double sessionCost;
    private int sessionCount;

    /** Recomputes the whole-conversation usage summary shown above the composer. */
    private void updateSessionStats() {
        long hit = 0;
        long miss = 0;
        long out = 0;
        double cost = 0;
        int count = 0;
        if (current != null && prefs != null) {
            for (Message m : current.messages) {
                if (m.isUser()) continue;
                long mHit = m.cacheReadTokens;
                long mMiss = (long) m.inputTokens + m.cacheCreateTokens;
                if (mHit == 0 && mMiss == 0 && m.outputTokens == 0) continue;
                count++;
                hit += mHit;
                miss += mMiss;
                out += m.outputTokens;
                String model = TextUtils.isEmpty(m.model) ? prefs.model() : m.model;
                cost += Pricing.estimate(model, m.createdAt, mHit, mMiss, m.outputTokens);
            }
        }
        sessionHit = hit;
        sessionMiss = miss;
        sessionOut = out;
        sessionCost = cost;
        sessionCount = count;
        if (composer != null) {
            composer.setSessionStats(sessionStatsText(hit, miss, out, cost));
        }
    }

    private static String sessionStatsText(long hit, long miss, long out, double cost) {
        long total = hit + miss + out;
        if (total <= 0) return "本次 0 tokens";
        return "本次 " + Pricing.money3(cost) + " · " + compactTokens(total) + " tokens";
    }

    private static String compactTokens(long n) {
        if (n < 1000) return Long.toString(n);
        if (n < 1_000_000) {
            return String.format(java.util.Locale.US, "%.1fk", n / 1000f).replace(".0k", "k");
        }
        return String.format(java.util.Locale.US, "%.1fM", n / 1_000_000f).replace(".0M", "M");
    }

    private static String modelShortName(String model) {
        String m = model == null ? "" : model;
        if (Prefs.MODEL_PRO.equals(m)) return "V4 Pro";
        if (Prefs.MODEL_FLASH.equals(m)) return "V4.1 Flash";
        return m;
    }

    /** Bottom sheet for switching the model without entering settings. */
    private void showModelSheet() {
        String currentModel = prefs.model();
        boolean pro = Prefs.MODEL_PRO.equals(currentModel);
        List<Sheets.Option> options = new ArrayList<>();
        options.add(new Sheets.Option("DeepSeek V4.1 Flash",
                "更快更便宜，支持识图，适合日常对话与长文档",
                () -> applyModel(Prefs.MODEL_FLASH)));
        options.add(new Sheets.Option("DeepSeek V4 Pro",
                "更强推理，适合复杂分析与代码，不支持识图",
                () -> applyModel(Prefs.MODEL_PRO)));
        options.add(new Sheets.Option("其他模型（自定义 ID）",
                "适用于其他兼容 Anthropic 协议的供应商",
                () -> Sheets.input(this, p, "模型 ID", "如 deepseek-chat、claude-sonnet-4-5",
                        prefs.model(), false, false, value -> {
                            String v = value == null ? "" : value.trim();
                            if (!v.isEmpty()) applyModel(v);
                        })));
        int selected = Prefs.MODEL_PRO.equals(currentModel) ? 1
                : (Prefs.MODEL_FLASH.equals(currentModel) ? 0 : -1);
        Sheets.showOptions(this, p, "切换模型", options, selected);
    }

    private void applyModel(String model) {
        if (model.equals(prefs.model())) return;
        prefs.setModel(model);
        if (current != null) current.model = model;
        if (composer != null) composer.setModelName(modelShortName(model));
        Ui.toast(this, "已切换到 " + modelShortName(model));
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (prefs != null && prefs.themeMode() == ThemeManager.MODE_SYSTEM) {
            recreate();
            return;
        }
        // manifest 已声明自行处理配置变化：在这里就地重排两栏，保留当前会话、流式输出与输入草稿。
        if (root == null || drawer == null) return;
        boolean two = isTwoPane();
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        // 双栏宽度依赖屏幕宽度（横竖屏都可能变化），因此双栏模式下即使仍是双栏也要重排；单栏只在跨过阈值时重排。
        if (two != twoPaneLayout || (two && screenWidth != layoutScreenWidthPx)) {
            applyPaneLayout();
            content.setPadding(0, insetTop, 0, insetBottom);
            drawer.setInsets(insetTop, insetBottom);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        appVisible = false;
    }

    @Override
    protected void onDestroy() {
        if (tts != null) {
            tts.stop();
            tts.shutdown();
            tts = null;
        }
        if (voiceRecorder != null) {
            voiceRecorder.cancel();
            voiceRecorder = null;
        }
        // 只有真正退出（不是配置变化重建）才停掉后台生成
        if (isFinishing() && engine != null && engine.isStreaming()) engine.stop();
        store.writeNow();
        super.onDestroy();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (current != null) outState.putString("open_id", current.id);
        if (composer != null) outState.putString("draft", composer.text());
    }

    @Override
    public void onBackPressed() {
        if (drawer != null && drawer.isOpen()) {
            drawer.close();
            return;
        }
        if (composer != null && composer.editText().isFocused()) {
            Ui.hideKeyboard(composer.editText());
            composer.editText().clearFocus();
            return;
        }
        super.onBackPressed();
    }

    private float edgeDownX;
    private float edgeDownY;
    private boolean swipeCandidate;
    private boolean swipeBlocked;
    private boolean draggingDrawer;
    private float dragStartProgress;
    private float dragVelocity;
    private float dragLastX;
    private long dragLastT;
    private int dragWidthPx;

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (drawer == null) return super.dispatchTouchEvent(ev);
        if (isTwoPane()) {
            // 双栏模式会话栏常驻：关闭"右滑开抽屉 / 左滑关闭"的整体手势，
            // 让横向滑动完整留给聊天区（例如代码块横向滚动），只保留点空白收起键盘。
            if (ev.getActionMasked() == MotionEvent.ACTION_DOWN) hideKeyboardOutsideComposer(ev);
            return super.dispatchTouchEvent(ev);
        }
        int action = ev.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            edgeDownX = ev.getX();
            edgeDownY = ev.getY();
            swipeCandidate = true;
            swipeBlocked = !drawer.isOpen() && hasHorizontalRoomLeft(root, ev.getX(), ev.getY());
            draggingDrawer = false;
            dragVelocity = 0f;
            dragLastX = ev.getX();
            dragLastT = ev.getEventTime();
            dragStartProgress = drawer.dragProgress();
            dragWidthPx = Math.max(1, Math.min(Ui.dp(this, 340),
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.88f)));
            // 点击输入框以外区域 → 收起键盘
            hideKeyboardOutsideComposer(ev);
        } else if (action == MotionEvent.ACTION_MOVE) {
            float dx = ev.getX() - edgeDownX;
            float dy = Math.abs(ev.getY() - edgeDownY);
            if (!draggingDrawer && swipeCandidate) {
                boolean horizontal = Math.abs(dx) > Ui.dp(this, 10) && Math.abs(dx) > dy * 1.5f;
                boolean directionOk = drawer.isOpen() ? dx < 0 : (dx > 0 && !swipeBlocked);
                if (horizontal && directionOk) {
                    draggingDrawer = true;
                    swipeCandidate = false;
                    // 手势已经落在列表行上时才转成抽屉拖拽：先给子视图发一个 CANCEL，
                    // 否则行的长按定时器还会在 500ms 后弹出「重命名/删除」菜单。
                    MotionEvent cancel = MotionEvent.obtain(ev);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    drawer.beginDrag();
                }
            }
            if (draggingDrawer) {
                long now = ev.getEventTime();
                long dt = Math.max(1L, now - dragLastT);
                float v = (ev.getX() - dragLastX) * 1000f / dt;
                dragVelocity = dragVelocity * 0.6f + v * 0.4f;
                dragLastX = ev.getX();
                dragLastT = now;
                drawer.dragTo(dragStartProgress + dx / dragWidthPx);
                return true;
            }
            if (dy > Math.abs(dx) && dy > Ui.dp(this, 24)) swipeCandidate = false;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (draggingDrawer) {
                draggingDrawer = false;
                drawer.endDrag(dragVelocity);
                if (drawer.isOpen() && prefs != null) {
                    Account.refresh(this, prefs, (text, amount, currency) -> {
                        if (drawer != null) drawer.setBalanceText(text);
                    });
                }
                return true;
            }
            swipeCandidate = false;
        }
        return super.dispatchTouchEvent(ev);
    }

    /** 点击输入框以上区域时收起键盘（单栏/双栏共用）。 */
    private void hideKeyboardOutsideComposer(MotionEvent ev) {
        if (composer == null || !composer.editText().isFocused()) return;
        int[] loc = new int[2];
        composer.getLocationInWindow(loc);
        if (ev.getY() < loc[1]) {
            Ui.hideKeyboard(composer.editText());
            composer.editText().clearFocus();
        }
    }

    /** True when the touch point sits on a horizontally scrollable child that can still scroll left. */
    private boolean hasHorizontalRoomLeft(View v, float x, float y) {
        if (!(v instanceof ViewGroup)) return false;
        ViewGroup group = (ViewGroup) v;
        int[] rootLoc = new int[2];
        if (root != null) root.getLocationInWindow(rootLoc);
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            int[] loc = new int[2];
            child.getLocationInWindow(loc);
            float cx = loc[0] - rootLoc[0];
            float cy = loc[1] - rootLoc[1];
            boolean inside = x >= cx && x <= cx + child.getWidth()
                    && y >= cy && y <= cy + child.getHeight();
            if (!inside) continue;
            if (child instanceof android.widget.HorizontalScrollView
                    && ((android.widget.HorizontalScrollView) child).canScrollHorizontally(-1)) {
                return true;
            }
            if (hasHorizontalRoomLeft(child, x, y)) return true;
        }
        return false;
    }
}
