package com.github.tvbox.osc.finder;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.bean.AbsSortJson;
import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.util.LOG;
import com.google.gson.JsonParser;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * 验证一个配置地址「是不是真的能用」。
 *
 * <p>三层验证，代价与置信度成正比：
 * <ol>
 *     <li><b>能下载 + 能解密 + 能解析</b>：得到站点列表</li>
 *     <li><b>有可用的采集站</b>：type 0/1/4 且至少 1 个</li>
 *     <li><b>站点真的有响应</b>：抽样请求拿分类，进一步取列表 → 详情，
 *         确认能拿到播放地址</li>
 * </ol>
 *
 * <p>第 3 层只抽样前几个站（默认 3 个）并受总时间预算约束。
 * 验证的目的是判断「这个源值不值得保存」，不是给它做体检报告。
 *
 * <p><b>安全约束</b>（务必遵守）：
 * <ul>
 *     <li>绝不调用 {@code ApiConfig.parseJson()}——它会清空用户当前配置</li>
 *     <li>绝不调用 {@code ApiConfig.loadJar()} / {@code getCSP()}——
 *         那会下载并用 DexClassLoader 执行远程 jar，等于执行陌生代码</li>
 *     <li>只验证 type 0/1/4 的采集站；type 3 爬虫只计数，不碰</li>
 * </ul>
 */
public final class FinderProbe {

    private final int maxSites;
    private final long budgetMs;
    private final int requestTimeoutSeconds;

    public FinderProbe(SourceIndex.Probe cfg) {
        this.maxSites = cfg == null ? 3 : cfg.getMaxSitesPerConfig();
        this.budgetMs = cfg == null ? 25000L : cfg.getBudgetMs();
        this.requestTimeoutSeconds = cfg == null ? 10 : cfg.getRequestTimeoutSeconds();
    }

    /** 验证一个候选。 */
    public Finding probe(String name, String url, String origin, String originDetail) {
        long start = System.currentTimeMillis();
        Finding finding = Finding.of(name, url, origin, originDetail);
        try {
            // ---------- L1：下载 + 解密 + 解析 ----------
            FinderResult fetched = fetchConfigResult(url);
            if (!fetched.isOk()) {
                finding.setUsable(false);
                finding.setNotFound(fetched.isNotFound());
                finding.setMessage(fetched.isNotFound()
                        ? "配置不存在（404）" : "配置下载失败");
                return finish(finding, start);
            }
            String raw = fetched.getData();
            if (raw != null && !raw.trim().isEmpty()) {
                // 已成功拿到 HTTP 200 正文，后续即便解析失败也不必再切镜像重下同一份内容
                finding.setConfigFetched(true);
            }
            ConfigSniffer.Sniffed sniffed = ConfigSniffer.parse(raw, null);
            if (sniffed == null) {
                finding.setUsable(false);
                finding.setMessage("配置解析失败（可能已加密或格式不对）");
                return finish(finding, start);
            }

            // 多仓：逐条线路试，直到找到一条能用的
            if (sniffed.isMultiRepo()) {
                ConfigSniffer.Sniffed resolved = resolveMultiRepo(sniffed, finding, url);
                if (resolved == null) {
                    finding.setUsable(false);
                    finding.setMessage("多仓线路均不可用");
                    return finish(finding, start);
                }
                sniffed = resolved;
            }

            // ---------- L2：筛选采集站 ----------
            List<SourceBean> cms = sniffed.cmsSites();
            finding.setSiteCount(cms.size());
            // 爬虫站只计数, 绝不加载(加载 jar = 远程代码执行, 见 docs/实现方案.md §4.5)
            int spiders = sniffed.spiderSiteCount();
            finding.setSpiderSiteCount(spiders);
            if (cms.isEmpty()) {
                finding.setUsable(false);
                finding.setMessage("没有可用的采集站"
                        + (spiders > 0 ? "（含 " + spiders + " 个爬虫站，探针不加载远程代码）" : ""));
                return finish(finding, start);
            }

            // ---------- L3：抽样验证站点真实响应 ----------
            verifySites(finding, cms);
        } catch (Throwable th) {
            finding.setUsable(false);
            finding.setMessage("验证异常：" + th.getClass().getSimpleName() + " " + brief(th.getMessage()));
        }
        return finish(finding, start);
    }

    // ---------------- 多仓 ----------------

    /**
     * 多仓配置：按顺序尝试各条线路，返回第一条含可用采集站的。
     *
     * <p>最多试 5 条，避免线路全挂时卡太久。
     *
     * <p>命中后会把 {@link Finding} 的地址<b>回写成选中的那条线路</b>。多仓壳子本身
     * 只有 {@code urls}/{@code storeHouse}、没有 sites，若仍保存壳子地址，用户点
     * 「使用」加载到的就是一份空配置。
     *
     * @param parentUrl 多仓壳子自己的地址，用来解析线路里的相对路径
     */
    private ConfigSniffer.Sniffed resolveMultiRepo(ConfigSniffer.Sniffed multi, Finding finding,
                                                   String parentUrl) {
        int tried = 0;
        StringBuilder errors = new StringBuilder();
        for (ConfigSniffer.Line line : multi.lines) {
            if (tried >= 5) {
                break;
            }
            tried++;
            try {
                String lineUrl = resolveAgainst(line.url, parentUrl);
                String raw = fetchConfig(lineUrl);
                if (raw == null) {
                    errors.append(line.name).append("：下载失败；");
                    continue;
                }
                ConfigSniffer.Sniffed one = ConfigSniffer.parse(raw, null);
                if (one == null) {
                    errors.append(line.name).append("：解析失败；");
                    continue;
                }
                if (!one.cmsSites().isEmpty()) {
                    finding.setUrl(lineUrl);
                    finding.setOrigin(Finding.ORIGIN_MULTI);
                    finding.setMessage("多仓自动选中线路："
                            + (line.name == null || line.name.isEmpty() ? lineUrl : line.name));
                    return one;
                }
                errors.append(line.name).append("：无采集站；");
            } catch (Throwable th) {
                errors.append(line.name).append("：").append(th.getClass().getSimpleName()).append("；");
            }
        }
        finding.setMessage("多仓线路均不可用（已试 " + tried + " 条）：" + errors);
        return null;
    }

    /**
     * 把线路地址按父配置地址解析成绝对地址。
     *
     * <p>TVBox 多仓配置里 {@code ./99188.json}、{@code ../x/y.json}、{@code 99188.json}
     * 这类相对写法很常见（qist/tvbox 的 {@code 0707.json} 就是 {@code ./99188.json}），
     * 而 {@link FinderHttp} 只认 {@code http} 开头的地址，原样传过去必然「URL 非法」。
     *
     * <p>纯字符串处理，不用 {@code java.net.URL}：老版本 Android 上它对非标准
     * scheme（如 {@code assets://}）会抛 MalformedURLException。
     */
    static String resolveAgainst(String child, String parent) {
        if (child == null) {
            return null;
        }
        String c = child.trim();
        // 已是绝对地址（含 scheme，也涵盖 TVBox 特有的 github://、assets://）
        if (c.isEmpty() || c.contains("://") || parent == null) {
            return c;
        }
        String p = parent.trim();
        int schemeEnd = p.indexOf("://");
        if (schemeEnd < 0) {
            return c;
        }
        int pathStart = p.indexOf('/', schemeEnd + 3);
        if (pathStart < 0) {
            return p + "/" + (c.startsWith("/") ? c.substring(1) : c);
        }
        // scheme://host/（含结尾斜杠）
        String authority = p.substring(0, pathStart + 1);
        // 父配置所在目录，不含结尾斜杠
        String rest = p.substring(pathStart + 1);
        int lastSlash = rest.lastIndexOf('/');
        String dir = lastSlash < 0 ? "" : rest.substring(0, lastSlash);
        if (c.startsWith("/")) {
            return authority + c.substring(1);
        }
        // 按段消解 ./ 与 ../，避免在字符串上回溯切斜杠出错
        List<String> segs = new ArrayList<>();
        for (String s : dir.split("/")) {
            if (!s.isEmpty()) {
                segs.add(s);
            }
        }
        for (String s : c.split("/")) {
            if (s.isEmpty() || ".".equals(s)) {
                continue;
            }
            if ("..".equals(s)) {
                if (!segs.isEmpty()) {
                    segs.remove(segs.size() - 1);
                }
                continue;
            }
            segs.add(s);
        }
        return authority + join(segs, "/");
    }

    // ---------------- L3：站点抽样 ----------------

    private void verifySites(Finding finding, List<SourceBean> sites) {
        long deadline = System.currentTimeMillis() + budgetMs;
        int verified = 0;
        int categories = -1;
        int items = -1;
        int playAttempts = 0;
        boolean playable = false;
        List<String> okNames = new ArrayList<>();
        List<String> okApis = new ArrayList<>();
        StringBuilder failed = new StringBuilder();

        int limit = Math.min(maxSites, sites.size());
        for (int i = 0; i < limit; i++) {
            if (System.currentTimeMillis() > deadline) {
                failed.append("（验证超时，只查了 ").append(i).append('/').append(limit).append(" 个站）");
                break;
            }
            SourceBean site = sites.get(i);
            List<MovieSort.SortData> classes = fetchCategories(site);
            if (classes == null || classes.isEmpty()) {
                failed.append(site.getName()).append("：无分类；");
                continue;
            }
            verified++;
            okNames.add(site.getName());
            if (site.getApi() != null && !site.getApi().isEmpty()) {
                okApis.add(site.getApi());
            }
            if (categories < 0) {
                categories = classes.size();
            }
            // 最多深挖前 2 个可用站判断能否播放，兼顾速度与容错（避免第 1 个站详情慢导致误判）
            if (!playable && playAttempts < 2) {
                playAttempts++;
                PlayProbe probe = probePlayable(site, classes.get(0));
                if (probe.items > items) {
                    items = probe.items;
                }
                if (probe.playable) {
                    playable = true;
                }
            }
        }

        finding.setVerifiedSites(verified);
        finding.setVerifiedSiteApis(okApis);
        finding.setCategoryCount(categories);
        finding.setItemCount(items);
        finding.setPlayable(playable);
        finding.setSampleSites(okNames.isEmpty() ? null : join(okNames, "、"));
        finding.setUsable(verified > 0);

        if (verified == 0) {
            finding.setMessage("采集站都没有响应：" + failed);
        } else if (!playable) {
            finding.setMessage("能取到分类，但抽样没拿到播放地址");
        }
    }

    /** 「能不能播」的深挖结果。 */
    private static final class PlayProbe {
        final int items;
        final boolean playable;

        PlayProbe(int items, boolean playable) {
            this.items = items;
            this.playable = playable;
        }
    }

    /**
     * 取分类列表。
     *
     * <p>请求方式与 A 的 {@code SourceViewModel.getSort()} 对 type 0/1 一致：
     * 就是裸 GET 站点 api（不带参数），返回分类信息。
     */
    private List<MovieSort.SortData> fetchCategories(SourceBean site) {
        FinderResult result = FinderHttp.get(site.getApi(), null, requestTimeoutSeconds);
        if (!result.isOk()) {
            return null;
        }
        List<MovieSort.SortData> parsed = parseCategories(site.getType(), result.getData());
        if (parsed != null && !parsed.isEmpty()) {
            return parsed;
        }
        // 部分 MacCMS JSON 采集站裸 GET 不返回分类，补试一次 ?ac=list
        if (site.getType() == 1 && site.getApi() != null && !site.getApi().contains("ac=")) {
            String sep = site.getApi().contains("?") ? "&" : "?";
            FinderResult retry = FinderHttp.get(site.getApi() + sep + "ac=list", null, requestTimeoutSeconds);
            if (retry.isOk()) {
                parsed = parseCategories(1, retry.getData());
                if (parsed != null && !parsed.isEmpty()) {
                    return parsed;
                }
            }
        }
        return null;
    }

    private static List<MovieSort.SortData> parseCategories(int type, String body) {
        try {
            AbsSortXml sort;
            if (type == 0) {
                sort = parseXml(body);
            } else {
                sort = parseJson(body);
            }
            if (sort == null || sort.classes == null || sort.classes.sortList == null) {
                return null;
            }
            return sort.classes.sortList;
        } catch (Throwable th) {
            return null;
        }
    }

    /**
     * 取分类第一页影片列表 → 提取真实影片 vod_id → 详情 → 看有没有播放地址。
     *
     * <p>之前误把分类 id 传给 {@code ids=}，导致很多正常站点查不到影片而被误判为不可播放。
     * 改为与 {@code SourceViewModel} 一致的两步探测；若列表接口本身已带播放地址则直接判定可播。
     */
    private PlayProbe probePlayable(SourceBean site, MovieSort.SortData category) {
        if (category == null || category.id == null || category.id.trim().isEmpty()) {
            return new PlayProbe(0, false);
        }
        try {
            String ac = site.getType() == 0 ? "videolist" : "detail";
            String encCat = java.net.URLEncoder.encode(category.id, "UTF-8");
            String listUrl = buildCmsActionUrl(site.getApi(), ac, "t=" + encCat, "pg=1");
            if (listUrl == null) {
                return new PlayProbe(0, false);
            }
            FinderResult listResult = FinderHttp.get(listUrl, null, requestTimeoutSeconds);
            if (!listResult.isOk()) {
                return new PlayProbe(0, false);
            }
            String listBody = listResult.getData();
            if (listBody == null || listBody.trim().isEmpty()) {
                return new PlayProbe(0, false);
            }
            if (looksPlayable(listBody)) {
                return new PlayProbe(1, true);
            }
            String vodId = extractFirstVodId(listBody);
            if (vodId == null || vodId.isEmpty()) {
                return new PlayProbe(0, false);
            }
            String detailUrl = buildCmsActionUrl(site.getApi(), ac,
                    "ids=" + java.net.URLEncoder.encode(vodId, "UTF-8"));
            if (detailUrl == null) {
                return new PlayProbe(1, false);
            }
            FinderResult detailResult = FinderHttp.get(detailUrl, null, requestTimeoutSeconds);
            if (!detailResult.isOk()) {
                return new PlayProbe(1, false);
            }
            String detailBody = detailResult.getData();
            boolean playable = detailBody != null && looksPlayable(detailBody);
            return new PlayProbe(1, playable);
        } catch (Throwable th) {
            return new PlayProbe(0, false);
        }
    }

    /**
     * 构造 MacCMS 采集站动作 URL，替换或移除已有的 {@code ac=...} 参数，避免出现
     * {@code ?ac=list&ac=detail} 导致服务端按第一个 {@code ac=list} 返回无播放地址的列表。
     */
    static String buildCmsActionUrl(String api, String action, String... extraParams) {
        if (api == null || api.trim().isEmpty()) {
            return null;
        }
        String trimmed = api.trim();
        int q = trimmed.indexOf('?');
        String base = q >= 0 ? trimmed.substring(0, q) : trimmed;
        StringBuilder kept = new StringBuilder();
        if (q >= 0 && q + 1 < trimmed.length()) {
            String query = trimmed.substring(q + 1);
            int hashIdx = query.indexOf('#');
            if (hashIdx >= 0) {
                query = query.substring(0, hashIdx);
            }
            for (String part : query.split("&")) {
                if (part.isEmpty()) {
                    continue;
                }
                int eq = part.indexOf('=');
                String key = (eq >= 0 ? part.substring(0, eq) : part).trim();
                if ("ac".equalsIgnoreCase(key)) {
                    continue;
                }
                if (kept.length() > 0) {
                    kept.append('&');
                }
                kept.append(part);
            }
        }
        StringBuilder out = new StringBuilder(base).append('?');
        if (kept.length() > 0) {
            out.append(kept).append('&');
        }
        out.append("ac=").append(action);
        if (extraParams != null) {
            for (String param : extraParams) {
                if (param != null && !param.isEmpty()) {
                    out.append('&').append(param);
                }
            }
        }
        return out.toString();
    }

    /** 从 JSON 或 XML 列表响应中提取第一部影片的 vod_id。 */
    static String extractFirstVodId(String body) {
        if (body == null || body.isEmpty()) {
            return "";
        }
        String trimmed = body.trim();
        if (trimmed.startsWith("{")) {
            try {
                com.google.gson.JsonElement root = JsonParser.parseString(trimmed);
                if (root.isJsonObject()) {
                    com.google.gson.JsonObject obj = root.getAsJsonObject();
                    if (obj.has("list") && obj.get("list").isJsonArray()) {
                        com.google.gson.JsonArray list = obj.getAsJsonArray("list");
                        for (com.google.gson.JsonElement el : list) {
                            if (!el.isJsonObject()) continue;
                            com.google.gson.JsonObject item = el.getAsJsonObject();
                            if (item.has("vod_id") && !item.get("vod_id").isJsonNull()) {
                                String id = item.get("vod_id").getAsString().trim();
                                if (!id.isEmpty()) return id;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // XML: <video><id>12345</id>...
        java.util.regex.Matcher xml = java.util.regex.Pattern
                .compile("<video>[\\s\\S]*?<id>\\s*([^<\\s]+)\\s*</id>", java.util.regex.Pattern.CASE_INSENSITIVE)
                .matcher(trimmed);
        if (xml.find()) {
            return xml.group(1).trim();
        }
        return "";
    }

    /**
     * 粗判详情响应里有没有播放地址。
     *
     * <p>这里刻意不做完整解析——A 的 {@code AbsJson} / {@code AbsXml} 解析
     * 依赖 XStream 与具体字段结构，而探针只需要一个「有没有播放地址」的信号。
     * 宁可宽松（false positive 多）也不要严格（把好源误杀）。
     */
    private static boolean looksPlayable(String body) {
        if (body == null || body.isEmpty()) {
            return false;
        }
        String lower = body.toLowerCase();
        if (lower.contains("vod_play_url") || lower.contains("\"play_url\"")
                || lower.contains("vod_play_from") || lower.contains("\"url\"")) {
            // 再确认一下不是空值
            return !(lower.contains("\"vod_play_url\":\"\"") || lower.contains("\"play_url\":\"\""));
        }
        return false;
    }

    // ---------------- 解析 ----------------

    /** 解析 XML 分类响应（复用 A 的 XStream 配置）。 */
    private static AbsSortXml parseXml(String xml) {
        if (xml == null || xml.trim().isEmpty()) {
            return null;
        }
        try {
            XStream xstream = new XStream(new DomDriver());
            xstream.autodetectAnnotations(true);
            xstream.processAnnotations(AbsSortXml.class);
            xstream.ignoreUnknownElements();
            AbsSortXml data = (AbsSortXml) xstream.fromXML(xml);
            if (data != null && data.classes != null && data.classes.sortList == null) {
                data.classes.sortList = new ArrayList<>();
            }
            return data;
        } catch (Throwable th) {
            return null;
        }
    }

    /** 解析 JSON 分类响应（复用 A 的 {@link AbsSortJson}）。 */
    private static AbsSortXml parseJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            com.google.gson.JsonObject obj = JsonParser.parseString(json).getAsJsonObject();
            AbsSortJson sortJson = new com.google.gson.Gson().fromJson(
                    obj, new com.google.gson.reflect.TypeToken<AbsSortJson>() {
                    }.getType());
            return sortJson == null ? null : sortJson.toAbsSortXml();
        } catch (Throwable th) {
            return null;
        }
    }

    // ---------------- 下载 ----------------

    /**
     * 取配置文本；失败返回 null。
     *
     * <p>支持 {@code assets://} 协议读内置配置——这样「内置兜底源」不依赖网络，
     * 断网也有东西可验证。
     */
    private String fetchConfig(String url) {
        FinderResult result = fetchConfigResult(url);
        return result.isOk() ? result.getData() : null;
    }

    /**
     * 同上，但保留失败细节（HTTP 状态码），让调用方能区分「404 确定不存在」
     * 与「网络不通 / 超时」——前者换镜像也是白等。
     */
    private FinderResult fetchConfigResult(String url) {
        if (url == null || url.trim().isEmpty()) {
            return FinderResult.fail("地址为空");
        }
        String s = url.trim();
        if (s.startsWith("assets://")) {
            String text = readAsset(s.substring("assets://".length()));
            return text == null ? FinderResult.fail("读取内置配置失败") : FinderResult.ok(text);
        }
        return FinderHttp.get(s, null, Math.max(FinderHttp.DEFAULT_TIMEOUT_SECONDS, requestTimeoutSeconds));
    }

    /** 读 assets 里的文本文件。 */
    private String readAsset(String path) {
        if (path == null || path.isEmpty()) {
            return null;
        }
        try (InputStream in = App.getInstance().getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable th) {
            LOG.e("读取内置配置失败: " + path);
            return null;
        }
    }

    // ---------------- 工具 ----------------

    private static Finding finish(Finding finding, long start) {
        finding.setLatencyMs(System.currentTimeMillis() - start);
        LOG.i("验证 " + finding.getUrl() + " → "
                + (finding.isUsable() ? "可用" : "不可用")
                + "（" + finding.getLatencyMs() + "ms）"
                + (finding.getMessage() == null ? "" : " " + finding.getMessage()));
        return finding;
    }

    private static String brief(String message) {
        if (message == null) {
            return "";
        }
        String one = message.replace('\n', ' ').trim();
        return one.length() > 60 ? one.substring(0, 60) + "…" : one;
    }

    private static String join(List<String> items, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : items) {
            if (sb.length() > 0) {
                sb.append(sep);
            }
            sb.append(s);
        }
        return sb.toString();
    }
}
