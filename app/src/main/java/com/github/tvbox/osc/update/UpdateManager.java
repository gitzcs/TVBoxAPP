package com.github.tvbox.osc.update;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import com.github.catvod.net.OkHttp;
import com.github.tvbox.osc.finder.FinderHttp;
import com.github.tvbox.osc.finder.FinderResult;
import com.github.tvbox.osc.ui.dialog.TipDialog;
import com.github.tvbox.osc.ui.dialog.UpdateProgressDialog;
import com.github.tvbox.osc.ui.dialog.UpdateUrlDialog;
import com.github.tvbox.osc.util.HawkConfig;
import com.github.tvbox.osc.util.LOG;
import com.orhanobut.hawk.Hawk;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Formatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * 应用内自动更新：检查、GitHub 加速换线下载、校验、调起安装。
 *
 * <p><b>托管方式</b>：不需要自己的服务器。任何能提供 HTTPS GET 的地方都行，
 * 推荐 GitHub（免费、无限流量）：默认读取 {@code gitzcs/TVBoxApp-release} 仓库根目录的
 * {@code update.json}（见 {@link UpdateInfo}）。长按设置页「检查更新」可切换自动加速/仅官方线路，
 * 或自定义更新源地址（清空恢复默认）。
 *
 * <p><b>GitHub 加速</b>：默认优先经 {@link UpdateSources#ACCELERATORS} 四个公共加速镜像获取清单和
 * 安装包，自动记忆上次成功线路；下载阶段若某条线路持续过慢（10 秒后低于 256 KiB/s）会自动换线，
 * 全部慢线失败后按实测速率从快到慢不限速重试，最后回退 GitHub 官方直连。
 *
 * <p><b>安全边界</b>：
 * <ul>
 *     <li>支持 SHA-256 校验（update.json 里给值时），不匹配自动换下一条线路</li>
 *     <li>Android 覆盖安装要求签名一致，签名不同的包系统直接拒绝</li>
 *     <li>解析失败/网络失败一律按「没有更新」处理，绝不影响使用</li>
 * </ul>
 *
 * <p><b>时机</b>：首页启动后延迟静默检查（{@link #checkSilently}，24 小时节流，
 * 无更新零打扰）；设置页「检查更新」随时手动触发。
 */
public final class UpdateManager {

    /** 静默检查的最小间隔：24 小时。 */
    private static final long SILENT_CHECK_INTERVAL_MS = 24L * 60L * 60L * 1000L;

    /** 下载用的临时文件名（先写 .tmp 再改名，避免半截包被装）。 */
    private static final String APK_TMP = "update.apk.tmp";
    private static final String APK_FILE = "update.apk";
    private static final String UPDATE_TAG = "tvbox-update";

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    /** 下载会话标记：新下载开始时递增，旧回调据此丢弃。 */
    private static final AtomicInteger SESSION = new AtomicInteger();
    private static volatile Call activeCall;
    private static boolean checking;

    private UpdateManager() {
    }

    /** 当前包的 versionCode；取不到按 0 处理（此时永远提示有新版本）。 */
    @SuppressWarnings("deprecation")
    public static int currentVersionCode(Context context) {
        try {
            PackageInfo info = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0);
            return info.versionCode;
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    /** 是否启用 GitHub 加速线路（默认启用）。 */
    public static boolean isAccelerated(Context context) {
        return Hawk.get(HawkConfig.UPDATE_ACCELERATED, true);
    }

    /** 静默检查：24 小时最多一次；没有更新或出错时完全不打扰。 */
    public static void checkSilently(Activity activity) {
        long last = Hawk.get(HawkConfig.UPDATE_LAST_CHECK, 0L);
        if (last > 0L && System.currentTimeMillis() - last < SILENT_CHECK_INTERVAL_MS) {
            return;
        }
        Hawk.put(HawkConfig.UPDATE_LAST_CHECK, System.currentTimeMillis());
        doCheck(activity, true);
    }

    /** 手动检查：结果无论如何都给提示。 */
    public static void checkManually(final Activity activity) {
        doCheck(activity, false);
    }

    /**
     * 长按设置页「检查更新」入口：支持在「自动加速（推荐）」与「仅 GitHub 官方线路」间切换，
     * 或打开自定义更新源地址输入框。
     */
    public static void openUpdateSettings(final Activity activity, final Runnable onCustomUrlSaved) {
        if (!isActivityAlive(activity)) {
            return;
        }
        final boolean accelerated = isAccelerated(activity);
        String customUrl = Hawk.get(HawkConfig.UPDATE_URL, "");
        boolean hasCustom = customUrl != null && !customUrl.trim().isEmpty();
        StringBuilder tip = new StringBuilder("更新线路设置");
        tip.append("\n当前模式：").append(accelerated ? "自动加速（推荐）" : "仅 GitHub 官方线路");
        if (hasCustom) {
            tip.append("\n已设置自定义更新源地址");
        }
        String leftBtn = accelerated ? "仅用官方线路" : "启用自动加速";
        String rightBtn = "自定义地址";
        new TipDialog(activity, tip.toString(), leftBtn, rightBtn, new TipDialog.OnListener() {
            @Override
            public void left() {
                setAccelerated(activity, !accelerated);
            }

            @Override
            public void right() {
                editUpdateUrl(activity, onCustomUrlSaved);
            }

            @Override
            public void cancel() {
            }
        }).show();
    }

    /** 切换自动加速开关，并清空已记住的线路以便立即按新策略选线。 */
    public static void setAccelerated(Activity activity, boolean accelerated) {
        Hawk.put(HawkConfig.UPDATE_ACCELERATED, accelerated);
        Hawk.put(HawkConfig.UPDATE_CHECK_LINE, "");
        Hawk.put(HawkConfig.UPDATE_DOWNLOAD_LINE, "");
        if (isActivityAlive(activity)) {
            Toast.makeText(activity,
                    accelerated ? "已启用更新加速，镜像不可用时自动改用 GitHub 官方线路"
                            : "已改为仅使用 GitHub 官方线路",
                    Toast.LENGTH_SHORT).show();
        }
    }

    /** 打开更新源地址编辑框；确定并保存后回调（回调仍在主线程）。 */
    public static void editUpdateUrl(Activity activity, final Runnable onSaved) {
        if (!isActivityAlive(activity)) {
            return;
        }
        new UpdateUrlDialog(activity, Hawk.get(HawkConfig.UPDATE_URL, ""),
                new UpdateUrlDialog.OnSaveListener() {
                    @Override
                    public void onSave(String url) {
                        Hawk.put(HawkConfig.UPDATE_URL, url == null ? "" : url.trim());
                        Hawk.put(HawkConfig.UPDATE_CHECK_LINE, "");
                        Hawk.put(HawkConfig.UPDATE_DOWNLOAD_LINE, "");
                        if (onSaved != null) {
                            onSaved.run();
                        }
                    }
                }).show();
    }

    private static void doCheck(final Activity activity, final boolean silent) {
        if (!isActivityAlive(activity)) {
            return;
        }
        synchronized (UpdateManager.class) {
            if (checking) {
                if (!silent) {
                    Toast.makeText(activity, "正在检查更新", Toast.LENGTH_SHORT).show();
                }
                return;
            }
            checking = true;
        }
        Hawk.put(HawkConfig.UPDATE_LAST_CHECK, System.currentTimeMillis());
        final Context appContext = activity.getApplicationContext();
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                discardInstalledApk(appContext);
                final UpdateInfo info;
                try {
                    info = fetchUpdateInfo();
                } finally {
                    synchronized (UpdateManager.class) {
                        checking = false;
                    }
                }
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isActivityAlive(activity)) {
                            return;
                        }
                        if (info == null) {
                            if (!silent) {
                                Toast.makeText(activity, "检查更新失败，请稍后再试", Toast.LENGTH_SHORT).show();
                            }
                            return;
                        }
                        if (!info.isNewerThan(currentVersionCode(activity))) {
                            if (!silent) {
                                Toast.makeText(activity, "已是最新版本", Toast.LENGTH_SHORT).show();
                            }
                            return;
                        }
                        showUpdateFound(activity, info);
                    }
                });
            }
        });
    }

    /**
     * 按候选线路依次拉取并解析 update.json（带总预算与单线超时）；
     * 成功时记住该线路 host，全部失败返回 null。跑在调度线程上。
     */
    private static UpdateInfo fetchUpdateInfo() {
        String customConfig = Hawk.get(HawkConfig.UPDATE_URL, "");
        String preferredHost = Hawk.get(HawkConfig.UPDATE_CHECK_LINE, "");
        boolean accelerated = Hawk.get(HawkConfig.UPDATE_ACCELERATED, true);
        List<String> candidates = UpdateSources.manifestCandidates(customConfig, preferredHost, accelerated);
        long deadline = SystemClock.elapsedRealtime() + UpdateSources.CHECK_BUDGET_MS;
        for (String url : candidates) {
            long remaining = deadline - SystemClock.elapsedRealtime();
            if (remaining <= 0L) {
                break;
            }
            long timeoutMs = Math.min(UpdateSources.CHECK_ATTEMPT_TIMEOUT_MS, remaining);
            FinderResult result = FinderHttp.get(url, null, timeoutMs);
            UpdateInfo info = result.isOk() ? UpdateInfo.parse(result.getData()) : null;
            if (info != null) {
                String host = UpdateSources.host(url);
                if (!host.isEmpty()) {
                    Hawk.put(HawkConfig.UPDATE_CHECK_LINE, host);
                }
                return info;
            }
            LOG.w("检查更新地址失败，换下一个：" + url
                    + (result.isOk() ? " - 清单格式无效" : " - " + result.getMessage()));
        }
        return null;
    }

    /** 系统安装器拷贝完 APK 后缓存包即无用；下次检查时顺手清理旧包和残留临时文件。 */
    @SuppressWarnings("deprecation")
    private static void discardInstalledApk(Context context) {
        new File(context.getCacheDir(), APK_TMP).delete();
        File apk = new File(context.getCacheDir(), APK_FILE);
        if (!apk.isFile()) {
            return;
        }
        PackageInfo archive = null;
        try {
            archive = context.getPackageManager().getPackageArchiveInfo(apk.getAbsolutePath(), 0);
        } catch (Throwable ignored) {
            archive = null;
        }
        if (archive == null || archive.versionCode <= currentVersionCode(context)) {
            apk.delete();
        }
    }

    /** 发现新版本的确认弹窗。 */
    private static void showUpdateFound(final Activity activity, final UpdateInfo info) {
        String tip = "发现新版本 " + info
                + "（当前 v" + currentVersionCode(activity) + "）";
        if (!TextUtils.isEmpty(info.changelog)) {
            tip += "\n\n" + info.changelog;
        }
        tip += "\n\n下载完成后将自动调起安装。";
        new TipDialog(activity, tip, "立即更新", "暂不",
                new TipDialog.OnListener() {
                    @Override
                    public void left() {
                        startDownload(activity, info);
                    }

                    @Override
                    public void right() {
                    }

                    @Override
                    public void cancel() {
                    }
                }).show();
    }

    /** 弹出进度框并开始下载，下载完校验后调起系统安装。 */
    private static void startDownload(final Activity activity, final UpdateInfo info) {
        final UpdateProgressDialog dialog = new UpdateProgressDialog(activity,
                new UpdateProgressDialog.OnCancelListener() {
                    @Override
                    public void onCancel() {
                        SESSION.incrementAndGet();
                        cancelActiveCall();
                    }
                });
        dialog.show();
        final int session = SESSION.incrementAndGet();
        final Context appContext = activity.getApplicationContext();
        EXECUTOR.execute(new Runnable() {
            @Override
            public void run() {
                final File apk = downloadApk(appContext, info, session, dialog);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (SESSION.get() != session) {
                            return; // 用户已取消
                        }
                        if (!isActivityAlive(activity)) {
                            return;
                        }
                        if (apk == null) {
                            dialog.dismiss();
                            Toast.makeText(activity, "下载失败，请检查网络后重试", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        dialog.dismiss();
                        installApk(activity, apk);
                    }
                });
            }
        });
    }

    /**
     * 按加速优先顺序尝试所有下载线路；过慢线路自动让位并记录速率，
     * 全部失败后对慢线路按实测速率从快到慢不限速重试一次。
     */
    private static File downloadApk(Context context, UpdateInfo info, int session,
                                    final UpdateProgressDialog dialog) {
        File out = new File(context.getCacheDir(), APK_FILE);
        if (isReusableApk(context, out, info)) {
            return out;
        }
        String downloadLine = Hawk.get(HawkConfig.UPDATE_DOWNLOAD_LINE, "");
        String preferredHost = !TextUtils.isEmpty(downloadLine)
                ? downloadLine : Hawk.get(HawkConfig.UPDATE_CHECK_LINE, "");
        boolean accelerated = Hawk.get(HawkConfig.UPDATE_ACCELERATED, true);
        List<String> lines = UpdateSources.apkCandidates(info.apk, preferredHost, accelerated);

        final Map<String, Long> slowLines = new LinkedHashMap<>();
        File ready = tryLines(lines, out, info.sha256, session, dialog, slowLines);
        if (ready == null && !slowLines.isEmpty() && SESSION.get() == session) {
            List<Map.Entry<String, Long>> ranked = new ArrayList<>(slowLines.entrySet());
            Collections.sort(ranked, new Comparator<Map.Entry<String, Long>>() {
                @Override
                public int compare(Map.Entry<String, Long> left, Map.Entry<String, Long> right) {
                    return Long.compare(right.getValue(), left.getValue());
                }
            });
            List<String> retry = new ArrayList<>();
            for (Map.Entry<String, Long> entry : ranked) {
                retry.add(entry.getKey());
            }
            ready = tryLines(retry, out, info.sha256, session, dialog, null);
        }
        return ready;
    }

    /** 按序尝试下载；因过慢中止的线路会记入 slowLines，并在判定网络本身受限时提前停止首轮轮询。 */
    private static File tryLines(List<String> lines, File out, String expectedSha256,
                                 int session, final UpdateProgressDialog dialog,
                                 Map<String, Long> slowLines) {
        long fastestSlow = 0L;
        for (String url : lines) {
            if (SESSION.get() != session) {
                return null;
            }
            String label = UpdateSources.lineLabel(url);
            publishProgress(dialog, 0, 0, 0, TextUtils.isEmpty(label) ? "正在连接…" : label);
            long[] rate = new long[1];
            File file = downloadOne(url, out, session, dialog, label, slowLines != null, rate);
            if (file != null && verifySha256(file, expectedSha256)) {
                String host = UpdateSources.host(url);
                if (!host.isEmpty()) {
                    Hawk.put(HawkConfig.UPDATE_DOWNLOAD_LINE, host);
                }
                return file;
            }
            if (file != null) {
                LOG.w("更新包校验失败，尝试下一个地址：" + url);
                file.delete();
            }
            if (slowLines == null || rate[0] <= 0L) {
                continue;
            }
            boolean networkLimited = UpdateSources.networkLimited(fastestSlow, rate[0]);
            slowLines.put(url, rate[0]);
            fastestSlow = Math.max(fastestSlow, rate[0]);
            if (networkLimited) {
                LOG.w("当前网络整体较慢（" + (rate[0] / 1024L) + " KB/s），结束慢线切换并进入不限速重试");
                break;
            }
        }
        return null;
    }

    private static boolean isReusableApk(Context context, File apk, UpdateInfo info) {
        if (apk == null || !apk.isFile() || info == null || TextUtils.isEmpty(info.sha256)) {
            return false;
        }
        if (!verifySha256(apk, info.sha256)) {
            return false;
        }
        try {
            PackageInfo archive = context.getPackageManager()
                    .getPackageArchiveInfo(apk.getAbsolutePath(), 0);
            return archive != null
                    && context.getPackageName().equals(archive.packageName)
                    && archive.versionCode == info.versionCode;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static File downloadOne(String url, File out, int session,
                                    final UpdateProgressDialog dialog, String lineLabel,
                                    boolean guardSlowLine, long[] rate) {
        File tmp = new File(out.getParentFile(), APK_TMP);
        InputStream in = null;
        FileOutputStream fos = null;
        Response response = null;
        Call call = null;
        try {
            OkHttpClient client = OkHttp.client(UpdateSources.DOWNLOAD_READ_TIMEOUT_MS)
                    .newBuilder()
                    .connectTimeout(UpdateSources.DOWNLOAD_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .readTimeout(UpdateSources.DOWNLOAD_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                    .build();
            Request request = new Request.Builder().url(url).tag(UPDATE_TAG).build();
            call = client.newCall(request);
            activeCall = call;
            if (SESSION.get() != session) {
                return null;
            }
            response = call.execute();
            if (!response.isSuccessful() || response.body() == null) {
                return null;
            }
            long total = response.body().contentLength();
            in = response.body().byteStream();
            fos = new FileOutputStream(tmp);
            byte[] buf = new byte[32768];
            long done = 0L;
            long started = SystemClock.elapsedRealtime();
            long checked = started;
            long lastPost = started;
            publishProgress(dialog, 0, total, 0, lineLabel);
            int n;
            while ((n = in.read(buf)) != -1) {
                if (SESSION.get() != session) {
                    safeDelete(tmp);
                    return null;
                }
                fos.write(buf, 0, n);
                done += n;
                long now = SystemClock.elapsedRealtime();
                if (guardSlowLine && now - checked >= 1000L) {
                    checked = now;
                    if (UpdateSources.tooSlow(now - started, done)) {
                        rate[0] = done * 1000L / Math.max(1L, now - started);
                        LOG.w("更新线路过慢，自动换线：" + url + " (" + (rate[0] / 1024L) + " KB/s)");
                        safeDelete(tmp);
                        return null;
                    }
                }
                // 进度按 100ms 节流，避免刷爆主线程
                if (now - lastPost >= 100L) {
                    lastPost = now;
                    publishProgress(dialog, done, total, 100, lineLabel);
                }
            }
            if (SESSION.get() != session || (total >= 0L && done != total)) {
                safeDelete(tmp);
                return null;
            }
            fos.flush();
            fos.close();
            fos = null;
            publishProgress(dialog, done, done, 100, lineLabel);
            if (out.exists() && !out.delete()) {
                safeDelete(tmp);
                return null;
            }
            return tmp.renameTo(out) ? out : null;
        } catch (Throwable t) {
            if (SESSION.get() == session) {
                LOG.w("更新包下载失败：" + url + " - " + t.getMessage());
            }
            safeDelete(tmp);
            return null;
        } finally {
            if (activeCall == call) {
                activeCall = null;
            }
            closeQuietly(in);
            closeQuietly(fos);
            if (response != null) {
                response.close();
            }
        }
    }

    private static void cancelActiveCall() {
        Call call = activeCall;
        if (call != null) {
            try {
                call.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void safeDelete(File file) {
        if (file != null && file.exists()) {
            file.delete();
        }
    }

    private static void publishProgress(final UpdateProgressDialog dialog,
                                        final long done, final long total, final long percentRaw,
                                        final String lineLabel) {
        MAIN.post(new Runnable() {
            @Override
            public void run() {
                int percent = total > 0 ? (int) (done * 100 / total)
                        : (int) Math.min(99, percentRaw);
                dialog.updateProgress(percent, done, total, lineLabel);
            }
        });
    }

    /** 校验文件 SHA-256；期望值为空时跳过校验直接通过。 */
    static boolean verifySha256(File file, String expected) {
        if (TextUtils.isEmpty(expected)) {
            return true;
        }
        FileInputStream in = null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            in = new FileInputStream(file);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) != -1) {
                digest.update(buf, 0, n);
            }
            StringBuilder sb = new StringBuilder();
            Formatter formatter = new Formatter(sb, Locale.US);
            for (byte b : digest.digest()) {
                formatter.format("%02x", b);
            }
            formatter.close();
            return sb.toString().equalsIgnoreCase(expected.trim());
        } catch (Throwable t) {
            LOG.w("更新包校验异常：" + t.getMessage());
            return false;
        } finally {
            closeQuietly(in);
        }
    }

    /** 调起系统安装器。API 24+ 走 FileProvider（file:// 在 Nougat 上直接崩）。 */
    private static void installApk(Activity activity, File apk) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Uri uri = FileProvider.getUriForFile(activity,
                        activity.getPackageName() + ".fileprovider", apk);
                intent.setDataAndType(uri, "application/vnd.android.package-archive");
                intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            } else {
                intent.setDataAndType(Uri.fromFile(apk), "application/vnd.android.package-archive");
            }
            activity.startActivity(intent);
        } catch (Throwable t) {
            LOG.e("调起安装失败", t);
            Toast.makeText(activity, "无法调起安装：" + t.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private static boolean isActivityAlive(Activity activity) {
        return activity != null && !activity.isFinishing()
                && (Build.VERSION.SDK_INT < Build.VERSION_CODES.JELLY_BEAN_MR1 || !activity.isDestroyed());
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) {
            try {
                c.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
