package cn.ghwatch.app;

import java.util.HashMap;
import java.util.Map;

/** 应用运行状态（内存态），由 MainActivity 持有，WatchView 只读渲染。 */
public class State {
    public String mode;          // null | demo | token | public
    public String token;
    public String login;
    public Models.Data data = new Models.Data();
    public Map<String, String> errors = new HashMap<>();
    public boolean loading;
    public String loadErr;
    public long fetchedAt;
    public int page;             // 0..5
    public int tabTask;          // 0..2
    public int tabExplore;       // 0..1
    public String gate = "token"; // token | public
    public String gateMsg = "";

    /* ---- 应用内自动更新 ---- */
    public String appVersion = "2.0.0";
    public String updState = "idle"; // idle | checking | available | uptodate | downloading | ready | error
    public String updTag = "";
    public String updNotes = "";
    public String updErr = "";
    public int updProgress = 0;
    public long updSize = 0;
}
