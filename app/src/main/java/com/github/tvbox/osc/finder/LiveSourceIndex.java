package com.github.tvbox.osc.finder;

import android.content.Context;

import com.google.gson.Gson;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 直播源独立索引。直播表不是 TVBox 点播 JSON，不能混入点播源筛选流程。 */
public final class LiveSourceIndex {
    public static final String ASSET_NAME = "live_source_index.json";

    public static final class Entry {
        private String name;
        private String url;

        public String getName() {
            return name == null || name.trim().isEmpty() ? getUrl() : name.trim();
        }

        public String getUrl() {
            return url == null ? "" : url.trim();
        }
    }

    public static final class Discovery {
        private boolean enabled = true;
        private List<String> queries;
        private int maxRepos = 4;
        private List<String> filenames;

        public boolean isEnabled() {
            return enabled;
        }

        public List<String> getQueries() {
            return queries == null ? Collections.<String>emptyList() : queries;
        }

        public int getMaxRepos() {
            return maxRepos <= 0 ? 4 : Math.min(maxRepos, 8);
        }

        public List<String> getFilenames() {
            return filenames == null ? Collections.<String>emptyList() : filenames;
        }
    }

    private List<Entry> sources;
    private Discovery github;

    public static LiveSourceIndex fromAssets(Context context) {
        InputStream in = null;
        try {
            in = context.getAssets().open(ASSET_NAME);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int count;
            while ((count = in.read(buffer)) >= 0) {
                out.write(buffer, 0, count);
            }
            return parse(new String(out.toByteArray(), StandardCharsets.UTF_8));
        } catch (Throwable ignored) {
            return new LiveSourceIndex();
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    public static LiveSourceIndex parse(String json) {
        LiveSourceIndex result = new LiveSourceIndex();
        if (json == null || json.trim().isEmpty()) {
            return result;
        }
        try {
            LiveSourceIndex parsed = new Gson().fromJson(json, LiveSourceIndex.class);
            if (parsed != null) {
                result = parsed;
            }
        } catch (Throwable ignored) {
        }
        if (result.sources == null) {
            result.sources = new ArrayList<>();
        }
        if (result.github == null) {
            result.github = new Discovery();
        }
        return result;
    }

    public List<Entry> getSources() {
        if (sources == null) {
            return Collections.emptyList();
        }
        List<Entry> valid = new ArrayList<>();
        for (Entry entry : sources) {
            if (entry != null && entry.getUrl().startsWith("http")) {
                valid.add(entry);
            }
        }
        return valid;
    }

    public Discovery getGithub() {
        return github == null ? (github = new Discovery()) : github;
    }
}
