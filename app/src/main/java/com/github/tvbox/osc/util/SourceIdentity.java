package com.github.tvbox.osc.util;

import com.github.tvbox.osc.bean.SourceBean;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.util.Map;
import java.util.TreeMap;
import java.util.Locale;

/** 源的后端身份；不使用展示名、配置地址、合并顺序或 sourceKey。 */
public final class SourceIdentity {
    private SourceIdentity() {}

    public static String of(SourceBean source) {
        if (!source.getVisibilityId().isEmpty()) return source.getVisibilityId();
        return of(source, "");
    }

    public static String of(SourceBean source, String defaultJar) {
        JsonArray parts = new JsonArray();
        int type = source.getType();
        boolean direct = type == 0 || type == 1;
        parts.add(direct ? "cms" : String.valueOf(type));
        parts.add(endpoint(source.getApi(), direct));
        if (!direct) {
            parts.add(extension(source.getExt()));
            String jar = source.getJar();
            String api = source.getApi();
            if (jar.isEmpty() && type == 3 && !api.contains(".js") && !api.contains(".py")) {
                jar = defaultJar == null ? "" : defaultJar;
            }
            // JAR 内容校验值会随更新变化，地址才是这份加载器的身份。
            parts.add(endpoint(jar.split(";md5;", 2)[0], false));
        }
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(
                    parts.toString().getBytes(Charset.forName("UTF-8")));
            StringBuilder out = new StringBuilder("v1:");
            for (byte b : hash) out.append(String.format(Locale.US, "%02x", b & 255));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String endpoint(String value, boolean cms) {
        String text = value == null ? "" : value.trim();
        try {
            URI uri = new URI(text).normalize();
            String scheme = uri.getScheme();
            if (uri.getHost() == null || scheme == null
                    || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) return text;
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            if (cms && path.endsWith("/at/xml")) path = path.substring(0, path.length() - 7);
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
            int port = uri.getPort();
            String authority = uri.getHost().toLowerCase(Locale.US);
            if (port != -1 && !(port == 80 && scheme.equalsIgnoreCase("http"))
                    && !(port == 443 && scheme.equalsIgnoreCase("https"))) authority += ":" + port;
            if (uri.getRawUserInfo() != null) authority = uri.getRawUserInfo() + "@" + authority;
            // 路径和查询值区分大小写，不能把同域名下的不同源合并。
            return authority + path + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        } catch (Exception ignored) {
            return text;
        }
    }

    private static String extension(String ext) {
        String text = ext == null ? "" : ext.trim();
        if (text.startsWith("{") || text.startsWith("[")) {
            try { return canonical(JsonParser.parseString(text)).toString(); } catch (Exception ignored) {}
        }
        return endpoint(text, false);
    }

    private static JsonElement canonical(JsonElement element) {
        if (element.isJsonObject()) {
            TreeMap<String, JsonElement> sorted = new TreeMap<>();
            for (Map.Entry<String, JsonElement> entry : element.getAsJsonObject().entrySet()) {
                sorted.put(entry.getKey(), canonical(entry.getValue()));
            }
            JsonObject object = new JsonObject();
            for (Map.Entry<String, JsonElement> entry : sorted.entrySet()) object.add(entry.getKey(), entry.getValue());
            return object;
        }
        if (element.isJsonArray()) {
            JsonArray array = new JsonArray();
            for (JsonElement item : element.getAsJsonArray()) array.add(canonical(item));
            return array;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) {
            return new com.google.gson.JsonPrimitive(endpoint(element.getAsString(), false));
        }
        return element;
    }
}
