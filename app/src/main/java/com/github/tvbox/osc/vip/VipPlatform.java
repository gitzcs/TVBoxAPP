package com.github.tvbox.osc.vip;

import com.github.tvbox.osc.util.parser.Utils;

import java.net.URI;
import java.util.Locale;

/**
 * 移植自 {@code docs/油猴插件.md} 的主流视频平台识别与请求头映射。
 *
 * <p>纯 Java 实现，兼容 API 19+，不依赖 {@code java.net.URL} 以外的任何高版本 API。
 */
public final class VipPlatform {

    public static final String UA_DESKTOP = Utils.UaWinChrome;
    public static final String UA_MOBILE = "Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) "
            + "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.0 Mobile/15E148 Safari/604.1";

    private VipPlatform() {
    }

    /** 识别链接所属视频平台名称；未命中返回空串。 */
    public static String matchPlatformName(String url) {
        String host = extractHost(url);
        if (host.isEmpty()) {
            return "";
        }
        if (isDomain(host, "v.qq.com")) {
            return "腾讯视频";
        }
        if (isDomain(host, "iqiyi.com")) {
            return "爱奇艺";
        }
        if (isDomain(host, "iq.com")) {
            return "爱奇艺国际";
        }
        if (isDomain(host, "youku.com")) {
            return "优酷视频";
        }
        if (isDomain(host, "mgtv.com")) {
            return "芒果TV";
        }
        if (isDomain(host, "bilibili.com")) {
            return "哔哩哔哩";
        }
        if (isDomain(host, "sohu.com") || isDomain(host, "tv.sohu.com")) {
            return "搜狐视频";
        }
        if (isDomain(host, "pptv.com")) {
            return "PPTV";
        }
        if (isDomain(host, "wasu.cn")) {
            return "华数TV";
        }
        if (isDomain(host, "le.com")) {
            return "乐视视频";
        }
        if (isDomain(host, "tudou.com")) {
            return "土豆视频";
        }
        if (isDomain(host, "acfun.cn")) {
            return "AcFun";
        }
        if (isDomain(host, "1905.com")) {
            return "1905电影网";
        }
        return "";
    }

    /** 判断是否属于油猴插件覆盖的 VIP 视频网站播放页。 */
    public static boolean isSupportedVipPage(String url) {
        String host = extractHost(url);
        if (host.isEmpty()) {
            return false;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (host.equals("v.qq.com")) {
            return lower.contains("/x/page/") || lower.contains("/x/cover/") || lower.contains("/tv/");
        }
        if (host.equals("m.v.qq.com")) {
            return lower.contains("/x/m/") || lower.contains("/x/cover/") || lower.contains("vid=")
                    || lower.contains("/detail/") || lower.contains("/play");
        }
        if (isDomain(host, "iqiyi.com")) {
            return lower.contains("/v_") || lower.contains("/a_") || lower.contains("/w_")
                    || lower.contains("m.iqiyi.com");
        }
        if (isDomain(host, "iq.com")) {
            return lower.contains("/play/");
        }
        if (isDomain(host, "youku.com")) {
            return lower.contains("/v_") || lower.contains("/video") || lower.contains("vid=")
                    || lower.contains("/alipay_");
        }
        if (isDomain(host, "mgtv.com")) {
            return lower.contains("/b/");
        }
        if (isDomain(host, "tudou.com")) {
            return lower.contains("/v_");
        }
        if (isDomain(host, "sohu.com")) {
            return lower.contains("/v/") || lower.contains("/album/");
        }
        if (isDomain(host, "bilibili.com")) {
            return lower.contains("/video/") || lower.contains("/bangumi/play/") || lower.contains("/anime/");
        }
        if (isDomain(host, "pptv.com")) {
            return lower.contains("/show/") || host.equals("m.pptv.com");
        }
        if (host.equals("www.wasu.cn")) {
            return lower.contains("/play/show/");
        }
        if (isDomain(host, "le.com")) {
            return lower.contains("/ptv/vplay/");
        }
        if (isDomain(host, "acfun.cn")) {
            return lower.contains("/v/") || lower.contains("/bangumi/");
        }
        if (isDomain(host, "1905.com")) {
            return lower.contains("/play/");
        }
        return false;
    }

    /** 是否为移动端视频域名（用于选择移动端 UA）。 */
    public static boolean isMobileHost(String url) {
        String host = extractHost(url);
        return host.startsWith("m.") || host.equals("w.mgtv.com");
    }

    /** 返回平台对应的默认 Referer（未命中返回空串）。 */
    public static String defaultReferer(String url) {
        String host = extractHost(url);
        if (host.isEmpty()) {
            return "";
        }
        if (isDomain(host, "v.qq.com")) return "https://v.qq.com/";
        if (isDomain(host, "iqiyi.com")) return "https://www.iqiyi.com/";
        if (isDomain(host, "iq.com")) return "https://www.iq.com/";
        if (isDomain(host, "youku.com")) return "https://v.youku.com/";
        if (isDomain(host, "mgtv.com")) return "https://www.mgtv.com/";
        if (isDomain(host, "bilibili.com")) return "https://www.bilibili.com/";
        if (isDomain(host, "sohu.com")) return "https://tv.sohu.com/";
        if (isDomain(host, "pptv.com")) return "https://v.pptv.com/";
        if (isDomain(host, "wasu.cn")) return "https://www.wasu.cn/";
        if (isDomain(host, "le.com")) return "https://www.le.com/";
        if (isDomain(host, "acfun.cn")) return "https://www.acfun.cn/";
        if (isDomain(host, "1905.com")) return "https://www.1905.com/";
        return "";
    }

    /** 返回平台对应的默认 User-Agent。 */
    public static String defaultUserAgent(String url) {
        return isMobileHost(url) ? UA_MOBILE : UA_DESKTOP;
    }

    /** 安全提取小写 host（兼容 Android 4.4，不抛异常）。 */
    public static String extractHost(String url) {
        if (url == null || url.trim().isEmpty()) {
            return "";
        }
        try {
            URI uri = URI.create(url.trim());
            String host = uri.getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static boolean isDomain(String host, String baseDomain) {
        return host.equals(baseDomain) || host.endsWith("." + baseDomain);
    }
}
