package com.atakmap.plugins.atakemail;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 插件设置持久化。
 *
 * <p>存放在 ATAK 自己的 data 目录（{@code mapView.getContext()}），因为插件代码
 * 运行在 ATAK 进程里、用的是 ATAK 的 uid，插件 APK 自己的 data 目录在这里不可写。
 * 这与 APRS 插件的处理方式一致。</p>
 */
public final class EmailPrefs {

    private static final String PREF_FILE = "atak_email_plugin";

    public static final String SEC_SSL = "SSL";
    public static final String SEC_STARTTLS = "STARTTLS";
    public static final String SEC_NONE = "无";

    private static SharedPreferences sp;

    private EmailPrefs() {
    }

    public static void init(Context context) {
        if (context == null) {
            return;
        }
        if (sp == null) {
            sp = context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE);
        }
    }

    private static SharedPreferences p() {
        return sp;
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

    public static String myEmail() {
        return getStr("my_email", "");
    }

    public static void setMyEmail(String v) {
        putStr("my_email", v);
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

    public static boolean autoReceive() {
        return p() == null || p().getBoolean("auto_receive", true);
    }

    public static void setAutoReceive(boolean v) {
        if (p() != null) {
            p().edit().putBoolean("auto_receive", v).apply();
        }
    }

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