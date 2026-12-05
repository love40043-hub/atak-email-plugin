package com.atakmap.plugins.atakemail;

import android.text.TextUtils;

/**
 * 常见邮箱服务商的 SMTP / IMAP 主机端口预设。
 *
 * <p>仅在主机留空时自动带出，已手填的不覆盖。授权码仍是用户各自在邮箱后台生成。</p>
 */
public final class MailPresets {

    public static final class Server {
        public final String host;
        public final int port;
        public final String security;

        Server(String host, int port, String security) {
            this.host = host;
            this.port = port;
            this.security = security;
        }
    }

    private MailPresets() {
    }

    /** 取邮箱域名（小写、去子域名常见干扰）；无 @ 返回空串。 */
    public static String domainOf(String email) {
        if (TextUtils.isEmpty(email)) {
            return "";
        }
        int at = email.lastIndexOf('@');
        if (at < 0 || at == email.length() - 1) {
            return "";
        }
        return email.substring(at + 1).trim().toLowerCase();
    }

    /** 按域名返回 SMTP 预设；未知邮箱返回 null。 */
    public static Server smtp(String email) {
        String d = domainOf(email);
        switch (d) {
            case "163.com":
                return new Server("smtp.163.com", 465, EmailPrefs.SEC_SSL);
            case "126.com":
                return new Server("smtp.126.com", 465, EmailPrefs.SEC_SSL);
            case "qq.com":
            case "foxmail.com":
                return new Server("smtp.qq.com", 465, EmailPrefs.SEC_SSL);
            case "gmail.com":
                return new Server("smtp.gmail.com", 465, EmailPrefs.SEC_SSL);
            case "sina.com":
            case "sina.cn":
                return new Server("smtp.sina.com", 465, EmailPrefs.SEC_SSL);
            case "sohu.com":
                return new Server("smtp.sohu.com", 465, EmailPrefs.SEC_SSL);
            default:
                return null;
        }
    }

    /** 按域名返回 IMAP 预设；未知邮箱返回 null。 */
    public static Server imap(String email) {
        String d = domainOf(email);
        switch (d) {
            case "163.com":
                return new Server("imap.163.com", 993, EmailPrefs.SEC_SSL);
            case "126.com":
                return new Server("imap.126.com", 993, EmailPrefs.SEC_SSL);
            case "qq.com":
            case "foxmail.com":
                return new Server("imap.qq.com", 993, EmailPrefs.SEC_SSL);
            case "gmail.com":
                return new Server("imap.gmail.com", 993, EmailPrefs.SEC_SSL);
            case "sina.com":
            case "sina.cn":
                return new Server("imap.sina.com", 993, EmailPrefs.SEC_SSL);
            case "sohu.com":
                return new Server("imap.sohu.com", 993, EmailPrefs.SEC_SSL);
            default:
                return null;
        }
    }
}
