package cn.ghwatch.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 数据模型 + 本地缓存用的 JSON 序列化。 */
public class Models {

    public static class Notif {
        public String id = "", title = "", repo = "", time = "", url = "";
        public String reason = "subscribed", type = "Issue";
        public boolean unread;
    }

    public static class Task {
        public int number, comments;
        public String title = "", repo = "", url = "", time = "", body = "", state = "open", user = "";
        public boolean isPR, draft, bodyLoaded, bodyLoading;
        public List<String> labels = new ArrayList<>();
    }

    public static class Repo {
        public String full = "", name = "", desc = "", lang = "", pushed = "", url = "";
        public int stars, issues;
        public boolean priv;
    }

    public static class Event {
        public String verb = "", target = "", repo = "", time = "", url = "", color = "", actor = "", type = "";
    }

    public static class Day {
        public String date = "";
        public int count;
    }

    public static class Contrib {
        public int total, streak, longest;
        public List<Day> days = new ArrayList<>();
    }

    public static class User {
        public String login = "", name = "";
    }

    public static class Data {
        public List<Notif> notifs = new ArrayList<>();
        public List<Task> assigned = new ArrayList<>();
        public List<Task> review = new ArrayList<>();
        public List<Task> created = new ArrayList<>();
        public Contrib contrib;
        public List<Event> events = new ArrayList<>();
        public List<Repo> starred = new ArrayList<>();
        public List<Repo> repos = new ArrayList<>();
        public User user;

        public List<Task> tasks(String key) {
            if ("review".equals(key)) return review;
            if ("created".equals(key)) return created;
            return assigned;
        }

        public boolean hasAnyData() {
            return !notifs.isEmpty() || !repos.isEmpty() || !events.isEmpty() || contrib != null;
        }
    }

    /* ---------------- JSON 写出（缓存） ---------------- */

    private static JSONObject notifJson(Notif n) {
        JSONObject o = new JSONObject();
        o.put("id", n.id); o.put("title", n.title); o.put("repo", n.repo);
        o.put("time", n.time); o.put("url", n.url); o.put("reason", n.reason);
        o.put("type", n.type); o.put("unread", n.unread);
        return o;
    }

    private static Notif notifFrom(JSONObject o) {
        Notif n = new Notif();
        n.id = o.optString("id"); n.title = o.optString("title"); n.repo = o.optString("repo");
        n.time = o.optString("time"); n.url = o.optString("url"); n.reason = o.optString("reason", "subscribed");
        n.type = o.optString("type", "Issue"); n.unread = o.optBoolean("unread");
        return n;
    }

    private static JSONObject taskJson(Task t) {
        JSONObject o = new JSONObject();
        o.put("number", t.number); o.put("title", t.title); o.put("repo", t.repo);
        o.put("url", t.url); o.put("time", t.time); o.put("body", t.body == null ? "" : t.body);
        o.put("state", t.state); o.put("user", t.user); o.put("isPR", t.isPR); o.put("draft", t.draft);
        o.put("comments", t.comments);
        o.put("labels", new JSONArray(t.labels));
        return o;
    }

    private static Task taskFrom(JSONObject o) {
        Task t = new Task();
        t.number = o.optInt("number"); t.title = o.optString("title"); t.repo = o.optString("repo");
        t.url = o.optString("url"); t.time = o.optString("time"); t.body = o.optString("body");
        t.state = o.optString("state", "open"); t.user = o.optString("user");
        t.isPR = o.optBoolean("isPR"); t.draft = o.optBoolean("draft");
        t.comments = o.optInt("comments");
        t.bodyLoaded = t.body != null && !t.body.isEmpty();
        JSONArray a = o.optJSONArray("labels");
        if (a != null) for (int i = 0; i < a.length(); i++) t.labels.add(a.optString(i));
        return t;
    }

    private static JSONObject repoJson(Repo r) {
        JSONObject o = new JSONObject();
        o.put("full", r.full); o.put("name", r.name); o.put("desc", r.desc); o.put("lang", r.lang);
        o.put("pushed", r.pushed); o.put("url", r.url); o.put("stars", r.stars);
        o.put("issues", r.issues); o.put("priv", r.priv);
        return o;
    }

    private static Repo repoFrom(JSONObject o) {
        Repo r = new Repo();
        r.full = o.optString("full"); r.name = o.optString("name"); r.desc = o.optString("desc");
        r.lang = o.optString("lang"); r.pushed = o.optString("pushed"); r.url = o.optString("url");
        r.stars = o.optInt("stars"); r.issues = o.optInt("issues"); r.priv = o.optBoolean("priv");
        return r;
    }

    private static JSONObject eventJson(Event e) {
        JSONObject o = new JSONObject();
        o.put("verb", e.verb); o.put("target", e.target); o.put("repo", e.repo); o.put("time", e.time);
        o.put("url", e.url); o.put("color", e.color); o.put("actor", e.actor); o.put("type", e.type);
        return o;
    }

    private static Event eventFrom(JSONObject o) {
        Event e = new Event();
        e.verb = o.optString("verb"); e.target = o.optString("target"); e.repo = o.optString("repo");
        e.time = o.optString("time"); e.url = o.optString("url"); e.color = o.optString("color");
        e.actor = o.optString("actor"); e.type = o.optString("type");
        return e;
    }

    public static String toJson(Data d) {
        JSONObject o = new JSONObject();
        JSONArray notifs = new JSONArray();
        for (Notif n : d.notifs) notifs.put(notifJson(n));
        o.put("notifs", notifs);
        for (String key : new String[]{"assigned", "review", "created"}) {
            JSONArray a = new JSONArray();
            for (Task t : d.tasks(key)) a.put(taskJson(t));
            o.put(key, a);
        }
        if (d.contrib != null) {
            JSONObject c = new JSONObject();
            c.put("total", d.contrib.total); c.put("streak", d.contrib.streak); c.put("longest", d.contrib.longest);
            JSONArray days = new JSONArray();
            for (Day day : d.contrib.days) {
                JSONObject dd = new JSONObject();
                dd.put("date", day.date); dd.put("count", day.count);
                days.put(dd);
            }
            c.put("days", days);
            o.put("contrib", c);
        }
        JSONArray evs = new JSONArray();
        for (Event e : d.events) evs.put(eventJson(e));
        o.put("events", evs);
        for (String key : new String[]{"starred", "repos"}) {
            JSONArray a = new JSONArray();
            for (Repo r : ("starred".equals(key) ? d.starred : d.repos)) a.put(repoJson(r));
            o.put(key, a);
        }
        if (d.user != null) {
            JSONObject u = new JSONObject();
            u.put("login", d.user.login); u.put("name", d.user.name);
            o.put("user", u);
        }
        return o.toString();
    }

    public static Data fromJson(String raw) {
        try {
            JSONObject o = new JSONObject(raw);
            Data d = new Data();
            JSONArray notifs = o.optJSONArray("notifs");
            if (notifs != null) for (int i = 0; i < notifs.length(); i++) d.notifs.add(notifFrom(notifs.getJSONObject(i)));
            for (String key : new String[]{"assigned", "review", "created"}) {
                JSONArray a = o.optJSONArray(key);
                if (a == null) continue;
                List<Task> list = d.tasks(key);
                for (int i = 0; i < a.length(); i++) list.add(taskFrom(a.getJSONObject(i)));
            }
            JSONObject c = o.optJSONObject("contrib");
            if (c != null) {
                Contrib cc = new Contrib();
                cc.total = c.optInt("total"); cc.streak = c.optInt("streak"); cc.longest = c.optInt("longest");
                JSONArray days = c.optJSONArray("days");
                if (days != null) for (int i = 0; i < days.length(); i++) {
                    JSONObject dd = days.getJSONObject(i);
                    Day day = new Day();
                    day.date = dd.optString("date"); day.count = dd.optInt("count");
                    cc.days.add(day);
                }
                d.contrib = cc;
            }
            JSONArray evs = o.optJSONArray("events");
            if (evs != null) for (int i = 0; i < evs.length(); i++) d.events.add(eventFrom(evs.getJSONObject(i)));
            for (String key : new String[]{"starred", "repos"}) {
                JSONArray a = o.optJSONArray(key);
                if (a == null) continue;
                List<Repo> list = "starred".equals(key) ? d.starred : d.repos;
                for (int i = 0; i < a.length(); i++) list.add(repoFrom(a.getJSONObject(i)));
            }
            JSONObject u = o.optJSONObject("user");
            if (u != null) {
                User uu = new User();
                uu.login = u.optString("login"); uu.name = u.optString("name");
                d.user = uu;
            }
            return d;
        } catch (Exception e) {
            return null;
        }
    }
}
