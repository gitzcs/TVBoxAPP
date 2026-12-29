package com.github.tvbox.osc.update;

import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

import com.github.tvbox.osc.finder.GithubAcceleratorStore;

/**
 * GitHub 托管更新源与安装包的加速线路策略。
 *
 * <p>所有直连 GitHub 地址（{@code raw.githubusercontent.com} / {@code github.com}）在启用加速时，
 * 会按实测吞吐从快到慢依次前置公共加速镜像，官方直连排在最后兜底；上次成功的线路会自动提到最前。
 * 无论走哪条线路，下载完成后仍严格校验 SHA-256 与系统安装签名，加速镜像只改变传输来源。
 */
public final class UpdateSources {

    public static final String OFFICIAL_MANIFEST =
            "https://raw.githubusercontent.com/gitzcs/TVBoxApp-release/main/update.json";

    /**
     * 按实测速率从快到慢排列，与 update-repo/update.json 保持一致：
     * ghfast.top (~814 KB/s) > gh-proxy.org (~456 KB/s) > gh-proxy.com (~128 KB/s) > ghproxy.net (~14 KB/s)，
     * 官方地址排在最后作为回退。
     */
    public static final List<String> ACCELERATORS =
            GithubAcceleratorStore.DEFAULTS;

    /** 清单检查总时间预算，避免所有线路黑洞时把一次检查拖成几分钟。 */
    public static final long CHECK_BUDGET_MS = 40_000L;
    /** 单条清单线路的请求超时（毫秒）。 */
    public static final int CHECK_ATTEMPT_TIMEOUT_MS = 8_000;
    /** 下载连接超时与读超时（毫秒）。 */
    public static final int DOWNLOAD_CONNECT_TIMEOUT_MS = 15_000;
    public static final int DOWNLOAD_READ_TIMEOUT_MS = 30_000;
    /** 宽限期后仍低于该平均速率（256 KiB/s）则自动切到下一条线路。 */
    public static final long SLOW_LINE_BYTES_PER_SECOND = 256L * 1024L;
    /** 慢线判定宽限期，吸收 TLS 握手与服务端首包耗时。 */
    public static final long SLOW_LINE_AFTER_MS = 10_000L;

    private static final String OFFICIAL_LABEL = "GitHub 官方";
    private static final int MAX_URL_LENGTH = 2048;

    private UpdateSources() {
    }

    /** 提取小写 host；URL 非法时返回空串。 */
    public static String host(String address) {
        if (address == null || address.trim().isEmpty()) {
            return "";
        }
        try {
            String host = new URL(address.trim()).getHost();
            return host == null ? "" : host.toLowerCase(Locale.US);
        } catch (MalformedURLException invalid) {
            return "";
        }
    }

    /** 展示给用户的线路名：GitHub 直连返回「GitHub 官方」，镜像返回镜像域名。 */
    public static String lineLabel(String address) {
        return isDirectGitHub(address) ? OFFICIAL_LABEL : host(address);
    }

    /**
     * 生成清单检查候选地址列表。
     *
     * <p>未配置自定义更新地址时默认使用 {@link #OFFICIAL_MANIFEST}；配置了自定义地址（支持逗号分隔）时，
     * 开启加速会对其中每个直连 GitHub 地址展开加速副本，非 GitHub 地址保持原样；关闭加速时仅保留官方直连
     * （若自定义列表全是镜像地址而无直连，则原样保留，避免空列表）。最终把上次成功的 host 提到最前。
     */
    public static List<String> manifestCandidates(String customConfig, String preferredHost, boolean accelerated) {
        List<String> base = new ArrayList<>();
        if (customConfig == null || customConfig.trim().isEmpty()) {
            base.add(OFFICIAL_MANIFEST);
        } else {
            for (String part : customConfig.split(",")) {
                String trimmed = part == null ? "" : part.trim();
                if (!trimmed.isEmpty()) {
                    base.add(trimmed);
                }
            }
            if (base.isEmpty()) {
                base.add(OFFICIAL_MANIFEST);
            }
        }
        if (!accelerated) {
            return prefer(officialOnly(base), preferredHost);
        }
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        for (String address : base) {
            if (isDirectGitHub(address)) {
                for (String accelerator : accelerators()) {
                    String wrapped = wrap(accelerator, address);
                    if (wrapped != null) {
                        ordered.add(wrapped);
                    }
                }
            }
            ordered.add(address);
        }
        return prefer(new ArrayList<>(ordered), preferredHost);
    }

    /**
     * 生成安装包下载候选地址列表。
     *
     * <p>保持清单中已有地址的先后顺序；开启加速时，每个直连 GitHub 地址前都会补齐 4 个加速副本并去重；
     * 关闭加速时仅保留直连 GitHub 地址（若清单里全是镜像则原样保留）。最后把上次成功的 host 提到最前。
     */
    public static List<String> apkCandidates(List<String> published, String preferredHost, boolean accelerated) {
        List<String> safePublished = new ArrayList<>();
        if (published != null) {
            for (String address : published) {
                if (address != null && !address.trim().isEmpty()) {
                    safePublished.add(address.trim());
                }
            }
        }
        if (!accelerated) {
            return prefer(officialOnly(safePublished), preferredHost);
        }
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        for (String address : safePublished) {
            if (isDirectGitHub(address)) {
                for (String accelerator : accelerators()) {
                    String wrapped = wrap(accelerator, address);
                    if (wrapped != null) {
                        ordered.add(wrapped);
                    }
                }
            }
            ordered.add(address);
        }
        return prefer(new ArrayList<>(ordered), preferredHost);
    }

    /** 仅保留直连 GitHub 地址；如果列表中没有任何直连地址则原样返回，避免列表为空。 */
    public static List<String> officialOnly(List<String> published) {
        List<String> direct = new ArrayList<>();
        if (published != null) {
            for (String address : published) {
                if (isDirectGitHub(address)) {
                    direct.add(address);
                }
            }
        }
        return direct.isEmpty() ? new ArrayList<>(published) : direct;
    }

    /** 判断地址是否为 GitHub 官方直连（可套用前缀加速镜像）。 */
    public static boolean isDirectGitHub(String address) {
        String host = host(address);
        return "raw.githubusercontent.com".equals(host)
                || "api.github.com".equals(host)
                || "github.com".equals(host)
                || "www.github.com".equals(host);
    }

    /** 下载与应用更新同样遵循设置页中的加速站顺序。 */
    private static List<String> accelerators() {
        return GithubAcceleratorStore.load(null);
    }

    /** 宽限期后平均速率低于 {@link #SLOW_LINE_BYTES_PER_SECOND} 即判定过慢。 */
    public static boolean tooSlow(long elapsedMs, long bytes) {
        return elapsedMs >= SLOW_LINE_AFTER_MS
                && bytes * 1000L < SLOW_LINE_BYTES_PER_SECOND * elapsedMs;
    }

    /**
     * 当前慢线速率若不显著低于已测到的最快慢线（≥ 一半），说明瓶颈在本地网络而非该镜像，
     * 继续尝试其它慢线只会重复同样低速，直接交回不限速兜底重试。
     */
    public static boolean networkLimited(long fastestSlowRate, long rate) {
        return fastestSlowRate > 0L && rate * 2L >= fastestSlowRate;
    }

    private static String wrap(String accelerator, String address) {
        if (!isDirectGitHub(address)) {
            return null;
        }
        String wrapped = accelerator + address;
        return wrapped.length() <= MAX_URL_LENGTH ? wrapped : null;
    }

    private static List<String> prefer(List<String> ordered, String preferredHost) {
        if (preferredHost == null || preferredHost.trim().isEmpty()) {
            return ordered;
        }
        String target = preferredHost.trim().toLowerCase(Locale.US);
        List<String> preferred = new ArrayList<>();
        List<String> rest = new ArrayList<>();
        for (String address : ordered) {
            if (target.equals(host(address))) {
                preferred.add(address);
            } else {
                rest.add(address);
            }
        }
        preferred.addAll(rest);
        return preferred;
    }
}
