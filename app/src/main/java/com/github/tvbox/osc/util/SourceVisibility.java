package com.github.tvbox.osc.util;

import android.content.Context;
import android.content.SharedPreferences;

import com.github.tvbox.osc.base.App;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.SourceBean;

import java.util.ArrayList;
import java.util.List;

/** API 19 及以上共用同一份独立偏好；commit 成功后才更新内存和界面。 */
public final class SourceVisibility {
    private SourceVisibility() {}

    private static final class Holder {
        static final SourceVisibilityStore STORE = create();
        private static SourceVisibilityStore create() {
            final SharedPreferences prefs = App.getInstance().getSharedPreferences("source_visibility", Context.MODE_PRIVATE);
            return new SourceVisibilityStore(new SourceVisibilityStore.Storage() {
                public String read() { return prefs.getString("rules_v1", ""); }
                public boolean write(String json) { return prefs.edit().putString("rules_v1", json).commit(); }
            });
        }
    }

    public static SourceVisibilityStore store() { return Holder.STORE; }
    public static boolean isVisible(SourceBean source) { return store().isVisible(source, AdultFilter.needFilter()); }

    /** 缓存候选与跨线程晚到结果在显示前再次检查，避免隐藏后仍从旧搜索结果换入。 */
    public static List<Movie.Video> visibleVideos(List<Movie.Video> videos) {
        List<Movie.Video> visible = new ArrayList<>();
        if (videos != null) for (Movie.Video video : videos) {
            if (video != null && isVisible(ApiConfig.get().getSource(video.sourceKey))) visible.add(video);
        }
        return visible;
    }
}
