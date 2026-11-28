package com.tidechat.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public class SearchResult {
    public String title = "";
    public String url = "";
    public String site = "";
    public String snippet = "";

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("title", title);
            o.put("url", url);
            o.put("site", site);
            o.put("snippet", snippet);
        } catch (JSONException ignored) {}
        return o;
    }

    public static SearchResult fromJson(JSONObject o) {
        SearchResult r = new SearchResult();
        r.title = o.optString("title");
        r.url = o.optString("url");
        r.site = o.optString("site");
        r.snippet = o.optString("snippet");
        return r;
    }

    public static JSONArray listToJson(List<SearchResult> list) {
        JSONArray a = new JSONArray();
        if (list != null) for (SearchResult r : list) a.put(r.toJson());
        return a;
    }

    public static List<SearchResult> listFromJson(JSONArray a) {
        List<SearchResult> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
        }
        return out;
    }
}
