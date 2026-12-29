package com.github.tvbox.osc.finder;

import android.os.SystemClock;

import com.github.catvod.net.OkHttp;
import com.github.tvbox.osc.update.UpdateSources;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.orhanobut.hawk.Hawk;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 统一的 GitHub 加速镜像拉取器，供配置下载、JAR 爬虫下载与自定义 JS API JAR 下载共用。
 *
 * <p>特性：
 * <ul>
 *     <li>直连 GitHub 地址自动展开加速镜像候选（复用 {@link SourceFinder#mirrorsFor(String)}），
 *         并优先尝试上次实测成功的镜像 host</li>
 *     <li>二进制/JAR 下载内置慢线熔断（宽限期后低于 {@link #SLOW_BYTES_PER_SECOND} 自动换线）
 *         与 ZIP 魔数（{@code PK}）校验，避免限流 HTML 污染本地缓存或 10 KB/s 干卡数分钟</li>
 *     <li>自动尊重用户在更新设置中的加速开关；关闭加速时优先官方直连，失败再回退镜像</li>
 * </ul>
 */
public final class GithubMirrorFetcher {

    /** JAR/大文件下载慢线阈值：64 KiB/s。 */
    public static final long SLOW_BYTES_PER_SECOND = 64L * 1024L;
    /** 宽限期：8 秒后仍低于慢线阈值即切下一条镜像。 */
    public static final long SLOW_AFTER_MS = 8_000L;
    /** 单条线路最大下载耗时（毫秒），彻底杜绝低速连接无限挂起。 */
    public static final long MAX_LINE_DURATION_MS = 45_000L;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 15_000;
    private static final String USER_AGENT = "okhttp/3.15";

    private GithubMirrorFetcher() {
    }

    /** 生成有序的候选地址列表（去重；非 GitHub 地址只返回自身）。 */
    public static List<String> candidateUrls(String url, boolean mirrorFirstForGithub) {
        List<String> out = new ArrayList<>();
        if (url == null || url.trim().isEmpty()) {
            return out;
        }
        String trimmed = url.trim();
        if (!UpdateSources.isDirectGitHub(trimmed)) {
            out.add(trimmed);
            return out;
        }
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        List<String> mirrors = SourceFinder.mirrorsFor(trimmed,
                GithubAcceleratorStore.load(null));
        if (mirrorFirstForGithub) {
            ordered.addAll(mirrors);
            ordered.add(trimmed);
        } else {
            ordered.add(trimmed);
            ordered.addAll(mirrors);
        }
        List<String> candidates = new ArrayList<>(ordered);
        return mirrorFirstForGithub && !GithubAcceleratorStore.isConfigured()
                ? preferHost(candidates, rememberedAccelHost()) : candidates;
    }

    /** 是否优先走加速镜像：用户开启加速（默认）时优先镜像，关闭加速时先试直连。 */
    public static boolean shouldPreferMirror() {
        if (GithubAcceleratorStore.load(null).isEmpty()) {
            return false;
        }
        try {
            return Hawk.get(HawkConfig.UPDATE_ACCELERATED, true);
        } catch (Throwable ignored) {
            return true;
        }
    }

    /** 记住最近一次成功加速的镜像 host，下次优先使用。 */
    public static void rememberAccelHost(String url) {
        if (url == null || UpdateSources.isDirectGitHub(url)) {
            return;
        }
        if (GithubAcceleratorStore.isConfigured()) {
            return;
        }
        String host = UpdateSources.host(url);
        if (!host.isEmpty() && !"cdn.jsdelivr.net".equalsIgnoreCase(host)) {
            try {
                Hawk.put(HawkConfig.GITHUB_ACCEL_HOST, host);
            } catch (Throwable ignored) {
            }
        }
    }

    private static String rememberedAccelHost() {
        try {
            String host = Hawk.get(HawkConfig.GITHUB_ACCEL_HOST, "");
            return host == null ? "" : host.trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    static List<String> preferHost(List<String> ordered, String preferredHost) {
        if (preferredHost == null || preferredHost.trim().isEmpty()) {
            return ordered;
        }
        String target = preferredHost.trim().toLowerCase(Locale.US);
        List<String> preferred = new ArrayList<>();
        List<String> rest = new ArrayList<>();
        for (String u : ordered) {
            if (target.equals(UpdateSources.host(u))) {
                preferred.add(u);
            } else {
                rest.add(u);
            }
        }
        preferred.addAll(rest);
        return preferred;
    }

    /**
     * 拉取文本配置（带 GitHub 加速镜像回退与总预算控制）。
     */
    public static FinderResult fetchText(String url, int timeoutSeconds) {
        return fetchText(url, null, timeoutSeconds);
    }

    /**
     * 拉取文本内容，并为 GitHub API 等请求保留调用方需要的请求头。
     */
    public static FinderResult fetchText(String url, Map<String, String> headers,
                                         int timeoutSeconds) {
        return fetchText(url, headers, timeoutSeconds, new TextRequest() {
            @Override
            public FinderResult get(String address, Map<String, String> requestHeaders,
                                    long timeoutMs) {
                return FinderHttp.get(address, requestHeaders, timeoutMs);
            }
        });
    }

    interface TextRequest {
        FinderResult get(String url, Map<String, String> headers, long timeoutMs);
    }

    static FinderResult fetchText(String url, Map<String, String> headers,
                                  int timeoutSeconds, TextRequest request) {
        boolean preferMirror = shouldPreferMirror();
        List<String> candidates = candidateUrls(url, preferMirror);
        int perTimeout = Math.max(5, Math.min(timeoutSeconds, 12));
        long deadline = System.nanoTime()
                + TimeUnit.SECONDS.toNanos(Math.max(perTimeout * 2L, 20L));
        FinderResult last = FinderResult.fail("无可用地址");
        for (int i = 0; i < candidates.size(); i++) {
            String attempt = candidates.get(i);
            long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
            if (remaining < 1000L || Thread.currentThread().isInterrupted()) {
                break;
            }
            // 为后面的线路保留时间，保证最后的官方直连也有机会尝试。
            long timeoutMs = Math.min(perTimeout * 1000L,
                    Math.max(1000L, remaining / (candidates.size() - i)));
            FinderResult r = request.get(attempt, headers, timeoutMs);
            if (r.isOk()) {
                if (isUsableText(url, r.getData())) {
                    rememberAccelHost(attempt);
                    return r;
                }
                last = FinderResult.fail("返回了无效内容：" + attempt);
                continue;
            }
            last = r;
            // 加速站可能不支持 GitHub API 或尚未同步，只有原地址的 404 才确认不存在。
            if (r.isNotFound() && attempt.equals(url == null ? "" : url.trim())) {
                return r;
            }
        }
        return last;
    }

    private static boolean isUsableText(String url, String data) {
        String text = data == null ? "" : data.trim();
        if (text.startsWith("\uFEFF")) {
            text = text.substring(1).trim();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (text.isEmpty() || lower.startsWith("<!doctype html")
                || lower.startsWith("<html") || lower.startsWith("<head")
                || lower.startsWith("<body")) {
            return false;
        }
        if (!"api.github.com".equals(UpdateSources.host(url))) {
            return true;
        }
        try {
            JsonElement parsed = JsonParser.parseString(text);
            if (!parsed.isJsonObject()) {
                return false;
            }
            JsonObject root = parsed.getAsJsonObject();
            String field = url.contains("/search/") ? "items"
                    : url.contains("/git/trees/") ? "tree" : null;
            return field == null ? !root.has("message")
                    : root.has(field) && root.get(field).isJsonArray();
        } catch (RuntimeException invalidJson) {
            return false;
        }
    }

    /**
     * 下载二进制文件（如 JAR）到目标文件，带 GitHub 加速、慢线换线、总时限与魔数校验。
     *
     * @param url           原始下载地址（已去除 {@code img+} 与 {@code ;md5;}）
     * @param target        最终目标文件
     * @param requireZipSig 是否校验前两字节为 ZIP 魔数 {@code PK}（过滤镜像限流 HTML）
     * @param isCancelled   可选取消回调
     * @return 成功返回 {@code target}，全部失败返回 null
     */
    public static File downloadBinary(String url, File target, boolean requireZipSig,
                                      CancelCheck isCancelled) {
        if (url == null || url.trim().isEmpty() || target == null) {
            return null;
        }
        boolean preferMirror = shouldPreferMirror();
        List<String> candidates = candidateUrls(url.trim(), preferMirror);
        OkHttpClient client = buildClient();
        for (String attempt : candidates) {
            if (isCancelled != null && isCancelled.isCancelled()) {
                return null;
            }
            boolean ok = downloadOneBinary(client, attempt, target, requireZipSig, isCancelled);
            if (ok && target.isFile() && target.length() > 0L) {
                rememberAccelHost(attempt);
                LOG.i("加速下载成功：" + attempt + " (" + (target.length() / 1024L) + " KB)");
                return target;
            }
        }
        return null;
    }

    public interface CancelCheck {
        boolean isCancelled();
    }

    private static boolean downloadOneBinary(OkHttpClient client, String url, File target,
                                             boolean requireZipSig, CancelCheck isCancelled) {
        File parent = target.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(target.getAbsolutePath() + ".tmp");
        Response response = null;
        InputStream in = null;
        FileOutputStream fos = null;
        try {
            if (tmp.exists()) {
                tmp.delete();
            }
            Request request = new Request.Builder()
                    .url(url)
                    .header("User-Agent", USER_AGENT)
                    .build();
            response = client.newCall(request).execute();
            if (!response.isSuccessful() || response.body() == null) {
                return false;
            }
            long total = response.body().contentLength();
            in = response.body().byteStream();
            fos = new FileOutputStream(tmp);
            byte[] buf = new byte[32768];
            long started = SystemClock.elapsedRealtime();
            long checked = started;
            long done = 0L;
            int first1 = -1;
            int first2 = -1;
            int n;
            while ((n = in.read(buf)) != -1) {
                if (isCancelled != null && isCancelled.isCancelled()) {
                    safeDelete(tmp);
                    return false;
                }
                if (first1 < 0 && n > 0) {
                    first1 = buf[0] & 0xFF;
                    if (n > 1) {
                        first2 = buf[1] & 0xFF;
                    }
                    // 提前拒绝明显是 HTML/文本错误页的响应，不必等整包下完
                    if (requireZipSig && first1 != 0x50) {
                        LOG.w("非 ZIP/JAR 响应，跳过线路：" + url);
                        safeDelete(tmp);
                        return false;
                    }
                }
                if (first2 < 0 && first1 == 0x50 && done == 1 && n > 0) {
                    first2 = buf[0] & 0xFF;
                }
                fos.write(buf, 0, n);
                done += n;
                long now = SystemClock.elapsedRealtime();
                long elapsed = now - started;
                if (now - checked >= 1000L) {
                    checked = now;
                    boolean tooSlow = elapsed >= SLOW_AFTER_MS
                            && done * 1000L < SLOW_BYTES_PER_SECOND * elapsed;
                    if (tooSlow || elapsed >= MAX_LINE_DURATION_MS) {
                        LOG.w("下载线路过慢或超时，换下一镜像：" + url
                                + " (" + (done * 1000L / Math.max(1L, elapsed) / 1024L) + " KB/s)");
                        safeDelete(tmp);
                        return false;
                    }
                }
            }
            if (done <= 0L || (total >= 0L && done != total)) {
                safeDelete(tmp);
                return false;
            }
            if (requireZipSig && !(first1 == 0x50 && first2 == 0x4B)) {
                LOG.w("JAR 魔数校验失败，跳过：" + url);
                safeDelete(tmp);
                return false;
            }
            fos.flush();
            fos.close();
            fos = null;
            if (target.exists() && !target.delete()) {
                safeDelete(tmp);
                return false;
            }
            if (tmp.renameTo(target)) {
                return true;
            }
            return false;
        } catch (Throwable th) {
            LOG.w("下载失败：" + url + " - " + th.getMessage());
            safeDelete(tmp);
            return false;
        } finally {
            closeQuietly(in);
            closeQuietly(fos);
            if (response != null) {
                try {
                    response.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 判断已有缓存 JAR 是否以 ZIP 魔数 {@code PK} 开头，用于过滤历史坏缓存。 */
    public static boolean looksLikeValidJar(File file) {
        if (file == null || !file.isFile() || file.length() < 4L) {
            return false;
        }
        InputStream in = null;
        try {
            in = new java.io.FileInputStream(file);
            int b1 = in.read();
            int b2 = in.read();
            return b1 == 0x50 && b2 == 0x4B;
        } catch (IOException e) {
            return false;
        } finally {
            closeQuietly(in);
        }
    }

    private static OkHttpClient buildClient() {
        return OkHttp.client(READ_TIMEOUT_MS)
                .newBuilder()
                .connectTimeout(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .build();
    }

    private static void safeDelete(File f) {
        if (f != null && f.exists()) {
            f.delete();
        }
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (IOException ignored) {
            }
        }
    }
}
