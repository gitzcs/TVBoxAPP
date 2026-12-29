package com.github.tvbox.osc.finder;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * 点播发现、点播下载和直播发现共用的 GitHub 加速站配置。
 *
 * <p>只保存加速站前缀，例如 https://gh-proxy.org/。用户可调整顺序，
 * 前面的线路会优先尝试；官方 GitHub 永远作为最后一条回退线路，不能被删除。
 */
public final class GithubAcceleratorStore {
    private static final String SP_NAME = "tvapp_github_accelerators";
    private static final String KEY_CONFIGURED = "configured";
    private static final String KEY_ITEMS = "items";
    private static final Type LIST_TYPE = new TypeToken<List<String>>() {
    }.getType();

    /** 与更新线路保持一致，顺序代表默认优先级。 */
    public static final List<String> DEFAULTS = Collections.unmodifiableList(Arrays.asList(
            "https://ghfast.top/",
            "https://gh-proxy.org/",
            "https://gh-proxy.com/",
            "https://ghproxy.net/"
    ));
    private static volatile List<String> cached = new ArrayList<>(DEFAULTS);
    private static volatile boolean configured;

    private GithubAcceleratorStore() {
    }

    /** App 启动时载入一次，之后无 Context 的底层下载器也能使用用户配置。 */
    public static void init(Context context) {
        configured = context.getApplicationContext()
                .getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_CONFIGURED, false);
        cached = load(context);
    }

    static boolean isConfigured() {
        return configured;
    }

    public static List<String> load(Context context) {
        if (context == null) {
            return new ArrayList<>(cached);
        }
        SharedPreferences sp = context.getApplicationContext()
                .getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
        if (!sp.getBoolean(KEY_CONFIGURED, false)) {
            return new ArrayList<>(DEFAULTS);
        }
        try {
            List<String> parsed = new Gson().fromJson(sp.getString(KEY_ITEMS, null), LIST_TYPE);
            return parsed == null ? new ArrayList<>(DEFAULTS) : normalize(parsed);
        } catch (Throwable ignored) {
            return new ArrayList<>(DEFAULTS);
        }
    }

    public static void save(Context context, List<String> items) {
        cached = normalize(items);
        configured = true;
        if (context == null) {
            return;
        }
        context.getApplicationContext()
                .getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_CONFIGURED, true)
                .putString(KEY_ITEMS, new Gson().toJson(cached))
                .apply();
    }

    public static void reset(Context context) {
        cached = new ArrayList<>(DEFAULTS);
        configured = false;
        if (context == null) {
            return;
        }
        context.getApplicationContext()
                .getSharedPreferences(SP_NAME, Context.MODE_PRIVATE)
                .edit().remove(KEY_CONFIGURED).remove(KEY_ITEMS).apply();
    }

    /**
     * 去重并规范成以 https:// 开头、以 / 结尾的前缀。非法项直接忽略；
     * 用户清空后返回空列表，表示只走官方直连。
     */
    public static List<String> normalize(List<String> input) {
        List<String> out = new ArrayList<>();
        if (input == null) {
            return out;
        }
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (String raw : input) {
            String value = normalizeOne(raw);
            if (value != null && seen.add(value)) {
                out.add(value);
            }
        }
        return out;
    }

    public static String normalizeOne(String raw) {
        if (raw == null) {
            return null;
        }
        String value = raw.trim();
        if (value.isEmpty()) {
            return null;
        }
        if (!value.contains("://")) {
            value = "https://" + value;
        }
        try {
            java.net.URI uri = new java.net.URI(value);
            if (!"https".equalsIgnoreCase(uri.getScheme())
                    || uri.getHost() == null || uri.getHost().trim().isEmpty()
                    || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null
                    || uri.getPort() == 0 || uri.getPort() > 65535) {
                return null;
            }
            String normalized = "https://"
                    + uri.getRawAuthority().toLowerCase(Locale.ROOT) + uri.getRawPath();
            return normalized.endsWith("/") ? normalized : normalized + "/";
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static String summary(Context context) {
        List<String> items = load(context);
        return items.isEmpty() ? "仅官方直连" : items.size() + " 个加速站";
    }
}
