package com.tidechat.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Message {
    public static final String ROLE_USER = "user";
    public static final String ROLE_ASSISTANT = "assistant";

    public static final String STATUS_STREAMING = "streaming";
    public static final String STATUS_DONE = "done";
    public static final String STATUS_STOPPED = "stopped";
    public static final String STATUS_ERROR = "error";

    public String id = UUID.randomUUID().toString();
    public String role = ROLE_USER;
    public String content = "";
    public String thinking = "";
    public int thinkingSeconds;
    public String model = "";
    public long createdAt = System.currentTimeMillis();
    public String status = STATUS_DONE;
    public String stopReason = "";
    public String error = "";
    public int inputTokens;
    public int outputTokens;
    public int cacheReadTokens;
    public int cacheCreateTokens;
    public List<Citation> citations = new ArrayList<>();
    public List<SearchStep> searchSteps = new ArrayList<>();
    /**
     * 按流事件顺序切分的回复片段（思考段 / 搜索段交替），供界面分段渲染。
     * 老会话文件没有这个字段时留空，界面自动回退到旧的“单思考面板 + 单搜索面板”渲染。
     * {@link #thinking} / {@link #searchSteps} 仍然是全量拼接快照（导出、旧代码、用量统计照旧使用）。
     */
    public List<Segment> segments = new ArrayList<>();
    public String attachmentName = "";
    public String attachmentText = "";
    public String imagePath = "";

    public boolean isUser() {
        return ROLE_USER.equals(role);
    }

    /**
     * 一条助手回复里的一个有序片段：一段思考，或一批联网搜索步骤。
     * 列表顺序与 SSE 事件到达顺序一致，界面据此渲染 思考1 → 搜索 → 思考2 → … → 正文。
     */
    public static class Segment {
        public static final String TYPE_THINKING = "thinking";
        public static final String TYPE_SEARCH = "search";

        public String type = TYPE_THINKING;
        /** 思考段正文；搜索段不用。 */
        public String text = "";
        /** 该思考段独立计时的秒数；没有时间信息时为 0。 */
        public int seconds;
        /** 搜索段的工具步骤，复用 SearchStep；与 Message.searchSteps 共用步骤语义。 */
        public List<SearchStep> steps = new ArrayList<>();

        public static Segment thinking(String text, int sec) {
            Segment s = new Segment();
            s.type = TYPE_THINKING;
            s.text = text == null ? "" : text;
            s.seconds = Math.max(0, sec);
            return s;
        }

        public static Segment search() {
            Segment s = new Segment();
            s.type = TYPE_SEARCH;
            return s;
        }

        public boolean isThinking() {
            return TYPE_THINKING.equals(type);
        }

        public boolean isSearch() {
            return TYPE_SEARCH.equals(type);
        }

        /**
         * JSON 形态：思考段 {@code {"type":"thinking","text":"…","seconds":12}}；
         * 搜索段 {@code {"type":"search","steps":[…]}}（steps 复用 SearchStep 的 JSON）。
         */
        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("type", type == null ? TYPE_THINKING : type);
                if (TYPE_SEARCH.equals(type)) {
                    o.put("steps", SearchStep.listToJson(steps));
                } else {
                    o.put("text", text == null ? "" : text);
                    o.put("seconds", seconds);
                }
            } catch (JSONException ignored) {}
            return o;
        }

        public static Segment fromJson(JSONObject o) {
            if (o == null) return thinking("", 0);
            String type = o.isNull("type") ? "" : o.optString("type", "");
            if (type.isEmpty()) {
                // 容错：没有 type 时按有没有 steps 推断，避免损坏的旧数据解析成空思考段。
                JSONArray arr = o.optJSONArray("steps");
                type = arr != null && arr.length() > 0 ? TYPE_SEARCH : TYPE_THINKING;
            }
            Segment s = new Segment();
            s.type = type;
            s.text = o.isNull("text") ? "" : o.optString("text", "");
            s.seconds = Math.max(0, o.optInt("seconds", 0));
            s.steps = SearchStep.listFromJson(o.optJSONArray("steps"));
            return s;
        }

        public static JSONArray listToJson(List<Segment> list) {
            JSONArray a = new JSONArray();
            if (list != null) for (Segment s : list) a.put(s.toJson());
            return a;
        }

        public static List<Segment> listFromJson(JSONArray a) {
            List<Segment> out = new ArrayList<>();
            if (a != null) {
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null) out.add(fromJson(o));
                }
            }
            return out;
        }
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("role", role);
            o.put("content", content == null ? "" : content);
            o.put("thinking", thinking == null ? "" : thinking);
            o.put("thinkingSeconds", thinkingSeconds);
            o.put("model", model == null ? "" : model);
            o.put("createdAt", createdAt);
            o.put("status", status);
            o.put("stopReason", stopReason == null ? "" : stopReason);
            o.put("error", error == null ? "" : error);
            o.put("inputTokens", inputTokens);
            o.put("outputTokens", outputTokens);
            o.put("cacheReadTokens", cacheReadTokens);
            o.put("cacheCreateTokens", cacheCreateTokens);
            o.put("citations", Citation.listToJson(citations));
            o.put("searchSteps", SearchStep.listToJson(searchSteps));
            o.put("segments", Segment.listToJson(segments));
            o.put("attachmentName", attachmentName == null ? "" : attachmentName);
            o.put("attachmentText", attachmentText == null ? "" : attachmentText);
            o.put("imagePath", imagePath == null ? "" : imagePath);
        } catch (JSONException ignored) {}
        return o;
    }

    public static Message fromJson(JSONObject o) {
        Message m = new Message();
        m.id = o.optString("id", UUID.randomUUID().toString());
        m.role = o.optString("role", ROLE_USER);
        m.content = o.optString("content", "");
        m.thinking = o.optString("thinking", "");
        m.thinkingSeconds = o.optInt("thinkingSeconds", 0);
        m.model = o.optString("model", "");
        m.createdAt = o.optLong("createdAt", System.currentTimeMillis());
        m.status = o.optString("status", STATUS_DONE);
        m.stopReason = o.optString("stopReason", "");
        m.error = o.optString("error", "");
        m.inputTokens = o.optInt("inputTokens", 0);
        m.outputTokens = o.optInt("outputTokens", 0);
        m.cacheReadTokens = o.optInt("cacheReadTokens", 0);
        m.cacheCreateTokens = o.optInt("cacheCreateTokens", 0);
        m.citations = Citation.listFromJson(o.optJSONArray("citations"));
        m.searchSteps = SearchStep.listFromJson(o.optJSONArray("searchSteps"));
        // 老会话文件没有 "segments"：optJSONArray 返回 null，读成空列表，界面走旧渲染，不丢消息。
        m.segments = Segment.listFromJson(o.optJSONArray("segments"));
        m.attachmentName = o.optString("attachmentName", "");
        m.attachmentText = o.optString("attachmentText", "");
        m.imagePath = o.optString("imagePath", "");
        return m;
    }

    public static JSONArray listToJson(List<Message> list) {
        JSONArray a = new JSONArray();
        if (list != null) for (Message m : list) a.put(m.toJson());
        return a;
    }

    public static List<Message> listFromJson(JSONArray a) {
        List<Message> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
        }
        return out;
    }
}
