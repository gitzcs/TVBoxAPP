package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.view.View;
import android.widget.TextView;

import com.github.tvbox.osc.R;

/** 频道列表的收藏操作，遥控器与触屏共用。 */
public class LiveFavoriteDialog extends BaseDialog {
    private final View action;

    public LiveFavoriteDialog(Context context, String channel, boolean favorite, final Runnable toggle) {
        super(context);
        setContentView(R.layout.dialog_config_action);
        setCanceledOnTouchOutside(true);
        ((TextView) findViewById(R.id.tvActionTitle)).setText(channel);
        findViewById(R.id.btnActionSetHome).setVisibility(View.GONE);
        findViewById(R.id.btnActionToggleEnabled).setVisibility(View.GONE);
        findViewById(R.id.btnActionDelete).setVisibility(View.GONE);
        action = findViewById(R.id.btnActionEdit);
        ((TextView) action).setText(favorite ? "取消收藏" : "收藏频道");
        action.setOnClickListener(v -> {
            dismiss();
            toggle.run();
        });
        findViewById(R.id.btnActionCancel).setOnClickListener(v -> dismiss());
    }

    @Override
    protected void onStart() {
        super.onStart();
        action.requestFocus();
    }
}
