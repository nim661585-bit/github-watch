package cn.ghwatch.app;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInstaller;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 原生 Wear OS 入口：单 Activity + 自绘 WatchView。
 * 不加载任何网页资源（无 WebView、无 assets/www），数据由 Api 直连 api.github.com。
 */
public class MainActivity extends Activity implements WatchView.Host {

    private static final int BG = 0xFF070A0E;
    private static final String ACTION_INSTALL_RESULT = "cn.ghwatch.app.INSTALL_RESULT";

    private State S;
    private WatchView view;
    private EditText input;
    private Store store;
    private Updater updater;
    private boolean pendingInstall;
    private boolean receiverOn;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService pool = Executors.newFixedThreadPool(3);

    private final BroadcastReceiver installReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        startActivity(confirm);
                    } catch (Exception e) {
                        view.showToast("无法启动安装确认");
                    }
                }
            } else if (status == PackageInstaller.STATUS_SUCCESS) {
                view.showToast("安装完成");
            } else {
                String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
                view.showToast("安装未完成" + (msg == null || msg.isEmpty() ? "" : "：" + msg));
            }
        }
    };

    private int lastL = -1, lastT = -1, lastR = -1, lastB = -1;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (view != null) view.invalidate();
            main.postDelayed(this, 15000);
            if (S != null && !S.loading && S.fetchedAt > 0 && ("token".equals(S.mode) || "public".equals(S.mode))
                    && System.currentTimeMillis() - S.fetchedAt > 120000) {
                refresh(true);
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window win = getWindow();
        win.setStatusBarColor(BG);
        win.setNavigationBarColor(BG);
        win.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        S = new State();
        store = new Store(this);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        view = new WatchView(this, S);
        view.setHost(this);
        root.addView(view, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        input = buildInput();
        input.setVisibility(View.GONE);
        root.addView(input, new FrameLayout.LayoutParams(0, 0));
        setContentView(root);

        // 应用内自动更新：监听安装结果 + 恢复已下载的更新
        IntentFilter rf = new IntentFilter(ACTION_INSTALL_RESULT);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(installReceiver, rf, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(installReceiver, rf);
        receiverOn = true;
        updater = new Updater(this, S, pool, main, new Updater.Listener() {
            @Override
            public void onUpdate(State s, String toast) {
                if (view != null) view.rebuild();
                if (toast != null && !toast.isEmpty() && view != null) view.showToast(toast);
            }
            @Override
            public void onUpdateAvailable(State s) {
                // 后台检测到新版本：弹出「立即更新 / 取消」
                if (view != null) view.showUpdateAvailable();
            }
            @Override
            public void onUpdateReady(State s) {
                // 下载完成：弹出「直接安装 / 保存安装包」
                if (view != null) view.showUpdateReady();
            }
        });
        updater.restore();

        // 恢复上次的会话
        String mode = store.getMode();
        String token = store.getToken();
        String login = store.getLogin();
        if ("demo".equals(mode)) {
            S.mode = "demo";
            S.data = Demo.data();
            S.fetchedAt = System.currentTimeMillis();
        } else if ("token".equals(mode) && token != null && !token.isEmpty()) {
            S.mode = "token";
            S.token = token;
            S.login = login;
            Store.Cached c = store.loadCache("token");
            if (c != null && c.data != null) {
                S.data = c.data;
                S.fetchedAt = c.at;
                if (c.login != null && !c.login.isEmpty()) S.login = c.login;
            }
        } else if ("public".equals(mode) && login != null && !login.isEmpty()) {
            S.mode = "public";
            S.login = login;
            Store.Cached c = store.loadCache("public");
            if (c != null && c.data != null) {
                S.data = c.data;
                S.fetchedAt = c.at;
            }
        }

        // 支持通过 adb 注入 Token：am start ... --es token ghp_xxx
        String extra = getIntent() == null ? null : getIntent().getStringExtra("token");
        if (extra != null && extra.trim().matches("^(gh[pousr]_|github_pat_).+")) {
            S.token = extra.trim();
            S.mode = "token";
            S.login = null;
            S.data = new Models.Data();
            store.putString("token", S.token);
            store.putString("mode", "token");
            store.remove("login");
            store.remove("cache.token");
        }

        view.rebuild();

        if ("token".equals(S.mode) || "public".equals(S.mode)) refresh(true);
        updater.autoCheck();
        main.post(ticker);
    }

    private EditText buildInput() {
        EditText e = new EditText(this);
        float d = getResources().getDisplayMetrics().density;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(0xFF0F151D);
        gd.setCornerRadius(12 * d);
        gd.setStroke(Math.round(1 * d), 0xFF2B3644);
        e.setBackground(gd);
        e.setTextColor(0xFFE6EDF3);
        e.setHintTextColor(0xFF5A6470);
        e.setSingleLine(true);
        e.setGravity(Gravity.CENTER_VERTICAL);
        e.setPadding(0, 0, 0, 0);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                if (view != null) view.invalidate();
            }
        });
        e.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE || actionId == EditorInfo.IME_ACTION_GO
                    || actionId == EditorInfo.IME_ACTION_SEND) {
                connect();
                return true;
            }
            return false;
        });
        return e;
    }

    /** 旋转表冠统一入口：无论焦点在视图还是输入框，都优先交给 WatchView 滚动当前内容 */
    @Override
    public boolean dispatchGenericMotionEvent(MotionEvent ev) {
        if (view != null && ev != null && ev.getAction() == MotionEvent.ACTION_SCROLL) {
            float d = ev.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (d == 0) d = ev.getAxisValue(MotionEvent.AXIS_RELATIVE_X);
            if (d != 0 && view.onRotary(d)) return true;
        }
        return super.dispatchGenericMotionEvent(ev);
    }

    /* ================= WatchView.Host ================= */

    @Override
    public void onInputRect(float l, float t, float r, float b, boolean visible) {
        if (!visible) {
            if (input.getVisibility() != View.GONE) {
                input.setVisibility(View.GONE);
                lastL = -1;
                if (input.hasFocus()) {
                    input.clearFocus();
                    hideIme();
                }
            }
            return;
        }
        int L = Math.round(l), T = Math.round(t), R = Math.round(r), B = Math.round(b);
        if (L == lastL && T == lastT && R == lastR && B == lastB && input.getVisibility() == View.VISIBLE) return;
        lastL = L; lastT = T; lastR = R; lastB = B;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Math.max(0, R - L), Math.max(0, B - T));
        lp.leftMargin = L;
        lp.topMargin = T;
        input.setLayoutParams(lp);
        float h = Math.max(1, B - T);
        input.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, h * 0.40f);
        int padH = Math.round(h * 0.30f);
        input.setPadding(padH, 0, padH, 0);
        if (input.getVisibility() != View.VISIBLE) input.setVisibility(View.VISIBLE);
    }

    @Override
    public boolean hasInputText() {
        return input != null && input.getText() != null && input.getText().length() > 0;
    }

    @Override
    public void refresh() {
        refresh(false);
    }

    private void refresh(final boolean quiet) {
        if (S.mode == null || "demo".equals(S.mode)) {
            if ("demo".equals(S.mode)) view.showToast("演示数据");
            return;
        }
        if (S.loading) return;
        S.loading = true;
        S.loadErr = null;
        view.rebuild();

        final String mode = S.mode;
        final String token = S.token;
        final String login = S.login;
        pool.execute(() -> {
            Api.LoadResult res = null;
            Api.HttpErr err = null;
            try {
                res = Api.load(mode, token, login);
            } catch (Api.HttpErr e) {
                err = e;
            } catch (Exception e) {
                err = new Api.HttpErr(0, "加载失败：" + e.getMessage());
            }
            final Api.LoadResult fr = res;
            final Api.HttpErr fe = err;
            main.post(() -> onLoaded(quiet, mode, fr, fe));
        });
    }

    private void onLoaded(boolean quiet, String mode, Api.LoadResult res, Api.HttpErr err) {
        S.loading = false;
        if (err != null) {
            if (err.status == 401 || ("public".equals(mode) && err.status == 404)) {
                failAuth(err.status == 404 ? "找不到该用户，请检查用户名。" : "Token 无效或已过期，请重新生成后填入。");
                return;
            }
            S.loadErr = err.getMessage();
            S.loading = false;
            view.rebuild();
            if (!quiet) view.showToast(err.getMessage());
            return;
        }
        if (res != null && res.anyAuthError) {
            failAuth("Token 权限不足或已失效，请确认勾选了 repo 与 notifications。");
            return;
        }
        if (res != null) {
            S.data = res.data;
            S.errors = res.errors;
            if (S.data.user != null && S.data.user.login != null && !S.data.user.login.isEmpty()) {
                S.login = S.data.user.login;
            }
            S.fetchedAt = System.currentTimeMillis();
            S.loadErr = null;
            store.saveCache(mode, S.login, S.data, S.fetchedAt);
            view.closeSheet();
            view.rebuild();
            if (!quiet) view.showToast("已同步");
        }
    }

    private void failAuth(String msg) {
        S.mode = null;
        S.token = null;
        S.login = null;
        S.data = new Models.Data();
        S.errors.clear();
        S.gate = "token";
        S.gateMsg = msg;
        S.loading = false;
        store.remove("token");
        store.remove("mode");
        store.remove("login");
        clearInput();
        applyInputKind("token");
        view.rebuild();
    }

    @Override
    public void connect() {
        String v = input.getText() == null ? "" : input.getText().toString().trim();
        if (v.isEmpty()) {
            S.gateMsg = "token".equals(S.gate) ? "请先粘贴 Token" : "请先输入用户名";
            view.rebuild();
            return;
        }
        if ("token".equals(S.gate)) {
            if (!v.matches("^(gh[pousr]_|github_pat_).+")) {
                S.gateMsg = "看起来不像 GitHub Token，应以 ghp_ / gho_ / github_pat_ 开头";
                view.rebuild();
                return;
            }
            S.token = v;
            S.mode = "token";
            S.login = null;
            S.gateMsg = "";
            store.putString("token", v);
            store.putString("mode", "token");
            store.remove("login");
            store.remove("cache.token");
        } else {
            if (!v.matches("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,38})$")) {
                S.gateMsg = "用户名格式不正确";
                view.rebuild();
                return;
            }
            S.token = null;
            S.login = v;
            S.mode = "public";
            S.gateMsg = "";
            store.putString("mode", "public");
            store.putString("login", v);
            store.remove("token");
            store.remove("cache.public");
        }
        S.data = new Models.Data();
        S.errors.clear();
        S.loadErr = null;
        S.page = 0;
        S.tabTask = 0;
        S.tabExplore = 0;
        S.fetchedAt = 0;
        clearFocusAndIme();
        view.rebuild();
        refresh(true);
    }

    @Override
    public void setDemo() {
        S.mode = "demo";
        S.token = null;
        S.login = null;
        S.gateMsg = "";
        S.loadErr = null;
        S.loading = false;
        S.data = Demo.data();
        S.errors.clear();
        S.fetchedAt = System.currentTimeMillis();
        S.page = 0;
        store.putString("mode", "demo");
        store.remove("token");
        store.remove("login");
        clearFocusAndIme();
        view.rebuild();
        view.showToast("演示数据已载入");
    }

    @Override
    public void markRead(final int i) {
        if (i < 0 || i >= S.data.notifs.size()) return;
        final Models.Notif n = S.data.notifs.get(i);
        if ("demo".equals(S.mode)) {
            n.unread = false;
            view.closeSheet();
            view.rebuild();
            view.showToast("已标为已读（演示）");
            return;
        }
        final String token = S.token;
        pool.execute(() -> {
            String err = null;
            try {
                Api.markRead(token, n.id);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fe = err;
            main.post(() -> {
                if (fe != null) {
                    view.showToast(fe);
                } else {
                    n.unread = false;
                    view.closeSheet();
                    view.rebuild();
                    view.showToast("已标为已读");
                }
            });
        });
    }

    @Override
    public void markAllRead() {
        if ("demo".equals(S.mode)) {
            for (Models.Notif n : S.data.notifs) n.unread = false;
            view.rebuild();
            view.showToast("已全部已读（演示）");
            return;
        }
        final String token = S.token;
        pool.execute(() -> {
            String err = null;
            try {
                Api.markAllRead(token);
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String fe = err;
            main.post(() -> {
                if (fe != null) {
                    view.showToast(fe);
                } else {
                    for (Models.Notif n : S.data.notifs) n.unread = false;
                    view.rebuild();
                    view.showToast("全部已读");
                }
            });
        });
    }

    @Override
    public void loadBody(final String key, final int i) {
        final java.util.List<Models.Task> list = S.data.tasks(key);
        if (i < 0 || i >= list.size()) return;
        final Models.Task t = list.get(i);
        if (!"token".equals(S.mode)) {
            t.bodyLoading = false;
            return;
        }
        final String token = S.token;
        pool.execute(() -> {
            String body = "";
            try {
                body = Api.fetchBody(token, t.repo, t.number);
            } catch (Exception ignored) {
            }
            final String fb = body;
            main.post(() -> {
                t.body = fb == null ? "" : fb;
                t.bodyLoaded = true;
                t.bodyLoading = false;
                view.onBodyLoaded(key, i);
            });
        });
    }

    @Override
    public void openUrl(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            view.showToast("没有可用的浏览器");
        }
    }

    @Override
    public void openLanzou() {
        final String url = Updater.LANZOU_FOLDER_URL;
        final String pwd = Updater.LANZOU_FOLDER_PWD;
        // 链接和提取码一起写进剪贴板，手表上没有浏览器时也能粘贴到手机/电脑打开
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("GitHubWatch",
                        "GitHub 手表端蓝奏云下载（全部版本）：" + url + " 提取码：" + pwd));
            }
        } catch (Exception ignored) {
        }
        view.showToast("蓝奏云提取码 " + pwd + "，链接已复制");
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Exception e) {
            view.showToast("无可用浏览器，链接和提取码已复制到剪贴板");
        }
    }

    @Override
    public void copyLink(String url) {
        if (url == null || url.isEmpty()) return;
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("GitHubWatch", url));
            }
            view.showToast("链接已复制");
        } catch (Exception e) {
            view.showToast("复制失败，请重试");
        }
    }

    @Override
    public void gateSwitch() {
        S.gate = "token".equals(S.gate) ? "public" : "token";
        S.gateMsg = "";
        S.loading = false;
        clearInput();
        applyInputKind(S.gate);
        view.rebuild();
    }

    @Override
    public void goTokenGate() {
        S.mode = null;
        S.token = null;
        S.login = null;
        S.data = new Models.Data();
        S.errors.clear();
        S.gate = "token";
        S.gateMsg = "";
        S.loading = false;
        store.remove("token");
        store.remove("mode");
        store.remove("login");
        clearInput();
        applyInputKind("token");
        view.rebuild();
    }

    @Override
    public void toast(String msg) {
        view.showToast(msg);
    }

    /* ================= 应用内自动更新 ================= */

    @Override
    public void checkUpdate(boolean manual) {
        if ("demo".equals(S.mode) && manual) view.showToast("演示模式也会检查更新");
        updater.check(manual);
    }

    @Override
    public void confirmUpdate() {
        updater.confirmDownload();
    }

    @Override
    public void cancelUpdate() {
        updater.cancelAvailable();
    }

    /** 把已下载的更新包保存到手表下载目录 */
    @Override
    public void saveUpdateApk() {
        final String path = updater.readyPath();
        final String tag = updater.readyVersion();
        if (path == null) {
            view.showToast("没有可保存的安装包");
            return;
        }
        String ver = tag == null ? "" : tag.replaceFirst("^v", "");
        final String name = "GitHubWatch-" + ver + ".apk";
        view.showToast("正在保存安装包…");
        pool.execute(() -> {
            String where = null;
            String err = null;
            try {
                where = exportApk(new File(path), name);
            } catch (Exception e) {
                err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            final String fw = where, fe = err;
            main.post(() -> {
                if (fe != null) view.showToast("保存失败：" + fe);
                else view.showToast("已保存到 " + fw);
            });
        });
    }

    /**
     * 复制安装包到用户可访问的下载目录：
     * Android 10+ 写入公共 Download 目录（MediaStore，无需权限）；失败或旧系统回退到应用下载目录。
     */
    private String exportApk(File src, String name) throws Exception {
        if (!src.isFile() || src.length() <= 0) throw new Exception("安装包不存在");
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentResolver cr = getContentResolver();
                ContentValues v = new ContentValues();
                v.put(MediaStore.Downloads.DISPLAY_NAME, name);
                v.put(MediaStore.Downloads.MIME_TYPE, "application/vnd.android.package-archive");
                v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/");
                v.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    try {
                        try (InputStream in = new FileInputStream(src);
                             OutputStream out = cr.openOutputStream(uri)) {
                            if (out == null) throw new Exception("无法写入");
                            byte[] buf = new byte[16384];
                            int n;
                            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        }
                        ContentValues done = new ContentValues();
                        done.put(MediaStore.Downloads.IS_PENDING, 0);
                        cr.update(uri, done, null, null);
                        return "Download";
                    } catch (Exception e) {
                        try { cr.delete(uri, null, null); } catch (Exception ignored) { }
                    }
                }
            } catch (Exception ignored) {
                // 部分手表没有公共下载目录，继续回退到应用专属下载目录
            }
        }
        File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = new File(getFilesDir(), Environment.DIRECTORY_DOWNLOADS);
        if (!dir.exists() && !dir.mkdirs()) throw new Exception("无法创建下载目录");
        File dst = new File(dir, name);
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        return "应用下载目录";
    }

    @Override
    public void installUpdate() {
        final String path = updater.readyPath();
        if (path == null) {
            view.showToast("没有可安装的更新");
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            pendingInstall = true;
            view.showToast("请允许安装未知应用后返回");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                pendingInstall = false;
                view.showToast("无法打开安装权限设置");
            }
            return;
        }
        doInstall(path);
    }

    /** 通过系统 PackageInstaller 安装已下载的 APK（会弹出系统确认） */
    private void doInstall(final String path) {
        final PackageInstaller installer = getPackageManager().getPackageInstaller();
        view.showToast("正在准备安装…");
        pool.execute(() -> {
            String err = null;
            try {
                File f = new File(path);
                if (!f.isFile() || f.length() <= 0) throw new Exception("安装包不存在");
                PackageInstaller.SessionParams p = new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                p.setSize(f.length());
                int id = installer.createSession(p);
                try (PackageInstaller.Session session = installer.openSession(id)) {
                    try (InputStream in = new FileInputStream(f);
                         OutputStream out = session.openWrite("base.apk", 0, f.length())) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                        session.fsync(out);
                    }
                    int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= 31) flags |= PendingIntent.FLAG_MUTABLE;
                    PendingIntent pi = PendingIntent.getBroadcast(MainActivity.this, id,
                            new Intent(ACTION_INSTALL_RESULT).setPackage(getPackageName()), flags);
                    session.commit(pi.getIntentSender());
                }
            } catch (Exception e) {
                err = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
            if (err != null) {
                final String fe = err;
                main.post(() -> view.showToast("安装失败：" + fe));
            }
        });
    }

    /* ================= 输入框辅助 ================= */

    private void applyInputKind(String gate) {
        if ("token".equals(gate)) {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        } else {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        }
        input.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
    }

    private void clearInput() {
        if (input != null) input.setText("");
    }

    private void clearFocusAndIme() {
        if (input != null && input.hasFocus()) {
            input.clearFocus();
            hideIme();
        }
    }

    private void hideIme() {
        try {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        } catch (Exception ignored) {
        }
    }

    /* ================= 生命周期 ================= */

    @Override
    protected void onResume() {
        super.onResume();
        main.removeCallbacks(ticker);
        main.post(ticker);
        view.invalidate();
        if (updater != null) {
            if (pendingInstall && getPackageManager().canRequestPackageInstalls()) {
                pendingInstall = false;
                String p = updater.readyPath();
                if (p != null) doInstall(p);
            } else {
                updater.autoCheck();
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        main.removeCallbacks(ticker);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        if (receiverOn) {
            try { unregisterReceiver(installReceiver); } catch (Exception ignored) { }
            receiverOn = false;
        }
        pool.shutdownNow();
    }

    @Override
    public void onBackPressed() {
        if (view != null && view.handleBack()) return;
        super.onBackPressed();
    }
}
