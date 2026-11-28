package com.tidechat.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class Citation {
    public String url = "";
    public String title = "";
    public String site = "";

    public Citation() {}

    public Citation(String url, String title, String site) {
        this.url = url == null ? "" : url;
        this.title = title == null ? "" : title;
        this.site = site == null ? "" : site;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("url", url);
            o.put("title", title);
            o.put("site", site);
        } catch (JSONException ignored) {}
        return o;
    }

    public static Citation fromJson(JSONObject o) {
        Citation c = new Citation();
        c.url = o.optString("url");
        c.title = o.optString("title");
        c.site = o.optString("site");
        return c;
    }

    public static JSONArray listToJson(List<Citation> list) {
        JSONArray a = new JSONArray();
        if (list != null) for (Citation c : list) a.put(c.toJson());
        return a;
    }

    public static List<Citation> listFromJson(JSONArray a) {
        List<Citation> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
        }
        return out;
    }
}
