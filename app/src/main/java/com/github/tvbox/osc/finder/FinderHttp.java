package com.github.tvbox.osc.finder;

import com.github.catvod.net.OkHttp;

import java.io.InputStream;
import java.nio.charset.Charset;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;

/**
 * 找源模块的 HTTP 封装。
 *
 * <p>用 A 现成的 {@link OkHttp} 而不是自己造轮子，为的是继承它的
 * TLS 1.2 兼容层（{@code SSLSocketFactoryCompat}）和 DoH DNS——
 * Android 4.4 不开 TLS1.2 时，用原生 HttpURLConnection 会全挂。
 *
 * <p>但有两个地方必须和主流程隔离：
 * <ul>
 *     <li><b>独立超时</b>：主流程 30s 太长，探针要的是「快速失败」。</li>
 *     <li><b>独立 tag</b>：A 里 {@code SearchActivity} 会 {@code cancelTag("search")}，
 *         用自己的 tag 才不会被误伤。</li>
 * </ul>
 */
public final class FinderHttp {

    /** 本模块所有请求的 tag，便于统一取消。 */
    public static final String TAG = "tvbox-finder";

    /** 单次请求默认超时（秒）。 */
    public static final int DEFAULT_TIMEOUT_SECONDS = 15;

    /** 探针请求超时（秒）——比整体探测预算短，快速失败。 */
    public static final int PROBE_TIMEOUT_SECONDS = 8;

    private FinderHttp() {
    }

    /** GET，返回文本。 */
    public static FinderResult get(String url) {
        return get(url, null, DEFAULT_TIMEOUT_SECONDS);
    }

    /** GET，带自定义请求头。 */
    public static FinderResult get(String url, Map<String, String> headers) {
        return get(url, headers, DEFAULT_TIMEOUT_SECONDS);
    }

    /** GET，带自定义请求头与超时（秒）。 */
    public static FinderResult get(String url, Map<String, String> headers, int timeoutSeconds) {
        return get(url, headers, TimeUnit.SECONDS.toMillis(timeoutSeconds));
    }

    /** GET，带自定义请求头与毫秒级超时。 */
    public static FinderResult get(String url, Map<String, String> headers, long timeoutMs) {
        if (url == null || !url.startsWith("http")) {
            return FinderResult.fail("URL 非法: " + url);
        }
        long safeTimeoutMs = Math.max(1000L, timeoutMs);
        try {
            OkHttpClient client = OkHttp.client(safeTimeoutMs);
            okhttp3.Request.Builder builder = new okhttp3.Request.Builder()
                    .url(url)
                    .tag(TAG)
                    .get();
            if (headers != null && !headers.isEmpty()) {
                builder.headers(okhttp3.Headers.of(headers));
            }
            try (okhttp3.Response response = client.newCall(builder.build()).execute()) {
                if (!response.isSuccessful()) {
                    return FinderResult.fail(response.code(), "HTTP " + response.code());
                }
                okhttp3.ResponseBody body = response.body();
                if (body == null) {
                    return FinderResult.fail("空响应体");
                }
                return FinderResult.ok(body.string());
            }
        } catch (Throwable th) {
            String msg = th.getMessage();
            return FinderResult.fail(msg == null ? th.getClass().getSimpleName() : msg);
        }
    }

    /**
     * 用 GET 读取频道流开头的一小段，验证播放器真正需要的 M3U8 清单或媒体响应。
     * 不使用完整下载，也不以 HEAD 代替，因为不少直播服务会拒绝 HEAD 或返回 200 空体。
     */
    public static FinderResult probeStream(String url, Map<String, String> headers,
                                           int timeoutSeconds) {
        if (url == null || !url.startsWith("http")) {
            return FinderResult.fail("URL 非法: " + url);
        }
        try {
            OkHttpClient client = OkHttp.client(
                    TimeUnit.SECONDS.toMillis(Math.max(2, timeoutSeconds)));
            okhttp3.Request.Builder builder = new okhttp3.Request.Builder()
                    .url(url)
                    .tag(TAG);
            boolean hasRange = false;
            if (headers != null) {
                for (Map.Entry<String, String> entry : headers.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null) {
                        continue;
                    }
                    if ("Range".equalsIgnoreCase(entry.getKey())) {
                        hasRange = true;
                    }
                    builder.header(entry.getKey(), entry.getValue());
                }
            }
            if (!hasRange) {
                builder.header("Range", "bytes=0-65535");
            }
            try (okhttp3.Response response = client.newCall(builder.get().build()).execute()) {
                if (!response.isSuccessful()) {
                    return FinderResult.fail(response.code(), "HTTP " + response.code());
                }
                okhttp3.ResponseBody body = response.body();
                if (body == null) {
                    return FinderResult.fail("空响应体");
                }

                String contentType = body.contentType() == null
                        ? "" : body.contentType().toString().toLowerCase(Locale.ROOT);
                String effectiveUrl = response.request().url().toString().toLowerCase(Locale.ROOT);
                boolean expectsHls = effectiveUrl.contains(".m3u8")
                        || contentType.contains("mpegurl")
                        || contentType.contains("m3u");
                if (contentType.contains("text/html")) {
                    return FinderResult.fail("返回了 HTML 页面");
                }

                byte[] buffer = new byte[2048];
                int total = 0;
                InputStream in = body.byteStream();
                try {
                    while (total < buffer.length) {
                        int read = in.read(buffer, total, buffer.length - total);
                        if (read < 0) {
                            break;
                        }
                        total += read;
                        String current = new String(buffer, 0, total,
                                Charset.forName("UTF-8")).trim();
                        if (current.toUpperCase(Locale.ROOT).contains("#EXTM3U")) {
                            break;
                        }
                        if (!expectsHls && !current.startsWith("#")) {
                            break;
                        }
                    }
                } finally {
                    try {
                        in.close();
                    } catch (Throwable ignored) {
                    }
                }
                if (total <= 0) {
                    return FinderResult.fail("响应体为空");
                }

                String preview = new String(buffer, 0, total,
                        Charset.forName("UTF-8")).trim();
                String lower = preview.toLowerCase(Locale.ROOT);
                if (lower.startsWith("<!doctype html") || lower.startsWith("<html")) {
                    return FinderResult.fail("返回了 HTML 页面");
                }
                if ((expectsHls || lower.startsWith("#ext"))
                        && !preview.toUpperCase(Locale.ROOT).contains("#EXTM3U")) {
                    return FinderResult.fail("HLS 清单无效");
                }
                return FinderResult.ok(preview);
            }
        } catch (Throwable th) {
            return FinderResult.fail(th.getMessage() == null
                    ? th.getClass().getSimpleName() : th.getMessage());
        }
    }

    /** 取消本模块所有在途请求。 */
    public static void cancelAll() {
        try {
            OkHttp.cancel(OkHttp.client(), TAG);
        } catch (Throwable ignored) {
        }
    }
}
