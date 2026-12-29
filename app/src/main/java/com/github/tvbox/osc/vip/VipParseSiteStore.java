package com.github.tvbox.osc.vip;

import android.content.Context;
import android.content.SharedPreferences;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import okhttp3.HttpUrl;

/** 网页视频接口的完整有序快照；显式清空后不再自动补回默认接口。 */
public final class VipParseSiteStore {
    private static final String SP_NAME = "tvapp_web_video_sites";
    private static final String KEY_SITES = "sites";
    private static final String URL_MARKER = "tvapp-video-url-placeholder";
    private final SharedPreferences preferences;

    public VipParseSiteStore(Context context) {
        preferences = context == null ? null : context.getApplicationContext()
                .getSharedPreferences(SP_NAME, Context.MODE_PRIVATE);
    }

    public List<VipParseClient.ParseLineItem> load(List<VipParseClient.ParseLineItem> defaults) {
        return decode(preferences == null ? null : preferences.getString(KEY_SITES, null), defaults);
    }

    public void save(List<VipParseClient.ParseLineItem> sites) {
        if (preferences != null) {
            preferences.edit().putString(KEY_SITES, encode(sites)).apply();
        }
    }

    public void reset() {
        if (preferences != null) preferences.edit().remove(KEY_SITES).apply();
    }

    static String encode(List<VipParseClient.ParseLineItem> sites) {
        JsonArray array = new JsonArray();
        for (VipParseClient.ParseLineItem site : sanitize(sites)) {
            JsonObject object = new JsonObject();
            object.addProperty("id", site.key);
            object.addProperty("name", site.label);
            object.addProperty("url", site.url);
            object.addProperty("enabled", site.enabled);
            array.add(object);
        }
        return array.toString();
    }

    static List<VipParseClient.ParseLineItem> decode(String json,
                                                   List<VipParseClient.ParseLineItem> defaults) {
        if (json == null) return sanitize(defaults);
        try {
            JsonArray array = JsonParser.parseString(json).getAsJsonArray();
            List<VipParseClient.ParseLineItem> sites = new ArrayList<>();
            for (JsonElement element : array) {
                try {
                    JsonObject object = element.getAsJsonObject();
                    sites.add(new VipParseClient.ParseLineItem(
                            object.get("id").getAsString(), object.get("name").getAsString(),
                            object.get("url").getAsString(),
                            !object.has("enabled") || object.get("enabled").getAsBoolean()));
                } catch (RuntimeException ignored) {
                    // 单个损坏项不影响其余接口的顺序和启用状态。
                }
            }
            return sanitize(sites);
        } catch (RuntimeException ignored) {
            return sanitize(defaults);
        }
    }

    static List<VipParseClient.ParseLineItem> sanitize(List<VipParseClient.ParseLineItem> input) {
        List<VipParseClient.ParseLineItem> result = new ArrayList<>();
        if (input == null) return result;
        Set<String> ids = new HashSet<>();
        Set<String> urls = new HashSet<>();
        for (VipParseClient.ParseLineItem site : input) {
            if (site == null || site.key == null || site.key.trim().isEmpty()) continue;
            String url = normalizeUrl(site.url);
            String id = site.key.trim();
            if (url == null || ids.contains(id) || urls.contains(url)) continue;
            ids.add(id);
            urls.add(url);
            String name = site.label == null ? "" : site.label.trim();
            if (name.isEmpty()) name = HttpUrl.parse(url).host();
            result.add(new VipParseClient.ParseLineItem(id, name, url, site.enabled));
        }
        return result;
    }

    static List<VipParseClient.ParseLineItem> enabled(List<VipParseClient.ParseLineItem> sites) {
        List<VipParseClient.ParseLineItem> result = new ArrayList<>();
        for (VipParseClient.ParseLineItem site : sites) {
            if (site.enabled) result.add(site);
        }
        return result;
    }

    public static boolean move(List<VipParseClient.ParseLineItem> sites, int from, int to) {
        if (from < 0 || to < 0 || from >= sites.size() || to >= sites.size() || from == to) {
            return false;
        }
        sites.add(to, sites.remove(from));
        return true;
    }

    /** 保留 {url} 占位符；与现有 JSON 解析器相同，允许 HTTP 和 HTTPS 接口。 */
    public static String normalizeUrl(String raw) {
        if (raw == null) return null;
        String value = raw.trim();
        if (value.isEmpty()) return null;
        for (int i = 0; i < value.length(); i++) {
            if (Character.isWhitespace(value.charAt(i)) || Character.isISOControl(value.charAt(i))) {
                return null;
            }
        }
        String withoutPlaceholder = value.replace("{url}", "");
        if (withoutPlaceholder.contains("{") || withoutPlaceholder.contains("}")
                || value.indexOf("{url}") != value.lastIndexOf("{url}")) return null;
        String marker = URL_MARKER;
        while (value.contains(marker)) marker += "-";
        HttpUrl parsed = HttpUrl.parse(value.replace("{url}", marker));
        if (parsed == null || !parsed.username().isEmpty() || !parsed.password().isEmpty()
                || parsed.fragment() != null || parsed.host().contains(marker)) return null;
        return parsed.toString().replace(marker, "{url}");
    }

    static boolean isAiboxEndpoint(String endpoint) {
        HttpUrl url = endpoint == null ? null : HttpUrl.parse(endpoint.replace("{url}", ""));
        return url != null && "https".equals(url.scheme()) && url.port() == 443
                && "aibox.eu.org".equals(url.host()) && "/".equals(url.encodedPath())
                && (url.encodedQuery() == null || "url=".equals(url.encodedQuery()));
    }
}
