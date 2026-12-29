package com.github.tvbox.osc.ui.activity;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorSet;
import android.animation.IntEvaluator;
import android.animation.ObjectAnimator;
import android.annotation.SuppressLint;
import android.content.DialogInterface;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.BounceInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager.widget.ViewPager;

import com.github.tvbox.osc.R;
import com.github.tvbox.osc.api.ApiConfig;
import com.github.tvbox.osc.base.BaseActivity;
import com.github.tvbox.osc.base.BaseLazyFragment;
import com.github.tvbox.osc.bean.AbsSortXml;
import com.github.tvbox.osc.bean.ConfigBean;
import com.github.tvbox.osc.bean.Movie;
import com.github.tvbox.osc.bean.MovieSort;
import com.github.tvbox.osc.bean.SourceBean;
import com.github.tvbox.osc.event.RefreshEvent;
import com.github.tvbox.osc.server.ControlManager;
import com.github.tvbox.osc.ui.adapter.HomePageAdapter;
import com.github.tvbox.osc.ui.adapter.SelectDialogAdapter;
import com.github.tvbox.osc.ui.adapter.SortAdapter;
import com.github.tvbox.osc.ui.dialog.SelectDialog;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.ui.fragment.GridFragment;
import com.github.tvbox.osc.ui.fragment.UserFragment;
import com.github.tvbox.osc.ui.tv.widget.DefaultTransformer;
import com.github.tvbox.osc.ui.tv.widget.FixedSpeedScroller;
import com.github.tvbox.osc.ui.tv.widget.NoScrollViewPager;
import com.github.tvbox.osc.ui.tv.widget.ViewObj;
import com.github.tvbox.osc.util.AdultFilter;
import com.github.tvbox.osc.util.SourceVisibility;
import com.github.tvbox.osc.ui.dialog.SourceVisibilityDialog;
import com.github.tvbox.osc.util.AppManager;
import com.github.tvbox.osc.util.ConfigManager;
import com.github.tvbox.osc.util.DefaultConfig;
import com.github.tvbox.osc.util.DevicePerf;
import com.github.tvbox.osc.util.FastClickCheckUtil;
import com.github.tvbox.osc.util.FileUtils;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.github.tvbox.osc.util.MD5;
import com.github.tvbox.osc.viewmodel.SourceViewModel;
import com.orhanobut.hawk.Hawk;
import com.owen.tvrecyclerview.widget.TvRecyclerView;
import com.owen.tvrecyclerview.widget.V7GridLayoutManager;
import com.owen.tvrecyclerview.widget.V7LinearLayoutManager;

import org.greenrobot.eventbus.EventBus;
import org.greenrobot.eventbus.Subscribe;
import org.greenrobot.eventbus.ThreadMode;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.lang.reflect.Field;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

import me.jessyan.autosize.utils.AutoSizeUtils;

public class HomeActivity extends BaseActivity {
    private LinearLayout topLayout;
    private LinearLayout contentLayout;
    private TextView tvDate;
    private TextView tvName;
    private View tvVipParse;
    private View tvHideSource;
    private TvRecyclerView mGridView;
    private NoScrollViewPager mViewPager;
    private SourceViewModel sourceViewModel;
    private SortAdapter sortAdapter;
    private HomePageAdapter pageAdapter;
    private View currentView;
    private final List<BaseLazyFragment> fragments = new ArrayList<>();
    private boolean isDownOrUp = false;
    private boolean sortChange = false;
    private int currentSelected = 0;
    private int sortFocused = 0;
    public View sortFocusView = null;
    private String loadingSourceKey;
    private String previousHomeName;
    private SourceBean previousHomeSource;
    private boolean homeSortLoading = false;
    private boolean refreshHomeRec = false;
    private final Set<String> attemptedConfigIds = new LinkedHashSet<>();
    private boolean hiddenConfigFallback = false;
    private final Handler mHandler = new Handler();
    private long mExitTime = 0;
    private boolean eventBusRegistered = false;
    private final Runnable mRunnable = new Runnable() {
        @SuppressLint("SetTextI18n")
        @Override
        public void run() {
            Date date = new Date();
            SimpleDateFormat timeFormat = new SimpleDateFormat("yyyy/MM/dd  E  HH:mm", Locale.CHINA);
            tvDate.setText(timeFormat.format(date));
            mHandler.postDelayed(this, 1000);
        }
    };
    private final Runnable refreshTopInfoTextSizeRunnable = new Runnable() {
        @Override
        public void run() {
            refreshTopInfoTextSize();
        }
    };
    private final Runnable refreshTopLayoutRunnable = new Runnable() {
        @Override
        public void run() {
            if (topLayout == null || isActivityUnavailable() || currentSelected != 0 || topHide != 0) {
                return;
            }
            // OnePlus devices may finish applying immersive mode after the first measure.
            // Re-apply the visible top state once the final display metrics are available.
            hideSysBar();
            ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) topLayout.getLayoutParams();
            params.topMargin = AutoSizeUtils.mm2px(HomeActivity.this, 10.0f);
            params.height = AutoSizeUtils.mm2px(HomeActivity.this, 50.0f);
            topLayout.setLayoutParams(params);
            topLayout.setAlpha(1.0f);
            refreshTopInfoTextSize();
            setVipParseFocusEnabled(topHide == 0 && currentSelected == 0);
            topLayout.requestLayout();
        }
    };

    @Override
    protected int getLayoutResID() {
        return R.layout.activity_home;
    }

    @Override
    protected boolean shouldRefreshAutoSize() {
        return true;
    }

    boolean useCacheConfig = false;

    @Override
    protected void init() {
        EventBus.getDefault().register(this);
        eventBusRegistered = true;
        ControlManager.get().startServer();
        initView();
        initViewModel();
        useCacheConfig = false;
        Intent intent = getIntent();
        if (intent != null && intent.getExtras() != null) {
            Bundle bundle = intent.getExtras();
            useCacheConfig = bundle.getBoolean("useCache", false);
        }
        initData();
    }

    private void initView() {
        this.topLayout = findViewById(R.id.topLayout);
        this.tvDate = findViewById(R.id.tvDate);
        this.tvName = findViewById(R.id.tvName);
        this.tvHideSource = findViewById(R.id.tvHideSource);
        this.tvHideSource.setOnClickListener(v -> SourceVisibilityDialog.confirmHide(
                this, ApiConfig.get().getHomeSourceBean(), null));
        this.tvHideSource.setOnKeyListener((v, code, event) -> event.getAction() == KeyEvent.ACTION_DOWN
                && code == KeyEvent.KEYCODE_DPAD_DOWN && focusCurrentSortTab());
        findViewById(R.id.hiddenSourcesEmpty).setOnClickListener(v -> jumpActivity(SettingActivity.class));
        this.tvVipParse = findViewById(R.id.tvVipParse);
        if (this.tvVipParse != null) {
            this.tvVipParse.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    FastClickCheckUtil.check(v);
                    jumpActivity(VipParseActivity.class);
                }
            });
            this.tvVipParse.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    if (hasFocus) {
                        v.animate().scaleX(1.05f).scaleY(1.05f).setDuration(200).setInterpolator(new BounceInterpolator()).start();
                    } else {
                        v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(200).setInterpolator(new BounceInterpolator()).start();
                    }
                }
            });
            this.tvVipParse.setOnKeyListener(new View.OnKeyListener() {
                @Override
                public boolean onKey(View v, int keyCode, KeyEvent event) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_DPAD_DOWN) {
                        return focusCurrentSortTab();
                    }
                    return false;
                }
            });
        }
        this.contentLayout = findViewById(R.id.contentLayout);
        this.mGridView = findViewById(R.id.mGridView);
        this.mViewPager = findViewById(R.id.mViewPager);
        this.sortAdapter = new SortAdapter();
        this.mGridView.setLayoutManager(new V7LinearLayoutManager(this.mContext, 0, false));
        this.mGridView.setSpacingWithMargins(0, AutoSizeUtils.dp2px(this.mContext, 10.0f));
        this.mGridView.setAdapter(this.sortAdapter);
        sortAdapter.registerAdapterDataObserver(new RecyclerView.AdapterDataObserver() {
            @Override
            public void onChanged() {
                mGridView.post(() -> {
                    View firstChild = Objects.requireNonNull(mGridView.getLayoutManager()).findViewByPosition(0);
                    if (firstChild != null) {
                        mGridView.setSelectedPosition(0);
                        firstChild.requestFocus();
                    }
                });
            }
        });
        this.mGridView.setOnItemListener(new TvRecyclerView.OnItemListener() {
            public void onItemPreSelected(TvRecyclerView tvRecyclerView, View view, int position) {
                if (view != null && !HomeActivity.this.isDownOrUp) {
                    mHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            TextView textView = view.findViewById(R.id.tvTitle);
                            textView.getPaint().setFakeBoldText(false);
                            if (sortFocused == p) {
                                view.animate().scaleX(1.1f).scaleY(1.1f).setInterpolator(new BounceInterpolator()).setDuration(300).start();
                                textView.setTextColor(HomeActivity.this.getResources().getColor(R.color.dialog_text_primary));
                            } else {
                                view.animate().scaleX(1.0f).scaleY(1.0f).setDuration(300).start();
                                textView.setTextColor(HomeActivity.this.getResources().getColor(R.color.dialog_text_secondary));
                                view.findViewById(R.id.tvFilter).setVisibility(View.GONE);
                                view.findViewById(R.id.tvFilterColor).setVisibility(View.GONE);
                            }
                            textView.invalidate();
                        }

                        public final int p = position;
                    }, 10);
                }
            }

            public void onItemSelected(TvRecyclerView tvRecyclerView, View view, int position) {
                // 页签列表刚被重建、还没重新排版时，焦点可能停在已经不存在的位置上，忽略这次回调
                if (view == null || sortAdapter.getItem(position) == null) {
                    return;
                }
                HomeActivity.this.currentView = view;
                HomeActivity.this.isDownOrUp = false;
                HomeActivity.this.sortChange = true;
                view.animate().scaleX(1.1f).scaleY(1.1f).setInterpolator(new BounceInterpolator()).setDuration(300).start();
                TextView textView = view.findViewById(R.id.tvTitle);
                textView.getPaint().setFakeBoldText(true);
                textView.setTextColor(HomeActivity.this.getResources().getColor(R.color.dialog_text_primary));
                textView.invalidate();
                MovieSort.SortData sortData = sortAdapter.getItem(position);
                if (!sortData.filters.isEmpty()) {
                    showFilterIcon(sortData.filterSelectCount());
                }
                HomeActivity.this.sortFocusView = view;
                HomeActivity.this.sortFocused = position;
                mHandler.removeCallbacks(mDataRunnable);
                mHandler.postDelayed(mDataRunnable, 200);
            }

            @Override
            public void onItemClick(TvRecyclerView parent, View itemView, int position) {
                if (itemView != null && currentSelected == position) {
                    BaseLazyFragment baseLazyFragment = fragments.get(currentSelected);
                    MovieSort.SortData sortData = sortAdapter.getItem(position);
                    if ((baseLazyFragment instanceof GridFragment) && sortData != null && !sortData.filters.isEmpty()) {// 弹出筛选
                        ((GridFragment) baseLazyFragment).showFilter();
                    } else if (baseLazyFragment instanceof UserFragment) {
                        showSiteSwitch();
                    }
                }
            }
        });

        this.mGridView.setOnInBorderKeyEventListener(new TvRecyclerView.OnInBorderKeyEventListener() {
            public boolean onInBorderKeyEvent(int direction, View view) {
                if (direction == View.FOCUS_UP) {
                    if (topHide == 0 && currentSelected == 0 && sortFocused == 0
                            && tvVipParse != null && tvVipParse.getVisibility() == View.VISIBLE) {
                        tvVipParse.requestFocus();
                        return true;
                    }
                    BaseLazyFragment baseLazyFragment = fragments.get(sortFocused);
                    if (baseLazyFragment instanceof UserFragment) {
                        refreshHomeSort();
                        return true;
                    }
                    if (baseLazyFragment instanceof GridFragment) {
                        ((GridFragment) baseLazyFragment).forceRefresh();
                        return true;
                    }
                }
                if (direction != View.FOCUS_DOWN) {
                    return false;
                }
                BaseLazyFragment baseLazyFragment = fragments.get(sortFocused);
                if (!(baseLazyFragment instanceof GridFragment)) {
                    return false;
                }
                return !((GridFragment) baseLazyFragment).isLoad();
            }
        });
        tvName.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                FastClickCheckUtil.check(v);
                if(dataInitOk && jarInitOk){
                    String jar=ApiConfig.get().getHomeSourceBean().getJar();
                    String jarUrl=!jar.isEmpty()?jar:ApiConfig.get().getSpider();
                    String jarSource = jarUrl.split(";md5;")[0];
                    File cspCacheDir = new File(FileUtils.getFilePath() + "/csp/" + MD5.string2MD5(jarSource) + ".jar");
                    File jarCacheDir = new File(FileUtils.getCachePath() + "/jar/" + MD5.string2MD5(jarSource) + ".jar");
                    File jarFullCacheDir = new File(FileUtils.getCachePath() + "/jar/" + MD5.string2MD5(jarUrl) + ".jar");
                    Toast.makeText(mContext, "缓存已清除", Toast.LENGTH_LONG).show();
                    new Thread(() -> {
                        try {
                            FileUtils.deleteFile(cspCacheDir);
                            FileUtils.deleteFile(jarCacheDir);
                            FileUtils.deleteFile(jarFullCacheDir);
                            FileUtils.clearSpiderCacheFiles();
                            ApiConfig.get().clearSpiderCache();
                            refreshHome();
                        } catch (Exception e) {
                            e.printStackTrace();
                        }
                    }).start();

                }else {
                    jumpActivity(SettingActivity.class);
                }
            }
        });
        tvName.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                jumpActivity(SettingActivity.class);
                return true;
            }
        });
        setLoadSir(this.contentLayout);
        // 启动 10 秒后静默检查一次更新（24 小时节流；未配置更新源时是空操作）
        mHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!isActivityUnavailable()) {
                    com.github.tvbox.osc.update.UpdateManager.checkSilently(HomeActivity.this);
                }
            }
        }, 10_000);
        //mHandler.postDelayed(mFindFocus, 500);
    }


    private boolean skipNextUpdate = false;

    private void initViewModel() {
        sourceViewModel = new ViewModelProvider(this).get(SourceViewModel.class);
        sourceViewModel.sortResult.observe(this, new Observer<AbsSortXml>() {
            @Override
            public void onChanged(AbsSortXml absXml) {
                if (skipNextUpdate) {
                    skipNextUpdate = false;
                    return;
                }
                if (!homeSortLoading && loadingSourceKey == null) {
                    return;
                }
                if (absXml != null && absXml.sourceKey != null && loadingSourceKey != null && !loadingSourceKey.equals(absXml.sourceKey)) {
                    return;
                }
                if (absXml != null && !SourceVisibility.isVisible(ApiConfig.get().getSource(absXml.sourceKey))) {
                    reloadHomeForVisibility();
                    return;
                }
                // 正在显示的源重新加载却没拿到内容（刷新、开关变化触发的，一般是请求失败）：
                // 保留当前页面，留到下次刷新再生效。内容全是被 18+ 过滤掉的算正常结果，不在此列
                if (homeSortLoading && !hasHomeContent(absXml) && isDisplayedSource(absXml)
                        && (absXml == null || absXml.adultFiltered <= 0)) {
                    cancelHomeSortLoading();
                    return;
                }
                // 源本身有内容、只是全被 18+ 过滤掉了（整个源都是成人内容）：不算坏源，不能当成配置失效去切配置
                boolean adultFilteredOut = absXml != null && absXml.adultFiltered > 0 && !hasHomeContent(absXml);
                // 能换源就自动换掉，不停在一个空首页上；换不了才显示空页并提示
                if (adultFilteredOut && skipAdultFilteredHome()) return;
                if (!homeSortLoading && !hasHomeContent(absXml)) {
                    if (maybeRerollEmptyRandomHome()) return;
                    if (!adultFilteredOut && switchToNextConfigAfterFailure()) return;
                }
                if (homeSortLoading && !hasHomeContent(absXml) && maybeRerollEmptyRandomHome()) {
                    return;
                }
                SourceBean home = ApiConfig.get().getHomeSourceBean();
                showSuccess();
                clearHomePages();
                List<MovieSort.SortData> newSortData;
                if (absXml != null && absXml.classes != null && absXml.classes.sortList != null) {
                    newSortData = DefaultConfig.adjustSort(ApiConfig.get().getHomeSourceBean().getKey(), absXml.classes.sortList, true);
                } else {
                    newSortData = DefaultConfig.adjustSort(ApiConfig.get().getHomeSourceBean().getKey(), new ArrayList<>(), true);
                }
                updateSortData(newSortData);
                initViewPager(absXml);
                updateHomeRec(absXml);
                if (adultFilteredOut) {
                    Toast.makeText(mContext, "该视频站点的内容均为 18+，已按设置过滤", Toast.LENGTH_SHORT).show();
                }
                if (home != null && home.getName() != null && !home.getName().isEmpty()) tvName.setText(home.getName());
                tvName.clearAnimation();
                displayedSourceKey = absXml == null ? null : absXml.sourceKey;
                homeSortLoading = false;
                loadingSourceKey = null;
                previousHomeName = null;
                previousHomeSource = null;
                randomHomeActive = false;
                randomHomeRetryCount = 0;
                if (hasHomeContent(absXml)) {
                    attemptedConfigIds.clear();
                    hiddenConfigFallback = false;
                }
            }
        });
    }

    /** 当前页面显示的是哪个源的内容：与正在加载的源相同且加载失败时，保留页面不清空 */
    private String displayedSourceKey = null;

    private boolean isDisplayedSource(AbsSortXml absXml) {
        return displayedSourceKey != null && absXml != null && displayedSourceKey.equals(absXml.sourceKey);
    }

    private boolean dataInitOk = false;
    private boolean jarInitOk = false;
    private boolean emptyConfigHome = false;
    private boolean pendingRefreshOnResume = false;
    private boolean searchSpiderWarmStarted = false;
    private TipDialog mConfigErrorDialog;

    private void initData() {
        if (!ConfigManager.hasAvailableConfig()) {
            showNoConfigHome();
            return;
        }
        emptyConfigHome = false;
        if (dataInitOk && !ApiConfig.get().getSourceBeanList().isEmpty()
                && ApiConfig.get().getHomeSourceBean().getKey().isEmpty()) {
            jarInitOk = true;
            handleNoVisibleSites();
            return;
        }
        if (dataInitOk && jarInitOk) {
            loadHomeSort(false);
            if (hasPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE)) {
                LOG.e("有");
            } else {
                LOG.e("无");
            }
            if (!useCacheConfig && Hawk.get(HawkConfig.DEFAULT_LOAD_LIVE, false)) {
                jumpActivity(LivePlayActivity.class);
            }
            //爬虫预热 仅首次加载
            if(!useCacheConfig)warmSearchSpidersOnce();
            return;
        }
        tvNameAnimation();
        showLoading();
        if (dataInitOk && !jarInitOk) {
            if (!needsJarForHome()) {
                // 当前首页源是直连采集站（0/1/4）或 JS/Py 站点时，不阻塞等待几 MB 远程 JAR 下载，秒开首页
                jarInitOk = true;
                initData();
                return;
            }
            if (!ApiConfig.get().getSpider().isEmpty()) {
                ApiConfig.get().loadJar(useCacheConfig, ApiConfig.get().getSpider(), new ApiConfig.LoadConfigCallback() {
                    @Override
                    public void success() {
                        jarInitOk = true;
                        mHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
//                                if (!useCacheConfig) Toast.makeText(HomeActivity.this, "自定义jar加载成功", Toast.LENGTH_SHORT).show();
                                initData();
                            }
                        }, 50);
                    }

                    @Override
                    public void notice(String msg) {
                        mHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                Toast.makeText(HomeActivity.this, msg, Toast.LENGTH_SHORT).show();
                            }
                        });
                    }

                    @Override
                    public void error(String msg) {
                        jarInitOk = true;
                        dataInitOk = true;
                        mHandler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                Toast.makeText(HomeActivity.this, msg+" jar load err", Toast.LENGTH_SHORT).show();
                                initData();
                            }
                        },50);
                    }
                });
            }
            return;
        }
        recordCurrentConfigAttempt();
        ApiConfig.get().loadConfig(useCacheConfig, new ApiConfig.LoadConfigCallback() {
            @Override
            public void notice(String msg) {
                mHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        Toast.makeText(HomeActivity.this, msg, Toast.LENGTH_SHORT).show();
                    }
                });
            }

            @Override
            public void success() {
                dataInitOk = true;
                if (ApiConfig.get().getSpider().isEmpty()) {
                    jarInitOk = true;
                }
                mHandler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        initData();
                    }
                }, 50);
            }

            @Override
            public void error(String msg) {
                if (msg.equalsIgnoreCase("-1")) {
                    if (switchToNextConfigAfterFailure()) return;
                    showConfigError(msg);
                    return;
                }
                if (switchToNextConfigAfterFailure()) return;
                showConfigError(msg);
            }
        }, this);
    }

    private boolean hasHomeContent(AbsSortXml absXml) {
        if (absXml == null) return false;
        if (absXml.classes != null && absXml.classes.sortList != null
                && !absXml.classes.sortList.isEmpty()) {
            return true;
        }
        if (absXml.videoList != null && !absXml.videoList.isEmpty()) {
            return true;
        }
        return absXml.list != null && absXml.list.videoList != null
                && !absXml.list.videoList.isEmpty();
    }

    private void recordCurrentConfigAttempt() {
        ConfigBean current = ConfigManager.getHomeConfig();
        if (current == null) {
            current = ConfigManager.findConfigByUrl(Hawk.get(HawkConfig.API_URL, ""));
        }
        if (current != null && current.id != null && !current.id.isEmpty()) {
            attemptedConfigIds.add(current.id);
        }
    }

    private boolean switchToNextConfigAfterFailure() {
        return switchToAvailableConfig(false);
    }

    private void handleNoVisibleSites() {
        hiddenConfigFallback = true;
        if (!switchToAvailableConfig(true)) showHiddenSourcesHome();
    }

    private boolean switchToAvailableConfig(boolean allSitesHidden) {
        recordCurrentConfigAttempt();
        ConfigBean current = ConfigManager.findConfigByUrl(Hawk.get(HawkConfig.API_URL, ""));
        List<ConfigBean> candidates = hiddenConfigFallback
                ? ConfigManager.previousConfigCandidates(ConfigManager.getConfigs(),
                        current == null ? null : current.id, attemptedConfigIds)
                : ConfigManager.getEnabledConfigs();
        for (ConfigBean candidate : candidates) {
            if (candidate == null || candidate.id == null || candidate.id.isEmpty()
                    || attemptedConfigIds.contains(candidate.id)) {
                continue;
            }
            attemptedConfigIds.add(candidate.id);
            ConfigManager.setHomeConfigId(candidate.id);
            SourceViewModel.clearRuntimeCache();
            ApiConfig.get().clearLoader();
            dataInitOk = false;
            jarInitOk = false;
            homeSortLoading = false;
            loadingSourceKey = null;
            previousHomeName = null;
            previousHomeSource = null;
            displayedSourceKey = null;
            randomHomeActive = false;
            UserFragment.updateHomeRecommendations(new ArrayList<Movie.Video>());
            clearHomePages();
            dismissConfigErrorDialog();
            showLoading();
            String reason = allSitesHidden ? "当前配置的站点均已隐藏" : "当前视频源加载失败";
            LOG.i(reason + "，自动切换配置：" + candidate.displayName());
            Toast.makeText(this, reason + "，切换到：" + candidate.displayName(),
                    Toast.LENGTH_SHORT).show();
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    initData();
                }
            });
            return true;
        }
        return false;
    }

    private void showConfigError(final String message) {
        if (!ConfigManager.hasAvailableConfig()) {
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    if (isActivityUnavailable()) return;
                    showNoConfigHome();
                }
            });
            return;
        }
        final String dialogMessage = message == null || message.trim().isEmpty()
                || "-1".equals(message.trim())
                ? "所有配置均加载失败，请检查网络或配置地址" : message;
        mHandler.post(new Runnable() {
            @Override
            public void run() {
                if (isActivityUnavailable()) return;
                if (!ConfigManager.hasAvailableConfig()) {
                    showNoConfigHome();
                    return;
                }
                if (mConfigErrorDialog == null) {
                    mConfigErrorDialog = new TipDialog(HomeActivity.this, dialogMessage,
                            "重试", "取消", new TipDialog.OnListener() {
                        @Override
                        public void left() {
                            dismissConfigErrorDialog();
                            attemptedConfigIds.clear();
                            dataInitOk = false;
                            jarInitOk = false;
                            initData();
                        }

                        @Override
                        public void right() {
                            hideConfigLoading();
                        }

                        @Override
                        public void cancel() {
                            hideConfigLoading();
                        }
                    });
                }
                if (!mConfigErrorDialog.isShowing()) mConfigErrorDialog.show();
            }
        });
    }

    /** 首次安装或无任何可用源配置时，直接显示空主页，不弹出「所有配置均加载失败」提示。 */
    private void showNoConfigHome() {
        tvHideSource.setEnabled(false);
        emptyConfigHome = true;
        attemptedConfigIds.clear();
        dataInitOk = false;
        jarInitOk = false;
        homeSortLoading = false;
        loadingSourceKey = null;
        previousHomeName = null;
        previousHomeSource = null;
        randomHomeActive = false;
        randomHomeRetryCount = 0;
        dismissConfigErrorDialog();
        showSuccess();
        clearHomePages();
        sortAdapter.setNewData(DefaultConfig.adjustSort("", new ArrayList<>(), true));
        initViewPager(null);
        tvName.setText(R.string.app_name);
        tvName.clearAnimation();
    }

    private void hideConfigLoading() {
        dismissConfigErrorDialog();
        dataInitOk = false;
        jarInitOk = false;
        showSuccess();
    }

    /** 当前首页源是否需要先同步加载顶层 JAR；直连采集站与 JS/Py 站点可跳过阻塞，按需懒加载。 */
    static boolean needsJarForHome(String spider, SourceBean home) {
        if (spider == null || spider.trim().isEmpty()) {
            return false;
        }
        if (home == null || home.getKey() == null || home.getKey().isEmpty()) {
            return true;
        }
        int type = home.getType();
        if (type == 0 || type == 1 || type == 4) {
            return false;
        }
        String api = home.getApi();
        if (api != null && (api.endsWith(".js") || api.contains(".js?") || api.contains(".py"))) {
            return false;
        }
        return true;
    }

    private boolean needsJarForHome() {
        return needsJarForHome(ApiConfig.get().getSpider(), ApiConfig.get().getHomeSourceBean());
    }

    private void warmSearchSpidersOnce() {
        if (DevicePerf.recommendedWarmSpiderLimit() <= 0) return;
        if (searchSpiderWarmStarted) return;
        searchSpiderWarmStarted = true;
        ApiConfig.get().warmSearchSpiders();
    }

    private void loadHomeSort(boolean keepCurrentContent) {
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        if (home.getKey().isEmpty() && !ApiConfig.get().getSourceBeanList().isEmpty()) {
            handleNoVisibleSites();
            return;
        }
        findViewById(R.id.hiddenSourcesEmpty).setVisibility(View.GONE);
        tvHideSource.setEnabled(!home.getKey().isEmpty());
        homeSortLoading = keepCurrentContent;
        if (keepCurrentContent && home != null && home.getName() != null && !home.getName().isEmpty()) {
            previousHomeName = tvName.getText() == null ? null : tvName.getText().toString();
            tvName.setText(home.getName());
        }
        tvNameAnimation();
        if (home == null) {
            loadingSourceKey = null;
            if (!keepCurrentContent) showLoading();
            sourceViewModel.getSort(null);
            return;
        }
        loadingSourceKey = home.getKey();
        if (!keepCurrentContent) {
            showLoading();
        }
        sourceViewModel.getSort(loadingSourceKey);
    }

    private void initViewPager(AbsSortXml absXml) {
        if (sortAdapter.getData().size() > 0) {
            for (MovieSort.SortData data : sortAdapter.getData()) {
                if (data.id.equals("my0")) {
                    if (Hawk.get(HawkConfig.HOME_REC, HawkConfig.DEFAULT_HOME_REC) == 1 && absXml != null && absXml.videoList != null && absXml.videoList.size() > 0) {
                        fragments.add(UserFragment.newInstance(absXml.videoList));
                    } else {
                        fragments.add(UserFragment.newInstance(null));
                    }
                } else {
                    fragments.add(GridFragment.newInstance(data));
                }
            }
            pageAdapter = new HomePageAdapter(getSupportFragmentManager(), fragments);
            try {
                Field field = ViewPager.class.getDeclaredField("mScroller");
                field.setAccessible(true);
                FixedSpeedScroller scroller = new FixedSpeedScroller(mContext, new AccelerateInterpolator());
                field.set(mViewPager, scroller);
                scroller.setmDuration(300);
            } catch (Exception e) {
            }
            mViewPager.setPageTransformer(true, new DefaultTransformer());
            mViewPager.setAdapter(pageAdapter);
            mViewPager.setCurrentItem(currentSelected, false);
        }
    }

    private void clearHomePages() {
        mHandler.removeCallbacks(mDataRunnable);
        currentSelected = 0;
        sortFocused = 0;
        sortChange = false;
        sortFocusView = null;
        currentView = null;
        if (pageAdapter != null) {
            mViewPager.setAdapter(null);
            pageAdapter.removeAll();
            pageAdapter = null;
        } else if (!fragments.isEmpty()) {
            fragments.clear();
        }
    }

    private void updateSortData(List<MovieSort.SortData> newSortData) {
        if (newSortData == null) {
            newSortData = new ArrayList<>();
        }
        List<MovieSort.SortData> oldSortData = sortAdapter.getData();
        if (oldSortData.isEmpty()
                || newSortData.isEmpty()
                || oldSortData.get(0) == null
                || newSortData.get(0) == null
                || !"my0".equals(oldSortData.get(0).id)
                || !"my0".equals(newSortData.get(0).id)) {
            sortAdapter.setNewData(newSortData);
            return;
        }
        int oldTailCount = oldSortData.size() - 1;
        if (oldTailCount > 0) {
            oldSortData.subList(1, oldSortData.size()).clear();
            sortAdapter.notifyItemRangeRemoved(1, oldTailCount);
        }
        if (newSortData.size() > 1) {
            oldSortData.addAll(newSortData.subList(1, newSortData.size()));
            sortAdapter.notifyItemRangeInserted(1, newSortData.size() - 1);
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    @Override
    public void onBackPressed() {
        // 打断加载
        if (homeSortLoading) {
            cancelHomeSortLoading();
            return;
        }
        if (isLoading()) {
            refreshEmpty();
            return;
        }
        // 如果处于 VOD 删除模式，则退出该模式并刷新界面
        if (HawkConfig.hotVodDelete) {
            HawkConfig.hotVodDelete = false;
            UserFragment.homeHotVodAdapter.notifyDataSetChanged();
            return;
        }

        // 检查 fragments 状态
        if (this.fragments.size() <= 0 || this.sortFocused >= this.fragments.size() || this.sortFocused < 0) {
            doExit();
            return;
        }

        BaseLazyFragment baseLazyFragment = this.fragments.get(this.sortFocused);
        if (baseLazyFragment instanceof GridFragment) {
            GridFragment grid = (GridFragment) baseLazyFragment;
            // 如果当前 Fragment 能恢复之前保存的 UI 状态，则直接返回
            if (grid.restoreView()) {
                return;
            }
            // 如果 sortFocusView 存在且没有获取焦点，则请求焦点
            if (this.sortFocusView != null && !this.sortFocusView.isFocused()) {
                this.sortFocusView.requestFocus();
            }
            // 如果当前不是第一个界面，则将列表设置到第一项
            else if (this.sortFocused != 0) {
                this.mGridView.setSelection(0);
            } else {
                doExit();
            }
        } else if (baseLazyFragment instanceof UserFragment && UserFragment.tvHotList.canScrollVertically(-1)) {
            // 如果 UserFragment 列表可以向上滚动，则滚动到顶部
            UserFragment.tvHotList.scrollToPosition(0);
            this.mGridView.setSelection(0);
        } else {
            doExit();
        }
    }

    private void doExit() {
        // 如果两次返回间隔小于 2000 毫秒，则退出应用
        if (System.currentTimeMillis() - mExitTime < 2000) {
            AppManager.getInstance().finishAllActivity();
            unregisterEventBus();
            ControlManager.get().stopServer();
            finish();
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(0);
        } else {
            // 否则仅提示用户，再按一次退出应用
            mExitTime = System.currentTimeMillis();
            Toast.makeText(mContext, "再按一次返回键退出应用", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (pendingRefreshOnResume || (emptyConfigHome && ConfigManager.hasAvailableConfig())) {
            pendingRefreshOnResume = false;
            emptyConfigHome = false;
            refreshHome(true);
            return;
        }
        refreshTopInfoTextSize();
        mHandler.removeCallbacks(refreshTopInfoTextSizeRunnable);
        mHandler.postDelayed(refreshTopInfoTextSizeRunnable, 350);
        mHandler.removeCallbacks(refreshTopLayoutRunnable);
        mHandler.postDelayed(refreshTopLayoutRunnable, 450);
        mHandler.post(mRunnable);
    }


    @Override
    protected void onPause() {
        super.onPause();
        mHandler.removeCallbacks(refreshTopInfoTextSizeRunnable);
        mHandler.removeCallbacks(refreshTopLayoutRunnable);
        mHandler.removeCallbacks(mRunnable);
    }

    private void refreshTopInfoTextSize() {
        if (tvName == null || tvDate == null) {
            return;
        }
        tvName.setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(R.dimen.ts_30));
        tvDate.setTextSize(TypedValue.COMPLEX_UNIT_PX, getResources().getDimension(R.dimen.ts_26));
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    public void refresh(RefreshEvent event) {
        if (event.type == RefreshEvent.TYPE_PUSH_URL) {
            if (ApiConfig.get().getSource("push_agent") != null) {
                Intent newIntent = new Intent(mContext, DetailActivity.class);
                newIntent.putExtra("id", (String) event.obj);
                newIntent.putExtra("sourceKey", "push_agent");
                newIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                HomeActivity.this.startActivity(newIntent);
            }
        } else if (event.type == RefreshEvent.TYPE_FILTER_CHANGE) {
            if (currentView != null) {
                showFilterIcon((int) event.obj);
            }
        } else if (event.type == RefreshEvent.TYPE_SOURCE_VISIBILITY_CHANGE) {
            attemptedConfigIds.clear();
            hiddenConfigFallback = false;
            reloadHomeForVisibility();
        } else if (event.type == RefreshEvent.TYPE_ADULT_FILTER_CHANGE) {
            attemptedConfigIds.clear();
            hiddenConfigFallback = false;
            SourceBean displayed = ApiConfig.get().getSource(displayedSourceKey);
            if (!SourceVisibility.isVisible(displayed)) reloadHomeForVisibility();
            else reloadHomeForAdultFilter();
        } else if (event.type == RefreshEvent.TYPE_HOME_SOURCE_CHANGE) {
            SourceViewModel.clearRuntimeCache();
            refreshHome(true);
        }
    }

    private void showFilterIcon(int count) {
        boolean visible = count > 0;
        currentView.findViewById(R.id.tvFilterColor).setVisibility(visible ? View.VISIBLE : View.GONE);
        currentView.findViewById(R.id.tvFilter).setVisibility(visible ? View.GONE : View.VISIBLE);
    }

    private final Runnable mDataRunnable = new Runnable() {
        @Override
        public void run() {
            if (sortChange) {
                sortChange = false;
                BaseLazyFragment baseLazyFragment = fragments.get(sortFocused);
                if (sortFocused != currentSelected) {
                    currentSelected = sortFocused;
                    mViewPager.setCurrentItem(sortFocused, false);
                    changeTop(sortFocused != 0);
                    if (baseLazyFragment instanceof GridFragment && ((GridFragment) baseLazyFragment).shouldReloadOnSelect()) {
                        ((GridFragment) baseLazyFragment).forceRefresh();
                    }
                } else if (baseLazyFragment instanceof GridFragment && ((GridFragment) baseLazyFragment).shouldReloadOnSelect()) {
                    ((GridFragment) baseLazyFragment).forceRefresh();
                }
            }
        }
    };

    private long menuKeyDownTime = 0;
    private static final long LONG_PRESS_THRESHOLD = 2000; // 设置长按的阈值，单位是毫秒
    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (topHide < 0)
            return false;
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                menuKeyDownTime = System.currentTimeMillis();
            } else if (event.getAction() == KeyEvent.ACTION_UP) {
                long pressDuration = System.currentTimeMillis() - menuKeyDownTime;
                if (pressDuration >= LONG_PRESS_THRESHOLD) {
                    jumpActivity(SettingActivity.class);;
                }else {
                    showSiteSwitch();
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    byte topHide = 0;

    private void setVipParseFocusEnabled(boolean enabled) {
        if (tvVipParse == null) return;
        tvHideSource.setVisibility(enabled ? View.VISIBLE : View.INVISIBLE);
        tvHideSource.setFocusable(enabled);
        tvHideSource.setClickable(enabled);
        if (!enabled && tvHideSource.hasFocus() && sortFocusView != null) sortFocusView.requestFocus();
        tvVipParse.setVisibility(enabled ? View.VISIBLE : View.INVISIBLE);
        tvVipParse.setFocusable(enabled);
        tvVipParse.setClickable(enabled);
        if (!enabled && tvVipParse.hasFocus() && sortFocusView != null) {
            sortFocusView.requestFocus();
        }
    }

    private boolean focusCurrentSortTab() {
        if (mGridView == null) return false;
        if (sortFocusView != null && sortFocusView.isShown() && sortFocusView.requestFocus()) {
            return true;
        }
        RecyclerView.ViewHolder vh = mGridView.findViewHolderForAdapterPosition(sortFocused);
        if (vh != null && vh.itemView != null && vh.itemView.requestFocus()) {
            return true;
        }
        View focusedChild = mGridView.getFocusedChild();
        if (focusedChild != null && focusedChild.requestFocus()) {
            return true;
        }
        return mGridView.requestFocus();
    }

    private void changeTop(boolean hide) {
        ViewObj viewObj = new ViewObj(topLayout, (ViewGroup.MarginLayoutParams) topLayout.getLayoutParams());
        AnimatorSet animatorSet = new AnimatorSet();
        animatorSet.addListener(new Animator.AnimatorListener() {
            @Override
            public void onAnimationStart(Animator animation) {
                setVipParseFocusEnabled(!hide);
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                topHide = (byte) (hide ? 1 : 0);
                setVipParseFocusEnabled(!hide);
            }

            @Override
            public void onAnimationCancel(Animator animation) {

            }

            @Override
            public void onAnimationRepeat(Animator animation) {

            }
        });
        if (hide && topHide == 0) {
            setVipParseFocusEnabled(false);
            animatorSet.playTogether(ObjectAnimator.ofObject(viewObj, "marginTop", new IntEvaluator(),
                            AutoSizeUtils.mm2px(this.mContext, 10.0f),
                            AutoSizeUtils.mm2px(this.mContext, 0.0f)),
                    ObjectAnimator.ofObject(viewObj, "height", new IntEvaluator(),
                            AutoSizeUtils.mm2px(this.mContext, 50.0f),
                            AutoSizeUtils.mm2px(this.mContext, 1.0f)),
                    ObjectAnimator.ofFloat(this.topLayout, "alpha", 1.0f, 0.0f));
            animatorSet.setDuration(200);
            animatorSet.start();
            return;
        }
        if (!hide && topHide == 1) {
            setVipParseFocusEnabled(true);
            animatorSet.playTogether(ObjectAnimator.ofObject(viewObj, "marginTop", new IntEvaluator(),
                            AutoSizeUtils.mm2px(this.mContext, 0.0f),
                            AutoSizeUtils.mm2px(this.mContext, 10.0f)),
                    ObjectAnimator.ofObject(viewObj, "height", new IntEvaluator(),
                            AutoSizeUtils.mm2px(this.mContext, 1.0f),
                            AutoSizeUtils.mm2px(this.mContext, 50.0f)),
                    ObjectAnimator.ofFloat(this.topLayout, "alpha", 0.0f, 1.0f));
            animatorSet.setDuration(200);
            animatorSet.start();
        }
    }

    @Override
    protected void onDestroy() {
        dismissHomeDialogs();
        mHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
        unregisterEventBus();
        if (isFinishing()) {
            ControlManager.get().stopServer();
        }
    }

    private void unregisterEventBus() {
        if (eventBusRegistered) {
            EventBus.getDefault().unregister(this);
            eventBusRegistered = false;
        }
    }

    private SourceVisibilityDialog mSiteSwitchDialog;

    void showSiteSwitch() {
        if (isActivityUnavailable()) return;
        dismissSiteSwitchDialog();
        mSiteSwitchDialog = new SourceVisibilityDialog(this, value -> {
            previousHomeSource = ApiConfig.get().getHomeSourceBean();
            randomHomeActive = false;
            ApiConfig.get().setSourceBean(value);
            refreshHome(false);
        });
        mSiteSwitchDialog.show();
    }

    private void refreshHome()
    {
        refreshHome(true);
    }

    private void refreshHomeSort() {
        refreshHomeRec = true;
        UserFragment.updateHomeRecommendations(new ArrayList<Movie.Video>());
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        if (home != null) {
            SourceViewModel.clearSortCache(home.getKey());
        }
        refreshHome(false);
    }

    private void updateHomeRec(AbsSortXml absXml) {
        if (!refreshHomeRec) return;
        refreshHomeRec = false;
        if (Hawk.get(HawkConfig.HOME_REC, HawkConfig.DEFAULT_HOME_REC) != 1) return;
        if (absXml == null || absXml.videoList == null || UserFragment.homeHotVodAdapter == null) return;
        UserFragment.updateHomeRecommendations(absXml.videoList);
    }

    /**
     * 「显示18+内容」开关变化后就地重载首页：优先把内存里最近一次的首页原始结果重发一遍
     * （不联网，按新开关重新过滤），没有可用结果才重新请求。
     * 不走带缓存重启首页的那条路：重启会丢掉自动合并的源列表，把用户当前的源换掉。
     */
    private void reloadHomeForVisibility() {
        if (isActivityUnavailable()) return;
        previousHomeSource = null;
        previousHomeName = null;
        displayedSourceKey = null;
        randomHomeActive = false;
        UserFragment.updateHomeRecommendations(new ArrayList<Movie.Video>());
        clearHomePages();
        loadHomeSort(false);
    }

    private void showHiddenSourcesHome() {
        homeSortLoading = false;
        loadingSourceKey = null;
        previousHomeSource = null;
        previousHomeName = null;
        displayedSourceKey = null;
        randomHomeActive = false;
        showSuccess();
        clearHomePages();
        sortAdapter.setNewData(DefaultConfig.adjustSort("", new ArrayList<>(), true));
        initViewPager(null);
        tvName.clearAnimation();
        tvName.setText("无可见站点");
        tvHideSource.setEnabled(false);
        changeTop(false);
        findViewById(R.id.hiddenSourcesEmpty).setVisibility(View.VISIBLE);
    }

    private void reloadHomeForAdultFilter() {
        if (isActivityUnavailable()) {
            return;
        }
        SourceBean home = ApiConfig.get().getHomeSourceBean();
        if (home != null && sourceViewModel.hasLastSort(home.getKey())) {
            homeSortLoading = true;
            loadingSourceKey = home.getKey();
            sourceViewModel.replayLastSort(home.getKey());
            return;
        }
        refreshHome(false);
    }

    private void refreshHome(final boolean restart)
    {
        if (Thread.currentThread() != android.os.Looper.getMainLooper().getThread()) {
            mHandler.post(new Runnable() {
                @Override
                public void run() {
                    refreshHome(restart);
                }
            });
            return;
        }
        if (isActivityUnavailable()) {
            return;
        }
        dismissHomeDialogs();
        if (!restart) {
            loadHomeSort(true);
            return;
        }
        // 若用户当前正在前台使用解析/设置/直播等子页，不强行 CLEAR_TASK 打断，回到首页时再刷新
        android.app.Activity top = AppManager.getInstance().isActivity()
                ? AppManager.getInstance().currentActivity() : null;
        if (top != null && top != HomeActivity.this && !top.isFinishing()) {
            pendingRefreshOnResume = true;
            return;
        }
        Intent intent = new Intent(getApplicationContext(), HomeActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        Bundle bundle = new Bundle();
        bundle.putBoolean("useCache", true);
        intent.putExtras(bundle);
        HomeActivity.this.startActivity(intent);
    }

    private boolean isActivityUnavailable() {
        return isFinishing() || (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed());
    }

    /** 当前主页源是用户主动刷新随机选出的；其首页内容为空时允许继续换下一个。 */
    private boolean randomHomeActive = false;
    private int randomHomeRetryCount = 0;
    private static final int RANDOM_HOME_MAX_RETRY = 5;

    /**
     * 随机选中的主页源首页内容为空（站点失效）时，自动换下一个随机直连站重试。
     * 重试次数用完或没有候选时返回 false，交回原有流程（手动切源显示空页/坏配置切兜底配置）。
     */
    private boolean maybeRerollEmptyRandomHome() {
        if (!randomHomeActive || randomHomeRetryCount >= RANDOM_HOME_MAX_RETRY) {
            randomHomeActive = false;
            return false;
        }
        SourceBean current = ApiConfig.get().getHomeSourceBean();
        SourceBean next = ApiConfig.get().getRandomDirectSourceBean(current == null ? null : current.getKey());
        if (next == null) {
            randomHomeActive = false;
            return false;
        }
        randomHomeRetryCount++;
        LOG.i("随机主页源无内容，自动换下一个：" + next.getName());
        ApiConfig.get().setSourceBean(next);
        loadHomeSort(false);
        return true;
    }

    /**
     * 切到的源整个是成人内容、被 18+ 过滤全部去掉时，自动换下一个源（做法同随机换源落到失效站），
     * 用户不会停在一个空首页上。重试次数用完或没有候选时返回 false，由调用方显示空页并提示。
     */
    private boolean skipAdultFilteredHome() {
        if (!randomHomeActive) {
            // 手动切源、或开关变化后重载：从这次开始重新计重试次数
            randomHomeActive = true;
            randomHomeRetryCount = 0;
        }
        if (maybeRerollEmptyRandomHome()) {
            Toast.makeText(mContext, "该源为成人内容，已按设置自动换源", Toast.LENGTH_SHORT).show();
            return true;
        }
        randomHomeActive = false;
        return false;
    }

    /**
     * 「刷新」按钮：随机换一个主页视频源并立即加载。
     * 换到的源若首页无内容，会自动再换（见 {@link #maybeRerollEmptyRandomHome()}）。
     */
    public void randomSwitchHomeSource() {
        if (isActivityUnavailable()) return;
        SourceBean current = ApiConfig.get().getHomeSourceBean();
        SourceBean next = ApiConfig.get().getRandomDirectSourceBean(current == null ? null : current.getKey());
        if (next == null) {
            Toast.makeText(this, "没有可随机切换的站点", Toast.LENGTH_SHORT).show();
            return;
        }
        LOG.i("随机切换主页源：" + (current == null ? "无" : current.getName()) + " → " + next.getName());
        randomHomeActive = true;
        randomHomeRetryCount = 0;
        previousHomeSource = current;
        ApiConfig.get().setSourceBean(next);
        refreshHome(false);
        Toast.makeText(this, "已随机切换：" + next.getName(), Toast.LENGTH_SHORT).show();
    }

    private void dismissHomeDialogs() {
        dismissConfigErrorDialog();
        dismissSiteSwitchDialog();
    }

    private void dismissConfigErrorDialog() {
        if (mConfigErrorDialog != null) {
            if (mConfigErrorDialog.isShowing()) {
                mConfigErrorDialog.dismiss();
            }
            mConfigErrorDialog = null;
        }
    }

    private void dismissSiteSwitchDialog() {
        if (mSiteSwitchDialog != null) {
            if (mSiteSwitchDialog.isShowing()) {
                mSiteSwitchDialog.dismiss();
            }
            mSiteSwitchDialog = null;
        }
    }

    private void refreshEmpty()
    {
        skipNextUpdate=true;
        showSuccess();
        cancelHomeSortLoading();
        clearHomePages();
        sortAdapter.setNewData(DefaultConfig.adjustSort(ApiConfig.get().getHomeSourceBean().getKey(), new ArrayList<>(), true));
        initViewPager(null);
        tvName.clearAnimation();
    }

    private void cancelHomeSortLoading() {
        homeSortLoading = false;
        loadingSourceKey = null;
        tvName.clearAnimation();
        if (SourceVisibility.isVisible(previousHomeSource)) {
            ApiConfig.get().setSourceBean(previousHomeSource);
        }
        if (SourceVisibility.isVisible(previousHomeSource) && previousHomeName != null && !previousHomeName.isEmpty()) {
            tvName.setText(previousHomeName);
        }
        previousHomeSource = null;
        previousHomeName = null;
    }

    private void tvNameAnimation()
    {
        tvName.clearAnimation();
        AlphaAnimation blinkAnimation = new AlphaAnimation(0.0f, 1.0f);
        blinkAnimation.setDuration(500);
        blinkAnimation.setStartOffset(20);
        blinkAnimation.setRepeatMode(Animation.REVERSE);
        blinkAnimation.setRepeatCount(Animation.INFINITE);
        tvName.startAnimation(blinkAnimation);
    }
}
