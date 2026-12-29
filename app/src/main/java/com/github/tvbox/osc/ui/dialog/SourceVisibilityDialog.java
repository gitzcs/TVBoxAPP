package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.content.Intent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.ui.activity.SettingActivity;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.util.SourceIdentity;
import com.github.tvbox.osc.util.SourceVisibility;
import com.github.tvbox.osc.util.SourceVisibilityStore;
import com.owen.tvrecyclerview.widget.TvRecyclerView;

import org.greenrobot.eventbus.EventBus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 点播源选择与隐藏管理共用入口，名单为空时管理按钮仍然可达。 */
public final class SourceVisibilityDialog extends BaseDialog {
    public interface OnSelect { void select(SourceBean source); }
    private final OnSelect onSelect;
    private final List<SourceBean> sources = new ArrayList<>();
    private final List<SourceVisibilityStore.Rule> rules = new ArrayList<>();
    private final Set<String> currentIds = new HashSet<>();
    private final Rows adapter = new Rows();
    private final boolean management;

    public SourceVisibilityDialog(Context context, OnSelect onSelect) {
        super(context);
        this.onSelect = onSelect;
        this.management = onSelect == null;
        setContentView(R.layout.dialog_source_visibility);
        ((TextView) findViewById(R.id.sourceDialogTitle)).setText(management ? "18+管理" : "请选择主页站点");
        ((TextView) findViewById(R.id.sourceDialogTip)).setText(management
                ? "手动隐藏始终生效，与 18+ 开关无关。纠正误判仅解除整站过滤，单条内容仍按开关过滤。"
                : "隐藏后保留原配置、收藏与历史，可在管理名单中恢复。");
        TextView manage = findViewById(R.id.sourceDialogManage);
        manage.setText(management ? "关闭" : context instanceof SettingActivity ? "18+管理" : "前往设置管理隐藏站点");
        manage.setOnClickListener(v -> {
            if (management) dismiss();
            else if (context instanceof SettingActivity) {
                SourceVisibilityDialog dialog = new SourceVisibilityDialog(context, null);
                dialog.setOnDismissListener(ignored -> refreshRows());
                dialog.show();
            } else {
                dismiss();
                context.startActivity(new Intent(context, SettingActivity.class));
            }
        });
        ((TvRecyclerView) findViewById(R.id.sourceDialogList)).setAdapter(adapter);
        refreshRows();
    }

    public static void manage(Context context) {
        if (context instanceof SettingActivity) new SourceVisibilityDialog(context, null).show();
    }

    public static void confirmHide(Context context, SourceBean source, Runnable changed) {
        if (source == null || source.getKey().isEmpty()) {
            Toast.makeText(context, "暂无可隐藏站点，请到设置的18+管理中恢复站点", Toast.LENGTH_SHORT).show();
            return;
        }
        TipDialog dialog = new TipDialog(context, "隐藏站点「" + source.getName()
                + "」？\n将从切源和搜索中隐藏，原配置、收藏与历史保留。可在设置的18+管理中恢复。",
                "取消", "隐藏", new TipDialog.OnListener() {
            public void left() {}
            public void cancel() {}
            public void right() {
                try {
                    SourceVisibility.store().hide(source);
                    EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SOURCE_VISIBILITY_CHANGE));
                    if (changed != null) changed.run();
                } catch (IllegalStateException error) {
                    Toast.makeText(context, error.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
        });
        dialog.show();
        dialog.findViewById(R.id.leftBtn).setFocusableInTouchMode(true);
        dialog.findViewById(R.id.leftBtn).requestFocus();
    }

    private void refreshRows() {
        sources.clear();
        sources.addAll(ApiConfig.get().getSwitchSourceBeanList());
        rules.clear();
        rules.addAll(SourceVisibility.store().rules());
        Collections.sort(rules, (a, b) -> Boolean.compare(b.manual, a.manual));
        if (management) {
            int manual = 0, automatic = 0, corrected = 0;
            for (SourceVisibilityStore.Rule rule : rules) {
                if (rule.manual) manual++;
                if (!rule.reason.isEmpty()) automatic++;
                if (rule.allowed) corrected++;
            }
            ((TextView) findViewById(R.id.sourceDialogTitle)).setText(
                    "18+管理 · 手动 " + manual + " / 自动 " + automatic + " / 纠正 " + corrected);
        }
        currentIds.clear();
        for (SourceBean source : ApiConfig.get().getSourceBeanList()) currentIds.add(SourceIdentity.of(source));
        boolean empty = management ? rules.isEmpty() : sources.isEmpty();
        TextView emptyView = findViewById(R.id.sourceDialogEmpty);
        emptyView.setVisibility(empty ? View.VISIBLE : View.GONE);
        emptyView.setText(management ? "暂无手动隐藏或自动识别记录" : "所有站点均已隐藏或尚未配置，请打开18+管理。");
        findViewById(R.id.sourceDialogList).setVisibility(empty ? View.GONE : View.VISIBLE);
        adapter.notifyDataSetChanged();
    }

    private void actions(SourceVisibilityStore.Rule rule) {
        List<String> choices = new ArrayList<>();
        if (rule.manual) choices.add("取消手动隐藏");
        if (!rule.reason.isEmpty() || rule.allowed) choices.add(rule.allowed ? "恢复自动识别" : "纠正误判，允许此站点");
        SelectDialog<String> dialog = new SelectDialog<>(getContext());
        dialog.setTip(rule.name);
        dialog.setAdapter(new SelectDialogAdapter.SelectDialogInterface<String>() {
            public String getDisplay(String value) { return value; }
            public void click(String value, int position) {
                dialog.dismiss();
                try {
                    if ("取消手动隐藏".equals(value)) SourceVisibility.store().setManual(rule.id, false);
                    else SourceVisibility.store().setAllowed(rule.id, !rule.allowed);
                    EventBus.getDefault().post(new RefreshEvent(RefreshEvent.TYPE_SOURCE_VISIBILITY_CHANGE));
                    refreshRows();
                } catch (IllegalStateException error) {
                    Toast.makeText(getContext(), error.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
        }, SelectDialogAdapter.stringDiff, choices, -1);
        dialog.show();
    }

    private final class Row extends RecyclerView.ViewHolder {
        final TextView name, action;
        Row(View view) {
            super(view);
            name = view.findViewById(R.id.sourceRowName);
            action = view.findViewById(R.id.sourceRowAction);
        }
    }

    private final class Rows extends RecyclerView.Adapter<Row> {
        public int getItemCount() { return management ? rules.size() : sources.size(); }
        @NonNull public Row onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new Row(LayoutInflater.from(parent.getContext()).inflate(R.layout.item_source_visibility, parent, false));
        }
        public void onBindViewHolder(@NonNull Row row, int position) {
            if (!management) {
                SourceBean source = sources.get(position);
                row.name.setText(source.getName() + (source == ApiConfig.get().getHomeSourceBean() ? "（当前）" : ""));
                row.action.setText("隐藏此站点");
                row.name.setOnClickListener(v -> { dismiss(); onSelect.select(source); });
                row.action.setOnClickListener(v -> confirmHide(getContext(), source, SourceVisibilityDialog.this::refreshRows));
            } else {
                SourceVisibilityStore.Rule rule = rules.get(position);
                String status = rule.manual ? "手动隐藏" : "";
                if (!rule.reason.isEmpty()) status += (status.isEmpty() ? "" : "；") + "自动识别：" + rule.reason;
                if (rule.allowed) status += "；已纠正误判（允许此站点）";
                if (!currentIds.contains(rule.id)) status += "；当前配置未包含";
                row.name.setText(rule.name + "\n" + status);
                row.action.setText("管理");
                row.name.setOnClickListener(v -> actions(rule));
                row.action.setOnClickListener(v -> actions(rule));
            }
        }
    }
}
