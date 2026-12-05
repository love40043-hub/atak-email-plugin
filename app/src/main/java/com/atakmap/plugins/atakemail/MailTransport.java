package com.atakmap.plugins.atakemail;

import android.text.TextUtils;
import android.util.Log;

import javax.mail.Address;
import javax.mail.Authenticator;
import javax.mail.Folder;
import javax.mail.Message;
import javax.mail.Multipart;
import javax.mail.Part;
import javax.mail.PasswordAuthentication;
import javax.mail.Session;
import javax.mail.Store;
import javax.mail.Transport;
import javax.mail.UIDFolder;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeBodyPart;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;
import javax.mail.internet.MimeUtility;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * 邮件收发传输层（JavaMail / javax.mail）。
 *
 * <p>所有方法都涉及网络 IO，必须从后台线程调用，禁止在主线程执行。SMTP 走本机配置的
 * SSL / STARTTLS；IMAP 按服务器 UID 增量拉取，游标由上层持久化。</p>
 */
public final class MailTransport {

    private static final String TAG = "AtakEmail.Transport";

    /** 最近一次 IMAP 服务器返回的原始邮件数（含被解析跳过的），供状态行诊断。 */
    public static volatile int lastRawCount = 0;
    /** 最近一次打开的文件夹邮件总数（供状态行判断是文件夹真空还是 UID 查询兼容问题）。 */
    public static volatile int lastFolderCount = -1;

    /** 发送结果。 */
    public static final class Result {
        public final boolean ok;
        public final String message;

        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }

        public static Result ok(String msg) {
            return new Result(true, msg);
        }

        public static Result fail(String msg) {
            return new Result(false, msg);
        }
    }

    private MailTransport() {
    }

    // ================================================================== SMTP 发信

    /**
     * 发送一条纯文字邮件。
     *
     * @param msg     出站消息（信封、呼号、正文已填）
     * @param toEmail 收件人邮箱
     */
    public static Result send(MailMessage msg, String toEmail) {
        String host = EmailPrefs.smtpHost();
        int port = EmailPrefs.smtpPort();
        String security = EmailPrefs.smtpSecurity();
        String user = EmailPrefs.myEmail();
        String pass = EmailPrefs.authCode();
        String fromName = EmailPrefs.myName();

        if (TextUtils.isEmpty(host)) {
            return Result.fail("未填写 SMTP 服务器地址");
        }
        if (TextUtils.isEmpty(user)) {
            return Result.fail("未填写本机邮箱地址");
        }
        if (TextUtils.isEmpty(pass)) {
            return Result.fail("未填写授权码");
        }
        if (TextUtils.isEmpty(toEmail)) {
            return Result.fail("收件人邮箱为空");
        }

        try {
            Properties p = new Properties();
            p.put("mail.smtp.host", host.trim());
            p.put("mail.smtp.port", String.valueOf(port));
            p.put("mail.smtp.auth", "true");
            p.put("mail.smtp.connectiontimeout", "10000");
            p.put("mail.smtp.timeout", "15000");
            p.put("mail.smtp.writetimeout", "15000");
            boolean ssl = EmailPrefs.SEC_SSL.equals(security);
            boolean starttls = EmailPrefs.SEC_STARTTLS.equals(security);
            p.put("mail.smtp.ssl.enable", String.valueOf(ssl));
            p.put("mail.smtp.starttls.enable", String.valueOf(starttls));
            if (ssl || starttls) {
                p.put("mail.smtp.ssl.trust", "*");
            }

            Session session = Session.getInstance(p, new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    return new PasswordAuthentication(user, pass);
                }
            });
            session.setDebug(false);

            MimeMessage message = new MimeMessage(session);
            message.setFrom(new InternetAddress(user,
                    TextUtils.isEmpty(fromName) ? "ATAK" : fromName, "UTF-8"));
            message.setRecipient(Message.RecipientType.TO, new InternetAddress(toEmail));

            String call = TextUtils.isEmpty(msg.fromCallsign) ? user : msg.fromCallsign;
            String subject = "[" + call + "] " + truncate(msg.body, 40);
            message.setSubject(MimeUtility.encodeText(subject, "UTF-8", "B"));

            String text = TextUtils.isEmpty(call) ? msg.body : "[" + call + "] " + msg.body;
            message.setText(text, "UTF-8", "plain");

            String envelope = msg.toEnvelopeJson();
            if (!TextUtils.isEmpty(envelope)) {
                message.addHeader(MailMessage.HEADER, envelope);
            }
            message.setSentDate(new Date(msg.ts));
            message.saveChanges();

            Transport.send(message);
            Log.i(TAG, "SMTP sent to " + toEmail);
            return Result.ok("已发送至 " + toEmail);
        } catch (Exception e) {
            Log.w(TAG, "SMTP send failed: " + e.getMessage());
            return Result.fail("发送失败：" + shortMsg(e));
        }
    }

    // ================================================================== IMAP 收信

    /**
     * 增量拉取 {@code lastUid} 之后的新邮件。
     *
     * @param lastUid 上次已处理到的最大 UID（0 表示从头开始）
     * @return 解析出的消息列表（按服务器顺序）；连接 / 解析异常向上抛由上层记日志。
     */
    public static List<MailMessage> pollImap(long lastUid) throws Exception {
        String host = EmailPrefs.imapHost();
        int port = EmailPrefs.imapPort();
        String security = EmailPrefs.imapSecurity();
        String user = EmailPrefs.myEmail();
        String pass = EmailPrefs.authCode();

        List<String> missing = new ArrayList<>();
        if (TextUtils.isEmpty(host)) missing.add("IMAP 主机");
        if (TextUtils.isEmpty(user)) missing.add("邮箱地址");
        if (TextUtils.isEmpty(pass)) missing.add("授权码");
        if (!missing.isEmpty()) {
            throw new IllegalArgumentException("未填写：" + String.join("、", missing));
        }

        Properties p = new Properties();
        boolean ssl = EmailPrefs.SEC_SSL.equals(security);
        boolean starttls = EmailPrefs.SEC_STARTTLS.equals(security);
        p.put("mail.imap.host", host.trim());
        p.put("mail.imap.port", String.valueOf(port));
        p.put("mail.imap.connectiontimeout", "10000");
        p.put("mail.imap.timeout", "15000");
        p.put("mail.imap.ssl.enable", String.valueOf(ssl));
        p.put("mail.imap.starttls.enable", String.valueOf(starttls));
        if (ssl || starttls) {
            p.put("mail.imap.ssl.trust", "*");
        }

        Session session = Session.getInstance(p);
        Store store = session.getStore(ssl ? "imaps" : "imap");
        store.connect(host.trim(), port, user, pass);

        // 163/QQ 等邮箱风控要求登录后先发 IMAP ID 上报客户端标识，
        // 否则进入收件箱时返回 "Unsafe Login"。失败不阻断收信。
        sendImapId(store);

        List<MailMessage> out = new ArrayList<>();
        Folder inbox = null;
        try {
            inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            lastFolderCount = inbox.getMessageCount();
            Message[] msgs;
            UIDFolder uf = inbox instanceof UIDFolder ? (UIDFolder) inbox : null;
            if (uf != null) {
                msgs = uf.getMessagesByUID(lastUid + 1, UIDFolder.MAXUID);
                // 部分邮箱 / android-mail 对 UID 区间查询兼容不佳：首装或重置后 UID 命中为空，
                // 回退全量取最近邮件，由上层按 Message-ID 去重。
                if ((msgs == null || msgs.length == 0) && lastUid <= 0) {
                    msgs = inbox.getMessages();
                }
            } else {
                msgs = inbox.getMessages();
            }
            lastRawCount = msgs == null ? 0 : msgs.length;
            if (msgs == null) {
                return out;
            }
            // 全量回退时只保留最近 HISTORY_LIMIT 封，避免一次灌入全部旧邮件。
            int limit = 20;
            if (msgs.length > limit) {
                Message[] tail = new Message[limit];
                System.arraycopy(msgs, msgs.length - limit, tail, 0, limit);
                msgs = tail;
            }
            for (Message m : msgs) {
                try {
                    long uid = uf == null ? 0L : uf.getUID(m);
                    MailMessage mm = parseMessage(m, uid);
                    if (mm != null) {
                        out.add(mm);
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "skip message: " + t.getMessage());
                }
            }
        } finally {
            if (inbox != null && inbox.isOpen()) {
                try {
                    inbox.close(false);
                } catch (Throwable ignored) {
                }
            }
            try {
                store.close();
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /**
     * 登录后发送 IMAP {@code ID} 命令上报客户端标识。
     *
     * <p>163/QQ 等邮箱在未收到 ID 时把新客户端判为不安全，SELECT/EXAMINE 直接返回
     * "Unsafe Login"。这里通过反射拿到底层 {@code IMAPProtocol} 调用其 {@code id} 方法；
     * 任何反射或协议异常都只记日志，不影响后续收信流程。</p>
     */
    private static void sendImapId(Store store) {
        Object proto = null;
        try {
            Class<?> storeCls = Class.forName("com.sun.mail.imap.IMAPStore");
            if (!storeCls.isInstance(store)) {
                return;
            }
            Method getProto = storeCls.getDeclaredMethod("getFolderStoreProtocol");
            getProto.setAccessible(true);
            proto = getProto.invoke(store);
            if (proto == null) {
                return;
            }
            Map<String, String> id = new HashMap<>();
            id.put("name", "ATAK-Email");
            id.put("version", "0.1.0");
            id.put("vendor", "BG6KYT");
            id.put("contact", userSafe());
            Method idMethod = proto.getClass().getMethod("id", Map.class);
            idMethod.invoke(proto, id);
            Log.i(TAG, "IMAP ID sent");
        } catch (Throwable t) {
            Log.w(TAG, "IMAP ID skipped: " + t.getMessage());
        } finally {
            // 把借走的 store 连接归还连接池；否则后续打开文件夹时库会另建一条
            // 未带 IMAP ID 的新连接，再次被 163 判为 Unsafe Login。
            if (proto != null) {
                releaseStoreProtocol(store, proto);
            }
        }
    }

    /** 反射归还 store 协议连接到连接池。 */
    private static void releaseStoreProtocol(Store store, Object proto) {
        try {
            Class<?> storeCls = Class.forName("com.sun.mail.imap.IMAPStore");
            Class<?> protoCls = Class.forName("com.sun.mail.imap.protocol.IMAPProtocol");
            Method rel = storeCls.getDeclaredMethod("releaseStoreProtocol", protoCls);
            rel.setAccessible(true);
            rel.invoke(store, proto);
        } catch (Throwable t) {
            Log.w(TAG, "release store protocol skipped: " + t.getMessage());
        }
    }

    private static String userSafe() {
        try {
            return EmailPrefs.myEmail();
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 解析单封邮件：优先信封头还原呼号 / id，缺信封则降级纯文本。 */
    private static MailMessage parseMessage(Message m, long uid) throws Exception {
        MailMessage mm = new MailMessage();
        mm.serverUid = uid;
        mm.ts = m.getSentDate() != null ? m.getSentDate().getTime() : System.currentTimeMillis();
        String[] msgIdHdr = m.getHeader("Message-ID");
        mm.messageIdHeader = msgIdHdr != null && msgIdHdr.length > 0 ? msgIdHdr[0] : null;

        Address[] from = m.getFrom();
        String fromEmail = "";
        String personal = "";
        if (from != null && from.length > 0 && from[0] instanceof InternetAddress) {
            InternetAddress ia = (InternetAddress) from[0];
            fromEmail = ia.getAddress() == null ? "" : ia.getAddress().trim();
            personal = ia.getPersonal() == null ? "" : ia.getPersonal().trim();
        }

        String body = textOf(m);
        if (body == null) {
            body = "";
        }
        body = body.trim();

        // 信封头（对端是 ATAK 插件时才存在）
        String[] hdr = m.getHeader(MailMessage.HEADER);
        MailMessage env = null;
        if (hdr != null && hdr.length > 0) {
            env = MailMessage.fromEnvelopeJson(hdr[0]);
        }
        if (env != null) {
            mm.id = env.id;
            mm.fromEmail = TextUtils.isEmpty(env.fromEmail) ? fromEmail : env.fromEmail;
            mm.fromCallsign = TextUtils.isEmpty(env.fromCallsign) ? personal : env.fromCallsign;
            mm.body = TextUtils.isEmpty(env.body) ? body : env.body;
            mm.toEmail = env.toEmail;
            if (mm.ts <= 0) {
                mm.ts = System.currentTimeMillis();
            }
        } else {
            mm.id = mm.messageIdHeader != null && !mm.messageIdHeader.isEmpty()
                    ? mm.messageIdHeader : String.valueOf(uid);
            mm.fromEmail = fromEmail;
            mm.fromCallsign = TextUtils.isEmpty(personal)
                    ? prefixOf(fromEmail) : personal;
            mm.body = stripCallPrefix(body);
        }
        if (TextUtils.isEmpty(mm.body)) {
            return null; // 空消息不入库
        }
        return mm;
    }

    /** 递归提取文本正文，优先 text/plain，退回 text/html 去标签。 */
    private static String textOf(Part part) throws Exception {
        Object content = part.getContent();
        if (content instanceof String) {
            return (String) content;
        }
        if (content instanceof Multipart) {
            Multipart mp = (Multipart) content;
            String htmlFallback = null;
            for (int i = 0; i < mp.getCount(); i++) {
                MimeBodyPart bp = (MimeBodyPart) mp.getBodyPart(i);
                if (bp.isMimeType("text/plain")) {
                    String t = textOf(bp);
                    if (t != null && !t.trim().isEmpty()) {
                        return t;
                    }
                } else if (bp.isMimeType("text/html")) {
                    String h = textOf(bp);
                    if (h != null) {
                        htmlFallback = stripHtml(h);
                    }
                } else if (bp.getContent() instanceof MimeMultipart) {
                    String t = textOf(bp);
                    if (t != null && !t.trim().isEmpty()) {
                        return t;
                    }
                }
            }
            return htmlFallback;
        }
        return null;
    }

    // ------------------------------------------------------------------ 工具

    /** 去掉正文首行的 {@code [呼号] } 前缀（对端带前缀时还原纯正文）。 */
    private static String stripCallPrefix(String body) {
        if (body == null) {
            return "";
        }
        String s = body.trim();
        int nl = s.indexOf('\n');
        String first = nl > 0 ? s.substring(0, nl) : s;
        if (first.startsWith("[") && first.contains("] ")) {
            int close = first.indexOf(']');
            if (nl > 0) {
                return s.substring(nl + 1).trim();
            }
            String after = first.substring(close + 1).trim();
            return after.isEmpty() ? first : after;
        }
        return s;
    }

    private static String stripHtml(String html) {
        if (html == null) {
            return "";
        }
        return html.replaceAll("(?is)<br\\s*/?>", "\n")
                .replaceAll("(?is)<[^>]+>", "")
                .replaceAll("&nbsp;", " ")
                .replaceAll("&amp;", "&")
                .replaceAll("&lt;", "<")
                .replaceAll("&gt;", ">")
                .trim();
    }

    private static String prefixOf(String email) {
        if (email == null) {
            return "";
        }
        int at = email.indexOf('@');
        return at > 0 ? email.substring(0, at) : email;
    }

    private static String truncate(String s, int n) {
        if (s == null) {
            return "";
        }
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.trim().isEmpty()) ? e.getClass().getSimpleName() : m;
    }
}
