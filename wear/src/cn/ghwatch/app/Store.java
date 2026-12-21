package cn.ghwatch.app;

import android.content.Context;
import android.content.SharedPreferences;

/** 本地存储：Token、模式与最近一次同步的快照（断网也能看）。 */
public class Store {

    private final SharedPreferences sp;

    public Store(Context ctx) {
        sp = ctx.getSharedPreferences("ghw", Context.MODE_PRIVATE);
    }

    public String getString(String key) {
        return sp.getString(key, null);
    }

    public void putString(String key, String value) {
        SharedPreferences.Editor e = sp.edit();
        if (value == null) e.remove(key); else e.putString(key, value);
        e.apply();
    }

    public void remove(String key) {
        sp.edit().remove(key).apply();
    }

    public String getMode() { return getString("mode"); }
    public String getToken() { return getString("token"); }
    public String getLogin() { return getString("login"); }

    public void saveCache(String mode, String login, Models.Data data, long at) {
        putString("cache." + mode, Models.toJson(data));
        putString("cache." + mode + ".meta", login + "\n" + at);
    }

    public Cached loadCache(String mode) {
        String raw = getString("cache." + mode);
        String meta = getString("cache." + mode + ".meta");
        if (raw == null) return null;
        Models.Data d = Models.fromJson(raw);
        if (d == null) return null;
        Cached c = new Cached();
        c.data = d;
        if (meta != null) {
            String[] parts = meta.split("\n");
            if (parts.length > 0) c.login = parts[0];
            if (parts.length > 1) {
                try { c.at = Long.parseLong(parts[1]); } catch (Exception ignored) { }
            }
        }
        return c;
    }

    public static class Cached {
        public Models.Data data;
        public String login;
        public long at;
    }
}
