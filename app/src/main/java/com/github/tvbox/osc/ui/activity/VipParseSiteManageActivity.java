package com.github.tvbox.osc.ui.activity;

import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.ui.dialog.BaseDialog;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.vip.VipParseClient;
import com.github.tvbox.osc.vip.VipParseClient.ParseLineItem;
import com.github.tvbox.osc.vip.VipParseSiteStore;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import okhttp3.HttpUrl;

/** 网页解析接口管理；顺序和启用状态直接决定下次自动解析的尝试顺序。 */
public class VipParseSiteManageActivity extends BaseActivity {
    private VipParseSiteStore store;
    private List<ParseLineItem> sites;
    private TvRecyclerView siteList;
    private SiteAdapter adapter;

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_vip_parse_sites;
    }

    @Override
    protected void init() {
        store = new VipParseSiteStore(this);
        sites = loadSites();
        siteList = findViewById(R.id.parseSiteList);
        siteList.setLayoutManager(new V7LinearLayoutManager(this, 1, false));
        siteList.setMemoryFocus(true);
        adapter = new SiteAdapter();
        siteList.setAdapter(adapter);
        siteList.setOnItemListener(new TvRecyclerView.OnItemListener() {
            @Override
            public void onItemPreSelected(TvRecyclerView parent, View itemView, int position) {
            }

            @Override
            public void onItemSelected(TvRecyclerView parent, View itemView, int position) {
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                ParseLineItem site = adapter.getItem(position);
                if (site != null) showActions(site);
            }
        });
        findViewById(R.id.btnAddParseSite).setOnClickListener(v -> showEdit(null));
        findViewById(R.id.btnResetParseSites).setOnClickListener(v -> confirm(
                "恢复默认将替换自定义接口及顺序，是否继续？", "恢复默认", () -> {
                    store.reset();
                    sites = loadSites();
                    refresh(null);
                    toast("已恢复默认，无名小站优先");
                }));
        refresh(null);
    }

    private List<ParseLineItem> loadSites() {
        return VipParseClient.listParseSites(Hawk.get(HawkConfig.VIP_PARSE_CUSTOM_URL, ""));
    }

    private void showEdit(final ParseLineItem original) {
        BaseDialog dialog = new BaseDialog(this);
        dialog.setContentView(R.layout.dialog_vip_parse_site_edit);
        dialog.setCanceledOnTouchOutside(false);
        ((TextView) dialog.findViewById(R.id.tvParseSiteDialogTitle))
                .setText(original == null ? "新增接口站" : "编辑接口站");
        EditText nameInput = dialog.findViewById(R.id.inputParseSiteName);
        EditText urlInput = dialog.findViewById(R.id.inputParseSiteUrl);
        nameInput.setSelectAllOnFocus(true);
        urlInput.setSelectAllOnFocus(true);
        if (original != null) {
            nameInput.setText(original.label);
            urlInput.setText(original.url);
        }
        dialog.findViewById(R.id.btnCancelParseSite).setOnClickListener(v -> dialog.dismiss());
        dialog.findViewById(R.id.btnSaveParseSite).setOnClickListener(v -> {
            String url = VipParseSiteStore.normalizeUrl(urlInput.getText().toString());
            if (url == null) {
                toast("请输入有效的 HTTP 或 HTTPS 接口地址");
                urlInput.requestFocus();
                return;
            }
            for (ParseLineItem existing : sites) {
                if (existing != original && url.equals(existing.url)) {
                    toast("该接口地址已存在，请编辑现有接口");
                    return;
                }
            }
            String name = nameInput.getText().toString().trim();
            if (name.isEmpty()) name = HttpUrl.parse(url).host();
            ParseLineItem updated = new ParseLineItem(
                    original == null ? "site:" + UUID.randomUUID() : original.key,
                    name, url, original == null || original.enabled);
            if (original == null) sites.add(updated);
            else sites.set(sites.indexOf(original), updated);
            dialog.dismiss();
            persist(updated.key, "接口已保存");
        });
        dialog.show();
        nameInput.requestFocus();
    }

    private void showActions(final ParseLineItem site) {
        int index = sites.indexOf(site);
        List<String> actions = new ArrayList<>();
        actions.add("编辑接口");
        if (index > 0) {
            actions.add("上移");
            actions.add("置顶");
        }
        if (index < sites.size() - 1) actions.add("下移");
        actions.add(site.enabled ? "停用接口" : "启用接口");
        actions.add("删除接口");
        SelectDialog<String> dialog = new SelectDialog<>(this);
        dialog.setTip(site.label);
        BaseQuickAdapter<String, BaseViewHolder> actionAdapter =
                new BaseQuickAdapter<String, BaseViewHolder>(R.layout.item_dialog_select, actions) {
            @Override
            protected void convert(BaseViewHolder helper, String action) {
                helper.setText(R.id.tvName, action);
            }
        };
        actionAdapter.setOnItemClickListener((a, view, position) -> {
                String action = actions.get(position);
                dialog.dismiss();
                switch (action) {
                    case "编辑接口":
                        showEdit(site);
                        break;
                    case "上移":
                        move(site, -1);
                        break;
                    case "下移":
                        move(site, 1);
                        break;
                    case "置顶":
                        if (VipParseSiteStore.move(sites, sites.indexOf(site), 0)) {
                            persist(site.key, "接口已置顶");
                        }
                        break;
                    case "停用接口":
                    case "启用接口":
                        sites.set(sites.indexOf(site), new ParseLineItem(
                                site.key, site.label, site.url, !site.enabled));
                        persist(site.key, site.enabled ? "接口已停用" : "接口已启用");
                        break;
                    case "删除接口":
                        confirm("确定删除接口：" + site.label + "？", "删除", () -> {
                            int oldIndex = sites.indexOf(site);
                            sites.remove(site);
                            String next = sites.isEmpty() ? null
                                    : sites.get(Math.min(oldIndex, sites.size() - 1)).key;
                            persist(next, "接口已删除");
                        });
                        break;
                }
        });
        TvRecyclerView actionList = dialog.findViewById(R.id.list);
        actionList.setAdapter(actionAdapter);
        actionList.setSelectedPosition(0);
        actionList.setSelection(0);
        dialog.show();
    }

    private void move(ParseLineItem site, int offset) {
        int from = sites.indexOf(site);
        if (VipParseSiteStore.move(sites, from, from + offset)) {
            persist(site.key, "接口顺序已保存");
        }
    }

    private void persist(String focusKey, String message) {
        store.save(sites);
        refresh(focusKey);
        toast(message);
    }

    private void refresh(String focusKey) {
        adapter.setNewData(new ArrayList<>(sites));
        int enabled = 0;
        String first = "";
        for (ParseLineItem site : sites) {
            if (site.enabled) {
                if (enabled == 0) first = site.label;
                enabled++;
            }
        }
        ((TextView) findViewById(R.id.tvParseSitesInfo)).setText(enabled == 0
                ? "尚无启用接口，直链视频仍可直接播放"
                : "已启用 " + enabled + " 个接口 · 优先尝试：" + first);
        siteList.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (sites.isEmpty()) {
                findViewById(R.id.btnAddParseSite).requestFocus();
                return;
            }
            int selected = 0;
            for (int i = 0; i < sites.size(); i++) {
                if (sites.get(i).key.equals(focusKey)) {
                    selected = i;
                    break;
                }
            }
            siteList.setSelectedPosition(selected);
            siteList.setSelection(selected);
        });
    }

    private void confirm(String message, String action, Runnable onConfirm) {
        new TipDialog(this, message, action, "取消", new TipDialog.OnListener() {
            @Override
            public void left() {
                onConfirm.run();
            }

            @Override
            public void right() {
            }

            @Override
            public void cancel() {
            }
        }).show();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private class SiteAdapter extends BaseQuickAdapter<ParseLineItem, BaseViewHolder> {
        SiteAdapter() {
            super(R.layout.item_vip_parse_site, new ArrayList<>());
        }

        @Override
        protected void convert(BaseViewHolder helper, ParseLineItem site) {
            int index = sites.indexOf(site);
            helper.setText(R.id.tvParseSiteOrder, String.valueOf(index + 1));
            helper.setText(R.id.tvParseSiteName, site.label);
            helper.setText(R.id.tvParseSiteUrl, site.url);
            helper.setText(R.id.tvParseSiteState, site.enabled ? "已启用" : "已停用，不参与解析");
            View up = helper.getView(R.id.btnParseSiteUp);
            View down = helper.getView(R.id.btnParseSiteDown);
            up.setEnabled(index > 0);
            down.setEnabled(index < sites.size() - 1);
            up.setAlpha(up.isEnabled() ? 1f : 0.35f);
            down.setAlpha(down.isEnabled() ? 1f : 0.35f);
            up.setOnClickListener(v -> move(site, -1));
            down.setOnClickListener(v -> move(site, 1));
            helper.getView(R.id.btnEditParseSite).setOnClickListener(v -> showEdit(site));
        }
    }
}
