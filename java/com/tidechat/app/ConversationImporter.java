package com.tidechat.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/**
 * 把用户从 DeepSeek 官方导出的对话文件（JSON / Markdown / 纯文本）解析成 {@link Conversation} 列表。
 *
 * <p>设计原则：只读、容错、绝不向外抛异常。真实导出格式五花八门，所以按 JSON → Markdown → 纯文本
 * 的顺序依次尝试；任何一步失败都只影响该步，最终失败时用中文 error 说明原因。</p>
 *
 * <p>支持：</p>
 * <ul>
 *   <li>JSON：外层可以是数组，也可以包在 conversations / chats / data / history / items / sessions
 *       等对象里（大小写不敏感，递归下钻）；兼容 OpenAI/Anthropic 风格的 content parts 数组、
 *       thinking/reasoning 字段、秒/毫秒/微秒/ISO8601 时间。</li>
 *   <li>Markdown：用 #/## 分对话，用 **User** / **DeepSeek** / ## 我 / ## DeepSeek 等标记切消息，
 *       兼容本 App 自己 asMarkdown() 导出的 "> 深度思考" 引用块。</li>
 *   <li>纯文本：You: / User: / 你： / DeepSeek: / Assistant: / AI: 行首标记（行首可选 **）。</li>
 * </ul>
 *
 * <p>限制：单文件 20MB；单会话最多 2000 条消息（超出截断并写入 {@link Result#warning}）；
 * 不沿用导出文件里的会话 id（导入后统一生成新 UUID，避免和本地已有会话撞车）。</p>
 */
public final class ConversationImporter {
    /** 单文件上限（UTF-8 字节数）。 */
    public static final int MAX_BYTES = 20 * 1024 * 1024;
    /** 单会话消息上限，超出只保留前 N 条。 */
    public static final int MAX_MESSAGES_PER_CONVERSATION = 2000;
    /** 单条消息思考内容上限（字符）。 */
    public static final int MAX_THINKING_CHARS = 20000;
    /** 标题兜底时截取的首条用户消息字数。 */
    private static final int TITLE_FALLBACK_CHARS = 20;
    /** 递归查找包裹结构时的最大深度，防止畸形文件把栈打爆。 */
    private static final int MAX_JSON_DEPTH = 10;

    /** 可能的“会话列表”键，按优先级排列。 */
    private static final String[] SESSION_KEYS = {
        "conversations", "conversation_list", "chat_sessions", "chatSessions", "chats",
        "dialogs", "sessions", "history", "items", "data", "records", "list"
    };

    /** 可能的“消息列表”键，按优先级排列。 */
    private static final String[] MESSAGE_KEYS = {
        "messages", "chat_messages", "chatMessages", "message_list", "messageList",
        "history", "items", "log", "turns", "parts"
    };

    /** 会话 / 消息的标题键。 */
    private static final String[] TITLE_KEYS = {"title", "name", "topic", "subject"};

    /** 时间键（秒 / 毫秒 / ISO8601 字符串都支持）。 */
    private static final String[] TIME_KEYS = {
        "created_at", "createdAt", "create_time", "createTime", "timestamp", "time"
    };

    /** 消息正文字段。 */
    private static final String[] CONTENT_KEYS = {"content", "text", "message", "value", "parts"};

    /** 思考字段。 */
    private static final String[] THINKING_KEYS = {
        "thinking", "reasoning", "reasoning_content", "reasoningContent", "thinking_content"
    };

    /** 角色字段。 */
    private static final String[] ROLE_KEYS = {"role", "author", "from", "sender", "speaker"};

    /** ISO8601 / 常见日期时间格式，按从精确到宽松排列。 */
    private static final String[] ISO_PATTERNS = {
        "yyyy-MM-dd'T'HH:mm:ss.SSSXXX",
        "yyyy-MM-dd'T'HH:mm:ssXXX",
        "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd'T'HH:mm",
        "yyyy-MM-dd HH:mm:ss.SSSXXX",
        "yyyy-MM-dd HH:mm:ssXXX",
        "yyyy-MM-dd HH:mm:ss.SSS",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy-MM-dd",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd HH:mm",
        "yyyy/MM/dd",
        "yyyy年MM月dd日 HH:mm:ss",
        "yyyy年MM月dd日"
    };

    private ConversationImporter() {
    }

    /** 解析结果。成功时 {@link #error} 为空串；失败时 {@link #error} 为中文原因。 */
    public static final class Result {
        /** 解析出的会话，可能为空列表。 */
        public final List<Conversation> conversations;
        /** 总消息数（所有会话相加）。 */
        public final int messageCount;
        /** 识别到的格式描述，如 "DeepSeek JSON"、"ChatGPT conversations.json"、"Markdown"、"纯文本"。 */
        public final String format;
        /** 解析失败 / 无法识别时的中文原因；成功时为空串。 */
        public final String error;
        /** 非致命提示（如消息超限被截断）；成功且无提示时为空串。 */
        public final String warning;

        private Result(List<Conversation> conversations, int messageCount, String format, String error, String warning) {
            this.conversations = conversations;
            this.messageCount = messageCount;
            this.format = format == null ? "" : format;
            this.error = error == null ? "" : error;
            this.warning = warning == null ? "" : warning;
        }
    }

    /** 容错解析入口；任何异常都在内部吞掉并转成中文 error。 */
    public static Result parse(String raw) {
        return new Impl().run(raw);
    }

    /** 给导入结果一个安全的会话 id（避免和现有 id 撞车时可调，返回新 UUID 字符串）。 */
    public static String newId() {
        return UUID.randomUUID().toString();
    }

    // =====================================================================================
    // 解析实现
    // =====================================================================================

    private static final class Impl {
        private int truncatedConversations;
        private int truncatedMessages;
        private int skippedRoleMessages;
        private int skippedChatGptSessions;

        Result run(String raw) {
            try {
                if (raw == null) {
                    return fail("", "文件内容为空，请重新选择 DeepSeek 导出的对话文件");
                }
                String text = stripBom(raw);
                if (text.trim().isEmpty()) {
                    return fail("", "文件内容为空，请重新选择 DeepSeek 导出的对话文件");
                }
                // 快速拒绝：UTF-8 字节数不小于 UTF-16 字符数
                if (text.length() > MAX_BYTES) {
                    return fail("", "文件过大，单文件上限 20MB，请拆分后再导入");
                }
                long bytes = utf8Length(text);
                if (bytes > MAX_BYTES) {
                    return fail("", "文件过大（" + formatSize(bytes) + "），单文件上限 20MB，请拆分后再导入");
                }

                String trimmed = text.trim();
                char first = trimmed.charAt(0);

                // 1) JSON：任意包裹结构
                if (first == '{' || first == '[') {
                    JsonOutcome jo = parseJson(trimmed);
                    if (jo != null) {
                        List<Conversation> convs = clean(jo.conversations);
                        if (!convs.isEmpty()) {
                            return success(convs, jo.format);
                        }
                        String msg = jo.error;
                        if (msg == null || msg.isEmpty()) {
                            msg = "识别到 " + jo.format + "，但没有可导入的对话（消息为空，或字段结构不兼容）";
                        }
                        return fail(jo.format, msg);
                    }
                }

                // 2) Markdown 兜底
                List<Conversation> md = clean(parseMarkdown(text));
                if (!md.isEmpty()) {
                    return success(md, "Markdown");
                }

                // 3) 纯文本兜底
                List<Conversation> plain = clean(parsePlainText(text));
                if (!plain.isEmpty()) {
                    return success(plain, "纯文本");
                }

                String detail = "";
                if (first == '{' || first == '[') {
                    detail = "；文件看起来是 JSON，但没找到对话内容";
                }
                return fail("", "无法识别的文件格式，请确认是 DeepSeek 导出的对话 JSON"
                        + "（也支持含对话的 Markdown/纯文本）" + detail + "，或检查文件是否完整");
            } catch (Throwable t) {
                return fail("", "解析失败（" + errorText(t) + "），请确认是 DeepSeek 导出的对话文件，或检查文件是否完整");
            }
        }

        private Result success(List<Conversation> list, String format) {
            int count = 0;
            for (Conversation c : list) {
                if (c != null && c.messages != null) {
                    count += c.messages.size();
                }
            }
            return new Result(Collections.unmodifiableList(list), count, format, "", buildWarning());
        }

        private Result fail(String format, String error) {
            return new Result(Collections.<Conversation>emptyList(), 0, format, error, buildWarning());
        }

        private String buildWarning() {
            StringBuilder sb = new StringBuilder();
            if (truncatedConversations > 0) {
                appendWarning(sb, "有 " + truncatedConversations + " 个会话的消息超过 "
                        + MAX_MESSAGES_PER_CONVERSATION + " 条，已截断（共丢弃 " + truncatedMessages + " 条）");
            }
            if (skippedRoleMessages > 0) {
                appendWarning(sb, "已跳过 " + skippedRoleMessages + " 条无法识别角色（如 system/tool）的消息");
            }
            if (skippedChatGptSessions > 0) {
                appendWarning(sb, "已跳过 " + skippedChatGptSessions + " 个 ChatGPT 结构的会话");
            }
            return sb.toString();
        }

        private static void appendWarning(StringBuilder sb, String text) {
            if (text == null || text.isEmpty()) return;
            if (sb.length() > 0) sb.append("；");
            sb.append(text);
        }

        // ---------------------------------------------------------------------------------
        // JSON
        // ---------------------------------------------------------------------------------

        private JsonOutcome parseJson(String text) {
            JsonOutcome out = new JsonOutcome();
            Object root;
            try {
                root = text.charAt(0) == '{' ? (Object) new JSONObject(text) : (Object) new JSONArray(text);
            } catch (Throwable t) {
                out.format = "JSON";
                out.error = "JSON 格式有误（" + errorText(t) + "），请确认文件完整";
                return out;
            }

            List<JSONObject> sessions = findSessions(root, 0);

            // 顶层直接是消息数组：当成唯一一个会话
            if (sessions.isEmpty() && root instanceof JSONArray && looksLikeMessageArray((JSONArray) root)) {
                JSONObject wrap = new JSONObject();
                try {
                    wrap.put("messages", root);
                } catch (JSONException ignored) {
                    // put 一个数组不会失败，这里只是防御
                }
                sessions = new ArrayList<>();
                sessions.add(wrap);
            }

            if (sessions.isEmpty()) {
                if (root instanceof JSONObject) {
                    JSONObject obj = (JSONObject) root;
                    if (obj.optJSONObject("mapping") != null) {
                        out.format = "ChatGPT conversations.json";
                        out.error = "识别到 ChatGPT conversations.json 结构，本导入器只支持 DeepSeek 导出的对话，暂不支持该格式";
                        return out;
                    }
                    if (hasKnownContainerKey(obj)) {
                        out.format = "DeepSeek JSON";
                        out.error = "JSON 结构已识别，但没有可导入的对话（可能是空导出，或消息字段不兼容）";
                        return out;
                    }
                }
                out.format = "JSON";
                out.error = "JSON 中没有找到对话数组（支持 conversations/chats/data/history/items/sessions 等包裹方式）";
                return out;
            }

            int mappingCount = 0;
            for (JSONObject s : sessions) {
                if (s == null) continue;
                if (messageArray(s) == null && s.optJSONObject("mapping") != null) {
                    mappingCount++;
                    continue;
                }
                Conversation c = toConversation(s);
                if (c != null) out.conversations.add(c);
            }

            if (mappingCount > 0) {
                skippedChatGptSessions += mappingCount;
                if (out.conversations.isEmpty()) {
                    out.format = "ChatGPT conversations.json";
                    out.error = "识别到 ChatGPT conversations.json 结构，本导入器只支持 DeepSeek 导出的对话，暂不支持该格式";
                    return out;
                }
            }

            out.format = "DeepSeek JSON";
            return out;
        }

        /** 把一个会话对象转成 Conversation；没有可用消息时返回 null。 */
        private Conversation toConversation(JSONObject s) {
            JSONArray msgs = messageArray(s);
            if (msgs == null || msgs.length() == 0) {
                return null;
            }
            long now = System.currentTimeMillis();
            long parsedCreated = optTime(s, TIME_KEYS);
            boolean hasCreated = parsedCreated > 0;
            long created = hasCreated ? parsedCreated : now;

            Conversation c = new Conversation();
            c.id = newId();
            c.createdAt = created;
            c.updatedAt = created;

            // 模型 / 思考 / 联网开关：导出里有就用，没有保持默认
            String model = optString(s, "model", "model_name", "modelName");
            if (model != null && !model.isEmpty()) {
                c.model = model;
            }
            Object thinkingFlag = getValue(s, "thinking", "enable_thinking", "enableThinking");
            if (thinkingFlag instanceof Boolean) {
                c.thinking = ((Boolean) thinkingFlag).booleanValue();
            }
            Object searchFlag = getValue(s, "search", "web_search", "enable_search", "enableSearch");
            if (searchFlag instanceof Boolean) {
                c.search = ((Boolean) searchFlag).booleanValue();
            }

            int total = msgs.length();
            int limit = Math.min(total, MAX_MESSAGES_PER_CONVERSATION);
            if (total > limit) {
                truncatedConversations++;
                truncatedMessages += (total - limit);
            }

            List<Message> list = new ArrayList<>();
            List<String> orphanTexts = new ArrayList<>();
            String firstUser = "";
            long fallbackTime = created;
            long lastTime = created;

            for (int i = 0; i < limit; i++) {
                Object item = msgs.opt(i);
                if (!(item instanceof JSONObject)) {
                    // 纯字符串等无法判断角色的内容先攒着，实在没有消息时兜底成一条用户消息
                    String text = extractText(item).trim();
                    if (!text.isEmpty()) orphanTexts.add(text);
                    continue;
                }
                JSONObject mo = (JSONObject) item;
                String role = roleOf(mo);
                String content = extractText(getValue(mo, CONTENT_KEYS)).trim();
                String thinking = extractText(getValue(mo, THINKING_KEYS)).trim();
                if (thinking.isEmpty()) {
                    thinking = thinkingFromParts(mo);
                }
                if (content.isEmpty() && thinking.isEmpty()) {
                    continue;
                }
                if (role == null) {
                    skippedRoleMessages++;
                    if (!content.isEmpty()) orphanTexts.add(content);
                    continue;
                }
                long mtime = optTime(mo, TIME_KEYS);
                if (mtime <= 0) {
                    mtime = fallbackTime + 1;
                }
                fallbackTime = Math.max(fallbackTime, mtime);
                lastTime = Math.max(lastTime, mtime);

                Message m = new Message();
                m.id = newId();
                m.role = role;
                m.content = content;
                if (thinking.length() > MAX_THINKING_CHARS) {
                    thinking = thinking.substring(0, MAX_THINKING_CHARS);
                }
                m.thinking = thinking;
                m.createdAt = mtime;
                m.status = Message.STATUS_DONE;
                list.add(m);
                if (Message.ROLE_USER.equals(role) && firstUser.isEmpty()) {
                    firstUser = content;
                }
            }

            if (list.isEmpty()) {
                if (orphanTexts.isEmpty()) {
                    return null;
                }
                Message m = new Message();
                m.id = newId();
                m.role = Message.ROLE_USER;
                m.content = joinText(orphanTexts, "\n\n");
                m.createdAt = created;
                m.status = Message.STATUS_DONE;
                list.add(m);
                firstUser = m.content;
            }

            c.messages = list;
            if (!hasCreated) {
                // 会话本身没有时间：用第一条消息的时间兜底
                c.createdAt = list.get(0).createdAt;
            }
            c.updatedAt = Math.max(c.createdAt, lastTime);
            c.title = titleOf(s, firstUser);
            return c;
        }

        private String titleOf(JSONObject s, String firstUser) {
            String title = optString(s, TITLE_KEYS);
            if (title != null) {
                title = title.replace('\r', ' ').replace('\n', ' ').trim();
            }
            if (title == null || title.isEmpty()) {
                title = fallbackTitle(firstUser);
            }
            return title;
        }

        // ---------------------------------------------------------------------------------
        // Markdown
        // ---------------------------------------------------------------------------------

        /**
         * Markdown 兜底：非角色标题（# / ##）开新对话，角色标记（**User**、## Assistant、## 我 等）开新消息。
         * 只有至少 2 条消息且同时出现 user / assistant 时才认为解析成功。
         */
        private List<Conversation> parseMarkdown(String text) {
            String[] lines = text.split("\r\n|\r|\n", -1);
            Transcript t = new Transcript();
            for (int i = 0; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.isEmpty()) {
                    t.blankLine();
                    continue;
                }
                StringBuilder inline = new StringBuilder();
                String role = matchMarkdownRole(line, inline);
                if (role != null) {
                    t.startMessage(role);
                    if (inline.length() > 0) {
                        t.appendBody(inline.toString());
                    }
                    continue;
                }
                Heading heading = headingOf(line);
                if (heading != null) {
                    // 只把 1~2 级标题当对话分界；而且标题后紧跟角色标记才算，
                    // 避免把回复正文里的小标题误判成新对话。
                    boolean boundary = heading.level <= 2
                            && (t.current == null || nextNonBlankIsRoleMarker(lines, i));
                    if (boundary) {
                        t.endConversation();
                        t.nextTitle = heading.text;
                    } else {
                        t.appendBody(lines[i]);
                    }
                    continue;
                }
                if (isHorizontalRule(line)) {
                    if (nextNonBlankIsRoleMarker(lines, i)) {
                        t.endConversation();
                    }
                    continue;
                }
                if (t.isThinkingHeader(line)) {
                    t.beginThinking();
                    continue;
                }
                if (t.consumeThinkingLine(line)) {
                    continue;
                }
                t.appendBody(lines[i]);
            }

            List<Conversation> out = t.finish();
            if (t.messageCount < 2 || t.userCount == 0 || t.assistantCount == 0) {
                return new ArrayList<>();
            }
            return out;
        }

        // ---------------------------------------------------------------------------------
        // 纯文本
        // ---------------------------------------------------------------------------------

        /** 纯文本兜底：按 You: / User: / 你： / DeepSeek: / Assistant: / AI: 行首标记切分。 */
        private List<Conversation> parsePlainText(String text) {
            String[] lines = text.split("\r\n|\r|\n", -1);
            Transcript t = new Transcript();
            for (String raw : lines) {
                StringBuilder inline = new StringBuilder();
                String role = matchPlainRole(raw, inline);
                if (role != null) {
                    t.startMessage(role);
                    if (inline.length() > 0) {
                        t.appendBody(inline.toString());
                    }
                } else {
                    t.appendBody(raw);
                }
            }
            List<Conversation> out = t.finish();
            if (t.messageCount < 2 || t.userCount == 0 || t.assistantCount == 0) {
                return new ArrayList<>();
            }
            return out;
        }

        // ---------------------------------------------------------------------------------
        // 结果清理
        // ---------------------------------------------------------------------------------

        /** 跳过空会话、空消息，补齐标题 / 时间。 */
        private List<Conversation> clean(List<Conversation> list) {
            List<Conversation> out = new ArrayList<>();
            if (list == null) return out;
            for (Conversation c : list) {
                if (c == null || c.messages == null) continue;
                List<Message> kept = new ArrayList<>();
                for (Message m : c.messages) {
                    if (m == null) continue;
                    String content = m.content == null ? "" : m.content;
                    String thinking = m.thinking == null ? "" : m.thinking;
                    if (content.trim().isEmpty() && thinking.trim().isEmpty()) continue;
                    m.content = content;
                    m.thinking = thinking;
                    if (m.role == null || m.role.isEmpty()) continue;
                    if (m.id == null || m.id.isEmpty()) m.id = newId();
                    kept.add(m);
                }
                if (kept.isEmpty()) continue;
                c.messages = kept;
                if (c.id == null || c.id.isEmpty()) c.id = newId();

                String title = c.title == null ? "" : c.title.trim();
                if (title.isEmpty() || "新对话".equals(title)) {
                    c.title = fallbackTitle(firstUserContent(kept));
                } else {
                    c.title = title;
                }

                long created = c.createdAt > 0 ? c.createdAt : System.currentTimeMillis();
                c.createdAt = created;
                long last = created;
                for (Message m : kept) {
                    if (m.createdAt > last) last = m.createdAt;
                }
                c.updatedAt = last;
                out.add(c);
            }
            return out;
        }
    }

    // =====================================================================================
    // JSON 结构识别
    // =====================================================================================

    private static final class JsonOutcome {
        String format = "";
        String error = "";
        final List<Conversation> conversations = new ArrayList<>();
    }

    /** 从任意根节点递归找会话对象；找不到返回空列表。 */
    private static List<JSONObject> findSessions(Object node, int depth) {
        if (depth > MAX_JSON_DEPTH) return new ArrayList<>();
        if (node instanceof JSONObject) {
            return findSessionsInObject((JSONObject) node, depth);
        }
        if (node instanceof JSONArray) {
            JSONArray arr = (JSONArray) node;
            if (looksLikeSessionArray(arr, true)) {
                return copyObjects(arr);
            }
            return findSessionsInArray(arr, depth);
        }
        return new ArrayList<>();
    }

    private static List<JSONObject> findSessionsInObject(JSONObject obj, int depth) {
        List<JSONObject> out = new ArrayList<>();
        if (obj == null || depth > MAX_JSON_DEPTH) return out;

        // 自身就是一个带消息数组的会话对象
        JSONArray ownMessages = messageArray(obj);
        if (ownMessages != null && !looksLikeSessionArray(ownMessages, false)) {
            out.add(obj);
            return out;
        }

        List<String> keys = keysOf(obj);

        // 1) 先按约定的包裹键（大小写不敏感，按优先级）
        for (String name : SESSION_KEYS) {
            String key = findKey(keys, name);
            if (key == null) continue;
            Object value = obj.opt(key);
            if (value instanceof JSONArray) {
                JSONArray arr = (JSONArray) value;
                if (looksLikeSessionArray(arr, true)) {
                    return copyObjects(arr);
                }
                List<JSONObject> nested = findSessionsInArray(arr, depth + 1);
                if (!nested.isEmpty()) return nested;
            } else if (value instanceof JSONObject) {
                List<JSONObject> nested = findSessionsInObject((JSONObject) value, depth + 1);
                if (!nested.isEmpty()) return nested;
            }
        }

        // 2) 再扫描其余键，容忍 "export"/"data"/"payload" 之类不认识的包裹名
        for (String key : keys) {
            if (isSessionKey(key) || isMessageKey(key)) continue;
            Object value = obj.opt(key);
            if (value instanceof JSONArray) {
                List<JSONObject> nested = findSessionsInArray((JSONArray) value, depth + 1);
                if (!nested.isEmpty()) return nested;
            } else if (value instanceof JSONObject) {
                List<JSONObject> nested = findSessionsInObject((JSONObject) value, depth + 1);
                if (!nested.isEmpty()) return nested;
            }
        }
        return out;
    }

    private static List<JSONObject> findSessionsInArray(JSONArray arr, int depth) {
        List<JSONObject> out = new ArrayList<>();
        if (arr == null || depth > MAX_JSON_DEPTH) return out;
        if (looksLikeSessionArray(arr, false)) {
            return copyObjects(arr);
        }
        // 消息数组不用再往下钻
        if (looksLikeMessageArray(arr)) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            Object value = arr.opt(i);
            if (value instanceof JSONObject) {
                JSONObject o = (JSONObject) value;
                if (roleOf(o) != null) continue; // 消息对象，不是会话
                List<JSONObject> nested = findSessionsInObject(o, depth + 1);
                if (!nested.isEmpty()) return nested;
            } else if (value instanceof JSONArray) {
                List<JSONObject> nested = findSessionsInArray((JSONArray) value, depth + 1);
                if (!nested.isEmpty()) return nested;
            }
        }
        return out;
    }

    /**
     * 判断数组里是不是会话对象列表。
     *
     * @param allowTitleOnly true 时“只有标题、没有消息”的空会话也算（用于已知包裹键）；
     *                       深度探测时用 false，避免把引用列表之类误判成会话列表。
     */
    private static boolean looksLikeSessionArray(JSONArray arr, boolean allowTitleOnly) {
        if (arr == null || arr.length() == 0) return false;
        int objects = 0;
        int sessionLike = 0;
        int limit = Math.min(arr.length(), 5);
        for (int i = 0; i < limit; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            objects++;
            if (messageArray(o) != null || o.optJSONObject("mapping") != null) {
                sessionLike++;
            } else if (allowTitleOnly
                    && optString(o, TITLE_KEYS) != null
                    && roleOf(o) == null) {
                sessionLike++;
            }
        }
        return objects > 0 && sessionLike == objects;
    }

    /** 判断数组是不是消息列表（元素都带 role + 正文字段）。 */
    private static boolean looksLikeMessageArray(JSONArray arr) {
        if (arr == null || arr.length() == 0) return false;
        int objects = 0;
        int messageLike = 0;
        int limit = Math.min(arr.length(), 5);
        for (int i = 0; i < limit; i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            objects++;
            if (roleOf(o) != null && getValue(o, CONTENT_KEYS) != null) {
                messageLike++;
            }
        }
        return objects > 0 && messageLike == objects;
    }

    /** 取会话对象里的消息数组，兼容多包一层 chat / conversation / data 的情况。 */
    private static JSONArray messageArray(JSONObject s) {
        if (s == null) return null;
        Object value = getValue(s, MESSAGE_KEYS);
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            return looksLikeSessionArray(arr, false) ? null : arr;
        }
        JSONObject inner = asObject(getValue(s, "chat", "conversation", "data", "dialog"));
        if (inner != null) {
            Object innerValue = getValue(inner, MESSAGE_KEYS);
            if (innerValue instanceof JSONArray) {
                JSONArray arr = (JSONArray) innerValue;
                return looksLikeSessionArray(arr, false) ? null : arr;
            }
        }
        // data / chat 本身就是消息数组
        for (String key : new String[]{"chat", "conversation", "data", "dialog"}) {
            Object raw = getValue(s, key);
            if (raw instanceof JSONArray && looksLikeMessageArray((JSONArray) raw)) {
                return (JSONArray) raw;
            }
        }
        return null;
    }

    private static boolean hasKnownContainerKey(JSONObject obj) {
        List<String> keys = keysOf(obj);
        for (String key : keys) {
            boolean known = isSessionKey(key) || isMessageKey(key);
            if (known && obj.optJSONArray(key) != null) return true;
        }
        return false;
    }

    private static boolean isSessionKey(String key) {
        if (key == null) return false;
        for (String name : SESSION_KEYS) {
            if (name.equalsIgnoreCase(key)) return true;
        }
        return false;
    }

    private static boolean isMessageKey(String key) {
        if (key == null) return false;
        for (String name : MESSAGE_KEYS) {
            if (name.equalsIgnoreCase(key)) return true;
        }
        return false;
    }

    private static List<JSONObject> copyObjects(JSONArray arr) {
        List<JSONObject> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null) out.add(o);
        }
        return out;
    }

    // =====================================================================================
    // 通用 JSON / 文本取值
    // =====================================================================================

    private static List<String> keysOf(JSONObject o) {
        List<String> keys = new ArrayList<>();
        if (o == null) return keys;
        Iterator<String> it = o.keys();
        while (it.hasNext()) {
            keys.add(it.next());
        }
        return keys;
    }

    private static String findKey(List<String> keys, String name) {
        for (String key : keys) {
            if (key.equalsIgnoreCase(name)) return key;
        }
        return null;
    }

    /** 按候选名字取值，先精确匹配，再大小写不敏感匹配。 */
    private static Object getValue(JSONObject o, String... names) {
        if (o == null || names == null) return null;
        for (String name : names) {
            if (name != null && o.has(name)) {
                return o.opt(name);
            }
        }
        List<String> keys = keysOf(o);
        for (String name : names) {
            if (name == null) continue;
            for (String key : keys) {
                if (key.equalsIgnoreCase(name)) {
                    return o.opt(key);
                }
            }
        }
        return null;
    }

    private static JSONObject asObject(Object value) {
        return value instanceof JSONObject ? (JSONObject) value : null;
    }

    /** 取第一个是字符串的候选字段。 */
    private static String optString(JSONObject o, String... names) {
        Object value = getValue(o, names);
        if (value == null || value == JSONObject.NULL) return null;
        if (value instanceof String) return ((String) value).trim();
        if (value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        return null;
    }

    /** 把任意 content / text 结构转成纯文本（兼容 content parts 数组与对象）。 */
    private static String extractText(Object value) {
        if (value == null || value == JSONObject.NULL) return "";
        if (value instanceof String) return (String) value;
        if (value instanceof Number || value instanceof Boolean) return String.valueOf(value);
        if (value instanceof JSONArray) {
            JSONArray arr = (JSONArray) value;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                Object item = arr.opt(i);
                if (item == null || item == JSONObject.NULL) continue;
                if (item instanceof JSONObject) {
                    JSONObject part = (JSONObject) item;
                    String type = optString(part, "type");
                    if (type != null && !isTextPartType(type)) continue;
                    String text = extractText(getValue(part, "text", "content", "body", "blocks", "parts"));
                    sb.append(text);
                } else if (item instanceof String) {
                    sb.append((String) item);
                } else {
                    sb.append(extractText(item));
                }
            }
            return sb.toString();
        }
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            return extractText(getValue(obj, "text", "content", "body", "blocks", "parts", "message"));
        }
        return "";
    }

    private static boolean isTextPartType(String type) {
        return "text".equalsIgnoreCase(type)
                || "input_text".equalsIgnoreCase(type)
                || "output_text".equalsIgnoreCase(type)
                || "markdown".equalsIgnoreCase(type);
    }

    /** 从 content parts 里提取 thinking 类型的内容（Anthropic 风格导出）。 */
    private static String thinkingFromParts(JSONObject message) {
        Object content = getValue(message, CONTENT_KEYS);
        if (!(content instanceof JSONArray)) return "";
        JSONArray arr = (JSONArray) content;
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject part = arr.optJSONObject(i);
            if (part == null) continue;
            String type = optString(part, "type");
            if (type == null) continue;
            if (!"thinking".equalsIgnoreCase(type) && !"reasoning".equalsIgnoreCase(type)) continue;
            String text = extractText(getValue(part, "thinking", "text", "reasoning", "content"));
            if (text.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(text);
        }
        return sb.toString();
    }

    // =====================================================================================
    // 角色识别
    // =====================================================================================

    private static String roleOf(JSONObject message) {
        Object value = getValue(message, ROLE_KEYS);
        if (value instanceof JSONObject) {
            value = getValue((JSONObject) value, "role", "type", "name");
        }
        if (value == null || value == JSONObject.NULL) return null;
        return normalizeRole(String.valueOf(value));
    }

    /** user/human/me → USER；assistant/ai/bot/deepseek/model → ASSISTANT；其余返回 null。 */
    private static String normalizeRole(String raw) {
        if (raw == null) return null;
        String role = raw.trim().toLowerCase(Locale.ROOT);
        while (role.endsWith(":") || role.endsWith("：")) {
            role = role.substring(0, role.length() - 1).trim();
        }
        if (role.isEmpty()) return null;
        if ("user".equals(role) || "human".equals(role) || "me".equals(role)
                || "you".equals(role) || "我".equals(role) || "用户".equals(role)
                || "提问者".equals(role)) {
            return Message.ROLE_USER;
        }
        if ("assistant".equals(role) || "ai".equals(role) || "bot".equals(role)
                || "deepseek".equals(role) || "model".equals(role) || "gpt".equals(role)
                || "chatgpt".equals(role) || "助手".equals(role)
                || "deepseek ai".equals(role) || "deepseek-assistant".equals(role)) {
            return Message.ROLE_ASSISTANT;
        }
        return null;
    }

    // =====================================================================================
    // Markdown / 纯文本行解析
    // =====================================================================================

    private static final class Heading {
        final int level;
        final String text;

        Heading(int level, String text) {
            this.level = level;
            this.text = text;
        }
    }

    /** 解析 ATX 标题（# ~ ######），不是标题返回 null。 */
    private static Heading headingOf(String line) {
        String text = line.trim();
        int level = 0;
        while (level < text.length() && level < 6 && text.charAt(level) == '#') {
            level++;
        }
        if (level == 0) return null;
        if (level >= text.length()) return new Heading(level, "");
        char next = text.charAt(level);
        if (next != ' ' && next != '\t') return null;
        return new Heading(level, text.substring(level + 1).trim());
    }

    /**
     * 识别 Markdown 角色标记行：**User**、**User:**、**你**、## Assistant、### 我 等。
     * 命中时返回角色，inline 里追加标记行自带的正文；未命中返回 null。
     */
    private static String matchMarkdownRole(String line, StringBuilder inline) {
        String text = line.trim();
        if (text.isEmpty()) return null;

        // 先剥掉 Markdown 标题前缀
        int level = 0;
        while (level < text.length() && text.charAt(level) == '#') {
            level++;
        }
        if (level > 0) {
            if (level >= text.length()) return null;
            char next = text.charAt(level);
            if (next != ' ' && next != '\t') return null; // #标签 之类不是标题
            text = text.substring(level + 1).trim();
            if (text.isEmpty()) return null;
        }

        String label = null;
        String rest = "";
        if (text.startsWith("**") || text.startsWith("__")) {
            String mark = text.substring(0, 2);
            int end = text.indexOf(mark, 2);
            if (end > 2) {
                label = text.substring(2, end).trim();
                rest = text.substring(end + 2).trim();
            }
        } else if (text.startsWith("*") || text.startsWith("_")) {
            char mark = text.charAt(0);
            int end = text.indexOf(mark, 1);
            if (end > 1) {
                label = text.substring(1, end).trim();
                rest = text.substring(end + 1).trim();
            }
        }
        if (label == null) {
            // 没有粗体/斜体包装：整行就是标签（## User / ## 我 之类）
            label = text;
        }
        String role = normalizeRole(label);
        if (role == null) return null;
        while (rest.startsWith(":") || rest.startsWith("：")) {
            rest = rest.substring(1).trim();
        }
        if (inline != null && !rest.isEmpty()) {
            inline.append(rest);
        }
        return role;
    }

    /**
     * 识别纯文本角色行：You: / User: / 你： / DeepSeek: / Assistant: / AI:（行首可选 **）。
     */
    private static String matchPlainRole(String rawLine, StringBuilder inline) {
        String text = rawLine.trim();
        if (text.isEmpty()) return null;

        String label = null;
        String rest = "";
        if (text.startsWith("**")) {
            int end = text.indexOf("**", 2);
            if (end > 2) {
                label = text.substring(2, end).trim();
                rest = text.substring(end + 2).trim();
            }
        }

        if (label != null) {
            if (rest.startsWith(":") || rest.startsWith("：")) {
                rest = rest.substring(1).trim();
            } else if (!(label.endsWith(":") || label.endsWith("："))) {
                // **User** 后面没有冒号 → 更像 Markdown 标记，不是纯文本格式
                return null;
            }
        } else {
            int colon = indexOfColon(text);
            if (colon <= 0) return null;
            label = text.substring(0, colon).trim();
            rest = text.substring(colon + 1).trim();
        }

        String role = normalizeRole(label);
        if (role == null) return null;
        if (inline != null && !rest.isEmpty()) {
            inline.append(rest);
        }
        return role;
    }

    private static int indexOfColon(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ':' || c == '：') return i;
        }
        return -1;
    }

    /** 标题后面紧跟（允许空行）一个角色标记，才认为这是对话分界标题。 */
    private static boolean nextNonBlankIsRoleMarker(String[] lines, int from) {
        for (int i = from + 1; i < lines.length; i++) {
            String text = lines[i].trim();
            if (text.isEmpty()) continue;
            return matchMarkdownRole(text, null) != null;
        }
        return false;
    }

    private static boolean isHorizontalRule(String line) {
        String text = line.trim();
        if (text.length() < 3) return false;
        char mark = text.charAt(0);
        if (mark != '-' && mark != '*' && mark != '_') return false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == mark) continue;
            if (Character.isWhitespace(c)) continue;
            return false;
        }
        return true;
    }

    // =====================================================================================
    // Markdown / 纯文本共用的会话装配器
    // =====================================================================================

    private static final class Transcript {
        final List<Conversation> conversations = new ArrayList<>();
        int messageCount;
        int userCount;
        int assistantCount;

        Conversation current;
        String nextTitle = "";
        private Message pending;
        private final StringBuilder body = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();
        private boolean inThinking;

        Conversation ensureCurrent() {
            if (current == null) {
                current = new Conversation();
                current.id = newId();
                long now = System.currentTimeMillis();
                current.createdAt = now;
                current.updatedAt = now;
                String title = nextTitle == null ? "" : nextTitle.trim();
                if (!title.isEmpty()) {
                    current.title = title;
                }
                nextTitle = "";
            }
            return current;
        }

        void startMessage(String role) {
            flushPending();
            pending = new Message();
            pending.role = role;
            pending.status = Message.STATUS_DONE;
        }

        void appendBody(String line) {
            if (pending == null) return;
            if (inThinking) {
                inThinking = false;
            }
            if (body.length() > 0) {
                body.append('\n');
            }
            body.append(line);
        }

        void blankLine() {
            if (pending == null) return;
            if (inThinking) {
                inThinking = false;
                return;
            }
            if (body.length() > 0) {
                body.append('\n');
            }
        }

        void beginThinking() {
            if (pending == null) return;
            inThinking = true;
            thinking.setLength(0);
        }

        boolean consumeThinkingLine(String line) {
            if (!inThinking) return false;
            String text = line.trim();
            if (!text.startsWith(">")) {
                inThinking = false;
                return false;
            }
            String quote = text.substring(1);
            if (quote.startsWith(" ")) {
                quote = quote.substring(1);
            }
            if (thinking.length() > 0) {
                thinking.append('\n');
            }
            thinking.append(quote);
            return true;
        }

        /** 是否是 "> 深度思考" 这类思考块开头（本 App 的 asMarkdown() 导出格式）。 */
        boolean isThinkingHeader(String line) {
            if (pending == null || !Message.ROLE_ASSISTANT.equals(pending.role) || inThinking || body.length() > 0) {
                return false;
            }
            String text = line.trim();
            if (!text.startsWith(">")) return false;
            String quote = text.substring(1).trim();
            quote = quote.replace("*", "").trim();
            if (quote.startsWith("深度思考") || quote.startsWith("思考过程") || quote.startsWith("思考")) {
                return true;
            }
            String lower = quote.toLowerCase(Locale.ROOT);
            return lower.startsWith("thinking") || lower.startsWith("reasoning");
        }

        void flushPending() {
            if (pending == null) return;
            Message m = pending;
            pending = null;
            inThinking = false;
            String content = body.toString().trim();
            String think = thinking.toString().trim();
            body.setLength(0);
            thinking.setLength(0);
            if (content.isEmpty() && think.isEmpty()) {
                return;
            }
            Conversation c = ensureCurrent();
            m.content = content;
            m.thinking = think.length() > MAX_THINKING_CHARS ? think.substring(0, MAX_THINKING_CHARS) : think;
            m.status = Message.STATUS_DONE;
            long time = Math.max(System.currentTimeMillis(), c.createdAt + messageCount);
            m.createdAt = time;
            c.messages.add(m);
            messageCount++;
            if (m.isUser()) {
                userCount++;
            } else if (Message.ROLE_ASSISTANT.equals(m.role)) {
                assistantCount++;
            }
        }

        void endConversation() {
            flushPending();
            if (current != null && !current.messages.isEmpty()) {
                if (current.title == null || current.title.trim().isEmpty() || "新对话".equals(current.title)) {
                    current.title = fallbackTitle(firstUserContent(current.messages));
                }
                long last = current.createdAt;
                for (Message m : current.messages) {
                    if (m.createdAt > last) last = m.createdAt;
                }
                current.updatedAt = last;
                conversations.add(current);
            }
            current = null;
            nextTitle = "";
        }

        List<Conversation> finish() {
            endConversation();
            return conversations;
        }
    }

    // =====================================================================================
    // 时间解析
    // =====================================================================================

    private static long optTime(JSONObject o, String... keys) {
        return parseTime(getValue(o, keys));
    }

    /** 秒 / 毫秒 / 微秒 / 纳秒数字，或 ISO8601 / 常见日期字符串 → 毫秒时间戳；无法识别返回 0。 */
    private static long parseTime(Object value) {
        if (value == null || value == JSONObject.NULL) return 0;
        try {
            if (value instanceof Number) {
                return normalizeEpoch(((Number) value).doubleValue());
            }
            if (value instanceof Boolean) return 0;
            String text = String.valueOf(value).trim();
            if (text.isEmpty()) return 0;
            boolean numeric = true;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (!((c >= '0' && c <= '9') || c == '.' || c == '-')) {
                    numeric = false;
                    break;
                }
            }
            if (numeric) {
                if (text.indexOf('.') >= 0) {
                    return normalizeEpoch(Double.parseDouble(text));
                }
                try {
                    return normalizeEpoch(Long.parseLong(text));
                } catch (NumberFormatException e) {
                    return normalizeEpoch(Double.parseDouble(text));
                }
            }
            return parseIsoTime(text);
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static long normalizeEpoch(double raw) {
        if (raw <= 0) return 0;
        double millis;
        if (raw < 100_000_000_000d) {
            millis = raw * 1000d;                    // 秒（含小数秒）
        } else if (raw >= 100_000_000_000_000_000d) {
            millis = raw / 1_000_000d;               // 纳秒
        } else if (raw >= 100_000_000_000_000d) {
            millis = raw / 1_000d;                   // 微秒
        } else {
            millis = raw;                            // 毫秒
        }
        long result = (long) millis;
        // 只接受 2000-01-01 ~ 2100-01-01，过滤明显不是时间戳的数字
        if (result < 946_684_800_000L || result > 4_102_444_800_000L) return 0;
        return result;
    }

    private static long parseIsoTime(String raw) {
        String text = raw.trim();
        if (text.isEmpty()) return 0;
        if (text.endsWith("z")) {
            text = text.substring(0, text.length() - 1) + "Z";
        }
        // +0800 → +08:00，方便 XXX 解析
        int n = text.length();
        if (n >= 6) {
            char sign = text.charAt(n - 5);
            if ((sign == '+' || sign == '-')
                    && Character.isDigit(text.charAt(n - 4))
                    && Character.isDigit(text.charAt(n - 3))
                    && Character.isDigit(text.charAt(n - 2))
                    && Character.isDigit(text.charAt(n - 1))) {
                text = text.substring(0, n - 2) + ":" + text.substring(n - 2);
            }
        }
        // 小数秒超过 3 位时截断（SimpleDateFormat 只认毫秒）
        text = text.replaceAll("(\\.\\d{3})\\d+", "$1");
        for (String pattern : ISO_PATTERNS) {
            try {
                SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
                format.setLenient(false);
                if (pattern.indexOf('X') >= 0 || pattern.indexOf('Z') >= 0) {
                    format.setTimeZone(TimeZone.getTimeZone("UTC"));
                }
                Date date = format.parse(text);
                if (date != null) {
                    long time = date.getTime();
                    if (time > 0) return time;
                }
            } catch (Throwable ignored) {
                // 换下一个格式
            }
        }
        return 0;
    }

    // =====================================================================================
    // 杂项
    // =====================================================================================

    private static String fallbackTitle(String text) {
        if (text == null) return "导入的对话";
        String oneLine = text.replace('\r', ' ').replace('\n', ' ').trim();
        StringBuilder sb = new StringBuilder();
        boolean lastSpace = false;
        for (int i = 0; i < oneLine.length(); i++) {
            char c = oneLine.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!lastSpace) sb.append(' ');
                lastSpace = true;
            } else {
                sb.append(c);
                lastSpace = false;
            }
        }
        String title = sb.toString();
        if (title.length() > TITLE_FALLBACK_CHARS) {
            title = title.substring(0, TITLE_FALLBACK_CHARS);
        }
        return title.isEmpty() ? "导入的对话" : title;
    }

    private static String firstUserContent(List<Message> list) {
        if (list != null) {
            for (Message m : list) {
                if (m != null && m.isUser()) return m.content;
            }
            for (Message m : list) {
                if (m != null) return m.content;
            }
        }
        return "";
    }

    private static String joinText(List<String> parts, String separator) {
        StringBuilder sb = new StringBuilder();
        if (parts != null) {
            for (String part : parts) {
                if (part == null || part.isEmpty()) continue;
                if (sb.length() > 0) sb.append(separator);
                sb.append(part);
            }
        }
        return sb.toString();
    }

    private static String stripBom(String text) {
        if (text != null && !text.isEmpty() && text.charAt(0) == '\uFEFF') {
            return text.substring(1);
        }
        return text;
    }

    /** 按 UTF-8 计算字节数（不额外分配大数组）。 */
    private static long utf8Length(String text) {
        long length = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x80) {
                length += 1;
            } else if (c < 0x800) {
                length += 2;
            } else if (Character.isHighSurrogate(c) && i + 1 < text.length()
                    && Character.isLowSurrogate(text.charAt(i + 1))) {
                length += 4;
                i++;
            } else {
                length += 3;
            }
        }
        return length;
    }

    private static String formatSize(long bytes) {
        if (bytes >= 1024L * 1024L) {
            return String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0));
        }
        if (bytes >= 1024L) {
            return String.format(Locale.US, "%.1fKB", bytes / 1024.0);
        }
        return bytes + "B";
    }

    private static String errorText(Throwable t) {
        if (t == null) return "未知错误";
        String message = t.getMessage();
        if (message == null || message.trim().isEmpty()) {
            return t.getClass().getSimpleName();
        }
        message = message.trim();
        if (message.length() > 120) {
            message = message.substring(0, 120) + "…";
        }
        return message;
    }
}