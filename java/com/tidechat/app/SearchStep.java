package com.tidechat.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** One server-side web tool step (search / open page / read link / find text). */
public class SearchStep {
    public String kind = "search";
    public String label = "";
    public String url = "";
    public List<String> queries = new ArrayList<>();
    public List<SearchResult> results = new ArrayList<>();
    public boolean done;
    public boolean failed;

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("kind", kind);
            o.put("label", label);
            o.put("url", url);
            JSONArray q = new JSONArray();
            for (String s : queries) q.put(s);
            o.put("queries", q);
            o.put("results", SearchResult.listToJson(results));
            o.put("done", done);
            o.put("failed", failed);
        } catch (JSONException ignored) {}
        return o;
    }

    public static SearchStep fromJson(JSONObject o) {
        SearchStep s = new SearchStep();
        s.kind = o.optString("kind", "search");
        s.label = o.optString("label");
        s.url = o.optString("url");
        JSONArray q = o.optJSONArray("queries");
        if (q != null) for (int i = 0; i < q.length(); i++) s.queries.add(q.optString(i));
        s.results = SearchResult.listFromJson(o.optJSONArray("results"));
        s.done = o.optBoolean("done", false);
        s.failed = o.optBoolean("failed", false);
        return s;
    }

    public static JSONArray listToJson(List<SearchStep> list) {
        JSONArray a = new JSONArray();
        if (list != null) for (SearchStep s : list) a.put(s.toJson());
        return a;
    }

    public static List<SearchStep> listFromJson(JSONArray a) {
        List<SearchStep> out = new ArrayList<>();
        if (a != null) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o != null) out.add(fromJson(o));
            }
        }
        return out;
    }
}
