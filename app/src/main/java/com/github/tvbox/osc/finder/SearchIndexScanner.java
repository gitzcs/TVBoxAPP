package com.github.tvbox.osc.finder;

import com.github.tvbox.osc.util.LOG;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 从第三方 GitHub 搜索索引站获取仓库元数据。
 *
 * <p>索引站只替代 GitHub Search API 的“发现”阶段。返回的仓库仍会交给
 * {@link RepoScanner} 展开，并由 {@link FinderProbe} 下载配置后验证。
 */
public final class SearchIndexScanner {

    private SearchIndexScanner() {
    }

    public static final class Result {
        private final boolean ok;
        private final List<RepoScanner.Repo> repos;
        private final String message;

        private Result(boolean ok, List<RepoScanner.Repo> repos, String message) {
            this.ok = ok;
            this.repos = repos == null ? Collections.<RepoScanner.Repo>emptyList() : repos;
            this.message = message;
        }

        public boolean isOk() {
            return ok;
        }

        public List<RepoScanner.Repo> repos() {
            return repos;
        }

        public String message() {
            return message;
        }
    }

    public static Result search(SourceIndex.IndexSite site, String query, int max) {
        return search(site, query, max, false);
    }

    /** 用同一索引站搜索直播源仓库，只调整仓库筛选条件。 */
    public static Result searchLive(SourceIndex.IndexSite site, String query, int max) {
        return search(site, query, max, true);
    }

    private static Result search(SourceIndex.IndexSite site, String query, int max,
                                 boolean live) {
        if (site == null || site.getBaseUrl().isEmpty()) {
            return new Result(false, null, "索引站地址为空");
        }
        if (query == null || query.trim().isEmpty() || max <= 0) {
            return new Result(true, null, null);
        }
        FinderResult response = FinderHttp.get(
                searchUrl(site, query, max),
                headers(),
                site.getTimeoutSeconds());
        if (!response.isOk()) {
            LOG.w("索引站搜索失败（" + site.getName() + "）：" + response.getMessage());
            return new Result(false, null, response.getMessage());
        }
        List<RepoScanner.Repo> repos = parseRepos(response.getData(), max * 2);
        repos = live ? filterLiveRepos(repos, max) : filterQualityRepos(repos, max);
        return new Result(true, repos, null);
    }

    /**
     * 过滤明显与 TVBox 点播配置无关的噪声仓库（纯 IPTV 直播列表、刷机/Linux 内核、
     * 纯客户端/插件聚合导航仓），并限制同模板自动生成仓（如 *tvbox-ysc-config）只保留星标最高的一条。
     */
    public static List<RepoScanner.Repo> filterQualityRepos(List<RepoScanner.Repo> repos, int max) {
        if (repos == null || repos.isEmpty() || max <= 0) {
            return new ArrayList<>();
        }
        List<RepoScanner.Repo> sorted = new ArrayList<>();
        for (RepoScanner.Repo repo : repos) {
            if (repo != null && isLikelyConfigRepo(repo.fullName(), repo.description())) {
                sorted.add(repo);
            }
        }
        Collections.sort(sorted, new java.util.Comparator<RepoScanner.Repo>() {
            @Override
            public int compare(RepoScanner.Repo a, RepoScanner.Repo b) {
                return b.stars() > a.stars() ? 1 : (b.stars() < a.stars() ? -1 : 0);
            }
        });
        List<RepoScanner.Repo> out = new ArrayList<>();
        Map<String, Integer> templateCounts = new HashMap<>();
        for (RepoScanner.Repo repo : sorted) {
            if (out.size() >= max) {
                break;
            }
            String template = repoTemplate(repo.fullName());
            if (template != null) {
                Integer existing = templateCounts.get(template);
                int count = existing == null ? 0 : existing;
                if (count >= 1) {
                    continue;
                }
                templateCounts.put(template, count + 1);
            }
            out.add(repo);
        }
        return out;
    }

    /** 判断仓库是否像 TVBox 点播配置仓，排除 IPTV 直播表、硬件固件、App/插件聚合仓。 */
    public static boolean isLikelyConfigRepo(String fullName, String description) {
        if (fullName == null || !validFullName(fullName)) {
            return false;
        }
        String repoName = fullName.substring(fullName.indexOf('/') + 1).toLowerCase(Locale.ROOT);
        String combined = (fullName + " " + (description == null ? "" : description)).toLowerCase(Locale.ROOT);

        // 明显属于硬件刷机 / Linux 内核 / 固件 / 成人 / 插件集合 / 影视 APP 导航
        String[] hardNoise = {
                "rk3528", "rk3566", "rk3588", "s905", "armbian", "openwrt", "coreelec",
                "linux-", "kernel", "firmware", "awesome-", "apk-plugins", "my-tv",
                "channel-sentinel", "tvbox-manager", "catvodspider", "tvbox18",
                "18+", "成人"
        };
        for (String noise : hardNoise) {
            if (combined.contains(noise)) {
                return false;
            }
        }
        // 纯客户端仓库（TVAPP / TVBoxOSC 等）通常不含直连 TVBox JSON 配置
        if ("tvapp".equals(repoName) || "tvboxosc".equals(repoName)) {
            return false;
        }
        // 纯 IPTV 直播源仓库（若仓库名本身不含点播/tvbox 标识则跳过）
        boolean looksIptvOnly = repoName.contains("iptv")
                || (description != null && (combined.contains("iptv") || combined.contains("直播源")
                || combined.contains("m3u")));
        boolean repoNameHasVodHint = repoName.contains("点播") || repoName.contains("vod")
                || repoName.contains("zyjk") || repoName.contains("tvbox-config")
                || repoName.contains("tvbox_config") || repoName.contains("影视仓");
        boolean hasVodHint = repoNameHasVodHint || (!repoName.contains("iptv")
                && (combined.contains("点播") || combined.contains("vod")
                || combined.contains("zyjk") || combined.contains("tvbox-config")
                || combined.contains("tvbox_config") || combined.contains("tvbox配置")
                || combined.contains("tvbox接口") || combined.contains("tvbox 接口")
                || combined.contains("影视仓")));
        if (looksIptvOnly && !hasVodHint) {
            return false;
        }
        return true;
    }

    /**
     * 直播索引使用与点播相同的站点，但不复用“仅点播配置仓”筛选；
     * 这里专门保留 IPTV/M3U/电视直播类仓库，并排除客户端和固件噪声。
     */
    public static boolean isLikelyLiveRepo(String fullName, String description) {
        if (fullName == null || !validFullName(fullName)) {
            return false;
        }
        String combined = (fullName + " " + (description == null ? "" : description))
                .toLowerCase(Locale.ROOT);
        String[] noise = {
                "rk3528", "rk3566", "rk3588", "s905", "armbian", "openwrt",
                "kernel", "firmware", "apk-plugins", "tvbox18", "18+", "成人"
        };
        for (String item : noise) {
            if (combined.contains(item)) {
                return false;
            }
        }
        if (combined.contains("player") && !combined.contains("playlist")
                && !combined.contains("m3u")) {
            return false;
        }
        return combined.contains("iptv") || combined.contains("直播源")
                || combined.contains("电视直播") || combined.contains("m3u")
                || combined.contains("live stream");
    }

    public static List<RepoScanner.Repo> filterLiveRepos(
            List<RepoScanner.Repo> repos, int max) {
        if (repos == null || repos.isEmpty() || max <= 0) {
            return new ArrayList<>();
        }
        List<RepoScanner.Repo> sorted = new ArrayList<>();
        for (RepoScanner.Repo repo : repos) {
            if (repo != null && isLikelyLiveRepo(repo.fullName(), repo.description())) {
                sorted.add(repo);
            }
        }
        Collections.sort(sorted, new java.util.Comparator<RepoScanner.Repo>() {
            @Override
            public int compare(RepoScanner.Repo a, RepoScanner.Repo b) {
                return b.stars() > a.stars() ? 1 : (b.stars() < a.stars() ? -1 : 0);
            }
        });
        return sorted.size() <= max ? sorted : new ArrayList<>(sorted.subList(0, max));
    }

    /** 识别同套自动生成模板的 fork 仓（如 xxx/tvbox-ysc-config），避免多个低星 fork 占满名额。 */
    private static String repoTemplate(String fullName) {
        if (fullName == null) {
            return null;
        }
        String lower = fullName.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/tvbox-ysc-config")) {
            return "tvbox-ysc-config";
        }
        return null;
    }

    static String searchUrl(SourceIndex.IndexSite site, String query, int max) {
        int perPage = Math.min(site.getPerPage(), Math.max(max * 2, 12));
        return site.getBaseUrl() + "/api/search?q=" + RepoScanner.enc(query.trim())
                + "&sort=" + RepoScanner.enc(site.getSort())
                + "&order=" + RepoScanner.enc(site.getOrder())
                + "&page=1&per_page=" + perPage
                + "&scope=github";
    }

    static List<RepoScanner.Repo> parseRepos(String json, int max) {
        if (json == null || json.trim().isEmpty() || max <= 0) {
            return new ArrayList<>();
        }
        try {
            JsonElement rootElement = JsonParser.parseString(json);
            if (!rootElement.isJsonObject()) {
                return new ArrayList<>();
            }
            JsonObject root = rootElement.getAsJsonObject();
            JsonObject data = root;
            if (root.has("data") && root.get("data").isJsonObject()) {
                data = root.getAsJsonObject("data");
            }
            if (root.has("code") && !root.get("code").isJsonNull()
                    && root.get("code").getAsInt() != 0) {
                LOG.w("索引站拒绝搜索：" + string(root, "message"));
                return new ArrayList<>();
            }
            JsonArray items = data.getAsJsonArray("items");
            if (items == null) {
                return new ArrayList<>();
            }
            List<RepoScanner.Repo> out = new ArrayList<>();
            Set<String> seen = new LinkedHashSet<>();
            for (JsonElement item : items) {
                if (out.size() >= max) {
                    break;
                }
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject repo = item.getAsJsonObject();
                String fullName = string(repo, "full_name");
                if (!validFullName(fullName) || !seen.add(fullName)) {
                    continue;
                }
                String branch = string(repo, "default_branch");
                int stars = integer(repo, "stargazers_count");
                out.add(new RepoScanner.Repo(fullName,
                        branch == null || branch.trim().isEmpty() ? "main" : branch,
                        stars, string(repo, "description")));
            }
            return out;
        } catch (Exception e) {
            LOG.w("解析索引站搜索结果失败：" + e.getMessage());
            return new ArrayList<>();
        }
    }

    private static boolean validFullName(String fullName) {
        if (fullName == null) {
            return false;
        }
        String value = fullName.trim();
        int slash = value.indexOf('/');
        return slash > 0 && slash < value.length() - 1
                && value.indexOf('/', slash + 1) < 0;
    }

    private static Map<String, String> headers() {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        return headers;
    }

    private static String string(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return null;
        }
        try {
            return obj.get(key).getAsString();
        } catch (Exception e) {
            return null;
        }
    }

    private static int integer(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return 0;
        }
        try {
            return obj.get(key).getAsInt();
        } catch (Exception e) {
            return 0;
        }
    }
}
