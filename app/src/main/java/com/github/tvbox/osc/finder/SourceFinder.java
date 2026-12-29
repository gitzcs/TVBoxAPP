package com.github.tvbox.osc.finder;

import android.content.Context;

import com.github.tvbox.osc.util.LOG;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import com.github.tvbox.osc.update.UpdateSources;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 「自动找源」总编排：找 → 验 → 给结果。
 *
 * <p>两个通道：
 * <ol>
 *     <li><b>内置索引</b>（{@code assets/source_index.json}）——随包声明搜索参数、
 *         种子仓库和第三方索引站，不内置具体配置</li>
 *     <li><b>GitHub 在线发现</b>——索引站或 GitHub 搜索仓库 → 扫描仓库 → 得到候选地址</li>
 * </ol>
 *
 * <p>所有候选都交给 {@link FinderProbe} 逐个验证，验证通过的才叫「可用」。
 * GitHub 通道失败（限流 / 不通）只记录 {@link Report#note()}，不影响内置通道。
 */
public final class SourceFinder {

    /** 候选总数上限：验证是要发请求的，不能无限膨胀。 */
    private static final int MAX_CANDIDATES = 40;

    /** 验证并发度（兼顾速度与低端设备内存/网络承载）。 */
    private static final int PROBE_THREADS = 4;

    /** 单个候选的验证总超时（秒），兜住「探测预算没算到的卡死」。 */
    private static final long PROBE_TIMEOUT_SECONDS = 90L;

    /** GitHub raw / web / release 地址识别。 */
    private static final Pattern RAW_GITHUB = Pattern.compile(
            "^https?://raw\\.githubusercontent\\.com/([^/]+)/([^/]+)/([^/]+)/(.+)$");
    private static final Pattern WEB_GITHUB = Pattern.compile(
            "^https?://github\\.com/([^/]+)/([^/]+)/(?:raw|blob)/([^/]+)/(.+)$");
    private static final Pattern RELEASE_GITHUB = Pattern.compile(
            "^https?://github\\.com/([^/]+)/([^/]+)/releases/download/(.+)$");
    private static final Pattern API_GITHUB = Pattern.compile(
            "^https?://api\\.github\\.com/.+$");

    /** 进度回调。 */
    public interface Listener {
        /** 阶段提示（搜索中 / 扫描仓库中…）。 */
        void onStage(String stage);

        /** 每验证完一个候选回调一次。 */
        void onFound(Finding finding, int done, int total);
    }

    /** 一次发现的结果。 */
    public static final class Report {
        private final List<Finding> findings;
        private final int candidates;
        private final long costMs;
        private final String note;

        Report(List<Finding> findings, int candidates, long costMs, String note) {
            this.findings = findings == null ? Collections.<Finding>emptyList() : findings;
            this.candidates = candidates;
            this.costMs = costMs;
            this.note = note;
        }

        /** 全部验证结果（含不可用，便于展示「试过了但不行」）。 */
        public List<Finding> all() {
            return findings;
        }

        /** 可用结果，已排序（best 打头）。 */
        public List<Finding> usable() {
            List<Finding> out = new ArrayList<>();
            for (Finding f : rank(findings)) {
                if (f.isUsable()) {
                    out.add(f);
                }
            }
            return out;
        }

        public int candidateCount() {
            return candidates;
        }

        public int usableCount() {
            return usable().size();
        }

        public long costMs() {
            return costMs;
        }

        /** 降级说明；一切正常时为 null。 */
        public String note() {
            return note;
        }

        public String summary() {
            StringBuilder sb = new StringBuilder();
            sb.append("候选 ").append(candidates).append(" 个，可用 ").append(usableCount())
                    .append(" 个，耗时 ").append(costMs / 1000).append("s");
            if (note != null && !note.isEmpty()) {
                sb.append("\n").append(note);
            }
            return sb.toString();
        }
    }

    /** 待验证的候选。 */
    private static final class Candidate {
        final String name;
        final String url;
        final String origin;
        final String originDetail;

        Candidate(String name, String url, String origin, String originDetail) {
            this.name = name;
            this.url = url;
            this.origin = origin;
            this.originDetail = originDetail;
        }
    }

    private final Context appContext;
    private volatile SourceIndex index;
    private volatile FinderProbe probe;

    private volatile ExecutorService pool;

    public SourceFinder(Context context) {
        this.appContext = context == null ? null : context.getApplicationContext();
        SourceIndex loaded = SourceIndex.fromAssets(context);
        new IndexSiteStore(context).apply(loaded);
        this.index = loaded;
        this.probe = new FinderProbe(loaded.probe());
    }

    public SourceFinder(Context context, SourceIndex index) {
        this.appContext = context == null ? null : context.getApplicationContext();
        this.index = index == null ? SourceIndex.fallback() : index;
        this.probe = new FinderProbe(this.index.probe());
    }

    /** 在每轮自动找源开始前重新读取用户自定义索引站。 */
    public synchronized void reloadIndex() {
        if (appContext == null) {
            return;
        }
        SourceIndex loaded = SourceIndex.fromAssets(appContext);
        new IndexSiteStore(appContext).apply(loaded);
        this.index = loaded;
        this.probe = new FinderProbe(loaded.probe());
    }

    public SourceIndex index() {
        return index;
    }

    // ---------------- 发现 ----------------

    public Report discover(boolean includeGithub) {
        return discover(includeGithub, null);
    }

    public Report discover(boolean includeGithub, Listener listener) {
        long start = System.currentTimeMillis();
        List<Candidate> builtInCandidates = new ArrayList<>();
        StringBuilder note = new StringBuilder();
        RoundHealth health = new RoundHealth();

        // 通道 1：内置索引（离线可用）
        for (SourceIndex.Entry e : index.allEntries()) {
            boolean local = e.getUrl().startsWith("assets://");
            add(builtInCandidates, new Candidate(e.getName(), e.getUrl(),
                    local ? Finding.ORIGIN_LOCAL : Finding.ORIGIN_BUILTIN, null));
        }
        stage(listener, "内置索引 " + builtInCandidates.size() + " 条");
        List<Finding> findings = probeCandidates(builtInCandidates, 0, builtInCandidates.size(), listener, health);
        int probedTotal = builtInCandidates.size();

        if (!includeGithub) {
            note.append("已跳过 GitHub/索引站/GitLab/Gitee 在线发现（仅用内置索引）");
        } else {
            // 通道 2：种子仓库扫描与在线发现（索引站/GitHub/GitLab/Gitee）并发启动；
            // 种子先出结果就立刻投入验证，让首次安装十几秒内拿到可用源；
            // 扫描线程池在进入在线候选验证前统一 shutdownNow，避免结束后残留后台请求拖累低端机。
            final List<Candidate> seedCandidates = Collections.synchronizedList(new ArrayList<Candidate>());
            final List<Candidate> githubOnline = Collections.synchronizedList(new ArrayList<Candidate>());
            final List<Candidate> gitlabCandidates = Collections.synchronizedList(new ArrayList<Candidate>());
            final List<Candidate> giteeCandidates = Collections.synchronizedList(new ArrayList<Candidate>());
            final List<String> scanNotes = Collections.synchronizedList(new ArrayList<String>());
            final Set<String> seedRepoNames = new LinkedHashSet<>();
            if (index.github().isEnabled()) {
                for (String spec : index.github().getRepos()) {
                    RepoScanner.Repo seed = RepoScanner.parseSeed(spec);
                    if (seed != null) {
                        seedRepoNames.add(seed.fullName());
                    }
                }
            }
            final Set<String> seenOnlineSeedRepos = new LinkedHashSet<>(seedRepoNames);

            ExecutorService scanPool = Executors.newFixedThreadPool(4, new ThreadFactory() {
                private int seq;

                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "tvbox-finder-scan-" + (++seq));
                    t.setDaemon(true);
                    return t;
                }
            });
            try {
                Future<?> seedFuture = null;
                if (index.github().isEnabled()) {
                    seedFuture = scanPool.submit(new Runnable() {
                        @Override
                        public void run() {
                            StringBuilder localNote = new StringBuilder();
                            collectGithubSeeds(seedCandidates, new LinkedHashSet<String>(), localNote, listener);
                            if (localNote.length() > 0) {
                                scanNotes.add(localNote.toString());
                            }
                        }
                    });
                }
                List<Future<?>> onlineFutures = new ArrayList<>();
                if (index.github().isEnabled()) {
                    onlineFutures.add(scanPool.submit(new Runnable() {
                        @Override
                        public void run() {
                            StringBuilder localNote = new StringBuilder();
                            collectGithubOnline(githubOnline, seenOnlineSeedRepos, localNote, listener);
                            if (localNote.length() > 0) {
                                scanNotes.add(localNote.toString());
                            }
                        }
                    }));
                }
                if (index.gitlab().isEnabled()) {
                    onlineFutures.add(scanPool.submit(new Runnable() {
                        @Override
                        public void run() {
                            StringBuilder localNote = new StringBuilder();
                            collectCodeHost(CodeHostScanner.Platform.GITLAB, index.gitlab(),
                                    gitlabCandidates, localNote, listener);
                            if (localNote.length() > 0) {
                                scanNotes.add(localNote.toString());
                            }
                        }
                    }));
                }
                if (index.gitee().isEnabled()) {
                    onlineFutures.add(scanPool.submit(new Runnable() {
                        @Override
                        public void run() {
                            StringBuilder localNote = new StringBuilder();
                            collectCodeHost(CodeHostScanner.Platform.GITEE, index.gitee(),
                                    giteeCandidates, localNote, listener);
                            if (localNote.length() > 0) {
                                scanNotes.add(localNote.toString());
                            }
                        }
                    }));
                }

                long onlineStart = System.currentTimeMillis();
                if (seedFuture != null) {
                    try {
                        seedFuture.get(12L, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        seedFuture.cancel(true);
                    }
                }

                List<Candidate> seedBatch;
                synchronized (seedCandidates) {
                    seedBatch = seedCandidates.size() > 18
                            ? new ArrayList<>(seedCandidates.subList(0, 18))
                            : new ArrayList<>(seedCandidates);
                }
                if (!seedBatch.isEmpty()) {
                    stage(listener, "优先验证种子仓库 " + seedBatch.size() + " 个候选源");
                    findings.addAll(probeCandidates(seedBatch, probedTotal,
                            probedTotal + seedBatch.size(), listener, health));
                    probedTotal += seedBatch.size();
                }

                long remainingMs = Math.max(2000L, 32000L - (System.currentTimeMillis() - onlineStart));
                long deadline = System.currentTimeMillis() + remainingMs;
                for (Future<?> f : onlineFutures) {
                    long wait = deadline - System.currentTimeMillis();
                    if (wait <= 0L) {
                        f.cancel(true);
                        continue;
                    }
                    try {
                        f.get(wait, TimeUnit.MILLISECONDS);
                    } catch (Exception e) {
                        f.cancel(true);
                    }
                }
            } finally {
                // 所有仓库扫描已收口或超时，立即中断残留扫描线程，避免发现结束后继续耗电/占网
                scanPool.shutdownNow();
            }

            for (String n : scanNotes) {
                if (n != null && !n.isEmpty()) {
                    appendNote(note, n);
                }
            }

            List<Candidate> extraCandidates = new ArrayList<>();
            List<Candidate> ghSnap;
            List<Candidate> glSnap;
            List<Candidate> geSnap;
            synchronized (githubOnline) {
                ghSnap = new ArrayList<>(githubOnline);
            }
            synchronized (gitlabCandidates) {
                glSnap = new ArrayList<>(gitlabCandidates);
            }
            synchronized (giteeCandidates) {
                geSnap = new ArrayList<>(giteeCandidates);
            }
            LOG.i("[找源] 在线扫描汇总：GitHub=" + ghSnap.size()
                    + "，GitLab=" + glSnap.size() + "，Gitee=" + geSnap.size());
            mergePlatformCandidates(extraCandidates, ghSnap, glSnap, geSnap);
            // 过滤掉已在种子阶段验证过的重复 URL
            Set<String> alreadyProbed = new LinkedHashSet<>();
            for (Finding f : findings) {
                if (f != null && f.getUrl() != null) {
                    alreadyProbed.add(f.getUrl());
                }
            }
            List<Candidate> dedupedExtra = new ArrayList<>();
            for (Candidate c : extraCandidates) {
                if (!alreadyProbed.contains(c.url)
                        && dedupedExtra.size() + probedTotal < MAX_CANDIDATES + 16) {
                    dedupedExtra.add(c);
                    alreadyProbed.add(c.url);
                }
            }
            int maxExtra = Math.max(0, MAX_CANDIDATES - probedTotal);
            if (dedupedExtra.size() > maxExtra) {
                dedupedExtra = new ArrayList<>(dedupedExtra.subList(0, maxExtra));
            }
            if (!dedupedExtra.isEmpty()) {
                findings.addAll(probeCandidates(dedupedExtra, probedTotal,
                        probedTotal + dedupedExtra.size(), listener, health));
                probedTotal += dedupedExtra.size();
            }
        }

        long cost = System.currentTimeMillis() - start;
        Report report = new Report(findings, probedTotal, cost,
                note.length() == 0 ? null : note.toString());
        LOG.i("自动找源完成：" + report.summary().replace('\n', ' '));
        return report;
    }

    private List<Finding> probeCandidates(List<Candidate> candidates, int offset,
                                          int total, Listener listener, final RoundHealth health) {
        if (candidates.isEmpty()) return new ArrayList<>();
        stage(listener, "开始验证 " + candidates.size() + " 个候选源");
        List<Future<Finding>> futures = new ArrayList<>(candidates.size());
        for (final Candidate c : candidates) {
            futures.add(pool().submit(new Callable<Finding>() {
                @Override
                public Finding call() {
                    return probeCandidate(c, health);
                }
            }));
        }

        List<Finding> findings = new ArrayList<>(candidates.size());
        for (int i = 0; i < candidates.size(); i++) {
            Candidate c = candidates.get(i);
            Finding f;
            try {
                f = futures.get(i).get(PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            } catch (Exception e) {
                futures.get(i).cancel(true);
                f = Finding.of(c.name, c.url, c.origin, c.originDetail);
                f.setUsable(false);
                f.setMessage("验证超时或被中断（" + e.getClass().getSimpleName() + "）");
            }
            if (f == null) {
                continue;
            }
            findings.add(f);
            if (listener != null) {
                listener.onFound(f, offset + findings.size(), total);
            }
        }
        return findings;
    }

    /** 手动验证单个地址（用户在界面上粘贴地址时用）。 */
    public Finding verify(String url, String name, String origin) {
        if (url == null || url.trim().isEmpty()) {
            Finding f = Finding.of(name, url, origin, null);
            f.setUsable(false);
            f.setMessage("地址为空");
            return f;
        }
        return probe.probe(name == null ? url : name, url.trim(), origin, null);
    }

    /** 单轮扫描的镜像健康度：对失效镜像和直连不可达的 GitHub 做快速熔断，避免反复超时空等。 */
    private static final class RoundHealth {
        private static final int MIRROR_DEAD_THRESHOLD = 2;
        private static final int RAW_FAIL_THRESHOLD = 2;

        private final ConcurrentHashMap<String, AtomicInteger> mirrorFailures = new ConcurrentHashMap<>();
        private final AtomicInteger rawFailures = new AtomicInteger();

        boolean isMirrorDead(String host) {
            if (host == null || host.isEmpty()) return false;
            AtomicInteger count = mirrorFailures.get(host);
            return count != null && count.get() >= MIRROR_DEAD_THRESHOLD;
        }

        void markMirrorFailure(String host) {
            if (host == null || host.isEmpty()) return;
            AtomicInteger count = mirrorFailures.get(host);
            if (count == null) {
                AtomicInteger created = new AtomicInteger();
                AtomicInteger prev = mirrorFailures.putIfAbsent(host, created);
                count = prev != null ? prev : created;
            }
            count.incrementAndGet();
        }

        void markMirrorSuccess(String host) {
            if (host == null || host.isEmpty()) return;
            mirrorFailures.remove(host);
        }

        boolean preferMirrorsFirst() {
            return rawFailures.get() >= RAW_FAIL_THRESHOLD;
        }

        void markRawResult(boolean ok) {
            if (ok) {
                rawFailures.set(0);
            } else {
                rawFailures.incrementAndGet();
            }
        }
    }

    /**
     * 验证一个候选：主地址下载失败时再试 GitHub 加速镜像。
     *
     * <p>两类不重试镜像的快捷路径：
     * <ul>
     *     <li>HTTP 404/410：文件本来就不存在，换所有镜像都一样 404</li>
     *     <li>{@code configFetched == true}：配置已成功下载并解析（只是无采集站或站点已失效），
     *         换镜像拿到的是同一份配置，不再浪费双倍探测时间</li>
     * </ul>
     */
    private Finding probeCandidate(Candidate c, RoundHealth health) {
        String primaryHost = UpdateSources.host(c.url);
        boolean directGithub = UpdateSources.isDirectGitHub(c.url);
        boolean tryMirrorFirst = directGithub && health != null && health.preferMirrorsFirst();
        if (tryMirrorFirst) {
            Finding mirrored = tryMirrors(c, health);
            if (mirrored != null) {
                return mirrored;
            }
        }

        Finding primary = probe.probe(c.name, c.url, c.origin, c.originDetail);
        if (directGithub && health != null) {
            health.markRawResult(primary.isUsable() || primary.isNotFound() || primary.isConfigFetched());
        }
        if (primary.isUsable()) {
            if (health != null && !primaryHost.isEmpty()) {
                health.markMirrorSuccess(primaryHost);
            }
            return primary;
        }
        if (primary.isNotFound() || primary.isConfigFetched()) {
            return primary;
        }
        if (tryMirrorFirst) {
            return primary;
        }
        Finding mirrored = tryMirrors(c, health);
        return mirrored != null ? mirrored : primary;
    }

    private Finding tryMirrors(Candidate c, RoundHealth health) {
        for (String mirror : mirrorsFor(c.url)) {
            String host = UpdateSources.host(mirror);
            if (health != null && health.isMirrorDead(host)) {
                continue;
            }
            Finding mirrored = probe.probe(c.name + "（镜像）", mirror, c.origin, c.originDetail);
            if (mirrored.isUsable()) {
                if (health != null) {
                    health.markMirrorSuccess(host);
                }
                mirrored.setMessage("主地址不可用，已改用加速镜像：" + mirror);
                LOG.i("主地址不可用，加速镜像可用：" + mirror);
                return mirrored;
            }
            if (mirrored.isNotFound() || mirrored.isConfigFetched()) {
                if (health != null) {
                    health.markMirrorSuccess(host);
                }
                // 镜像已明确确认文件不存在或配置内容无效，其余镜像不必重复验证
                return mirrored;
            }
            if (health != null) {
                health.markMirrorFailure(host);
            }
        }
        return null;
    }

    /**
     * GitHub 地址的加速镜像候选；不是 GitHub 地址时返回空列表。
     *
     * <p>按照设置页中配置的顺序生成。点播配置、直播表、GitHub API 与 JAR 下载共用此列表。
     */
    public static List<String> mirrorsFor(String url) {
        return mirrorsFor(url, GithubAcceleratorStore.load(null));
    }

    /** 使用指定加速站列表生成候选，供设置保存后的即时找源使用。 */
    public static List<String> mirrorsFor(String url, List<String> accelerators) {
        List<String> out = new ArrayList<>();
        if (url == null || url.trim().isEmpty()) {
            return out;
        }
        String trimmed = url.trim();
        Matcher raw = RAW_GITHUB.matcher(trimmed);
        if (!raw.matches()) {
            raw = WEB_GITHUB.matcher(trimmed);
        }
        if (raw.matches()) {
            String user = raw.group(1);
            String repo = raw.group(2);
            String branch = raw.group(3);
            String path = raw.group(4);
            String canonicalRaw = "https://raw.githubusercontent.com/"
                    + user + "/" + repo + "/" + branch + "/" + path;
            for (String prefix : safeAccelerators(accelerators)) {
                addMirror(out, prefix + canonicalRaw);
            }
            return out;
        }
        Matcher release = RELEASE_GITHUB.matcher(trimmed);
        if (release.matches()) {
            String canonical = "https://github.com/" + release.group(1) + "/"
                    + release.group(2) + "/releases/download/" + release.group(3);
            for (String prefix : safeAccelerators(accelerators)) {
                addMirror(out, prefix + canonical);
            }
            return out;
        }
        if (API_GITHUB.matcher(trimmed).matches()) {
            for (String prefix : safeAccelerators(accelerators)) {
                addMirror(out, prefix + trimmed);
            }
        }
        return out;
    }

    private static List<String> safeAccelerators(List<String> accelerators) {
        return accelerators == null
                ? new ArrayList<String>() : accelerators;
    }

    private static void addMirror(List<String> out, String mirror) {
        if (mirror != null && !out.contains(mirror)) {
            out.add(mirror);
        }
    }

    private void collectGithubSeeds(List<Candidate> candidates, Set<String> seenRepos,
                                    StringBuilder note, Listener listener) {
        SourceIndex.Github gh = index.github();
        List<RepoScanner.Repo> seeds = new ArrayList<>();
        for (String spec : gh.getRepos()) {
            RepoScanner.Repo seed = RepoScanner.parseSeed(spec);
            if (seed == null) {
                appendNote(note, "种子仓库写法不合法，已跳过：" + spec);
                continue;
            }
            if (seenRepos.add(seed.fullName())) {
                seeds.add(seed);
            }
        }
        scanGithubRepos(seeds, gh, candidates, note, listener);
    }

    private void collectGithubOnline(List<Candidate> candidates, Set<String> seenRepos,
                                     StringBuilder note, Listener listener) {
        SourceIndex.Github gh = index.github();
        List<RepoScanner.Repo> repos = new ArrayList<>();
        int maxRepos = gh.getMaxRepos();

        // 通道 B：第三方索引站优先，GitHub Search API 兜底。
        // 国内网络下 api.github.com 经常超时或 403，索引站能稳定返回同样的仓库元数据。
        if (repos.size() < maxRepos) {
            List<SourceIndex.IndexSite> indexSites = index.indexSites();
            Set<String> failedIndexSites = new LinkedHashSet<>();
            for (int s = 0; s < indexSites.size(); s++) {
                if (repos.size() >= maxRepos) {
                    break;
                }
                SourceIndex.IndexSite site = indexSites.get(s);
                int remainingSites = indexSites.size() - s;
                int siteBudget = Math.min(site.getMaxRepos(),
                        Math.max(1, (maxRepos - repos.size() + remainingSites - 1)
                                / remainingSites));
                List<String> siteQueries = site.getQueries();
                if (siteQueries.isEmpty()) {
                    siteQueries = gh.getQueries();
                }
                int queryLimit = Math.min(4, siteQueries.size());
                int siteAdded = 0;
                for (int i = 0; i < queryLimit && repos.size() < maxRepos; i++) {
                    String q = siteQueries.get(i);
                    int remainingSlots = maxRepos - repos.size();
                    int remainingQueries = queryLimit - i;
                    int siteSlots = siteBudget - siteAdded;
                    int requestMax = Math.min(siteSlots,
                            Math.max(1, (remainingSlots + remainingQueries - 1) / remainingQueries));
                    if (requestMax <= 0) {
                        break;
                    }

                    stage(listener, "搜索 " + site.getName() + "（索引站）：" + q);
                    SearchIndexScanner.Result result = SearchIndexScanner.search(site, q, requestMax);
                    if (!result.isOk()) {
                        if (failedIndexSites.add(site.getBaseUrl())) {
                            appendNote(note, site.getName() + " 搜索不可用："
                                    + (result.message() == null ? "未知错误" : result.message()));
                        }
                        break;
                    }
                    for (RepoScanner.Repo r : result.repos()) {
                        if (repos.size() >= maxRepos) {
                            break;
                        }
                        if (seenRepos.add(r.fullName())) {
                            repos.add(r);
                            siteAdded++;
                        }
                    }
                }
            }

            // 索引站填不满时再访问 GitHub Search，避免每次都在坏网络上先等 15 秒。
            int tried = 0;
            for (String q : gh.getQueries()) {
                if (tried >= 2 || repos.size() >= maxRepos) {
                    break;
                }
                tried++;
                stage(listener, "搜索 GitHub：" + q);
                List<RepoScanner.Repo> found = RepoScanner.searchRepos(q, maxRepos);
                if (found.isEmpty()) {
                    appendNote(note, "GitHub 搜索无结果或被限流"
                            + (repos.size() > 0
                            ? "，继续使用索引站和种子仓库结果"
                            : seenRepos.size() > 0 ? "，本次只扫种子仓库" : "，已降级为仅用内置索引"));
                    break;
                }
                for (RepoScanner.Repo r : found) {
                    if (seenRepos.add(r.fullName())) {
                        repos.add(r);
                    }
                }
            }
        }

        if (repos.isEmpty()) {
            return;
        }
        if (repos.size() > maxRepos) {
            repos = new ArrayList<>(repos.subList(0, maxRepos));
        }
        scanGithubRepos(repos, gh, candidates, note, listener);
    }

    private void scanGithubRepos(List<RepoScanner.Repo> repos, SourceIndex.Github gh,
                                 List<Candidate> candidates, StringBuilder note, Listener listener) {
        RepoScanner scanner = new RepoScanner(gh);
        for (RepoScanner.Repo repo : repos) {
            if (Thread.currentThread().isInterrupted()) {
                break;
            }
            String branch = repo.branch();
            if (branch == null || branch.trim().isEmpty()) {
                branch = RepoScanner.detectBranch(repo.fullName());
            }
            stage(listener, "扫描仓库：" + repo.fullName()
                    + (repo.stars() > 0 ? "（" + repo.stars() + "★）" : ""));
            RepoScanner.Scan scan = scanner.scan(repo.fullName(), branch);
            for (String url : scan.urls()) {
                if (isExcluded(url, gh)) {
                    continue;
                }
                add(candidates, new Candidate(repo.fullName(), url,
                        Finding.ORIGIN_GITHUB, repo.fullName()));
            }
            if (scan.note() != null) {
                appendNote(note, repo.fullName() + "：" + scan.note());
            }
        }
    }

    private void collectCodeHost(CodeHostScanner.Platform platform,
                                 SourceIndex.CodeHost cfg,
                                 List<Candidate> candidates,
                                 StringBuilder note,
                                 Listener listener) {
        List<CodeHostScanner.Repo> repos = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        int maxRepos = cfg.getMaxRepos();
        for (String spec : cfg.getRepos()) {
            if (repos.size() >= maxRepos) break;
            CodeHostScanner.Repo repo = CodeHostScanner.parseSeed(platform, spec);
            if (repo != null && seen.add(repo.fullName())) repos.add(repo);
        }

        CodeHostScanner scanner = new CodeHostScanner(platform, cfg);
        for (String query : cfg.getQueries()) {
            if (Thread.currentThread().isInterrupted() || repos.size() >= maxRepos) break;
            stage(listener, "搜索 " + platform.label() + "：" + query);
            List<CodeHostScanner.Repo> found = scanner.searchRepos(query, maxRepos - repos.size());
            if (found == null) {
                // 某平台搜索 API 一旦失败/需鉴权，立即跳过剩余查询，避免空等 30 秒
                appendNote(note, platform.label() + " 搜索不可用，已跳过剩余关键词");
                break;
            }
            for (CodeHostScanner.Repo repo : found) {
                if (repos.size() >= maxRepos) break;
                if (seen.add(repo.fullName())) repos.add(repo);
            }
        }

        for (CodeHostScanner.Repo repo : repos) {
            if (Thread.currentThread().isInterrupted()) break;
            stage(listener, "扫描 " + platform.label() + " 仓库：" + repo.fullName());
            CodeHostScanner.Scan scan = scanner.scan(repo.fullName(), repo.branch());
            for (String url : scan.urls()) {
                if (isExcluded(url, index.github())) continue;
                String origin = platform == CodeHostScanner.Platform.GITLAB
                        ? Finding.ORIGIN_GITLAB : Finding.ORIGIN_GITEE;
                add(candidates, new Candidate(repo.fullName(), url, origin, repo.fullName()));
            }
            if (scan.note() != null) {
                appendNote(note, platform.label() + " " + repo.fullName() + "：" + scan.note());
            }
        }
    }

    private static void mergePlatformCandidates(List<Candidate> target,
                                                List<Candidate> github,
                                                List<Candidate> gitlab,
                                                List<Candidate> gitee) {
        List<List<Candidate>> channels = new ArrayList<>();
        channels.add(github);
        channels.add(gitlab);
        channels.add(gitee);
        int max = 0;
        for (List<Candidate> channel : channels) {
            max = Math.max(max, channel.size());
        }
        for (int i = 0; i < max && target.size() < MAX_CANDIDATES; i++) {
            for (List<Candidate> channel : channels) {
                if (i < channel.size()) add(target, channel.get(i));
            }
        }
    }

    /**
     * 这个候选是否命中排除规则（小写子串匹配）。
     *
     * <p>只作用于自动发现。用户手动粘贴地址走 {@link #verify}，不受限制。
     */
    static boolean isExcluded(String url, SourceIndex.Github gh) {
        if (url == null || url.trim().isEmpty()) {
            return true;
        }
        if (gh == null) {
            return false;
        }
        String lower = url.toLowerCase(java.util.Locale.ROOT);
        for (String pattern : gh.getExcludePatterns()) {
            if (pattern != null && !pattern.trim().isEmpty()
                    && lower.contains(pattern.trim().toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
    // ---------------- 排序（纯函数，可单测） ----------------

    /**
     * 结果排序：可用的排前面，然后依次比「验证通过的站数」「配置里的站数」
     * 「能否播放」「是否本地（不依赖在线发现的通道）」。
     */
    public static List<Finding> rank(List<Finding> findings) {
        List<Finding> out = new ArrayList<>();
        if (findings != null) {
            for (Finding f : findings) {
                if (f != null) {
                    out.add(f);
                }
            }
        }
        Collections.sort(out, new Comparator<Finding>() {
            @Override
            public int compare(Finding a, Finding b) {
                if (a.isUsable() != b.isUsable()) {
                    return a.isUsable() ? -1 : 1;
                }
                if (a.isLocal() != b.isLocal()) {
                    return a.isLocal() ? -1 : 1;
                }
                if (a.isPlayable() != b.isPlayable()) {
                    return a.isPlayable() ? -1 : 1;
                }
                if (a.getVerifiedSites() != b.getVerifiedSites()) {
                    return b.getVerifiedSites() - a.getVerifiedSites();
                }
                if (a.getSiteCount() != b.getSiteCount()) {
                    return b.getSiteCount() - a.getSiteCount();
                }
                return Long.compare(b.getCheckedAt(), a.getCheckedAt());
            }
        });
        return out;
    }

    // ---------------- 内部 ----------------

    private static void add(List<Candidate> list, Candidate candidate) {
        if (candidate == null || candidate.url == null || candidate.url.trim().isEmpty()) {
            return;
        }
        for (Candidate exist : list) {
            if (exist.url.equals(candidate.url)) {
                return;
            }
        }
        if (list.size() >= MAX_CANDIDATES) {
            return;
        }
        list.add(candidate);
    }

    private static void appendNote(StringBuilder note, String text) {
        if (note.length() > 0) {
            note.append("；");
        }
        note.append(text);
    }

    private static void stage(Listener listener, String message) {
        LOG.i("[找源] " + message);
        if (listener != null) {
            listener.onStage(message);
        }
    }

    private ExecutorService pool() {
        if (pool == null) {
            synchronized (this) {
                if (pool == null) {
                    pool = Executors.newFixedThreadPool(PROBE_THREADS, new ThreadFactory() {
                        private int seq;

                        @Override
                        public Thread newThread(Runnable r) {
                            Thread t = new Thread(r, "source-probe-" + (++seq));
                            t.setDaemon(true);
                            return t;
                        }
                    });
                }
            }
        }
        return pool;
    }
}
