package cn.ghwatch.app;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;
import java.util.Random;
import java.util.TimeZone;

/** 内置演示数据：不登录也能看完整界面。 */
public class Demo {

    private static String iso(long timeMs) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(timeMs));
    }

    private static String ymd(Calendar c) {
        return String.format(Locale.US, "%04d-%02d-%02d",
                c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    private static Models.Notif notif(String id, boolean unread, String reason, String type,
                                      String repo, String title, long agoMin, String url) {
        Models.Notif n = new Models.Notif();
        n.id = id; n.unread = unread; n.reason = reason; n.type = type; n.repo = repo;
        n.title = title; n.time = iso(System.currentTimeMillis() - agoMin * 60000L); n.url = url;
        return n;
    }

    private static Models.Task task(int number, String title, String repo, boolean isPR,
                                    String[] labels, int comments, long agoMin, String url, String body) {
        Models.Task t = new Models.Task();
        t.number = number; t.title = title; t.repo = repo; t.isPR = isPR;
        for (String l : labels) t.labels.add(l);
        t.comments = comments;
        t.time = iso(System.currentTimeMillis() - agoMin * 60000L);
        t.url = url; t.body = body; t.bodyLoaded = true;
        return t;
    }

    private static Models.Event event(String verb, String target, String repo, long agoMin, String color, String url) {
        Models.Event e = new Models.Event();
        e.verb = verb; e.target = target; e.repo = repo;
        e.time = iso(System.currentTimeMillis() - agoMin * 60000L);
        e.color = color; e.url = url;
        return e;
    }

    private static Models.Repo repo(String full, String desc, String lang, int stars,
                                    long pushedMin, boolean priv, int issues) {
        Models.Repo r = new Models.Repo();
        r.full = full;
        int slash = full.indexOf('/');
        r.name = slash >= 0 ? full.substring(slash + 1) : full;
        r.desc = desc; r.lang = lang; r.stars = stars;
        r.pushed = iso(System.currentTimeMillis() - pushedMin * 60000L);
        r.url = "https://github.com/" + full; r.priv = priv; r.issues = issues;
        return r;
    }

    /** 生成近半年贡献日历（到今天的连续日期序列，周日对齐起始） */
    public static Models.Contrib demoContrib() {
        Calendar today = Calendar.getInstance();
        today.set(Calendar.HOUR_OF_DAY, 12);
        today.set(Calendar.MINUTE, 0);
        today.set(Calendar.SECOND, 0);
        today.set(Calendar.MILLISECOND, 0);

        Calendar start = (Calendar) today.clone();
        start.add(Calendar.DATE, -(today.get(Calendar.DAY_OF_WEEK) - 1) - 26 * 7);

        long seed = 7;
        for (char ch : ymd(today).toCharArray()) seed = seed * 131 + ch;
        Random rnd = new Random(seed);

        double[] wf = {0.38, 0.32, 0.78, 0.92, 1.0, 0.88, 0.72}; // 下标 = Calendar.DAY_OF_WEEK - 1
        Models.Contrib c = new Models.Contrib();
        Calendar d = (Calendar) start.clone();
        while (!d.after(today)) {
            double r = rnd.nextDouble();
            double f = wf[d.get(Calendar.DAY_OF_WEEK) - 1];
            int n = (int) Math.round(4.2 * f * (0.35 + r * 1.7));
            if (r > 0.955) n += 6 + rnd.nextInt(7);
            if (r < 0.06) n = 0;
            Models.Day day = new Models.Day();
            day.date = ymd(d);
            day.count = n;
            c.days.add(day);
            d.add(Calendar.DATE, 1);
        }
        // 保证最近几天有贡献，界面上的 streak 才不会总是 0
        for (int k = 1; k <= Math.min(6, c.days.size()); k++) {
            Models.Day day = c.days.get(c.days.size() - k);
            if (day.count == 0) day.count = 1 + (k % 3);
        }
        fillStats(c);
        return c;
    }

    public static void fillStats(Models.Contrib c) {
        int total = 0, longest = 0, run = 0;
        for (Models.Day d : c.days) {
            total += d.count;
            if (d.count > 0) {
                run++;
                if (run > longest) longest = run;
            } else run = 0;
        }
        int cur = 0, i = c.days.size() - 1;
        if (i >= 0 && c.days.get(i).count == 0) i--;
        while (i >= 0 && c.days.get(i).count > 0) { cur++; i--; }
        c.total = total; c.streak = cur; c.longest = longest;
    }

    public static Models.Data data() {
        Models.Data d = new Models.Data();

        d.notifs.add(notif("d1", true, "mention", "PullRequest", "vercel/next.js",
                "fix: prevent hydration mismatch when streaming RSC payload", 9,
                "https://github.com/vercel/next.js/pull/59301"));
        d.notifs.add(notif("d2", true, "review_requested", "PullRequest", "rust-lang/rust",
                "Lint against unused Result in async blocks", 46,
                "https://github.com/rust-lang/rust/pull/121004"));
        d.notifs.add(notif("d3", true, "assign", "Issue", "facebook/react",
                "useSyncExternalStore tears on concurrent transitions", 184,
                "https://github.com/facebook/react/issues/30122"));
        d.notifs.add(notif("d4", true, "comment", "Issue", "kubernetes/kubernetes",
                "kubelet reports wrong pod status after node reboot", 430,
                "https://github.com/kubernetes/kubernetes/issues/124512"));
        d.notifs.add(notif("d5", true, "ci_activity", "CheckSuite", "torvalds/linux",
                "CI build failed on arm64 defconfig", 900, "https://github.com/torvalds/linux"));
        d.notifs.add(notif("d6", false, "subscribed", "Release", "denoland/deno",
                "v1.44.0 已发布", 2100, "https://github.com/denoland/deno/releases"));

        d.assigned.add(task(59214, "fix(router): keep search params on redirect", "vercel/next.js", true,
                new String[]{"bug", "router"}, 7, 70,
                "https://github.com/vercel/next.js/pull/59214",
                "When a route handler redirects, the query string is dropped because the redirect target is normalised before the search params are merged. This patch keeps the original search string unless the target already declares its own."));
        d.assigned.add(task(121004, "Lint against unused Result in async blocks", "rust-lang/rust", true,
                new String[]{"A-lint", "T-compiler"}, 12, 240,
                "https://github.com/rust-lang/rust/pull/121004",
                "Adds a `unused_async_result` lint that fires when an async block produces a must_use value that is never observed."));
        d.assigned.add(task(30122, "useSyncExternalStore tears on concurrent transitions", "facebook/react", false,
                new String[]{"Type:Bug", "Component: Concurrent"}, 23, 560,
                "https://github.com/facebook/react/issues/30122",
                "Under startTransition, two components reading the same external store can render with different snapshots. Repro attached with a 40 line sandbox."));
        d.assigned.add(task(23018, "fetch() ignores AbortSignal.reason", "denoland/deno", false,
                new String[]{"bug", "runtime/fetch"}, 4, 1500,
                "https://github.com/denoland/deno/issues/23018",
                "Aborting a fetch with a custom reason rejects with an AbortError instead of the provided reason."));

        d.review.add(task(121880, "Improve diagnostic for mismatched closure lifetimes", "rust-lang/rust", true,
                new String[]{"A-diagnostics"}, 9, 120,
                "https://github.com/rust-lang/rust/pull/121880",
                "Rewrites the lifetime mismatch note to point at the capture site and suggests an explicit `move`."));
        d.review.add(task(124630, "Fix kube-proxy IPVS sync race on endpoint removal", "kubernetes/kubernetes", true,
                new String[]{"sig/network", "kind/bug"}, 15, 340,
                "https://github.com/kubernetes/kubernetes/pull/124630",
                "Serialises real server updates per virtual server to avoid a stale destination surviving a graceful delete."));
        d.review.add(task(7891, "Group output tasks by package for the terminal UI", "vercel/turbo", true,
                new String[]{"enhancement"}, 3, 700,
                "https://github.com/vercel/turbo/pull/7891",
                "Sorts task output by workspace so logs from one package stay contiguous."));

        d.created.add(task(412, "Add compact density token set", "octo-org/design-system", true,
                new String[]{"tokens"}, 5, 310,
                "https://github.com/octo-org/design-system/pull/412",
                "Introduces `--density-compact-*` tokens and wires them into Button, Input and Table."));
        d.created.add(task(408, "Icon button: focus ring contrast below AA", "octo-org/design-system", false,
                new String[]{"a11y"}, 2, 880,
                "https://github.com/octo-org/design-system/issues/408",
                "The 2px focus ring on the subtle icon button measures 2.6:1 against the surface. Needs a darker outline token."));
        d.created.add(task(77, "nvim: migrate to blink.cmp", "octo-dev/dotfiles", true,
                new String[]{}, 1, 1400, "https://github.com/octo-dev/dotfiles/pull/77",
                "Replaces nvim-cmp with blink.cmp and drops the Lua source shim."));

        d.events.add(event("合并了 PR", "#59214 fix(router): keep search params on redirect", "vercel/next.js", 22,
                "purple", "https://github.com/vercel/next.js/pull/59214"));
        d.events.add(event("推送了 4 个提交", "main", "octo-org/design-system", 96, "green",
                "https://github.com/octo-org/design-system"));
        d.events.add(event("Star 了", "", "tldraw/tldraw", 210, "yellow", "https://github.com/tldraw/tldraw"));
        d.events.add(event("评论了", "#30122 useSyncExternalStore tears on concurrent transitions", "facebook/react", 400,
                "blue", "https://github.com/facebook/react/issues/30122"));
        d.events.add(event("发布了版本", "v0.9.4", "astral-sh/uv", 760, "yellow", "https://github.com/astral-sh/uv/releases"));
        d.events.add(event("新建了 Issue", "#408 Icon button: focus ring contrast below AA", "octo-org/design-system", 880,
                "orange", "https://github.com/octo-org/design-system/issues/408"));
        d.events.add(event("Fork 了", "", "zed-industries/zed", 1600, "blue", "https://github.com/zed-industries/zed"));
        d.events.add(event("推送了 2 个提交", "feat/watch-face", "octo-dev/dotfiles", 2300, "green",
                "https://github.com/octo-dev/dotfiles"));

        d.starred.add(repo("tldraw/tldraw", "极简的无限画布白板，用 React 手写的绘图引擎", "TypeScript", 38400, 210, false, 320));
        d.starred.add(repo("astral-sh/uv", "极快的 Python 包与项目管理器，Rust 实现", "Rust", 43200, 760, false, 910));
        d.starred.add(repo("zed-industries/zed", "以 GPU 渲染的高性能协作编辑器", "Rust", 48900, 1600, false, 1400));
        d.starred.add(repo("shadcn-ui/ui", "可复制粘贴的组件集合，不是依赖包", "TypeScript", 72300, 300, false, 620));
        d.starred.add(repo("jesseduffield/lazygit", "终端里的 Git 交互界面", "Go", 53200, 1200, false, 280));
        d.starred.add(repo("mkj/dropbear", "轻量 SSH/SFTP 服务端，嵌入式首选", "C", 2100, 5400, false, 34));

        d.repos.add(repo("octo-org/design-system", "跨端组件库与设计令牌，配套文档站点", "TypeScript", 1284, 60, false, 42));
        d.repos.add(repo("octo-dev/dotfiles", "个人配置：neovim / zsh / tmux / watch face", "Lua", 96, 2300, false, 3));
        d.repos.add(repo("octo-org/gh-watch", "GitHub 手表端：小屏客户端与独立原生应用", "Java", 342, 180, false, 7));
        d.repos.add(repo("octo-org/internal-ops", "内部运维脚本与部署清单", "Shell", 12, 4200, true, 18));
        d.repos.add(repo("octo-dev/blog", "静态博客，基于 Astro", "Astro", 58, 8600, false, 1));
        d.repos.add(repo("octo-org/perf-lab", "前端性能基准与回归检测", "JavaScript", 210, 12000, false, 9));

        d.contrib = demoContrib();
        return d;
    }
}
