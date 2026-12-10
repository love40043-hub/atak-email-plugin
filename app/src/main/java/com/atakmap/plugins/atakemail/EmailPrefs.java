package com.atakmap.plugins.atakemail;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.preference.PreferenceManager;

/**
 * 插件设置持久化。
 *
 * <p>存放在 ATAK 自己的 data 目录（{@code mapView.getContext()}），因为插件代码
 * 运行在 ATAK 进程里、用的是 ATAK 的 uid，插件 APK 自己的 data 目录在这里不可写。
 * 这与 APRS 插件的处理方式一致。</p>
 */
public final class EmailPrefs {

    private static final String PREF_FILE = "atak_email_plugin";

    /** 本插件包名（用于取 firstInstallTime 做卸载重装检测）。 */
    private static final String PLUGIN_PACKAGE = "com.atakmap.plugins.atakemail";
    /** 记录上次安装时间戳的键。 */
    private static final String TAG_KEY = "install_tag";

    public static final String SEC_SSL = "SSL";
    public static final String SEC_STARTTLS = "STARTTLS";
    public static final String SEC_NONE = "无";

    private static SharedPreferences sp;
    private static Context ctx;

    /** ATAK 原生"自我邮箱"在默认 SharedPreferences 里的键（反编译自 CotMapComponent）。 */
    private static final String NATIVE_EMAIL_KEY = "saEmailAddress";

    private EmailPrefs() {
    }

    public static void init(Context context) {
        if (context == null) {
            return;
        }
        ctx = context;
        if (sp == null) {
            sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        }
    }

    /**
     * 卸载重装检测。
     *
     * <p>插件配置只能写在宿主 ATAK 的私有目录（插件进程用 ATAK uid，插件自身 dataDir
     * 不可写），卸载插件 APK 不会清除宿主目录里的这份文件。这里比对本包
     * {@code firstInstallTime}：与上次记录不一致（首次安装 / 卸载后重装）时清空残留
     * 配置；覆盖安装该时间戳不变，不会误清。</p>
     */
    public static void verifyFreshInstall() {
        SharedPreferences p = p();
        if (p == null || ctx == null) {
            return;
        }
        long cur = firstInstallTime();
        if (cur <= 0) {
            return;
        }
        long saved = p.getLong(TAG_KEY, 0L);
        if (saved != cur) {
            p.edit().clear().putLong(TAG_KEY, cur).apply();
        }
    }

    private static long firstInstallTime() {
        try {
            PackageManager pm = ctx.getPackageManager();
            PackageInfo pi = pm.getPackageInfo(PLUGIN_PACKAGE, 0);
            return pi.firstInstallTime;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static SharedPreferences p() {
        return sp;
    }

    /** ATAK 自身的默认 prefs（与原生"呼叫符號首選項"同一文件）。 */
    private static SharedPreferences atakPrefs() {
        return ctx == null ? null : PreferenceManager.getDefaultSharedPreferences(ctx);
    }

    /** 供同包内的地址簿等类直接读写原始键值。 */
    static SharedPreferences inst() {
        return sp;
    }

    // ------------------------------------------------------------------ 总开关

    public static boolean enabled() {
        return p() != null && p().getBoolean("enabled", false);
    }

    public static void setEnabled(boolean v) {
        if (p() != null) {
            p().edit().putBoolean("enabled", v).apply();
        }
    }

    // ------------------------------------------------------------------ 身份

    /**
     * 本机发件人邮箱。优先取 ATAK 原生"發佈選擇的電子郵件"（{@code saEmailAddress}），
     * 原生为空时回退插件私有缓存，兼容旧版本安装。
     */
    public static String myEmail() {
        SharedPreferences ap = atakPrefs();
        if (ap != null) {
            String nativeMail = ap.getString(NATIVE_EMAIL_KEY, null);
            if (nativeMail != null && !nativeMail.trim().isEmpty()) {
                return nativeMail.trim();
            }
        }
        return getStr("my_email", "");
    }

    /** 写入本机邮箱：同时落原生 {@code saEmailAddress} 与插件私有缓存。 */
    public static void setMyEmail(String v) {
        String s = v == null ? "" : v.trim();
        putStr("my_email", s);
        SharedPreferences ap = atakPrefs();
        if (ap != null) {
            ap.edit().putString(NATIVE_EMAIL_KEY, s).apply();
        }
    }

    public static String myName() {
        return getStr("my_name", "");
    }

    public static void setMyName(String v) {
        putStr("my_name", v);
    }

    // ------------------------------------------------------------------ SMTP

    public static String smtpHost() {
        return getStr("smtp_host", "");
    }

    public static void setSmtpHost(String v) {
        putStr("smtp_host", v);
    }

    public static int smtpPort() {
        return getInt("smtp_port", 465);
    }

    public static void setSmtpPort(int v) {
        putInt("smtp_port", v);
    }

    public static String smtpSecurity() {
        return getStr("smtp_security", SEC_SSL);
    }

    public static void setSmtpSecurity(String v) {
        putStr("smtp_security", v);
    }

    // ------------------------------------------------------------------ IMAP

    public static String imapHost() {
        return getStr("imap_host", "");
    }

    public static void setImapHost(String v) {
        putStr("imap_host", v);
    }

    public static int imapPort() {
        return getInt("imap_port", 993);
    }

    public static void setImapPort(int v) {
        putInt("imap_port", v);
    }

    public static String imapSecurity() {
        return getStr("imap_security", SEC_SSL);
    }

    public static void setImapSecurity(String v) {
        putStr("imap_security", v);
    }

    // ------------------------------------------------------------------ 凭据

    public static String authCode() {
        return getStr("auth_code", "");
    }

    public static void setAuthCode(String v) {
        putStr("auth_code", v);
    }

    // ------------------------------------------------------------------ 收信

    /** 0 表示"实时"（12 秒短轮询），其余为秒。 */
    public static int pollInterval() {
        return getInt("poll_interval", 0);
    }

    public static void setPollInterval(int v) {
        putInt("poll_interval", v);
    }

    public static boolean whitelistOnly() {
        return p() != null && p().getBoolean("whitelist_only", false);
    }

    public static void setWhitelistOnly(boolean v) {
        if (p() != null) {
            p().edit().putBoolean("whitelist_only", v).apply();
        }
    }

    // ---- 历史拉取范围：按封数 / 按天数 ----

    /** 拉取模式：按最近 N 封。 */
    public static final String FETCH_MODE_COUNT = "count";
    /** 拉取模式：按最近 N 天。 */
    public static final String FETCH_MODE_DAYS = "days";

    public static String fetchMode() {
        String v = getStr("fetch_mode", FETCH_MODE_COUNT);
        return FETCH_MODE_DAYS.equals(v) ? FETCH_MODE_DAYS : FETCH_MODE_COUNT;
    }

    public static void setFetchMode(String v) {
        putStr("fetch_mode", FETCH_MODE_DAYS.equals(v) ? FETCH_MODE_DAYS : FETCH_MODE_COUNT);
    }

    /** 按封数模式：拉取最近 N 封（默认 20，上限 200）。 */
    public static int fetchCount() {
        return clamp(getInt("fetch_count", 20), 1, 200);
    }

    public static void setFetchCount(int v) {
        putInt("fetch_count", clamp(v, 1, 200));
    }

    /** 按天数模式：拉取最近 N 天（默认 7，上限 30）。 */
    public static int fetchDays() {
        return clamp(getInt("fetch_days", 7), 1, 30);
    }

    public static void setFetchDays(int v) {
        putInt("fetch_days", clamp(v, 1, 30));
    }

    private static int clamp(int v, int lo, int hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }

    // ------------------------------------------------------------------ 发信

    public static boolean attachGeo() {
        return p() == null || p().getBoolean("attach_geo", true);
    }

    public static void setAttachGeo(boolean v) {
        if (p() != null) {
            p().edit().putBoolean("attach_geo", v).apply();
        }
    }

    public static boolean showGeoInBody() {
        return p() == null || p().getBoolean("show_geo_in_body", true);
    }

    public static void setShowGeoInBody(boolean v) {
        if (p() != null) {
            p().edit().putBoolean("show_geo_in_body", v).apply();
        }
    }

    public static int maxLen() {
        return getInt("max_len", 2000);
    }

    public static void setMaxLen(int v) {
        putInt("max_len", v);
    }

    // ------------------------------------------------------------------ 地图落点

    /**
     * 邮件对端落点在地图上的保留时长（秒）；0 表示不过期，常驻到下次来信刷新。
     */
    public static int markerStaleSeconds() {
        return clamp(getInt("marker_stale_sec", 300), 0, 3600);
    }

    public static void setMarkerStaleSeconds(int v) {
        putInt("marker_stale_sec", clamp(v, 0, 3600));
    }

    // ------------------------------------------------------------------ 首装标记

    public static long installMarked() {
        return p() == null ? -1L : p().getLong("install_marked", -1L);
    }

    public static void markInstall(long ts) {
        if (p() != null) {
            p().edit().putLong("install_marked", ts).apply();
        }
    }

    // ------------------------------------------------------------------ 工具

    private static String getStr(String key, String def) {
        if (p() == null) {
            return def;
        }
        String v = p().getString(key, def);
        return v == null ? def : v;
    }

    private static void putStr(String key, String v) {
        if (p() != null) {
            p().edit().putString(key, v == null ? "" : v).apply();
        }
    }

    private static int getInt(String key, int def) {
        if (p() == null) {
            return def;
        }
        try {
            return p().getInt(key, def);
        } catch (ClassCastException e) {
            return def;
        }
    }

    private static void putInt(String key, int v) {
        if (p() != null) {
            p().edit().putInt(key, v).apply();
        }
    }
}