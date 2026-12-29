package com.github.tvbox.osc.finder;

import android.content.Context;

import com.github.tvbox.osc.bean.LiveChannelItem;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.HashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 用户主动收藏的独立直播源；不经过找源、抽检或优选过滤。 */
public final class LiveFavoriteStore {
    public static final String URL = "live://favorites.json";
    public static final String NAME = "直播收藏";
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static long revision;

    private LiveFavoriteStore() {
    }

    public static boolean isFavoriteSource(String url) {
        return URL.equals(url);
    }

    public static synchronized long revision() { return revision; }

    /** 身份不依赖频道位置、当前线路或可能轮换的播放 URL。 */
    public static String key(String source, LiveChannelItem channel) {
        if (!channel.getFavoriteId().isEmpty()) return channel.getFavoriteId();
        JsonArray parts = new JsonArray();
        parts.add(source == null ? "" : source);
        parts.add(channel.getChannelTvgId());
        parts.add(channel.getChannelName());
        return parts.toString();
    }

    /** 显式保存字段名，避免发布包混淆后无法读取收藏。 */
    public static JsonObject snapshot(String source, String sourceName, LiveChannelItem item) {
        JsonObject channel = new JsonObject();
        channel.addProperty("favoriteId", key(source, item));
        channel.addProperty("favoriteSource", sourceName);
        channel.addProperty("name", item.getChannelName());
        channel.addProperty("logo", item.getChannelLogo());
        channel.addProperty("epg", item.getChannelEpg());
        channel.addProperty("tvg-id", item.getChannelTvgId());
        channel.addProperty("tvg-name", item.getChannelTvgName());
        channel.addProperty("parse", item.getChannelParse());
        channel.addProperty("click", item.getChannelClick());
        channel.addProperty("format", item.getChannelFormat());
        channel.add("catchup", item.getChannelCatchup().deepCopy());
        JsonObject headers = new JsonObject();
        for (Map.Entry<String, String> header : item.getHeaders().entrySet()) {
            headers.addProperty(header.getKey(), header.getValue());
        }
        channel.add("header", headers);
        JsonArray urls = new JsonArray();
        for (int i = 0; i < item.getChannelUrls().size(); i++) {
            String url = item.getChannelUrls().get(i);
            String label = item.getChannelSourceNames() != null
                    && i < item.getChannelSourceNames().size()
                    ? item.getChannelSourceNames().get(i) : "线路" + (i + 1);
            urls.add(url + "$" + label);
        }
        channel.add("urls", urls);
        return channel;
    }

    public static synchronized Set<String> ids(Context context) throws IOException {
        Set<String> ids = new HashSet<>();
        for (JsonElement entry : read(context)) {
            ids.add(entry.getAsJsonObject().get("favoriteId").getAsString());
        }
        return ids;
    }

    public static synchronized int count(Context context) throws IOException {
        return read(context).size();
    }

    public static synchronized void add(Context context, JsonObject channel) throws IOException {
        if (!channel.has("favoriteId") || !channel.has("urls")
                || channel.getAsJsonArray("urls").size() == 0) {
            throw new IOException("频道没有可保存的播放线路");
        }
        JsonArray channels = read(context);
        String id = channel.get("favoriteId").getAsString();
        for (int i = 0; i < channels.size(); i++) {
            if (id.equals(channels.get(i).getAsJsonObject().get("favoriteId").getAsString())) {
                channels.set(i, channel.deepCopy());
                write(context, channels);
                return;
            }
        }
        channels.add(channel.deepCopy());
        write(context, channels);
    }

    public static synchronized void remove(Context context, String id) throws IOException {
        JsonArray channels = read(context);
        for (int i = channels.size() - 1; i >= 0; i--) {
            if (id.equals(channels.get(i).getAsJsonObject().get("favoriteId").getAsString())) {
                channels.remove(i);
            }
        }
        write(context, channels);
    }

    public static synchronized String playlist(Context context) throws IOException {
        JsonObject group = new JsonObject();
        group.addProperty("group", NAME);
        group.add("channels", read(context));
        JsonArray groups = new JsonArray();
        groups.add(group);
        return groups.toString();
    }

    public static LiveSourceFinder.Candidate candidate(Context context) {
        int count;
        try {
            count = count(context);
        } catch (IOException error) {
            count = 0;
        }
        return LiveSourceFinder.Candidate.saved(NAME, "", URL, count, 0, 0, 0, 0);
    }

    public static List<LiveSourceFinder.Candidate> withFavoriteFirst(
            Context context, List<LiveSourceFinder.Candidate> sources) {
        List<LiveSourceFinder.Candidate> result = new ArrayList<>();
        result.add(candidate(context));
        for (LiveSourceFinder.Candidate source : sources) {
            if (source != null && !isFavoriteSource(source.getVisitUrl())) result.add(source);
        }
        return result;
    }

    private static File file(Context context) {
        return new File(context.getFilesDir(), "live_favorites.json");
    }

    private static JsonArray read(Context context) throws IOException {
        File target = file(context);
        File backup = new File(target.getPath() + ".bak");
        // 上次保存中断时使用完整旧文件恢复，不能用空列表覆盖收藏。
        if (backup.exists()) {
            if (target.exists() && !target.delete()) throw new IOException("无法恢复收藏");
            if (!backup.renameTo(target)) throw new IOException("无法恢复收藏");
        }
        if (!target.exists()) return new JsonArray();
        try (FileInputStream input = new FileInputStream(target);
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int size;
            while ((size = input.read(buffer)) != -1) output.write(buffer, 0, size);
            JsonArray channels = JsonParser.parseString(new String(output.toByteArray(), UTF_8)).getAsJsonArray();
            for (JsonElement entry : channels) {
                JsonObject channel = entry.getAsJsonObject();
                if (!channel.has("favoriteId") || !channel.has("name")
                        || !channel.has("urls") || channel.getAsJsonArray("urls").size() == 0) {
                    throw new IOException("收藏文件不完整");
                }
            }
            return channels;
        } catch (RuntimeException error) {
            throw new IOException("收藏文件读取失败", error);
        }
    }

    private static void write(Context context, JsonArray channels) throws IOException {
        File target = file(context);
        File temp = new File(target.getPath() + ".tmp");
        File backup = new File(target.getPath() + ".bak");
        try (FileOutputStream output = new FileOutputStream(temp)) {
            output.write(channels.toString().getBytes(UTF_8));
            output.getFD().sync();
        }
        if (target.exists() && !target.renameTo(backup)) {
            throw new IOException("无法备份收藏");
        }
        if (!temp.renameTo(target)) {
            if (backup.exists()) backup.renameTo(target);
            throw new IOException("收藏保存失败");
        }
        if (backup.exists() && !backup.delete()) {
            // 未能完成提交，下次读取仍恢复旧数据，本次也不能提示保存成功。
            throw new IOException("收藏保存失败");
        }
        revision++;
    }
}
