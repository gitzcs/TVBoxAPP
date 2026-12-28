package com.github.tvbox.osc.finder;

import android.content.Context;

import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.live.TxtSubscribe;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 查找并校验可独立使用的直播源；不使用点播采集站验证。 */
public final class LiveSourceFinder {
    private static final int MAX_CANDIDATES = 18;
    private static final int MAX_REMOTE_REPOS = 4;

    public interface Progress {
        void onStage(String message);
    }

    public static final class Candidate {
        private final String name;
        private final String url;
        private final int channels;

        Candidate(String name, String url, int channels) {
            this.name = name;
            this.url = url;
            this.channels = channels;
        }

        public String getName() {
            return name;
        }

        public String getUrl() {
            return url;
        }

        public int getChannels() {
            return channels;
        }
    }

    private final LiveSourceIndex index;

    public LiveSourceFinder(Context context) {
        this(LiveSourceIndex.fromAssets(context.getApplicationContext()));
    }

    public LiveSourceFinder(LiveSourceIndex index) {
        this.index = index == null ? new LiveSourceIndex() : index;
    }

    public List<Candidate> discover(boolean includeGithub, Progress progress) {
        Set<String> urls = new LinkedHashSet<>();
        for (LiveSourceIndex.Entry entry : index.getSources()) {
            addUnique(urls, entry.getUrl());
        }
        if (includeGithub && index.getGithub().isEnabled()) {
            discoverGithub(urls, progress);
        }
        List<Candidate> usable = new ArrayList<>();
        int done = 0;
        for (String url : urls) {
            if (done++ >= MAX_CANDIDATES) {
                break;
            }
            stage(progress, "正在校验直播源 " + done + "/" + Math.min(urls.size(), MAX_CANDIDATES));
            Candidate candidate = probe(url);
            if (candidate != null) {
                usable.add(candidate);
            }
        }
        Collections.sort(usable, new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                return b.getChannels() - a.getChannels();
            }
        });
        return usable;
    }

    Candidate probe(String url) {
        if (url == null || url.trim().isEmpty()) {
            return null;
        }
        FinderResult result = GithubMirrorFetcher.fetchText(url.trim(), 12);
        if (!result.isOk()) {
            return null;
        }
        int channels = countChannels(result.getData());
        if (channels <= 0) {
            LOG.w("直播源未解析出频道，忽略：" + url);
            return null;
        }
        return new Candidate(nameFor(url), url.trim(), channels);
    }

    /** 纯解析函数：返回可供播放器使用的频道地址数量。 */
    public static int countChannels(String content) {
        if (content == null || content.trim().isEmpty()) {
            return 0;
        }
        String text = content.trim();
        if (text.charAt(0) == '\uFEFF') {
            text = text.substring(1).trim();
        }
        if (text.startsWith("{")) {
            try {
                JsonElement root = JsonParser.parseString(text);
                if (root.isJsonObject() && root.getAsJsonObject().has("lives")
                        && root.getAsJsonObject().get("lives").isJsonArray()) {
                    int count = 0;
                    for (JsonElement item : root.getAsJsonObject().getAsJsonArray("lives")) {
                        if (!item.isJsonObject()) {
                            continue;
                        }
                        JsonObject live = item.getAsJsonObject();
                        if (!live.has("url") || !live.get("url").isJsonPrimitive()) {
                            continue;
                        }
                        String nested = live.get("url").getAsString().trim();
                        if (nested.startsWith("http")) {
                            FinderResult fetched = GithubMirrorFetcher.fetchText(nested, 12);
                            if (fetched.isOk()) {
                                count += countTextChannels(fetched.getData());
                            }
                        }
                    }
                    if (count > 0) {
                        return count;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return countTextChannels(text);
    }

    private static int countTextChannels(String content) {
        JsonArray groups = TxtSubscribe.parseToJsonArray(content);
        int count = 0;
        for (JsonElement group : groups) {
            if (!group.isJsonObject()) {
                continue;
            }
            JsonElement channels = group.getAsJsonObject().get("channels");
            if (channels == null || !channels.isJsonArray()) {
                continue;
            }
            for (JsonElement channel : channels.getAsJsonArray()) {
                if (!channel.isJsonObject()) {
                    continue;
                }
                JsonElement urls = channel.getAsJsonObject().get("urls");
                if (urls != null && urls.isJsonArray()) {
                    count += urls.getAsJsonArray().size();
                }
            }
        }
        return count;
    }

    private void discoverGithub(Set<String> urls, Progress progress) {
        LiveSourceIndex.Discovery cfg = index.getGithub();
        Set<String> repos = new LinkedHashSet<>();
        for (String query : cfg.getQueries()) {
            if (repos.size() >= MAX_REMOTE_REPOS) {
                break;
            }
            stage(progress, "搜索直播源仓库：" + query);
            for (String[] repo : searchRepositories(query, MAX_REMOTE_REPOS - repos.size())) {
                if (repos.size() >= MAX_REMOTE_REPOS) {
                    break;
                }
                if (!repos.add(repo[0])) {
                    continue;
                }
                for (String filename : cfg.getFilenames()) {
                    addUnique(urls, "https://raw.githubusercontent.com/" + repo[0]
                            + "/" + repo[1] + "/" + filename);
                }
            }
        }
    }

    private static List<String[]> searchRepositories(String query, int max) {
        List<String[]> repos = new ArrayList<>();
        if (query == null || query.trim().isEmpty() || max <= 0) {
            return repos;
        }
        String endpoint = "https://api.github.com/search/repositories?q="
                + encode(query.trim()) + "&sort=stars&per_page="
                + Math.max(1, Math.min(max * 2, 8));
        FinderResult result = FinderHttp.get(endpoint,
                Collections.singletonMap("Accept", "application/vnd.github+json"),
                FinderHttp.PROBE_TIMEOUT_SECONDS);
        if (!result.isOk()) {
            return repos;
        }
        try {
            JsonObject root = JsonParser.parseString(result.getData()).getAsJsonObject();
            JsonArray items = root.getAsJsonArray("items");
            if (items == null) {
                return repos;
            }
            for (JsonElement item : items) {
                if (!item.isJsonObject() || repos.size() >= max) {
                    break;
                }
                JsonObject obj = item.getAsJsonObject();
                if (!obj.has("full_name") || !obj.get("full_name").isJsonPrimitive()) {
                    continue;
                }
                String branch = obj.has("default_branch")
                        && obj.get("default_branch").isJsonPrimitive()
                        ? obj.get("default_branch").getAsString() : "main";
                repos.add(new String[]{obj.get("full_name").getAsString(), branch});
            }
        } catch (Throwable ignored) {
        }
        return repos;
    }

    private static String encode(String value) {
        try {
            return java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20");
        } catch (Throwable ignored) {
            return value.replace(" ", "%20");
        }
    }

    private static void addUnique(Set<String> urls, String url) {
        if (url != null && url.trim().startsWith("http")) {
            urls.add(url.trim());
        }
    }

    private static String nameFor(String url) {
        int slash = url.lastIndexOf('/');
        return slash >= 0 && slash + 1 < url.length() ? url.substring(slash + 1) : url;
    }

    private static void stage(Progress progress, String message) {
        LOG.i("[直播找源] " + message);
        if (progress != null) {
            progress.onStage(message);
        }
    }
}
