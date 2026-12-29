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
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** 查找并校验可独立使用的直播源；不使用点播采集站验证。 */
public final class LiveSourceFinder {
    private static final int MAX_CANDIDATES = 18;
    private static final int MAX_REMOTE_REPOS = 4;
    private static final int SAMPLE_CHANNELS = 24;
    private static final int MAX_VERIFIED_CHANNELS = 16;
    private static final int MAX_PLAYLIST_CHANNELS = 64;
    private static final int MAX_URLS_PER_CHANNEL = 4;
    private static final int PROBE_THREADS = 12;
    private static final int STREAM_TIMEOUT_SECONDS = 3;
    private static final long VERIFY_TIMEOUT_MS = 9000L;
    private static final long PLAYLIST_VERIFY_TIMEOUT_MS = 24000L;
    private static final int MAX_NESTED_LIVES_DEPTH = 2;
    private static final String[] MAINLAND_REGIONS = {
            "北京", "上海", "天津", "重庆", "河北", "山西", "辽宁", "吉林",
            "黑龙江", "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南",
            "湖北", "湖南", "广东", "海南", "四川", "贵州", "云南", "陕西",
            "甘肃", "青海", "内蒙古", "广西", "西藏", "宁夏", "新疆", "深圳",
            "厦门", "延边", "康巴", "兵团", "三沙", "长沙", "广州", "南京",
            "杭州", "武汉", "成都", "西安", "沈阳", "哈尔滨", "济南", "郑州",
            "福州", "合肥", "昆明", "贵阳", "南宁", "兰州", "西宁", "银川"
    };

    public interface Progress {
        void onStage(String message);
    }

    public static final class Candidate {
        private String name;
        private String url;
        private int channels;
        private int verifiedStreams;
        private int sourceRank;
        private int mainlandChannels;
        private int preferredChannels;
        private int mainlandVerifiedStreams;
        private String localUrl;
        private long savedAt;

        public Candidate() {
        }

        Candidate(String name, String url, int channels, int verifiedStreams) {
            this(name, url, channels, verifiedStreams, 0, 0, 0, verifiedStreams);
        }

        Candidate(String name, String url, int channels, int verifiedStreams, int sourceRank) {
            this(name, url, channels, verifiedStreams, sourceRank,
                    0, 0, verifiedStreams);
        }

        Candidate(String name, String url, int channels, int verifiedStreams,
                  int sourceRank, int mainlandChannels, int preferredChannels,
                  int mainlandVerifiedStreams) {
            this.name = name;
            this.url = url;
            this.channels = channels;
            this.verifiedStreams = verifiedStreams;
            this.sourceRank = sourceRank;
            this.mainlandChannels = mainlandChannels;
            this.preferredChannels = preferredChannels;
            this.mainlandVerifiedStreams = mainlandVerifiedStreams;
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

        public int getVerifiedStreams() {
            return verifiedStreams;
        }

        public int getMainlandChannels() {
            return mainlandChannels;
        }

        public int getPreferredChannels() {
            return preferredChannels;
        }

        public int getMainlandVerifiedStreams() {
            return mainlandVerifiedStreams;
        }

        public String getLocalUrl() {
            return localUrl == null ? "" : localUrl;
        }

        public long getSavedAt() {
            return savedAt;
        }

        public boolean isSaved() {
            return localUrl != null && !localUrl.isEmpty();
        }

        /** 已保存源直接使用本地文件；未保存候选用远端地址。 */
        public String getVisitUrl() {
            return isSaved() ? localUrl : url;
        }

        /** 配置可能保存原地址或本地地址，两者都指向同一条直播源。 */
        public boolean matchesUrl(String currentUrl) {
            String current = currentUrl == null ? "" : currentUrl.trim();
            if (current.isEmpty()) return false;
            if (current.equals(getVisitUrl())) return true;
            String remote = url == null ? "" : url.trim();
            return (remote.startsWith("http://") || remote.startsWith("https://"))
                    && (current.equals(remote)
                    || current.equals(LiveSourceStore.urlFor(remote)));
        }

        /** 用已保存到本地的直播表构造列表项，不触发网络。 */
        public static Candidate saved(String name, String remoteUrl, String localUrl,
                                     int channels, int verifiedStreams,
                                     int mainlandVerifiedStreams,
                                     int preferredChannels, long savedAt) {
            Candidate candidate = new Candidate(name, remoteUrl, channels,
                    verifiedStreams, 0, mainlandVerifiedStreams,
                    preferredChannels, mainlandVerifiedStreams);
            candidate.localUrl = localUrl;
            candidate.savedAt = savedAt;
            return candidate;
        }

        /** 保留在线抽检结果，同时标记本地已经保存了这份播放表。 */
        public Candidate withLocalUrl(String localUrl, long savedAt) {
            Candidate candidate = new Candidate(name, url, channels,
                    verifiedStreams, sourceRank, mainlandChannels,
                    preferredChannels, mainlandVerifiedStreams);
            candidate.localUrl = localUrl;
            candidate.savedAt = savedAt;
            return candidate;
        }

        public boolean isPlayable() {
            return verifiedStreams > 0;
        }
    }

    /** 已保存直播表的本地统计，不发起任何网络请求。 */
    public static final class PlaylistSummary {
        private final int channels;
        private final int mainlandChannels;
        private final int preferredChannels;

        PlaylistSummary(int channels, int mainlandChannels, int preferredChannels) {
            this.channels = channels;
            this.mainlandChannels = mainlandChannels;
            this.preferredChannels = preferredChannels;
        }

        public int getChannels() {
            return channels;
        }

        public int getMainlandChannels() {
            return mainlandChannels;
        }

        public int getPreferredChannels() {
            return preferredChannels;
        }
    }

    private static final class StreamChoice {
        final String url;
        final String original;

        StreamChoice(String url, String original) {
            this.url = url;
            this.original = original;
        }
    }

    private static final class ChannelCandidate {
        final JsonObject group;
        final JsonObject channel;
        final String name;
        final Map<String, String> headers;
        final List<StreamChoice> choices;
        final int order;
        final int tier;

        ChannelCandidate(JsonObject group, JsonObject channel, String name,
                         Map<String, String> headers, List<StreamChoice> choices, int order) {
            this.group = group;
            this.channel = channel;
            this.name = name;
            this.headers = headers;
            this.choices = choices;
            this.order = order;
            this.tier = channelTier(name, groupName(group),
                    stringValue(channel, "tvg-id", ""));
        }
    }

    private static final class VerifiedChannel {
        final ChannelCandidate candidate;
        final StreamChoice choice;

        VerifiedChannel(ChannelCandidate candidate, StreamChoice choice) {
            this.candidate = candidate;
            this.choice = choice;
        }
    }

    private static final class PlayableResult {
        final int totalChannels;
        final JsonArray groups;
        final int verifiedChannels;
        final int mainlandChannels;
        final int preferredChannels;
        final int mainlandVerifiedChannels;

        PlayableResult(int totalChannels, JsonArray groups, int verifiedChannels,
                       int mainlandChannels, int preferredChannels,
                       int mainlandVerifiedChannels) {
            this.totalChannels = totalChannels;
            this.groups = groups;
            this.verifiedChannels = verifiedChannels;
            this.mainlandChannels = mainlandChannels;
            this.preferredChannels = preferredChannels;
            this.mainlandVerifiedChannels = mainlandVerifiedChannels;
        }
    }

    private final LiveSourceIndex index;
    private final Context appContext;

    public LiveSourceFinder(Context context) {
        this(context.getApplicationContext(),
                LiveSourceIndex.fromAssets(context.getApplicationContext()));
    }

    public LiveSourceFinder(LiveSourceIndex index) {
        this(null, index);
    }

    private LiveSourceFinder(Context context, LiveSourceIndex index) {
        this.appContext = context;
        this.index = index == null ? new LiveSourceIndex() : index;
    }

    public List<Candidate> discover(boolean includeGithub, Progress progress) {
        return discover(includeGithub, progress, false);
    }

    /** 与点播找源一致，逐条保存验证结果；完成后可直接从本地列表切换。 */
    public List<Candidate> discoverAndSave(boolean includeGithub, Progress progress) {
        return discover(includeGithub, progress, true);
    }

    private List<Candidate> discover(boolean includeGithub, Progress progress,
                                     boolean saveSources) {
        Map<String, String> sources = new LinkedHashMap<>();
        for (LiveSourceIndex.Entry entry : index.getSources()) {
            addUnique(sources, entry.getUrl(), entry.getName());
        }
        if (includeGithub && index.getGithub().isEnabled()) {
            discoverGithub(sources, progress);
        }

        List<Candidate> usable = new ArrayList<>();
        int sourceRank = 0;
        int done = 0;
        for (Map.Entry<String, String> source : sources.entrySet()) {
            if (done >= MAX_CANDIDATES) {
                break;
            }
            done++;
            stage(progress, "正在校验直播源 " + done + "/"
                    + Math.min(sources.size(), MAX_CANDIDATES) + "：" + source.getValue());
            Candidate candidate = probe(source.getKey(), source.getValue(), sourceRank++,
                    saveSources);
            if (candidate != null) {
                usable.add(candidate);
            }
        }
        Collections.sort(usable, new Comparator<Candidate>() {
            @Override
            public int compare(Candidate a, Candidate b) {
                return compareCandidates(a, b);
            }
        });
        return usable;
    }

    /**
     * 默认优先中国大陆可用源：先看已实测可用的大陆流，再看 CCTV/省卫视覆盖，
     * 最后才看总可用数和索引顺序。纯海外有效源仍保留，只是排在后面。
     */
    static int compareCandidates(Candidate a, Candidate b) {
        int playable = Boolean.compare(b.isPlayable(), a.isPlayable());
        if (playable != 0) {
            return playable;
        }
        int mainlandVerifiedA = Math.min(
                a.getMainlandVerifiedStreams(), MAX_VERIFIED_CHANNELS);
        int mainlandVerifiedB = Math.min(
                b.getMainlandVerifiedStreams(), MAX_VERIFIED_CHANNELS);
        if (mainlandVerifiedA != mainlandVerifiedB) {
            return Integer.compare(mainlandVerifiedB, mainlandVerifiedA);
        }
        int preferred = Integer.compare(
                Math.min(b.getPreferredChannels(), MAX_PLAYLIST_CHANNELS),
                Math.min(a.getPreferredChannels(), MAX_PLAYLIST_CHANNELS));
        if (preferred != 0) {
            return preferred;
        }
        int verifiedA = Math.min(a.getVerifiedStreams(), MAX_VERIFIED_CHANNELS);
        int verifiedB = Math.min(b.getVerifiedStreams(), MAX_VERIFIED_CHANNELS);
        if (verifiedA != verifiedB) {
            return Integer.compare(verifiedB, verifiedA);
        }
        return Integer.compare(a.sourceRank, b.sourceRank);
    }

    Candidate probe(String url, String displayName, int sourceRank) {
        return probe(url, displayName, sourceRank, false);
    }

    private Candidate probe(String url, String displayName, int sourceRank,
                            boolean saveSource) {
        if (url == null || url.trim().isEmpty()) {
            return null;
        }
        FinderResult result = GithubMirrorFetcher.fetchText(url.trim(), 12);
        if (!result.isOk()) {
            return null;
        }
        // 入库时一次完成频道验证，直接复用结果，避免应用时再次下载和抽检。
        PlayableResult playable = evaluate(result.getData(),
                saveSource ? MAX_PLAYLIST_CHANNELS : SAMPLE_CHANNELS,
                saveSource ? MAX_PLAYLIST_CHANNELS : MAX_VERIFIED_CHANNELS,
                saveSource ? PLAYLIST_VERIFY_TIMEOUT_MS : VERIFY_TIMEOUT_MS);
        if (playable.totalChannels <= 0) {
            LOG.w("直播源未解析出频道，忽略：" + url);
            return null;
        }
        if (playable.verifiedChannels <= 0) {
            LOG.w("直播源没有可访问的抽样流，忽略：" + url);
            return null;
        }
        String safeName = displayName == null || displayName.trim().isEmpty()
                ? nameFor(url) : displayName.trim();
        Candidate candidate = new Candidate(safeName, url.trim(), playable.totalChannels,
                playable.verifiedChannels, sourceRank, playable.mainlandChannels,
                playable.preferredChannels, playable.mainlandVerifiedChannels);
        if (saveSource && appContext != null) {
            LiveSourceStore.SavedSource saved = LiveSourceStore.saveVerified(
                    appContext, safeName, url.trim(), playable.groups.toString());
            if (saved != null) {
                return candidate.withLocalUrl(saved.getLocalUrl(), saved.getSavedAt());
            }
            LOG.w("直播源验证通过但保存失败：" + url);
        }
        return candidate;
    }

    /** 返回只包含已抽检可播放频道的 JSON 直播表；没有可用频道时返回 null。 */
    static String buildPlayablePlaylist(String content) {
        PlayableResult result = evaluate(content, MAX_PLAYLIST_CHANNELS,
                MAX_PLAYLIST_CHANNELS, PLAYLIST_VERIFY_TIMEOUT_MS);
        return result.verifiedChannels > 0 ? result.groups.toString() : null;
    }

    /** 抽样真实频道流，避免只验证“列表能解析”却选中整表失效的源。 */
    static int countReachableStreams(String content, int limit) {
        if (limit <= 0) {
            return 0;
        }
        PlayableResult result = evaluate(content, Math.max(limit, 3), limit,
                VERIFY_TIMEOUT_MS);
        return result.verifiedChannels;
    }

    private static PlayableResult evaluate(String content, int sampleCount,
                                           int maxVerified, long verifyTimeoutMs) {
        JsonArray groups = collectGroups(content);
        int totalChannels = countGroupChannels(groups);
        List<ChannelCandidate> channels = uniqueChannels(flattenChannels(groups));
        int mainlandChannels = 0;
        int preferredChannels = 0;
        for (ChannelCandidate channel : channels) {
            if (channel.tier > 0) {
                mainlandChannels++;
            }
            if (channel.tier >= 2) {
                preferredChannels++;
            }
        }
        if (channels.isEmpty() || totalChannels <= 0 || sampleCount <= 0) {
            return new PlayableResult(totalChannels, new JsonArray(), 0,
                    mainlandChannels, preferredChannels, 0);
        }
        List<ChannelCandidate> selected = selectSampleChannels(channels, sampleCount);
        List<VerifiedChannel> verified = verifyChannels(selected, maxVerified,
                verifyTimeoutMs);
        JsonArray playableGroups = buildPlayableGroups(verified);
        int mainlandVerified = 0;
        for (VerifiedChannel item : verified) {
            if (item.candidate.tier > 0) {
                mainlandVerified++;
            }
        }
        return new PlayableResult(totalChannels, playableGroups,
                countGroupChannels(playableGroups), mainlandChannels,
                preferredChannels, mainlandVerified);
    }

    private static List<ChannelCandidate> flattenChannels(JsonArray groups) {
        List<ChannelCandidate> result = new ArrayList<>();
        if (groups == null) {
            return result;
        }
        int order = 0;
        for (JsonElement groupElement : groups) {
            if (!groupElement.isJsonObject()) {
                continue;
            }
            JsonObject group = groupElement.getAsJsonObject();
            JsonElement channelsElement = group.get("channels");
            if (channelsElement == null || !channelsElement.isJsonArray()) {
                continue;
            }
            for (JsonElement channelElement : channelsElement.getAsJsonArray()) {
                if (!channelElement.isJsonObject()) {
                    continue;
                }
                JsonObject channel = channelElement.getAsJsonObject();
                String name = stringValue(channel, "name", "").trim();
                if (name.isEmpty()) {
                    continue;
                }
                List<StreamChoice> choices = streamChoices(channel);
                if (choices.isEmpty()) {
                    continue;
                }
                result.add(new ChannelCandidate(group, channel, name,
                        headersFor(channel), choices, order++));
            }
        }
        return result;
    }

    private static List<StreamChoice> streamChoices(JsonObject channel) {
        List<StreamChoice> choices = new ArrayList<>();
        JsonElement urlsElement = channel.get("urls");
        if (urlsElement == null || !urlsElement.isJsonArray()) {
            return choices;
        }
        for (JsonElement urlElement : urlsElement.getAsJsonArray()) {
            if (!urlElement.isJsonPrimitive()) {
                continue;
            }
            String original = urlElement.getAsString().trim();
            String streamUrl = stripSourceName(original);
            if (!streamUrl.startsWith("http://") && !streamUrl.startsWith("https://")) {
                continue;
            }
            boolean duplicate = false;
            for (StreamChoice choice : choices) {
                if (streamUrl.equals(choice.url)) {
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                choices.add(new StreamChoice(streamUrl, original));
                if (choices.size() >= MAX_URLS_PER_CHANNEL) {
                    break;
                }
            }
        }
        return choices;
    }

    private static Map<String, String> headersFor(JsonObject channel) {
        Map<String, String> headers = new HashMap<>();
        JsonElement headerElement = channel.get("header");
        if (headerElement != null && headerElement.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry
                    : headerElement.getAsJsonObject().entrySet()) {
                if (entry.getValue().isJsonPrimitive()) {
                    headers.put(entry.getKey(), entry.getValue().getAsString());
                }
            }
        }
        putHeader(headers, "User-Agent", stringValue(channel, "ua", ""));
        putHeader(headers, "Referer", stringValue(channel, "referer", ""));
        putHeader(headers, "Origin", stringValue(channel, "origin", ""));
        return headers;
    }

    private static void putHeader(Map<String, String> headers, String key, String value) {
        if (value != null && !value.trim().isEmpty()) {
            headers.put(key, value.trim());
        }
    }

    private static List<ChannelCandidate> uniqueChannels(
            List<ChannelCandidate> all) {
        List<ChannelCandidate> unique = new ArrayList<>();
        if (all == null || all.isEmpty()) {
            return unique;
        }
        Map<String, Boolean> seen = new HashMap<>();
        for (ChannelCandidate candidate : all) {
            String key = normalizeChannelKey(candidate.name);
            if (key.isEmpty() || seen.containsKey(key)) {
                continue;
            }
            seen.put(key, Boolean.TRUE);
            unique.add(candidate);
        }
        return unique;
    }

    private static List<ChannelCandidate> selectSampleChannels(
            List<ChannelCandidate> all, int limit) {
        List<ChannelCandidate> sampled = new ArrayList<>();
        if (all == null || all.isEmpty() || limit <= 0) {
            return sampled;
        }
        List<ChannelCandidate> cctv = new ArrayList<>();
        List<ChannelCandidate> province = new ArrayList<>();
        List<ChannelCandidate> mainlandOther = new ArrayList<>();
        List<ChannelCandidate> other = new ArrayList<>();
        for (ChannelCandidate candidate : all) {
            if (candidate.tier >= 3) {
                cctv.add(candidate);
            } else if (candidate.tier == 2) {
                province.add(candidate);
            } else if (candidate.tier == 1) {
                mainlandOther.add(candidate);
            } else {
                other.add(candidate);
            }
        }

        int cctvLimit = Math.min(cctv.size(), Math.max(1, (limit + 1) / 2));
        addCandidates(sampled, cctv, cctvLimit);
        addCandidates(sampled, province, limit - sampled.size());
        addCandidates(sampled, mainlandOther, limit - sampled.size());
        addCandidates(sampled, other, limit - sampled.size());
        return sampled;
    }

    private static void addCandidates(List<ChannelCandidate> out,
                                      List<ChannelCandidate> source, int limit) {
        if (limit <= 0) {
            return;
        }
        int added = 0;
        for (ChannelCandidate candidate : source) {
            if (added >= limit) {
                break;
            }
            out.add(candidate);
            added++;
        }
    }

    static int channelTier(String name, String group, String tvgId) {
        String value = normalizeForMatch(name);
        if (value.contains("CCTV") || value.contains("央视")
                || value.contains("中央") || value.contains("CGTN")
                || value.contains("CETV")) {
            return 3;
        }
        String groupValue = normalizeForMatch(group);
        boolean excludedGroup = groupValue.contains("港澳台")
                || groupValue.contains("香港") || groupValue.contains("澳门")
                || groupValue.contains("台湾") || groupValue.contains("海外")
                || groupValue.contains("HONGKONG") || groupValue.contains("TAIWAN")
                || groupValue.contains("MACAU") || groupValue.contains("OVERSEAS");
        if (!excludedGroup && value.contains("卫视")) {
            return 2;
        }
        if (!excludedGroup
                && (groupValue.contains("央视频道") || groupValue.contains("大陆")
                || groupValue.contains("国内") || groupValue.contains("中国")
                || groupValue.contains("地方频道") || groupValue.contains("卫视频道"))) {
            return groupValue.contains("央视") ? 3
                    : (groupValue.contains("卫视") ? 2 : 1);
        }
        String id = tvgId == null ? "" : tvgId.toUpperCase(Locale.ROOT);
        if (id.contains(".CN") || id.startsWith("CCTV")) {
            return 1;
        }
        for (String region : MAINLAND_REGIONS) {
            if (value.contains(region)) {
                return 1;
            }
        }
        return 0;
    }

    private static String normalizeForMatch(String text) {
        return text == null ? "" : text.toUpperCase(Locale.ROOT)
                .replace(" ", "").replace("-", "").replace("_", "");
    }

    static String normalizeChannelKey(String name) {
        if (name == null) {
            return "";
        }
        String key = stripBrackets(name).toUpperCase(Locale.ROOT)
                .replace(" ", "").replace("-", "").replace("_", "")
                .replace("·", "").replace("高清", "").replace("超清", "")
                .replace("标清", "").replace("蓝光", "").replace("频道", "");
        int cctvIndex = key.indexOf("CCTV");
        if (cctvIndex >= 0) {
            String tail = key.substring(cctvIndex + 4);
            if (tail.startsWith("4K")) {
                return "CCTV4K";
            }
            if (tail.startsWith("8K")) {
                return "CCTV8K";
            }
            int digits = 0;
            while (digits < tail.length()
                    && Character.isDigit(tail.charAt(digits))) {
                digits++;
            }
            if (digits > 0) {
                int number = 0;
                for (int i = 0; i < digits; i++) {
                    number = number * 10 + (tail.charAt(i) - '0');
                }
                boolean plus = digits < tail.length() && tail.charAt(digits) == '+';
                return "CCTV" + number + (plus ? "+" : "");
            }
        }
        if (key.startsWith("BRTV")) {
            key = key.substring(4);
        } else if (key.startsWith("BTV")) {
            key = key.substring(3);
        }
        return key;
    }

    private static String stripBrackets(String input) {
        StringBuilder out = new StringBuilder();
        int round = 0;
        int square = 0;
        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);
            if (ch == '(' || ch == '（') {
                round++;
                continue;
            }
            if (ch == ')' || ch == '）') {
                if (round > 0) round--;
                continue;
            }
            if (ch == '[' || ch == '【') {
                square++;
                continue;
            }
            if (ch == ']' || ch == '】') {
                if (square > 0) square--;
                continue;
            }
            if (round == 0 && square == 0) {
                out.append(ch);
            }
        }
        return out.toString();
    }

    private static List<VerifiedChannel> verifyChannels(
            List<ChannelCandidate> selected, final int maxVerified,
            long timeoutMs) {
        List<VerifiedChannel> verified = new ArrayList<>();
        if (selected == null || selected.isEmpty() || maxVerified <= 0) {
            return verified;
        }
        int poolSize = Math.min(PROBE_THREADS, selected.size());
        ExecutorService executor = Executors.newFixedThreadPool(poolSize);
        List<java.util.concurrent.Callable<VerifiedChannel>> tasks = new ArrayList<>();
        try {
            for (final ChannelCandidate candidate : selected) {
                tasks.add(new java.util.concurrent.Callable<VerifiedChannel>() {
                    @Override
                    public VerifiedChannel call() {
                        for (StreamChoice choice : candidate.choices) {
                            FinderResult probe = FinderHttp.probeStream(
                                    choice.url, candidate.headers, STREAM_TIMEOUT_SECONDS);
                            if (probe.isOk()) {
                                return new VerifiedChannel(candidate, choice);
                            }
                        }
                        return null;
                    }
                });
            }

            List<Future<VerifiedChannel>> futures = executor.invokeAll(
                    tasks, Math.max(1000L, timeoutMs), TimeUnit.MILLISECONDS);
            for (Future<VerifiedChannel> future : futures) {
                if (future.isCancelled()) {
                    continue;
                }
                try {
                    VerifiedChannel item = future.get();
                    if (item != null) {
                        verified.add(item);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            executor.shutdownNow();
        }

        Collections.sort(verified, new Comparator<VerifiedChannel>() {
            @Override
            public int compare(VerifiedChannel a, VerifiedChannel b) {
                int tier = Integer.compare(b.candidate.tier, a.candidate.tier);
                if (tier != 0) {
                    return tier;
                }
                return Integer.compare(a.candidate.order, b.candidate.order);
            }
        });
        if (verified.size() > maxVerified) {
            return new ArrayList<>(verified.subList(0, maxVerified));
        }
        return verified;
    }

    private static JsonArray buildPlayableGroups(List<VerifiedChannel> verified) {
        JsonArray result = new JsonArray();
        Map<String, JsonObject> groups = new LinkedHashMap<>();
        Map<String, Boolean> channelKeys = new HashMap<>();
        for (VerifiedChannel item : verified) {
            ChannelCandidate candidate = item.candidate;
            String groupName = groupName(candidate.group);
            String key = normalizeChannelKey(candidate.name);
            if (key.isEmpty()) {
                key = candidate.name;
            }
            if (channelKeys.containsKey(key)) {
                continue;
            }
            channelKeys.put(key, Boolean.TRUE);

            JsonObject outGroup = groups.get(groupName);
            if (outGroup == null) {
                outGroup = new JsonObject();
                outGroup.addProperty("group", groupName);
                outGroup.add("channels", new JsonArray());
                groups.put(groupName, outGroup);
                result.add(outGroup);
            }
            JsonObject outChannel = candidate.channel.deepCopy();
            JsonArray urls = new JsonArray();
            urls.add(item.choice.original);
            outChannel.add("urls", urls);
            outGroup.getAsJsonArray("channels").add(outChannel);
        }
        return result;
    }

    private static String groupName(JsonObject group) {
        return stringValue(group, "group", TxtSubscribe.DEFAULT_GROUP_NAME);
    }

    private static JsonArray collectGroups(String content) {
        JsonArray result = new JsonArray();
        collectGroupsInto(content, result, 0);
        return result;
    }

    private static void collectGroupsInto(String content, JsonArray out, int depth) {
        String text = trimBom(content);
        if (text.isEmpty()) {
            return;
        }
        if (text.startsWith("{")) {
            try {
                JsonElement root = JsonParser.parseString(text);
                if (root.isJsonObject() && root.getAsJsonObject().has("lives")
                        && root.getAsJsonObject().get("lives").isJsonArray()) {
                    if (depth >= MAX_NESTED_LIVES_DEPTH) {
                        return;
                    }
                    JsonArray lives = root.getAsJsonObject().getAsJsonArray("lives");
                    JsonArray inline = TxtSubscribe.parseToJsonArray(lives.toString());
                    if (inline != null) {
                        for (JsonElement element : inline) {
                            if (!element.isJsonObject()) {
                                continue;
                            }
                            JsonArray single = new JsonArray();
                            single.add(element.deepCopy());
                            if (countGroupChannels(single) > 0) {
                                out.add(element.deepCopy());
                            }
                        }
                    }
                    for (JsonElement element : lives) {
                        if (!element.isJsonObject()) {
                            continue;
                        }
                        String nested = stringValue(element.getAsJsonObject(), "url", "");
                        if (!nested.startsWith("http://") && !nested.startsWith("https://")) {
                            continue;
                        }
                        FinderResult fetched = GithubMirrorFetcher.fetchText(nested, 12);
                        if (fetched.isOk()) {
                            collectGroupsInto(fetched.getData(), out, depth + 1);
                        }
                    }
                    return;
                }
            } catch (Throwable ignored) {
            }
        }
        try {
            JsonArray parsed = TxtSubscribe.parseToJsonArray(text);
            if (parsed != null) {
                for (JsonElement element : parsed) {
                    if (element.isJsonObject()) {
                        out.add(element.deepCopy());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 纯解析函数：返回可供播放器使用的频道地址数量。 */
    public static int countChannels(String content) {
        return countGroupChannels(collectGroups(content));
    }

    private static int countGroupChannels(JsonArray groups) {
        int count = 0;
        if (groups == null) {
            return 0;
        }
        for (JsonElement groupElement : groups) {
            if (!groupElement.isJsonObject()) {
                continue;
            }
            JsonElement channelsElement = groupElement.getAsJsonObject().get("channels");
            if (channelsElement == null || !channelsElement.isJsonArray()) {
                continue;
            }
            for (JsonElement channelElement : channelsElement.getAsJsonArray()) {
                if (!channelElement.isJsonObject()) {
                    continue;
                }
                JsonElement urlsElement = channelElement.getAsJsonObject().get("urls");
                if (urlsElement != null && urlsElement.isJsonArray()) {
                    count += urlsElement.getAsJsonArray().size();
                }
            }
        }
        return count;
    }

    public static boolean hasReachableStream(String content) {
        return evaluate(content, 8, 2, 6000L).verifiedChannels > 0;
    }

    /** 仅解析本地播放表，返回频道和央视/卫视数量；用于设置页零网络展示。 */
    public static PlaylistSummary summarizePlaylist(String content) {
        JsonArray groups = collectGroups(content);
        List<ChannelCandidate> channels = uniqueChannels(flattenChannels(groups));
        int mainland = 0;
        int preferred = 0;
        for (ChannelCandidate channel : channels) {
            if (channel.tier > 0) {
                mainland++;
            }
            if (channel.tier >= 2) {
                preferred++;
            }
        }
        return new PlaylistSummary(channels.size(), mainland, preferred);
    }

    private void discoverGithub(Map<String, String> sources, Progress progress) {
        LiveSourceIndex.Discovery cfg = index.getGithub();
        Map<String, String[]> repos = new LinkedHashMap<>();
        // 与点播共用 bdnb.cn 等索引站；只使用直播查询词和直播仓库筛选。
        if (appContext != null) {
            SourceIndex sourceIndex = SourceIndex.fromAssets(appContext);
            new IndexSiteStore(appContext).apply(sourceIndex);
            List<SourceIndex.IndexSite> sites = sourceIndex.indexSites();
            for (int s = 0; s < sites.size() && repos.size() < MAX_REMOTE_REPOS; s++) {
                SourceIndex.IndexSite site = sites.get(s);
                int queryLimit = Math.min(3, cfg.getQueries().size());
                for (int q = 0; q < queryLimit && repos.size() < MAX_REMOTE_REPOS; q++) {
                    String query = cfg.getQueries().get(q);
                    stage(progress, "搜索 " + site.getName() + "（索引站）：" + query);
                    SearchIndexScanner.Result result = SearchIndexScanner.searchLive(
                            site, query, MAX_REMOTE_REPOS - repos.size());
                    if (!result.isOk()) {
                        LOG.w("直播索引站搜索失败（" + site.getName() + "）："
                                + result.message());
                        break;
                    }
                    for (RepoScanner.Repo repo : result.repos()) {
                        if (repos.size() >= MAX_REMOTE_REPOS) {
                            break;
                        }
                        String[] value = new String[]{repo.fullName(),
                                repo.branch() == null || repo.branch().isEmpty()
                                        ? "main" : repo.branch()};
                        if (!repos.containsKey(value[0])) {
                            repos.put(value[0], value);
                        }
                    }
                }
            }
        }
        for (String query : cfg.getQueries()) {
            if (repos.size() >= MAX_REMOTE_REPOS) {
                break;
            }
            stage(progress, "搜索直播源仓库：" + query);
            for (String[] repo : searchRepositories(query,
                    MAX_REMOTE_REPOS - repos.size())) {
                if (repos.size() >= MAX_REMOTE_REPOS) {
                    break;
                }
                if (!repos.containsKey(repo[0])) {
                    repos.put(repo[0], repo);
                }
            }
        }
        for (String[] repo : repos.values()) {
            for (String filename : cfg.getFilenames()) {
                addUnique(sources,
                        "https://raw.githubusercontent.com/" + repo[0]
                                + "/" + repo[1] + "/" + filename,
                        repo[0] + "/" + filename);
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
        FinderResult result = GithubMirrorFetcher.fetchText(endpoint,
                Collections.singletonMap("Accept", "application/vnd.github+json"),
                FinderHttp.PROBE_TIMEOUT_SECONDS);
        if (!result.isOk()) {
            return repos;
        }
        for (RepoScanner.Repo repo : SearchIndexScanner.filterLiveRepos(
                SearchIndexScanner.parseRepos(result.getData(), max * 2), max)) {
            repos.add(new String[]{repo.fullName(),
                    repo.branch() == null || repo.branch().isEmpty() ? "main" : repo.branch()});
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

    private static void addUnique(Map<String, String> sources, String url, String name) {
        if (url != null && url.trim().startsWith("http")) {
            String trimmed = url.trim();
            if (!sources.containsKey(trimmed)) {
                sources.put(trimmed, name == null || name.trim().isEmpty()
                        ? nameFor(trimmed) : name.trim());
            }
        }
    }

    private static String nameFor(String url) {
        int slash = url.lastIndexOf('/');
        return slash >= 0 && slash + 1 < url.length() ? url.substring(slash + 1) : url;
    }

    private static String trimBom(String value) {
        if (value == null) {
            return "";
        }
        String text = value.trim();
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1).trim();
        }
        return text;
    }

    private static String stripSourceName(String url) {
        int split = url.indexOf('$');
        return split > 0 ? url.substring(0, split).trim() : url;
    }

    private static String stringValue(JsonObject object, String key, String fallback) {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()) {
            return fallback;
        }
        try {
            return object.get(key).getAsString();
        } catch (Throwable ignored) {
            return fallback;
        }
    }

    private static void stage(Progress progress, String message) {
        LOG.i("[直播找源] " + message);
        if (progress != null) {
            progress.onStage(message);
        }
    }
}
