package com.github.tvbox.osc.ui.activity;

import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.finder.AutoSourceManager;
import com.github.tvbox.osc.finder.LiveSourceFinder;
import com.github.tvbox.osc.finder.LiveSourceStore;
import com.github.tvbox.osc.ui.dialog.LiveSourceUrlDialog;
import com.github.tvbox.osc.util.HawkConfig;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;
import com.orhanobut.hawk.Hawk;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 设置中的直播源列表：进入先展示本地已保存列表，手动操作时才联网查找。
 * 交互与点播配置管理保持一致，直播表仍完全独立于点播配置。
 */
public class LiveSourceManageActivity extends BaseActivity {
    private TvRecyclerView sourceList;
    private LiveSourceAdapter adapter;
    private TextView tvInfo;
    private TextView btnRefresh;
    private boolean refreshing;
    private boolean applying;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_live_source_manage;
    }

    @Override
    protected void init() {
        tvInfo = findViewById(R.id.tvLiveSourceInfo);
        btnRefresh = findViewById(R.id.btnRefreshLiveSource);
        sourceList = findViewById(R.id.liveSourceList);
        sourceList.setLayoutManager(new V7LinearLayoutManager(this, 1, false));
        adapter = new LiveSourceAdapter(new ArrayList<LiveSourceFinder.Candidate>());
        sourceList.setAdapter(adapter);
        adapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter baseAdapter, View view, int position) {
                LiveSourceFinder.Candidate item = adapter.getItem(position);
                if (item != null) applyCandidate(item);
            }
        });
        findViewById(R.id.btnAddLiveSource).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                new LiveSourceUrlDialog(LiveSourceManageActivity.this,
                        Hawk.get(HawkConfig.LIVE_API_URL, ""),
                        new LiveSourceUrlDialog.OnSaveListener() {
                            @Override
                            public void onSave(String url) {
                                applyLiveSource(url, "手动直播源");
                            }
                        }).show();
            }
        });
        btnRefresh.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                discover();
            }
        });
        showSavedSources();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!refreshing && adapter != null) {
            showSavedSources();
        }
    }

    /** 零网络：只读取 files/finder 下已经保存并验证过的直播表。 */
    private void showSavedSources() {
        List<LiveSourceFinder.Candidate> items = savedCandidates();
        adapter.setNewData(items);
        if (items.isEmpty()) {
            tvInfo.setText("暂无本地保存的直播源，可点击“查找可用源”或“手动添加”");
        } else {
            tvInfo.setText("已加载 " + items.size()
                    + " 个本地保存的直播源，点击一项即可切换");
        }
        postListFocus();
    }

    private List<LiveSourceFinder.Candidate> savedCandidates() {
        List<LiveSourceFinder.Candidate> result = new ArrayList<>();
        for (LiveSourceStore.SavedSource source
                : LiveSourceStore.listSaved(this)) {
            result.add(source.toCandidate());
        }
        Collections.sort(result, new Comparator<LiveSourceFinder.Candidate>() {
            @Override
            public int compare(LiveSourceFinder.Candidate a,
                               LiveSourceFinder.Candidate b) {
                boolean currentA = isCurrent(a);
                boolean currentB = isCurrent(b);
                if (currentA != currentB) {
                    return currentA ? -1 : 1;
                }
                return Long.compare(b.getSavedAt(), a.getSavedAt());
            }
        });
        return result;
    }

    private void discover() {
        if (refreshing) return;
        refreshing = true;
        setRefreshingUi(true);
        tvInfo.setText("正在查找并抽检直播源；本地列表会保留到查找完成");
        AutoSourceManager.get(this).discoverLiveAsync(true,
                new AutoSourceManager.LiveDiscoverCallback() {
                    @Override
                    public void onDone(List<LiveSourceFinder.Candidate> candidates, String error) {
                        refreshing = false;
                        setRefreshingUi(false);
                        if (error != null) {
                            showSavedSources();
                            tvInfo.setText("查找失败，已保留本地列表：" + error);
                            return;
                        }
                        if (candidates == null || candidates.isEmpty()) {
                            showSavedSources();
                            tvInfo.setText("没有找到新的可用源，已保留本地列表");
                            return;
                        }
                        List<LiveSourceFinder.Candidate> merged =
                                mergeWithSaved(candidates);
                        adapter.setNewData(merged);
                        tvInfo.setText("本地已保存与在线抽检共 " + merged.size()
                                + " 项，点击即可应用");
                        postListFocus();
                    }
                });
    }

    private List<LiveSourceFinder.Candidate> mergeWithSaved(
            List<LiveSourceFinder.Candidate> discovered) {
        List<LiveSourceStore.SavedSource> savedSources =
                LiveSourceStore.listSaved(this);
        Map<String, LiveSourceStore.SavedSource> savedByRemote =
                new LinkedHashMap<>();
        Map<String, LiveSourceStore.SavedSource> savedByLocal =
                new LinkedHashMap<>();
        for (LiveSourceStore.SavedSource source : savedSources) {
            savedByRemote.put(source.getRemoteUrl(), source);
            savedByLocal.put(source.getLocalUrl(), source);
        }
        List<LiveSourceFinder.Candidate> result = new ArrayList<>();
        Map<String, Boolean> seen = new HashMap<>();
        for (LiveSourceFinder.Candidate candidate : discovered) {
            if (candidate == null) continue;
            String remoteUrl = candidate.getUrl() == null
                    ? "" : candidate.getUrl().trim();
            if (seen.containsKey(candidate.getVisitUrl())
                    || (!remoteUrl.isEmpty() && seen.containsKey(remoteUrl))) {
                continue;
            }
            LiveSourceStore.SavedSource saved =
                    savedByRemote.get(remoteUrl);
            if (saved == null && !remoteUrl.isEmpty()) {
                saved = savedByLocal.get(LiveSourceStore.urlFor(remoteUrl));
            }
            // 合并去重时以本地保存表为准，展示真实的本机频道统计；
            // 在线抽检数据用于发现新源，不覆盖本地表已有的名称和数量。
            LiveSourceFinder.Candidate item = saved == null
                    ? candidate : saved.toCandidate();
            result.add(item);
            seen.put(item.getVisitUrl(), Boolean.TRUE);
            seen.put(item.getUrl(), Boolean.TRUE);
        }
        for (LiveSourceStore.SavedSource saved : savedSources) {
            LiveSourceFinder.Candidate item = saved.toCandidate();
            if (!seen.containsKey(item.getVisitUrl())
                    && !seen.containsKey(item.getUrl())) {
                result.add(item);
            }
        }
        Collections.sort(result, new Comparator<LiveSourceFinder.Candidate>() {
            @Override
            public int compare(LiveSourceFinder.Candidate a,
                               LiveSourceFinder.Candidate b) {
                boolean currentA = isCurrent(a);
                boolean currentB = isCurrent(b);
                if (currentA != currentB) {
                    return currentA ? -1 : 1;
                }
                if (a.isSaved() != b.isSaved()) {
                    return a.isSaved() ? -1 : 1;
                }
                if (a.isSaved()) {
                    return Long.compare(b.getSavedAt(), a.getSavedAt());
                }
                return 0;
            }
        });
        return result;
    }

    private void applyCandidate(final LiveSourceFinder.Candidate item) {
        if (applying) return;
        if (item.isSaved()) {
            applying = true;
            tvInfo.setText("正在切换到本地保存的直播源：" + item.getName());
            AutoSourceManager.get(this).useSavedLiveAsync(item.getLocalUrl(),
                    applyCallback());
        } else {
            applyLiveSource(item.getUrl(), item.getName());
        }
    }

    private void applyLiveSource(final String url, final String name) {
        if (applying) return;
        applying = true;
        tvInfo.setText("正在验证并应用：" + name);
        AutoSourceManager.get(this).useLiveAsync(url, name, applyCallback());
    }

    private AutoSourceManager.LiveUseCallback applyCallback() {
        return new AutoSourceManager.LiveUseCallback() {
            @Override
            public void onDone(boolean ok, String message) {
                applying = false;
                if (isFinishing()) return;
                Toast.makeText(LiveSourceManageActivity.this, message,
                        Toast.LENGTH_SHORT).show();
                if (ok) {
                    showSavedSources();
                }
                tvInfo.setText(message);
            }
        };
    }

    private void setRefreshingUi(boolean nowRefreshing) {
        btnRefresh.setText(nowRefreshing ? "查找中…" : "查找可用源");
        btnRefresh.setAlpha(nowRefreshing ? 0.45f : 1.0f);
    }

    private boolean isCurrent(LiveSourceFinder.Candidate item) {
        String current = Hawk.get(HawkConfig.LIVE_API_URL, "");
        if (current == null || current.isEmpty()) {
            return false;
        }
        if (current.equals(item.getVisitUrl())) {
            return true;
        }
        if (item.getUrl().startsWith("http") && current.equals(item.getUrl())) {
            return true;
        }
        return item.getUrl().startsWith("http")
                && current.equals(LiveSourceStore.urlFor(item.getUrl()));
    }

    private void postListFocus() {
        sourceList.post(new Runnable() {
            @Override
            public void run() {
                if (adapter.getItemCount() > 0) {
                    if (sourceList.getSelectedPosition() < 0) {
                        sourceList.setSelectedPosition(0);
                    }
                    sourceList.requestDefaultFocus();
                } else {
                    btnRefresh.requestFocus();
                }
            }
        });
    }

    private class LiveSourceAdapter extends BaseQuickAdapter<LiveSourceFinder.Candidate,
            BaseViewHolder> {
        LiveSourceAdapter(List<LiveSourceFinder.Candidate> data) {
            super(R.layout.item_live_source, data);
        }

        @Override
        protected void convert(BaseViewHolder helper,
                               final LiveSourceFinder.Candidate item) {
            boolean current = isCurrent(item);
            TextView state = helper.getView(R.id.tvLiveSourceState);
            state.setText(current ? "★" : "✓");
            state.setTextColor(getResources().getColor(
                    current ? R.color.accent : R.color.dialog_text_primary));

            helper.setText(R.id.tvLiveSourceName,
                    current ? "★ " + item.getName() + "（正在使用）" : item.getName());
            helper.setText(R.id.tvLiveSourceUrl,
                    item.getUrl().isEmpty() ? item.getLocalUrl() : item.getUrl());
            helper.setText(R.id.tvLiveSourceStatus,
                    item.isSaved()
                            ? "本地已保存 " + item.getVerifiedStreams()
                            + " 个可播频道 · 央视/卫视 "
                            + item.getPreferredChannels() + " 个"
                            : "已抽检 " + item.getVerifiedStreams()
                            + " 条 · 大陆已验证 "
                            + item.getMainlandVerifiedStreams()
                            + " 条 · 央视/卫视 "
                            + item.getPreferredChannels() + " 个 / 共 "
                            + item.getChannels() + " 条");

            TextView button = helper.getView(R.id.btnUseLiveSource);
            button.setText(current ? "✓ 当前" : (item.isSaved() ? "使用" : "应用"));
            button.setTextColor(getResources().getColor(
                    current ? R.color.accent : android.R.color.white));
            button.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    applyCandidate(item);
                }
            });
        }
    }
}
