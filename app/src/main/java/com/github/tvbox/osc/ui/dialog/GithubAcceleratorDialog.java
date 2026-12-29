package com.github.tvbox.osc.ui.dialog;

import android.content.Context;
import android.view.View;
import android.widget.EditText;
import android.widget.Toast;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.finder.GithubAcceleratorStore;

import java.util.ArrayList;
import java.util.List;

/** 点播与直播共用的 GitHub 加速站编辑框：每行一个前缀，顺序即优先级。 */
public class GithubAcceleratorDialog extends BaseDialog {

    public interface OnSaveListener {
        void onSave();
    }

    public GithubAcceleratorDialog(Context context, final OnSaveListener listener) {
        super(context);
        setContentView(R.layout.dialog_github_accelerator);
        setCanceledOnTouchOutside(true);

        final EditText input = findViewById(R.id.inputGithubAccelerators);
        input.setText(join(GithubAcceleratorStore.load(context)));
        input.setHint("每行一个地址，例如 https://gh-proxy.org/");

        findViewById(R.id.btnGithubAcceleratorReset).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        input.setText(join(GithubAcceleratorStore.DEFAULTS));
                    }
                });
        findViewById(R.id.btnGithubAcceleratorCancel).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dismiss();
                    }
                });
        findViewById(R.id.btnGithubAcceleratorSave).setOnClickListener(
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        List<String> raw = new ArrayList<>();
                        for (String line : input.getText().toString().split("\\r?\\n")) {
                            raw.add(line);
                        }
                        List<String> normalized = GithubAcceleratorStore.normalize(raw);
                        for (String line : raw) {
                            if (line != null && !line.trim().isEmpty()
                                    && GithubAcceleratorStore.normalizeOne(line) == null) {
                                Toast.makeText(getContext(),
                                        "加速站必须是 https 地址，例如 https://gh-proxy.org/",
                                        Toast.LENGTH_SHORT).show();
                                return;
                            }
                        }
                        GithubAcceleratorStore.save(getContext(), normalized);
                        if (listener != null) listener.onSave();
                        dismiss();
                    }
                });
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (String item : items) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(item);
        }
        return sb.toString();
    }
}
