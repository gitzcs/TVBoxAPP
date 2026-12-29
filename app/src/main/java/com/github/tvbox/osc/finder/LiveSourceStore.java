package com.github.tvbox.osc.finder;

import android.content.Context;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Type;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 将已验证直播源保存到 App 私有目录，避免把直播表混进点播合并配置。 */
public final class LiveSourceStore {
    public static final String SCHEME = "live://";
    public static final String FILE_NAME = "discovered.m3u";
    private static final String INDEX_FILE = "live_sources.json";
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private LiveSourceStore() {
    }

    /** 本地保存的一条直播源，设置页列表直接使用它，不触发网络。 */
    public static final class SavedSource {
        private String name;
        private String remoteUrl;
        private String localUrl;
        private int channels;
        private int verifiedStreams;
        private int mainlandVerifiedStreams;
        private int preferredChannels;
        private long savedAt;

        SavedSource() {
        }

        SavedSource(String name, String remoteUrl, String localUrl,
                    LiveSourceFinder.PlaylistSummary summary, long savedAt) {
            this.name = name;
            this.remoteUrl = remoteUrl;
            this.localUrl = localUrl;
            this.channels = summary == null ? 0 : summary.getChannels();
            this.verifiedStreams = channels;
            this.mainlandVerifiedStreams = summary == null
                    ? 0 : summary.getMainlandChannels();
            this.preferredChannels = summary == null
                    ? 0 : summary.getPreferredChannels();
            this.savedAt = savedAt;
        }

        public String getName() {
            return name == null || name.trim().isEmpty() ? remoteUrl : name;
        }

        public String getRemoteUrl() {
            return remoteUrl == null ? "" : remoteUrl;
        }

        public String getLocalUrl() {
            return localUrl == null ? "" : localUrl;
        }

        public int getChannels() {
            return channels;
        }

        public int getVerifiedStreams() {
            return verifiedStreams;
        }

        public int getMainlandVerifiedStreams() {
            return mainlandVerifiedStreams;
        }

        public int getPreferredChannels() {
            return preferredChannels;
        }

        public long getSavedAt() {
            return savedAt;
        }

        public LiveSourceFinder.Candidate toCandidate() {
            return LiveSourceFinder.Candidate.saved(getName(), getRemoteUrl(),
                    getLocalUrl(), channels, verifiedStreams,
                    mainlandVerifiedStreams, preferredChannels, savedAt);
        }
    }

    public static boolean isLocal(String url) {
        return url != null && url.startsWith(SCHEME);
    }

    public static String urlFor(String remoteUrl) {
        long value = remoteUrl == null ? 0L : ((long) remoteUrl.hashCode()) & 0xffffffffL;
        return SCHEME + Long.toHexString(value) + ".m3u";
    }

    public static boolean write(Context context, String remoteUrl) {
        return write(context, null, remoteUrl);
    }

    public static boolean write(Context context, String name, String remoteUrl) {
        String safeRemoteUrl = remoteUrl == null ? "" : remoteUrl.trim();
        if (!safeRemoteUrl.startsWith("http")) {
            return false;
        }
        FinderResult result = GithubMirrorFetcher.fetchText(safeRemoteUrl, 12);
        String playable = result.isOk()
                ? LiveSourceFinder.buildPlayablePlaylist(result.getData()) : null;
        return saveVerified(context, name, safeRemoteUrl, playable) != null;
    }

    /** 保存已经验证过的频道表，无网络请求；查找过程每完成一条即可入库。 */
    public static synchronized SavedSource saveVerified(Context context, String name,
                                                        String remoteUrl, String playable) {
        String safeRemoteUrl = remoteUrl == null ? "" : remoteUrl.trim();
        if ((!safeRemoteUrl.startsWith("http://")
                && !safeRemoteUrl.startsWith("https://")) || playable == null) {
            return null;
        }
        LiveSourceFinder.PlaylistSummary summary =
                LiveSourceFinder.summarizePlaylist(playable);
        if (summary.getChannels() <= 0) return null;
        String localUrl = urlFor(safeRemoteUrl);
        File file = fileFor(context, localUrl);
        if (file == null) {
            return null;
        }
        File dir = file.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            return null;
        }
        File tmp = new File(dir, file.getName() + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(playable.getBytes(UTF_8));
            out.getFD().sync();
        } catch (IOException ignored) {
            close(out);
            tmp.delete();
            return null;
        }
        close(out);
        if (!tmp.renameTo(file)) {
            if (file.exists() && !file.delete()) {
                tmp.delete();
                return null;
            }
            if (!tmp.renameTo(file)) {
                tmp.delete();
                return null;
            }
        }
        if (!file.isFile()) {
            return null;
        }
        String safeName = name == null || name.trim().isEmpty()
                ? findBuiltInName(context, safeRemoteUrl) : name.trim();
        SavedSource saved = new SavedSource(safeName, safeRemoteUrl,
                localUrl, summary, System.currentTimeMillis());
        return recordSaved(context, saved) ? saved : null;
    }

    public static String read(Context context, String url) {
        File file = fileFor(context, url);
        if (file == null || !file.isFile()) {
            return null;
        }
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
            }
            return new String(out.toByteArray(), UTF_8);
        } catch (IOException ignored) {
            return null;
        } finally {
            close(in);
        }
    }

    static File fileFor(Context context, String url) {
        if (url == null || !url.startsWith(SCHEME)) {
            return null;
        }
        String name = url.substring(SCHEME.length());
        if (name.isEmpty() || name.contains("/") || name.contains("\\") || name.contains("..")) {
            return null;
        }
        return new File(finderDir(context), name);
    }

    /** 读取本地已保存直播源：零网络，并自动纳管旧版本遗留的直播表文件。 */
    public static synchronized List<SavedSource> listSaved(Context context) {
        List<SavedSource> saved = readSavedIndex(context);
        Map<String, SavedSource> byLocal = new LinkedHashMap<>();
        List<SavedSource> result = new ArrayList<>();
        for (SavedSource item : saved) {
            if (item == null || item.getLocalUrl().isEmpty()) {
                continue;
            }
            File file = fileFor(context, item.getLocalUrl());
            if (file == null || !file.isFile() || byLocal.containsKey(item.getLocalUrl())) {
                continue;
            }
            byLocal.put(item.getLocalUrl(), item);
            result.add(item);
        }

        File dir = finderDir(context);
        File[] files = dir == null ? null : dir.listFiles();
        boolean changed = result.size() != saved.size();
        if (files != null) {
            List<File> legacy = new ArrayList<>();
            for (File file : files) {
                if (file != null && file.isFile() && file.getName().endsWith(".m3u")
                        && !byLocal.containsKey(SCHEME + file.getName())) {
                    legacy.add(file);
                }
            }
            Collections.sort(legacy, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (File file : legacy) {
                String localUrl = SCHEME + file.getName();
                String content = read(context, localUrl);
                if (content == null) {
                    continue;
                }
                LiveSourceIndex.Entry builtIn = findBuiltIn(context, localUrl);
                String remoteUrl = builtIn == null ? localUrl : builtIn.getUrl();
                String name = builtIn == null ? "本地直播源" : builtIn.getName();
                SavedSource item = new SavedSource(name, remoteUrl, localUrl,
                        LiveSourceFinder.summarizePlaylist(content),
                        file.lastModified());
                result.add(item);
                byLocal.put(localUrl, item);
                changed = true;
            }
        }
        if (changed) {
            writeSavedIndex(context, result);
        }
        return result;
    }

    /** 返回当前本地直播源对应的显示名称；旧文件会顺便迁移到列表索引。 */
    public static synchronized String nameForLocalSource(Context context,
                                                         String localUrl) {
        if (LiveFavoriteStore.isFavoriteSource(localUrl)) return LiveFavoriteStore.NAME;
        if (!isLocal(localUrl)) {
            return "";
        }
        for (SavedSource source : listSaved(context)) {
            if (source != null && localUrl.equals(source.getLocalUrl())) {
                return source.getName();
            }
        }
        return "";
    }

    private static boolean recordSaved(Context context, SavedSource source) {
        List<SavedSource> saved = readSavedIndex(context);
        for (int i = saved.size() - 1; i >= 0; i--) {
            SavedSource item = saved.get(i);
            if (item != null && (source.getLocalUrl().equals(item.getLocalUrl())
                    || source.getRemoteUrl().equals(item.getRemoteUrl()))) {
                saved.remove(i);
            }
        }
        saved.add(0, source);
        return writeSavedIndex(context, saved);
    }

    private static List<SavedSource> readSavedIndex(Context context) {
        File file = new File(finderDir(context), INDEX_FILE);
        if (!file.isFile()) {
            return new ArrayList<>();
        }
        InputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) != -1) {
                out.write(buffer, 0, count);
            }
            Type type = new TypeToken<List<SavedSource>>() {
            }.getType();
            List<SavedSource> result = new Gson().fromJson(
                    new String(out.toByteArray(), UTF_8), type);
            return result == null ? new ArrayList<SavedSource>() : result;
        } catch (Throwable ignored) {
            return new ArrayList<>();
        } finally {
            close(in);
        }
    }

    private static boolean writeSavedIndex(Context context,
                                       List<SavedSource> saved) {
        File dir = finderDir(context);
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            return false;
        }
        File file = new File(dir, INDEX_FILE);
        File tmp = new File(dir, INDEX_FILE + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(new Gson().toJson(saved).getBytes(UTF_8));
            out.getFD().sync();
        } catch (IOException ignored) {
            close(out);
            tmp.delete();
            return false;
        }
        close(out);
        if (!tmp.renameTo(file)) {
            if (file.exists() && !file.delete()) {
                tmp.delete();
                return false;
            }
            if (!tmp.renameTo(file)) {
                tmp.delete();
                return false;
            }
        }
        return true;
    }

    private static String findBuiltInName(Context context, String remoteUrl) {
        LiveSourceIndex.Entry entry = findBuiltIn(context, urlFor(remoteUrl));
        return entry == null ? remoteUrl : entry.getName();
    }

    private static LiveSourceIndex.Entry findBuiltIn(Context context, String localUrl) {
        LiveSourceIndex index = LiveSourceIndex.fromAssets(context);
        for (LiveSourceIndex.Entry entry : index.getSources()) {
            if (urlFor(entry.getUrl()).equals(localUrl)) {
                return entry;
            }
        }
        return null;
    }

    private static File finderDir(Context context) {
        return new File(context.getFilesDir(), "finder");
    }

    private static void close(java.io.Closeable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
            }
        }
    }
}
