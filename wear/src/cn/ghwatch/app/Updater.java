package cn.ghwatch.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Handler;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 应用内自动更新：从 GitHub Release 读取最新版本，优先从官网托管的 APK 直链下载，
 * 失败时依次回退 GitHub Release 附件与蓝奏云，并校验 SHA-256。
 * 只依赖公开地址（无需 Token），因此可以永久使用。
 */
public class Updater {

    public static final String REPO = "nim661585-bit/github-watch";
    /** 进入应用时后台检测更新的最小间隔（进程内节流，避免频繁请求） */
    static final long AUTO_INTERVAL = 5L * 60 * 1000;
    /** 官网（在线安装/下载页），App 内「官网」按钮的弹窗使用 */
    public static final String SITE_BASE = "https://a2d6323a27a697201.app.workbuddy.host";
    public static final String SITE_SHARE_CODE = "JQ5245IG5Z";
    public static final String SITE_URL = SITE_BASE + "/?sharecode=" + SITE_SHARE_CODE;

    /** 官网托管的 APK 直链（自动更新主下载源）：{SITE_BASE}/GitHubWatch-<版本>.apk?sharecode=... */
    public static String siteApkUrl(String tag) {
        String ver = tag == null ? "" : tag.trim();
        if (ver.startsWith("v") || ver.startsWith("V")) ver = ver.substring(1);
        return SITE_BASE + "/GitHubWatch-" + ver + ".apk?sharecode=" + SITE_SHARE_CODE;
    }
    /** 蓝奏云备用下载文件夹（全部版本 APK 都在这个文件夹里，带提取码；App 内按钮与 README/Release 共用） */
    public static final String LANZOU_FOLDER_URL = "http://wwbka.iyiy7.com/b01jtnpsyb";
    public static final String LANZOU_FOLDER_PWD = "ghw7";
    /** 公开计数服务（仅统计次数，不携带任何账号或设备信息） */
    public static final String STATS_BASE = "https://abacus.jasoncameron.dev";
    public static final String STATS_NS = "github-watch-nim661585";
    /** 统计上报开关（单元测试时关闭） */
    public static volatile boolean statsEnabled = true;
    /** 内置兜底的蓝奏云单文件直链（自动更新兜底用；Release 说明中有更新的直链时优先用最新的） */
    public static final String BUILTIN_LANZOU_URL = "http://wwbka.iyiy7.com/iFhtl4kkbiti";
    public static final String BUILTIN_LANZOU_PWD = "hvq1";

    public interface Listener {
        /** 状态变化：刷新界面；toast 非空时弹一条轻提示 */
        void onUpdate(State s, String toast);
        /** 进入应用后台检测到新版本：请用户选择「立即更新」或「取消」 */
        default void onUpdateAvailable(State s) { }
        /** 更新包下载并校验完成：请用户选择「直接安装」或「保存安装包」 */
        default void onUpdateReady(State s) { }
    }

    private final Context ctx;
    private final State S;
    private final SharedPreferences sp;
    private final ExecutorService pool;
    private final Handler main;
    private final Listener listener;

    private boolean busy;
    private String readyTag, readyPath;
    /** 自动检测发现、等待用户确认下载的新版本 */
    private Rel pendingRel;
    /** 本次运行中用户点过「取消」的版本，避免反复弹窗（重启应用后会重新提示） */
    private String ignoredTag = "";
    private long lastAutoAt = 0;

    public static class Rel {
        public String tag = "", notes = "", url = "", name = "", digest = "";
        /** GitHub Release 附件地址（官网直链失败时的备用源） */
        public String githubUrl = "";
        public String lanzouUrl = "", lanzouPwd = "";
        public String folderUrl = "", folderPwd = "";
        public long size;
    }

    public Updater(Context ctx, State S, ExecutorService pool, Handler main, Listener listener) {
        this.ctx = ctx.getApplicationContext();
        this.S = S;
        this.pool = pool;
        this.main = main;
        this.listener = listener;
        this.sp = this.ctx.getSharedPreferences("ghw", Context.MODE_PRIVATE);
        S.appVersion = currentVersion();
    }

    public String currentVersion() {
        String v = "0.0.0";
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            if (pi.versionName != null && !pi.versionName.isEmpty()) v = pi.versionName;
        } catch (Exception ignored) {
        }
        return v;
    }

    /** 启动时恢复上次已下载、尚未安装的更新 */
    public void restore() {
        String tag = sp.getString("upd.tag", null);
        String file = sp.getString("upd.file", null);
        if (tag != null && file != null) {
            File f = new File(file);
            if (f.isFile() && f.length() > 0 && cmp(tag, S.appVersion) > 0) {
                readyTag = tag;
                readyPath = file;
                S.updTag = tag;
                S.updState = "ready";
                S.updProgress = 100;
            }
        }
    }

    /** 进入软件时后台静默检测更新；发现新版本会提示用户选择「立即更新」或「取消」 */
    public void autoCheck() {
        if (busy) return;
        String st = S.updState;
        if (st != null && !"idle".equals(st) && !"uptodate".equals(st) && !"error".equals(st)) return;
        long now = System.currentTimeMillis();
        if (now - lastAutoAt < AUTO_INTERVAL) return;
        lastAutoAt = now;
        check(false);
    }

    /** 检查更新；manual=true 表示用户主动点击，会有明确反馈 */
    public void check(final boolean manual) {
        if (busy) return;
        busy = true;
        if (manual || !"ready".equals(S.updState)) {
            S.updState = "checking";
            S.updErr = null;
        }
        emit(null);
        pool.execute(() -> {
            Rel rel = null;
            String err = null;
            boolean uptodate = false;
            try {
                rel = fetchLatest();
                if (rel == null || cmp(rel.tag, S.appVersion) <= 0) uptodate = true;
            } catch (Exception e) {
                err = e.getMessage() == null ? "网络不可用，请稍后重试" : e.getMessage();
            }
            final Rel frel = rel;
            final String ferr = err;
            final boolean fup = uptodate;
            main.post(() -> {
                sp.edit().putLong("upd.checkAt", System.currentTimeMillis()).apply();
                if (ferr != null) {
                    busy = false;
                    boolean keepReady = "ready".equals(S.updState);
                    if (!keepReady) {
                        S.updState = "error";
                        S.updErr = ferr;
                    }
                    emit(manual ? "检查更新失败：" + ferr : null);
                    return;
                }
                if (fup || frel == null) {
                    busy = false;
                    // 已有下载好的更新时不要覆盖掉它
                    if (!"ready".equals(S.updState)) S.updState = "uptodate";
                    emit(manual ? "已是最新版本 v" + S.appVersion : null);
                    return;
                }
                // 发现新版本
                S.updTag = frel.tag;
                S.updNotes = frel.notes == null ? "" : frel.notes;
                S.updErr = null;
                S.updProgress = 0;
                S.updSize = frel.size;
                if (!manual) {
                    // 后台自动检测：本次运行中用户已取消过同一版本则不再打扰
                    if (frel.tag.equals(ignoredTag)) {
                        busy = false;
                        if (!"ready".equals(S.updState)) S.updState = "idle";
                        emit(null);
                        return;
                    }
                    // 先提示用户「立即更新 / 取消」，确认后再下载
                    pendingRel = frel;
                    S.updState = "available";
                    busy = false;
                    emit(null);
                    if (listener != null) listener.onUpdateAvailable(S);
                    return;
                }
                // 用户主动点击底部「检查更新」：直接下载
                S.updState = "downloading";
                emit(null);
                startDownload(frel);
            });
        });
    }

    /** 用户在「发现新版本」提示中点击「立即更新」：开始后台下载 */
    public void confirmDownload() {
        if (pendingRel == null || !"available".equals(S.updState)) return;
        Rel rel = pendingRel;
        pendingRel = null;
        busy = true;
        S.updState = "downloading";
        S.updProgress = 0;
        S.updErr = null;
        emit(null);
        startDownload(rel);
    }

    /** 用户在「发现新版本」提示中点击「取消」：本次运行不再自动提示同一版本 */
    public void cancelAvailable() {
        if ("available".equals(S.updState)) {
            ignoredTag = S.updTag == null ? "" : S.updTag;
            pendingRel = null;
            busy = false;
            S.updState = "idle";
            emit(null);
        }
    }

    /** 下载好的安装包路径；没有则返回 null */
    public String readyPath() {
        return "ready".equals(S.updState) ? readyPath : null;
    }

    public String readyVersion() {
        return readyTag;
    }

    /* ---------------- 网络 ---------------- */

    private Rel fetchLatest() throws Exception {
        HttpURLConnection c = null;
        try {
            URL u = new URL("https://api.github.com/repos/" + REPO + "/releases/latest");
            c = (HttpURLConnection) u.openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
            c.setRequestProperty("User-Agent", "GitHubWatch/stat (Android Wear)");
            int code = c.getResponseCode();
            String raw = readAll(code >= 400 ? c.getErrorStream() : c.getInputStream());
            if (code == 404) return null; // 还没有发布过 Release
            if (code == 403 || code == 429) {
                // 匿名 API 限额用尽时，退回到 github.com/releases/latest 的 302 跳转（不占 API 配额）
                try {
                    Rel fb = fetchLatestFallback();
                    if (fb != null) return fb;
                } catch (Exception ignored) {
                }
                throw new Exception("触发 GitHub 限流，请稍后再试");
            }
            if (code >= 400) {
                String m = "GitHub 返回 " + code;
                try {
                    String jm = new JSONObject(raw).optString("message", "");
                    if (!jm.isEmpty()) m = jm;
                } catch (Exception ignored) {
                }
                throw new Exception(m);
            }
            JSONObject j = new JSONObject(raw);
            Rel r = new Rel();
            r.tag = j.optString("tag_name", "").trim();
            r.notes = j.optString("body", "");
            parseNotes(r);
            JSONArray assets = j.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    String n = a.optString("name", "");
                    if (n.toLowerCase(Locale.US).endsWith(".apk")) {
                        r.name = n;
                        r.githubUrl = a.optString("browser_download_url", "");
                        r.size = a.optLong("size", 0);
                        String d = a.optString("digest", "");
                        if (!d.isEmpty()) r.digest = d; // 否则保留 notes 中解析出的 SHA-256
                        break;
                    }
                }
            }
            if (!r.tag.isEmpty()) r.url = siteApkUrl(r.tag);
            if (r.tag.isEmpty() || (r.url.isEmpty() && r.githubUrl.isEmpty())) return null;
            return r;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /**
     * 备用通道：请求 github.com/<repo>/releases/latest，读取 302 Location 得到 tag，
     * 再拼出固定命名的 APK 下载地址。不占用 API 配额，因此不会受匿名限流影响。
     */
    private Rel fetchLatestFallback() throws Exception {
        HttpURLConnection c = null;
        try {
            URL u = new URL("https://github.com/" + REPO + "/releases/latest");
            c = (HttpURLConnection) u.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "GitHubWatch/stat (Android Wear)");
            c.setRequestProperty("Accept", "text/html");
            c.getResponseCode();
            String loc = c.getHeaderField("Location");
            if (loc == null || !loc.contains("/releases/tag/")) return null;
            String tag = loc.substring(loc.indexOf("/releases/tag/") + "/releases/tag/".length());
            int cut = tag.length();
            for (char ch : new char[]{'?', '#', '/'}) {
                int i = tag.indexOf(ch);
                if (i >= 0 && i < cut) cut = i;
            }
            tag = URLDecoder.decode(tag.substring(0, cut), "UTF-8").trim();
            if (tag.isEmpty()) return null;
            String ver = (tag.startsWith("v") || tag.startsWith("V")) ? tag.substring(1) : tag;
            Rel r = new Rel();
            r.tag = tag;
            r.name = "GitHubWatch-" + ver + ".apk";
            r.githubUrl = "https://github.com/" + REPO + "/releases/download/" + tag + "/" + r.name;
            r.url = siteApkUrl(tag);
            return r;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static final Pattern P_SHA = Pattern.compile("SHA-256[：:]\\s*([0-9a-fA-F]{64})");
    private static final Pattern P_LANZOU = Pattern.compile("蓝奏云直链[^\\n]*?[：:]\\s*(https?://[^\\s\\u4e00-\\u9fa5]+)");
    private static final Pattern P_LANZOU_OLD = Pattern.compile("蓝奏云备用下载(?!（全部版本|\\(全部版本)[^\\n]*?[：:]\\s*(https?://[^\\s\\u4e00-\\u9fa5]+)");
    private static final Pattern P_LANZOU_FOLDER = Pattern.compile("蓝奏云(?:文件夹|备用下载（全部版本|备用下载\\(全部版本)[^\\n]*?[：:]\\s*(https?://[^\\s\\u4e00-\\u9fa5]+)");
    private static final Pattern P_PWD = Pattern.compile("提取码[：:]\\s*([A-Za-z0-9]+)");

    /** 从 Release 说明中解析蓝奏云单文件直链（自动更新备用源）、文件夹链接与 APK 的 SHA-256 */
    static void parseNotes(Rel r) {
        String notes = r.notes == null ? "" : r.notes;
        Matcher sm = P_SHA.matcher(notes);
        if (sm.find() && (r.digest == null || r.digest.isEmpty())) {
            r.digest = "sha256:" + sm.group(1).toLowerCase(Locale.US);
        }
        // 单文件直链：优先“蓝奏云直链”一行；旧版说明没有该行时退回旧的“蓝奏云备用下载”单文件链接
        Matcher lm = P_LANZOU.matcher(notes);
        if (!lm.find()) {
            lm = P_LANZOU_OLD.matcher(notes);
            if (!lm.find()) lm = null;
        }
        if (lm != null) {
            r.lanzouUrl = lm.group(1).trim();
            r.lanzouPwd = pwdAfter(notes, lm.end());
        }
        // 文件夹链接（全部版本安装包），解析不到时用内置文件夹
        Matcher fm = P_LANZOU_FOLDER.matcher(notes);
        if (fm.find()) {
            r.folderUrl = fm.group(1).trim();
            r.folderPwd = pwdAfter(notes, fm.end());
        }
        if (r.folderUrl.isEmpty()) {
            r.folderUrl = LANZOU_FOLDER_URL;
            r.folderPwd = LANZOU_FOLDER_PWD;
        }
        if (r.folderPwd.isEmpty()) r.folderPwd = LANZOU_FOLDER_PWD;
    }

    /** 取匹配位置所在行、URL 之后的第一个提取码 */
    private static String pwdAfter(String notes, int from) {
        int le = notes.indexOf('\n', from);
        if (le < 0) le = notes.length();
        Matcher pm = P_PWD.matcher(notes.substring(from, le));
        return pm.find() ? pm.group(1) : "";
    }

    private static String readAll(InputStream is) throws Exception {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    private void startDownload(final Rel rel) {
        pool.execute(() -> {
            File dir = new File(ctx.getCacheDir(), "updates");
            if (!dir.exists()) dir.mkdirs();
            File tmp = new File(dir, "download.tmp");
            File dst = new File(dir, "GitHubWatch-" + safe(rel.tag) + ".apk");
            List<String> errs = new ArrayList<>();
            boolean ok = false;
            try {
                // 主源：官网托管的 APK 直链（国内访问快）
                if (!rel.url.isEmpty()) {
                    try {
                        fetchApk(rel.url, null, tmp, rel.size, rel.digest);
                        ok = true;
                    } catch (Exception e) {
                        errs.add("官网直链：" + (e.getMessage() == null ? "下载失败" : e.getMessage()));
                        if (tmp.exists()) tmp.delete();
                    }
                }
                // 次源：GitHub Release 附件
                if (!ok && rel.githubUrl != null && !rel.githubUrl.isEmpty() && !rel.githubUrl.equals(rel.url)) {
                    try {
                        fetchApk(rel.githubUrl, null, tmp, rel.size, rel.digest);
                        ok = true;
                    } catch (Exception e) {
                        errs.add("GitHub：" + (e.getMessage() == null ? "下载失败" : e.getMessage()));
                        if (tmp.exists()) tmp.delete();
                    }
                }
                // 备用源：蓝奏云国内加速（主源失败时尝试；优先用 Release 说明自动获取的最新链接，
                // 解析不到则回退到软件内置的蓝奏云链接）
                if (!ok) {
                    boolean fromNotes = rel.lanzouUrl != null && !rel.lanzouUrl.isEmpty();
                    String lzUrl = fromNotes ? rel.lanzouUrl : BUILTIN_LANZOU_URL;
                    String lzPwd = fromNotes ? rel.lanzouPwd : BUILTIN_LANZOU_PWD;
                    try {
                        String ua = "GitHubWatch/" + S.appVersion + " (Android Wear)";
                        String direct = new Lanzou(new Lanzou.NetFetcher(ua))
                                .resolveDirectUrl(lzUrl, lzPwd);
                        fetchApk(direct, lzUrl, tmp, rel.size, rel.digest);
                        ok = true;
                    } catch (Exception e) {
                        errs.add("蓝奏云：" + (e.getMessage() == null ? "下载失败" : e.getMessage()));
                        if (tmp.exists()) tmp.delete();
                    }
                }
                if (!ok) throw new Exception(String.join("；", errs));
                // 清掉旧版本缓存
                File[] olds = dir.listFiles();
                if (olds != null) {
                    for (File o : olds) if (!o.equals(dst) && !o.equals(tmp)) o.delete();
                }
                if (dst.exists()) dst.delete();
                if (!tmp.renameTo(dst)) throw new Exception("保存安装包失败");
                final String fdst = dst.getAbsolutePath();
                main.post(() -> finishDownload(rel.tag, fdst));
            } catch (Exception e) {
                if (tmp.exists()) tmp.delete();
                final String fe = e.getMessage() == null ? "下载失败" : e.getMessage();
                main.post(() -> finishError(fe));
            }
        });
    }

    /** 从单个 URL 下载 APK 并校验 SHA-256（结果写入 tmp） */
    private void fetchApk(String url, String referer, File tmp, long size, String digest) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Accept", "application/octet-stream");
            c.setRequestProperty("User-Agent", "GitHubWatch/stat (Android Wear)");
            if (referer != null) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            if (code >= 400) throw new Exception("HTTP " + code);
            long total = size > 0 ? size : c.getContentLengthLong();
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            long got = 0;
            int lastPct = -1;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(tmp)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    md.update(buf, 0, n);
                    got += n;
                    if (total > 0) {
                        int pct = (int) Math.min(99, got * 100 / total);
                        if (pct >= lastPct + 5) {
                            lastPct = pct;
                            postProgress(pct);
                        }
                    }
                }
            }
            if (got <= 0) throw new Exception("下载内容为空");
            if (digest != null && digest.startsWith("sha256:")) {
                String calc = hex(md.digest());
                String want = digest.substring(7).trim();
                if (!calc.equalsIgnoreCase(want)) throw new Exception("安装包校验失败，已丢弃");
            }
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void postProgress(final int pct) {
        main.post(() -> {
            if (!"downloading".equals(S.updState)) return;
            S.updProgress = pct;
            if (listener != null) listener.onUpdate(S, null);
        });
    }

    /** 应用内更新成功下载并校验后上报一次更新次数（失败静默，不影响更新流程） */
    public static void reportUpdateInstalled(final String tag) {
        if (!statsEnabled || tag == null || tag.isEmpty()) return;
        Thread t = new Thread(() -> {
            String ver = tag.replaceFirst("^v", "").replace('.', '_');
            String day = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
            hitStat("app_upd");
            hitStat("app_upd_day_" + day);
            hitStat("app_upd_" + ver);
        }, "ghwatch-stat");
        t.setDaemon(true);
        t.start();
    }

    private static void hitStat(String key) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(STATS_BASE + "/hit/" + STATS_NS + "/" + key).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(6000);
            c.setRequestProperty("User-Agent", "GitHubWatch/stat (Android Wear)");
            c.getResponseCode();
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private void finishDownload(String tag, String path) {
        busy = false;
        readyTag = tag;
        readyPath = path;
        S.updTag = tag;
        S.updProgress = 100;
        S.updErr = null;
        S.updState = "ready";
        sp.edit().putString("upd.tag", tag).putString("upd.file", path).apply();
        // 应用内更新成功一次，上报更新数量统计（官网展示）
        reportUpdateInstalled(tag);
        if (listener != null) {
            listener.onUpdate(S, null);
            listener.onUpdateReady(S);
        }
    }

    private void finishError(String err) {
        busy = false;
        S.updState = "error";
        S.updErr = err;
        if (listener != null) listener.onUpdate(S, null);
    }

    private void emit(final String toast) {
        main.post(() -> {
            if (listener != null) listener.onUpdate(S, toast);
        });
    }

    /* ---------------- 工具 ---------------- */

    private static String safe(String s) {
        if (s == null) return "update";
        String t = s.replaceAll("[^A-Za-z0-9._-]", "_");
        return t.isEmpty() ? "update" : t;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(String.format(Locale.US, "%02x", x & 0xff));
        return sb.toString();
    }

    /** 比较版本号（忽略前缀 v 与非数字后缀），返回值意义同 compareTo */
    public static int cmp(String a, String b) {
        int[] x = nums(a), y = nums(b);
        for (int i = 0; i < 3; i++) {
            if (x[i] != y[i]) return x[i] < y[i] ? -1 : 1;
        }
        return 0;
    }

    private static int[] nums(String s) {
        int[] r = new int[]{0, 0, 0};
        if (s == null) return r;
        s = s.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        String[] p = s.split("[^0-9]+");
        int k = 0;
        for (String q : p) {
            if (q.isEmpty() || k >= 3) continue;
            try {
                r[k++] = Integer.parseInt(q);
            } catch (Exception e) {
                k++;
            }
        }
        return r;
    }
}
