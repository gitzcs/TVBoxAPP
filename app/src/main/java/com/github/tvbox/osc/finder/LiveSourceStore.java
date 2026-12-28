package com.github.tvbox.osc.finder;

import android.content.Context;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;

/** 将已验证直播源保存到 App 私有目录，避免把直播表混进点播合并配置。 */
public final class LiveSourceStore {
    public static final String SCHEME = "live://";
    public static final String FILE_NAME = "discovered.m3u";
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    private LiveSourceStore() {
    }

    public static boolean isLocal(String url) {
        return url != null && url.startsWith(SCHEME);
    }

    public static String urlFor(String remoteUrl) {
        long value = remoteUrl == null ? 0L : ((long) remoteUrl.hashCode()) & 0xffffffffL;
        return SCHEME + Long.toHexString(value) + ".m3u";
    }

    public static boolean write(Context context, String remoteUrl) {
        if (remoteUrl == null || !remoteUrl.startsWith("http")) {
            return false;
        }
        FinderResult result = GithubMirrorFetcher.fetchText(remoteUrl.trim(), 12);
        if (!result.isOk() || LiveSourceFinder.countChannels(result.getData()) <= 0) {
            return false;
        }
        File file = fileFor(context, urlFor(remoteUrl));
        if (file == null) {
            return false;
        }
        File dir = file.getParentFile();
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            return false;
        }
        File tmp = new File(dir, file.getName() + ".tmp");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(tmp);
            out.write(result.getData().getBytes(UTF_8));
            out.getFD().sync();
        } catch (IOException ignored) {
            close(out);
            tmp.delete();
            return false;
        }
        close(out);
        if (file.exists() && !file.delete()) {
            tmp.delete();
            return false;
        }
        return tmp.renameTo(file);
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
        return new File(new File(context.getFilesDir(), "finder"), name);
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
