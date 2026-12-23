package cn.ghwatch.app;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 蓝奏云分享链接 → 下载直链解析（备用下载源）。
 *
 * 蓝奏云没有官方 API，分享页是网页，需要解析 iframe / ajaxfiles.php / 下载节点跳转，
 * 并在遇到 arccaptcha 时计算 acw_sc__v2 Cookie。此逻辑随蓝奏云页面改版可能失效，
 * 因此只作为 GitHub Release 主下载源失败时的兜底，主流程不依赖它。
 *
 * HTTP 访问通过 Fetcher 注入，便于在 JVM 上用模拟页面做单元测试。
 */
public class Lanzou {

    public interface Fetcher {
        Resp get(String url, Map<String, String> headers, boolean followRedirect) throws Exception;
        Resp post(String url, Map<String, String> headers, Map<String, String> form) throws Exception;
    }

    public static class Resp {
        public final int code;
        public final String body;
        public final Map<String, List<String>> headers;

        public Resp(int code, String body, Map<String, List<String>> headers) {
            this.code = code;
            this.body = body == null ? "" : body;
            this.headers = headers == null ? new HashMap<>() : headers;
        }

        public String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase(name)) {
                    List<String> v = e.getValue();
                    if (v != null && !v.isEmpty()) return v.get(0);
                }
            }
            return null;
        }
    }

    /** 用 HttpURLConnection 实现的真实网络访问 */
    public static class NetFetcher implements Fetcher {
        private final String ua;
        private static final Map<String, String> BASE_HEADERS = new HashMap<>();

        static {
            BASE_HEADERS.put("Accept-Language", "zh-CN,zh;q=0.9");
            BASE_HEADERS.put("Accept", "text/html,application/xhtml+xml,*/*;q=0.8");
        }

        public NetFetcher(String ua) {
            this.ua = ua;
        }

        @Override
        public Resp get(String url, Map<String, String> headers, boolean followRedirect) throws Exception {
            return request(url, "GET", headers, null, followRedirect);
        }

        @Override
        public Resp post(String url, Map<String, String> headers, Map<String, String> form) throws Exception {
            return request(url, "POST", headers, form, true);
        }

        private Resp request(String url, String method, Map<String, String> extra,
                             Map<String, String> form, boolean follow) throws Exception {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setRequestMethod(method);
                c.setInstanceFollowRedirects(follow);
                c.setConnectTimeout(12000);
                c.setReadTimeout(25000);
                c.setRequestProperty("User-Agent", ua);
                for (Map.Entry<String, String> h : BASE_HEADERS.entrySet()) {
                    c.setRequestProperty(h.getKey(), h.getValue());
                }
                if (extra != null) {
                    for (Map.Entry<String, String> h : extra.entrySet()) {
                        if (h.getValue() != null) c.setRequestProperty(h.getKey(), h.getValue());
                    }
                }
                if (form != null) {
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    StringBuilder sb = new StringBuilder();
                    for (Map.Entry<String, String> e : form.entrySet()) {
                        if (sb.length() > 0) sb.append('&');
                        sb.append(java.net.URLEncoder.encode(e.getKey(), "UTF-8"))
                          .append('=')
                          .append(java.net.URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), "UTF-8"));
                    }
                    byte[] bytes = sb.toString().getBytes(StandardCharsets.UTF_8);
                    c.setFixedLengthStreamingMode(bytes.length);
                    try (java.io.OutputStream out = c.getOutputStream()) {
                        out.write(bytes);
                    }
                }
                int code = c.getResponseCode();
                InputStream is = code >= 400 ? c.getErrorStream() : c.getInputStream();
                return new Resp(code, readAll(is), c.getHeaderFields());
            } finally {
                if (c != null) c.disconnect();
            }
        }
    }

    private static String readAll(InputStream is) throws IOException {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
        }
        return sb.toString();
    }

    // ---- 与 lanzou-api 2.6.11 一致的解析规则 ----
    private static final Pattern ARG1 = Pattern.compile("arg1='([0-9A-Fa-f]+)'");
    private static final Pattern IFRAME = Pattern.compile("<iframe[^>]*?src=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern SIGN = Pattern.compile("var\\s+wp_sign\\s*=\\s*'([^']*)'");
    private static final Pattern AJAXDATA = Pattern.compile("var\\s+ajaxdata\\s*=\\s*'([^']*)'");
    private static final Pattern KDNS = Pattern.compile("var\\s+kdns\\s*=\\s*(\\d+)");
    private static final Pattern FILE_ID = Pattern.compile("/ajaxfiles\\.php\\?file=(\\d+)");
    private static final Pattern DOWN3 = Pattern.compile("var\\s+down_3\\s*=\\s*'([^']*)'");
    private static final Pattern LANOSSO = Pattern.compile("var\\s+lanosso\\s*=\\s*'([^']*)'");
    private static final Pattern PWD_FILE_ID = Pattern.compile("ajaxfiles?\\.php\\?file=(\\d+)");
    private static final Pattern PWD_SIGN = Pattern.compile("var\\s+(?:isngis|sign)\\s*=\\s*'([^']+)'");
    private static final Pattern PWD_LEGACY_SIGN = Pattern.compile("sign=(\\w+?)&");
    // 新版分享页在 $.ajax 的 data 里以 'sign':'...' 形式给出
    private static final Pattern PWD_JSON_SIGN = Pattern.compile("'sign'\\s*:\\s*'([^']+)'");
    private static final Pattern SHADE = Pattern.compile("<!--[\\s\\S]*?-->");
    // 2024+ 新版短分享页：页面里直接给出 /tp/<id>?webtp=... 中转页，中转页再请求 ajaxfile.php
    private static final Pattern TP_LINK = Pattern.compile("link\\.href\\s*=\\s*['\"]([^'\"]+)['\"]");
    private static final Pattern TP_LINK_ATTR = Pattern.compile("href\\s*=\\s*[\"'](/tp/[^\"'#]+)[\"']");
    private static final Pattern TP_SIGN = Pattern.compile("var\\s+(?:vidksek|sign)\\s*=\\s*'([^']+)'");
    private static final Pattern TP_FILE_ID = Pattern.compile("ajaxfile\\.php\\?file=(\\d+)");
    // 新版下载节点验证页：POST ajax.php {file, el, sign} 换取真实下载地址
    private static final Pattern AJAX_FILE = Pattern.compile("'file'\\s*:\\s*'([^']+)'");
    private static final Pattern AJAX_SIGN = Pattern.compile("'sign'\\s*:\\s*'([^']+)'");

    private final Fetcher fetcher;

    public Lanzou(Fetcher fetcher) {
        this.fetcher = fetcher;
    }

    /** 解析蓝奏云分享链接，返回下载直链；失败抛异常 */
    public String resolveDirectUrl(String shareUrl, String pwd) throws Exception {
        String acwCookie = null;
        Resp page = getWithChallenge(shareUrl, null, acwCookie);
        if (page == null) throw new Exception("蓝奏云分享页无法访问");
        String html = stripNotes(page.body);
        if (html.contains("文件取消") || html.contains("文件不存在")) {
            throw new Exception("蓝奏云文件已失效");
        }
        acwCookie = acwFromHtml(html, acwCookie);
        if (acwCookie != null) {
            Resp retry = getWithChallenge(shareUrl, null, acwCookie);
            if (retry != null) html = stripNotes(retry.body);
        }

        // 新版短分享页：先跳到 /tp/ 中转页，再用其中 sign 请求 ajaxfile.php
        Matcher tpm = TP_LINK.matcher(html);
        boolean hasTp = tpm.find();
        if (!hasTp) {
            tpm = TP_LINK_ATTR.matcher(html);
            hasTp = tpm.find();
        }
        if (hasTp) {
            String tpPath = tpm.group(1);
            String tpUrl = tpPath.startsWith("http") ? tpPath
                    : hostUrl(shareUrl) + (tpPath.startsWith("/") ? tpPath : "/" + tpPath);
            Resp tp = getWithChallenge(tpUrl, shareUrl, acwCookie);
            if (tp == null) throw new Exception("蓝奏云中转页无法访问");
            String tpHtml = stripNotes(tp.body);
            acwCookie = acwFromHtml(tpHtml, acwCookie);
            Matcher ts = TP_SIGN.matcher(tpHtml);
            Matcher tf = TP_FILE_ID.matcher(tpHtml);
            if (!ts.find() || !tf.find()) throw new Exception("蓝奏云中转页格式已变化");
            String kd = "1";
            Matcher km = KDNS.matcher(tpHtml);
            if (km.find()) kd = km.group(1);
            Map<String, String> form = new HashMap<>();
            form.put("action", "downprocess");
            form.put("sign", ts.group(1));
            form.put("kd", kd);
            form.put("p", pwd == null ? "" : pwd);
            Resp resp = fetcher.post("https://apifile2.woozooo.com/ajaxfile.php?file=" + tf.group(1),
                    headers(tpUrl, acwCookie), form);
            if (resp == null) throw new Exception("蓝奏云提取码校验请求失败");
            JSONObject j = parseJson(resp.body);
            if (j == null || !"1".equals(String.valueOf(j.opt("zt")))) {
                throw new Exception("蓝奏云提取码错误或已失效");
            }
            String dom = j.optString("dom", "");
            String url = j.optString("url", "");
            if (dom.isEmpty() || url.isEmpty()) throw new Exception("蓝奏云未返回下载地址");
            String direct = resolveNode(dom.replaceAll("/+$", "") + "/file/" + url, tpUrl, acwCookie);
            if (direct == null || !direct.startsWith("http")) {
                throw new Exception("蓝奏云下载节点触发验证，请稍后重试");
            }
            return direct;
        }

        String dom, url, downParam, referer;
        boolean pwdPage = html.contains("id=\"passwddiv\"") || html.contains("id=\"pwdload\"")
                || html.contains("class=\"passwddiv-btn");

        if (pwdPage) {
            Matcher fm = PWD_FILE_ID.matcher(html);
            Matcher sm = PWD_SIGN.matcher(html);
            String sign = "";
            while (sm.find()) sign = sm.group(1); // 取最后一个非空赋值
            if (sign.isEmpty()) {
                Matcher jm = PWD_JSON_SIGN.matcher(html);
                while (jm.find()) sign = jm.group(1); // 取最后一个非空赋值
            }
            if (sign.isEmpty()) {
                Matcher lm = PWD_LEGACY_SIGN.matcher(html);
                if (lm.find()) sign = lm.group(1);
            }
            if (!fm.find() || sign.isEmpty()) throw new Exception("蓝奏云分享页格式已变化");
            String kd = "1";
            Matcher km = KDNS.matcher(html);
            if (km.find()) kd = km.group(1);
            Map<String, String> form = new HashMap<>();
            form.put("action", "downprocess");
            form.put("sign", sign);
            form.put("kd", kd);
            form.put("p", pwd == null ? "" : pwd);
            String api = "https://apifile2.woozooo.com/ajaxfile.php?file=" + fm.group(1);
            Resp resp = fetcher.post(api, headers(shareUrl, acwCookie), form);
            if (resp == null) throw new Exception("蓝奏云提取码校验请求失败");
            JSONObject j = parseJson(resp.body);
            if (j == null || !"1".equals(String.valueOf(j.opt("zt")))) {
                throw new Exception("蓝奏云提取码错误或已失效");
            }
            dom = j.optString("dom", "");
            url = j.optString("url", "");
            Matcher lo = LANOSSO.matcher(html);
            downParam = (lo.find() ? lo.group(1) : "") + "&toolsdown";
            referer = shareUrl;
        } else {
            Matcher im = IFRAME.matcher(html);
            if (!im.find()) throw new Exception("蓝奏云分享页格式已变化");
            String fnUrl = hostUrl(shareUrl) + im.group(1);
            if (im.group(1).startsWith("http")) fnUrl = im.group(1);
            Resp fnPage = getWithChallenge(fnUrl, shareUrl, acwCookie);
            if (fnPage == null) throw new Exception("蓝奏云下载页无法访问");
            String fnHtml = stripNotes(fnPage.body);
            acwCookie = acwFromHtml(fnHtml, acwCookie);

            Matcher sm = SIGN.matcher(fnHtml), am = AJAXDATA.matcher(fnHtml),
                    km = KDNS.matcher(fnHtml), fm = FILE_ID.matcher(fnHtml), dm = DOWN3.matcher(fnHtml);
            if (!(sm.find() && fm.find())) throw new Exception("蓝奏云下载页格式已变化");
            String ajaxdata = am.find() ? am.group(1) : "";
            String kd = km.find() ? km.group(1) : "1";
            String d3 = dm.find() ? dm.group(1) : "";
            downParam = d3.isEmpty() ? "&toolsdown" : d3;
            Map<String, String> form = new HashMap<>();
            form.put("action", "downprocess");
            form.put("websignkey", ajaxdata);
            form.put("signs", ajaxdata);
            form.put("sign", sm.group(1));
            form.put("websign", "");
            form.put("kd", kd);
            form.put("ves", "1");
            String api = hostUrl(fnUrl) + "/ajaxfiles.php?file=" + fm.group(1);
            Resp resp = fetcher.post(api, headers(fnUrl, acwCookie), form);
            if (resp == null) throw new Exception("蓝奏云直链请求失败");
            JSONObject j = parseJson(resp.body);
            if (j == null || !"1".equals(String.valueOf(j.opt("zt")))) {
                throw new Exception("蓝奏云直链解析失败");
            }
            dom = j.optString("dom", "");
            url = j.optString("url", "");
            referer = fnUrl;
        }

        if (dom.isEmpty() || url.isEmpty()) throw new Exception("蓝奏云未返回下载地址");
        String fakeUrl = dom.replaceAll("/+$", "") + "/file/" + url + downParam;
        String direct = resolveNode(fakeUrl, referer, acwCookie);
        if (direct == null || !direct.startsWith("http")) {
            throw new Exception("蓝奏云下载节点触发验证，请稍后重试");
        }
        return direct;
    }

    private String resolveNode(String fakeUrl, String referer, String acwCookie) throws Exception {
        String cookie = acwCookie;
        for (int attempt = 0; attempt < 4; attempt++) {
            Resp r = fetcher.get(fakeUrl, headers(referer, cookie), false);
            if (r == null) continue;
            String loc = r.header("Location");
            if (r.code >= 300 && r.code < 400 && loc != null) {
                return loc.startsWith("http") ? loc : new URL(new URL(fakeUrl), loc).toString();
            }
            String acw = acwFromHtml(r.body, null);
            if (acw != null) {
                cookie = acw;
                continue;
            }
            // 新版下载节点：返回验证页，POST /file/ajax.php {file, el, sign} 拿真实下载地址
            if (r.code == 200 && r.body != null && r.body.contains("ajax.php")) {
                Matcher af = AJAX_FILE.matcher(r.body);
                Matcher as = AJAX_SIGN.matcher(r.body);
                if (af.find() && as.find()) {
                    URL u = new URL(fakeUrl);
                    String base = u.getProtocol() + "://" + u.getHost()
                            + (u.getPort() > 0 ? ":" + u.getPort() : "") + u.getPath();
                    Map<String, String> form = new HashMap<>();
                    form.put("file", af.group(1));
                    form.put("el", "2");
                    form.put("sign", as.group(1));
                    Resp ar = fetcher.post(base + "ajax.php", headers(fakeUrl, cookie), form);
                    JSONObject aj = ar == null ? null : parseJson(ar.body);
                    if (aj != null && "1".equals(String.valueOf(aj.opt("zt")))) {
                        String real = aj.optString("url", "");
                        if (real.startsWith("http")) return real;
                    }
                    continue;
                }
            }
            if (r.code >= 500) continue;
        }
        return null;
    }

    private Resp getWithChallenge(String url, String referer, String acwCookie) throws Exception {
        return fetcher.get(url, headers(referer, acwCookie), true);
    }

    private static Map<String, String> headers(String referer, String acwCookie) {
        Map<String, String> h = new HashMap<>();
        if (referer != null) h.put("Referer", referer);
        if (acwCookie != null) h.put("Cookie", "acw_sc__v2=" + acwCookie);
        return h;
    }

    private static String acwFromHtml(String html, String fallback) {
        Matcher m = ARG1.matcher(html == null ? "" : html);
        if (!m.find()) return fallback;
        return calcAcwScV2(m.group(1));
    }

    /** 计算蓝奏云反爬 Cookie acw_sc__v2（与 lanzou-api 的 unsbox + hex_xor 一致） */
    public static String calcAcwScV2(String arg1) {
        int[] box = {15, 35, 29, 24, 33, 16, 1, 38, 10, 9, 19, 31, 40, 27, 22, 23, 25, 13, 6,
                11, 39, 18, 20, 8, 14, 21, 32, 26, 2, 30, 7, 4, 17, 5, 3, 28, 34, 37, 12, 36};
        char[] v2 = new char[box.length];
        for (int i = 0; i < arg1.length(); i++) {
            char ch = arg1.charAt(i);
            for (int j = 0; j < box.length; j++) {
                if (box[j] == i + 1) v2[j] = ch;
            }
        }
        StringBuilder sb = new StringBuilder();
        for (char ch : v2) sb.append(ch == 0 ? '0' : ch);
        String unsboxed = sb.toString();
        String key = "3000176000856006061501533003690027800375";
        int n = Math.min(unsboxed.length(), key.length());
        StringBuilder out = new StringBuilder();
        for (int i = 0; i + 1 < n; i += 2) {
            int a = Integer.parseInt(unsboxed.substring(i, i + 2), 16);
            int b = Integer.parseInt(key.substring(i, i + 2), 16);
            out.append(String.format(Locale.US, "%02x", a ^ b));
        }
        return out.toString();
    }

    private static String stripNotes(String html) {
        return SHADE.matcher(html == null ? "" : html).replaceAll("");
    }

    private static JSONObject parseJson(String body) {
        try {
            return new JSONObject(body);
        } catch (Exception e) {
            return null;
        }
    }

    private static String hostUrl(String url) throws Exception {
        URL u = new URL(url);
        int port = u.getPort();
        return u.getProtocol() + "://" + u.getHost() + (port > 0 ? ":" + port : "");
    }
}
