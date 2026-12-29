package com.github.tvbox.osc.util;

import android.app.ActivityManager;
import android.content.Context;
import android.os.Build;

import com.github.tvbox.osc.base.App;

import java.util.Locale;

/**
 * 低端 / 低内存设备识别，用于自适应降低启动期并发预热与 JAR 加载压力。
 *
 * <p>兼容 API 19（Android 4.4）及以上所有版本：所有高版本系统 API 均通过
 * {@link Build.VERSION.SDK_INT} 分支保护。
 */
public final class DevicePerf {

    /** 堆内存上限不高于 192 MB 视为低内存设备（常见于 512MB~1GB 老电视盒子）。 */
    static final long LOW_END_HEAP_BYTES = 192L * 1024L * 1024L;

    private static volatile Boolean sLowEndCached;

    private DevicePerf() {
    }

    /** 判断当前运行设备是否为低端/低内存设备。 */
    public static boolean isLowEndDevice() {
        Boolean cached = sLowEndCached;
        if (cached != null) {
            return cached;
        }
        boolean lowRam = false;
        try {
            Context ctx = App.getInstance();
            if (ctx != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.KITKAT) {
                Object service = ctx.getSystemService(Context.ACTIVITY_SERVICE);
                if (service instanceof ActivityManager) {
                    lowRam = ((ActivityManager) service).isLowRamDevice();
                }
            }
        } catch (Throwable ignored) {
        }
        long maxHeap = Runtime.getRuntime().maxMemory();
        int cores = Runtime.getRuntime().availableProcessors();
        String primaryAbi = Build.CPU_ABI;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP
                && Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0) {
            primaryAbi = Build.SUPPORTED_ABIS[0];
        }
        boolean result = isLowEnd(lowRam, maxHeap, Build.VERSION.SDK_INT, cores, primaryAbi);
        sLowEndCached = result;
        return result;
    }

    /** 纯函数版本，便于 JVM 单元测试覆盖各种低端/高端设备组合。 */
    public static boolean isLowEnd(boolean isLowRam, long maxHeapBytes, int sdkInt,
                                   int cpuCores, String primaryAbi) {
        if (isLowRam) {
            return true;
        }
        if (maxHeapBytes > 0L && maxHeapBytes <= LOW_END_HEAP_BYTES) {
            return true;
        }
        if (sdkInt > 0 && sdkInt <= Build.VERSION_CODES.LOLLIPOP_MR1) {
            return true;
        }
        if (cpuCores > 0 && cpuCores <= 2) {
            return true;
        }
        if (primaryAbi != null && primaryAbi.toLowerCase(Locale.US).startsWith("armeabi-v7a")
                && maxHeapBytes > 0L && maxHeapBytes <= 256L * 1024L * 1024L) {
            return true;
        }
        return false;
    }

    /**
     * 启动期后台预热搜索爬虫的数量上限：
     * 低端设备返回 0（完全按需加载，避免启动期并发下载/加载多个 fat JAR 导致 OOM/ANR）；
     * 普通设备最多预热 3 个，避免合并源多 JAR 并发拖慢系统。
     */
    public static int recommendedWarmSpiderLimit() {
        return isLowEndDevice() ? 0 : 3;
    }

    /** 合并源建议保留的最大爬虫站数量（直连站全保留），防止巨型 JSON 拖慢低端设备解析与内存。 */
    public static int recommendedMergedMaxSpiderSites() {
        return isLowEndDevice() ? 120 : 300;
    }
}
