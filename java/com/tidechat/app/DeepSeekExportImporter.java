package com.tidechat.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.TimeZone;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * 读取 DeepSeek 官方导出的 ZIP（{@code manifest.json} + {@code chat_session_index.json}
 * + {@code chat_sessions/<uuid>.json}）并转换成 {@link Conversation} 列表。
 *
 * <p>真实导出格式（export_format_version=3）：</p>
 * <ul>
 *   <li>会话文件：{@code {"id","title","pinned","current_message_id","inserted_at","updated_at","messages":[…]}}</li>
 *   <li>消息：{@code {"id","parent_id","role":"USER"|"ASSISTANT","status","thinking_enabled",
 *       "search_enabled","accumulated_token_usage","inserted_at","fragments":[…]}}</li>
 *   <li>片段：REQUEST / THINK / RESPONSE / TOOL_SEARCH / TOOL_OPEN / CONTENT_RISK / FILE。</li>
 * </ul>
 *
 * <p>设计原则：</p>
 * <ul>
 *   <li><b>流式</b>：用 {@link ZipInputStream} 逐个 entry 处理，不在内存里保留整个 ZIP 的
 *       解压结果；每个会话读完即释放。图片等无关 entry 直接跳过。</li>
 *   <li><b>隐私</b>：{@code user.json} 含 user_id / email / mobile / oauth_profiles 等个人身份信息，
 *       这里连内容都不读，也绝不写入任何结果对象。</li>
 *   <li><b>容错</b>：单个会话解析失败只记 warning 并继续；只有“ZIP 里没有 chat_sessions”
 *       才整体报 error。未知的 export_format_version 只给 warning，仍按当前结构尝试。</li>
 *   <li><b>数量控制</b>：maxSessions&gt;0 时用按 updatedAt 排序的小顶堆只保留最新 N 个，
 *       比当前堆顶旧的会话连 JSON 都不解析；内存只与 N 相关。</li>
 * </ul>
 *
 * <p>限制：单个会话文件上限 {@link #MAX_SESSION_BYTES}（超出只记 warning 并跳过）；
 * 单个会话最多 {@link #MAX_MESSAGES_PER_CONVERSATION} 条消息（超出截断）；引用最多
 * {@link #MAX_CITATIONS} 条。所有时间都转成毫秒时间戳，解析失败用当前时间兜底。</p>
 */
public final class DeepSeekExportImporter {
    /** 给 byte[] 重载用的整体大小上限：512MB。 */
    public static final int MAX_BYTES = 512 * 1024 * 1024;
    /** 单个会话 JSON 的大小上限，防止异常 ZIP 把内存打爆。 */
    public static final int MAX_SESSION_BYTES = 32 * 1024 * 1024;
    /** 单会话消息上限，超出只保留前 N 条并在 warning 里说明。 */
    private static final int MAX_MESSAGES_PER_CONVERSATION = 2000;
    /** 单条消息最多保留的引用数。 */
    private static final int MAX_CITATIONS = 20;
    /** warning 里最多列出的失败会话路径数。 */
    private static final int MAX_FAILED_PATHS = 3;
    /** 标题兜底截取的首条用户消息字符数。 */
    private static final int TITLE_FALLBACK_CHARS = 20;
    /** 当前已知的导出格式版本；其它版本只警告不拒绝。 */
    private static final int CURRENT_EXPORT_VERSION = 3;
    /** 会话文件开头的快速扫描窗口：真实导出的 updated_at 在 messages 之前。 */
    private static final int QUICK_UPDATE_SCAN = 64 * 1024;
    /** manifest.json 读取上限。 */
    private static final int MAX_MANIFEST_BYTES = 64 * 1024;
    /** 无时区 ISO 时间 / 老式日期格式的兜底解析格式。 */
    private static final String[] LOCAL_TIME_PATTERNS = {
        "yyyy-MM-dd'T'HH:mm:ss.SSS",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss.SSS",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd",
        "yyyy/MM/dd HH:mm:ss",
        "yyyy/MM/dd"
    };
    /** 更新时间倒序（导入结果按它排序）。 */
    private static final Comparator<Conversation> DESC_UPDATED = new Comparator<Conversation>() {
        @Override
        public int compare(Conversation a, Conversation b) {
            return Long.compare(b.updatedAt, a.updatedAt);
        }
    };

    private DeepSeekExportImporter() {
    }

    /** 解析结果。成功时 {@link #error} 为空串；失败时 {@link #error} 为中文原因。 */
    public static final class Result {
        /** 解析出的会话，已按 updatedAt 倒序；失败时为空列表。 */
        public final List<Conversation> conversations;
        /** ZIP 里的会话总数（chat_sessions/*.json 的 entry 数，与是否导入成功无关）。 */
        public final int totalSessions;
        /** 实际生成的对象数。 */
        public final int imported;
        /** 所有导入会话的消息总数。 */
        public final int messageCount;
        /** 失败原因（中文）；成功时为空串。 */
        public final String error;
        /** 非致命提示（如跳过 user.json、截断、单会话失败）；没有时为空串。 */
        public final String warning;

        private Result(List<Conversation> conversations, int totalSessions, int imported,
                       int messageCount, String error, String warning) {
            this.conversations = conversations;
            this.totalSessions = totalSessions;
            this.imported = imported;
            this.messageCount = messageCount;
            this.error = error == null ? "" : error;
            this.warning = warning == null ? "" : warning;
        }
    }

    /** 读取 DeepSeek 官方导出的 ZIP。maxSessions&lt;=0 表示全部导入。 */
    public static Result parse(InputStream zipIn, int maxSessions) {
        if (zipIn == null) {
            return new Result(Collections.<Conversation>emptyList(), 0, 0, 0,
                    "没有收到 ZIP 数据，请重新选择 DeepSeek 官方导出的文件", "");
        }
        return new Impl(maxSessions).run(zipIn);
    }

    /** 便捷重载：给 byte[]；内部大小上限 512MB，超出报错。 */
    public static Result parse(byte[] zipBytes, int maxSessions) {
        if (zipBytes == null || zipBytes.length == 0) {
            return new Result(Collections.<Conversation>emptyList(), 0, 0, 0,
                    "文件内容为空，请重新选择 DeepSeek 官方导出的 ZIP 文件", "");
        }
        if (zipBytes.length > MAX_BYTES) {
            return new Result(Collections.<Conversation>emptyList(), 0, 0, 0,
                    "文件过大（" + formatSize(zipBytes.length) + "），上限 512MB，请拆分后再导入", "");
        }
        return parse(new ByteArrayInputStream(zipBytes), maxSessions);
    }

    // =====================================================================================
    // 解析实现
    // =====================================================================================

    private static final class Impl {
        private final int maxSessions;
        /** maxSessions<=0 时直接收集全部会话。 */
        private final List<Conversation> all;
        /** maxSessions>0 时的小顶堆：只保留 updatedAt 最新的 N 个。 */
        private final PriorityQueue<Conversation> recent;
        private final List<String> failedPaths = new ArrayList<>();

        private int totalSessions;
        private int failedSessions;
        private int tooLargeSessions;
        private int truncatedConversations;
        private int truncatedMessages;
        private boolean skippedUserJson;
        private boolean sawChatSessions;
        private boolean sawManifest;
        private String manifestWarning = "";
        /** ZipInputStream 无法继续遍历（如 STORED + data descriptor 的图片条目）时的提示。 */
        private String unsupportedEntryWarning = "";

        Impl(int maxSessions) {
            this.maxSessions = maxSessions;
            if (maxSessions > 0) {
                all = null;
                recent = new PriorityQueue<>(Math.min(maxSessions, 64) + 1, new Comparator<Conversation>() {
                    @Override
                    public int compare(Conversation a, Conversation b) {
                        return Long.compare(a.updatedAt, b.updatedAt);
                    }
                });
            } else {
                all = new ArrayList<>();
                recent = null;
            }
        }

        Result run(InputStream zipIn) {
            try {
                ZipInputStream zis = new ZipInputStream(new BufferedInputStream(zipIn, 64 * 1024));
                // 不关闭 zis：它会连带关闭调用方传进来的流，流的生命周期交给调用方管理。
                String entryFailure = "";
                while (true) {
                    ZipEntry entry;
                    try {
                        entry = zis.getNextEntry();
                    } catch (Throwable t) {
                        // 真实导出包末尾的图片是 STORED + data descriptor，ZipInputStream 无法遍历这种条目。
                        // 已经读到会话时就此收尾，不让一张图片毁掉整个导入。
                        entryFailure = errorText(t);
                        break;
                    }
                    if (entry == null) break;
                    String name = entry.getName();
                    if (name == null || entry.isDirectory()) continue;
                    if (name.indexOf('\\') >= 0) name = name.replace('\\', '/');
                    if ("user.json".equals(name)) {
                        // 隐私红线：export 里的 user.json 含 user_id / email / mobile / oauth_profiles，
                        // 连内容都不读取，更不写入任何结果对象。
                        skippedUserJson = true;
                        continue;
                    }
                    if ("manifest.json".equals(name)) {
                        readManifest(zis);
                        continue;
                    }
                    // chat_session_index.json 只是列表元数据，逐会话文件才是数据源，直接跳过。
                    if (!isSessionJson(name)) continue;
                    sawChatSessions = true;
                    totalSessions++;
                    handleSession(zis, name);
                }
                if (!entryFailure.isEmpty()) {
                    if (!sawChatSessions) {
                        return fail("读取 ZIP 失败（" + entryFailure
                                + "），请确认是 DeepSeek 官方导出的完整 ZIP 文件");
                    }
                    if (entryFailure.contains("EXT descriptor")) {
                        // 这是真实导出包含未压缩图片时 ZipInputStream 的固有限制，附件不参与导入。
                        unsupportedEntryWarning = "ZIP 里有未压缩的图片/附件条目，流式解析无法继续遍历，"
                                + "其后的附件条目已忽略（不影响已读取的会话）";
                    } else {
                        unsupportedEntryWarning = "ZIP 中有无法解析的条目（" + entryFailure
                                + "），其后的条目已忽略";
                    }
                }
                return finish();
            } catch (Throwable t) {
                return fail("读取 ZIP 失败（" + errorText(t) + "），请确认是 DeepSeek 官方导出的完整 ZIP 文件");
            }
        }

        private Result finish() {
            if (!sawChatSessions) {
                return fail("这个 ZIP 里没有 DeepSeek 导出的 chat_sessions，请确认文件是否正确");
            }
            List<Conversation> list;
            if (maxSessions > 0) {
                list = new ArrayList<>(recent);
            } else {
                list = all;
            }
            Collections.sort(list, DESC_UPDATED);
            int messageCount = 0;
            for (Conversation c : list) {
                if (c != null && c.messages != null) messageCount += c.messages.size();
            }
            return new Result(Collections.unmodifiableList(list), totalSessions, list.size(),
                    messageCount, "", buildWarning(list.size()));
        }

        private Result fail(String error) {
            return new Result(Collections.<Conversation>emptyList(), totalSessions, 0, 0,
                    error, buildWarning(0));
        }

        private String buildWarning(int imported) {
            StringBuilder sb = new StringBuilder();
            if (skippedUserJson) {
                appendWarning(sb, "已跳过 user.json（个人身份信息不导入）");
            }
            if (!sawManifest) {
                appendWarning(sb, "ZIP 中没有 manifest.json，已按当前格式尝试导入");
            } else if (!manifestWarning.isEmpty()) {
                appendWarning(sb, manifestWarning);
            }
            if (!unsupportedEntryWarning.isEmpty()) {
                appendWarning(sb, unsupportedEntryWarning);
            }
            if (maxSessions > 0 && totalSessions > imported) {
                String text = "共 " + totalSessions + " 个会话，已导入最近 " + maxSessions + " 个";
                if (imported < maxSessions) {
                    text += "（实际导入 " + imported + " 个非空会话）";
                }
                appendWarning(sb, text);
            }
            if (failedSessions > 0) {
                String text = "有 " + failedSessions + " 个会话解析失败，已跳过";
                if (!failedPaths.isEmpty()) {
                    StringBuilder paths = new StringBuilder();
                    for (String path : failedPaths) {
                        if (paths.length() > 0) paths.append("、");
                        paths.append(path);
                    }
                    text += "（如 " + paths + "）";
                }
                appendWarning(sb, text);
            }
            if (tooLargeSessions > 0) {
                appendWarning(sb, "有 " + tooLargeSessions + " 个会话文件超过 "
                        + formatSize(MAX_SESSION_BYTES) + "，已跳过");
            }
            if (truncatedConversations > 0) {
                appendWarning(sb, "有 " + truncatedConversations + " 个会话超过 "
                        + MAX_MESSAGES_PER_CONVERSATION + " 条消息，已截断（共丢弃 "
                        + truncatedMessages + " 条）");
            }
            if (imported <= 0) {
                appendWarning(sb, "没有解析出可导入的会话（可能都是空会话或格式不兼容）");
            }
            return sb.toString();
        }

        private void appendWarning(StringBuilder sb, String text) {
            if (text == null || text.isEmpty()) return;
            if (sb.length() > 0) sb.append("；");
            sb.append(text);
        }

        // ---------------------------------------------------------------------------------
        // ZIP entry 读取
        // ---------------------------------------------------------------------------------

        /** 只处理 chat_sessions/ 下一层的 .json（_files 子目录里的图片等一律跳过）。 */
        private static boolean isSessionJson(String name) {
            if (!name.startsWith("chat_sessions/")) return false;
            String rest = name.substring("chat_sessions/".length());
            if (rest.isEmpty() || rest.indexOf('/') >= 0) return false;
            return rest.length() > 5 && rest.endsWith(".json");
        }

        /**
         * 读取当前 entry 的全部字节并按 UTF-8 解码。
         * 超过 limit 返回 null（剩下的字节由下一次 getNextEntry 丢弃），避免异常 ZIP 占满内存。
         */
        private static String readEntry(ZipInputStream zis, int limit) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream(16 * 1024);
            byte[] buf = new byte[16 * 1024];
            int total = 0;
            int n;
            while ((n = zis.read(buf)) != -1) {
                total += n;
                if (total > limit) return null;
                out.write(buf, 0, n);
            }
            String text = new String(out.toByteArray(), StandardCharsets.UTF_8);
            if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
                text = text.substring(1);
            }
            return text;
        }

        private void readManifest(ZipInputStream zis) {
            sawManifest = true;
            String text;
            try {
                text = readEntry(zis, MAX_MANIFEST_BYTES);
            } catch (Throwable t) {
                manifestWarning = "manifest.json 读取失败，已按当前格式尝试导入";
                return;
            }
            if (text == null) {
                manifestWarning = "manifest.json 过大，已忽略";
                return;
            }
            try {
                JSONObject manifest = new JSONObject(text);
                int version = manifest.optInt("export_format_version", -1);
                if (version <= 0) {
                    manifestWarning = "manifest.json 里没有 export_format_version，已按当前格式尝试导入";
                } else if (version != CURRENT_EXPORT_VERSION) {
                    manifestWarning = "导出格式版本为 " + version + "（当前支持 "
                            + CURRENT_EXPORT_VERSION + "），已尽量兼容导入";
                }
            } catch (Throwable t) {
                manifestWarning = "manifest.json 无法解析，已按当前格式尝试导入";
            }
        }

        // ---------------------------------------------------------------------------------
        // 单个会话
        // ---------------------------------------------------------------------------------

        private void handleSession(ZipInputStream zis, String path) {
            String json;
            try {
                json = readEntry(zis, MAX_SESSION_BYTES);
            } catch (Throwable t) {
                recordFailure(path);
                return;
            }
            if (json == null) {
                tooLargeSessions++;
                return;
            }
            try {
                long quickUpdated = quickUpdatedAt(json);
                if (maxSessions > 0 && quickUpdated > 0) {
                    Conversation oldest = recent.peek();
                    // 已经攒满 N 个，且这个会话比堆里最旧的还旧：连 JSON 都不用解析，直接丢弃。
                    if (oldest != null && recent.size() >= maxSessions && quickUpdated <= oldest.updatedAt) {
                        return;
                    }
                }
                Conversation c = parseSession(json, quickUpdated);
                if (c == null) return;
                if (maxSessions > 0) {
                    Conversation oldest = recent.peek();
                    if (oldest != null && recent.size() >= maxSessions && c.updatedAt <= oldest.updatedAt) {
                        return;
                    }
                    recent.add(c);
                    while (recent.size() > maxSessions) recent.poll();
                } else {
                    all.add(c);
                }
            } catch (Throwable t) {
                recordFailure(path);
            }
            // 离开作用域后 json / JSONObject 都可被回收：每个 entry 读完即释放引用。
        }

        private void recordFailure(String path) {
            failedSessions++;
            if (failedPaths.size() < MAX_FAILED_PATHS && path != null) {
                failedPaths.add(path);
            }
        }

        /** 在会话文件开头快速取 updated_at（真实导出里它在 messages 之前），取不到就交给完整解析。 */
        private static long quickUpdatedAt(String json) {
            int limit = Math.min(json.length(), QUICK_UPDATE_SCAN);
            int idx = json.indexOf("\"updated_at\"");
            if (idx < 0 || idx >= limit) return 0;
            int colon = json.indexOf(':', idx + 12);
            if (colon < 0) return 0;
            int quoteStart = json.indexOf('"', colon + 1);
            if (quoteStart < 0) return 0;
            int quoteEnd = json.indexOf('"', quoteStart + 1);
            if (quoteEnd < 0) return 0;
            return parseTime(json.substring(quoteStart + 1, quoteEnd));
        }

        /** 把一个会话 JSON 映射成 Conversation；没有可用消息时返回 null。JSON 损坏时由调用方兜住。 */
        private Conversation parseSession(String json, long quickUpdated) throws Exception {
            JSONObject session = new JSONObject(json);
            JSONArray messages = session.optJSONArray("messages");
            if (messages == null || messages.length() == 0) return null;

            Conversation c = new Conversation();
            c.id = ConversationImporter.newId();
            long created = parseTime(str(session, "inserted_at"));
            long updated = parseTime(str(session, "updated_at"));
            if (updated <= 0) updated = quickUpdated;

            boolean anyThinking = false;
            boolean anySearch = false;
            int limit = Math.min(messages.length(), MAX_MESSAGES_PER_CONVERSATION);
            if (messages.length() > limit) {
                truncatedConversations++;
                truncatedMessages += messages.length() - limit;
            }

            List<Message> list = new ArrayList<>();
            long fallbackTime = created > 0 ? created : System.currentTimeMillis();
            long previousTime = 0;
            long lastMessageTime = 0;
            String firstUser = "";
            for (int i = 0; i < limit; i++) {
                JSONObject mo = messages.optJSONObject(i);
                if (mo == null) continue;
                String role = roleOf(str(mo, "role"));
                if (role == null) continue;

                long time = parseTime(str(mo, "inserted_at"));
                if (time <= 0) {
                    time = previousTime > 0 ? previousTime + 1 : fallbackTime + i;
                }
                previousTime = Math.max(previousTime, time);
                lastMessageTime = Math.max(lastMessageTime, time);

                if (mo.optBoolean("thinking_enabled", false)) anyThinking = true;
                if (mo.optBoolean("search_enabled", false)) anySearch = true;

                boolean[] flags = new boolean[2];
                Message m = buildMessage(mo, role, time, flags);
                if (flags[0]) anyThinking = true;
                if (flags[1]) anySearch = true;
                if (m == null) continue;
                list.add(m);
                if (m.isUser() && firstUser.isEmpty()) firstUser = m.content;
            }

            if (list.isEmpty()) return null;
            c.messages = list;
            c.createdAt = created > 0 ? created : list.get(0).createdAt;
            c.updatedAt = updated > 0 ? updated : (lastMessageTime > 0 ? lastMessageTime : c.createdAt);
            if (c.updatedAt < c.createdAt) c.updatedAt = c.createdAt;

            String title = oneLine(str(session, "title"));
            if (title.isEmpty()) {
                String base = firstUser;
                if (base == null || base.trim().isEmpty()) {
                    base = list.get(0).content;
                }
                title = fallbackTitle(base);
            }
            c.title = title;
            c.thinking = anyThinking;
            c.search = anySearch;
            return c;
        }

        /**
         * 把一条导出消息映射成 {@link Message}。
         * fragments 严格按数组顺序转成 segments（思考段 / 搜索段交替），
         * 同时把全量文本写进 content / thinking、步骤写进 searchSteps，供老渲染与导出使用。
         */
        private Message buildMessage(JSONObject mo, String role, long time, boolean[] flags) {
            Message m = new Message();
            m.id = ConversationImporter.newId();
            m.role = role;
            m.createdAt = time;
            // 正常完成（FINISHED/DONE/…）为 done，ERROR / CANCELLED 等一律视为被中断。
            m.status = isNormalStatus(str(mo, "status")) ? Message.STATUS_DONE : Message.STATUS_STOPPED;

            StringBuilder body = new StringBuilder();
            StringBuilder thinking = new StringBuilder();
            List<Message.Segment> segments = new ArrayList<>();
            List<SearchStep> steps = new ArrayList<>();
            List<Citation> citations = new ArrayList<>();
            Set<String> citationUrls = new HashSet<>();
            int thinkingSeconds = 0;

            JSONArray fragments = mo.optJSONArray("fragments");
            if (fragments != null) {
                for (int i = 0; i < fragments.length(); i++) {
                    JSONObject fragment = fragments.optJSONObject(i);
                    if (fragment == null) continue;
                    String type = str(fragment, "type").toUpperCase(Locale.ROOT);
                    if ("REQUEST".equals(type) || "RESPONSE".equals(type)) {
                        // 用户 / 助手正文：多个同类片段按段落拼接
                        appendParagraph(body, str(fragment, "content"));
                    } else if ("THINK".equals(type)) {
                        String text = str(fragment, "content");
                        int seconds = Math.max(0, fragment.optInt("elapsed_secs", 0));
                        if (text.isEmpty() && seconds == 0) continue;
                        flags[0] = true;
                        thinkingSeconds += seconds;
                        if (thinking.length() > 0) thinking.append("\n\n");
                        thinking.append(text);
                        Message.Segment last = lastSegment(segments);
                        if (last != null && last.isThinking()) {
                            // 连续思考片段并入同一段（与 SSE 流式解析的分段规则一致）
                            if (last.text.isEmpty()) {
                                last.text = text;
                            } else if (!text.isEmpty()) {
                                last.text = last.text + "\n\n" + text;
                            }
                            last.seconds += seconds;
                        } else {
                            segments.add(Message.Segment.thinking(text, seconds));
                        }
                    } else if ("TOOL_SEARCH".equals(type)) {
                        SearchStep step = new SearchStep();
                        step.kind = "search";
                        JSONArray queries = fragment.optJSONArray("queries");
                        if (queries != null) {
                            for (int q = 0; q < queries.length(); q++) {
                                String query = queries.optString(q);
                                if (query != null && !query.isEmpty()) step.queries.add(query);
                            }
                        }
                        step.label = step.queries.isEmpty() ? "搜索网页" : step.queries.get(0);
                        JSONArray results = fragment.optJSONArray("results");
                        if (results != null) {
                            for (int r = 0; r < results.length(); r++) {
                                JSONObject item = results.optJSONObject(r);
                                if (item == null) continue;
                                SearchResult result = new SearchResult();
                                result.title = str(item, "title");
                                result.url = str(item, "url");
                                result.site = str(item, "site_name");
                                result.snippet = str(item, "snippet");
                                if (result.url.isEmpty()) continue;
                                step.results.add(result);
                                addCitation(citations, citationUrls, result);
                            }
                        }
                        String status = str(fragment, "status");
                        step.done = isNormalStatus(status);
                        step.failed = isFailedStatus(status);
                        appendSearchStep(segments, steps, step);
                        flags[1] = true;
                    } else if ("TOOL_OPEN".equals(type)) {
                        // 打开 / 阅读网页：按“阅读”步骤展示，标题与 url 都能进来源列表
                        SearchStep step = new SearchStep();
                        step.kind = "read";
                        step.url = str(fragment, "url");
                        String title = str(fragment, "title");
                        if (!title.isEmpty()) {
                            step.label = "已阅读：" + title;
                        } else {
                            String host = hostOf(step.url);
                            step.label = host.isEmpty() ? "阅读网页" : "阅读 " + host;
                        }
                        String status = str(fragment, "status");
                        step.done = isNormalStatus(status);
                        step.failed = isFailedStatus(status);
                        appendSearchStep(segments, steps, step);
                        flags[1] = true;
                    } else if ("FILE".equals(type)) {
                        // 附件本体（图片/文件）不导入，只留一行占位
                        appendParagraph(body, "[附件]");
                    }
                    // CONTENT_RISK：平台内容风控提示，不算对话内容；
                    // 其它未知片段类型同样忽略，保证向前兼容。
                }
            }

            m.content = body.toString().trim();
            m.thinking = thinking.toString().trim();
            m.thinkingSeconds = thinkingSeconds;
            m.segments = segments;
            m.searchSteps = steps;
            m.citations = citations;
            if (m.content.isEmpty() && m.thinking.isEmpty() && steps.isEmpty()) return null;
            return m;
        }

        /** 连续的工具步骤并入同一个搜索段；否则新开一段（思考 / 搜索交替的顺序保持不变）。 */
        private static void appendSearchStep(List<Message.Segment> segments, List<SearchStep> steps, SearchStep step) {
            Message.Segment last = lastSegment(segments);
            if (last == null || !last.isSearch()) {
                last = Message.Segment.search();
                segments.add(last);
            }
            // 分段与全量列表共用同一个 SearchStep 实例，避免两份数据不一致
            last.steps.add(step);
            steps.add(step);
        }

        private static Message.Segment lastSegment(List<Message.Segment> segments) {
            return segments.isEmpty() ? null : segments.get(segments.size() - 1);
        }

        private static void appendParagraph(StringBuilder sb, String text) {
            if (text == null || text.isEmpty()) return;
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(text);
        }

        private static void addCitation(List<Citation> citations, Set<String> seen, SearchResult result) {
            if (result == null || result.url.isEmpty() || citations.size() >= MAX_CITATIONS) return;
            if (!seen.add(result.url)) return;
            String site = result.site.isEmpty() ? hostOf(result.url) : result.site;
            citations.add(new Citation(result.url, result.title, site));
        }
    }

    // =====================================================================================
    // 通用取值 / 时间解析
    // =====================================================================================

    /** optString 遇到 JSON null 会返回 "null"，这里统一当成空串。 */
    private static String str(JSONObject o, String key) {
        if (o == null || o.isNull(key)) return "";
        return o.optString(key, "");
    }

    private static String roleOf(String raw) {
        if (raw == null) return null;
        String role = raw.trim();
        if ("USER".equalsIgnoreCase(role)) return Message.ROLE_USER;
        if ("ASSISTANT".equalsIgnoreCase(role)) return Message.ROLE_ASSISTANT;
        return null;
    }

    /** FINISHED / DONE / COMPLETED 等算正常完成；缺省（空串）也按完成处理。 */
    private static boolean isNormalStatus(String status) {
        if (status == null || status.trim().isEmpty()) return true;
        String s = status.trim().toUpperCase(Locale.ROOT);
        return "FINISHED".equals(s)
                || "DONE".equals(s)
                || "COMPLETED".equals(s)
                || "SUCCESS".equals(s)
                || "SUCCEEDED".equals(s)
                || "OK".equals(s);
    }

    private static boolean isFailedStatus(String status) {
        if (status == null || status.trim().isEmpty()) return false;
        String s = status.trim().toUpperCase(Locale.ROOT);
        return "ERROR".equals(s)
                || "FAILED".equals(s)
                || "FAILURE".equals(s)
                || "CANCELLED".equals(s)
                || "CANCELED".equals(s)
                || "STOPPED".equals(s)
                || "INTERRUPTED".equals(s)
                || "INCOMPLETE".equals(s);
    }

    /** 从 URL 里取主机名，用于来源展示；解析不出来时返回空串。 */
    private static String hostOf(String url) {
        if (url == null) return "";
        String text = url.trim();
        int scheme = text.indexOf("://");
        if (scheme >= 0) text = text.substring(scheme + 3);
        int slash = text.indexOf('/');
        if (slash >= 0) text = text.substring(0, slash);
        int question = text.indexOf('?');
        if (question >= 0) text = text.substring(0, question);
        if (text.startsWith("www.")) text = text.substring(4);
        return text;
    }

    /** 压成单行并截到 20 字，作为没有标题时的兜底。 */
    private static String fallbackTitle(String text) {
        if (text == null) return "导入的对话";
        String oneLine = oneLine(text);
        if (oneLine.length() > TITLE_FALLBACK_CHARS) {
            oneLine = oneLine.substring(0, TITLE_FALLBACK_CHARS);
        }
        return oneLine.isEmpty() ? "导入的对话" : oneLine;
    }

    private static String oneLine(String text) {
        if (text == null) return "";
        String result = text.replace('\r', ' ').replace('\n', ' ').trim();
        StringBuilder sb = new StringBuilder(result.length());
        boolean lastSpace = false;
        for (int i = 0; i < result.length(); i++) {
            char c = result.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!lastSpace) sb.append(' ');
                lastSpace = true;
            } else {
                sb.append(c);
                lastSpace = false;
            }
        }
        return sb.toString().trim();
    }

    /** ISO8601（带 Z / +08:00 / 无时区）→ 毫秒时间戳；解析失败返回 0。 */
    private static long parseTime(String raw) {
        if (raw == null) return 0;
        String text = raw.trim();
        if (text.isEmpty()) return 0;
        if (text.endsWith("z")) {
            text = text.substring(0, text.length() - 1) + "Z";
        }
        // +0800 → +08:00，方便按偏移量解析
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
        try {
            return checkTime(Instant.parse(text).toEpochMilli());
        } catch (Throwable ignored) {
            // 继续尝试其它格式
        }
        try {
            return checkTime(OffsetDateTime.parse(text).toInstant().toEpochMilli());
        } catch (Throwable ignored) {
        }
        try {
            return checkTime(LocalDateTime.parse(text).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        } catch (Throwable ignored) {
        }
        try {
            return checkTime(LocalDate.parse(text).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli());
        } catch (Throwable ignored) {
        }
        // 纯数字：秒 / 毫秒（导出里通常不会出现，容错保留）
        if (isDigits(text)) {
            try {
                long value = Long.parseLong(text);
                return checkTime(value < 100_000_000_000L ? value * 1000L : value);
            } catch (Throwable ignored) {
                return 0;
            }
        }
        for (String pattern : LOCAL_TIME_PATTERNS) {
            try {
                SimpleDateFormat format = new SimpleDateFormat(pattern, Locale.US);
                format.setLenient(false);
                format.setTimeZone(TimeZone.getDefault());
                Date date = format.parse(text);
                if (date != null) {
                    long time = checkTime(date.getTime());
                    if (time > 0) return time;
                }
            } catch (Throwable ignored) {
                // 换下一个格式
            }
        }
        return 0;
    }

    private static boolean isDigits(String text) {
        if (text.isEmpty()) return false;
        for (int i = 0; i < text.length(); i++) {
            if (!Character.isDigit(text.charAt(i))) return false;
        }
        return true;
    }

    /** 只接受 2000-01-01 ~ 2100-01-01，过滤明显不是时间的值。 */
    private static long checkTime(long millis) {
        return millis >= 946_684_800_000L && millis <= 4_102_444_800_000L ? millis : 0;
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