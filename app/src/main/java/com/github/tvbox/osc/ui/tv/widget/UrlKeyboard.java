package com.github.tvbox.osc.ui.tv.widget;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.chad.library.adapter.base.BaseQuickAdapter;
import com.chad.library.adapter.base.BaseViewHolder;
import com.github.tvbox.osc.R;

import java.util.Arrays;
import java.util.List;

/**
 * 电视遥控器专用的视频链接/平台快捷键盘（参考 {@link SearchKeyboard}）。
 *
 * <p>提供主流视频平台域名、URL 常用符号、数字与字母按键，方便无手机时纯遥控器快速拼出视频链接。
 */
public class UrlKeyboard extends FrameLayout {

    private static final List<String> KEYS = Arrays.asList(
            "扫码输入", "删除", "清空",
            "https://", "v.qq.com", "iqiyi.com",
            "youku.com", "bilibili.com", "mgtv.com",
            "tv.sohu.com", "/x/cover/", "/bangumi/play/",
            ".", "/", "?", "=", "&", "-", "_", ":",
            "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
            "q", "w", "e", "r", "t", "y", "u", "i", "o", "p",
            "a", "s", "d", "f", "g", "h", "j", "k", "l",
            "z", "x", "c", "v", "b", "n", "m"
    );

    private RecyclerView mRecyclerView;
    private OnUrlKeyListener mListener;

    private final OnFocusChangeListener mFocusChangeListener = new OnFocusChangeListener() {
        @Override
        public void onFocusChange(View itemView, boolean hasFocus) {
            if (itemView != null && itemView != mRecyclerView) {
                itemView.setSelected(hasFocus);
            }
        }
    };

    public UrlKeyboard(@NonNull Context context) {
        this(context, null);
    }

    public UrlKeyboard(@NonNull Context context, @Nullable AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public UrlKeyboard(@NonNull Context context, @Nullable AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        LayoutInflater.from(getContext()).inflate(R.layout.layout_keyborad, this);
        mRecyclerView = findViewById(R.id.mRecyclerView);
        mRecyclerView.setLayoutManager(new GridLayoutManager(getContext(), 6));
        mRecyclerView.addOnChildAttachStateChangeListener(new RecyclerView.OnChildAttachStateChangeListener() {
            @Override
            public void onChildViewAttachedToWindow(@NonNull View child) {
                if (child.isFocusable() && child.getOnFocusChangeListener() == null) {
                    child.setOnFocusChangeListener(mFocusChangeListener);
                }
            }

            @Override
            public void onChildViewDetachedFromWindow(@NonNull View view) {
            }
        });
        KeyAdapter adapter = new KeyAdapter(KEYS);
        mRecyclerView.setAdapter(adapter);
        adapter.setOnItemClickListener(new BaseQuickAdapter.OnItemClickListener() {
            @Override
            public void onItemClick(BaseQuickAdapter a, View view, int position) {
                if (mListener != null && position >= 0 && position < KEYS.size()) {
                    mListener.onKeyClick(position, KEYS.get(position));
                }
            }
        });
    }

    public void setOnUrlKeyListener(OnUrlKeyListener listener) {
        this.mListener = listener;
    }

    public interface OnUrlKeyListener {
        void onKeyClick(int position, String key);
    }

    private static final class KeyAdapter extends BaseQuickAdapter<String, BaseViewHolder> {

        KeyAdapter(List<String> data) {
            super(R.layout.item_keyboard, data);
        }

        @Override
        protected void convert(BaseViewHolder helper, String item) {
            helper.setText(R.id.keyName, item);
        }
    }
}
