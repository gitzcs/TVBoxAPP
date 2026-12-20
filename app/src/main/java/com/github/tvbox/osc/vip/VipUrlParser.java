package com.github.tvbox.osc.vip;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 视频链接与分享文案的纯函数解析工具（兼容 API 19+）。
 */
public final class VipUrlParser {

    private static final Pattern HTTP_URL_PATTERN = Pattern.compile("https?://[^\\s\"'<>\\u4e00-\\u9fa5]+");
    private static final Pattern QQ_COVER_VID = Pattern.compile(
            "^(https?://(?:v|m)\\.qq\\.com/x/cover/)([A-Za-z0-9]{5,40})\\.html\\?(?:.*&)?vid=([A-Za-z0-9]{5,40})",
            Pattern.CASE_INSENSITIVE);

    private static final String[] DIRECT_EXTENSIONS = {
            ".m3u8", ".mp4", ".flv", ".mkv", ".mpd", ".avi", ".mov", ".webm", ".ts", ".m4v", ".mp3", ".m4a"
    };

    private VipUrlParser() {
    }

    /**
     * 从用户输入或手机分享文案中提取干净的 http(s) 链接。
     * 支持直接链接、带中文说明的分享文本、以及末尾粘连标点清理。
     */
    public static String extractUrl(String rawInput) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            return "";
        }
        Matcher matcher = HTTP_URL_PATTERN.matcher(rawInput.trim());
        if (!matcher.find()) {
            return "";
        }
        String url = trimTrailingPunctuation(matcher.group());
        return normalizePlatformUrl(url);
    }

    /**
     * 规范化常见视频平台链接（例如把 {@code v.qq.com/x/cover/cid.html?vid=vid} 规整为标准播放页地址）。
     */
    public static String normalizePlatformUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return "";
        }
        String trimmed = url.trim();
        Matcher qq = QQ_COVER_VID.matcher(trimmed);
        if (qq.find()) {
            return qq.group(1) + qq.group(2) + "/" + qq.group(3) + ".html";
        }
        return trimmed;
    }

    /** 判断是否为可直接播放的媒体流直链（.m3u8/.mp4/.flv 等）。 */
    public static boolean isDirectStreamUrl(String url) {
        if (url == null || url.trim().isEmpty()) {
            return false;
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        if (lower.contains("url=http") || lower.endsWith(".html") || lower.endsWith(".htm")
                || lower.endsWith(".js") || lower.endsWith(".css")) {
            return false;
        }
        int q = lower.indexOf('?');
        int hash = lower.indexOf('#');
        int end = lower.length();
        if (q > 0 && q < end) end = q;
        if (hash > 0 && hash < end) end = hash;
        String path = lower.substring(0, end);
        for (String ext : DIRECT_EXTENSIONS) {
            if (path.endsWith(ext)) {
                return true;
            }
        }
        return false;
    }

    /** 推断播放器格式提示（对应 ExoMediaSourceHelper.HEADER_FORMAT）。 */
    public static String inferFormatKind(String url, String urlKindHint) {
        if (urlKindHint != null && !urlKindHint.trim().isEmpty()) {
            String k = urlKindHint.trim().toLowerCase(Locale.ROOT);
            if (k.contains("hls") || k.contains("m3u8")) return "hls";
            if (k.contains("dash") || k.contains("mpd")) return "dash";
            if (k.contains("flv")) return "flv";
            if (k.contains("mp4")) return "mp4";
        }
        if (url == null || url.trim().isEmpty()) {
            return "";
        }
        String lower = url.trim().toLowerCase(Locale.ROOT);
        int q = lower.indexOf('?');
        int hash = lower.indexOf('#');
        int end = lower.length();
        if (q > 0 && q < end) end = q;
        if (hash > 0 && hash < end) end = hash;
        String path = lower.substring(0, end);
        if (path.endsWith(".m3u8") || path.endsWith(".m3u")) return "hls";
        if (path.endsWith(".mpd")) return "dash";
        if (path.endsWith(".flv")) return "flv";
        if (path.endsWith(".mp4") || path.endsWith(".m4v")) return "mp4";
        return "";
    }

    /** 判断是否为解析器返回的可播放 URL（过滤原样回显的 VIP 页面地址）。 */
    public static boolean isPlayableResolvedUrl(String pageUrl, String candidateUrl) {
        if (candidateUrl == null || candidateUrl.trim().isEmpty()) {
            return false;
        }
        String url = candidateUrl.trim();
        if (url.startsWith("//")) {
            url = "https:" + url;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return false;
        }
        if (pageUrl != null && url.equals(pageUrl.trim())) {
            return VipPlatform.isSupportedVipPage(url) ? false : isDirectStreamUrl(url);
        }
        return true;
    }

    private static String trimTrailingPunctuation(String url) {
        String s = url;
        while (!s.isEmpty()) {
            char c = s.charAt(s.length() - 1);
            if (c == ')' || c == ']' || c == '>' || c == '"' || c == '\''
                    || c == ',' || c == '.' || c == ';' || c == '!' || c == '?'
                    || c == '，' || c == '。' || c == '！' || c == '】' || c == '）') {
                s = s.substring(0, s.length() - 1);
            } else {
                break;
            }
        }
        return s;
    }
}
