package cn.ghwatch.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** GitHub REST / GraphQL 客户端，直接走系统网络栈（HttpURLConnection），不依赖任何第三方库。 */
public class Api {

    /** 默认直连 GitHub；仅本地测试时可指向模拟服务 */
    static String API = "https://api.github.com";

    public static class HttpErr extends Exception {
        public final int status;

        public HttpErr(int status, String msg) {
            super(msg);
            this.status = status;
        }
    }

    public static class LoadResult {
        public Models.Data data = new Models.Data();
        public Map<String, String> errors = new HashMap<>();
        public boolean anyAuthError;
    }

    /* ---------------- 基础请求 ---------------- */

    private static String request(String method, String path, String token, JSONObject body) throws HttpErr {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(path.startsWith("http") ? path : API + path);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            conn.setRequestProperty("User-Agent", "GitHubWatch/2.0 (Android Wear)");
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (body != null) {
                byte[] out = body.toString().getBytes(StandardCharsets.UTF_8);
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                conn.setFixedLengthStreamingMode(out.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(out);
                }
            } else if ("PUT".equals(method) || "POST".equals(method)) {
                conn.setDoOutput(true);
                conn.setFixedLengthStreamingMode(0);
                try (OutputStream os = conn.getOutputStream()) {
                    os.flush();
                }
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String raw = "";
            if (is != null) {
                StringBuilder sb = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line).append('\n');
                }
                raw = sb.toString();
            }
            if (code >= 400) {
                String msg = "请求失败（" + code + "）";
                try {
                    JSONObject j = new JSONObject(raw);
                    if (j.has("message")) msg = j.getString("message");
                } catch (Exception ignored) {
                }
                if (code == 401) msg = "Token 无效或已过期";
                if (code == 403 && "0".equals(conn.getHeaderField("X-RateLimit-Remaining"))) {
                    msg = "触发 GitHub API 限流，请稍后再试";
                }
                if (code == 404) msg = "找不到对应资源（404）";
                throw new HttpErr(code, msg);
            }
            if (code == 204 || code == 205) return null;
            return raw;
        } catch (HttpErr e) {
            throw e;
        } catch (Exception e) {
            throw new HttpErr(0, "网络不可用，请检查连接后重试");
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return s;
        }
    }

    /* ---------------- 字段归一化 ---------------- */

    private static Models.Notif mapNotif(JSONObject n) {
        Models.Notif o = new Models.Notif();
        JSONObject subject = n.optJSONObject("subject");
        JSONObject repo = n.optJSONObject("repository");
        o.id = n.optString("id");
        o.unread = n.optBoolean("unread");
        o.reason = n.optString("reason", "subscribed");
        o.type = subject != null ? subject.optString("type", "Issue") : "Issue";
        o.title = subject != null ? subject.optString("title", "（无标题）") : "（无标题）";
        String url = subject != null ? subject.optString("url", "") : "";
        url = url.replace("https://api.github.com/repos/", "https://github.com/").replace("/pulls/", "/pull/");
        o.url = url;
        o.repo = repo != null ? repo.optString("full_name", "") : "";
        o.time = n.optString("updated_at", n.optString("created_at", ""));
        return o;
    }

    private static Models.Task mapTask(JSONObject it) {
        Models.Task t = new Models.Task();
        t.number = it.optInt("number");
        t.title = it.optString("title", "");
        String ru = it.optString("repository_url", "");
        int idx = ru.indexOf("/repos/");
        t.repo = idx >= 0 ? ru.substring(idx + 7) : "";
        t.url = it.optString("html_url", "");
        t.isPR = it.has("pull_request") && !it.isNull("pull_request");
        t.draft = it.optBoolean("draft");
        JSONArray labels = it.optJSONArray("labels");
        if (labels != null) {
            for (int i = 0; i < labels.length(); i++) {
                JSONObject l = labels.optJSONObject(i);
                if (l != null) t.labels.add(l.optString("name", ""));
                else t.labels.add(labels.optString(i));
            }
        }
        t.comments = it.optInt("comments");
        t.time = it.optString("updated_at", it.optString("created_at", ""));
        t.body = it.optString("body", "");
        t.state = it.optString("state", "open");
        JSONObject user = it.optJSONObject("user");
        t.user = user != null ? user.optString("login", "") : "";
        return t;
    }

    private static Models.Repo mapRepo(JSONObject r) {
        Models.Repo o = new Models.Repo();
        o.full = r.optString("full_name", "");
        o.name = r.optString("name", "");
        o.desc = r.isNull("description") ? "" : r.optString("description", "");
        o.lang = r.isNull("language") ? "" : r.optString("language", "");
        o.stars = r.optInt("stargazers_count");
        o.pushed = r.optString("pushed_at", r.optString("updated_at", ""));
        o.url = r.optString("html_url", "");
        o.priv = r.optBoolean("private");
        o.issues = r.optInt("open_issues_count");
        return o;
    }

    private static Models.Event mapEvent(JSONObject e) {
        Models.Event o = new Models.Event();
        JSONObject p = e.optJSONObject("payload");
        if (p == null) p = new JSONObject();
        JSONObject repoObj = e.optJSONObject("repo");
        String repo = repoObj != null ? repoObj.optString("name", "") : "";
        String type = e.optString("type", "");
        o.type = type;
        o.repo = repo;
        o.time = e.optString("created_at", "");
        o.url = "https://github.com/" + repo;
        JSONObject actor = e.optJSONObject("actor");
        o.actor = actor != null ? actor.optString("login", "") : "";
        o.verb = type.replace("Event", "");
        o.color = "gray";
        String action = p.optString("action", "");
        switch (type) {
            case "PushEvent": {
                int n = p.optInt("size", 1);
                o.verb = "推送了 " + n + " 个提交";
                o.target = p.optString("ref", "").replace("refs/heads/", "");
                String head = p.optString("head", "");
                if (!head.isEmpty()) o.url = "https://github.com/" + repo + "/commit/" + head;
                o.color = "green";
                break;
            }
            case "PullRequestEvent": {
                JSONObject pr = p.optJSONObject("pull_request");
                if (pr == null) pr = new JSONObject();
                String m;
                if ("opened".equals(action)) m = "打开";
                else if ("closed".equals(action)) m = pr.optBoolean("merged") ? "合并" : "关闭";
                else if ("reopened".equals(action)) m = "重新打开";
                else if ("synchronize".equals(action)) m = "更新";
                else m = action;
                o.verb = m + " PR";
                o.target = "#" + p.optInt("number") + " " + pr.optString("title", "");
                o.url = pr.optString("html_url", o.url);
                o.color = pr.optBoolean("merged") ? "purple" : "green";
                break;
            }
            case "PullRequestReviewEvent": {
                o.verb = "submitted".equals(action) ? "评审了 PR" : "更新了评审";
                JSONObject pr = p.optJSONObject("pull_request");
                if (pr != null) {
                    o.target = "#" + pr.optInt("number");
                    o.url = pr.optString("html_url", o.url);
                }
                o.color = "purple";
                break;
            }
            case "IssuesEvent": {
                JSONObject is = p.optJSONObject("issue");
                if (is == null) is = new JSONObject();
                String m;
                if ("opened".equals(action)) m = "新建";
                else if ("closed".equals(action)) m = "关闭";
                else if ("reopened".equals(action)) m = "重新打开";
                else m = action;
                o.verb = m + " Issue";
                o.target = "#" + is.optInt("number") + " " + is.optString("title", "");
                o.url = is.optString("html_url", o.url);
                o.color = "orange";
                break;
            }
            case "IssueCommentEvent": {
                o.verb = "评论了";
                JSONObject is = p.optJSONObject("issue");
                if (is != null) o.target = "#" + is.optInt("number") + " " + is.optString("title", "");
                JSONObject cm = p.optJSONObject("comment");
                if (cm != null) o.url = cm.optString("html_url", o.url);
                o.color = "blue";
                break;
            }
            case "WatchEvent":
                o.verb = "Star 了";
                o.color = "yellow";
                break;
            case "ForkEvent":
                o.verb = "Fork 了";
                o.color = "blue";
                break;
            case "CreateEvent": {
                String rt = p.optString("ref_type", "引用");
                o.verb = "创建了 " + ("repository".equals(rt) ? "仓库" : rt);
                o.target = "repository".equals(rt) ? "" : p.optString("ref", "");
                o.color = "green";
                break;
            }
            case "ReleaseEvent": {
                o.verb = "发布了版本";
                JSONObject rel = p.optJSONObject("release");
                if (rel != null) {
                    o.target = rel.optString("tag_name", "");
                    o.url = rel.optString("html_url", o.url);
                }
                o.color = "yellow";
                break;
            }
            case "DeleteEvent":
                o.verb = "删除了 " + p.optString("ref_type", "引用");
                o.target = p.optString("ref", "");
                o.color = "orange";
                break;
            default:
                break;
        }
        if (o.target == null) o.target = "";
        return o;
    }

    /* ---------------- 贡献日历 ---------------- */

    private static String ymd(Calendar c) {
        return String.format(Locale.US, "%04d-%02d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    private static Models.Contrib loadContrib(String token, String login) throws HttpErr {
        String query = "query($login:String!){user(login:$login){contributionsCollection{contributionCalendar{totalContributions weeks{contributionDays{date contributionCount}}}}}}";
        JSONObject body = new JSONObject();
        try {
            body.put("query", query);
            JSONObject vars = new JSONObject();
            vars.put("login", login);
            body.put("variables", vars);
        } catch (Exception e) {
            throw new HttpErr(0, "构造请求失败");
        }
        String raw = request("POST", "/graphql", token, body);
        try {
            JSONObject j = new JSONObject(raw);
            JSONObject data = j.optJSONObject("data");
            JSONObject user = data != null ? data.optJSONObject("user") : null;
            JSONObject cc = user != null ? user.optJSONObject("contributionsCollection") : null;
            JSONObject cal = cc != null ? cc.optJSONObject("contributionCalendar") : null;
            if (cal == null) throw new HttpErr(200, "没有读到贡献日历");
            Map<String, Integer> map = new HashMap<>();
            JSONArray weeks = cal.optJSONArray("weeks");
            if (weeks != null) {
                for (int i = 0; i < weeks.length(); i++) {
                    JSONArray days = weeks.getJSONObject(i).optJSONArray("contributionDays");
                    if (days == null) continue;
                    for (int k = 0; k < days.length(); k++) {
                        JSONObject d = days.getJSONObject(k);
                        map.put(d.optString("date"), d.optInt("contributionCount"));
                    }
                }
            }
            Calendar today = Calendar.getInstance();
            today.set(Calendar.HOUR_OF_DAY, 12);
            today.set(Calendar.MINUTE, 0);
            today.set(Calendar.SECOND, 0);
            today.set(Calendar.MILLISECOND, 0);
            Calendar start = (Calendar) today.clone();
            start.add(Calendar.DATE, -(today.get(Calendar.DAY_OF_WEEK) - 1) - 26 * 7);
            Models.Contrib c = new Models.Contrib();
            Calendar d = (Calendar) start.clone();
            while (!d.after(today)) {
                Models.Day day = new Models.Day();
                day.date = ymd(d);
                Integer v = map.get(day.date);
                day.count = v == null ? 0 : v;
                c.days.add(day);
                d.add(Calendar.DATE, 1);
            }
            Demo.fillStats(c);
            return c;
        } catch (HttpErr e) {
            throw e;
        } catch (Exception e) {
            throw new HttpErr(200, "解析贡献日历失败");
        }
    }

    /* ---------------- 汇总拉取 ---------------- */

    private static String searchQ(String q) {
        return "/search/issues?q=" + enc(q) + "&per_page=12&sort=updated";
    }

    private static String jobName(String key) {
        switch (key) {
            case "assigned": return "指派给我的待办";
            case "review": return "待我评审的 PR";
            case "created": return "我创建的待办";
            case "contrib": return "贡献日历";
            case "events": return "动态";
            case "starred": return "Star 仓库";
            case "repos": return "我的仓库";
            case "notifs": return "通知";
            default: return key;
        }
    }

    /** 拉取全部数据。会阻塞当前线程（在后台线程调用）。 */
    public static LoadResult load(String mode, String token, String login) throws HttpErr {
        boolean tokenMode = "token".equals(mode);
        LoadResult out = new LoadResult();
        String realLogin = login;

        if (tokenMode) {
            JSONObject user = new JSONObject(request("GET", "/user", token, null));
            Models.User u = new Models.User();
            u.login = user.optString("login", "");
            u.name = user.isNull("name") ? "" : user.optString("name", "");
            realLogin = u.login;
            out.data.user = u;
        } else {
            Models.User u = new Models.User();
            u.login = login == null ? "" : login;
            out.data.user = u;
        }
        final String u = enc(realLogin == null ? "" : realLogin);
        final String finalLogin = realLogin == null ? "" : realLogin;

        Map<String, Callable<Object>> jobs = new LinkedHashMap<>();
        if (tokenMode) {
            jobs.put("notifs", () -> {
                JSONArray arr = new JSONArray(request("GET", "/notifications?all=false&per_page=25", token, null));
                List<Models.Notif> list = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) list.add(mapNotif(arr.getJSONObject(i)));
                return list;
            });
            jobs.put("assigned", () -> {
                JSONObject j = new JSONObject(request("GET", searchQ("is:open assignee:@me"), token, null));
                return taskList(j);
            });
            jobs.put("review", () -> {
                JSONObject j = new JSONObject(request("GET", searchQ("is:open review-requested:@me"), token, null));
                return taskList(j);
            });
            jobs.put("created", () -> {
                JSONObject j = new JSONObject(request("GET", searchQ("is:open author:@me"), token, null));
                return taskList(j);
            });
            jobs.put("contrib", () -> loadContrib(token, finalLogin));
            jobs.put("events", () -> {
                JSONArray arr = new JSONArray(request("GET", "/users/" + u + "/received_events?per_page=30", token, null));
                return eventList(arr);
            });
            jobs.put("starred", () -> {
                JSONArray arr = new JSONArray(request("GET", "/users/" + u + "/starred?per_page=20&sort=created", token, null));
                return repoList(arr);
            });
            jobs.put("repos", () -> {
                JSONArray arr = new JSONArray(request("GET", "/user/repos?sort=pushed&per_page=20&affiliation=owner", token, null));
                return repoList(arr);
            });
        } else {
            jobs.put("events", () -> {
                JSONArray arr = new JSONArray(request("GET", "/users/" + u + "/received_events?per_page=30", token, null));
                return eventList(arr);
            });
            jobs.put("starred", () -> {
                JSONArray arr = new JSONArray(request("GET", "/users/" + u + "/starred?per_page=20&sort=created", token, null));
                return repoList(arr);
            });
            jobs.put("repos", () -> {
                JSONArray arr = new JSONArray(request("GET", "/users/" + u + "/repos?sort=pushed&per_page=20", token, null));
                return repoList(arr);
            });
        }

        ExecutorService pool = Executors.newFixedThreadPool(Math.min(5, jobs.size()));
        Map<String, Future<Object>> futures = new LinkedHashMap<>();
        for (Map.Entry<String, Callable<Object>> e : jobs.entrySet()) {
            futures.put(e.getKey(), pool.submit(e.getValue()));
        }
        for (Map.Entry<String, Future<Object>> e : futures.entrySet()) {
            String key = e.getKey();
            Future<Object> f = e.getValue();
            try {
                Object v = f.get(28, TimeUnit.SECONDS);
                switch (key) {
                    case "notifs": out.data.notifs = castList(v); break;
                    case "assigned": out.data.assigned = castList(v); break;
                    case "review": out.data.review = castList(v); break;
                    case "created": out.data.created = castList(v); break;
                    case "contrib": out.data.contrib = (Models.Contrib) v; break;
                    case "events": out.data.events = castList(v); break;
                    case "starred": out.data.starred = castList(v); break;
                    case "repos": out.data.repos = castList(v); break;
                    default: break;
                }
            } catch (TimeoutException te) {
                f.cancel(true);
                out.errors.put(key, jobName(key) + " 读取超时");
            } catch (ExecutionException ee) {
                Throwable cause = ee.getCause();
                String msg = cause != null && cause.getMessage() != null ? cause.getMessage() : "加载失败";
                if (cause instanceof HttpErr) {
                    if (((HttpErr) cause).status == 401) out.anyAuthError = true;
                    if (((HttpErr) cause).status == 404 && !tokenMode) msg = "找不到该用户";
                }
                out.errors.put(key, msg);
            } catch (InterruptedException ie) {
                out.errors.put(key, "已取消");
                Thread.currentThread().interrupt();
            }
        }
        pool.shutdownNow();
        return out;
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> castList(Object o) {
        return (List<T>) o;
    }

    private static List<Models.Task> taskList(JSONObject j) throws Exception {
        List<Models.Task> list = new ArrayList<>();
        JSONArray items = j.optJSONArray("items");
        if (items == null) return list;
        for (int i = 0; i < items.length(); i++) list.add(mapTask(items.getJSONObject(i)));
        return list;
    }

    private static List<Models.Event> eventList(JSONArray arr) throws Exception {
        List<Models.Event> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) list.add(mapEvent(arr.getJSONObject(i)));
        return list;
    }

    private static List<Models.Repo> repoList(JSONArray arr) throws Exception {
        List<Models.Repo> list = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) list.add(mapRepo(arr.getJSONObject(i)));
        return list;
    }

    /* ---------------- 写操作 ---------------- */

    public static void markRead(String token, String id) throws HttpErr {
        request("PUT", "/notifications/threads/" + enc(id), token, null);
    }

    public static void markAllRead(String token) throws HttpErr {
        JSONObject body = new JSONObject();
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            body.put("last_read_at", f.format(new Date()));
        } catch (Exception ignored) {
        }
        request("PUT", "/notifications", token, body);
    }

    /** 读取 Issue / PR 正文 */
    public static String fetchBody(String token, String repo, int number) throws HttpErr {
        String raw = request("GET", "/repos/" + repo + "/issues/" + number, token, null);
        try {
            String body = new JSONObject(raw).optString("body", "");
            return body == null ? "" : body;
        } catch (Exception e) {
            return "";
        }
    }
}
