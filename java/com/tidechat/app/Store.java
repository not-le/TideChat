package com.tidechat.app;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local conversation store backed by one JSON file, written atomically. */
public class Store {
    /** Days a deleted conversation stays in the recycle bin before being purged. */
    public static final int TRASH_KEEP_DAYS = 30;

    private static Store instance;

    public static synchronized Store get(Context c) {
        if (instance == null) instance = new Store(c.getApplicationContext());
        return instance;
    }

    private final File file;
    private final File tmp;
    private final SharedPreferences sp;
    private final List<Conversation> conversations = new ArrayList<>();
    private final ExecutorService writer = Executors.newSingleThreadExecutor();

    public Store(Context c) {
        file = new File(c.getFilesDir(), "conversations.json");
        tmp = new File(c.getFilesDir(), "conversations.json.tmp");
        sp = c.getSharedPreferences("deepseek_store", Context.MODE_PRIVATE);
        load();
    }

    private synchronized void load() {
        if (!file.exists()) return;
        try {
            String raw = new String(java.nio.file.Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(raw);
            conversations.clear();
            conversations.addAll(Conversation.listFromJson(root.optJSONArray("conversations")));
        } catch (Exception e) {
            File bad = new File(file.getParentFile(), "conversations.corrupt.json");
            //noinspection ResultOfMethodCallIgnored
            file.renameTo(bad);
        }
    }

    public synchronized List<Conversation> all() {
        List<Conversation> copy = new ArrayList<>();
        for (Conversation c : conversations) {
            if (c.deletedAt == 0) copy.add(c);
        }
        sortByUpdated(copy);
        return copy;
    }

    /** Conversations currently in the recycle bin, most recently deleted first. */
    public synchronized List<Conversation> trashed() {
        List<Conversation> copy = new ArrayList<>();
        for (Conversation c : conversations) {
            if (c.deletedAt != 0) copy.add(c);
        }
        Collections.sort(copy, new Comparator<Conversation>() {
            @Override
            public int compare(Conversation a, Conversation b) {
                return Long.compare(b.deletedAt, a.deletedAt);
            }
        });
        return copy;
    }

    public synchronized int trashedCount() {
        int n = 0;
        for (Conversation c : conversations) if (c.deletedAt != 0) n++;
        return n;
    }

    /** Every conversation, including the ones in the recycle bin. */
    public synchronized List<Conversation> allIncludingTrash() {
        List<Conversation> copy = new ArrayList<>(conversations);
        sortByUpdated(copy);
        return copy;
    }

    private static void sortByUpdated(List<Conversation> list) {
        Collections.sort(list, new Comparator<Conversation>() {
            @Override
            public int compare(Conversation a, Conversation b) {
                if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
                return Long.compare(b.updatedAt, a.updatedAt);
            }
        });
    }

    /** 置顶 / 取消置顶；置顶的会话在列表最前面。 */
    public synchronized boolean setPinned(String id, boolean pinned) {
        Conversation found = get(id);
        if (found == null) return false;
        if (found.pinned == pinned) return pinned;
        found.pinned = pinned;
        scheduleSave();
        return pinned;
    }

    public synchronized int pinnedCount() {
        int n = 0;
        for (Conversation c : conversations) {
            if (c.deletedAt == 0 && c.pinned) n++;
        }
        return n;
    }

    /** Moves a conversation into the recycle bin (kept for {@link #TRASH_KEEP_DAYS} days). */
    public synchronized void softDelete(String id) {
        Conversation found = get(id);
        if (found != null) {
            found.deletedAt = System.currentTimeMillis();
            scheduleSave();
        }
    }

    public synchronized void restore(String id) {
        Conversation found = get(id);
        if (found != null) {
            found.deletedAt = 0;
            found.updatedAt = System.currentTimeMillis();
            scheduleSave();
        }
    }

    /** Permanently removes one conversation (used from the recycle bin). */
    public synchronized void deleteForever(String id) {
        Conversation found = get(id);
        if (found != null) conversations.remove(found);
        scheduleSave();
    }

    /** Permanently removes everything in the recycle bin. */
    public synchronized int emptyTrash() {
        int removed = 0;
        for (int i = conversations.size() - 1; i >= 0; i--) {
            if (conversations.get(i).deletedAt != 0) {
                conversations.remove(i);
                removed++;
            }
        }
        if (removed > 0) scheduleSave();
        return removed;
    }

    /** Drops recycle-bin entries older than the retention period; returns how many were purged. */
    public synchronized int purgeExpired() {
        long cutoff = System.currentTimeMillis() - TRASH_KEEP_DAYS * 24L * 3600L * 1000L;
        int removed = 0;
        for (int i = conversations.size() - 1; i >= 0; i--) {
            Conversation c = conversations.get(i);
            if (c.deletedAt != 0 && c.deletedAt < cutoff) {
                conversations.remove(i);
                removed++;
            }
        }
        if (removed > 0) scheduleSave();
        return removed;
    }

    /** Bulk insert (used by the conversation importer). */
    public synchronized void putAll(List<Conversation> list) {
        if (list == null || list.isEmpty()) return;
        for (Conversation c : list) {
            if (get(c.id) == null) conversations.add(c);
        }
        scheduleSave();
    }

    public synchronized Conversation get(String id) {
        for (Conversation c : conversations) if (c.id.equals(id)) return c;
        return null;
    }

    public synchronized void put(Conversation c) {
        Conversation existing = get(c.id);
        if (existing == null) conversations.add(c);
        c.updatedAt = System.currentTimeMillis();
        scheduleSave();
    }

    public synchronized void delete(String id) {
        Conversation found = get(id);
        if (found != null) conversations.remove(found);
        scheduleSave();
    }

    public synchronized void rename(String id, String title) {
        Conversation c = get(id);
        if (c != null) {
            c.title = title == null || title.trim().isEmpty() ? fallbackTitle(c) : title.trim();
            c.titleCustom = true;
            c.updatedAt = System.currentTimeMillis();
            scheduleSave();
        }
    }

    public synchronized void clear() {
        conversations.clear();
        writeNow();
    }

    public synchronized List<Conversation> search(String query) {
        String q = query == null ? "" : query.trim().toLowerCase();
        if (q.isEmpty()) return all();
        List<Conversation> out = new ArrayList<>();
        for (Conversation c : all()) {
            if (c.title.toLowerCase().contains(q)) {
                out.add(c);
                continue;
            }
            for (Message m : c.messages) {
                if (m.content != null && m.content.toLowerCase().contains(q)) {
                    out.add(c);
                    break;
                }
            }
        }
        return out;
    }

    public static String fallbackTitle(Conversation c) {
        for (Message m : c.messages) {
            if (m.isUser() && m.content != null && !m.content.trim().isEmpty()) {
                String s = m.content.trim().replaceAll("\\s+", " ");
                if (s.length() > 18) s = s.substring(0, 18) + "…";
                return s;
            }
        }
        return "新对话";
    }

    /** Groups a timestamp into the drawer's relative sections. */
    public static String groupLabel(long ts) {
        java.util.Calendar now = java.util.Calendar.getInstance();
        java.util.Calendar then = java.util.Calendar.getInstance();
        then.setTimeInMillis(ts);
        java.util.Calendar today = (java.util.Calendar) now.clone();
        today.set(java.util.Calendar.HOUR_OF_DAY, 0);
        today.set(java.util.Calendar.MINUTE, 0);
        today.set(java.util.Calendar.SECOND, 0);
        today.set(java.util.Calendar.MILLISECOND, 0);
        long todayStart = today.getTimeInMillis();
        if (ts >= todayStart) return "今天";
        if (ts >= todayStart - 86400000L) return "昨天";
        if (ts >= todayStart - 7 * 86400000L) return "7 天内";
        if (then.get(java.util.Calendar.YEAR) == now.get(java.util.Calendar.YEAR)) return "更早";
        return then.get(java.util.Calendar.YEAR) + " 年";
    }

    public String lastOpenId() {
        return sp.getString("last_open", "");
    }

    public void setLastOpenId(String id) {
        sp.edit().putString("last_open", id == null ? "" : id).apply();
    }

    private void scheduleSave() {
        writer.execute(new Runnable() {
            @Override
            public void run() {
                writeNow();
            }
        });
    }

    public synchronized void writeNow() {
        try {
            JSONObject root = new JSONObject();
            root.put("version", 1);
            root.put("conversations", Conversation.listToJson(conversations));
            byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
            FileOutputStream out = new FileOutputStream(tmp);
            out.write(bytes);
            out.getFD().sync();
            out.close();
            if (file.exists() && !file.delete()) {
                // keep going; rename below may still succeed on some file systems
            }
            if (!tmp.renameTo(file)) {
                FileOutputStream direct = new FileOutputStream(file);
                direct.write(bytes);
                direct.close();
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Exception ignored) {
            // A failed background save must never crash the UI.
        }
    }
}
