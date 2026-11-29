package com.tidechat.app;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TimeZone;

/**
 * Owns one streaming reply: builds the Messages API request, folds content blocks
 * (thinking / web search / citations) into a Message, and publishes throttled UI snapshots.
 */
public class ChatEngine {
    public interface Listener {
        void onStarted(Conversation conversation, Message user, Message assistant);
        void onUpdate(Message assistant);
        void onFinished(Message assistant);
        void onError(Message assistant, ApiException error);
        void onTitle(String title);
    }

    private final Context context;
    private final Prefs prefs;
    private final Store store;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();

    private Conversation conversation;
    private Message userMessage;
    private Message assistant;
    private Listener listener;
    private ApiClient.Cancel cancel;

    private final StringBuilder content = new StringBuilder();
    private final StringBuilder thinking = new StringBuilder();
    private final List<Citation> citations = new ArrayList<>();
    private final List<SearchStep> steps = new ArrayList<>();
    /** 按事件顺序切分的片段：思考段 / 搜索段交替，最后整体写回 Message.segments。 */
    private final List<Message.Segment> segments = new ArrayList<>();
    private final Map<String, Integer> stepByTool = new HashMap<>();
    private final Map<Integer, String> blockKinds = new HashMap<>();
    private final Set<String> citationUrls = new HashSet<>();

    private boolean thinkingOpen;
    private long thinkingStartMs;
    private long thinkingTotalMs;
    /** 当前正在接收思考增量的段（可能已结束一段思考，等待新的段）。 */
    private Message.Segment currentThinkingSeg;
    /** 当前段本次思考运行的起始时间，0 表示未计时。 */
    private long segStartMs;
    /** 当前段已累计的思考毫秒数（同一段内思考可能被正文打断后继续）。 */
    private long segAccumMs;
    private boolean publishScheduled;
    private boolean finished;
    private boolean streaming;
    private String apiFormat = Prefs.FORMAT_ANTHROPIC;
    private String stopReason = "";
    private String title = "";
    private int inputTokens;
    private int outputTokens;
    private int cacheReadTokens;
    private int cacheCreateTokens;

    public ChatEngine(Context c, Prefs prefs, Store store) {
        this.context = c.getApplicationContext();
        this.prefs = prefs;
        this.store = store;
    }

    public boolean isStreaming() {
        return streaming;
    }

    public Message currentAssistant() {
        return assistant;
    }

    public void send(Conversation c, String text, String attachmentName, String attachmentText, Listener l) {
        send(c, text, attachmentName, attachmentText, "", l);
    }

    public void send(Conversation c, String text, String attachmentName, String attachmentText,
                     String imagePath, Listener l) {
        if (streaming) return;
        Message user = new Message();
        user.role = Message.ROLE_USER;
        user.content = text == null ? "" : text;
        user.attachmentName = attachmentName == null ? "" : attachmentName;
        user.attachmentText = attachmentText == null ? "" : attachmentText;
        user.imagePath = imagePath == null ? "" : imagePath;

        if (!c.hasTitle() && c.messages.isEmpty()) {
            c.title = titleFromText(user.content, user.attachmentName);
            if (l != null) l.onTitle(c.title);
        }
        c.model = prefs.model();
        c.thinking = prefs.thinking();
        c.search = prefs.search();
        c.messages.add(user);
        start(c, user, l);
    }

    public void regenerate(Conversation c, Listener l) {
        if (streaming) return;
        Message lastUser = null;
        for (int i = c.messages.size() - 1; i >= 0; i--) {
            Message m = c.messages.get(i);
            if (m.isUser()) {
                lastUser = m;
                break;
            }
        }
        if (lastUser == null) return;
        while (!c.messages.isEmpty() && !c.messages.get(c.messages.size() - 1).isUser()) {
            c.messages.remove(c.messages.size() - 1);
        }
        c.model = prefs.model();
        c.thinking = prefs.thinking();
        c.search = prefs.search();
        start(c, lastUser, l);
    }

    private void start(Conversation c, Message user, Listener l) {
        conversation = c;
        userMessage = user;
        listener = l;
        apiFormat = prefs.apiFormat();
        assistant = new Message();
        assistant.role = Message.ROLE_ASSISTANT;
        assistant.model = c.model;
        assistant.status = Message.STATUS_STREAMING;
        assistant.createdAt = System.currentTimeMillis();
        c.messages.add(assistant);
        c.updatedAt = System.currentTimeMillis();
        store.put(c);

        synchronized (lock) {
            content.setLength(0);
            thinking.setLength(0);
            citations.clear();
            steps.clear();
            segments.clear();
            stepByTool.clear();
            blockKinds.clear();
            citationUrls.clear();
            thinkingOpen = false;
            thinkingStartMs = 0;
            thinkingTotalMs = 0;
            currentThinkingSeg = null;
            segStartMs = 0;
            segAccumMs = 0;
            publishScheduled = false;
            finished = false;
            streaming = true;
            stopReason = "";
            title = "";
            inputTokens = 0;
            outputTokens = 0;
            cacheReadTokens = 0;
            cacheCreateTokens = 0;
        }

        if (l != null) l.onStarted(c, user, assistant);

        JSONObject body;
        try {
            body = buildRequest(c, user);
            DebugLog.log("request format=" + apiFormat + " model=" + c.model + " thinking=" + c.thinking
                    + " search=" + c.search + " history=" + c.messages.size()
                    + " keyLen=" + prefs.apiKey().length());
        } catch (Exception e) {
            DebugLog.log("buildRequest failed", e);
            finishOnMain(Message.STATUS_ERROR, new ApiException(ApiException.Kind.PROTOCOL, e.getMessage(), 0));
            return;
        }
        String key = prefs.apiKey();
        if (key == null || key.trim().isEmpty()) {
            finishOnMain(Message.STATUS_ERROR, new ApiException(ApiException.Kind.HTTP, "请先在设置中填写 API Key", 401));
            return;
        }
        cancel = ApiClient.stream(prefs.baseUrl(), key.trim(), body, apiFormat, new ApiClient.EventSink() {
            @Override
            public void onEvent(JSONObject event) {
                if (finished) return;
                handleEvent(event);
            }

            @Override
            public void onComplete() {
                finishOnMain(Message.STATUS_DONE, null);
            }

            @Override
            public void onFailure(ApiException e) {
                if (e.kind == ApiException.Kind.CANCELLED) {
                    finishOnMain(Message.STATUS_STOPPED, null);
                } else {
                    finishOnMain(Message.STATUS_ERROR, e);
                }
            }
        });
    }

    public void stop() {
        if (cancel != null) cancel.cancel();
    }

    private JSONObject buildRequest(Conversation c, Message currentUser) throws Exception {
        if (Prefs.FORMAT_OPENAI.equals(apiFormat)) return buildOpenAiRequest(c, currentUser);
        JSONObject body = new JSONObject();
        body.put("model", c.model);
        body.put("system", buildSystemPrompt(c));
        body.put("messages", buildMessages(c, currentUser));
        JSONObject thinkingObj = new JSONObject();
        thinkingObj.put("type", c.thinking ? "enabled" : "disabled");
        body.put("thinking", thinkingObj);
        body.put("stream", true);
        body.put("max_tokens", c.thinking ? 65536 : 8192);
        if (c.search) {
            JSONArray tools = new JSONArray();
            JSONObject search = new JSONObject();
            search.put("type", "deepseek_web_search");
            search.put("name", "deepseek_web_search");
            tools.put(search);
            JSONObject read = new JSONObject();
            read.put("type", "deepseek_read_url");
            read.put("name", "deepseek_read_url");
            tools.put(read);
            body.put("tools", tools);
        }
        if (prefs.autoTitle() && !hasPriorAssistant(c)) {
            JSONObject titleObj = new JSONObject();
            titleObj.put("enabled", true);
            body.put("title", titleObj);
        }
        if (prefs.safetyCheck()) {
            JSONObject safety = new JSONObject();
            safety.put("level", "high");
            body.put("safety_check", safety);
        }
        return body;
    }

    /**
     * OpenAI 兼容 /chat/completions 的请求体。
     * 注意：这里刻意不发送 Anthropic 专有的 thinking / tools / title / safety_check 字段，
     * 只发送 OpenAI 通用字段，避免严格的兼容服务因为未知参数返回 400。
     * —— 智能搜索开关在 OpenAI 格式下不发送 tools（界面开关保留，仅 Anthropic 生效）；
     * —— 自动标题、内容安全等级同样是 Anthropic 服务端特性，这里跳过；
     * —— 深度思考不发送 "thinking" 字段，DeepSeek 等模型的推理增量由
     *    reasoning_content 被动解析（见 handleOpenAiEvent）。
     */
    private JSONObject buildOpenAiRequest(Conversation c, Message currentUser) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", c.model);
        body.put("messages", buildOpenAiMessages(c, currentUser));
        body.put("stream", true);
        JSONObject streamOptions = new JSONObject();
        streamOptions.put("include_usage", true);
        body.put("stream_options", streamOptions);
        body.put("max_tokens", c.thinking ? 65536 : 8192);
        return body;
    }

    private boolean hasPriorAssistant(Conversation c) {
        for (Message m : c.messages) {
            if (m != assistant && !m.isUser()) return true;
        }
        return false;
    }

    /** One history message after filtering / attachment folding, before wire encoding. */
    private static final class PreparedMessage {
        final String role;
        final String text;
        final String imagePath;

        PreparedMessage(String role, String text, String imagePath) {
            this.role = role;
            this.text = text;
            this.imagePath = imagePath;
        }
    }

    /**
     * 两种协议共用的历史裁剪逻辑：最后 42 条、最多 3 张图、跳过空消息和失败的助手消息，
     * 把附件文本拼进正文，并去掉开头的 assistant 消息。
     */
    private List<PreparedMessage> prepareMessages(Conversation c, Message currentUser) {
        List<PreparedMessage> out = new ArrayList<>();
        int start = Math.max(0, c.messages.size() - 42);
        Set<String> withImage = new HashSet<>();
        int imageBudget = 3;
        for (int i = c.messages.size() - 1; i >= start && imageBudget > 0; i--) {
            Message m = c.messages.get(i);
            if (m == assistant || !m.isUser()) continue;
            if (m.imagePath == null || m.imagePath.isEmpty()) continue;
            if (!new File(m.imagePath).isFile()) continue;
            withImage.add(m.id);
            imageBudget--;
        }
        for (int i = start; i < c.messages.size(); i++) {
            Message m = c.messages.get(i);
            if (m == assistant || m.status == null) continue;
            if (m.status.equals(Message.STATUS_ERROR) && (m.content == null || m.content.isEmpty())) continue;
            boolean hasImage = withImage.contains(m.id);
            if (m.content == null || m.content.trim().isEmpty()) {
                if (!hasImage && !(m == currentUser && m.attachmentText != null && !m.attachmentText.isEmpty())) continue;
            }
            String role = m.isUser() ? "user" : "assistant";
            String text = m.content == null ? "" : m.content;
            if (m == currentUser && m.attachmentText != null && !m.attachmentText.isEmpty()) {
                String name = m.attachmentName == null || m.attachmentName.isEmpty() ? "file.txt" : m.attachmentName;
                text = (text.trim().isEmpty() ? "请阅读并分析这个文件。" : text)
                        + "\n\n<file name=\"" + name.replace("\"", "'") + "\">\n"
                        + m.attachmentText + "\n</file>";
            }
            if (text.isEmpty() && !hasImage) continue;
            out.add(new PreparedMessage(role, text, hasImage ? m.imagePath : ""));
        }
        while (!out.isEmpty() && "assistant".equals(out.get(0).role)) out.remove(0);
        return out;
    }

    /** Anthropic Messages：image 用 source{type:base64} 结构（保持原有行为）。 */
    private JSONArray buildMessages(Conversation c, Message currentUser) throws Exception {
        JSONArray arr = new JSONArray();
        for (PreparedMessage m : prepareMessages(c, currentUser)) {
            JSONObject o = new JSONObject();
            o.put("role", m.role);
            if (!m.imagePath.isEmpty()) {
                File file = new File(m.imagePath);
                JSONArray parts = new JSONArray();
                JSONObject image = new JSONObject();
                image.put("type", "image");
                JSONObject src = new JSONObject();
                src.put("type", "base64");
                src.put("media_type", ImagePicker.mediaTypeOf(file));
                src.put("data", ImagePicker.base64Of(file));
                image.put("source", src);
                parts.put(image);
                JSONObject textPart = new JSONObject();
                textPart.put("type", "text");
                textPart.put("text", m.text.trim().isEmpty() ? "请描述并分析这张图片。" : m.text);
                parts.put(textPart);
                o.put("content", parts);
            } else {
                o.put("content", m.text);
            }
            arr.put(o);
        }
        return arr;
    }

    /**
     * OpenAI 兼容：system 作为第一条 message；图片用 content-part 数组
     * {@code {"type":"image_url","image_url":{"url":"data:<mime>;base64,<...>"}}}。
     */
    private JSONArray buildOpenAiMessages(Conversation c, Message currentUser) throws Exception {
        JSONArray arr = new JSONArray();
        JSONObject system = new JSONObject();
        system.put("role", "system");
        system.put("content", buildSystemPrompt(c, true));
        arr.put(system);
        for (PreparedMessage m : prepareMessages(c, currentUser)) {
            JSONObject o = new JSONObject();
            o.put("role", m.role);
            if (!m.imagePath.isEmpty()) {
                File file = new File(m.imagePath);
                JSONArray parts = new JSONArray();
                JSONObject textPart = new JSONObject();
                textPart.put("type", "text");
                textPart.put("text", m.text.trim().isEmpty() ? "请描述并分析这张图片。" : m.text);
                parts.put(textPart);
                JSONObject image = new JSONObject();
                image.put("type", "image_url");
                JSONObject imageUrl = new JSONObject();
                imageUrl.put("url", "data:" + ImagePicker.mediaTypeOf(file) + ";base64," + ImagePicker.base64Of(file));
                image.put("image_url", imageUrl);
                parts.put(image);
                o.put("content", parts);
            } else {
                o.put("content", m.text);
            }
            arr.put(o);
        }
        return arr;
    }

    private String buildSystemPrompt(Conversation c) {
        return buildSystemPrompt(c, false);
    }

    private String buildSystemPrompt(Conversation c, boolean openAiFormat) {
        // 注意：system prompt 是每次请求的最长公共前缀，任何随时间变化的内容都会让
        // 整个上下文缓存失效。所以这里只放固定文本，把「当前日期」放到最后一行。
        String base = "你是 DeepSeek，由深度求索（DeepSeek）开发的 AI 助手。你聪明、可靠、乐于助人，"
                + "会像一位知识渊博且坦诚的朋友那样与用户交流。\n\n"
                + "回答准则：\n"
                + "1. 默认使用简体中文回答，除非用户使用其他语言或明确要求其他语言。\n"
                + "2. 先准确理解用户的真实意图；复杂问题先给出结论，再分点展开，必要时给出步骤、例子或代码。\n"
                + "3. 追求深度与准确性：不要用空泛的套话凑字数，不要重复问题，不要过度免责。\n"
                + "4. 涉及事实、新闻、价格、版本等可能变化的信息时，如果已提供联网搜索工具，应主动搜索并核对；"
                + "引用时使用可靠来源的链接，不要编造链接、数据或出处。\n"
                + "5. 代码要完整、可运行，使用围栏代码块并标注语言；数学公式使用标准 LaTeX（见下方格式约定）。\n"
                + "6. 不确定时明确说明不确定的部分，并给出验证方法；不要假装知道。\n"
                + "7. 当用户上传文件或图片时，基于内容作答，并在必要时指出其中的关键信息。\n"
                + "8. 保持自然、克制、有条理，避免机械的“首先/其次/最后”模板化表达。\n"
                + "\n输出格式约定（客户端会按此渲染，务必遵守）：\n"
                + "· 数学：行内公式 $...$，独立公式 $$...$$，写标准 LaTeX（\\frac{}{}、\\sqrt{}、^{}、_{}、\\sum、\\int、\\left(\\right)、\\begin{cases}…\\end{cases}、矩阵等）；不要用纯文本拼分数、根号或上下标；同一公式只输出一次（不要再附上 LaTeX 源码块）。\n"
                + "· 代码与命令：一律放进围栏代码块并标注语言（java、python、bash…）；终端命令用 bash，内容可直接复制执行。\n"
                + "· 图形：用户要流程图、思维导图、函数图像或散点图时，**不要用 ASCII 画**，改为输出一个围栏块：围栏的“语言标记”必须原样写成 flowchart / mindmap / plot / scatter 这四个词之一（**不要写 json、flow、mermaid**），块内只放合法 JSON（双引号、无注释、无尾逗号）：\n"
                + "  ```flowchart → {\"nodes\":[{\"id\":\"a\",\"label\":\"开始\",\"shape\":\"stadium\"},{\"id\":\"b\",\"label\":\"判断\",\"shape\":\"diamond\"}],\"edges\":[{\"from\":\"a\",\"to\":\"b\",\"label\":\"是\"}]}\n"
                + "  ```mindmap → {\"root\":\"中心主题\",\"children\":[{\"label\":\"分支\",\"children\":[{\"label\":\"子项\"}]}]}\n"
                + "  ```plot → {\"title\":\"y=sin(x)\",\"xmin\":-6.5,\"xmax\":6.5,\"xlabel\":\"x\",\"ylabel\":\"y\",\"functions\":[{\"expr\":\"sin(x)\",\"label\":\"sin x\"}]}\n"
                + "  ```scatter → {\"title\":\"数据分布\",\"series\":[{\"x\":[1,2,3,4],\"y\":[2,4,3,5],\"label\":\"样本\"}],\"grid\":true}\n"
                + "  plot/scatter 的 expr 只支持 + - * / ^、括号、变量 x、pi、e 以及 sin cos tan asin acos atan sinh cosh tanh sqrt abs ln log exp floor ceil round sign 等函数（弧度）。\n"
                + "· 文档：用户要 Word/Excel/PPT/PDF 时，先用两三句话说明结构，再输出一个文档围栏块：围栏语言标记写 docx、xlsx、pptx 或 pdf（**不要写 json**），内容是 JSON：\n"
                + "  {\"title\":\"标题\",\"subtitle\":\"可选\",\"sections\":[{\"heading\":\"一、目标\"},{\"text\":\"正文，可用 **粗体**\"},{\"bullets\":[\"要点\"],\"numbers\":[\"步骤\"],{\"table\":{\"header\":[\"列1\",\"列2\"],\"rows\":[[\"a\",\"1\"]]}},{\"pagebreak\":true}]}\n"
                + "  规模要小：sections ≤ 20 个，表格 rows ≤ 20、列 ≤ 6；先在聊天里给出要点，详细内容放进文档块。\n"
                + "  CSV / Markdown / TXT 文件直接用普通代码块（```csv / ```md / ```txt），用户可一键保存。\n"
                + "· 网页：用户要「网页 / 页子 / H5 / landing page / 小工具页面」时，输出一个 ```html 围栏块，块内是**单文件、可直接运行**的完整 HTML：\n"
                + "  - 必须包含 <!DOCTYPE html>、<head>（含 <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">）和 <body>；\n"
                + "  - 样式和脚本全部内联（<style> / <script>），不依赖本地文件；如需外部资源只用 CDN 且要能在离线时优雅降级；\n"
                + "  - 响应式、适配手机与平板，深色模式下不要出现大白底刺眼（可用 prefers-color-scheme 或跟随系统）；\n"
                + "  - 不要输出 markdown 之外的说明文字超过两句，正文尽量都在网页里；\n"
                + "  - 规模控制在 400 行以内，避免超长导致截断。\n";
        if (c.search && !openAiFormat) {
            base += "\n联网搜索已开启：遇到时效性问题时请使用 deepseek_web_search 工具；"
                    + "回答中标注来源，并在结尾列出参考链接。\n";
        }
        String custom = prefs.customSystemPrompt();
        if (custom != null && !custom.trim().isEmpty()) {
            base += "\n# 用户自定义偏好\n" + custom.trim() + "\n";
        }
        // 动态内容放在末尾：日期变化只会让尾部失效，前面的长前缀仍然命中缓存。
        SimpleDateFormat dateFmt = new SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA);
        dateFmt.setTimeZone(TimeZone.getDefault());
        base += "\n当前日期：" + dateFmt.format(new Date())
                + "（时区 " + TimeZone.getDefault().getID() + "）。\n";
        return base;
    }

    private void handleEvent(JSONObject e) {
        if (Prefs.FORMAT_OPENAI.equals(apiFormat)) {
            handleOpenAiEvent(e);
            return;
        }
        String type = e.optString("type");
        boolean changed = true;
        synchronized (lock) {
            if ("message_start".equals(type)) {
                JSONObject msg = e.optJSONObject("message");
                if (msg != null) {
                    JSONObject usage = msg.optJSONObject("usage");
                    if (usage != null) {
                        inputTokens = usage.optInt("input_tokens", inputTokens);
                        cacheReadTokens = usage.optInt("cache_read_input_tokens", cacheReadTokens);
                        cacheCreateTokens = usage.optInt("cache_creation_input_tokens", cacheCreateTokens);
                    }
                }
            } else if ("content_block_start".equals(type)) {
                int index = e.optInt("index", -1);
                JSONObject block = e.optJSONObject("content_block");
                if (block != null) {
                    String kind = block.optString("type");
                    blockKinds.put(index, kind);
                    if ("thinking".equals(kind)) {
                        appendThinkingSeparatorLocked();
                        ensureThinkingSegmentLocked();
                    } else if ("text".equals(kind)) {
                        closeThinking();
                    } else if ("server_tool_use".equals(kind)) {
                        addToolStep(block);
                    } else if ("web_search_tool_result".equals(kind)) {
                        attachSearchResult(block);
                    } else if ("web_fetch_tool_result".equals(kind)) {
                        attachFetchResult(block);
                    }
                }
            } else if ("content_block_delta".equals(type)) {
                int index = e.optInt("index", -1);
                JSONObject delta = e.optJSONObject("delta");
                if (delta != null) {
                    String dk = delta.optString("type");
                    if ("text_delta".equals(dk)) {
                        String text = delta.optString("text");
                        if (!text.isEmpty()) {
                            closeThinking();
                            content.append(text);
                        }
                    } else if ("thinking_delta".equals(dk)) {
                        String t = delta.optString("thinking");
                        if (!t.isEmpty()) {
                            // 兼容没有 content_block_start 的流：第一段增量时补分隔符并开始计时。
                            if (!thinkingOpen) appendThinkingSeparatorLocked();
                            Message.Segment seg = ensureThinkingSegmentLocked();
                            seg.text = seg.text + t;
                            thinking.append(t);
                        }
                    } else if ("citations_delta".equals(dk)) {
                        JSONObject cit = delta.optJSONObject("citation");
                        if (cit != null) addCitation(cit);
                    }
                }
            } else if ("content_block_stop".equals(type)) {
                int index = e.optInt("index", -1);
                if ("thinking".equals(blockKinds.get(index))) closeThinking();
            } else if ("message_delta".equals(type)) {
                JSONObject delta = e.optJSONObject("delta");
                if (delta != null) {
                    // 流末帧给出 stop_reason（end_turn / max_tokens / stop_sequence / tool_use / refusal）。
                    // 部分兼容服务会在没有 stop_reason 的 message_delta 里只带 usage，
                    // 因此空值不覆盖已有的有效值，避免最后一步把 max_tokens 冲掉。
                    String sr = str(delta, "stop_reason");
                    if (!sr.isEmpty()) stopReason = sr;
                    String t = delta.optString("title", "");
                    if (!t.isEmpty()) title = t;
                }
                JSONObject usage = e.optJSONObject("usage");
                if (usage != null) {
                    inputTokens = usage.optInt("input_tokens", inputTokens);
                    outputTokens = usage.optInt("output_tokens", outputTokens);
                    cacheReadTokens = usage.optInt("cache_read_input_tokens", cacheReadTokens);
                    cacheCreateTokens = usage.optInt("cache_creation_input_tokens", cacheCreateTokens);
                }
            } else {
                changed = false;
            }
            if (changed) schedulePublishLocked();
        }
    }

    /**
     * OpenAI 兼容流式 chunk 处理：
     * {@code choices[0].delta.content} → 正文；{@code choices[0].delta.reasoning_content}
     * （或 {@code reasoning}）→ 思考，复用 Anthropic thinking 的同一套状态，
     * 界面「深度思考」面板照常显示；末帧 {@code usage} → token / 缓存统计。
     * Anthropic 专有的 server_tool_use / web_search_tool_result 等事件不会出现在这里，
     * 无需也不应处理。
     */
    private void handleOpenAiEvent(JSONObject e) {
        boolean changed = false;
        synchronized (lock) {
            JSONArray choices = e.optJSONArray("choices");
            if (choices != null && choices.length() > 0) {
                JSONObject choice = choices.optJSONObject(0);
                if (choice != null) {
                    JSONObject delta = choice.optJSONObject("delta");
                    if (delta != null) {
                        String reasoning = str(delta, "reasoning_content");
                        if (reasoning.isEmpty()) reasoning = str(delta, "reasoning");
                        if (!reasoning.isEmpty()) {
                            if (!thinkingOpen) appendThinkingSeparatorLocked();
                            Message.Segment seg = ensureThinkingSegmentLocked();
                            seg.text = seg.text + reasoning;
                            thinking.append(reasoning);
                            changed = true;
                        }
                        String text = str(delta, "content");
                        if (!text.isEmpty()) {
                            closeThinking();
                            content.append(text);
                            changed = true;
                        }
                    }
                    String finish = str(choice, "finish_reason");
                    if (!finish.isEmpty()) {
                        stopReason = mapOpenAiFinishReason(finish);
                        changed = true;
                    }
                }
            }
            JSONObject usage = e.optJSONObject("usage");
            if (usage != null) {
                inputTokens = usage.optInt("prompt_tokens", inputTokens);
                outputTokens = usage.optInt("completion_tokens", outputTokens);
                // DeepSeek 风格：命中 / 未命中的 prompt token 数；OpenAI 风格另给 cached_tokens。
                if (!usage.isNull("prompt_cache_hit_tokens")) {
                    cacheReadTokens = usage.optInt("prompt_cache_hit_tokens", cacheReadTokens);
                } else {
                    JSONObject details = usage.optJSONObject("prompt_tokens_details");
                    if (details != null && !details.isNull("cached_tokens")) {
                        cacheReadTokens = details.optInt("cached_tokens", cacheReadTokens);
                    }
                }
                if (!usage.isNull("prompt_cache_miss_tokens")) {
                    cacheCreateTokens = usage.optInt("prompt_cache_miss_tokens", cacheCreateTokens);
                }
                changed = true;
            }
            if (changed) schedulePublishLocked();
        }
    }

    /**
     * OpenAI 兼容流的 finish_reason 映射到 Anthropic 的 stop_reason 词汇：
     * {@code length} 表示回答达到 max_tokens 上限被截断，映射为 {@code max_tokens}，
     * 界面据此显示「继续生成」；其余取值（stop / tool_calls / content_filter …）原样保留。
     */
    private static String mapOpenAiFinishReason(String finish) {
        if ("length".equals(finish)) return "max_tokens";
        return finish;
    }

    /** optString 遇到 JSON null 会返回 "null"，这里统一当成空串。 */
    private static String str(JSONObject o, String key) {
        if (o == null || o.isNull(key)) return "";
        return o.optString(key, "");
    }

    private void addToolStep(JSONObject block) {
        JSONObject input = block.optJSONObject("input");
        SearchStep step = new SearchStep();
        step.kind = block.optString("kind", "search");
        if (input != null) {
            String action = input.optString("action");
            if ("search".equals(action)) {
                JSONArray queries = input.optJSONArray("queries");
                if (queries != null) {
                    for (int i = 0; i < queries.length(); i++) {
                        String q = queries.optString(i);
                        if (!q.isEmpty()) step.queries.add(q);
                    }
                }
                step.label = step.queries.isEmpty() ? "搜索网页" : step.queries.get(0);
            } else if ("open_page".equals(action)) {
                step.url = input.optString("url");
                step.label = "打开 " + hostOf(step.url);
            } else if ("find_in_page".equals(action)) {
                step.url = input.optString("url");
                step.label = "查找 “" + input.optString("pattern") + "”";
            } else if ("read_link".equals(action)) {
                step.url = input.optString("url");
                step.label = "阅读 " + hostOf(step.url);
            }
        }
        if (step.label.isEmpty()) step.label = "联网搜索";
        // 搜索段与全量 searchSteps 共用同一个 SearchStep 实例：后续 web_search_tool_result /
        // web_fetch_tool_result 只改这个对象，两边都能看到，顺序也与事件到达顺序一致。
        Message.Segment seg = ensureSearchSegmentLocked();
        stepByTool.put(block.optString("id"), steps.size());
        steps.add(step);
        seg.steps.add(step);
    }

    private void attachSearchResult(JSONObject block) {
        Integer idx = stepByTool.get(block.optString("tool_use_id"));
        if (idx == null || idx < 0 || idx >= steps.size()) return;
        SearchStep step = steps.get(idx);
        JSONArray arr = block.optJSONArray("content");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                if ("web_search_result".equals(item.optString("type"))) {
                    SearchResult r = new SearchResult();
                    r.title = item.optString("title");
                    r.url = item.optString("url");
                    r.site = item.optString("site_name");
                    r.snippet = item.optString("snippet");
                    step.results.add(r);
                } else if ("web_search_tool_result_error".equals(item.optString("type"))) {
                    step.failed = true;
                }
            }
        }
        step.done = true;
    }

    private void attachFetchResult(JSONObject block) {
        Integer idx = stepByTool.get(block.optString("tool_use_id"));
        if (idx == null || idx < 0 || idx >= steps.size()) return;
        SearchStep step = steps.get(idx);
        JSONObject contentObj = block.optJSONObject("content");
        if (contentObj != null) {
            String type = contentObj.optString("type");
            if ("web_fetch_result".equals(type)) {
                String url = contentObj.optString("url");
                if (!url.isEmpty()) step.url = url;
                JSONObject doc = contentObj.optJSONObject("content");
                if (doc != null) {
                    String pageTitle = doc.optString("title");
                    if (!pageTitle.isEmpty()) step.label = "已阅读：" + pageTitle;
                }
            } else {
                step.failed = true;
            }
        }
        step.done = true;
    }

    private void addCitation(JSONObject cit) {
        String url = cit.optString("url");
        if (url.isEmpty() || citationUrls.contains(url)) return;
        citationUrls.add(url);
        Citation c = new Citation(url, cit.optString("title"), hostOf(url));
        citations.add(c);
        content.append("[").append(citations.size()).append("]");
    }

    private void closeThinking() {
        if (!thinkingOpen) return;
        thinkingOpen = false;
        long now = System.currentTimeMillis();
        if (thinkingStartMs > 0) {
            thinkingTotalMs += now - thinkingStartMs;
            thinkingStartMs = 0;
        }
        // 每段独立计时：结束这段思考时把该段自己的用时写进 Segment.seconds。
        if (currentThinkingSeg != null) {
            if (segStartMs > 0) segAccumMs += now - segStartMs;
            segStartMs = 0;
            currentThinkingSeg.seconds = secondsOf(segAccumMs);
        }
    }

    private static int secondsOf(long ms) {
        return ms > 0 ? Math.max(1, Math.round(ms / 1000f)) : 0;
    }

    /** 最后一段；还没有分段时返回 null。调用方须持有 lock。 */
    private Message.Segment lastSegmentLocked() {
        return segments.isEmpty() ? null : segments.get(segments.size() - 1);
    }

    /**
     * 取当前思考增量要写入的段：最后一段不是思考段时新建一段（被搜索打断后的新思考另起一段），
     * 并开始/继续该段的独立计时。调用方须持有 lock。
     */
    private Message.Segment ensureThinkingSegmentLocked() {
        Message.Segment seg = lastSegmentLocked();
        if (seg == null || !Message.Segment.TYPE_THINKING.equals(seg.type)) {
            seg = Message.Segment.thinking("", 0);
            segments.add(seg);
            currentThinkingSeg = seg;
            segAccumMs = 0;
            segStartMs = 0;
        } else {
            currentThinkingSeg = seg;
        }
        if (!thinkingOpen) {
            thinkingOpen = true;
            thinkingStartMs = System.currentTimeMillis();
            segStartMs = thinkingStartMs;
        }
        return seg;
    }

    /**
     * 新的思考块开始时，把旧的全量拼接里的 "\n\n" 分隔符同步补进当前思考段，
     * 保证 Segment.text 与 Message.thinking 的对应片段一致。调用方须持有 lock。
     */
    private void appendThinkingSeparatorLocked() {
        if (thinking.length() == 0) return;
        thinking.append("\n\n");
        Message.Segment seg = lastSegmentLocked();
        if (seg != null && Message.Segment.TYPE_THINKING.equals(seg.type)
                && seg.text != null && !seg.text.isEmpty()) {
            seg.text = seg.text + "\n\n";
        }
    }

    /**
     * 取当前搜索事件要写入的段：最后一段已经是搜索段就并入（连续搜索步骤同一面板），
     * 否则新开一个搜索段；新开时说明思考被打断，先结算这段思考的用时。调用方须持有 lock。
     */
    private Message.Segment ensureSearchSegmentLocked() {
        Message.Segment seg = lastSegmentLocked();
        if (seg != null && Message.Segment.TYPE_SEARCH.equals(seg.type)) return seg;
        closeThinking();
        seg = Message.Segment.search();
        segments.add(seg);
        return seg;
    }

    private void schedulePublishLocked() {
        if (publishScheduled || finished) return;
        publishScheduled = true;
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (finished) return;
                synchronized (lock) {
                    publishScheduled = false;
                    if (finished) return;
                    copyInto(assistant);
                }
                assistant.status = Message.STATUS_STREAMING;
                if (listener != null) listener.onUpdate(assistant);
            }
        }, 70);
    }

    private void copyInto(Message m) {
        m.content = content.toString();
        m.thinking = thinking.toString();
        long total = thinkingTotalMs + (thinkingOpen && thinkingStartMs > 0 ? System.currentTimeMillis() - thinkingStartMs : 0);
        m.thinkingSeconds = total > 0 ? Math.max(1, Math.round(total / 1000f)) : 0;
        m.citations = new ArrayList<>(citations);
        m.searchSteps = copySteps(steps);
        m.segments = copySegments(segments);
        m.inputTokens = inputTokens;
        m.outputTokens = outputTokens;
        m.cacheReadTokens = cacheReadTokens;
        m.cacheCreateTokens = cacheCreateTokens;
        if (conversation != null) m.model = conversation.model;
        // 流结束时 finishOnMain 也会调用本方法，stop_reason 在这里落到 Message 上，
        // 界面据此判断是否需要显示「继续生成」（max_tokens 截断）。
        m.stopReason = stopReason;
    }

    /** 深拷贝片段，避免 UI 拿到正在被流式线程改写的对象。 */
    private List<Message.Segment> copySegments(List<Message.Segment> src) {
        List<Message.Segment> out = new ArrayList<>();
        for (Message.Segment s : src) {
            Message.Segment n = new Message.Segment();
            n.type = s.type;
            n.text = s.text;
            n.seconds = s.seconds;
            n.steps = copySteps(s.steps);
            out.add(n);
        }
        return out;
    }

    private List<SearchStep> copySteps(List<SearchStep> src) {
        List<SearchStep> out = new ArrayList<>();
        for (SearchStep s : src) {
            SearchStep n = new SearchStep();
            n.kind = s.kind;
            n.label = s.label;
            n.url = s.url;
            n.queries = new ArrayList<>(s.queries);
            n.results = new ArrayList<>(s.results);
            n.done = s.done;
            n.failed = s.failed;
            out.add(n);
        }
        return out;
    }

    private void finishOnMain(String status, ApiException error) {
        synchronized (lock) {
            if (finished) return;
            finished = true;
            closeThinking();
            copyInto(assistant);
            assistant.status = status;
            assistant.error = error == null ? "" : error.friendly();
            if (error != null && error.isAuth()) {
                assistant.content = "";
            }
            if ("refusal".equals(stopReason)) {
                assistant.content = "抱歉，这个问题我无法回答。";
                assistant.thinking = "";
                assistant.segments = new ArrayList<>();
                assistant.citations.clear();
            }
            if (stopReason == null) stopReason = "";
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                streaming = false;
                if (listener != null) listener.onTitle(conversation.title);
                if (!title.isEmpty() && !conversation.titleCustom) {
                    conversation.title = title;
                    if (listener != null) listener.onTitle(title);
                }
                conversation.updatedAt = System.currentTimeMillis();
                if (store.get(conversation.id) != null) {
                    store.put(conversation);
                    store.setLastOpenId(conversation.id);
                }
                if (Message.STATUS_ERROR.equals(status) && error != null) {
                    if (listener != null) listener.onError(assistant, error);
                } else {
                    if (listener != null) listener.onFinished(assistant);
                }
            }
        });
    }

    private static String titleFromText(String text, String attachmentName) {
        String t = text == null ? "" : text.trim().replaceAll("\\s+", " ");
        if (t.isEmpty()) {
            t = attachmentName == null || attachmentName.isEmpty() ? "新对话" : attachmentName;
        }
        if (t.length() > 18) t = t.substring(0, 18) + "…";
        return t;
    }

    public static String hostOf(String url) {
        if (url == null) return "";
        try {
            String u = url;
            int i = u.indexOf("://");
            if (i >= 0) u = u.substring(i + 3);
            int slash = u.indexOf('/');
            if (slash >= 0) u = u.substring(0, slash);
            if (u.startsWith("www.")) u = u.substring(4);
            return u;
        } catch (Exception e) {
            return "";
        }
    }
}
