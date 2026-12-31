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
import java.util.Locale;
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

    /** 扫描候选时的硬保护上限，避免全量回退一次灌入整个收件箱。 */
    private static final int SCAN_CAP = 100;
    /** 天数模式下结果封数硬上限。 */
    private static final int RESULT_CAP = 100;
    private static final long DAY_MS = 86_400_000L;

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

            StringBuilder bodyText = new StringBuilder();
            bodyText.append(TextUtils.isEmpty(call) ? msg.body : "[" + call + "] " + msg.body);
            if (msg.hasGeo && EmailPrefs.showGeoInBody()) {
                bodyText.append("\n\n位置: ").append(latLabel(msg.lat)).append(", ")
                        .append(lonLabel(msg.lon)).append("（WGS84）");
            }
            message.setText(bodyText.toString(), "UTF-8", "plain");

            String envelope = msg.toEnvelopeJson();
            if (!TextUtils.isEmpty(envelope)) {
                // 信封 JSON 含中文（呼号/正文），按 RFC2047 encoded-word 编码后再写头；
                // 否则对端 JavaMail getHeader 会按 latin1 把裸 UTF-8 字节读坏。
                message.addHeader(MailMessage.HEADER, MimeUtility.encodeText(envelope, "UTF-8", "B"));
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
            UIDFolder uf = inbox instanceof UIDFolder ? (UIDFolder) inbox : null;
            List<Message> picked = new ArrayList<>();
            // 优先按 UID 增量拉取；部分邮箱（如 QQ 自研 XMIMAP）拒绝 UID FETCH 的区间参数，
            // 抛 BAD/CLIENTBUG 时回退按消息序号全量取最近邮件，由上层按 Message-ID 去重。
            if (uf != null) {
                try {
                    Message[] byUid = uf.getMessagesByUID(lastUid + 1, UIDFolder.MAXUID);
                    if (byUid != null) {
                        for (Message m : byUid) {
                            picked.add(m);
                        }
                    }
                } catch (Throwable uidEx) {
                    Log.w(TAG, "UID 增量查询被拒，回退全量序号拉取: " + uidEx.getMessage());
                }
            }
            if (picked.isEmpty()) {
                Message[] all = inbox.getMessages();
                if (all != null) {
                    for (Message m : all) {
                        picked.add(m);
                    }
                }
            }
            lastRawCount = picked.size();
            picked = applyFetchPolicy(picked);
            for (Message m : picked) {
                try {
                    long uid = 0L;
                    try {
                        if (uf != null) {
                            uid = uf.getUID(m);
                        }
                    } catch (Throwable ignored) {
                    }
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
     * 仅对齐游标：返回收件箱当前最大 UID，不拉取正文、不解析内容。
     * 用于自动收信首装时跳过历史邮件；失败抛异常由上层记日志，返回 -1。
     */
    public static long currentMaxUid() throws Exception {
        String host = EmailPrefs.imapHost();
        int port = EmailPrefs.imapPort();
        String security = EmailPrefs.imapSecurity();
        String user = EmailPrefs.myEmail();
        String pass = EmailPrefs.authCode();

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
        sendImapId(store);

        Folder inbox = null;
        try {
            inbox = store.getFolder("INBOX");
            inbox.open(Folder.READ_ONLY);
            int n = inbox.getMessageCount();
            lastFolderCount = n;
            if (n <= 0) {
                return 0L;
            }
            UIDFolder uf = inbox instanceof UIDFolder ? (UIDFolder) inbox : null;
            if (uf == null) {
                return 0L;
            }
            return uf.getUID(inbox.getMessage(n));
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
    }

    /**
     * 按当前配置的拉取策略裁剪候选邮件。候选顺序假定为旧→新（IMAP 序号 / UID 升序）。
     *
     * <p>count：保留最近 N 封；days：保留发送时间在最近 N 天内的邮件，无日期的保守保留。</p>
     */
    private static List<Message> applyFetchPolicy(List<Message> picked) {
        if (picked == null || picked.isEmpty()) {
            return new ArrayList<>();
        }
        // 先做扫描硬上限，只看最近 SCAN_CAP 封。
        List<Message> scan = picked;
        if (scan.size() > SCAN_CAP) {
            scan = new ArrayList<>(scan.subList(scan.size() - SCAN_CAP, scan.size()));
        }
        if (EmailPrefs.FETCH_MODE_DAYS.equals(EmailPrefs.fetchMode())) {
            long cutoff = System.currentTimeMillis() - EmailPrefs.fetchDays() * DAY_MS;
            List<Message> kept = new ArrayList<>();
            for (Message m : scan) {
                Date d = null;
                try {
                    d = m.getSentDate();
                } catch (Throwable ignored) {
                }
                if (d == null || d.getTime() >= cutoff) {
                    kept.add(m);
                }
            }
            if (kept.size() > RESULT_CAP) {
                kept = new ArrayList<>(kept.subList(kept.size() - RESULT_CAP, kept.size()));
            }
            return kept;
        }
        int n = EmailPrefs.fetchCount();
        if (scan.size() > n) {
            scan = new ArrayList<>(scan.subList(scan.size() - n, scan.size()));
        }
        return scan;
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
            id.put("vendor", "ATAK-Email");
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
        Log.i(TAG, "parsed from=" + fromEmail + " bodyLen=" + body.length());

        // 信封头（对端是 ATAK 插件时才存在）
        String[] hdr = m.getHeader(MailMessage.HEADER);
        MailMessage env = null;
        if (hdr != null && hdr.length > 0) {
            String rawEnv = hdr[0];
            try {
                rawEnv = MimeUtility.decodeText(rawEnv);
            } catch (Throwable ignored) {
            }
            env = MailMessage.fromEnvelopeJson(rawEnv);
        }
        if (env != null) {
            mm.id = env.id;
            mm.fromEmail = TextUtils.isEmpty(env.fromEmail) ? fromEmail : env.fromEmail;
            mm.fromCallsign = TextUtils.isEmpty(env.fromCallsign) ? personal : env.fromCallsign;
            mm.toEmail = env.toEmail;
            mm.hasGeo = env.hasGeo;
            mm.lat = env.lat;
            mm.lon = env.lon;
            mm.hae = env.hae;
            mm.ce = env.ce;
            mm.le = env.le;
            mm.geoSrc = env.geoSrc;
            mm.geoTs = env.geoTs;
            mm.geoAge = env.geoAge;
            // 正文优先取信封内的纯文字（不带呼号前缀/地图链接）；信封缺失或损坏时回退清洗邮件正文。
            String cleanedBody = stripCallPrefix(cleanReplyBody(body));
            String base = !TextUtils.isEmpty(env.body) ? env.body.trim() : cleanedBody;
            mm.body = appendGeoLine(base, mm);
            if (mm.ts <= 0) {
                mm.ts = System.currentTimeMillis();
            }
        } else {
            mm.id = mm.messageIdHeader != null && !mm.messageIdHeader.isEmpty()
                    ? mm.messageIdHeader : String.valueOf(uid);
            mm.fromEmail = fromEmail;
            mm.fromCallsign = TextUtils.isEmpty(personal)
                    ? prefixOf(fromEmail) : personal;
            mm.body = stripCallPrefix(cleanReplyBody(body));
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
            return repairUtf8((String) content);
        }
        if (content instanceof Multipart) {
            Multipart mp = (Multipart) content;
            String htmlFallback = null;
            for (int i = 0; i < mp.getCount(); i++) {
                MimeBodyPart bp = (MimeBodyPart) mp.getBodyPart(i);
                if (bp.isMimeType("text/plain")) {
                    String t = textOf(bp);
                    if (t != null && !t.trim().isEmpty()) {
                        return repairUtf8(t);
                    }
                } else if (bp.isMimeType("text/html")) {
                    String h = textOf(bp);
                    if (h != null) {
                        htmlFallback = repairUtf8(stripHtml(h));
                    }
                } else if (bp.getContent() instanceof MimeMultipart) {
                    String t = textOf(bp);
                    if (t != null && !t.trim().isEmpty()) {
                        return repairUtf8(t);
                    }
                }
            }
            return htmlFallback;
        }
        return null;
    }

    // ------------------------------------------------------------------ 工具

    /**
     * 清洗邮件客户端网页 / APP 回复带来的引用块、签名与残留 HTML 实体，只保留对端新写正文。
     *
     * <p>普通邮件正文常为：新正文 → 签名（名字 + 邮箱）→ 「原始邮件」/「On ... wrote:」引用块。
     * 引用块整段丢弃；末尾紧邻的「名字 + 邮箱」签名两行丢弃；解码 plain 路径残留的
     * {@code &nbsp; &gt; &lt;} 等实体；折叠多余空行。插件对插件直发的正文走信封头，不经过这里。</p>
     */
    private static String cleanReplyBody(String body) {
        if (body == null) {
            return "";
        }
        String decoded = decodeEntities(body);
        String[] raw = decoded.replace("\r\n", "\n").replace("\r", "\n").split("\n", -1);

        int cut = raw.length;
        for (int i = 0; i < raw.length; i++) {
            if (isQuoteStart(raw[i].trim())) {
                cut = i;
                break;
            }
        }

        List<String> lines = new ArrayList<>();
        for (int i = 0; i < cut; i++) {
            lines.add(raw[i].replaceAll("\\s+$", ""));
        }

        // 去掉尾部空行后，识别紧邻的「名字 + 邮箱」签名两行。
        while (!lines.isEmpty() && lines.get(lines.size() - 1).trim().isEmpty()) {
            lines.remove(lines.size() - 1);
        }
        if (lines.size() >= 2 && isEmail(lines.get(lines.size() - 1).trim())) {
            String prev = lines.get(lines.size() - 2).trim();
            if (!prev.isEmpty() && !isEmail(prev) && !prev.endsWith("：") && !prev.endsWith(":")) {
                lines.remove(lines.size() - 1);
                lines.remove(lines.size() - 1);
            }
        }

        StringBuilder sb = new StringBuilder();
        boolean prevBlank = false;
        for (String l : lines) {
            boolean blank = l.trim().isEmpty();
            if (blank && prevBlank) {
                continue;
            }
            sb.append(l).append("\n");
            prevBlank = blank;
        }
        return sb.toString().trim();
    }

    /** 解码常见 HTML 实体；{@code &amp;} 最后替换，避免二次解码。 */
    private static String decodeEntities(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&nbsp;", " ")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'")
                .replace("&amp;", "&");
    }

    /** 判断一行是否为邮件引用块起点。 */
    private static boolean isQuoteStart(String t) {
        if (t == null || t.isEmpty()) {
            return false;
        }
        if (t.equals("原始邮件")) {
            return true;
        }
        if (t.startsWith(">")) {
            return true;
        }
        if (t.contains("写道：") || t.contains("写道:")) {
            return true;
        }
        if (t.matches("(?i).*wrote:.*")) {
            return true;
        }
        return t.contains("原始邮件") && t.matches(".*-{2,}.*");
    }

    private static boolean isEmail(String s) {
        return s != null && s.matches("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    }

    /** 去掉正文首行的 {@code [呼号] } 前缀，保留首行剩余正文与后续行。 */
    private static String stripCallPrefix(String body) {
        if (body == null) {
            return "";
        }
        String s = body.trim();
        int nl = s.indexOf('\n');
        String first = nl > 0 ? s.substring(0, nl) : s;
        if (first.startsWith("[") && first.contains("] ")) {
            int close = first.indexOf(']');
            String after = first.substring(close + 1).trim();
            String rest = nl > 0 ? s.substring(nl + 1).trim() : "";
            if (after.isEmpty()) {
                return rest;
            }
            return rest.isEmpty() ? after : after + "\n" + rest;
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

    /** 纬度标注：度分秒 + N/S。 */
    private static String latLabel(double v) {
        return dms(v, 'N', 'S');
    }

    /** 经度标注：度分秒 + E/W。 */
    private static String lonLabel(double v) {
        return dms(v, 'E', 'W');
    }

    /** 十进制度 → 度°分′秒″ 方位字母；秒保留两位小数，60 秒/分边界进位。 */
    private static String dms(double v, char pos, char neg) {
        double abs = Math.abs(v);
        int d = (int) Math.floor(abs);
        double mFull = (abs - d) * 60.0;
        int m = (int) Math.floor(mFull);
        double s = (mFull - m) * 60.0;
        if (s >= 59.995) {
            s = 0;
            m++;
            if (m >= 60) {
                m = 0;
                d++;
            }
        }
        String ss = String.format(Locale.US, "%05.2f", s);
        return d + "°" + String.format(Locale.US, "%02d", m) + "′"
                + ss + "″ " + (v >= 0 ? pos : neg);
    }

    /** 在纯文字正文后按开关追加 DMS 坐标行；不带地图链接。 */
    private static String appendGeoLine(String body, MailMessage mm) {
        if (mm.hasGeo && EmailPrefs.showGeoInBody()) {
            String geo = "位置: " + latLabel(mm.lat) + ", " + lonLabel(mm.lon) + "（WGS84）";
            if (TextUtils.isEmpty(body)) {
                return geo;
            }
            return body + "\n\n" + geo;
        }
        return body;
    }

    /** 统计 CJK 统一汉字个数。 */
    private static int countCjk(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                n++;
            }
        }
        return n;
    }

    /**
     * 修复 UTF-8 字节被邮件客户端按 ISO-8859-1 误解码产生的乱码。
     * 已含正常中文则不处理；出现典型高位拉丁字符时回退按 ISO-8859-1 取字节再以 UTF-8
     * 解码，重解码后 CJK 汉字数变多才采用，否则保留原文。
     */
    private static String repairUtf8(String s) {
        if (s == null || s.isEmpty() || countCjk(s) > 0) {
            return s;
        }
        boolean mojibake = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0xC0 && c <= 0xFF) {
                mojibake = true;
                break;
            }
        }
        if (!mojibake) {
            return s;
        }
        try {
            byte[] b = s.getBytes("ISO-8859-1");
            String repaired = new String(b, "UTF-8");
            if (countCjk(repaired) > countCjk(s)) {
                return repaired;
            }
        } catch (Throwable ignored) {
        }
        return s;
    }
}
