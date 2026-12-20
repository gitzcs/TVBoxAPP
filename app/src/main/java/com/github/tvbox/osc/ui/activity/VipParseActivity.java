package com.github.tvbox.osc.ui.activity;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.tv.QRCodeGen;
import com.github.tvbox.osc.ui.tv.widget.UrlKeyboard;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.PlayerHelper;
import com.github.tvbox.osc.vip.VipParseClient;
import com.github.tvbox.osc.vip.VipPlatform;
import com.github.tvbox.osc.vip.VipUrlParser;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import me.jessyan.autosize.utils.AutoSizeUtils;
import xyz.doikki.videoplayer.player.VideoView;

/**
 * 打开视频链接 · VIP 视频解析播放页（移植自 {@code docs/油猴插件.md}，纯 Java 零 WebView）。
 *
 * <p>支持 4 种链接输入方式：
 * <ol>
 *     <li>手机扫码打开 {@code http://<局域网IP>:9978/vip.html} 推送链接或分享文案</li>
 *     <li>电视端输入框 + 软键盘/外接键盘直接输入</li>
 *     <li>剪贴板一键粘贴与 TV 专用 URL/平台快捷键盘</li>
 *     <li>解析历史一键重播</li>
 * </ol>
 * 解析成功后在同页原生全屏 {@link VideoView}（IJK / EXO）中直接播放。
 */
public class VipParseActivity extends BaseActivity {

    private static final int MAX_HISTORY = 20;
    private static final long HUD_AUTO_HIDE_MS = 5000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService parseExecutor = Executors.newSingleThreadExecutor();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA);

    private LinearLayout llInputPanel;
    private EditText etUrl;
    private TextView tvPaste;
    private TextView tvClear;
    private TextView tvPlay;
    private TextView tvLineBtn;
    private TextView tvStatus;
    private TextView tvHistoryClear;
    private TvRecyclerView mHistoryList;
    private UrlKeyboard urlKeyboard;
    private ImageView ivQRCode;
    private TextView tvQrAddress;

    private FrameLayout flPlayerContainer;
    private VideoView mVideoView;
    private LinearLayout llPlayerHud;
    private TextView tvPlayerTitle;
    private TextView tvPlayerState;
    private SeekBar sbProgress;
    private TextView tvCurrentTime;
    private TextView tvDuration;
    private TextView tvBtnPlayPause;
    private TextView tvBtnSwitchLine;
    private TextView tvBtnBackInput;

    private VipParseClient parseClient;
    private HistoryAdapter historyAdapter;
    private final List<HistoryItem> historyItems = new ArrayList<>();

    private String currentSelectedLineKey;
    private String currentRawUrl = "";
    private VipParseClient.ParseResult lastResult;
    private int parseSeq = 0;
    private boolean parsing = false;
    private boolean userSeeking = false;

    private final Runnable hudHideRunnable = new Runnable() {
        @Override
        public void run() {
            if (flPlayerContainer.getVisibility() == View.VISIBLE) {
                llPlayerHud.setVisibility(View.GONE);
            }
        }
    };

    private final Runnable progressRunnable = new Runnable() {
        @Override
        public void run() {
            if (mVideoView == null || flPlayerContainer.getVisibility() != View.VISIBLE) {
                return;
            }
            long duration = mVideoView.getDuration();
            long pos = mVideoView.getCurrentPosition();
            if (duration > 0) {
                if (!userSeeking) {
                    int progress = (int) (pos * 1000L / duration);
                    sbProgress.setProgress(Math.max(0, Math.min(1000, progress)));
                }
                tvCurrentTime.setText(formatTime(pos));
                tvDuration.setText(formatTime(duration));
            } else {
                tvCurrentTime.setText(formatTime(pos));
                tvDuration.setText("00:00");
            }
            mainHandler.postDelayed(this, 500L);
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_vip_parse;
    }

    @Override
    protected void init() {
        parseClient = new VipParseClient();
        currentSelectedLineKey = Hawk.get(HawkConfig.VIP_PARSE_LINE, VipParseClient.LINE_AIBOX);
        if (TextUtils.isEmpty(currentSelectedLineKey)) {
            currentSelectedLineKey = VipParseClient.LINE_AIBOX;
        }

        bindViews();
        initPlayer();
        initHistoryList();
        refreshQRCode();
        refreshLineButtonText();
        loadHistory();

        Intent intent = getIntent();
        if (intent != null) {
            String pushed = intent.getStringExtra("url");
            if (!TextUtils.isEmpty(pushed)) {
                etUrl.setText(pushed.trim());
                etUrl.setSelection(etUrl.length());
                startParse(pushed.trim());
            } else {
                tvPlay.requestFocus();
            }
        } else {
            tvPlay.requestFocus();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null) {
            String pushed = intent.getStringExtra("url");
            if (!TextUtils.isEmpty(pushed)) {
                String trimmed = pushed.trim();
                etUrl.setText(trimmed);
                etUrl.setSelection(etUrl.length());
                startParse(trimmed);
            }
        }
    }

    private void bindViews() {
        llInputPanel = findViewById(R.id.llInputPanel);
        etUrl = findViewById(R.id.etUrl);
        tvPaste = findViewById(R.id.tvPaste);
        tvClear = findViewById(R.id.tvClear);
        tvPlay = findViewById(R.id.tvPlay);
        tvLineBtn = findViewById(R.id.tvLineBtn);
        tvStatus = findViewById(R.id.tvStatus);
        tvHistoryClear = findViewById(R.id.tvHistoryClear);
        mHistoryList = findViewById(R.id.mHistoryList);
        urlKeyboard = findViewById(R.id.urlKeyboard);
        ivQRCode = findViewById(R.id.ivQRCode);
        tvQrAddress = findViewById(R.id.tvQrAddress);

        flPlayerContainer = findViewById(R.id.flPlayerContainer);
        mVideoView = findViewById(R.id.mVideoView);
        llPlayerHud = findViewById(R.id.llPlayerHud);
        tvPlayerTitle = findViewById(R.id.tvPlayerTitle);
        tvPlayerState = findViewById(R.id.tvPlayerState);
        sbProgress = findViewById(R.id.sbProgress);
        tvCurrentTime = findViewById(R.id.tvCurrentTime);
        tvDuration = findViewById(R.id.tvDuration);
        tvBtnPlayPause = findViewById(R.id.tvBtnPlayPause);
        tvBtnSwitchLine = findViewById(R.id.tvBtnSwitchLine);
        tvBtnBackInput = findViewById(R.id.tvBtnBackInput);

        tvPaste.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                pasteFromClipboard();
            }
        });
        tvClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                etUrl.setText("");
                tvStatus.setText("已清空输入");
            }
        });
        tvPlay.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                hideImm();
                startParse(etUrl.getText().toString().trim());
            }
        });
        tvLineBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                showLineSelector(false);
            }
        });
        tvHistoryClear.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                historyItems.clear();
                saveHistory();
                historyAdapter.setNewData(new ArrayList<>(historyItems));
                Toast.makeText(mContext, "已清空解析历史", Toast.LENGTH_SHORT).show();
            }
        });

        etUrl.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            @Override
            public boolean onEditorAction(TextView v, int actionId, KeyEvent event) {
                if (actionId == EditorInfo.IME_ACTION_GO
                        || actionId == EditorInfo.IME_ACTION_DONE
                        || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                    hideImm();
                    startParse(etUrl.getText().toString().trim());
                    return true;
                }
                return false;
            }
        });

        urlKeyboard.setOnUrlKeyListener(new UrlKeyboard.OnUrlKeyListener() {
            @Override
            public void onKeyClick(int position, String key) {
                if (position == 0) {
                    refreshQRCode();
                    Toast.makeText(mContext, "请使用手机扫描右侧二维码输入链接", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (position == 1) {
                    String cur = etUrl.getText().toString();
                    if (!cur.isEmpty()) {
                        String next = cur.substring(0, cur.length() - 1);
                        etUrl.setText(next);
                        etUrl.setSelection(next.length());
                    }
                    return;
                }
                if (position == 2) {
                    etUrl.setText("");
                    return;
                }
                String cur = etUrl.getText().toString();
                String next = cur + key;
                etUrl.setText(next);
                etUrl.setSelection(next.length());
                updateDetectedHint(next);
            }
        });

        tvBtnPlayPause.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayPause();
                scheduleHudAutoHide();
            }
        });
        tvBtnSwitchLine.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLineSelector(true);
            }
        });
        tvBtnBackInput.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exitFullscreenPlayer();
            }
        });

        sbProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (fromUser && mVideoView != null) {
                    long dur = mVideoView.getDuration();
                    if (dur > 0) {
                        tvCurrentTime.setText(formatTime(dur * progress / 1000L));
                    }
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
                userSeeking = true;
                mainHandler.removeCallbacks(hudHideRunnable);
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                userSeeking = false;
                if (mVideoView != null) {
                    long dur = mVideoView.getDuration();
                    if (dur > 0) {
                        mVideoView.seekTo(dur * seekBar.getProgress() / 1000L);
                    }
                }
                scheduleHudAutoHide();
            }
        });
    }

    private void initPlayer() {
        PlayerHelper.updateCfg(mVideoView);
        mVideoView.setOnStateChangeListener(new VideoView.SimpleOnStateChangeListener() {
            @Override
            public void onPlayStateChanged(int playState) {
                if (isActivityFinishingSafe()) return;
                if (playState == VideoView.STATE_BUFFERING || playState == VideoView.STATE_PREPARED) {
                    tvPlayerState.setText(playState == VideoView.STATE_PREPARED ? "准备就绪" : "正在缓冲…");
                } else if (playState == VideoView.STATE_PLAYING) {
                    tvPlayerState.setText("播放中");
                    tvBtnPlayPause.setText("暂停");
                    startProgressLoop();
                    scheduleHudAutoHide();
                } else if (playState == VideoView.STATE_PAUSED) {
                    tvPlayerState.setText("已暂停");
                    tvBtnPlayPause.setText("播放");
                    showHudTemporarily();
                } else if (playState == VideoView.STATE_PLAYBACK_COMPLETED) {
                    tvPlayerState.setText("播放完成");
                    showHudTemporarily();
                } else if (playState == VideoView.STATE_ERROR) {
                    tvPlayerState.setText("播放失败，可点击「切换线路」重试");
                    tvBtnPlayPause.setText("重播");
                    Toast.makeText(mContext, "播放出错，请尝试切换解析线路", Toast.LENGTH_SHORT).show();
                    showHudTemporarily();
                }
            }
        });
    }

    private void initHistoryList() {
        mHistoryList.setLayoutManager(new V7LinearLayoutManager(mContext, V7LinearLayoutManager.VERTICAL, false));
        historyAdapter = new HistoryAdapter();
        mHistoryList.setAdapter(historyAdapter);
        historyAdapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter adapter, View view, int position) {
                HistoryItem item = historyAdapter.getItem(position);
                if (item == null || TextUtils.isEmpty(item.url)) return;
                etUrl.setText(item.url);
                etUrl.setSelection(item.url.length());
                startParse(item.url);
            }
        });
    }

    private void refreshQRCode() {
        String address = ControlManager.get().getAddress(false);
        if (TextUtils.isEmpty(address)) {
            tvQrAddress.setText("局域网服务未就绪，请检查网络连接");
            return;
        }
        String vipUrl = address + "vip.html";
        tvQrAddress.setText(vipUrl);
        int size = AutoSizeUtils.mm2px(this, 220);
        ivQRCode.setImageBitmap(QRCodeGen.generateBitmap(vipUrl, size, size, 2));
    }

    private void pasteFromClipboard() {
        try {
            ClipboardManager manager = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (manager != null && manager.hasPrimaryClip() && manager.getPrimaryClip() != null
                    && manager.getPrimaryClip().getItemCount() > 0) {
                CharSequence text = manager.getPrimaryClip().getItemAt(0).coerceToText(this);
                if (text != null) {
                    String extracted = VipUrlParser.extractUrl(text.toString());
                    if (!extracted.isEmpty()) {
                        etUrl.setText(extracted);
                        etUrl.setSelection(extracted.length());
                        updateDetectedHint(extracted);
                        Toast.makeText(mContext, "已提取剪贴板链接", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String raw = text.toString().trim();
                    if (!raw.isEmpty()) {
                        etUrl.setText(raw);
                        etUrl.setSelection(raw.length());
                        Toast.makeText(mContext, "已粘贴剪贴板内容", Toast.LENGTH_SHORT).show();
                        return;
                    }
                }
            }
            Toast.makeText(mContext, "剪贴板为空", Toast.LENGTH_SHORT).show();
        } catch (Throwable th) {
            Toast.makeText(mContext, "读取剪贴板失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void updateDetectedHint(String rawInput) {
        String url = VipUrlParser.extractUrl(rawInput);
        if (url.isEmpty()) {
            tvStatus.setText("未检测到 http/https 链接，支持粘贴分享文案或直链");
            return;
        }
        if (VipUrlParser.isDirectStreamUrl(url)) {
            tvStatus.setText("已识别：直链视频（将直接原生播放）");
            return;
        }
        String platform = VipPlatform.matchPlatformName(url);
        if (!platform.isEmpty()) {
            tvStatus.setText("已识别平台：" + platform + "（点击「解析播放」开始纯 HTTP 解析）");
        } else {
            tvStatus.setText("已识别链接，点击「解析播放」尝试纯 HTTP 解析");
        }
    }

    private void startParse(String rawInput) {
        final String cleanUrl = VipUrlParser.extractUrl(rawInput);
        if (cleanUrl.isEmpty()) {
            tvStatus.setText("请先输入或粘贴有效的视频链接（http/https）");
            Toast.makeText(mContext, "未识别到有效链接", Toast.LENGTH_SHORT).show();
            return;
        }
        currentRawUrl = cleanUrl;
        etUrl.setText(cleanUrl);
        etUrl.setSelection(cleanUrl.length());
        saveHistoryItem(cleanUrl, VipPlatform.matchPlatformName(cleanUrl));

        parseClient.cancel();
        final int seq = ++parseSeq;
        parsing = true;
        String platform = VipPlatform.matchPlatformName(cleanUrl);
        if (VipUrlParser.isDirectStreamUrl(cleanUrl)) {
            tvStatus.setText("识别为直链，正在打开原生播放器…");
        } else {
            tvStatus.setText("正在通过纯 HTTP 解析" + (platform.isEmpty() ? "" : "【" + platform + "】") + "…");
        }

        final String lineKey = currentSelectedLineKey;
        final String customUrl = Hawk.get(HawkConfig.VIP_PARSE_CUSTOM_URL, "");
        parseExecutor.execute(new Runnable() {
            @Override
            public void run() {
                final VipParseClient.ParseResult result = parseClient.resolve(cleanUrl, lineKey, customUrl);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isActivityFinishingSafe() || seq != parseSeq) {
                            return;
                        }
                        parsing = false;
                        handleParseResult(cleanUrl, result);
                    }
                });
            }
        });
    }

    private void handleParseResult(String pageUrl, VipParseClient.ParseResult result) {
        if (result == null || !result.ok || TextUtils.isEmpty(result.url)) {
            String err = result == null || TextUtils.isEmpty(result.message) ? "解析失败" : result.message;
            tvStatus.setText("解析失败：" + err);
            Toast.makeText(mContext, err, Toast.LENGTH_LONG).show();
            return;
        }
        lastResult = result;
        String platformLabel = !result.platform.isEmpty()
                ? result.platform : VipPlatform.matchPlatformName(pageUrl);
        if (TextUtils.isEmpty(platformLabel)) {
            platformLabel = "视频播放";
        }
        saveHistoryItem(pageUrl, platformLabel);
        tvStatus.setText("解析成功（" + result.lineLabel + "），正在原生播放…");
        startNativePlay(result.url, result.headers, platformLabel + " · " + result.lineLabel);
    }

    private void startNativePlay(String url, HashMap<String, String> headers, String title) {
        hideImm();
        llInputPanel.setVisibility(View.GONE);
        flPlayerContainer.setVisibility(View.VISIBLE);
        tvPlayerTitle.setText(title);
        tvPlayerState.setText("正在加载…");
        sbProgress.setProgress(0);
        tvCurrentTime.setText("00:00");
        tvDuration.setText("00:00");

        HashMap<String, String> playHeaders = headers == null
                ? new HashMap<String, String>() : new HashMap<>(headers);
        PlayerHelper.updateCfg(mVideoView);
        mVideoView.setUrl(url, playHeaders);
        mVideoView.start();
        LOG.i("[VIP解析] 开始原生播放：" + title + " -> " + url);

        showHudTemporarily();
        tvBtnPlayPause.requestFocus();
    }

    private void exitFullscreenPlayer() {
        mainHandler.removeCallbacks(progressRunnable);
        mainHandler.removeCallbacks(hudHideRunnable);
        if (mVideoView != null) {
            mVideoView.release();
        }
        flPlayerContainer.setVisibility(View.GONE);
        llInputPanel.setVisibility(View.VISIBLE);
        tvPlay.requestFocus();
    }

    private void togglePlayPause() {
        if (mVideoView == null) return;
        int state = mVideoView.getCurrentPlayState();
        if (state == VideoView.STATE_PLAYING) {
            mVideoView.pause();
        } else if (state == VideoView.STATE_PAUSED) {
            mVideoView.resume();
        } else if (state == VideoView.STATE_ERROR || state == VideoView.STATE_PLAYBACK_COMPLETED) {
            mVideoView.replay(true);
        } else {
            mVideoView.start();
        }
    }

    private void showHudTemporarily() {
        llPlayerHud.setVisibility(View.VISIBLE);
        scheduleHudAutoHide();
    }

    private void scheduleHudAutoHide() {
        mainHandler.removeCallbacks(hudHideRunnable);
        if (mVideoView != null && mVideoView.isPlaying()) {
            mainHandler.postDelayed(hudHideRunnable, HUD_AUTO_HIDE_MS);
        }
    }

    private void startProgressLoop() {
        mainHandler.removeCallbacks(progressRunnable);
        mainHandler.post(progressRunnable);
    }

    // ---------------- 线路切换与自定义 JSON 解析地址 ----------------

    private void refreshLineButtonText() {
        String customUrl = Hawk.get(HawkConfig.VIP_PARSE_CUSTOM_URL, "");
        List<VipParseClient.ParseLineItem> lines = VipParseClient.listAvailableLines(customUrl);
        String label = "aibox";
        for (VipParseClient.ParseLineItem item : lines) {
            if (currentSelectedLineKey.equals(item.key)) {
                label = item.label;
                break;
            }
        }
        if (label.length() > 14) {
            label = label.substring(0, 14) + "…";
        }
        tvLineBtn.setText("线路：" + label);
    }

    private void showLineSelector(final boolean replayAfterSelect) {
        final String customUrl = Hawk.get(HawkConfig.VIP_PARSE_CUSTOM_URL, "");
        final List<VipParseClient.ParseLineItem> lines = VipParseClient.listAvailableLines(customUrl);
        final List<String> display = new ArrayList<>();
        int selectedIdx = 0;
        for (int i = 0; i < lines.size(); i++) {
            VipParseClient.ParseLineItem item = lines.get(i);
            display.add(item.label + (item.key.equals(currentSelectedLineKey) ? "  ✓" : ""));
            if (item.key.equals(currentSelectedLineKey)) {
                selectedIdx = i;
            }
        }
        display.add("＋ 设置自定义 JSON 解析地址");
        display.add("＋ 切换 aibox 多线路（官方A/B…）");

        SelectDialog<String> dialog = new SelectDialog<>(this);
        dialog.setTip("选择解析线路（纯 HTTP）");
        dialog.setAdapter(new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                if (pos < lines.size()) {
                    VipParseClient.ParseLineItem chosen = lines.get(pos);
                    currentSelectedLineKey = chosen.key;
                    Hawk.put(HawkConfig.VIP_PARSE_LINE, currentSelectedLineKey);
                    refreshLineButtonText();
                    if (replayAfterSelect && !TextUtils.isEmpty(currentRawUrl)) {
                        startParse(currentRawUrl);
                    }
                } else if (pos == lines.size()) {
                    showCustomLineDialog(replayAfterSelect);
                } else {
                    showAiboxSubLineSelector(replayAfterSelect);
                }
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, SelectDialogAdapter.stringDiff, display, selectedIdx);
        dialog.show();
    }

    private void showAiboxSubLineSelector(final boolean replayAfterSelect) {
        if (lastResult == null || lastResult.lineOptions == null || lastResult.lineOptions.size() <= 1) {
            Toast.makeText(mContext, "当前视频仅返回 1 条 aibox 线路，直接点解析即可", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        int sel = 0;
        for (int i = 0; i < lastResult.lineOptions.size(); i++) {
            VipParseClient.LineOption opt = lastResult.lineOptions.get(i);
            labels.add(opt.label + (opt.selected ? "  ✓" : ""));
            if (opt.selected) sel = i;
        }
        SelectDialog<String> dialog = new SelectDialog<>(this);
        dialog.setTip("切换 aibox 线路");
        dialog.setAdapter(new SelectDialogAdapter.SelectDialogInterface<String>() {
            @Override
            public void click(String value, int pos) {
                if (pos >= 0 && pos < lastResult.lineOptions.size()) {
                    VipParseClient.LineOption opt = lastResult.lineOptions.get(pos);
                    currentSelectedLineKey = VipParseClient.LINE_AIBOX;
                    refreshLineButtonText();
                    String title = (TextUtils.isEmpty(lastResult.platform) ? "视频播放" : lastResult.platform)
                            + " · aibox · " + opt.label;
                    if (flPlayerContainer.getVisibility() == View.VISIBLE) {
                        startNativePlay(opt.url, lastResult.headers, title);
                    } else if (replayAfterSelect) {
                        startNativePlay(opt.url, lastResult.headers, title);
                    }
                }
            }

            @Override
            public String getDisplay(String val) {
                return val;
            }
        }, SelectDialogAdapter.stringDiff, labels, sel);
        dialog.show();
    }

    private void showCustomLineDialog(final boolean replayAfterSelect) {
        android.app.AlertDialog.Builder builder = new android.app.AlertDialog.Builder(this);
        builder.setTitle("自定义 JSON 解析接口");
        final EditText input = new EditText(this);
        input.setHint("如 https://example.com/api/?url= 或含 {url}");
        input.setSingleLine(true);
        String existing = Hawk.get(HawkConfig.VIP_PARSE_CUSTOM_URL, "");
        input.setText(existing);
        int pad = AutoSizeUtils.dp2px(this, 16);
        input.setPadding(pad, pad, pad, pad);
        builder.setView(input);
        builder.setPositiveButton("保存并使用", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                String val = input.getText().toString().trim();
                Hawk.put(HawkConfig.VIP_PARSE_CUSTOM_URL, val);
                if (!val.isEmpty()) {
                    currentSelectedLineKey = VipParseClient.LINE_CUSTOM;
                    Hawk.put(HawkConfig.VIP_PARSE_LINE, currentSelectedLineKey);
                } else if (VipParseClient.LINE_CUSTOM.equals(currentSelectedLineKey)) {
                    currentSelectedLineKey = VipParseClient.LINE_AIBOX;
                    Hawk.put(HawkConfig.VIP_PARSE_LINE, currentSelectedLineKey);
                }
                refreshLineButtonText();
                if (replayAfterSelect && !TextUtils.isEmpty(currentRawUrl)) {
                    startParse(currentRawUrl);
                }
            }
        });
        builder.setNeutralButton("清空", new DialogInterface.OnClickListener() {
            @Override
            public void onClick(DialogInterface dialog, int which) {
                Hawk.put(HawkConfig.VIP_PARSE_CUSTOM_URL, "");
                if (VipParseClient.LINE_CUSTOM.equals(currentSelectedLineKey)) {
                    currentSelectedLineKey = VipParseClient.LINE_AIBOX;
                    Hawk.put(HawkConfig.VIP_PARSE_LINE, currentSelectedLineKey);
                }
                refreshLineButtonText();
            }
        });
        builder.setNegativeButton("取消", null);
        builder.show();
    }

    // ---------------- 历史记录持久化 ----------------

    private void loadHistory() {
        historyItems.clear();
        String raw = Hawk.get(HawkConfig.VIP_PARSE_HISTORY, "");
        if (!TextUtils.isEmpty(raw)) {
            try {
                JsonElement root = JsonParser.parseString(raw);
                if (root.isJsonArray()) {
                    for (JsonElement el : root.getAsJsonArray()) {
                        if (!el.isJsonObject()) continue;
                        JsonObject o = el.getAsJsonObject();
                        String u = o.has("url") && !o.get("url").isJsonNull()
                                ? o.get("url").getAsString().trim() : "";
                        if (u.isEmpty()) continue;
                        String p = o.has("platform") && !o.get("platform").isJsonNull()
                                ? o.get("platform").getAsString().trim() : "";
                        long t = o.has("time") && !o.get("time").isJsonNull()
                                ? o.get("time").getAsLong() : 0L;
                        historyItems.add(new HistoryItem(u, p, t));
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        historyAdapter.setNewData(new ArrayList<>(historyItems));
    }

    private void saveHistoryItem(String url, String platform) {
        if (TextUtils.isEmpty(url)) return;
        String label = TextUtils.isEmpty(platform)
                ? (VipUrlParser.isDirectStreamUrl(url) ? "直链" : "链接") : platform;
        for (int i = historyItems.size() - 1; i >= 0; i--) {
            if (url.equals(historyItems.get(i).url)) {
                historyItems.remove(i);
            }
        }
        historyItems.add(0, new HistoryItem(url, label, System.currentTimeMillis()));
        while (historyItems.size() > MAX_HISTORY) {
            historyItems.remove(historyItems.size() - 1);
        }
        saveHistory();
        historyAdapter.setNewData(new ArrayList<>(historyItems));
    }

    private void saveHistory() {
        JsonArray arr = new JsonArray();
        for (HistoryItem item : historyItems) {
            JsonObject o = new JsonObject();
            o.addProperty("url", item.url);
            o.addProperty("platform", item.platform);
            o.addProperty("time", item.time);
            arr.add(o);
        }
        Hawk.put(HawkConfig.VIP_PARSE_HISTORY, arr.toString());
    }

    // ---------------- 按键与生命周期 ----------------

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (flPlayerContainer.getVisibility() == View.VISIBLE) {
            if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                if (mVideoView != null && (llPlayerHud.getVisibility() != View.VISIBLE
                        || !sbProgress.isFocused())) {
                    long dur = mVideoView.getDuration();
                    if (dur > 0) {
                        long delta = keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ? 15000L : -15000L;
                        long target = Math.max(0L, Math.min(dur, mVideoView.getCurrentPosition() + delta));
                        mVideoView.seekTo(target);
                        showHudTemporarily();
                        return true;
                    }
                }
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                    || keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
                if (llPlayerHud.getVisibility() != View.VISIBLE) {
                    showHudTemporarily();
                    tvBtnPlayPause.requestFocus();
                    return true;
                }
            } else if (keyCode == KeyEvent.KEYCODE_MENU) {
                showLineSelector(true);
                return true;
            }
        }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    public void onBackPressed() {
        if (flPlayerContainer.getVisibility() == View.VISIBLE) {
            exitFullscreenPlayer();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (mVideoView != null && flPlayerContainer.getVisibility() == View.VISIBLE && mVideoView.isPlaying()) {
            mVideoView.pause();
        }
    }

    @Override
    protected void onDestroy() {
        parseSeq++;
        mainHandler.removeCallbacksAndMessages(null);
        if (parseClient != null) {
            parseClient.cancel();
        }
        parseExecutor.shutdownNow();
        if (mVideoView != null) {
            mVideoView.release();
            mVideoView = null;
        }
        super.onDestroy();
    }

    private void hideImm() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null && etUrl != null) {
                imm.hideSoftInputFromWindow(etUrl.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean isActivityFinishingSafe() {
        return isFinishing() || isDestroyed();
    }

    private static String formatTime(long ms) {
        if (ms <= 0L) return "00:00";
        long totalSec = ms / 1000L;
        long hours = totalSec / 3600L;
        long mins = (totalSec % 3600L) / 60L;
        long secs = totalSec % 60L;
        if (hours > 0L) {
            return String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs);
        }
        return String.format(Locale.US, "%02d:%02d", mins, secs);
    }

    private static final class HistoryItem {
        final String url;
        final String platform;
        final long time;

        HistoryItem(String url, String platform, long time) {
            this.url = url;
            this.platform = platform;
            this.time = time;
        }
    }

    private final class HistoryAdapter extends BaseQuickAdapter<HistoryItem, BaseViewHolder> {

        HistoryAdapter() {
            super(R.layout.item_vip_history, new ArrayList<HistoryItem>());
        }

        @Override
        protected void convert(@NonNull BaseViewHolder helper, HistoryItem item) {
            String timeText = item.time > 0L ? timeFmt.format(new Date(item.time)) : "";
            String prefix = TextUtils.isEmpty(item.platform) ? "" : "[" + item.platform + "] ";
            String suffix = timeText.isEmpty() ? "" : "  " + timeText;
            helper.setText(R.id.tvVipHistory, prefix + item.url + suffix);
        }
    }
}
