package cn.ghwatch.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * 原生表盘界面：所有页面、列表、浮层都由 Canvas 直接绘制，不依赖 WebView。
 * 设计稿坐标系为 400×400 的圆形表盘，绘制时按屏幕尺寸等比缩放。
 */
public class WatchView extends View {

    public interface Host {
        void refresh();
        void connect();
        void setDemo();
        void markRead(int i);
        void markAllRead();
        void loadBody(String key, int i);
        void openUrl(String url);
        void gateSwitch();
        void goTokenGate();
        void toast(String msg);
        void onInputRect(float l, float t, float r, float b, boolean visible);
        boolean hasInputText();
        /* 应用内自动更新 */
        void checkUpdate(boolean manual);
        void installUpdate();
        void confirmUpdate();
        void cancelUpdate();
        void saveUpdateApk();
        void openLanzou();
        void copyLink(String url);
    }

    /* ---------------- 调色板（对齐网页端 GitHub 深色） ---------------- */
    static final int C_BG = 0xFF070A0E;
    static final int C_CARD = 0xFF10161E;
    static final int C_TEXT = 0xFFE6EDF3;
    static final int C_DIM = 0xFF9AA4AF;
    static final int C_FAINT = 0xFF6E7885;
    static final int C_LINE = 0x16FFFFFF;
    static final int C_LINE2 = 0x2BFFFFFF;
    static final int RGB_GREEN = 0xFF3FB950;
    static final int RGB_GREEN_L = 0xFF56D364;
    static final int RGB_BLUE = 0xFF58A6FF;
    static final int RGB_PURPLE = 0xFFA371F7;
    static final int RGB_YELLOW = 0xFFE3B341;
    static final int RGB_RED = 0xFFF85149;
    static final int RGB_ORANGE = 0xFFF0883E;
    static final int RGB_TEAL = 0xFF39C5CF;
    static final int RGB_GRAY = 0xFF8B949E;

    static final int T_PAGE = 0, T_SHEET = 1, T_GATE = 2;

    /* 页面视口（单位坐标） */
    static final float V_TOP = 80, V_BOTTOM = 332, PAGE_X = 48, PAGE_W = 304;
    static final float G_TOP = 70, G_BOTTOM = 334, G_X = 52, G_W = 296;
    static final float S_TOP = 96, S_BOTTOM = 290, S_X = 52, S_W = 296;

    final Context ctx;
    final State S;
    Host host;

    boolean round = true;

    /* 缩放 */
    float u = 1f, ox = 0, oy = 0;

    /* 滚动 */
    float scrollPage = 0, scrollGate = 0, sheetScroll = 0;
    float pageH = 0, gateH = 0, sheetH = 0;
    int scrollTarget = T_PAGE;

    /* 分页动画 */
    long animStart = 0;
    int animDir = 0;

    /* 浮层 */
    int sheetKind = 0;      // 1 通知 2 待办 3 仓库
    int sheetI = -1;
    String sheetKey = "";

    /** 更新弹窗延后标记（当前有其他浮层时，等关闭后再弹）：1 发现新版本 2 下载完成 */
    int pendingPrompt = 0;

    /* 待办正文标记 */
    String bodyKey = null;
    int bodyIndex = -1;

    /** 浮层底部固定按钮 */
    static class SheetAction {
        final String label, action;
        final boolean primary;
        SheetAction(String label, String action, boolean primary) {
            this.label = label; this.action = action; this.primary = primary;
        }
    }

    /* 内容块 */
    List<Item> pageItems, gateItems, sheetItems;
    List<SheetAction> sheetActions = new ArrayList<>();
    boolean pageDirty = true, gateDirty = true, sheetDirty = true;
    float pageContentH, gateContentH, sheetContentH;

    /* 命中区（每帧重建） */
    static class Hit {
        float x, y, w, h;
        String action;
    }
    final List<Hit> hits = new ArrayList<>();
    float hitOx = 0, hitOy = 0;
    float hitClipTop = -9999, hitClipBottom = 99999;

    /* 触摸 */
    float downX, downY, lastY;
    boolean moved, horizontal;
    Hit pressed;
    long downTime;
    VelocityTracker vt;
    OverScroller scroller;
    int flingTarget = T_PAGE;
    float lastEditL = -1, lastEditT = -1, lastEditR = -1, lastEditB = -1;
    boolean lastEditVisible = false;

    /* 轻提示 */
    String toastMsg = "";
    long toastUntil = 0;

    Typeface tfN, tfB;

    public WatchView(Context ctx, State S) {
        super(ctx);
        this.ctx = ctx;
        this.S = S;
        this.round = ctx == null || ctx.getResources().getConfiguration().isScreenRound();
        tfN = Typeface.create(Typeface.DEFAULT, Typeface.NORMAL);
        tfB = Typeface.create(Typeface.DEFAULT, Typeface.BOLD);
        scroller = new OverScroller(ctx);
        // 让自定义视图可获取焦点，Wear OS 旋转表冠（表冠滑动）事件才会稳定派发到本视图
        setFocusable(true);
        setFocusableInTouchMode(true);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        requestFocus();
    }

    public void setHost(Host h) { this.host = h; }

    /** 数据/状态变化后调用：重建内容块并重绘 */
    public void rebuild() {
        pageDirty = true;
        gateDirty = true;
        sheetDirty = true;
        invalidate();
    }

    public void showToast(String msg) {
        toastMsg = msg == null ? "" : msg;
        toastUntil = SystemClock.uptimeMillis() + 1600;
        invalidate();
    }

    /* ================= 尺寸与坐标 ================= */

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        u = Math.min(w, h) / 400f;
        if (u <= 0) u = 1f;
        ox = (w - 400f * u) / 2f;
        oy = (h - 400f * u) / 2f;
    }

    float toUx(float px) { return (px - ox) / u; }
    float toUy(float py) { return (py - oy) / u; }

    /* ================= 绘制入口 ================= */

    @Override
    protected void onDraw(Canvas c) {
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        u = Math.min(w, h) / 400f;
        if (u <= 0) u = 1f;
        ox = (w - 400f * u) / 2f;
        oy = (h - 400f * u) / 2f;

        c.drawColor(C_BG);
        hits.clear();
        hitClipTop = -9999;
        hitClipBottom = 99999;

        c.save();
        c.translate(ox, oy);
        c.scale(u, u);
        Path clip = new Path();
        if (round) {
            clip.addCircle(200, 200, 200, Path.Direction.CW);
        } else {
            clip.addRoundRect(new RectF(0, 0, 400, 400), 34, 34, Path.Direction.CW);
        }
        c.clipPath(clip);
        drawBackdrop(c);

        boolean editVisible = false;
        if (S.mode == null) {
            editVisible = drawGate(c);
        } else {
            drawTopbar(c);
            drawPage(c);
            drawDots(c);
        }
        if (sheetKind != 0) drawSheet(c);
        c.restore();

        long now = SystemClock.uptimeMillis();
        if (toastUntil > now && !toastMsg.isEmpty()) {
            drawToast(c, now);
            postInvalidateOnAnimation();
        }
        if (host != null) {
            if (editVisible != lastEditVisible || editVisible) host.onInputRect(lastEditL, lastEditT, lastEditR, lastEditB, editVisible);
            else if (lastEditVisible) host.onInputRect(0, 0, 0, 0, false);
        }
        lastEditVisible = editVisible;
    }

    void drawBackdrop(Canvas c) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new RadialGradient(200, 30, 430,
                new int[]{0xFF142030, 0xFF0B1118, 0xFF06090C}, new float[]{0f, 0.55f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, 400, 400, p);
        p.setShader(null);
    }

    /* ================= 绘制工具 ================= */

    Paint fillPaint(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.FILL);
        p.setColor(color);
        return p;
    }

    Paint strokePaint(int color, float width) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        return p;
    }

    void rr(Canvas c, float x, float y, float w, float h, float r, Paint p) {
        c.drawRoundRect(new RectF(x, y, x + w, y + h), r, r, p);
    }

    /** 居中单行文字（cy 为垂直中心） */
    void ctext(Canvas c, String s, float cx, float cy, float size, int color, boolean bold) {
        if (s == null || s.isEmpty()) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setTextSize(size);
        p.setTypeface(bold ? tfB : tfN);
        p.setTextAlign(Paint.Align.CENTER);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, cx, cy - (fm.ascent + fm.descent) / 2f, p);
    }

    void ltext(Canvas c, String s, float x, float cy, float size, int color, boolean bold) {
        if (s == null || s.isEmpty()) return;
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setTextSize(size);
        p.setTypeface(bold ? tfB : tfN);
        p.setTextAlign(Paint.Align.LEFT);
        Paint.FontMetrics fm = p.getFontMetrics();
        c.drawText(s, x, cy - (fm.ascent + fm.descent) / 2f, p);
    }

    float strW(String s, float size, boolean bold) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(size);
        p.setTypeface(bold ? tfB : tfN);
        return p.measureText(s == null ? "" : s);
    }

    static int withAlpha(int rgb, int a255) {
        return (a255 << 24) | (rgb & 0xFFFFFF);
    }

    /* ---------------- 多行排版 ---------------- */

    class Txt {
        StaticLayout lay;
        float w;
        int align;

        Txt(String s, float size, int color, boolean bold, int maxLines, int width, int align) {
            this.w = width;
            this.align = align;
            TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);
            tp.setColor(color);
            tp.setTextSize(size);
            tp.setTypeface(bold ? tfB : tfN);
            StaticLayout.Builder b = StaticLayout.Builder.obtain(s == null ? "" : s, 0,
                    s == null ? 0 : s.length(), tp, Math.max(1, width));
            b.setAlignment(align == 1 ? Layout.Alignment.ALIGN_CENTER
                    : align == 2 ? Layout.Alignment.ALIGN_OPPOSITE : Layout.Alignment.ALIGN_NORMAL);
            b.setIncludePad(false);
            b.setLineSpacing(0f, 1.18f);
            b.setMaxLines(Math.max(1, maxLines));
            b.setEllipsize(TextUtils.TruncateAt.END);
            lay = b.build();
        }

        float h() { return lay.getHeight(); }

        void draw(Canvas c, float x, float y) {
            c.save();
            c.translate(x, y);
            lay.draw(c);
            c.restore();
        }

        void drawCentered(Canvas c, float cx, float y) {
            draw(c, cx - w / 2f, y);
        }
    }

    /* ================= 小工具 ================= */

    static String compact(int n) {
        if (n >= 10000) {
            String s = String.format(Locale.US, "%.1f", n / 10000f);
            if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
            return s + "万";
        }
        if (n >= 1000) {
            String s = String.format(Locale.US, "%.1f", n / 1000f);
            if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
            return s + "k";
        }
        return String.valueOf(n);
    }

    static long parseIso(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            String t = s.trim();
            if (t.endsWith("Z")) t = t.substring(0, t.length() - 1);
            if (t.length() > 19) t = t.substring(0, 19);
            SimpleDateFormat f = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            f.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = f.parse(t);
            return d == null ? 0 : d.getTime();
        } catch (Exception e) {
            return 0;
        }
    }

    static String timeAgo(String iso) {
        long t = parseIso(iso);
        if (t <= 0) return "";
        long s = Math.max(1, (System.currentTimeMillis() - t) / 1000);
        if (s < 60) return "刚刚";
        long m = s / 60;
        if (m < 60) return m + " 分钟前";
        long h = m / 60;
        if (h < 24) return h + " 小时前";
        long d = h / 24;
        if (d < 30) return d + " 天前";
        long mo = d / 30;
        if (mo < 12) return mo + " 个月前";
        return (mo / 12) + " 年前";
    }

    static String clockText() {
        return new SimpleDateFormat("HH:mm", Locale.US).format(new Date());
    }

    static int reasonColor(String reason) {
        if (reason == null) return RGB_GRAY;
        switch (reason) {
            case "mention":
            case "team_mention": return RGB_PURPLE;
            case "review_requested": return RGB_BLUE;
            case "assign": return RGB_GREEN;
            case "author": return RGB_TEAL;
            case "comment": return RGB_BLUE;
            case "ci_activity": return RGB_YELLOW;
            default: return RGB_GRAY;
        }
    }

    static String reasonLabel(String reason) {
        if (reason == null) return "关注";
        switch (reason) {
            case "mention": return "@提及";
            case "team_mention": return "团队提及";
            case "review_requested": return "评审请求";
            case "assign": return "已指派";
            case "author": return "你发起";
            case "comment": return "评论";
            case "ci_activity": return "CI";
            case "state_change": return "状态变更";
            case "subscribed": return "关注";
            case "manual": return "手动";
            default: return reason;
        }
    }

    static int badgeBg(String type) {
        switch (type) {
            case "PullRequest": return withAlpha(RGB_BLUE, 0x2E);
            case "Issue": return withAlpha(RGB_GREEN, 0x2B);
            case "Release": return withAlpha(RGB_PURPLE, 0x2E);
            case "CheckSuite": return withAlpha(RGB_YELLOW, 0x2E);
            case "Discussion": return withAlpha(RGB_TEAL, 0x2E);
            case "Commit": return withAlpha(RGB_ORANGE, 0x2E);
            default: return withAlpha(RGB_GRAY, 0x2E);
        }
    }

    static int badgeFg(String type) {
        switch (type) {
            case "PullRequest": return 0xFF79C0FF;
            case "Issue": return RGB_GREEN_L;
            case "Release": return 0xFFD2A8FF;
            case "CheckSuite": return RGB_YELLOW;
            case "Discussion": return 0xFF56D4DD;
            case "Commit": return 0xFFF0A36B;
            default: return C_DIM;
        }
    }

    static String badgeLabel(String type) {
        switch (type) {
            case "PullRequest": return "PR";
            case "Issue": return "IS";
            case "Release": return "RL";
            case "CheckSuite": return "CI";
            case "Discussion": return "DI";
            case "Commit": return "CM";
            default: return "GH";
        }
    }

    static int langColor(String lang) {
        if (lang == null) return RGB_GRAY;
        switch (lang) {
            case "JavaScript": return 0xF1E05A;
            case "TypeScript": return 0x3178C6;
            case "Python": return 0x3572A5;
            case "Rust": return 0xDEA584;
            case "Go": return 0x00ADD8;
            case "Java": return 0xB07219;
            case "C++": return 0xF34B7D;
            case "C": return 0x8E8E8E;
            case "C#": return 0x178600;
            case "Ruby": return 0x701516;
            case "PHP": return 0x4F5D95;
            case "Swift": return 0xF05138;
            case "Kotlin": return 0xA97BFF;
            case "Shell": return 0x89E051;
            case "HTML": return 0xE34C26;
            case "CSS": return 0x563D7C;
            case "Vue": return 0x41B883;
            case "Svelte": return 0xFF3E00;
            case "Dart": return 0x00B4AB;
            case "Lua": return 0x4B82C9;
            case "Astro": return 0xFF5A03;
            default: return RGB_GRAY;
        }
    }

    static int eventColor(String c) {
        if (c == null) return RGB_GRAY;
        switch (c) {
            case "green": return RGB_GREEN_L;
            case "purple": return RGB_PURPLE;
            case "blue": return RGB_BLUE;
            case "yellow": return RGB_YELLOW;
            case "orange": return RGB_ORANGE;
            default: return RGB_GRAY;
        }
    }

    /* ================= 命中区 ================= */

    void addHit(float ux, float uy, float w, float h, String action) {
        if (action == null) return;
        // 滚出视口的条目不再响应点击
        if (uy + h <= hitClipTop || uy >= hitClipBottom) return;
        Hit t = new Hit();
        t.x = ux; t.y = uy; t.w = w; t.h = h; t.action = action;
        hits.add(t);
    }

    Hit hitAt(float ux, float uy) {
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit t = hits.get(i);
            if (ux >= t.x && ux <= t.x + t.w && uy >= t.y && uy <= t.y + t.h) return t;
        }
        return null;
    }

    /* ================= 顶栏 / 圆点 ================= */

    void drawTopbar(Canvas c) {
        ltext(c, clockText(), 84, 56, 20, C_DIM, true);

        float cx = 300, cy = 54, r = 17;
        c.drawCircle(cx, cy, r, fillPaint(0x12FFFFFF));
        c.drawCircle(cx, cy, r, strokePaint(C_LINE, 1f));
        long now = SystemClock.uptimeMillis();
        RectF oval = new RectF(cx - 7, cy - 7, cx + 7, cy + 7);
        if (S.loading) {
            Paint p = strokePaint(RGB_GREEN_L, 1.9f);
            float ang = (now % 900) / 900f * 360f;
            c.drawArc(oval, ang, 110, false, p);
            postInvalidateOnAnimation();
        } else {
            Paint p = strokePaint(C_DIM, 1.9f);
            c.drawArc(oval, -40, 290, false, p);
            arrowHead(c, cx, cy, 7, 250, p);
        }
        addHit(cx - r - 5, cy - r - 5, 2 * r + 10, 2 * r + 10, "refresh");
    }

    /** 在圆弧末端 deg 处画一个沿切线方向的箭头 */
    void arrowHead(Canvas c, float cx, float cy, float r, float deg, Paint p) {
        double a = Math.toRadians(deg);
        float tx = cx + r * (float) Math.cos(a);
        float ty = cy + r * (float) Math.sin(a);
        double w1 = Math.toRadians(deg + 240);
        double w2 = Math.toRadians(deg - 60);
        c.drawLine(tx, ty, tx + 4.6f * (float) Math.cos(w1), ty + 4.6f * (float) Math.sin(w1), p);
        c.drawLine(tx, ty, tx + 4.6f * (float) Math.cos(w2), ty + 4.6f * (float) Math.sin(w2), p);
    }

    void drawDots(Canvas c) {
        hitClipTop = -9999;
        hitClipBottom = 99999;
        int n = 6;
        float gap = 13, y = 359;
        float x0 = 200 - (n - 1) * gap / 2f;
        for (int i = 0; i < n; i++) {
            float x = x0 + i * gap;
            if (i == S.page) {
                c.drawCircle(x, y, 3.6f, fillPaint(RGB_GREEN_L));
            } else {
                c.drawCircle(x, y, 2.4f, fillPaint(0x59FFFFFF));
            }
            addHit(x - 7, y - 10, 14, 20, "goto:" + i);
        }
    }

    /* ================= 页面 ================= */

    void drawPage(Canvas c) {
        ensurePageItems();
        float top = V_TOP, bottom = V_BOTTOM;
        float max = Math.max(0, pageContentH - (bottom - top));
        if (scrollPage > max) scrollPage = max;
        if (scrollPage < 0) scrollPage = 0;

        c.save();
        c.clipRect(0, top, 400, bottom);
        if (animStart > 0) {
            long t = SystemClock.uptimeMillis() - animStart;
            if (t < 190) {
                float k = 1f - t / 190f;
                c.translate((animDir >= 0 ? 1 : -1) * 70f * k, 0);
                postInvalidateOnAnimation();
            } else {
                animStart = 0;
            }
        }
        c.translate(PAGE_X, top - scrollPage);
        hitOx = PAGE_X;
        hitOy = top - scrollPage;
        hitClipTop = top;
        hitClipBottom = bottom;
        float y = 0;
        for (Item it : pageItems) {
            it.draw(c, y);
            y += it.h;
        }
        c.restore();
    }

    void ensurePageItems() {
        if (!pageDirty && pageItems != null) return;
        pageDirty = false;
        pageItems = new ArrayList<>();
        String id = S.mode == null ? "ov" : new String[]{"ov", "notif", "task", "contrib", "explore", "repos"}[Math.max(0, Math.min(5, S.page))];
        switch (id) {
            case "notif": buildNotifs(); break;
            case "task": buildTasks(); break;
            case "contrib": buildContrib(); break;
            case "explore": buildExplore(); break;
            case "repos": buildRepos(); break;
            default: buildOverview(); break;
        }
        float sum = 0;
        for (Item it : pageItems) sum += it.h;
        pageContentH = sum + 18; // 底部留白，保证最后一行能滚出圆形裁切区
    }

    void buildOverview() {
        int W = (int) PAGE_W;
        Models.Data d = S.data;
        if (S.loadErr != null && !d.hasAnyData()) {
            pageItems.add(new HeaderItem(W, "概览", ""));
            pageItems.add(new GapItem(10));
            pageItems.add(new EmptyItem(W, "!", S.loadErr, true, "重试", "retry"));
            addUpdateSection(W);
            return;
        }
        if ("public".equals(S.mode)) {
            pageItems.add(new HeaderItem(W, "概览", "只读"));
            pageItems.add(new NoticeItem(W, "公开模式：通知、待办与贡献需 Token"));
            pageItems.add(new GapItem(8));
            pageItems.add(new PillsItem(W,
                    new String[]{compact(d.repos.size()), compact(d.starred.size()), compact(d.events.size())},
                    new String[]{"公开仓库", "Star", "近期动态"},
                    new int[]{RGB_BLUE, RGB_PURPLE, RGB_GREEN_L},
                    new String[]{"goto:5", "goto:4", "goto:4"}));
            pageItems.add(new GapItem(8));
            String who = "@" + (S.login == null ? "" : S.login) + (S.fetchedAt > 0 ? " · " + timeAgo(new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(new Date(S.fetchedAt))) + "更新" : " · 未同步");
            pageItems.add(new TipItem(W, who, 1));
            addUpdateSection(W);
            return;
        }
        String meta = "";
        if ("demo".equals(S.mode)) meta = "演示";
        if (S.loading) meta = meta.isEmpty() ? "同步中" : meta + " · 同步中";
        pageItems.add(new HeaderItem(W, "概览", meta));

        Models.Data dd = S.data;
        int unread = 0;
        for (Models.Notif n : dd.notifs) if (n.unread) unread++;
        int todo = dd.assigned.size() + dd.review.size();
        Models.Contrib cc = dd.contrib;
        pageItems.add(new RingItem(W, unread));
        pageItems.add(new GapItem(6));
        pageItems.add(new PillsItem(W,
                new String[]{String.valueOf(todo), cc != null ? String.valueOf(cc.streak) : "–", cc != null ? compact(cc.total) : "–"},
                new String[]{"待办", "连续贡献", "半年贡献"},
                new int[]{RGB_BLUE, RGB_GREEN_L, RGB_PURPLE},
                new String[]{"goto:2", "goto:3", "goto:3"}));
        addUpdateSection(W);
    }

    /** 概览页底部的自动更新区域 */
    void addUpdateSection(int W) {
        String st = S.updState == null ? "idle" : S.updState;
        String ver = S.appVersion == null ? "" : S.appVersion;
        if ("checking".equals(st)) {
            pageItems.add(new GapItem(10));
            pageItems.add(new TipItem(W, "正在检查更新…", 1));
        } else if ("downloading".equals(st)) {
            pageItems.add(new GapItem(10));
            pageItems.add(new UpdateCardItem(W, "downloading", S.updTag, S.updProgress));
        } else if ("ready".equals(st)) {
            pageItems.add(new GapItem(10));
            pageItems.add(new UpdateCardItem(W, "ready", S.updTag, 100));
            pageItems.add(new GapItem(6));
            pageItems.add(new ButtonItem(W, "立即安装 " + S.updTag, "installUpdate", true, 0.82f));
            pageItems.add(new GapItem(4));
            pageItems.add(new ButtonItem(W, "保存安装包", "saveUpdate", false, 0.64f));
            pageItems.add(new GapItem(4));
            pageItems.add(new TipItem(W, "安装时系统会弹出确认", 1));
        } else if ("available".equals(st)) {
            pageItems.add(new GapItem(8));
            pageItems.add(new TipItem(W, "发现新版本 " + S.updTag + "，等待确认", 1));
            pageItems.add(new GapItem(6));
            pageItems.add(new ButtonItem(W, "立即更新 " + S.updTag, "updDownload", true, 0.82f));
            pageItems.add(new GapItem(4));
            pageItems.add(new LinkItem(W, "暂不更新", "updCancel"));
        } else if ("error".equals(st)) {
            pageItems.add(new GapItem(10));
            pageItems.add(new NoticeItem(W, "更新失败：" + (S.updErr == null || S.updErr.isEmpty() ? "请稍后重试" : S.updErr)));
            pageItems.add(new GapItem(6));
            pageItems.add(new ButtonItem(W, "重试检查更新", "checkUpdate", false, 0.72f));
        } else if ("uptodate".equals(st)) {
            pageItems.add(new GapItem(8));
            pageItems.add(new TipItem(W, "已是最新版本 v" + ver, 1));
            pageItems.add(new GapItem(4));
            pageItems.add(new ButtonItem(W, "检查更新", "checkUpdate", false, 0.62f));
        } else {
            pageItems.add(new GapItem(8));
            pageItems.add(new LinkItem(W, "检查更新 · 当前 v" + ver, "checkUpdate"));
        }
        // 蓝奏云备用下载（全部版本安装包集中在同一文件夹，带提取码）
        pageItems.add(new GapItem(8));
        pageItems.add(new LinkItem(W, "蓝奏云备用下载 · 提取码 " + Updater.LANZOU_FOLDER_PWD, "lanzou"));
        // 官网入口（点开弹窗：复制链接 / 打开浏览器 / 取消）
        pageItems.add(new GapItem(6));
        pageItems.add(new ButtonItem(W, "官网 · 在线下载页 ↗", "site", false, 0.92f));
    }

    void needTokenPage(String what) {
        int W = (int) PAGE_W;
        pageItems.add(new HeaderItem(W, what, "只读"));
        pageItems.add(new GapItem(8));
        pageItems.add(new EmptyItem(W, "◌", what + " 需要 Token 授权后读取", false, "去设置 Token", "toLogin"));
    }

    void buildNotifs() {
        int W = (int) PAGE_W;
        if ("public".equals(S.mode)) { needTokenPage("通知"); return; }
        Models.Data d = S.data;
        List<Models.Notif> list = d.notifs;
        int unread = 0;
        for (Models.Notif n : list) if (n.unread) unread++;
        String meta = list.isEmpty() ? "" : (unread > 0 ? unread + " 未读" : "全部已读");
        pageItems.add(new HeaderItem(W, "通知", meta));
        String err = S.errors.get("notifs");
        if (list.isEmpty() && err != null) {
            pageItems.add(new GapItem(8));
            pageItems.add(new EmptyItem(W, "!", err, true, "重试", "retry"));
            return;
        }
        if (list.isEmpty()) {
            pageItems.add(new GapItem(8));
            pageItems.add(new EmptyItem(W, "✓", "收件箱已清空", false, null, null));
            return;
        }
        pageItems.add(new GapItem(6));
        for (int i = 0; i < list.size(); i++) {
            pageItems.add(new NotifRowItem(W, list.get(i), i));
            pageItems.add(new GapItem(7));
        }
        if (unread > 0) {
            pageItems.add(new GapItem(2));
            pageItems.add(new ButtonItem(W, "全部标为已读", "readall", false, 0.72f));
        }
    }

    void buildTasks() {
        int W = (int) PAGE_W;
        if ("public".equals(S.mode)) { needTokenPage("待办"); return; }
        Models.Data d = S.data;
        int tab = Math.max(0, Math.min(2, S.tabTask));
        String[] keys = {"assigned", "review", "created"};
        String key = keys[tab];
        int total = d.assigned.size() + d.review.size() + d.created.size();
        pageItems.add(new HeaderItem(W, "待办", total > 0 ? total + " 项待处理" : ""));
        pageItems.add(new SegItem(W, new String[]{"指派给我", "待我评审", "我创建"}, tab, "tasktab"));
        pageItems.add(new GapItem(8));
        List<Models.Task> list = d.tasks(key);
        String err = S.errors.get(key);
        if (list.isEmpty() && err != null) {
            pageItems.add(new EmptyItem(W, "!", err, true, "重试", "retry"));
            return;
        }
        if (list.isEmpty()) {
            String msg = tab == 1 ? "没有等待你评审的 PR" : tab == 0 ? "没有指派给你的事项" : "你没有未完成的 Issue / PR";
            pageItems.add(new EmptyItem(W, "✓", msg, false, null, null));
            return;
        }
        for (int i = 0; i < list.size(); i++) {
            pageItems.add(new TaskRowItem(W, list.get(i), key, i));
            pageItems.add(new GapItem(7));
        }
    }

    void buildContrib() {
        int W = (int) PAGE_W;
        if ("public".equals(S.mode)) { needTokenPage("贡献日历"); return; }
        pageItems.add(new HeaderItem(W, "贡献", "近半年"));
        Models.Contrib cc = S.data.contrib;
        String err = S.errors.get("contrib");
        if (cc == null || cc.days.isEmpty()) {
            pageItems.add(new GapItem(8));
            if (err != null) pageItems.add(new EmptyItem(W, "!", err, true, "重试", "retry"));
            else pageItems.add(new EmptyItem(W, "◌", "正在读取贡献日历…", false, null, null));
            return;
        }
        pageItems.add(new GapItem(2));
        pageItems.add(new StatRowItem(W, compact(cc.total), String.valueOf(cc.streak), String.valueOf(cc.longest)));
        pageItems.add(new GapItem(4));
        pageItems.add(new HeatItem(W, cc));
        pageItems.add(new GapItem(2));
        pageItems.add(new LegendItem(W));
        pageItems.add(new GapItem(5));
        pageItems.add(new WeekItem(W, cc));
    }

    void buildExplore() {
        int W = (int) PAGE_W;
        int tab = Math.max(0, Math.min(1, S.tabExplore));
        pageItems.add(new HeaderItem(W, "动态", tab == 0 ? "最近公开事件" : "Star 的仓库"));
        pageItems.add(new SegItem(W, new String[]{"最近动态", "Star 仓库"}, tab, "extab"));
        pageItems.add(new GapItem(8));
        if (tab == 0) {
            List<Models.Event> list = S.data.events;
            String err = S.errors.get("events");
            if (list.isEmpty() && err != null) { pageItems.add(new EmptyItem(W, "!", err, true, "重试", "retry")); return; }
            if (list.isEmpty()) { pageItems.add(new EmptyItem(W, "◌", "暂无公开动态", false, null, null)); return; }
            for (int i = 0; i < list.size(); i++) pageItems.add(new EventRowItem(W, list.get(i)));
        } else {
            List<Models.Repo> list = S.data.starred;
            String err = S.errors.get("starred");
            if (list.isEmpty() && err != null) { pageItems.add(new EmptyItem(W, "!", err, true, "重试", "retry")); return; }
            if (list.isEmpty()) { pageItems.add(new EmptyItem(W, "◇", "还没有 Star 任何仓库", false, null, null)); return; }
            for (int i = 0; i < list.size(); i++) {
                pageItems.add(new RepoRowItem(W, list.get(i), "starred", i));
                pageItems.add(new GapItem(7));
            }
        }
    }

    void buildRepos() {
        int W = (int) PAGE_W;
        List<Models.Repo> list = S.data.repos;
        pageItems.add(new HeaderItem(W, "我的库", list.isEmpty() ? "" : list.size() + " 个仓库"));
        String err = S.errors.get("repos");
        if (list.isEmpty() && err != null) {
            pageItems.add(new GapItem(8));
            pageItems.add(new EmptyItem(W, "!", err, true, "重试", "retry"));
            return;
        }
        if (list.isEmpty()) {
            pageItems.add(new GapItem(8));
            pageItems.add(new EmptyItem(W, "◇", "public".equals(S.mode) ? "该用户没有公开仓库" : "还没有仓库", false, null, null));
            return;
        }
        pageItems.add(new GapItem(6));
        for (int i = 0; i < list.size(); i++) {
            pageItems.add(new RepoRowItem(W, list.get(i), "repos", i));
            pageItems.add(new GapItem(7));
        }
    }

    /* ================= 登录页 ================= */

    boolean drawGate(Canvas c) {
        ensureGateItems();
        float top = G_TOP, bottom = G_BOTTOM;
        float max = Math.max(0, gateContentH - (bottom - top));
        if (scrollGate > max) scrollGate = max;
        if (scrollGate < 0) scrollGate = 0;
        c.save();
        c.clipRect(0, top, 400, bottom);
        c.translate(G_X, top - scrollGate);
        hitOx = G_X;
        hitOy = top - scrollGate;
        hitClipTop = top;
        hitClipBottom = bottom;
        float y = 0;
        for (Item it : gateItems) {
            if (it instanceof InputItem) {
                InputItem in = (InputItem) it;
                float l = ox + (hitOx + 0) * u;
                float t = oy + (hitOy + y) * u;
                float r = ox + (hitOx + it.w) * u;
                float b = oy + (hitOy + y + it.h) * u;
                lastEditL = l; lastEditT = t; lastEditR = r; lastEditB = b;
            }
            it.draw(c, y);
            y += it.h;
        }
        c.restore();
        return true;
    }

    void ensureGateItems() {
        if (!gateDirty && gateItems != null) return;
        gateDirty = false;
        gateItems = new ArrayList<>();
        int W = (int) G_W;
        boolean tok = !"public".equals(S.gate);
        gateItems.add(new LogoItem(W));
        gateItems.add(new GateTitle(W, "GitHub 手表端"));
        gateItems.add(new GateDesc(W, tok ? "粘贴 Token，读取通知、待办、贡献与动态。" : "输入用户名，查看公开动态、Star 与仓库。"));
        if (S.gateMsg != null && !S.gateMsg.isEmpty()) gateItems.add(new GateErr(W, S.gateMsg));
        gateItems.add(new GapItem(7));
        gateItems.add(new InputItem(W, tok));
        gateItems.add(new GapItem(8));
        gateItems.add(new ButtonItem(W, tok ? "连接 GitHub" : "只读进入", "connect", true, 0.86f));
        gateItems.add(new GapItem(7));
        gateItems.add(new DualButtonItem(W, tok ? "改用公开只读" : "改用 Token 登录", "gateswitch", "看演示数据", "demo"));
        gateItems.add(new GapItem(7));
        gateItems.add(new ButtonItem(W, "蓝奏云备用下载 · 提取码 " + Updater.LANZOU_FOLDER_PWD, "lanzou", false, 0.92f));
        gateItems.add(new GapItem(7));
        gateItems.add(new ButtonItem(W, "官网 · 在线下载页 ↗", "site", false, 0.92f));
        gateItems.add(new GapItem(5));
        gateItems.add(new TipItem(W, tok ? "Token 只保存在手表本机" : "匿名配额 60 次/小时，仅公开数据", 1));
        float sum = 0;
        for (Item it : gateItems) sum += it.h;
        gateContentH = sum;
    }

    /* ================= 浮层 ================= */

    public void openNotif(int i) {
        if (i < 0 || i >= S.data.notifs.size()) return;
        sheetKind = 1; sheetI = i; sheetKey = ""; sheetScroll = 0; sheetDirty = true; sheetActions.clear();
        sheetScroll = 0;
        invalidate();
    }

    public void openTask(String key, int i) {
        List<Models.Task> list = S.data.tasks(key);
        if (i < 0 || i >= list.size()) return;
        sheetKind = 2; sheetI = i; sheetKey = key; sheetScroll = 0; sheetDirty = true;
        Models.Task t = list.get(i);
        if ("token".equals(S.mode) && !t.bodyLoaded && !t.bodyLoading) {
            t.bodyLoading = true;
            bodyKey = key;
            bodyIndex = i;
            if (host != null) host.loadBody(key, i);
            sheetDirty = true;
        }
        invalidate();
    }

    public void openRepo(String src, int i) {
        List<Models.Repo> list = "starred".equals(src) ? S.data.starred : S.data.repos;
        if (i < 0 || i >= list.size()) return;
        sheetKind = 3; sheetI = i; sheetKey = src; sheetScroll = 0; sheetDirty = true;
        invalidate();
    }

    /** 打开官网弹窗（复制链接 / 打开浏览器 / 取消） */
    public void openSite() {
        sheetKind = 4; sheetI = -1; sheetKey = ""; sheetScroll = 0;
        invalidate();
    }

    /** 自动检测到新版本：弹出「立即更新 / 取消」询问框（有其他浮层时等其关闭后再弹） */
    public void showUpdateAvailable() {
        if (sheetKind == 0 || sheetKind == 5 || sheetKind == 6) openUpdateAvailable();
        else pendingPrompt = 1;
    }

    /** 更新包下载完成：弹出「直接安装 / 保存安装包」询问框 */
    public void showUpdateReady() {
        if (sheetKind == 0 || sheetKind == 5 || sheetKind == 6) openUpdateReady();
        else pendingPrompt = 2;
    }

    public void openUpdateAvailable() {
        pendingPrompt = 0;
        sheetKind = 5; sheetI = -1; sheetKey = ""; sheetScroll = 0;
        invalidate();
    }

    public void openUpdateReady() {
        pendingPrompt = 0;
        sheetKind = 6; sheetI = -1; sheetKey = ""; sheetScroll = 0;
        invalidate();
    }

    public void closeSheet() {
        sheetKind = 0; sheetI = -1; sheetKey = "";
        invalidate();
        int p = pendingPrompt;
        if (p != 0) {
            pendingPrompt = 0;
            if (p == 1 && "available".equals(S.updState)) openUpdateAvailable();
            else if (p == 2 && "ready".equals(S.updState)) openUpdateReady();
        }
    }

    public boolean isSheetOpen() { return sheetKind != 0; }

    public void onBodyLoaded(String key, int i) {
        if (sheetKind == 2 && key.equals(sheetKey) && i == sheetI) {
            sheetDirty = true;
            invalidate();
        }
    }

    void drawSheet(Canvas c) {
        hitClipTop = -9999;
        hitClipBottom = 99999;
        c.drawRect(0, 0, 400, 400, fillPaint(0xB8070A0E));
        if (sheetKind == 4) {
            drawSitePopup(c);
            return;
        }
        if (sheetKind == 5) {
            drawUpdateAvailablePopup(c);
            return;
        }
        if (sheetKind == 6) {
            drawUpdateReadyPopup(c);
            return;
        }
        // 拦截落在浮层上的点击，避免穿透到后面的页面
        addHit(0, 0, 400, 400, "");
        RectF panel = new RectF(26, 40, 374, 360);
        c.drawRoundRect(panel, 32, 32, fillPaint(0xFF0D131B));
        c.drawRoundRect(panel, 32, 32, strokePaint(C_LINE2, 1f));

        // 关闭按钮
        float bx = 200, by = 70;
        c.drawCircle(bx, by, 13, fillPaint(0x14FFFFFF));
        c.drawCircle(bx, by, 13, strokePaint(C_LINE, 1f));
        Paint xp = strokePaint(C_DIM, 1.8f);
        c.drawLine(bx - 4.5f, by - 4.5f, bx + 4.5f, by + 4.5f, xp);
        c.drawLine(bx + 4.5f, by - 4.5f, bx - 4.5f, by + 4.5f, xp);
        addHit(bx - 17, by - 17, 34, 34, "closesheet");

        ensureSheetItems();
        float top = S_TOP, bottom = S_BOTTOM;
        float max = Math.max(0, sheetContentH - (bottom - top));
        if (sheetScroll < 0) sheetScroll = 0;
        if (sheetScroll > max) sheetScroll = max;
        c.save();
        c.clipRect(30, top, 370, bottom);
        c.translate(S_X, top - sheetScroll);
        hitOx = S_X;
        hitOy = top - sheetScroll;
        hitClipTop = top;
        hitClipBottom = bottom;
        float y = 0;
        for (Item it : sheetItems) {
            it.draw(c, y);
            y += it.h;
        }
        c.restore();

        // 底部固定按钮区
        hitClipTop = -9999;
        hitClipBottom = 99999;
        if (!sheetActions.isEmpty()) {
            float bx0 = S_X, btnY = 296, bh = 36;
            c.drawLine(S_X, 292, S_X + S_W, 292, strokePaint(C_LINE, 1f));
            if (sheetActions.size() == 1) {
                SheetAction a = sheetActions.get(0);
                drawSheetButton(c, bx0 + S_W * 0.04f, btnY, S_W * 0.92f, bh, a);
            } else {
                float bw = (S_W - 8) / 2f;
                drawSheetButton(c, bx0, btnY, bw, bh, sheetActions.get(0));
                drawSheetButton(c, bx0 + bw + 8, btnY, bw, bh, sheetActions.get(1));
            }
        }
    }

    /** 官网弹窗：显示链接，三个按钮「复制链接 / 打开浏览器 / 取消」纵向排列，保证小圆屏上文字完整显示 */
    void drawSitePopup(Canvas c) {
        // 拦截落在遮罩上的点击，避免穿透到后面的页面
        addHit(0, 0, 400, 400, "");
        RectF panel = new RectF(36, 44, 364, 356);
        c.drawRoundRect(panel, 30, 30, fillPaint(0xFF0D131B));
        c.drawRoundRect(panel, 30, 30, strokePaint(C_LINE2, 1f));

        // 标题与说明
        ctext(c, "GitHub 手表端官网", 200, 84, 17f, C_TEXT, true);
        ctext(c, "在线安装页 · 可复制链接或浏览器打开", 200, 108, 11.5f, C_DIM, false);

        // 链接展示框（自动换行、完整显示）
        float boxX = 62, boxY = 122, boxW = 276, boxH = 52;
        rr(c, boxX, boxY, boxW, boxH, 14, fillPaint(0xFF090D13));
        rr(c, boxX, boxY, boxW, boxH, 14, strokePaint(C_LINE, 1f));
        Txt urlTxt = new Txt(Updater.SITE_URL, 10.5f, RGB_BLUE, false, 3, (int) (boxW - 24), 1);
        float ty = boxY + (boxH - urlTxt.h()) / 2f;
        urlTxt.drawCentered(c, 200, ty);

        // 三个按钮：纵向等宽排列，宽度足够，不会截断
        float bw = 256, bx = (400 - bw) / 2f, bh = 40, gap = 8;
        float y1 = 186;
        drawSiteBtn(c, bx, y1, bw, bh, "复制链接", "sitecopy", true);
        drawSiteBtn(c, bx, y1 + bh + gap, bw, bh, "打开浏览器", "siteopen", false);
        drawSiteBtn(c, bx, y1 + (bh + gap) * 2, bw, bh, "取消", "closesheet", false);
    }

    static String sizeSuffix(long size) {
        if (size <= 0) return "";
        long kb = Math.max(1, Math.round(size / 1024.0));
        return " · " + kb + " KB";
    }

    /** 发现新版本弹窗：自动检测到新版本时询问用户「立即更新 / 取消」 */
    void drawUpdateAvailablePopup(Canvas c) {
        addHit(0, 0, 400, 400, "");
        RectF panel = new RectF(36, 44, 364, 356);
        c.drawRoundRect(panel, 30, 30, fillPaint(0xFF0D131B));
        c.drawRoundRect(panel, 30, 30, strokePaint(C_LINE2, 1f));

        ctext(c, "发现新版本 " + S.updTag, 200, 88, 17f, C_TEXT, true);
        ctext(c, "当前 v" + S.appVersion + sizeSuffix(S.updSize), 200, 114, 11.5f, C_DIM, false);
        ctext(c, "下载完成后可选择直接安装或保存", 200, 142, 12f, C_DIM, false);

        // 两个按钮纵向等宽排列，字号与宽度足够，任何屏幕都不会被裁剪
        float bw = 256, bx = (400 - bw) / 2f, bh = 44, gap = 14;
        float y1 = 186;
        drawSiteBtn(c, bx, y1, bw, bh, "立即更新", "updDownload", true);
        drawSiteBtn(c, bx, y1 + bh + gap, bw, bh, "取消", "updCancel", false);
    }

    /** 下载完成弹窗：询问用户「直接安装」还是「保存安装包」 */
    void drawUpdateReadyPopup(Canvas c) {
        addHit(0, 0, 400, 400, "");
        RectF panel = new RectF(36, 44, 364, 356);
        c.drawRoundRect(panel, 30, 30, fillPaint(0xFF0D131B));
        c.drawRoundRect(panel, 30, 30, strokePaint(C_LINE2, 1f));

        ctext(c, "新版本 " + S.updTag + " 已下载", 200, 82, 16.5f, C_TEXT, true);
        ctext(c, "安装包已通过校验" + sizeSuffix(S.updSize), 200, 108, 11.5f, RGB_GREEN_L, false);
        ctext(c, "请选择直接安装或保存安装包", 200, 134, 12f, C_DIM, false);

        // 三个按钮纵向等宽排列，保证「保存安装包」等文字完整显示
        float bw = 256, bx = (400 - bw) / 2f, bh = 42, gap = 10;
        float y1 = 160;
        drawSiteBtn(c, bx, y1, bw, bh, "直接安装", "installUpdate", true);
        drawSiteBtn(c, bx, y1 + bh + gap, bw, bh, "保存安装包", "saveUpdate", false);
        drawSiteBtn(c, bx, y1 + (bh + gap) * 2, bw, bh, "取消", "closesheet", false);
    }

    void drawSiteBtn(Canvas c, float x, float y, float w, float h, String label, String action, boolean primary) {
        if (primary) {
            rr(c, x, y, w, h, h / 2f, fillPaint(0xFF238636));
            rr(c, x, y, w, h, h / 2f, strokePaint(0x3DFFFFFF, 1f));
            ctext(c, label, x + w / 2f, y + h / 2f, 15.5f, 0xFFFFFFFF, true);
        } else {
            rr(c, x, y, w, h, h / 2f, fillPaint(0x12FFFFFF));
            rr(c, x, y, w, h, h / 2f, strokePaint(C_LINE2, 1f));
            ctext(c, label, x + w / 2f, y + h / 2f, 15f, C_TEXT, false);
        }
        addHit(x, y, w, h, action);
    }

    void drawSheetButton(Canvas c, float x, float y, float w, float h, SheetAction a) {
        if (a.primary) {
            rr(c, x, y, w, h, h / 2f, fillPaint(0xFF238636));
            rr(c, x, y, w, h, h / 2f, strokePaint(0x3DFFFFFF, 1f));
            ctext(c, a.label, x + w / 2f, y + h / 2f, 14.5f, 0xFFFFFFFF, true);
        } else {
            rr(c, x, y, w, h, h / 2f, fillPaint(0x12FFFFFF));
            rr(c, x, y, w, h, h / 2f, strokePaint(C_LINE2, 1f));
            ctext(c, a.label, x + w / 2f, y + h / 2f, 13.5f, C_TEXT, false);
        }
        addHit(x, y, w, h, a.action);
    }

    void ensureSheetItems() {
        if (!sheetDirty && sheetItems != null) return;
        sheetDirty = false;
        sheetItems = new ArrayList<>();
        sheetContentH = 0;
        int W = (int) S_W;
        sheetActions.clear();
        if (sheetKind == 1) {
            if (sheetI < 0 || sheetI >= S.data.notifs.size()) { sheetKind = 0; return; }
            Models.Notif n = S.data.notifs.get(sheetI);
            sheetItems.add(new SheetTopItem(W, badgeLabel(n.type), badgeBg(n.type), badgeFg(n.type), n.repo));
            sheetItems.add(new SheetTitleItem(W, n.title));
            sheetItems.add(new SheetSubItem(W, reasonLabel(n.reason), reasonColor(n.reason), timeAgo(n.time)));
            sheetItems.add(new GapItem(2));
            if (n.unread) {
                sheetActions.add(new SheetAction("标为已读", "read:" + sheetI, true));
                sheetActions.add(new SheetAction("在 GitHub 打开", "open:" + n.url, false));
            } else {
                sheetActions.add(new SheetAction("在 GitHub 打开 ↗", "open:" + n.url, true));
            }
        } else if (sheetKind == 2) {
            List<Models.Task> list = S.data.tasks(sheetKey);
            if (sheetI < 0 || sheetI >= list.size()) { sheetKind = 0; return; }
            Models.Task t = list.get(sheetI);
            sheetItems.add(new SheetTopItem(W, t.isPR ? "PR" : "IS",
                    badgeBg(t.isPR ? "PullRequest" : "Issue"), badgeFg(t.isPR ? "PullRequest" : "Issue"),
                    t.repo + " #" + t.number));
            sheetItems.add(new SheetTitleItem(W, t.title));
            String left = t.labels.isEmpty() ? "" : t.labels.get(0);
            String info = (t.comments > 0 ? t.comments + " 条评论 · " : "") + timeAgo(t.time);
            sheetItems.add(new SheetSubItem(W, left, RGB_GRAY, info));
            sheetItems.add(new GapItem(2));
            if (t.bodyLoading && !t.bodyLoaded) {
                sheetItems.add(new BodyItem(W, "正在读取正文…", true));
            } else if (t.bodyLoaded && t.body != null && !t.body.isEmpty()) {
                sheetItems.add(new BodyItem(W, t.body, false));
            }
            sheetActions.add(new SheetAction("在 GitHub 打开 ↗", "open:" + t.url, true));
        } else if (sheetKind == 3) {
            List<Models.Repo> list = "starred".equals(sheetKey) ? S.data.starred : S.data.repos;
            if (sheetI < 0 || sheetI >= list.size()) { sheetKind = 0; return; }
            Models.Repo r = list.get(sheetI);
            sheetItems.add(new SheetTopItem(W, null, 0, 0, r.full + (r.priv ? "  ·  私有" : "")));
            sheetItems.add(new SheetTitleItem(W, r.desc.isEmpty() ? "暂无描述" : r.desc));
            sheetItems.add(new SheetSubItem(W, r.lang, langColor(r.lang), "★ " + compact(r.stars) + " · " + timeAgo(r.pushed) + "推送"));
            sheetItems.add(new GapItem(2));
            String extra = "开放 Issue " + r.issues + (r.priv ? "  ·  私有仓库" : "");
            sheetItems.add(new BodyItem(W, extra, false, true));
            sheetActions.add(new SheetAction("在 GitHub 打开 ↗", "open:" + r.url, true));
        }
        float sum = 0;
        for (Item it : sheetItems) sum += it.h;
        sheetContentH = sum + 10;
    }

    void drawToast(Canvas c, long now) {
        float left = (toastUntil - now) / 1600f;
        int a = (int) (255 * Math.max(0f, Math.min(1f, left * 2.5f)));
        String s = toastMsg;
        float tw = strW(s, 14.5f, false) + 30;
        float x = 200 - tw / 2f, y = 306;
        c.drawRoundRect(new RectF(x, y, x + tw, y + 32), 16, 16, fillPaint(withAlpha(0x1B2430, Math.min(255, a + 20))));
        c.drawRoundRect(new RectF(x, y, x + tw, y + 32), 16, 16, strokePaint(withAlpha(0xFFFFFF, a / 4), 1f));
        ctext(c, s, 200, y + 16, 14.5f, withAlpha(0xE6EDF3, a), false);
    }

    /* ================= 触摸 / 滚动 ================= */

    float curScroll() {
        if (sheetKind != 0) return sheetScroll;
        if (S.mode == null) return scrollGate;
        return scrollPage;
    }

    float curMax() {
        if (sheetKind != 0) return Math.max(0, sheetContentH - (S_BOTTOM - S_TOP));
        if (S.mode == null) return Math.max(0, gateContentH - (G_BOTTOM - G_TOP));
        return Math.max(0, pageContentH - (V_BOTTOM - V_TOP));
    }

    void setScroll(float v) {
        float m = curMax();
        if (v < 0) v = 0;
        if (v > m) v = m;
        if (sheetKind != 0) sheetScroll = v;
        else if (S.mode == null) scrollGate = v;
        else scrollPage = v;
    }

    void scrollBy(float dy) {
        setScroll(curScroll() + dy);
        invalidate();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        float ux = toUx(e.getX()), uy = toUy(e.getY());
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            downX = ux; downY = uy; lastY = uy;
            moved = false; horizontal = false;
            downTime = SystemClock.uptimeMillis();
            pressed = hitAt(ux, uy);
            if (scroller != null) scroller.abortAnimation();
            if (vt == null) vt = VelocityTracker.obtain();
            vt.addMovement(e);
            return true;
        } else if (action == MotionEvent.ACTION_MOVE) {
            float dy = uy - lastY;
            float dx = ux - downX;
            if (!horizontal && !moved && Math.abs(dx) > 10 && Math.abs(dx) > Math.abs(uy - downY) * 1.3) {
                horizontal = true;
            }
            if (!horizontal && Math.abs(dy) > 0.4) {
                moved = true;
                pressed = null;
                scrollBy(-dy);
                lastY = uy;
            }
            if (vt == null) vt = VelocityTracker.obtain();
            vt.addMovement(e);
            return true;
        } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            float dx = ux - downX, dy = uy - downY;
            long dur = SystemClock.uptimeMillis() - downTime;
            boolean wasPressed = pressed != null;
            Hit hit = pressed;
            pressed = null;
            float vy = 0;
            if (vt != null) {
                vt.addMovement(e);
                vt.computeCurrentVelocity(1000);
                vy = vt.getYVelocity();
                vt.recycle();
                vt = null;
            }
            if (sheetKind != 0) {
                if (Math.abs(dx) > 40 || dy > 34) { closeSheet(); return true; }
                if (!moved && !horizontal) {
                    if (hit != null && hit.action != null && !hit.action.isEmpty()) {
                        handleAction(hit.action);
                        return true;
                    }
                    if (ux < 34 || ux > 366 || uy < 50 || uy > 350) { closeSheet(); return true; }
                    return true;
                }
                if (moved && Math.abs(vy) > 260 && action == MotionEvent.ACTION_UP) fling(-vy / u);
                return true;
            }
            if (!moved && !horizontal && wasPressed && hit != null && dur < 650) {
                handleAction(hit.action);
                return true;
            }
            if (horizontal && Math.abs(dx) > 34 && Math.abs(dx) > Math.abs(dy) * 1.2 && S.mode != null) {
                changePage(dx < 0 ? 1 : -1);
                return true;
            }
            if (moved && Math.abs(vy) > 260 && action == MotionEvent.ACTION_UP) fling(-vy / u);
            return true;
        }
        return super.onTouchEvent(e);
    }

    void fling(float velUnits) {
        float max = curMax();
        if (max <= 0) return;
        scrollTarget = sheetKind != 0 ? T_SHEET : (S.mode == null ? T_GATE : T_PAGE);
        scroller.fling(0, Math.round(curScroll()), 0, Math.round(velUnits), 0, 0, 0, Math.round(max));
        postInvalidateOnAnimation();
    }

    @Override
    public void computeScroll() {
        if (scroller != null && scroller.computeScrollOffset()) {
            if (scrollTarget == T_SHEET) {
                if (sheetKind != 0) sheetScroll = clampF(scroller.getCurrY(), 0, curMax());
            } else if (scrollTarget == T_GATE) {
                if (S.mode == null) scrollGate = clampF(scroller.getCurrY(), 0, curMax());
            } else {
                if (S.mode != null) scrollPage = clampF(scroller.getCurrY(), 0, curMax());
            }
            postInvalidateOnAnimation();
        }
    }

    static float clampF(float v, float a, float b) {
        return v < a ? a : (v > b ? b : v);
    }

    /**
     * 旋转表冠滚动（表冠滑动）：delta > 0 表示向下转、内容向下滚动；返回是否已消费。
     * 输入框（Token 输入）显示时只消费不滚动，避免误操作。
     */
    public boolean onRotary(float delta) {
        if (delta == 0) return false;
        if (lastEditVisible) return true;
        if (scroller != null) scroller.abortAnimation();
        scrollBy(delta * 44f);
        return true;
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.getAction() == MotionEvent.ACTION_SCROLL) {
            float d = e.getAxisValue(MotionEvent.AXIS_SCROLL);
            if (d == 0) d = e.getAxisValue(MotionEvent.AXIS_RELATIVE_X);
            if (d != 0 && onRotary(d)) return true;
        }
        return super.onGenericMotionEvent(e);
    }

    public void changePage(int dir) {
        int n = 6;
        int p = ((S.page + dir) % n + n) % n;
        if (p == S.page) return;
        S.page = p;
        scrollPage = 0;
        pageDirty = true;
        closeSheetQuiet();
        animDir = dir;
        animStart = SystemClock.uptimeMillis();
        invalidate();
    }

    public void gotoPage(int p) {
        int n = 6;
        p = ((p % n) + n) % n;
        if (p == S.page) return;
        changePage(p > S.page ? 1 : -1);
        // changePage 只走一步，这里直接定位
        if (S.page != p && Math.abs(p - S.page) > 1) {
            S.page = p;
            scrollPage = 0;
            pageDirty = true;
            invalidate();
        }
    }

    void closeSheetQuiet() {
        sheetKind = 0; sheetI = -1; sheetKey = "";
    }

    /** 返回键：关浮层 → 回概览；返回 false 表示交给系统 */
    public boolean handleBack() {
        if (sheetKind != 0) { closeSheet(); return true; }
        if (S.mode != null && S.page != 0) { S.page = 0; scrollPage = 0; pageDirty = true; animDir = -1; animStart = SystemClock.uptimeMillis(); invalidate(); return true; }
        return false;
    }

    /* ================= 动作分发 ================= */

    void handleAction(String action) {
        if (action == null) return;
        try {
            if (action.startsWith("goto:")) {
                gotoPage(Integer.parseInt(action.substring(5)));
            } else if (action.startsWith("tasktab:")) {
                int to = Integer.parseInt(action.substring(8));
                int d = to > S.tabTask ? 1 : -1;
                S.tabTask = to;
                scrollPage = 0;
                pageDirty = true;
                animDir = d; animStart = SystemClock.uptimeMillis();
                invalidate();
            } else if (action.startsWith("extab:")) {
                S.tabExplore = Integer.parseInt(action.substring(6));
                scrollPage = 0;
                pageDirty = true;
                animDir = 1; animStart = SystemClock.uptimeMillis();
                invalidate();
            } else if (action.startsWith("notif:")) {
                openNotif(Integer.parseInt(action.substring(6)));
            } else if (action.startsWith("task:")) {
                String[] p = action.split(":");
                if (p.length >= 3) openTask(p[1], Integer.parseInt(p[2]));
            } else if (action.startsWith("repo:")) {
                String[] p = action.split(":");
                if (p.length >= 3) openRepo(p[1], Integer.parseInt(p[2]));
            } else if (action.startsWith("read:")) {
                if (host != null) host.markRead(Integer.parseInt(action.substring(5)));
            } else if ("readall".equals(action)) {
                if (host != null) host.markAllRead();
            } else if ("closesheet".equals(action)) {
                closeSheet();
            } else if ("refresh".equals(action)) {
                if ("demo".equals(S.mode)) showToast("演示数据");
                else if (host != null) host.refresh();
            } else if ("demo".equals(action)) {
                if (host != null) host.setDemo();
            } else if ("connect".equals(action)) {
                if (host != null) host.connect();
            } else if ("gateswitch".equals(action)) {
                if (host != null) host.gateSwitch();
            } else if ("toLogin".equals(action)) {
                if (host != null) host.goTokenGate();
            } else if ("retry".equals(action)) {
                if (host != null) host.refresh();
            } else if (action.startsWith("open:")) {
                if (host != null) host.openUrl(action.substring(5));
            } else if ("checkUpdate".equals(action)) {
                if (host != null) host.checkUpdate(true);
            } else if ("installUpdate".equals(action)) {
                if (sheetKind == 6) closeSheet();
                if (host != null) host.installUpdate();
            } else if ("updDownload".equals(action)) {
                closeSheet();
                if (host != null) host.confirmUpdate();
            } else if ("updCancel".equals(action)) {
                closeSheet();
                if (host != null) host.cancelUpdate();
            } else if ("saveUpdate".equals(action)) {
                closeSheet();
                if (host != null) host.saveUpdateApk();
            } else if ("lanzou".equals(action)) {
                if (host != null) host.openLanzou();
            } else if ("site".equals(action)) {
                openSite();
            } else if ("sitecopy".equals(action)) {
                closeSheet();
                if (host != null) host.copyLink(Updater.SITE_URL);
            } else if ("siteopen".equals(action)) {
                closeSheet();
                if (host != null) host.openUrl(Updater.SITE_URL);
            }
        } catch (Exception ignored) {
        }
    }

    /* ============================================================
       内容块
       ============================================================ */

    abstract class Item {
        final int w;
        float h;
        Item(int w) { this.w = w; }
        abstract void draw(Canvas c, float y);
        void hit(float lx, float ly, float hw, float hh, String action) {
            addHit(hitOx + lx, hitOy + ly, hw, hh, action);
        }
    }

    class GapItem extends Item {
        GapItem(float gap) { super(0); h = gap; }
        void draw(Canvas c, float y) { }
    }

    class HeaderItem extends Item {
        String title, meta;
        Txt tTitle, tMeta;
        HeaderItem(int w, String title, String meta) {
            super(w);
            this.title = title; this.meta = meta == null ? "" : meta;
            tTitle = new Txt(title, 22, C_TEXT, true, 1, w - 92, 0);
            if (!this.meta.isEmpty()) tMeta = new Txt(this.meta, 13.5f, C_DIM, false, 1, 88, 2);
            h = 38;
        }
        void draw(Canvas c, float y) {
            tTitle.draw(c, 0, y + 1);
            if (tMeta != null) tMeta.draw(c, w - 88, y + 8);
        }
    }

    class NoticeItem extends Item {
        Txt t;
        NoticeItem(int w, String s) {
            super(w);
            t = new Txt(s, 14.5f, 0xFFFFD88A, false, 3, w - 24, 1);
            h = t.h() + 16;
        }
        void draw(Canvas c, float y) {
            rr(c, 0, y, w, h, 12, fillPaint(0x16E3B341));
            rr(c, 0, y, w, h, 12, strokePaint(0x3DE3B341, 1f));
            t.drawCentered(c, w / 2f, y + 8);
        }
    }

    class EmptyItem extends Item {
        String glyph, btn, action;
        boolean warn;
        Txt text;
        EmptyItem(int w, String glyph, String text, boolean warn, String btn, String action) {
            super(w);
            this.glyph = glyph; this.warn = warn; this.btn = btn; this.action = action;
            this.text = new Txt(text, 15.5f, C_DIM, false, 3, w - 24, 1);
            h = 40 + 6 + this.text.h() + (btn != null ? 12 + 34 : 0) + 8;
        }
        void draw(Canvas c, float y) {
            float cx = w / 2f;
            c.drawCircle(cx, y + 18, 15, strokePaint(warn ? withAlpha(RGB_YELLOW, 0x80) : 0x336E7885, 1.8f));
            ctext(c, glyph, cx, y + 18, 14, warn ? RGB_YELLOW : C_FAINT, true);
            text.drawCentered(c, cx, y + 42);
            if (btn != null) {
                float bw = 150, bx = cx - bw / 2f, by = y + 42 + text.h() + 12;
                rr(c, bx, by, bw, 32, 16, fillPaint(0xFF238636));
                ctext(c, btn, cx, by + 16, 14.5f, 0xFFFFFFFF, true);
                hit(bx, by, bw, 32, action);
            }
        }
    }

    class ButtonItem extends Item {
        String label, action;
        boolean primary;
        float frac;
        ButtonItem(int w, String label, String action, boolean primary, float frac) {
            super(w);
            this.label = label; this.action = action; this.primary = primary; this.frac = frac;
            h = 36;
        }
        void draw(Canvas c, float y) {
            float bw = w * frac, bx = (w - bw) / 2f;
            if (primary) {
                rr(c, bx, y, bw, 36, 18, fillPaint(0xFF238636));
                rr(c, bx, y, bw, 36, 18, strokePaint(0x3DFFFFFF, 1f));
                ctext(c, label, w / 2f, y + 18, 15, 0xFFFFFFFF, true);
            } else {
                rr(c, bx, y, bw, 36, 18, fillPaint(0x12FFFFFF));
                rr(c, bx, y, bw, 36, 18, strokePaint(C_LINE2, 1f));
                ctext(c, label, w / 2f, y + 18, 14, C_TEXT, false);
            }
            hit(bx, y, bw, 36, action);
        }
    }

    class DualButtonItem extends Item {
        String l1, a1, l2, a2;
        DualButtonItem(int w, String l1, String a1, String l2, String a2) {
            super(w);
            this.l1 = l1; this.a1 = a1; this.l2 = l2; this.a2 = a2;
            h = 30;
        }
        void draw(Canvas c, float y) {
            float bw = (w - 8) / 2f;
            drawOne(c, y, 0, bw, l1, a1);
            drawOne(c, y, bw + 8, bw, l2, a2);
        }
        void drawOne(Canvas c, float y, float x, float bw, String label, String action) {
            rr(c, x, y, bw, 30, 15, fillPaint(0x12FFFFFF));
            rr(c, x, y, bw, 30, 15, strokePaint(C_LINE, 1f));
            ctext(c, label, x + bw / 2f, y + 15, 13, C_DIM, false);
            hit(x, y, bw, 30, action);
        }
    }

    class TipItem extends Item {
        Txt t;
        TipItem(int w, String s, int align) {
            super(w);
            t = new Txt(s, 12f, C_FAINT, false, 2, w, align);
            h = t.h() + 4;
        }
        void draw(Canvas c, float y) {
            if (t.align == 1) t.drawCentered(c, w / 2f, y + 1);
            else t.draw(c, 0, y + 1);
        }
    }

    class LogoItem extends Item {
        LogoItem(int w) { super(w); h = 38; }
        void draw(Canvas c, float y) {
            float cx = w / 2f, cy = y + 19;
            c.drawCircle(cx, cy, 15, strokePaint(RGB_GREEN, 2.6f));
            c.drawArc(new RectF(cx - 15, cy - 15, cx + 15, cy + 15), 200, 140, false, strokePaint(RGB_GREEN_L, 2.6f));
            Paint hp = strokePaint(C_TEXT, 2f);
            c.drawLine(cx, cy, cx, cy - 7.5f, hp);
            c.drawLine(cx, cy, cx + 6f, cy + 3.2f, hp);
            c.drawCircle(cx, cy, 1.9f, fillPaint(C_TEXT));
        }
    }

    class GateTitle extends Item {
        Txt t;
        GateTitle(int w, String s) {
            super(w);
            t = new Txt(s, 22, C_TEXT, true, 1, w, 1);
            h = 30;
        }
        void draw(Canvas c, float y) { t.drawCentered(c, w / 2f, y + 3); }
    }

    class GateDesc extends Item {
        Txt t;
        GateDesc(int w, String s) {
            super(w);
            t = new Txt(s, 13.5f, C_DIM, false, 2, w - 8, 1);
            h = t.h() + 4;
        }
        void draw(Canvas c, float y) { t.drawCentered(c, w / 2f, y + 2); }
    }

    class GateErr extends Item {
        Txt t;
        GateErr(int w, String s) {
            super(w);
            t = new Txt(s, 13f, 0xFFFF7B72, false, 2, w - 16, 1);
            h = t.h() + 14;
        }
        void draw(Canvas c, float y) {
            rr(c, 0, y + 2, w, h - 4, 9, fillPaint(0x1FF85149));
            rr(c, 0, y + 2, w, h - 4, 9, strokePaint(0x33F85149, 1f));
            t.drawCentered(c, w / 2f, y + 9);
        }
    }

    class InputItem extends Item {
        boolean token;
        InputItem(int w, boolean token) {
            super(w);
            this.token = token;
            h = 38;
        }
        void draw(Canvas c, float y) {
            rr(c, 0, y, w, 38, 12, fillPaint(0xFF0F151D));
            rr(c, 0, y, w, 38, 12, strokePaint(C_LINE2, 1f));
            boolean empty = host == null || !host.hasInputText();
            if (empty) {
                String hint = token ? "ghp_… 或 github_pat_…" : "GitHub 用户名，如 torvalds";
                ltext(c, hint, 12, y + 19, 13.5f, 0xFF5A6470, false);
            }
        }
    }

    class SegItem extends Item {
        String[] labels;
        int selected;
        String prefix;
        float segW;
        SegItem(int w, String[] labels, int selected, String prefix) {
            super(w);
            this.labels = labels; this.selected = selected; this.prefix = prefix;
            segW = (w - 6f) / labels.length;
            h = 40;
        }
        void draw(Canvas c, float y) {
            rr(c, 0, y, w, 34, 17, fillPaint(0x0DFFFFFF));
            rr(c, 0, y, w, 34, 17, strokePaint(C_LINE, 1f));
            for (int i = 0; i < labels.length; i++) {
                float x = 3 + i * segW;
                float cx = x + segW / 2f;
                if (i == selected) {
                    rr(c, x, y + 3, segW - 3, 28, 14, fillPaint(withAlpha(RGB_GREEN, 0x30)));
                    rr(c, x, y + 3, segW - 3, 28, 14, strokePaint(withAlpha(RGB_GREEN, 0x66), 1f));
                    ctext(c, labels[i], cx - 1.5f, y + 17, 14, RGB_GREEN_L, true);
                } else {
                    ctext(c, labels[i], cx - 1.5f, y + 17, 14, C_DIM, false);
                }
                hit(x - 2, y, segW, 34, prefix + ":" + i);
            }
        }
    }

    class RingItem extends Item {
        int unread;
        RingItem(int w, int unread) { super(w); this.unread = unread; h = 142; }
        void draw(Canvas c, float y) {
            float cx = w / 2f, cy = y + 70, r = 54;
            Paint bg = strokePaint(0x16FFFFFF, 9f);
            c.drawCircle(cx, cy, r, bg);
            float frac;
            if (unread <= 0) frac = 0;
            else {
                int target = Math.max(10, (int) Math.ceil(unread / 10.0) * 10);
                frac = Math.min(1f, unread / (float) target);
                float sweep = Math.max(16f, 360f * frac);
                Paint fg = strokePaint(0xFFFFFFFF, 9f);
                SweepGradient sg = new SweepGradient(cx, cy,
                        new int[]{0xFF56D364, 0xFF3FB950, 0xFF2F81F7}, new float[]{0f, 0.55f, 1f});
                Matrix m = new Matrix();
                m.setRotate(-90, cx, cy);
                sg.setLocalMatrix(m);
                fg.setShader(sg);
                c.drawArc(new RectF(cx - r, cy - r, cx + r, cy + r), -90, sweep, false, fg);
            }
            ctext(c, String.valueOf(unread), cx, cy - 6, 44, C_TEXT, true);
            ctext(c, unread > 0 ? "未读通知" : "收件箱已清空", cx, cy + 26, 13, C_DIM, false);
            hit(0, y, w, h, "goto:1");
        }
    }

    class PillsItem extends Item {
        String[] values, labels;
        int[] colors;
        String[] actions;
        float pw;
        PillsItem(int w, String[] values, String[] labels, int[] colors, String[] actions) {
            super(w);
            this.values = values; this.labels = labels; this.colors = colors; this.actions = actions;
            pw = (w - 16f) / 3f;
            h = 62;
        }
        void draw(Canvas c, float y) {
            for (int i = 0; i < 3; i++) {
                float x = i * (pw + 8);
                if (i < 3 && x + pw > w) break;
                rr(c, x, y, pw, 60, 14, fillPaint(C_CARD));
                rr(c, x, y, pw, 60, 14, strokePaint(C_LINE, 1f));
                ctext(c, values[i], x + pw / 2f, y + 21, 21, colors[i], true);
                ctext(c, labels[i], x + pw / 2f, y + 44, 11.5f, C_DIM, false);
                if (actions != null && i < actions.length) hit(x, y, pw, 60, actions[i]);
            }
        }
    }

    class StatRowItem extends Item {
        String a, b, c2;
        StatRowItem(int w, String a, String b, String c2) {
            super(w);
            this.a = a; this.b = b; this.c2 = c2; h = 50;
        }
        void draw(Canvas c, float y) {
            float[] xs = {w * 0.17f, w * 0.5f, w * 0.83f};
            String[] vs = {a, b, c2};
            String[] ls = {"半年贡献", "连续天数", "最长连续"};
            for (int i = 0; i < 3; i++) {
                ctext(c, vs[i], xs[i], y + 18, 21, i == 1 ? RGB_GREEN_L : C_TEXT, true);
                ctext(c, ls[i], xs[i], y + 42, 11.5f, C_DIM, false);
            }
        }
    }

    class HeatItem extends Item {
        Models.Contrib contrib;
        float cell, gap = 2.4f;
        int n;
        HeatItem(int w, Models.Contrib contrib) {
            super(w);
            this.contrib = contrib;
            int days = contrib.days.size();
            n = Math.max(1, (days + 6) / 7);
            cell = (w - gap * (n - 1)) / n;
            h = cell * 7 + gap * 6 + 2;
        }
        int level(int v) {
            return v <= 0 ? 0 : v <= 3 ? 1 : v <= 6 ? 2 : v <= 9 ? 3 : 4;
        }
        int colorOf(int lv) {
            switch (lv) {
                case 0: return 0x17FFFFFF;
                case 1: return 0xFF0E4429;
                case 2: return 0xFF006D32;
                case 3: return 0xFF26A641;
                default: return 0xFF39D353;
            }
        }
        void draw(Canvas c, float y) {
            List<Models.Day> days = contrib.days;
            for (int i = 0; i < days.size(); i++) {
                int col = i / 7, row = i % 7;
                float x = col * (cell + gap);
                float yy = y + row * (cell + gap);
                rr(c, x, yy, cell, cell, 1.8f, fillPaint(colorOf(level(days.get(i).count))));
            }
        }
    }

    class LegendItem extends Item {
        LegendItem(int w) { super(w); h = 18; }
        void draw(Canvas c, float y) {
            float cy = y + 10;
            float total = 14 + 5 * 10 + 14;
            float x = w / 2f - total / 2f;
            ltext(c, "少", x, cy, 11.5f, C_FAINT, false);
            x += 15;
            for (int i = 0; i < 5; i++) {
                int col = i == 0 ? 0x17FFFFFF : i == 1 ? 0xFF0E4429 : i == 2 ? 0xFF006D32 : i == 3 ? 0xFF26A641 : 0xFF39D353;
                rr(c, x + i * 10, cy - 3.5f, 7, 7, 1.5f, fillPaint(col));
            }
            ltext(c, "多", x + 5 * 10 + 2, cy, 11.5f, C_FAINT, false);
        }
    }

    class WeekItem extends Item {
        Models.Contrib contrib;
        int weekSum, max;
        List<Models.Day> last7;
        WeekItem(int w, Models.Contrib contrib) {
            super(w);
            this.contrib = contrib;
            last7 = new ArrayList<>();
            int size = contrib.days.size();
            for (int i = Math.max(0, size - 7); i < size; i++) last7.add(contrib.days.get(i));
            weekSum = 0; max = 1;
            for (Models.Day d : last7) { weekSum += d.count; if (d.count > max) max = d.count; }
            h = 58;
        }
        void draw(Canvas c, float y) {
            ltext(c, "最近 7 天", 0, y + 9, 13, C_DIM, false);
            Txt right = new Txt("共 " + weekSum + " 次", 13, C_FAINT, false, 1, w, 2);
            right.draw(c, 0, y + 9 - 9);
            float top = y + 24, bh = 30, gap = 7;
            float bw = (w - gap * 6) / 7f;
            for (int i = 0; i < 7; i++) {
                int cnt = i < last7.size() ? last7.get(i).count : 0;
                float hh = Math.max(2f, cnt / (float) max * bh);
                float x = i * (bw + gap);
                rr(c, x, top + bh - hh, bw, hh, 2.5f, fillPaint(cnt > 0 ? RGB_GREEN : 0x16FFFFFF));
            }
        }
    }

    class NotifRowItem extends Item {
        Models.Notif n;
        int idx;
        Txt meta, title;
        float textX = 45, tw;

        NotifRowItem(int w, Models.Notif n, int idx) {
            super(w);
            this.n = n; this.idx = idx;
            tw = w - textX - 10;
            meta = new Txt(n.repo, 13f, C_DIM, false, 1, (int) (tw - (n.unread ? 12 : 0)), 0);
            title = new Txt(n.title, 17f, n.unread ? C_TEXT : C_DIM, n.unread, 2, (int) tw, 0);
            h = 10 + meta.h() + 2 + title.h() + 5 + 18 + 10;
        }

        void draw(Canvas c, float y) {
            rr(c, 0, y, w, h, 14, fillPaint(C_CARD));
            rr(c, 0, y, w, h, 14, strokePaint(C_LINE, 1f));
            // 徽标
            rr(c, 10, y + 11, 26, 22, 7, fillPaint(badgeBg(n.type)));
            ctext(c, badgeLabel(n.type), 23, y + 22, 10.5f, badgeFg(n.type), true);
            float ty = y + 9;
            meta.draw(c, textX, ty);
            title.draw(c, textX, ty + meta.h() + 2);
            float fy = ty + meta.h() + 2 + title.h() + 5;
            String chip = reasonLabel(n.reason);
            int cc = reasonColor(n.reason);
            float chipW = strW(chip, 12, false) + 13;
            rr(c, textX, fy, chipW, 18, 9, fillPaint(withAlpha(cc, 0x26)));
            ctext(c, chip, textX + chipW / 2f, fy + 9, 12, cc, false);
            ltext(c, timeAgo(n.time), textX + chipW + 6, fy + 9, 12.5f, C_FAINT, false);
            if (n.unread) c.drawCircle(w - 16, y + 18, 3.2f, fillPaint(RGB_GREEN_L));
            hit(0, y, w, h, "notif:" + idx);
        }
    }

    class TaskRowItem extends Item {
        Models.Task t;
        String key;
        int idx;
        Txt meta, title;
        float textX = 45, tw;

        TaskRowItem(int w, Models.Task t, String key, int idx) {
            super(w);
            this.t = t; this.key = key; this.idx = idx;
            tw = w - textX - 10;
            meta = new Txt(t.repo + " #" + t.number, 13f, C_DIM, false, 1, (int) tw, 0);
            title = new Txt(t.title, 17f, C_TEXT, false, 2, (int) tw, 0);
            h = 10 + meta.h() + 2 + title.h() + 5 + 16 + 10;
        }

        void draw(Canvas c, float y) {
            rr(c, 0, y, w, h, 14, fillPaint(C_CARD));
            rr(c, 0, y, w, h, 14, strokePaint(C_LINE, 1f));
            String type = t.isPR ? "PullRequest" : "Issue";
            rr(c, 10, y + 11, 26, 22, 7, fillPaint(badgeBg(type)));
            ctext(c, t.isPR ? "PR" : "IS", 23, y + 22, 10.5f, badgeFg(type), true);
            float ty = y + 9;
            meta.draw(c, textX, ty);
            title.draw(c, textX, ty + meta.h() + 2);
            float fy = ty + meta.h() + 2 + title.h() + 5;
            String foot = (t.comments > 0 ? t.comments + " 条评论 · " : "") + timeAgo(t.time);
            ltext(c, foot, textX, fy + 8, 12.5f, C_FAINT, false);
            hit(0, y, w, h, "task:" + key + ":" + idx);
        }
    }

    class EventRowItem extends Item {
        Models.Event e;
        Txt line1;
        EventRowItem(int w, Models.Event e) {
            super(w);
            this.e = e;
            String s = e.verb + (e.target.isEmpty() ? "" : " " + e.target);
            line1 = new Txt(s, 15.5f, C_TEXT, false, 2, w - 18, 0);
            h = 9 + line1.h() + 3 + 15 + 9;
        }
        void draw(Canvas c, float y) {
            c.drawCircle(4.5f, y + 9.5f, 3.2f, fillPaint(eventColor(e.color)));
            line1.draw(c, 17, y + 6);
            String sub = e.repo + (timeAgo(e.time).isEmpty() ? "" : " · " + timeAgo(e.time));
            ltext(c, sub, 17, y + 9 + line1.h() + 3 + 7, 12.5f, C_FAINT, false);
            c.drawLine(17, y + h - 0.5f, w, y + h - 0.5f, strokePaint(C_LINE, 1f));
            hit(0, y, w, h, "open:" + e.url);
        }
    }

    class RepoRowItem extends Item {
        Models.Repo r;
        String src;
        int idx;
        Txt meta, desc, pushed;

        RepoRowItem(int w, Models.Repo r, String src, int idx) {
            super(w);
            this.r = r; this.src = src; this.idx = idx;
            meta = new Txt(r.full + (r.priv ? "  ·  私有" : ""), 13.5f, C_DIM, false, 1, w - 20, 0);
            desc = new Txt(r.desc.isEmpty() ? "暂无描述" : r.desc, 15.5f, r.desc.isEmpty() ? C_DIM : C_TEXT, false, 2, w - 20, 0);
            pushed = new Txt(timeAgo(r.pushed), 12.5f, C_FAINT, false, 1, 58, 2);
            h = 10 + meta.h() + 2 + desc.h() + 6 + 16 + 10;
        }

        void draw(Canvas c, float y) {
            rr(c, 0, y, w, h, 14, fillPaint(C_CARD));
            rr(c, 0, y, w, h, 14, strokePaint(C_LINE, 1f));
            float ty = y + 10;
            meta.draw(c, 10, ty);
            desc.draw(c, 10, ty + meta.h() + 2);
            float fy = ty + meta.h() + 2 + desc.h() + 8;
            // 语言
            float x = 12;
            if (!r.lang.isEmpty()) {
                c.drawCircle(x, fy, 2.9f, fillPaint(langColor(r.lang)));
                ltext(c, r.lang, x + 6, fy, 12.5f, C_DIM, false);
                x += 6 + strW(r.lang, 12.5f, false) + 10;
            }
            ltext(c, "★ " + compact(r.stars), x, fy, 12.5f, C_DIM, false);
            pushed.draw(c, w - 10 - 58, fy - 9);
            hit(0, y, w, h, "repo:" + src + ":" + idx);
        }
    }

    /* ---------------- 浮层内容块 ---------------- */

    class SheetTopItem extends Item {
        String badge, kicker;
        int bg, fg;
        Txt k;
        float textX;
        SheetTopItem(int w, String badge, int bg, int fg, String kicker) {
            super(w);
            this.badge = badge; this.bg = bg; this.fg = fg; this.kicker = kicker == null ? "" : kicker;
            textX = badge == null ? 0 : 36;
            k = new Txt(this.kicker, 13.5f, C_DIM, false, 1, (int) (w - textX), 0);
            h = 30;
        }
        void draw(Canvas c, float y) {
            if (badge != null) {
                rr(c, 0, y + 2, 26, 22, 7, fillPaint(bg));
                ctext(c, badge, 13, y + 13, 10.5f, fg, true);
            }
            k.draw(c, textX, y + 3);
        }
    }

    class SheetTitleItem extends Item {
        Txt t;
        SheetTitleItem(int w, String s) {
            super(w);
            t = new Txt(s, 18.5f, C_TEXT, true, 4, w, 0);
            h = t.h() + 8;
        }
        void draw(Canvas c, float y) { t.draw(c, 0, y + 2); }
    }

    class SheetSubItem extends Item {
        String left, info;
        int color;
        SheetSubItem(int w, String left, int color, String info) {
            super(w);
            this.left = left == null ? "" : left;
            this.color = color;
            this.info = info == null ? "" : info;
            h = 24;
        }
        void draw(Canvas c, float y) {
            float x = 0;
            if (!left.isEmpty()) {
                float cw = strW(left, 12, false) + 14;
                int lum = ((color >> 16) & 0xFF) * 299 / 1000 + ((color >> 8) & 0xFF) * 587 / 1000 + (color & 0xFF) * 114 / 1000;
                int fg = lum < 110 ? 0xFFD5DEE8 : color;
                rr(c, 0, y + 3, cw, 19, 9.5f, fillPaint(withAlpha(lum < 110 ? 0x8B949E : color, 0x2E)));
                ctext(c, left, cw / 2f, y + 12.5f, 12, fg, false);
                x = cw + 7;
            }
            ltext(c, info, x, y + 12.5f, 12.5f, C_FAINT, false);
        }
    }

    class BodyItem extends Item {
        Txt t;
        BodyItem(int w, String s, boolean loading) {
            this(w, s, loading, false);
        }
        BodyItem(int w, String s, boolean dim, boolean plain) {
            super(w);
            String txt = s == null ? "" : s;
            if (txt.length() > 900) txt = txt.substring(0, 900) + "…";
            t = new Txt(txt, 14, dim ? C_DIM : 0xFFB8C2CC, false, 12, w, 0);
            h = t.h() + 10;
        }
        void draw(Canvas c, float y) { t.draw(c, 0, y + 4); }
    }

    /* ---------------- 自动更新内容块 ---------------- */

    class UpdateCardItem extends Item {
        String state, tag;
        int progress;
        Txt title, sub;

        UpdateCardItem(int w, String state, String tag, int progress) {
            super(w);
            this.state = state == null ? "downloading" : state;
            this.tag = tag == null ? "" : tag;
            this.progress = Math.max(0, Math.min(100, progress));
            boolean ready = "ready".equals(this.state);
            int tw = ready ? w - 64 : w - 28;
            String t1 = ready ? "新版本 " + this.tag + " 已下载" : "发现新版本 " + this.tag;
            String t2 = ready ? "安装后重启应用即可生效" : "正在后台下载 " + this.progress + "%";
            title = new Txt(t1, 16.5f, C_TEXT, true, 1, tw, 0);
            sub = new Txt(t2, 12.5f, ready ? RGB_GREEN_L : C_DIM, false, 1, tw, 0);
            h = ready ? 62 : 88;
        }

        void draw(Canvas c, float y) {
            boolean ready = "ready".equals(state);
            rr(c, 0, y, w, h, 14, fillPaint(ready ? 0x162EA043 : C_CARD));
            rr(c, 0, y, w, h, 14, strokePaint(ready ? 0x552EA043 : C_LINE, 1f));
            title.draw(c, 14, y + 13);
            sub.draw(c, 14, y + 14 + title.h() + 4);
            if (ready) {
                float cx = w - 26, cy = y + h / 2f;
                c.drawCircle(cx, cy, 12, fillPaint(withAlpha(RGB_GREEN, 0x33)));
                c.drawCircle(cx, cy, 12, strokePaint(RGB_GREEN_L, 1.4f));
                Paint cp = strokePaint(RGB_GREEN_L, 2.2f);
                c.drawLine(cx - 5, cy, cx - 1.5f, cy + 4, cp);
                c.drawLine(cx - 1.5f, cy + 4, cx + 5, cy - 4, cp);
            } else {
                float bx = 14, bw = w - 28, by = y + h - 18, bh = 6;
                rr(c, bx, by, bw, bh, 3, fillPaint(0x1FFFFFFF));
                if (progress > 0) {
                    float fw = Math.max(bh, bw * progress / 100f);
                    rr(c, bx, by, fw, bh, 3, fillPaint(RGB_GREEN_L));
                }
            }
        }
    }

    class LinkItem extends Item {
        String label, action;
        LinkItem(int w, String label, String action) {
            super(w);
            this.label = label; this.action = action;
            h = 28;
        }
        void draw(Canvas c, float y) {
            float tw = strW(label, 13f, false);
            float x = w / 2f - tw / 2f;
            ctext(c, label, w / 2f, y + 13, 13f, RGB_BLUE, false);
            c.drawLine(x, y + 21, x + tw, y + 21, strokePaint(0x6658A6FF, 1f));
            hit(x - 12, y, tw + 24, h, action);
        }
    }
}
