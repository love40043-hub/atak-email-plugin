package com.atakmap.plugins.atakemail;

import android.util.Base64;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Writer;
import java.io.OutputStreamWriter;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 连通性自检：直接跑一遍 SMTP / IMAP 的握手与认证，不依赖 JavaMail。
 *
 * <p>0.1 只需要回答一个问题：这台设备用这组参数能不能登上邮件服务器。
 * 自己实现协议比引入 JavaMail 更轻，也便于把"连接不通"和"认证失败"分开报给用户。</p>
 */
public final class MailProbe {

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 10_000;

    public static final class Result {
        public final boolean ok;
        public final String message;

        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }

        static Result ok(String msg) {
            return new Result(true, msg);
        }

        static Result fail(String msg) {
            return new Result(false, msg);
        }
    }

    private MailProbe() {
    }

    // ================================================================== SMTP

    public static Result testSmtp(String host, int port, String security,
                                  String user, String pass) {
        if (isBlank(host)) {
            return Result.fail("未填写 SMTP 服务器地址");
        }
        if (isBlank(user)) {
            return Result.fail("未填写邮箱地址");
        }
        if (isBlank(pass)) {
            return Result.fail("未填写授权码");
        }

        Socket socket = null;
        try {
            boolean ssl = EmailPrefs.SEC_SSL.equals(security);
            socket = openPlain(host, port);
            BufferedReader in;
            Writer out;

            if (ssl) {
                socket = upgrade(socket, host, port);
                in = reader(socket);
                out = writer(socket);
                String greeting = readSmtpReply(in);
                if (!greeting.startsWith("220")) {
                    return Result.fail("服务器未返回 220 欢迎语：" + brief(greeting));
                }
            } else {
                in = reader(socket);
                out = writer(socket);
                String greeting = readSmtpReply(in);
                if (!greeting.startsWith("220")) {
                    return Result.fail("服务器未返回 220 欢迎语：" + brief(greeting));
                }
                if (EmailPrefs.SEC_STARTTLS.equals(security)) {
                    send(out, "EHLO atak-email-plugin");
                    String ehlo = readSmtpReply(in);
                    if (!ehlo.startsWith("250")) {
                        return Result.fail("EHLO 失败：" + brief(ehlo));
                    }
                    send(out, "STARTTLS");
                    String st = readSmtpReply(in);
                    if (!st.startsWith("220")) {
                        return Result.fail("服务器不支持 STARTTLS：" + brief(st));
                    }
                    socket = upgrade(socket, host, port);
                    in = reader(socket);
                    out = writer(socket);
                }
            }

            send(out, "EHLO atak-email-plugin");
            String ehlo2 = readSmtpReply(in);
            if (!ehlo2.startsWith("250")) {
                return Result.fail("EHLO 失败：" + brief(ehlo2));
            }

            send(out, "AUTH LOGIN");
            String auth = readSmtpReply(in);
            if (!auth.startsWith("334")) {
                return Result.fail("服务器不支持 AUTH LOGIN：" + brief(auth));
            }
            send(out, b64(user));
            String u = readSmtpReply(in);
            if (!u.startsWith("334")) {
                return Result.fail("用户名阶段被拒绝：" + brief(u));
            }
            send(out, b64(pass));
            String p = readSmtpReply(in);
            if (p.startsWith("235")) {
                safeSend(out, "QUIT");
                return Result.ok("SMTP 认证成功");
            }
            if (p.startsWith("535") || p.startsWith("534") || p.startsWith("530")) {
                return Result.fail("认证失败，检查邮箱地址与授权码：" + brief(p));
            }
            return Result.fail("认证未通过：" + brief(p));

        } catch (UnknownHostException e) {
            return Result.fail("域名解析失败，检查服务器地址");
        } catch (ConnectException e) {
            return Result.fail("连接被拒绝，检查端口与网络");
        } catch (SocketTimeoutException e) {
            return Result.fail("连接超时，检查网络或端口");
        } catch (SSLException e) {
            return Result.fail("TLS 握手失败：" + shortMsg(e));
        } catch (IOException e) {
            return Result.fail("网络错误：" + shortMsg(e));
        } catch (Exception e) {
            return Result.fail("异常：" + shortMsg(e));
        } finally {
            close(socket);
        }
    }

    // ================================================================== IMAP

    public static Result testImap(String host, int port, String security,
                                  String user, String pass) {
        if (isBlank(host)) {
            return Result.fail("未填写 IMAP 服务器地址");
        }
        if (isBlank(user)) {
            return Result.fail("未填写邮箱地址");
        }
        if (isBlank(pass)) {
            return Result.fail("未填写授权码");
        }

        Socket socket = null;
        try {
            boolean ssl = EmailPrefs.SEC_SSL.equals(security);
            boolean starttls = EmailPrefs.SEC_STARTTLS.equals(security);
            socket = openPlain(host, port);
            BufferedReader in;
            Writer out;
            String greet;

            if (ssl) {
                // IMAPS：TCP 直连后必须先完成 TLS 握手，握手完成服务器才发 * OK；
                // 握手前在明文通道 readLine 会一直阻塞到读超时（被误报成“连接超时”）。
                socket = upgrade(socket, host, port);
                in = reader(socket);
                out = writer(socket);
                greet = readLine(in);
            } else {
                // 明文 / STARTTLS：先读明文 banner，必要时再升级。
                in = reader(socket);
                out = writer(socket);
                greet = readLine(in);
                if (starttls) {
                    send(out, "a0 STARTTLS");
                    String st = readUntilTag(in, "a0");
                    if (!st.startsWith("a0 OK")) {
                        return Result.fail("服务器不支持 STARTTLS：" + brief(st));
                    }
                    socket = upgrade(socket, host, port);
                    in = reader(socket);
                    out = writer(socket);
                    greet = readLine(in);
                }
            }

            if (greet == null || !greet.toUpperCase(Locale.US).startsWith("* OK")) {
                return Result.fail("服务器未返回 * OK：" + brief(greet));
            }

            send(out, "a1 LOGIN " + quote(user) + " " + quote(pass));
            String res = readUntilTag(in, "a1");
            safeSend(out, "a2 LOGOUT");

            if (res.startsWith("a1 OK")) {
                return Result.ok("IMAP 登录成功");
            }
            if (res.startsWith("a1 NO") || res.startsWith("a1 BAD")) {
                return Result.fail("登录失败，检查邮箱地址与授权码：" + brief(res));
            }
            return Result.fail("登录未通过：" + brief(res));

        } catch (UnknownHostException e) {
            return Result.fail("域名解析失败，检查服务器地址");
        } catch (ConnectException e) {
            return Result.fail("连接被拒绝，检查端口与网络");
        } catch (SocketTimeoutException e) {
            return Result.fail("连接超时，检查网络或端口");
        } catch (SSLException e) {
            return Result.fail("TLS 握手失败：" + shortMsg(e));
        } catch (IOException e) {
            return Result.fail("网络错误：" + shortMsg(e));
        } catch (Exception e) {
            return Result.fail("异常：" + shortMsg(e));
        } finally {
            close(socket);
        }
    }

    // ================================================================== 底层

    private static Socket openPlain(String host, int port) throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host.trim(), port), CONNECT_TIMEOUT_MS);
        s.setSoTimeout(READ_TIMEOUT_MS);
        return s;
    }

    private static Socket upgrade(Socket plain, String host, int port) throws IOException {
        SSLSocketFactory f = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket ssl = (SSLSocket) f.createSocket(plain, host.trim(), port, true);
        ssl.setSoTimeout(READ_TIMEOUT_MS);
        ssl.startHandshake();
        return ssl;
    }

    private static BufferedReader reader(Socket s) throws IOException {
        return new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
    }

    private static Writer writer(Socket s) throws IOException {
        return new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8);
    }

    private static void send(Writer out, String line) throws IOException {
        out.write(line + "\r\n");
        out.flush();
    }

    private static void safeSend(Writer out, String line) {
        try {
            send(out, line);
        } catch (Exception ignored) {
        }
    }

    private static String readLine(BufferedReader in) throws IOException {
        return in.readLine();
    }

    /** 读完一个 SMTP 多行回复，返回第一行（含状态码）。 */
    private static String readSmtpReply(BufferedReader in) throws IOException {
        String first = in.readLine();
        if (first == null) {
            return "";
        }
        StringBuilder all = new StringBuilder(first);
        while (first.length() >= 4 && first.charAt(3) == '-') {
            String next = in.readLine();
            if (next == null) {
                break;
            }
            all.append('\n').append(next);
            if (next.length() >= 4 && next.charAt(3) == ' ') {
                break;
            }
            first = next;
        }
        return first;
    }

    /** 读完直到出现以 tag 开头的结束行，返回那一行。 */
    private static String readUntilTag(BufferedReader in, String tag) throws IOException {
        String tagPrefix = tag + " ";
        int guard = 0;
        while (guard++ < 500) {
            String line = in.readLine();
            if (line == null) {
                return "";
            }
            if (line.startsWith(tagPrefix)) {
                return line;
            }
        }
        return "";
    }

    private static String quote(String v) {
        return "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String b64(String v) {
        return Base64.encodeToString(v.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static String brief(String s) {
        if (s == null) {
            return "(空响应)";
        }
        String one = s.replace('\n', ' ').trim();
        return one.length() > 120 ? one.substring(0, 120) + "…" : one;
    }

    private static String shortMsg(Exception e) {
        String m = e.getMessage();
        return (m == null || m.trim().isEmpty()) ? e.getClass().getSimpleName() : m;
    }

    private static boolean isBlank(String s) {
        return s == null || s.trim().isEmpty();
    }

    private static void close(Socket s) {
        if (s != null) {
            try {
                s.close();
            } catch (Exception ignored) {
            }
        }
    }
}