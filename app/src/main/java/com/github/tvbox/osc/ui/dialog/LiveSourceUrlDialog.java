package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.text.TextUtils;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.github.tvbox.osc.R;

/** 直播源手动添加/编辑：接受 M3U、TXT 或含 lives 的配置地址。 */
public class LiveSourceUrlDialog extends BaseDialog {
    public interface OnSaveListener {
        void onSave(String url);
    }

    public LiveSourceUrlDialog(@NonNull Context context, String currentUrl,
                               final OnSaveListener listener) {
        super(context);
        setContentView(R.layout.dialog_live_source_url);
        setCanceledOnTouchOutside(false);
        final EditText input = findViewById(R.id.liveSourceUrlInput);
        if (!TextUtils.isEmpty(currentUrl)) {
            input.setText(currentUrl);
            input.setSelection(input.length());
        }
        findViewById(R.id.liveSourceUrlOk).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String url = input.getText() == null ? "" : input.getText().toString().trim();
                if (url.isEmpty() || !url.startsWith("http")) {
                    Toast.makeText(getContext(), "请输入 http(s):// 开头的直播源地址",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                dismiss();
                if (listener != null) listener.onSave(url);
            }
        });
        findViewById(R.id.liveSourceUrlCancel).setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismiss();
            }
        });
    }
}
