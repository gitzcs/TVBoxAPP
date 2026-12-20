package com.github.tvbox.osc.vip;

import com.github.tvbox.osc.util.LOG;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 移植自 TVPlayer 的官方直连两阶段解析协议（零 WebView，兼容 API 19+）。
 *
 * <p>支持 3 条纯 HTTP JSON 官方直连线路：
 * <ol>
 *     <li>{@code 937}：{@code https://jx.937937.online/api.php?action=resolve&url={url}}</li>
 *     <li>{@code 无名小站直连（wmxz）}：{@code https://jx.wmxz.online/api/official-resolve?url={url}}</li>
 *     <li>{@code 无名小站（pianku，wmxz 官方 301 镜像）}：{@code https://jx.pianku.online/api/official-resolve?url={url}}</li>
 * </ol>
 * 针对本工程「粘贴裸链接、无预先详情爬虫」的场景，在调用前通过单次有界 HTTP 轻提取页面片名
 * （腾讯链接自动转 {@code m.v.qq.com} 读取真实片名），再走单步 {@code ready} 与两阶段
 * {@code choose → browse=1 → episode} 完整选片/选集/电影正片/综艺合成 ID 协议。
 */
final class VipOfficialResolver {

    static final int KIND_NONE = 0;
    static final int KIND_937 = 2;
    static final int KIND_WMXZ = 3;
    static final int KIND_PIANKU = 4;

    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final int MAX_HINT_HTML_BYTES = 128 * 1024;
    private static final int MAX_CANDIDATES_TO_TRY = 5;
    private static final long SYNTHETIC_EPISODE_THRESHOLD = 10000L;

    private static final String UA_MOBILE_SAFARI =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";

    private static final Pattern META_OG_TITLE_1 = Pattern.compile(
            "<meta[^>]*property=[\"']og:title[\"'][^>]*content=[\"']([^\"']+)[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern META_OG_TITLE_2 = Pattern.compile(
            "<meta[^>]*content=[\"']([^\"']+)[\"'][^>]*property=[\"']og:title[\"']",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern HTML_TITLE = Pattern.compile(
            "<title[^>]*>([^<]+)</title>", Pattern.CASE_INSENSITIVE);

    private static final Pattern TENCENT_COVER_VID = Pattern.compile(
            "^/x/cover/([a-zA-Z0-9]+)/([a-zA-Z0-9]+)\\.html$");
    private static final Pattern TENCENT_PAGE_VID = Pattern.compile(
            "^/x/page/([a-zA-Z0-9]+)\\.html$");

    private static final Pattern VARIETY_EXTRA_OPTION_PATTERN = Pattern.compile(
            "(?:回顾特辑|花絮特辑|花絮|预告|彩蛋|加更|纯享)", Pattern.CASE_INSENSITIVE);
    private static final Pattern CHINESE_SEASON_NUMERAL_PATTERN = Pattern.compile(
            "第([一二三四五六七八九十]{1,3})(季|部|篇)");
    private static final Pattern SEASON_NUMERAL_PATTERN = Pattern.compile(
            "第([0-9]{1,2})(?:季|部|篇)");
    private static final Pattern YEAR_PATTERN = Pattern.compile("(?:19|20)[0-9]{2}");
    private static final Pattern EPISODE_IN_TEXT_PATTERN = Pattern.compile(
            "(?:第\\s*([0-9]{1,4})\\s*(?:集|话|期)|(?:^|[^a-z0-9])(?:ep|e)([0-9]{1,4}))(?:\\s|$|[^0-9])",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern EPISODE_IN_TITLE_ONLY = Pattern.compile(
            "第\\s*([0-9]{1,4})\\s*(?:集|话|期)", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXTRA_CONTENT_PATTERN = Pattern.compile(
            "(?:电影解说|影视解说|\\[解说\\]|解说版|预告片?|花絮|彩蛋|晚会|速看|纯享|切片|reaction)",
            Pattern.CASE_INSENSITIVE);

    private static final Set<String> GENERIC_TITLES = Collections.unmodifiableSet(
            new LinkedHashSet<>(Arrays.asList(
                    "腾讯视频", "爱奇艺", "优酷", "优酷视频", "芒果tv", "芒果视频", "哔哩哔哩",
                    "bilibili", "搜狐视频", "乐视视频", "乐视", "视频详情", "热门视频",
                    "正在加载", "首页", "电影", "电视剧", "动漫", "综艺", "vip",
                    "v.qq.com", "www.iqiyi.com", "m.iqiyi.com", "v.youku.com",
                    "www.mgtv.com", "m.mgtv.com", "www.bilibili.com", "m.bilibili.com",
                    "tv.sohu.com", "film.sohu.com", "www.le.com")));

    /** 目标网页轻量元信息（片名/年份/推测集数），同一解析流程只抓一次并复用。 */
    static final class PageHint {
        final String cleanTitle;
        final String cleanYear;
        final int expectedEpisode;

        PageHint(String cleanTitle, String cleanYear, int expectedEpisode) {
            this.cleanTitle = cleanTitle == null ? "" : cleanTitle;
            this.cleanYear = cleanYear == null ? "" : cleanYear;
            this.expectedEpisode = expectedEpisode;
        }
    }

    private VipOfficialResolver() {
    }

    /** 识别请求模板是否对应 937 / wmxz / pianku 三条官方直连协议。 */
    static int serviceKind(String templateUrl) {
        if (templateUrl == null || templateUrl.isEmpty()) return KIND_NONE;
        try {
            String normalized = templateUrl.replace("{url}", "placeholder");
            URI uri = new URI(normalized);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getUserInfo() != null) {
                return KIND_NONE;
            }
            String host = uri.getHost();
            String path = uri.getPath() == null ? "" : uri.getPath();
            if ("jx.937937.online".equalsIgnoreCase(host)) {
                if ("/api.php".equals(path) && "resolve".equals(queryParam(uri, "action"))) {
                    return KIND_937;
                }
            } else if ("jx.wmxz.online".equalsIgnoreCase(host)) {
                if ("/api/official-resolve".equals(path)) {
                    return KIND_WMXZ;
                }
            } else if ("jx.pianku.online".equalsIgnoreCase(host)) {
                if ("/api/official-resolve".equals(path)) {
                    return KIND_PIANKU;
                }
            }
        } catch (URISyntaxException ignored) {
        }
        return KIND_NONE;
    }

    /**
     * 轻量抓取目标网页片名/年份（有界 128 KiB，超时短，失败静默降级为空 Hint）。
     * 腾讯桌面页常返回通用壳页「腾讯视频」，自动转为 {@code m.v.qq.com} 移动播放页读取真实标题。
     */
    static PageHint fetchPageHint(OkHttpClient httpClient, AtomicReference<Call> activeCall, String pageUrl) {
        if (pageUrl == null || pageUrl.isEmpty()) {
            return new PageHint("", "", 0);
        }
        String fetchUrl = buildMobileTencentUrl(pageUrl);
        boolean isMobileTencent = !fetchUrl.equals(pageUrl);
        if (!isMobileTencent && "sohu".equals(detectSimplePlatform(pageUrl))) {
            // 搜狐直链常返回 422 或通用页，允许从页面读取标题用于 937 片名检索
        }
        try {
            Request req = new Request.Builder()
                    .url(fetchUrl)
                    .header("User-Agent", isMobileTencent ? UA_MOBILE_SAFARI : VipPlatform.UA_DESKTOP)
                    .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.8")
                    .get()
                    .build();
            Call call = httpClient.newCall(req);
            if (activeCall != null) activeCall.set(call);
            Response resp = call.execute();
            try {
                if (resp.isSuccessful() && resp.body() != null) {
                    String html = readBoundedUtf8(resp.body().byteStream(), MAX_HINT_HTML_BYTES);
                    String rawTitle = extractTitleFromHtml(html);
                    String clean = cleanWorkTitle(rawTitle);
                    String year = extractYear(rawTitle);
                    int ep = inferEpisodeFromTitle(rawTitle);
                    return new PageHint(clean, year, ep);
                }
            } finally {
                resp.close();
            }
        } catch (Throwable th) {
            LOG.w("[VIP解析] 轻提取片名失败（继续裸链解析）：" + th.getMessage());
        }
        return new PageHint("", "", 0);
    }

    /** 执行 937 / wmxz / pianku 完整两阶段官方直连解析。 */
    static VipParseClient.ParseResult resolve(OkHttpClient httpClient,
                                              AtomicReference<Call> activeCall,
                                              int kind,
                                              String lineLabel,
                                              String pageUrl,
                                              PageHint hint) {
        if (kind == KIND_NONE) {
            return VipParseClient.ParseResult.error("不是受支持的官方直连接口");
        }
        PageHint effectiveHint = hint != null ? hint : new PageHint("", "", 0);
        String platformId = detectSimplePlatform(pageUrl);
        boolean titleLookupPlatform = "sohu".equals(platformId) || "letv".equals(platformId);
        if (titleLookupPlatform && (kind == KIND_WMXZ || kind == KIND_PIANKU)) {
            return VipParseClient.ParseResult.error(lineLabel + " 暂不支持该平台直解，已跳过");
        }

        String cleanTitle = effectiveHint.cleanTitle;
        String cleanYear = effectiveHint.cleanYear;
        int expectedEp = effectiveHint.expectedEpisode;

        String queryUrlValue;
        String queryTitleParam;
        boolean allowTitleOnly;
        if (titleLookupPlatform) {
            if (kind != KIND_937 || cleanTitle.length() < 2) {
                return VipParseClient.ParseResult.error(lineLabel + " 暂不支持该平台裸链且未提取到片名");
            }
            queryUrlValue = cleanTitle;
            queryTitleParam = "";
            allowTitleOnly = true;
        } else {
            queryUrlValue = pageUrl;
            queryTitleParam = cleanTitle;
            allowTitleOnly = false;
        }

        try {
            Map<String, String> headers = apiHeaders(kind);
            String step1Url = buildApiUrl(kind, queryUrlValue, queryTitleParam, "", null, false);
            JsonObject step1;
            try {
                step1 = executeVerifiedJson(httpClient, activeCall, kind, step1Url, headers);
            } catch (IOException firstErr) {
                if (Thread.currentThread().isInterrupted()) {
                    return VipParseClient.ParseResult.error("请求已取消");
                }
                try {
                    Thread.sleep(300L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return VipParseClient.ParseResult.error("请求已取消");
                }
                step1 = executeVerifiedJson(httpClient, activeCall, kind, step1Url, headers);
            }

            String status = normalizedStatus(step1);
            List<Candidate> candidates = "choose".equals(status)
                    ? rankCandidates(optArray(step1, "candidates"), optObj(step1, "selected"),
                    cleanTitle, cleanYear, allowTitleOnly)
                    : Collections.<Candidate>emptyList();

            // 带片名查无结果时，自动退回仅用原链接重试一次
            if (!"ready".equals(status) && candidates.isEmpty() && !allowTitleOnly && !queryTitleParam.isEmpty()) {
                String retryUrl = buildApiUrl(kind, queryUrlValue, "", "", null, false);
                JsonObject retryJson = executeVerifiedJson(httpClient, activeCall, kind, retryUrl, headers);
                String retryStatus = normalizedStatus(retryJson);
                if ("ready".equals(retryStatus)) {
                    return toReadyResult(pageUrl, lineLabel, retryJson, cleanTitle, cleanYear, expectedEp);
                }
                if ("choose".equals(retryStatus)) {
                    step1 = retryJson;
                    status = retryStatus;
                    queryTitleParam = "";
                    candidates = rankCandidates(optArray(step1, "candidates"), optObj(step1, "selected"),
                            cleanTitle, cleanYear, false);
                }
            }

            if ("ready".equals(status)) {
                return toReadyResult(pageUrl, lineLabel, step1, cleanTitle, cleanYear, expectedEp);
            }
            if (!"choose".equals(status)) {
                return VipParseClient.ParseResult.error(lineLabel + " 未返回可播放地址（status=" + status + "）");
            }
            if (candidates.isEmpty()) {
                String reason = str(step1, "reason");
                return VipParseClient.ParseResult.error(lineLabel + " 未匹配到片库资源"
                        + (reason.isEmpty() ? "" : "：" + reason));
            }

            String lastErr = "";
            int limit = Math.min(candidates.size(), MAX_CANDIDATES_TO_TRY);
            for (int i = 0; i < limit; i++) {
                if (Thread.currentThread().isInterrupted()) {
                    return VipParseClient.ParseResult.error("请求已取消");
                }
                Candidate cand = candidates.get(i);
                try {
                    String browseUrl = buildApiUrl(kind, queryUrlValue, queryTitleParam, cand.contentId, null, true);
                    JsonObject browse = executeVerifiedJson(httpClient, activeCall, kind, browseUrl, headers);
                    String browseStatus = normalizedStatus(browse);
                    if ("ready".equals(browseStatus)) {
                        return toReadyResult(pageUrl, lineLabel + " · " + cand.title, browse,
                                cleanTitle, cleanYear, expectedEp);
                    }
                    if (!"choose".equals(browseStatus)) {
                        lastErr = "线路 " + cand.title + " 暂无可播放选集";
                        continue;
                    }

                    boolean playableMovie = bool(browse, "playable_movie");
                    List<EpisodeOption> epOpts = readEpisodeOptions(browse);
                    boolean movieMode = isMovieOptions(epOpts, playableMovie);

                    String finalUrl;
                    Long chosenEp = null;
                    if (movieMode) {
                        chosenEp = null;
                    } else if (!epOpts.isEmpty()) {
                        EpisodeOption picked = pickEpisode(epOpts, expectedEp);
                        if (picked == null) {
                            lastErr = "线路 " + cand.title + " 不包含目标集数";
                            continue;
                        }
                        chosenEp = Long.valueOf(picked.episode);
                    } else {
                        lastErr = "线路 " + cand.title + " 暂无可用选集";
                        continue;
                    }

                    finalUrl = buildApiUrl(kind, queryUrlValue, queryTitleParam, cand.contentId, chosenEp, false);
                    JsonObject play = executeVerifiedJson(httpClient, activeCall, kind, finalUrl, headers);
                    String playStatus = normalizedStatus(play);
                    if (!"ready".equals(playStatus) && movieMode && !epOpts.isEmpty()) {
                        long fallbackEp = epOpts.get(0).episode;
                        if (fallbackEp > 0L && fallbackEp <= SYNTHETIC_EPISODE_THRESHOLD) {
                            finalUrl = buildApiUrl(kind, queryUrlValue, queryTitleParam,
                                    cand.contentId, Long.valueOf(fallbackEp), false);
                            play = executeVerifiedJson(httpClient, activeCall, kind, finalUrl, headers);
                            playStatus = normalizedStatus(play);
                        }
                    }
                    if (!"ready".equals(playStatus)) {
                        lastErr = "线路 " + cand.title + " 未就绪";
                        continue;
                    }
                    long checkEp = (chosenEp == null || movieMode) ? 0L : chosenEp.longValue();
                    return toReadyResult(pageUrl, lineLabel + " · " + cand.title, play,
                            cleanTitle, cleanYear, checkEp);
                } catch (Exception candErr) {
                    lastErr = candErr.getMessage() == null ? candErr.getClass().getSimpleName() : candErr.getMessage();
                }
            }
            return VipParseClient.ParseResult.error(lastErr.isEmpty()
                    ? lineLabel + " 未能解析出可播放流" : lineLabel + "：" + lastErr);
        } catch (Throwable th) {
            String msg = th.getMessage();
            return VipParseClient.ParseResult.error(lineLabel + "："
                    + (msg == null || msg.isEmpty() ? th.getClass().getSimpleName() : msg));
        }
    }

    // ---------------- URL 构造与校验 ----------------

    static String buildApiUrl(int kind, String urlParam, String title, String contentId,
                              Long episode, boolean browse) {
        StringBuilder sb = new StringBuilder(apiBase(kind));
        sb.append("url=").append(urlEncode(urlParam));
        if (title != null && !title.isEmpty()) {
            sb.append("&title=").append(urlEncode(title));
        }
        if (contentId != null && !contentId.isEmpty()) {
            sb.append("&content_id=").append(urlEncode(contentId));
            if (browse) {
                sb.append("&browse=1");
            } else if (episode != null && episode.longValue() > 0L) {
                sb.append("&episode=").append(episode.longValue());
            }
        }
        return sb.toString();
    }

    private static String apiBase(int kind) {
        switch (kind) {
            case KIND_937:
                return "https://jx.937937.online/api.php?action=resolve&";
            case KIND_WMXZ:
                return "https://jx.wmxz.online/api/official-resolve?";
            case KIND_PIANKU:
                return "https://jx.pianku.online/api/official-resolve?";
            default:
                throw new IllegalArgumentException("Unknown official kind: " + kind);
        }
    }

    private static String originForKind(int kind) {
        switch (kind) {
            case KIND_937:
                return "https://jx.937937.online";
            case KIND_WMXZ:
                return "https://jx.wmxz.online";
            case KIND_PIANKU:
                return "https://jx.pianku.online";
            default:
                throw new IllegalArgumentException("Unknown official kind: " + kind);
        }
    }

    private static Map<String, String> apiHeaders(int kind) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Referer", originForKind(kind) + "/");
        headers.put("Accept", "application/json");
        headers.put("User-Agent", VipPlatform.UA_DESKTOP);
        return headers;
    }

    private static JsonObject executeVerifiedJson(OkHttpClient client, AtomicReference<Call> activeCall,
                                                  int kind, String requestUrl,
                                                  Map<String, String> headers) throws IOException {
        Request.Builder rb = new Request.Builder().url(requestUrl).get();
        for (Map.Entry<String, String> e : headers.entrySet()) {
            rb.header(e.getKey(), e.getValue());
        }
        Call call = client.newCall(rb.build());
        if (activeCall != null) activeCall.set(call);
        Response resp = call.execute();
        try {
            if (!resp.isSuccessful()) {
                throw new IOException("HTTP " + resp.code());
            }
            String finalUrl = resp.request().url().toString();
            verifyOrigin(kind, finalUrl);
            if (resp.body() == null) {
                throw new IOException("响应体为空");
            }
            String body = readBoundedUtf8(resp.body().byteStream(), MAX_BODY_BYTES).trim();
            if (body.startsWith("\uFEFF")) {
                body = body.substring(1).trim();
            }
            if (body.isEmpty()) {
                throw new IOException("响应内容为空");
            }
            JsonElement root = JsonParser.parseString(body);
            if (!root.isJsonObject()) {
                throw new IOException("未返回有效 JSON 对象");
            }
            return root.getAsJsonObject();
        } finally {
            resp.close();
        }
    }

    static boolean verifyOrigin(int kind, String finalUrl) {
        try {
            URI end = new URI(finalUrl);
            String expectedHost = kind == KIND_937 ? "jx.937937.online"
                    : (kind == KIND_WMXZ ? "jx.wmxz.online" : "jx.pianku.online");
            String expectedPath = kind == KIND_937 ? "/api.php" : "/api/official-resolve";
            String actualHost = end.getHost();
            boolean hostOk = expectedHost.equalsIgnoreCase(actualHost)
                    || (kind == KIND_PIANKU && "jx.wmxz.online".equalsIgnoreCase(actualHost));
            return "https".equalsIgnoreCase(end.getScheme())
                    && hostOk
                    && expectedPath.equals(end.getPath())
                    && end.getUserInfo() == null && end.getFragment() == null
                    && (end.getPort() == -1 || end.getPort() == 443);
        } catch (URISyntaxException e) {
            return false;
        }
    }

    // ---------------- 响应校验与选片/选集纯函数（可单测） ----------------

    private static VipParseClient.ParseResult toReadyResult(String pageUrl, String lineLabel,
                                                            JsonObject root, String cleanTitle,
                                                            String cleanYear, long expectedExactEp) {
        String streamUrl = validateReadyPayload(root, cleanTitle, cleanYear, expectedExactEp);
        if (streamUrl.isEmpty()) {
            return VipParseClient.ParseResult.error("未解析出有效流媒体地址");
        }
        String urlKind = VipUrlParser.inferFormatKind(streamUrl, str(root, "url_kind"));
        String platform = VipPlatform.matchPlatformName(pageUrl);
        String playbackTitle = str(root, "playback_title");
        String label = playbackTitle.isEmpty() ? lineLabel : lineLabel;
        HashMap<String, String> headers = VipParseClient.buildPlayHeaders(pageUrl, urlKind, null, platform);
        return VipParseClient.ParseResult.success(streamUrl, urlKind, label, platform, headers, null, "");
    }

    static String validateReadyPayload(JsonObject root, String cleanTitle, String cleanYear,
                                       long expectedExactEpisode) {
        String streamUrl = str(root, "stream_url");
        if (streamUrl.isEmpty()) streamUrl = str(root, "url");
        if (streamUrl.startsWith("//")) streamUrl = "https:" + streamUrl;
        if (!isHttpUrl(streamUrl)) return "";

        JsonObject metadata = optObj(root, "metadata");
        JsonObject selected = optObj(root, "selected");
        String playbackTitle = str(root, "playback_title");
        String selectedTitle = selected == null ? "" : str(selected, "title");
        String metaTitle = metadata == null ? "" : str(metadata, "title");
        String actualTitle = !metaTitle.isEmpty() ? metaTitle : (!selectedTitle.isEmpty() ? selectedTitle : playbackTitle);

        if (!cleanTitle.isEmpty() && !actualTitle.isEmpty()) {
            if (!hasExtraMarker(cleanTitle) && hasExtraMarker(actualTitle)) {
                return "";
            }
            if (!sameProgramme(cleanTitle, actualTitle) && !sameProgramme(cleanTitle, playbackTitle)) {
                if (isSequelMismatch(cleanTitle, actualTitle)) {
                    return "";
                }
            }
        }
        if (!cleanYear.isEmpty()) {
            String actualYear = extractYear(selected == null ? "" : str(selected, "releaseYear"));
            if (actualYear.isEmpty() && metadata != null) {
                actualYear = extractYear(str(metadata, "year"));
            }
            if (!actualYear.isEmpty() && !yearsWithinOne(cleanYear, actualYear)
                    && !cleanTitle.isEmpty() && !sameProgramme(cleanTitle, actualTitle)) {
                return "";
            }
        }
        if (expectedExactEpisode > 0L) {
            long selEp = positiveLong(root.get("selected_episode"));
            if (selEp <= 0L && metadata != null) selEp = positiveLong(metadata.get("episode"));
            if (selEp > 0L && selEp <= SYNTHETIC_EPISODE_THRESHOLD && selEp != expectedExactEpisode) {
                return "";
            }
        }
        return streamUrl;
    }

    static List<Candidate> rankCandidates(JsonArray array, JsonObject preSelected,
                                          String cleanTitle, String cleanYear, boolean allowTitleOnly) {
        List<Candidate> ranked = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (array != null) {
            for (int i = 0; i < array.size() && ranked.size() < 32; i++) {
                JsonElement el = array.get(i);
                if (!el.isJsonObject()) continue;
                JsonObject item = el.getAsJsonObject();
                String cid = str(item, "contentId");
                if (cid.isEmpty() || !seen.add(cid)) continue;
                String title = str(item, "title");
                String year = extractYear(str(item, "releaseYear"));
                String category = str(item, "categoryName");
                boolean matchesSource = bool(item, "matches_source");

                if (!cleanTitle.isEmpty() && !hasExtraMarker(cleanTitle) && hasExtraMarker(title)) {
                    continue;
                }
                boolean exactTitle = !cleanTitle.isEmpty() && sameProgramme(cleanTitle, title);
                boolean yearCompatible = cleanYear.isEmpty() || year.isEmpty() || cleanYear.equals(year);
                int score = 0;
                if (exactTitle) {
                    score += 1000;
                } else if (allowTitleOnly) {
                    continue;
                } else if (matchesSource && cleanTitle.isEmpty()) {
                    score += 300;
                } else if (matchesSource && !isSequelMismatch(cleanTitle, title)) {
                    score += 400;
                } else {
                    continue;
                }
                if (allowTitleOnly && !cleanYear.isEmpty() && !year.isEmpty() && !cleanYear.equals(year)) {
                    continue;
                }
                if (matchesSource) score += 300;
                if (yearCompatible && !cleanYear.isEmpty() && cleanYear.equals(year)) score += 200;
                if (isAnimationLabel(category)) score += 20;
                score += Math.max(0, 15 - i);
                ranked.add(new Candidate(cid, title, year, category, matchesSource, score));
            }
        }
        if (ranked.isEmpty() && preSelected != null) {
            String cid = str(preSelected, "contentId");
            if (!cid.isEmpty()) {
                ranked.add(new Candidate(cid, str(preSelected, "title"),
                        extractYear(str(preSelected, "releaseYear")),
                        str(preSelected, "categoryName"), true, 1));
            }
        }
        Collections.sort(ranked, new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                return Integer.compare(b.score, a.score);
            }
        });
        return ranked;
    }

    static List<EpisodeOption> readEpisodeOptions(JsonObject browse) {
        LinkedHashMap<Long, EpisodeOption> values = new LinkedHashMap<>();
        JsonArray options = optArray(browse, "episode_options");
        if (options != null) {
            for (int i = 0; i < options.size() && values.size() < 500; i++) {
                JsonElement entry = options.get(i);
                if (entry.isJsonObject()) {
                    JsonObject obj = entry.getAsJsonObject();
                    long num = positiveLong(obj.get("episode"));
                    if (num > 0L && !values.containsKey(Long.valueOf(num))) {
                        Long epNum = obj.has("episode_number") && !obj.get("episode_number").isJsonNull()
                                ? Long.valueOf(positiveLong(obj.get("episode_number"))) : null;
                        values.put(Long.valueOf(num), new EpisodeOption(
                                num, str(obj, "label"), str(obj, "selection_key"),
                                bool(obj, "synthetic"), epNum, bool(obj, "manual_only")));
                    }
                } else if (entry.isJsonPrimitive()) {
                    long num = positiveLong(entry);
                    if (num > 0L && !values.containsKey(Long.valueOf(num))) {
                        values.put(Long.valueOf(num), EpisodeOption.simple(num));
                    }
                }
            }
        }
        if (values.isEmpty()) {
            JsonArray avail = optArray(browse, "episodes_available");
            if (avail != null) {
                for (int i = 0; i < avail.size() && values.size() < 500; i++) {
                    JsonElement entry = avail.get(i);
                    long num = entry.isJsonObject()
                            ? positiveLong(entry.getAsJsonObject().get("episode"))
                            : positiveLong(entry);
                    if (num > 0L && !values.containsKey(Long.valueOf(num))) {
                        values.put(Long.valueOf(num), EpisodeOption.simple(num));
                    }
                }
            }
        }
        return new ArrayList<>(values.values());
    }

    static boolean isMovieOptions(List<EpisodeOption> options, boolean playableMovie) {
        if (playableMovie && options.size() <= 1) return true;
        if (options.size() != 1) return false;
        EpisodeOption only = options.get(0);
        if ("hd".equalsIgnoreCase(only.selectionKey)) return true;
        return only.episode > SYNTHETIC_EPISODE_THRESHOLD
                && (only.episodeNumber == null || only.episodeNumber.longValue() == 0L);
    }

    static EpisodeOption pickEpisode(List<EpisodeOption> options, int expectedEpisode) {
        if (options == null || options.isEmpty()) return null;
        boolean synthetic = isSyntheticList(options);
        if (expectedEpisode <= 0) {
            if (synthetic) {
                for (EpisodeOption opt : options) {
                    if (!isVarietyExtraLabel(opt.label) && !isVarietyExtraLabel(opt.selectionKey)) {
                        return opt;
                    }
                }
            }
            return options.get(0);
        }
        long target = expectedEpisode;
        for (EpisodeOption opt : options) {
            if (opt.episode == target) return opt;
        }
        if (synthetic) {
            if (expectedEpisode <= options.size()) return options.get(expectedEpisode - 1);
            return null;
        }
        long max = options.get(options.size() - 1).episode;
        if (target <= max && target <= SYNTHETIC_EPISODE_THRESHOLD) {
            return EpisodeOption.simple(target);
        }
        return null;
    }

    // ---------------- 标题/片名/腾讯移动页工具（可单测） ----------------

    /** 将腾讯视频 PC/分享页链接转为可直出真实片名的 {@code m.v.qq.com} 移动播放页链接。 */
    static String buildMobileTencentUrl(String pageUrl) {
        if (pageUrl == null || pageUrl.isEmpty()) return "";
        try {
            URI uri = new URI(pageUrl);
            String host = uri.getHost();
            if (host == null || !host.toLowerCase(Locale.US).endsWith("v.qq.com")) {
                return pageUrl;
            }
            String path = uri.getPath() == null ? "" : uri.getPath();
            Matcher m = TENCENT_COVER_VID.matcher(path);
            if (m.find()) {
                return "https://m.v.qq.com/x/m/play?vid=" + m.group(2) + "&cid=" + m.group(1);
            }
            String vid = queryParam(uri, "vid");
            if (!vid.isEmpty() && path.startsWith("/x/cover/")) {
                String cid = path.substring("/x/cover/".length()).replace(".html", "");
                return "https://m.v.qq.com/x/m/play?vid=" + vid + "&cid=" + cid;
            }
            Matcher mp = TENCENT_PAGE_VID.matcher(path);
            if (mp.find()) {
                return "https://m.v.qq.com/x/m/play?vid=" + mp.group(1);
            }
        } catch (URISyntaxException ignored) {
        }
        return pageUrl;
    }

    /** 从 HTML 片段提取 og:title 或 title 原文。 */
    static String extractTitleFromHtml(String html) {
        if (html == null || html.isEmpty()) return "";
        Matcher m = META_OG_TITLE_1.matcher(html);
        if (m.find()) return htmlDecodeBasic(m.group(1)).trim();
        m = META_OG_TITLE_2.matcher(html);
        if (m.find()) return htmlDecodeBasic(m.group(1)).trim();
        m = HTML_TITLE.matcher(html);
        if (m.find()) return htmlDecodeBasic(m.group(1)).trim();
        return "";
    }

    /** 清洗各平台网页片名（移植自 TVPlayer OfficialResolveProtocol.cleanWorkTitle）。 */
    static String cleanWorkTitle(String rawTitle) {
        if (rawTitle == null) return "";
        String value = rawTitle.trim();
        if (value.isEmpty()) return "";
        // 去掉移动端常见前缀如【腾讯视频】
        value = value.replaceAll("^(?:【|\\[)(?:腾讯视频|爱奇艺|优酷视频?|芒果TV|搜狐视频|乐视视频?|哔哩哔哩|bilibili)(?:】|\\])\\s*", "");
        value = value.replaceAll("(?i)[-_\\s]+(?:腾讯视频|爱奇艺|优酷视频?|芒果TV|搜狐视频|乐视视频?|哔哩哔哩|bilibili).*$", "");
        value = value.replaceAll("(?i)[-_\\s]+(?:(?:电视剧|电影|动漫|综艺|少儿|纪录片|国产剧|美剧|韩剧|港剧|日剧)[-_\\s]*)?(?:(?:全集|全[0-9]+集|高清版?|完整版?|正版|免费|未删减版?|国语版?|粤语版?|视频)[-_\\s]*)*(?:在线观看|免费观看).*$", "");
        // 剥离单集副标题（例如「第10期下：天塌了！…」或「第01集_高清」），保留前面的作品名+季号
        value = value.replaceAll("\\s*第\\s*[0-9]{1,4}\\s*(?:集|话|期)(?:上|下|中|未|加更|纯享|预告)?.*$", "");
        for (int pass = 0; pass < 4; pass++) {
            String next = value.replaceAll(
                    "(?i)(?:[-_\\s]+(?:电视剧|电影|动漫|综艺|少儿|纪录片)|[-_\\s]*(?:第\\s*[0-9]{1,4}\\s*(?:集|话|期)|(?:ep|e)[0-9]{1,4}|全\\s*[0-9]{1,4}\\s*集|全集|正片|高清版?|完整版|HD|BD|TC|HDTS))\\s*$",
                    "").trim();
            if (next.equals(value)) break;
            value = next;
        }
        String compact = value.replaceAll("[\\s_·:：-]+", "").toLowerCase(Locale.US);
        if (compact.isEmpty() || compact.length() < 2 || compact.length() > 80) return "";
        if (GENERIC_TITLES.contains(compact)) return "";
        if (compact.matches("[a-z0-9.-]+\\.[a-z]{2,}")) return "";
        return value;
    }

    static int inferEpisodeFromTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.isEmpty()) return 0;
        Matcher m = EPISODE_IN_TITLE_ONLY.matcher(rawTitle);
        if (m.find()) {
            int n = parsePositiveInt(m.group(1));
            if (n > 0 && n <= 300) return n;
        }
        return 0;
    }

    static String normalizedStatus(JsonObject root) {
        String status = str(root, "status").toLowerCase(Locale.US);
        if (!status.isEmpty()) return status;
        if (!str(root, "stream_url").isEmpty() || !str(root, "url").isEmpty()) return "ready";
        JsonArray cands = optArray(root, "candidates");
        if ((cands != null && cands.size() > 0) || optObj(root, "selected") != null) return "choose";
        return "";
    }

    static boolean sameProgramme(String expected, String actual) {
        String left = programmeTitle(expected);
        String right = programmeTitle(actual);
        return !left.isEmpty() && left.equals(right);
    }

    static String programmeTitle(String value) {
        if (value == null) return "";
        return normalizeChineseSeasons(value.trim())
                .replaceAll("(?i)(?:第)?[0-9]+(?:集|话|期|part)$", "")
                .replaceAll("[\\s_·:：-]+", "")
                .toLowerCase(Locale.US);
    }

    static String normalizeChineseSeasons(String value) {
        if (value == null || value.isEmpty()) return "";
        Matcher m = CHINESE_SEASON_NUMERAL_PATTERN.matcher(value);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            int n = parseChineseNumeral(m.group(1));
            if (n > 0) {
                m.appendReplacement(sb, "第" + n + m.group(2));
            } else {
                m.appendReplacement(sb, Matcher.quoteReplacement(m.group(0)));
            }
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static int parseChineseNumeral(String text) {
        if (text == null || text.isEmpty()) return 0;
        if ("十".equals(text)) return 10;
        int tens = 0;
        int ones = 0;
        int tenIdx = text.indexOf('十');
        if (tenIdx >= 0) {
            String left = text.substring(0, tenIdx);
            String right = text.substring(tenIdx + 1);
            tens = left.isEmpty() ? 1 : chineseDigit(left);
            ones = right.isEmpty() ? 0 : chineseDigit(right);
            return tens > 0 && (right.isEmpty() || ones > 0) ? tens * 10 + ones : 0;
        }
        return text.length() == 1 ? chineseDigit(text) : 0;
    }

    private static int chineseDigit(String s) {
        switch (s) {
            case "一": return 1;
            case "二": return 2;
            case "三": return 3;
            case "四": return 4;
            case "五": return 5;
            case "六": return 6;
            case "七": return 7;
            case "八": return 8;
            case "九": return 9;
            default: return 0;
        }
    }

    private static boolean isSequelMismatch(String expected, String actual) {
        String e = seasonMarker(expected);
        String a = seasonMarker(actual);
        return !e.isEmpty() && !a.isEmpty() && !e.equals(a);
    }

    private static String seasonMarker(String value) {
        if (value == null || value.isEmpty()) return "";
        String norm = normalizeChineseSeasons(value);
        Matcher m = SEASON_NUMERAL_PATTERN.matcher(norm);
        return m.find() ? "s" + m.group(1) : "";
    }

    private static boolean hasExtraMarker(String value) {
        return value != null && !value.isEmpty() && EXTRA_CONTENT_PATTERN.matcher(value).find();
    }

    private static boolean isAnimationLabel(String value) {
        if (value == null) return false;
        String norm = value.trim().toLowerCase(Locale.US);
        return "anime".equals(norm) || "animation".equals(norm) || "cartoon".equals(norm)
                || "动漫".equals(norm) || "动画".equals(norm) || "中国动漫".equals(norm)
                || "国产动漫".equals(norm) || "国创".equals(norm);
    }

    private static boolean isSyntheticList(List<EpisodeOption> options) {
        for (EpisodeOption opt : options) {
            if (opt.synthetic || opt.episode > SYNTHETIC_EPISODE_THRESHOLD) return true;
        }
        return false;
    }

    private static boolean isVarietyExtraLabel(String value) {
        return value != null && !value.isEmpty() && VARIETY_EXTRA_OPTION_PATTERN.matcher(value).find();
    }

    private static boolean yearsWithinOne(String y1, String y2) {
        int a = parsePositiveInt(y1);
        int b = parsePositiveInt(y2);
        return a > 0 && b > 0 && Math.abs(a - b) <= 1;
    }

    static String extractYear(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = YEAR_PATTERN.matcher(text);
        return m.find() ? m.group(0) : "";
    }

    private static String detectSimplePlatform(String url) {
        if (url == null) return "";
        String lower = url.toLowerCase(Locale.US);
        if (lower.contains("sohu.com")) return "sohu";
        if (lower.contains("le.com")) return "letv";
        if (lower.contains("bilibili.com") || lower.contains("b23.tv")) return "bilibili";
        if (lower.contains("v.qq.com")) return "tencent";
        if (lower.contains("iqiyi.com") || lower.contains("iq.com")) return "iqiyi";
        if (lower.contains("youku.com")) return "youku";
        if (lower.contains("mgtv.com")) return "mgtv";
        return "";
    }

    private static String readBoundedUtf8(InputStream in, int maxBytes) throws IOException {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                int remain = maxBytes - total;
                if (remain <= 0) break;
                int write = Math.min(n, remain);
                out.write(buf, 0, write);
                total += write;
                if (total >= maxBytes) break;
            }
            return new String(out.toByteArray(), UTF_8);
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String htmlDecodeBasic(String s) {
        return s.replace("&amp;", "&")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&nbsp;", " ");
    }

    private static String queryParam(URI uri, String key) {
        String raw = uri.getRawQuery();
        if (raw == null || raw.isEmpty()) return "";
        try {
            for (String part : raw.split("&")) {
                String[] pair = part.split("=", 2);
                if (pair.length == 2 && key.equals(URLDecoder.decode(pair[0], "UTF-8"))) {
                    return URLDecoder.decode(pair[1], "UTF-8");
                }
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static String urlEncode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8").replace("+", "%20").replace("%7E", "~");
        } catch (Exception impossible) {
            return "";
        }
    }

    private static boolean isHttpUrl(String url) {
        if (url == null) return false;
        String lower = url.toLowerCase(Locale.US);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return "";
        JsonElement el = obj.get(key);
        return el.isJsonPrimitive() ? el.getAsString().trim() : "";
    }

    private static boolean bool(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return false;
        JsonElement el = obj.get(key);
        if (!el.isJsonPrimitive()) return false;
        if (el.getAsJsonPrimitive().isBoolean()) return el.getAsBoolean();
        String s = el.getAsString().trim();
        return "true".equalsIgnoreCase(s) || "1".equals(s);
    }

    private static JsonObject optObj(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonObject()) return null;
        return obj.getAsJsonObject(key);
    }

    private static JsonArray optArray(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || !obj.get(key).isJsonArray()) return null;
        return obj.getAsJsonArray(key);
    }

    private static long positiveLong(JsonElement el) {
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return 0L;
        try {
            long n = el.getAsLong();
            return n > 0L ? n : 0L;
        } catch (Throwable ignored) {
            try {
                return parsePositiveLong(el.getAsString().trim());
            } catch (Throwable ignored2) {
                return 0L;
            }
        }
    }

    private static long parsePositiveLong(String s) {
        if (s == null || s.isEmpty()) return 0L;
        try {
            long n = Long.parseLong(s);
            return n > 0L ? n : 0L;
        } catch (NumberFormatException e) {
            return 0L;
        }
    }

    private static int parsePositiveInt(String s) {
        if (s == null || s.isEmpty()) return 0;
        try {
            int n = Integer.parseInt(s);
            return n > 0 ? n : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static final class Candidate {
        final String contentId;
        final String title;
        final String year;
        final String category;
        final boolean matchesSource;
        final int score;

        Candidate(String contentId, String title, String year, String category,
                  boolean matchesSource, int score) {
            this.contentId = contentId;
            this.title = title == null ? "" : title;
            this.year = year == null ? "" : year;
            this.category = category == null ? "" : category;
            this.matchesSource = matchesSource;
            this.score = score;
        }
    }

    static final class EpisodeOption {
        final long episode;
        final String label;
        final String selectionKey;
        final boolean synthetic;
        final Long episodeNumber;
        final boolean manualOnly;

        EpisodeOption(long episode, String label, String selectionKey,
                      boolean synthetic, Long episodeNumber, boolean manualOnly) {
            this.episode = episode;
            this.label = label == null ? "" : label;
            this.selectionKey = selectionKey == null ? "" : selectionKey;
            this.synthetic = synthetic;
            this.episodeNumber = episodeNumber;
            this.manualOnly = manualOnly;
        }

        static EpisodeOption simple(long ep) {
            return new EpisodeOption(ep, "", "", false, null, false);
        }
    }
}
