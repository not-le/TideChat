package com.tidechat.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

public class Conversation {
    public String id = UUID.randomUUID().toString();
    public String title = "新对话";
    public long createdAt = System.currentTimeMillis();
    public long updatedAt = System.currentTimeMillis();
    public String model = Prefs.MODEL_FLASH;
    public boolean thinking = true;
    public boolean search = false;
    /** Set when the user renames the chat, so a server-generated title never overrides it. */
    public boolean titleCustom = false;
    /** 0 = normal; otherwise the epoch millis when it was moved to the recycle bin. */
    public long deletedAt;
    /** 置顶的会话在列表里固定排在最前面（「置顶」分组）。 */
    public boolean pinned;
    public List<Message> messages = new ArrayList<>();

    public boolean hasTitle() {
        return title != null && !title.isEmpty() && !"新对话".equals(title);
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("id", id);
            o.put("title", title);
            o.put("createdAt", createdAt);
            o.put("updatedAt", updatedAt);
            o.put("model", model);
            o.put("thinking", thinking);
            o.put("search", search);
            o.put("titleCustom", titleCustom);
            o.put("deletedAt", deletedAt);
            o.put("pinned", pinned);
            o.put("messages", Message.listToJson(messages));
        } catch (JSONException ignored) {}
        return o;
    }

    public static Conversation fromJson(JSONObject o) {
        Conversation c = new Conversation();
        c.id = o.optString("id", UUID.randomUUID().toString());
        c.title = o.optString("title", "新对话");
        c.createdAt = o.optLong("createdAt", System.currentTimeMillis());
        c.updatedAt = o.optLong("updatedAt", c.createdAt);
        c.model = o.optString("model", Prefs.MODEL_FLASH);
        c.thinking = o.optBoolean("thinking", true);
        c.search = o.optBoolean("search", false);
        c.titleCustom = o.optBoolean("titleCustom", false);
        c.deletedAt = o.optLong("deletedAt", 0L);
        c.pinned = o.optBoolean("pinned", false);
        c.messages = Message.listFromJson(o.optJSONArray("messages"));
        return c;
    }

    public String asMarkdown() {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(title).append("\n\n");
        for (Message m : messages) {
            if (m.isUser()) {
                sb.append("## 我\n\n");
                if (!m.attachmentName.isEmpty()) {
                    sb.append("> 附件：").append(m.attachmentName).append("\n\n");
                }
                sb.append(m.content).append("\n\n");
            } else {
                sb.append("## DeepSeek\n\n");
                if (m.thinking != null && !m.thinking.isEmpty()) {
                    sb.append("> 深度思考\n>\n");
                    for (String line : m.thinking.split("\n")) sb.append("> ").append(line).append("\n");
                    sb.append("\n");
                }
                sb.append(m.content).append("\n\n");
            }
        }
        return sb.toString();
    }

    public static String allAsMarkdown(List<Conversation> list) {
        StringBuilder sb = new StringBuilder();
        sb.append("# DeepSeek API 对话导出\n\n");
        for (Conversation c : list) {
            sb.append(c.asMarkdown()).append("\n---\n\n");
        }
        return sb.toString();
    }

    public static JSONArray listToJson(List<Conversation> list) {
        JSONArray a = new JSONArray();
        if (list != null) for (Conversation c : list) a.put(c.toJson());
        return a;
    }

    public static List<Conversation> listFromJson(JSONArray a) {
        List<Conversation> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
        }
        return out;
    }
}
