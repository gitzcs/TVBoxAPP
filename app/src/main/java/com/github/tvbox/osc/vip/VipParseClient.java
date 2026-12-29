package com.github.tvbox.osc.vip;

import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.ParseBean;
import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.OkGoHelper;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PublicKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPublicKeySpec;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import xyz.doikki.videoplayer.exo.ExoMediaSourceHelper;

/**
 * 纯 Java VIP 视频解析客户端（零 WebView，兼容 API 19+）。
 *
 * <p>完整移植 {@code docs/油猴插件.md} 依赖的 {@code https://aibox.eu.org/?url=} 解析协议：
 * <ol>
 *     <li>从 {@code https://aibox.eu.org/} 动态读取 {@code <meta name="x-r2">} 获取后端接口基址（30 分钟缓存）</li>
 *     <li>使用标准 P-256 ECDH + HKDF-SHA256 + AES-256-GCM 协商密钥调用 {@code POST <base>/public/resolve}</li>
 *     <li>解出真实媒体流 URL（.m3u8/.mp4/.flv/.mpd）、线路列表与格式提示，交由原生 IJK/EXO 播放</li>
 *     <li>同时支持用户自定义 JSON 解析接口以及当前 TVBox 配置中的 {@code type=1} JSON 解析器作为备选/兜底</li>
 * </ol>
 */
public final class VipParseClient {

    public static final String LINE_937 = "937";
    public static final String LINE_WMXZ = "wmxz";
    public static final String LINE_AIBOX = "aibox";
    public static final String LINE_PIANKU = "pianku";
    public static final String LINE_CUSTOM = "custom";

    public static final String AIBOX_HOME = "https://aibox.eu.org/";
    public static final String DEFAULT_AIBOX_API = "https://rock-star-gta6-v1.aibox.eu.org/gta6_api";
    public static final String ENDPOINT_937 = "https://jx.937937.online/api.php?action=resolve&url={url}";
    public static final String ENDPOINT_WMXZ = "https://jx.wmxz.online/api/official-resolve?url={url}";
    public static final String ENDPOINT_PIANKU = "https://jx.pianku.online/api/official-resolve?url={url}";

    private static final String AIBOX_ACCEPT_PREFIX = "application/vnd.soplayer.v1;key=";
    private static final byte[] HKDF_INFO = "SoPlayer response v1".getBytes(Charset.forName("UTF-8"));
    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");
    private static final Pattern META_X_R2 = Pattern.compile(
            "<meta[^>]*name=[\"']x-r2[\"'][^>]*content=[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern META_X_R2_REV = Pattern.compile(
            "<meta[^>]*content=[\"']([^\"']+)[\"'][^>]*name=[\"']x-r2[\"']",
            Pattern.CASE_INSENSITIVE);

    private static final long API_CACHE_TTL_MS = 30L * 60L * 1000L;
    private static volatile String sCachedAiboxApi = DEFAULT_AIBOX_API;
    private static volatile long sCachedAiboxApiAt = System.currentTimeMillis();

    private final OkHttpClient httpClient;
    private final AtomicReference<Call> activeCall = new AtomicReference<>();

    public VipParseClient() {
        OkHttpClient base = OkGoHelper.getDefaultClient();
        if (base != null) {
            this.httpClient = base.newBuilder()
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(8, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build();
        } else {
            this.httpClient = new OkHttpClient.Builder()
                    .connectTimeout(6, TimeUnit.SECONDS)
                    .readTimeout(10, TimeUnit.SECONDS)
                    .writeTimeout(8, TimeUnit.SECONDS)
                    .followRedirects(true)
                    .build();
        }
    }

    /** 解析结果。 */
    public static final class ParseResult {
        public final boolean ok;
        public final String url;
        public final String urlKind;
        public final String lineLabel;
        public final String platform;
        public final String message;
        public final String episodeRef;
        public final HashMap<String, String> headers;
        public final List<LineOption> lineOptions;

        private ParseResult(boolean ok, String url, String urlKind, String lineLabel,
                            String platform, String message, String episodeRef,
                            HashMap<String, String> headers, List<LineOption> lineOptions) {
            this.ok = ok;
            this.url = url == null ? "" : url;
            this.urlKind = urlKind == null ? "" : urlKind;
            this.lineLabel = lineLabel == null ? "" : lineLabel;
            this.platform = platform == null ? "" : platform;
            this.message = message == null ? "" : message;
            this.episodeRef = episodeRef == null ? "" : episodeRef;
            this.headers = headers == null ? new HashMap<String, String>() : headers;
            this.lineOptions = lineOptions == null
                    ? Collections.<LineOption>emptyList() : lineOptions;
        }

        public static ParseResult success(String url, String urlKind, String lineLabel,
                                          String platform, HashMap<String, String> headers,
                                          List<LineOption> lineOptions, String episodeRef) {
            return new ParseResult(true, url, urlKind, lineLabel, platform, null,
                    episodeRef, headers, lineOptions);
        }

        public static ParseResult error(String message) {
            return new ParseResult(false, "", "", "", "", message, "", null, null);
        }
    }

    /** aibox 返回的单条解析线路。 */
    public static final class LineOption {
        public final int id;
        public final String label;
        public final String url;
        public final String urlKind;
        public final boolean selected;

        public LineOption(int id, String label, String url, String urlKind, boolean selected) {
            this.id = id;
            this.label = label == null ? "" : label;
            this.url = url == null ? "" : url;
            this.urlKind = urlKind == null ? "" : urlKind;
            this.selected = selected;
        }
    }

    /** 线路展示项（供界面切换菜单使用）。 */
    public static final class ParseLineItem {
        public final String key;
        public final String label;
        public final String url;
        public final boolean enabled;

        public ParseLineItem(String key, String label, String url) {
            this(key, label, url, true);
        }

        public ParseLineItem(String key, String label, String url, boolean enabled) {
            this.key = key;
            this.label = label;
            this.url = url;
            this.enabled = enabled;
        }
    }

    /** 未自定义时导入内置、旧自定义及源配置接口；保存后以用户的完整有序列表为准。 */
    public static List<ParseLineItem> listParseSites(String customUrl) {
        List<ParseLineItem> out = new ArrayList<>();
        out.add(new ParseLineItem(LINE_WMXZ, "无名小站直连", ENDPOINT_WMXZ));
        out.add(new ParseLineItem(LINE_PIANKU, "无名小站镜像", ENDPOINT_PIANKU));
        out.add(new ParseLineItem(LINE_937, "937 官方直连", ENDPOINT_937));
        out.add(new ParseLineItem(LINE_AIBOX, "aibox（油猴同源）", AIBOX_HOME + "?url="));
        if (customUrl != null && !customUrl.trim().isEmpty()) {
            out.add(new ParseLineItem(LINE_CUSTOM, "自定义解析线路", customUrl.trim()));
        }
        try {
            List<ParseBean> beans = ApiConfig.get().getParseBeanList();
            if (beans != null) {
                int idx = 0;
                for (ParseBean pb : beans) {
                    if (pb != null && pb.getType() == 1 && pb.getUrl() != null && !pb.getUrl().trim().isEmpty()) {
                        String name = pb.getName() == null || pb.getName().trim().isEmpty()
                                ? "配置解析 #" + (idx + 1) : pb.getName().trim();
                        out.add(new ParseLineItem("tvbox:" + idx, "源解析 · " + name, pb.getUrl()));
                    }
                    idx++;
                }
            }
        } catch (Throwable ignored) {
        }
        return new VipParseSiteStore(App.getInstance()).load(out);
    }

    /** 按用户配置顺序返回已启用接口，供实际解析和界面共用。 */
    public static List<ParseLineItem> listAvailableLines(String customUrl) {
        return VipParseSiteStore.enabled(listParseSites(customUrl));
    }

    /** 取消当前在途解析请求。 */
    public void cancel() {
        Call call = activeCall.getAndSet(null);
        if (call != null) {
            call.cancel();
        }
    }

    /**
     * 直链直接播放；网页链接按已启用接口的保存顺序依次解析。
     */
    public ParseResult resolve(String rawInput, String preferredLineKey, String customParseUrl) {
        return resolveWithSites(rawInput, preferredLineKey, listAvailableLines(customParseUrl));
    }

    ParseResult resolveWithSites(String rawInput, String preferredLineKey, List<ParseLineItem> sites) {
        String pageUrl = VipUrlParser.extractUrl(rawInput);
        if (pageUrl.isEmpty()) {
            return ParseResult.error("未识别到有效的视频网页链接（需以 http/https 开头，非片名）");
        }
        String platform = VipPlatform.matchPlatformName(pageUrl);
        if (VipUrlParser.isDirectStreamUrl(pageUrl)) {
            String kind = VipUrlParser.inferFormatKind(pageUrl, "");
            HashMap<String, String> headers = buildPlayHeaders(pageUrl, kind, null, "");
            return ParseResult.success(pageUrl, kind, "直链播放",
                    platform.isEmpty() ? "直链视频" : platform, headers, null, "");
        }

        List<ParseLineItem> ordered = orderLines(VipParseSiteStore.enabled(sites), preferredLineKey);
        if (ordered.isEmpty()) {
            return ParseResult.error("没有已启用的接口站，请在接口站管理中添加或启用");
        }
        VipOfficialResolver.PageHint[] cachedHint = new VipOfficialResolver.PageHint[1];
        StringBuilder errors = new StringBuilder();
        for (ParseLineItem line : ordered) {
            ParseResult r;
            if (VipParseSiteStore.isAiboxEndpoint(line.url)) {
                r = resolveAibox(pageUrl, 0, "");
                if (r.ok) {
                    r = ParseResult.success(r.url, r.urlKind, line.label, r.platform,
                            r.headers, r.lineOptions, r.episodeRef);
                }
            } else {
                int officialKind = VipOfficialResolver.serviceKind(line.url);
                if (officialKind != VipOfficialResolver.KIND_NONE) {
                    if (cachedHint[0] == null) {
                        cachedHint[0] = VipOfficialResolver.fetchPageHint(httpClient, activeCall, pageUrl);
                    }
                    r = VipOfficialResolver.resolve(httpClient, activeCall, officialKind,
                            line.label, pageUrl, cachedHint[0]);
                } else {
                    r = resolveGenericJson(pageUrl, line.label, line.url);
                }
            }
            if (r.ok) {
                return r;
            }
            if (r.message != null && !r.message.isEmpty()) {
                if (errors.length() > 0) errors.append("；");
                errors.append(line.label).append("：").append(r.message);
            }
        }
        return ParseResult.error(errors.length() > 0
                ? errors.toString() : "所有纯 HTTP 解析线路均未能返回播放地址");
    }

    /** 在 aibox 已返回多线路时按指定 lineId 重新解析。 */
    public ParseResult resolveAibox(String pageUrl, int lineId, String episodeRef) {
        try {
            String apiBase = fetchAiboxApiBase();
            KeyPairGenerator kpg = KeyPairGenerator.getInstance("EC");
            kpg.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair keyPair = kpg.generateKeyPair();
            ECPublicKey clientPub = (ECPublicKey) keyPair.getPublic();
            byte[] pubBytes = encodeUncompressedPoint(clientPub.getW());
            String pubB64 = base64UrlNoPad(pubBytes);

            JsonObject reqBody = new JsonObject();
            reqBody.addProperty("page_url", pageUrl);
            reqBody.addProperty("generation", 1);
            reqBody.addProperty("line_id", lineId);
            reqBody.addProperty("reason", "initial");
            if (episodeRef != null && !episodeRef.trim().isEmpty()) {
                reqBody.addProperty("episode_ref", episodeRef.trim());
            }

            Request request = new Request.Builder()
                    .url(apiBase + "/public/resolve")
                    .header("Content-Type", "application/json")
                    .header("Accept", AIBOX_ACCEPT_PREFIX + pubB64)
                    .header("Origin", "https://aibox.eu.org")
                    .header("Referer", AIBOX_HOME)
                    .header("User-Agent", VipPlatform.UA_DESKTOP)
                    .post(RequestBody.create(JSON_MEDIA_TYPE, reqBody.toString()))
                    .build();

            Call call = httpClient.newCall(request);
            activeCall.set(call);
            Response response = call.execute();
            try {
                String contentType = response.header("Content-Type", "");
                byte[] bodyBytes = response.body() == null ? new byte[0] : response.body().bytes();
                String jsonText;
                if (contentType != null && contentType.toLowerCase(Locale.ROOT).contains("vnd.soplayer.v1")) {
                    jsonText = decodeSoPlayerResponse(bodyBytes, keyPair);
                } else {
                    jsonText = new String(bodyBytes, Charset.forName("UTF-8"));
                }
                return parseAiboxResponse(pageUrl, response.code(), jsonText);
            } finally {
                response.close();
            }
        } catch (Throwable th) {
            LOG.w("aibox 解析异常：" + th.getClass().getSimpleName() + " " + th.getMessage());
            return ParseResult.error("请求失败（" + th.getClass().getSimpleName() + "）");
        }
    }

    private ParseResult resolveGenericJson(String pageUrl, String lineLabel, String endpoint) {
        if (endpoint == null || endpoint.trim().isEmpty()) {
            return ParseResult.error("解析地址为空");
        }
        try {
            String encoded = URLEncoder.encode(pageUrl, "UTF-8");
            String targetUrl;
            if (endpoint.contains("{url}")) {
                targetUrl = endpoint.replace("{url}", encoded);
            } else {
                targetUrl = endpoint + encoded;
            }
            Map<String, String> extraHeaders = new LinkedHashMap<>();
            ParseBean matchedBean = findParseBeanByUrl(endpoint);
            if (matchedBean != null && matchedBean.getExt() != null && !matchedBean.getExt().trim().isEmpty()) {
                try {
                    JsonElement extEl = JsonParser.parseString(matchedBean.getExt());
                    if (extEl.isJsonObject()) {
                        JsonObject extObj = extEl.getAsJsonObject();
                        copyHeaderObject(extObj, "header", extraHeaders);
                        String ua = str(extObj, "User-Agent");
                        if (ua.isEmpty()) ua = str(extObj, "user-agent");
                        if (!ua.isEmpty()) extraHeaders.put("User-Agent", ua);
                        String ref = str(extObj, "Referer");
                        if (ref.isEmpty()) ref = str(extObj, "referer");
                        if (!ref.isEmpty()) extraHeaders.put("Referer", ref);
                    }
                } catch (Throwable ignored) {
                }
            }

            Request.Builder rb = new Request.Builder()
                    .url(targetUrl)
                    .header("User-Agent", extraHeaders.containsKey("User-Agent")
                            ? extraHeaders.get("User-Agent") : VipPlatform.UA_DESKTOP);
            for (Map.Entry<String, String> e : extraHeaders.entrySet()) {
                if (!"User-Agent".equalsIgnoreCase(e.getKey())) {
                    rb.header(e.getKey(), e.getValue());
                }
            }
            Call call = httpClient.newCall(rb.build());
            activeCall.set(call);
            Response response = call.execute();
            try {
                if (!response.isSuccessful()) {
                    return ParseResult.error("HTTP " + response.code());
                }
                String body = response.body() == null ? "" : response.body().string();
                return parseGenericJson(pageUrl, lineLabel, body);
            } finally {
                response.close();
            }
        } catch (Throwable th) {
            return ParseResult.error("请求失败（" + th.getClass().getSimpleName() + "）");
        }
    }

    // ---------------- 纯函数解析与加解密（可单测） ----------------

    /** 解析 aibox /public/resolve 返回的 JSON 响应。 */
    public static ParseResult parseAiboxResponse(String pageUrl, int httpCode, String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return ParseResult.error("接口返回为空（HTTP " + httpCode + "）");
        }
        try {
            JsonElement rootEl = JsonParser.parseString(jsonText);
            if (!rootEl.isJsonObject()) {
                return ParseResult.error("响应格式异常");
            }
            JsonObject root = rootEl.getAsJsonObject();
            if (root.has("error") && root.get("error").isJsonObject()) {
                JsonObject err = root.getAsJsonObject("error");
                String msg = str(err, "message");
                String code = str(err, "code");
                return ParseResult.error(!msg.isEmpty() ? msg : (!code.isEmpty() ? code : "解析失败"));
            }
            JsonObject lineObj = root.has("line") && root.get("line").isJsonObject()
                    ? root.getAsJsonObject("line") : null;
            if (lineObj == null && root.has("line_options") && root.get("line_options").isJsonArray()) {
                JsonArray arr = root.getAsJsonArray("line_options");
                for (JsonElement el : arr) {
                    if (el.isJsonObject() && bool(el.getAsJsonObject(), "selected")) {
                        lineObj = el.getAsJsonObject();
                        break;
                    }
                }
                if (lineObj == null && arr.size() > 0 && arr.get(0).isJsonObject()) {
                    lineObj = arr.get(0).getAsJsonObject();
                }
            }
            String streamUrl = lineObj == null ? "" : str(lineObj, "url");
            if (streamUrl.startsWith("//")) {
                streamUrl = "https:" + streamUrl;
            }
            if (!VipUrlParser.isPlayableResolvedUrl(pageUrl, streamUrl)) {
                String msg = str(root, "message");
                return ParseResult.error(!msg.isEmpty() ? msg : "暂未解析出有效播放流");
            }
            String urlKind = VipUrlParser.inferFormatKind(streamUrl, str(lineObj, "url_kind"));
            String lineLabel = str(lineObj, "label");
            if (lineLabel.isEmpty()) lineLabel = "aibox";
            String platform = str(root, "platform");
            String episodeRef = str(root, "episode_ref");
            List<LineOption> options = parseLineOptions(pageUrl, root);
            HashMap<String, String> headers = buildPlayHeaders(pageUrl, urlKind, lineObj, platform);
            return ParseResult.success(streamUrl, urlKind, "aibox · " + lineLabel,
                    platform, headers, options, episodeRef);
        } catch (Throwable th) {
            return ParseResult.error("解析响应失败");
        }
    }

    /** 解析通用 JSON 解析接口响应（兼容 TVBox 标准 type=1 JSON 解析格式及 data 嵌套格式）。 */
    public static ParseResult parseGenericJson(String pageUrl, String lineLabel, String jsonText) {
        if (jsonText == null || jsonText.trim().isEmpty()) {
            return ParseResult.error("返回为空");
        }
        try {
            JsonElement rootEl = JsonParser.parseString(jsonText);
            if (!rootEl.isJsonObject()) {
                return ParseResult.error("JSON 格式异常");
            }
            JsonObject root = rootEl.getAsJsonObject();
            JsonObject container = root;
            if (root.has("data") && root.get("data").isJsonObject()) {
                container = root.getAsJsonObject("data");
            }
            String url = extractUrlField(container, "url");
            if (url.isEmpty() && container != root) {
                url = extractUrlField(root, "url");
            }
            if (url.startsWith("//")) {
                url = "https:" + url;
            }
            if (!VipUrlParser.isPlayableResolvedUrl(pageUrl, url)) {
                return ParseResult.error("未解析出有效播放流");
            }
            HashMap<String, String> headers = new HashMap<>();
            copyHeaderObject(container, "header", headers);
            copyHeaderObject(container, "headers", headers);
            if (container != root) {
                copyHeaderObject(root, "header", headers);
                copyHeaderObject(root, "headers", headers);
            }
            String ua = str(container, "user-agent");
            if (ua.isEmpty()) ua = str(root, "user-agent");
            if (!ua.isEmpty()) {
                putHeaderIgnoreCase(headers, "User-Agent", ua);
            }
            String ref = str(container, "referer");
            if (ref.isEmpty()) ref = str(root, "referer");
            if (!ref.isEmpty()) {
                putHeaderIgnoreCase(headers, "Referer", ref);
            }
            applyPlatformHeaderFixes(headers, pageUrl == null ? "" : pageUrl, url);
            String urlKind = VipUrlParser.inferFormatKind(url, str(container, "url_kind"));
            String platform = VipPlatform.matchPlatformName(pageUrl);
            if (!urlKind.isEmpty() && !hasHeaderIgnoreCase(headers, ExoMediaSourceHelper.HEADER_FORMAT)) {
                headers.put(ExoMediaSourceHelper.HEADER_FORMAT, urlKind);
            }
            if (!hasHeaderIgnoreCase(headers, "User-Agent")) {
                headers.put("User-Agent", VipPlatform.defaultUserAgent(pageUrl));
            }
            return ParseResult.success(url, urlKind, lineLabel, platform, headers, null, "");
        } catch (Throwable th) {
            return ParseResult.error("JSON 解析异常");
        }
    }

    private static void applyPlatformHeaderFixes(Map<String, String> headers, String pageUrl, String streamUrl) {
        if (pageUrl.contains("www.mgtv.com") || streamUrl.contains("titan.mgtv")) {
            if (!hasHeaderIgnoreCase(headers, "Referer")) {
                headers.put("Referer", "");
            }
            if (!hasHeaderIgnoreCase(headers, "User-Agent")) {
                headers.put("User-Agent", "Mozilla/5.0");
            }
        } else if (pageUrl.contains("bilibili")) {
            if (!hasHeaderIgnoreCase(headers, "Referer")) {
                headers.put("Referer", "https://www.bilibili.com/");
            }
            if (!hasHeaderIgnoreCase(headers, "User-Agent")) {
                headers.put("User-Agent", VipPlatform.UA_DESKTOP);
            }
        }
    }

    private static String extractUrlField(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        JsonElement el = obj.get(key);
        if (el.isJsonPrimitive()) {
            return el.getAsString().trim();
        }
        if (el.isJsonArray()) {
            JsonArray arr = el.getAsJsonArray();
            // 兼容 ["高清", "https://...", "标清", "https://..."] 与 ["https://..."]
            for (int i = 0; i < arr.size(); i++) {
                if (arr.get(i).isJsonPrimitive()) {
                    String candidate = arr.get(i).getAsString().trim();
                    if (candidate.startsWith("http://") || candidate.startsWith("https://")) {
                        return candidate;
                    }
                }
            }
        }
        return "";
    }

    private static boolean hasHeaderIgnoreCase(Map<String, String> headers, String key) {
        for (String k : headers.keySet()) {
            if (k != null && k.equalsIgnoreCase(key)) {
                return true;
            }
        }
        return false;
    }

    private static void putHeaderIgnoreCase(Map<String, String> headers, String key, String value) {
        String existingKey = null;
        for (String k : headers.keySet()) {
            if (k != null && k.equalsIgnoreCase(key)) {
                existingKey = k;
                break;
            }
        }
        if (existingKey != null) {
            headers.remove(existingKey);
        }
        headers.put(key, value);
    }

    /**
     * 解密 {@code application/vnd.soplayer.v1} 二进制响应体：
     * <ul>
     *     <li>buf[0]: 0 = 明文 JSON，1 = gzip 压缩 JSON</li>
     *     <li>buf[1..65]: 服务端临时 P-256 非压缩公钥（0x04 || X(32) || Y(32)）</li>
     *     <li>buf[66..77]: AES-256-GCM 12 字节 IV</li>
     *     <li>buf[0..77]: AES-256-GCM 78 字节 AAD</li>
     *     <li>buf[78..end]: 密文 + 16 字节认证标签</li>
     * </ul>
     */
    public static String decodeSoPlayerResponse(byte[] body, KeyPair clientKeyPair) throws Exception {
        if (body == null || body.length < 94) {
            throw new IOException("响应长度不足");
        }
        int flag = body[0] & 0xFF;
        if (flag != 0 && flag != 1) {
            throw new IOException("未知加密标志: " + flag);
        }
        if (clientKeyPair == null || !(clientKeyPair.getPublic() instanceof ECPublicKey)) {
            throw new IOException("缺少客户端 EC 密钥对");
        }
        byte[] srvPubRaw = new byte[65];
        System.arraycopy(body, 1, srvPubRaw, 0, 65);
        PublicKey serverPub = decodeUncompressedPoint(srvPubRaw, ((ECPublicKey) clientKeyPair.getPublic()).getParams());

        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(clientKeyPair.getPrivate());
        ka.doPhase(serverPub, true);
        byte[] sharedSecret = ka.generateSecret();

        byte[] aesKey = hkdfSha256(sharedSecret, new byte[0], HKDF_INFO, 32);
        byte[] iv = new byte[12];
        System.arraycopy(body, 66, iv, 0, 12);
        byte[] aad = new byte[78];
        System.arraycopy(body, 0, aad, 0, 78);

        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        SecretKeySpec keySpec = new SecretKeySpec(aesKey, "AES");
        try {
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new GCMParameterSpec(128, iv));
        } catch (java.security.InvalidAlgorithmParameterException e) {
            cipher.init(Cipher.DECRYPT_MODE, keySpec, new IvParameterSpec(iv));
        }
        cipher.updateAAD(aad);
        byte[] plain = cipher.doFinal(body, 78, body.length - 78);
        if (flag == 1) {
            plain = gunzip(plain);
        }
        return new String(plain, Charset.forName("UTF-8"));
    }

    /** RFC 5869 HKDF-SHA256（纯 Java，兼容 API 19+）。 */
    static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info, int length) throws Exception {
        byte[] effectiveSalt = (salt == null || salt.length == 0) ? new byte[32] : salt;
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(effectiveSalt, "HmacSHA256"));
        byte[] prk = mac.doFinal(ikm);

        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        byte[] infoBytes = info == null ? new byte[0] : info;
        byte[] t1Input = new byte[infoBytes.length + 1];
        System.arraycopy(infoBytes, 0, t1Input, 0, infoBytes.length);
        t1Input[infoBytes.length] = 0x01;
        byte[] okm = mac.doFinal(t1Input);
        if (length == okm.length) {
            return okm;
        }
        byte[] out = new byte[length];
        System.arraycopy(okm, 0, out, 0, Math.min(length, okm.length));
        return out;
    }

    /** 将 ECPoint 编码为 65 字节非压缩公钥（0x04 || X(32) || Y(32)）。 */
    static byte[] encodeUncompressedPoint(ECPoint w) {
        byte[] out = new byte[65];
        out[0] = 0x04;
        byte[] x = toFixed32Bytes(w.getAffineX());
        byte[] y = toFixed32Bytes(w.getAffineY());
        System.arraycopy(x, 0, out, 1, 32);
        System.arraycopy(y, 0, out, 33, 32);
        return out;
    }

    /** 将 65 字节非压缩公钥还原为 ECPublicKey。 */
    static PublicKey decodeUncompressedPoint(byte[] raw65, ECParameterSpec params) throws Exception {
        if (raw65 == null || raw65.length != 65 || raw65[0] != 0x04) {
            throw new IOException("服务端 EC 公钥格式无效");
        }
        byte[] xBytes = new byte[32];
        byte[] yBytes = new byte[32];
        System.arraycopy(raw65, 1, xBytes, 0, 32);
        System.arraycopy(raw65, 33, yBytes, 0, 32);
        ECPoint w = new ECPoint(new BigInteger(1, xBytes), new BigInteger(1, yBytes));
        return KeyFactory.getInstance("EC").generatePublic(new ECPublicKeySpec(w, params));
    }

    private static final char[] B64_URL_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();
    private static final int[] B64_URL_REV = new int[128];

    static {
        for (int i = 0; i < B64_URL_REV.length; i++) {
            B64_URL_REV[i] = -1;
        }
        for (int i = 0; i < B64_URL_CHARS.length; i++) {
            B64_URL_REV[B64_URL_CHARS[i]] = i;
        }
    }

    /** 无 padding Base64URL 编码（纯 Java，兼容 API 19+ 与 JVM 单测）。 */
    public static String base64UrlNoPad(byte[] data) {
        if (data == null || data.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder((data.length * 4 + 2) / 3);
        int i = 0;
        while (i + 2 < data.length) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8) | (data[i + 2] & 0xFF);
            sb.append(B64_URL_CHARS[(n >>> 18) & 63]);
            sb.append(B64_URL_CHARS[(n >>> 12) & 63]);
            sb.append(B64_URL_CHARS[(n >>> 6) & 63]);
            sb.append(B64_URL_CHARS[n & 63]);
            i += 3;
        }
        int rem = data.length - i;
        if (rem == 1) {
            int n = (data[i] & 0xFF) << 16;
            sb.append(B64_URL_CHARS[(n >>> 18) & 63]);
            sb.append(B64_URL_CHARS[(n >>> 12) & 63]);
        } else if (rem == 2) {
            int n = ((data[i] & 0xFF) << 16) | ((data[i + 1] & 0xFF) << 8);
            sb.append(B64_URL_CHARS[(n >>> 18) & 63]);
            sb.append(B64_URL_CHARS[(n >>> 12) & 63]);
            sb.append(B64_URL_CHARS[(n >>> 6) & 63]);
        }
        return sb.toString();
    }

    /** Base64URL 解码（自动容忍有/无 padding，纯 Java，兼容 API 19+ 与 JVM 单测）。 */
    public static byte[] decodeBase64Url(String encoded) {
        if (encoded == null || encoded.trim().isEmpty()) {
            return new byte[0];
        }
        String s = encoded.trim().replace('+', '-').replace('/', '_');
        while (s.endsWith("=")) {
            s = s.substring(0, s.length() - 1);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream((s.length() * 3) / 4);
        int buf = 0;
        int bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 128 || B64_URL_REV[c] < 0) {
                throw new IllegalArgumentException("非法 Base64URL 字符");
            }
            buf = (buf << 6) | B64_URL_REV[c];
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((buf >>> bits) & 0xFF);
            }
        }
        return out.toByteArray();
    }

    /** 从 aibox 首页 HTML 中解析 x-r2 元标签得到 API 基址。 */
    static String extractApiBaseFromHtml(String html) {
        if (html == null || html.isEmpty()) {
            return "";
        }
        Matcher m = META_X_R2.matcher(html);
        if (!m.find()) {
            m = META_X_R2_REV.matcher(html);
            if (!m.find()) {
                return "";
            }
        }
        try {
            String decoded = new String(decodeBase64Url(m.group(1).trim()), Charset.forName("UTF-8")).trim();
            if (decoded.startsWith("https://") && !decoded.contains("?") && !decoded.contains("#")) {
                while (decoded.endsWith("/")) {
                    decoded = decoded.substring(0, decoded.length() - 1);
                }
                return decoded;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private String fetchAiboxApiBase() {
        long now = System.currentTimeMillis();
        if (sCachedAiboxApi != null && !sCachedAiboxApi.isEmpty()
                && now - sCachedAiboxApiAt < API_CACHE_TTL_MS) {
            return sCachedAiboxApi;
        }
        try {
            Request req = new Request.Builder()
                    .url(AIBOX_HOME)
                    .header("User-Agent", VipPlatform.UA_DESKTOP)
                    .get()
                    .build();
            Call call = httpClient.newCall(req);
            activeCall.set(call);
            Response resp = call.execute();
            try {
                if (resp.isSuccessful() && resp.body() != null) {
                    String html = resp.body().string();
                    String extracted = extractApiBaseFromHtml(html);
                    if (!extracted.isEmpty()) {
                        sCachedAiboxApi = extracted;
                        sCachedAiboxApiAt = now;
                        return extracted;
                    }
                }
            } finally {
                resp.close();
            }
        } catch (Throwable th) {
            LOG.w("刷新 aibox 接口地址失败，沿用缓存地址：" + th.getMessage());
        }
        return sCachedAiboxApi != null && !sCachedAiboxApi.isEmpty() ? sCachedAiboxApi : DEFAULT_AIBOX_API;
    }

    private static List<ParseLineItem> orderLines(List<ParseLineItem> lines, String preferredKey) {
        if (lines == null || lines.isEmpty()) {
            return Collections.emptyList();
        }
        List<ParseLineItem> ordered = new ArrayList<>();
        if (preferredKey != null && !preferredKey.trim().isEmpty()) {
            for (ParseLineItem item : lines) {
                if (preferredKey.equals(item.key)) {
                    ordered.add(item);
                    break;
                }
            }
        }
        for (ParseLineItem item : lines) {
            if (!ordered.contains(item)) {
                ordered.add(item);
            }
        }
        return ordered;
    }

    private static ParseBean findParseBeanByUrl(String url) {
        try {
            List<ParseBean> beans = ApiConfig.get().getParseBeanList();
            if (beans != null) {
                for (ParseBean pb : beans) {
                    if (pb != null && url.equals(VipParseSiteStore.normalizeUrl(pb.getUrl()))) {
                        return pb;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static List<LineOption> parseLineOptions(String pageUrl, JsonObject root) {
        List<LineOption> out = new ArrayList<>();
        if (!root.has("line_options") || !root.get("line_options").isJsonArray()) {
            return out;
        }
        JsonArray arr = root.getAsJsonArray("line_options");
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) continue;
            JsonObject o = el.getAsJsonObject();
            String u = str(o, "url");
            if (u.startsWith("//")) u = "https:" + u;
            if (!VipUrlParser.isPlayableResolvedUrl(pageUrl, u)) continue;
            out.add(new LineOption(
                    integer(o, "id"),
                    str(o, "label"),
                    u,
                    VipUrlParser.inferFormatKind(u, str(o, "url_kind")),
                    bool(o, "selected")
            ));
        }
        return out;
    }

    static HashMap<String, String> buildPlayHeaders(String pageUrl, String urlKind,
                                                    JsonObject lineObj, String platform) {
        HashMap<String, String> headers = new HashMap<>();
        if (lineObj != null) {
            copyHeaderObject(lineObj, "header", headers);
            copyHeaderObject(lineObj, "headers", headers);
            String ua = str(lineObj, "user-agent");
            if (!ua.isEmpty()) headers.put("User-Agent", ua);
            String ref = str(lineObj, "referer");
            if (!ref.isEmpty()) headers.put("Referer", ref);
        }
        if (!headers.containsKey("User-Agent")) {
            headers.put("User-Agent", VipPlatform.defaultUserAgent(pageUrl));
        }
        // 部分站点（如芒果/腾讯/B站）若无显式 Referer，按平台或 mgtv 规则补齐
        if (!headers.containsKey("Referer")) {
            if (pageUrl != null && pageUrl.contains("mgtv")) {
                headers.put("Referer", "");
            } else {
                String ref = VipPlatform.defaultReferer(pageUrl);
                if (!ref.isEmpty() && "bilibili".equalsIgnoreCase(platform)) {
                    headers.put("Referer", ref);
                }
            }
        }
        if (urlKind != null && !urlKind.isEmpty()) {
            headers.put(ExoMediaSourceHelper.HEADER_FORMAT, urlKind);
        }
        return headers;
    }

    private static void copyHeaderObject(JsonObject parent, String key, Map<String, String> dst) {
        if (!parent.has(key) || !parent.get(key).isJsonObject()) {
            return;
        }
        JsonObject h = parent.getAsJsonObject(key);
        for (Map.Entry<String, JsonElement> e : h.entrySet()) {
            if (e.getValue() != null && e.getValue().isJsonPrimitive()) {
                String val = e.getValue().getAsString().trim();
                if (!val.isEmpty()) {
                    dst.put(e.getKey(), val);
                }
            }
        }
    }

    private static byte[] toFixed32Bytes(BigInteger v) {
        byte[] raw = v.toByteArray();
        byte[] out = new byte[32];
        if (raw.length == 32) {
            System.arraycopy(raw, 0, out, 0, 32);
        } else if (raw.length > 32) {
            System.arraycopy(raw, raw.length - 32, out, 0, 32);
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
        }
        return out;
    }

    private static byte[] gunzip(byte[] data) throws IOException {
        GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(data));
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = gis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } finally {
            gis.close();
        }
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        try {
            return obj.get(key).getAsString().trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static int integer(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return 0;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private static boolean bool(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return false;
        }
        try {
            return obj.get(key).getAsBoolean();
        } catch (Throwable ignored) {
            return false;
        }
    }
}
