package com.github.tvbox.osc.ui.activity;

import android.view.View;
import android.widget.TextView;
import android.widget.Toast;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.finder.AutoSourceManager;
import com.github.tvbox.osc.finder.LiveSourceFinder;
import com.github.tvbox.osc.finder.LiveSourceStore;
import com.github.tvbox.osc.finder.LiveFavoriteStore;
import com.github.tvbox.osc.ui.dialog.LiveSourceUrlDialog;
import com.github.tvbox.osc.util.HawkConfig;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;
import com.orhanobut.hawk.Hawk;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;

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
    private String currentLiveUrl = "";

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
        sourceList.setMemoryFocus(true);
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
    protected void onStart() {
        super.onStart();
        EventBus.getDefault().register(this);
    }

    @Override
    protected void onStop() {
        EventBus.getDefault().unregister(this);
        super.onStop();
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void onLiveSourceChanged(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_LIVE_API_URL_CHANGE) {
            refreshCurrentSource();
        }
    }

    private void refreshCurrentSource() {
        currentLiveUrl = Hawk.get(HawkConfig.LIVE_API_URL, "");
        if (adapter != null) adapter.notifyDataSetChanged();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!refreshing && adapter != null) {
            showSavedSources();
        } else {
            refreshCurrentSource();
        }
    }

    /** 零网络：只读取 files/finder 下已经保存并验证过的直播表。 */
    private void showSavedSources() {
        List<LiveSourceFinder.Candidate> items = savedCandidates();
        showSources(items, selectedSourceUrl());
        if (items.size() == 1) {
            tvInfo.setText("直播收藏固定置顶；可查找或添加直播源，在频道列表中长按确定键收藏");
        } else {
            tvInfo.setText("已加载 " + (items.size() - 1)
                    + " 个本地保存的直播源，直播收藏固定置顶，点击一项即可切换");
        }
    }

    private String selectedSourceUrl() {
        int position = sourceList.getSelectedPosition();
        if (position < 0 || position >= adapter.getData().size()) return currentLiveUrl;
        LiveSourceFinder.Candidate item = adapter.getItem(position);
        return item == null ? currentLiveUrl : item.getVisitUrl();
    }

    private void showSources(List<LiveSourceFinder.Candidate> items, String focusUrl) {
        currentLiveUrl = Hawk.get(HawkConfig.LIVE_API_URL, "");
        adapter.setNewData(items);
        postListFocus(focusUrl);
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
                return Long.compare(b.getSavedAt(), a.getSavedAt());
            }
        });
        return LiveFavoriteStore.withFavoriteFirst(this, result);
    }

    private void discover() {
        if (refreshing) return;
        refreshing = true;
        setRefreshingUi(true);
        tvInfo.setText("正在查找、验证并保存直播源；已有源仍可切换");
        AutoSourceManager.get(this).discoverLiveAsync(true,
                new AutoSourceManager.LiveDiscoverCallback() {
                    @Override
                    public void onDone(List<LiveSourceFinder.Candidate> candidates, String error) {
                        if (isFinishing() || isDestroyed()) return;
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
                        showSources(merged, selectedSourceUrl());
                        int saved = 0;
                        for (LiveSourceFinder.Candidate item : merged) {
                            if (item.isSaved() && !LiveFavoriteStore.isFavoriteSource(item.getVisitUrl())) saved++;
                        }
                        tvInfo.setText("查找完成，本地已保存 " + saved + " 个源"
                                + (saved < merged.size() - 1 ? "，另有 "
                                + (merged.size() - 1 - saved) + " 个未保存，可点击重试"
                                : "，点击即可切换"));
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
            if (LiveFavoriteStore.isFavoriteSource(candidate.getVisitUrl())) continue;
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
                if (a.isSaved() != b.isSaved()) {
                    return a.isSaved() ? -1 : 1;
                }
                if (a.isSaved()) {
                    return Long.compare(b.getSavedAt(), a.getSavedAt());
                }
                return 0;
            }
        });
        return LiveFavoriteStore.withFavoriteFirst(this, result);
    }

    private void applyCandidate(final LiveSourceFinder.Candidate item) {
        if (applying) return;
        if (item.isSaved()) {
            applying = true;
            tvInfo.setText("正在切换到本地保存的直播源：" + item.getName());
            AutoSourceManager.get(this).useSavedLiveAsync(item.getLocalUrl(),
                    applyCallback(item.getVisitUrl()));
        } else {
            applyLiveSource(item.getUrl(), item.getName());
        }
    }

    private void applyLiveSource(final String url, final String name) {
        if (applying) return;
        applying = true;
        tvInfo.setText("正在验证并应用：" + name);
        AutoSourceManager.get(this).useLiveAsync(url, name, applyCallback(url));
    }

    private AutoSourceManager.LiveUseCallback applyCallback(final String selectedUrl) {
        return new AutoSourceManager.LiveUseCallback() {
            @Override
            public void onDone(boolean ok, String message) {
                applying = false;
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(LiveSourceManageActivity.this, message,
                        Toast.LENGTH_SHORT).show();
                if (ok) {
                    // 保留尚未保存的查找结果，按源身份恢复焦点，切换不再把当前项移到首行。
                    showSources(mergeWithSaved(new ArrayList<>(adapter.getData())), selectedUrl);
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
        return item.matchesUrl(currentLiveUrl);
    }

    private void postListFocus(final String focusUrl) {
        sourceList.post(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                if (adapter.getItemCount() > 0) {
                    int selected = 0;
                    for (int i = 0; i < adapter.getData().size(); i++) {
                        if (adapter.getData().get(i).matchesUrl(focusUrl)) {
                            selected = i;
                            break;
                        }
                    }
                    sourceList.setSelectedPosition(selected);
                    sourceList.setSelection(selected);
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
                    LiveFavoriteStore.isFavoriteSource(item.getVisitUrl())
                            ? "跨源收藏 · 本地自动保存"
                            : (item.getUrl().isEmpty() ? item.getLocalUrl() : item.getUrl()));
            helper.setText(R.id.tvLiveSourceStatus,
                    LiveFavoriteStore.isFavoriteSource(item.getVisitUrl())
                            ? "已收藏 " + item.getChannels() + " 个频道 · 在频道列表中长按确定键收藏或取消"
                            : item.isSaved()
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
