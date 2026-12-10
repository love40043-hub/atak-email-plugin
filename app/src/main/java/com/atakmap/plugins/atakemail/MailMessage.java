package com.atakmap.plugins.atakemail;

import org.json.JSONObject;

import java.util.UUID;

/**
 * 一条邮件聊天消息的内部模型。
 *
 * <p>0.2 只传纯文字；坐标（{@code geo}）字段预留到 0.3。信封以 JSON 放在邮件自定义头
 * {@link #HEADER} 里，便于对端 ATAK 还原呼号 / 消息 id；对端不是 ATAK 时，正文首行
 * {@code [呼号] 正文} 仍可读。</p>
 */
public final class MailMessage {

    /** 携带信封 JSON 的自定义邮件头。 */
    public static final String HEADER = "X-Atak-Email";

    /** 信封版本号。 */
    public static final int VERSION = 1;

    /** 消息唯一 id（UUID），出站生成、入站去重用。 */
    public String id;
    /** 发件人邮箱。 */
    public String fromEmail;
    /** 发件人呼号（可读名），可空。 */
    public String fromCallsign;
    /** 收件人邮箱（0.2 单聊，单个地址）。 */
    public String toEmail;
    /** 正文纯文字。 */
    public String body;
    /** 发送 / 接收时间（epoch 毫秒）。 */
    public long ts;

    /** 入站：IMAP 服务器 UID（持久化增量游标用），出站为 -1。 */
    public long serverUid = -1;
    /** 入站：原始 Message-ID 头，辅助去重。 */
    public String messageIdHeader;

    // ---- 坐标（0.3）。hasGeo=false 表示无位置：不编造、不填 0,0。
    /** 是否携带有效坐标。 */
    public boolean hasGeo = false;
    public double lat;
    public double lon;
    public double hae;
    public double ce;
    public double le;
    /** 位置来源：gnss / last_known。 */
    public String geoSrc;
    /** 位置采样时间（epoch 毫秒）。 */
    public long geoTs;
    /** 位置距发送时刻的秒数，0 表示实时。 */
    public int geoAge;

    public MailMessage() {
    }

    /** 构造一条出站消息，自动生成 id 与时间戳。 */
    public static MailMessage outbound(String fromEmail, String fromCallsign,
                                      String toEmail, String body) {
        MailMessage m = new MailMessage();
        m.id = UUID.randomUUID().toString();
        m.fromEmail = fromEmail == null ? "" : fromEmail.trim();
        m.fromCallsign = fromCallsign == null ? "" : fromCallsign.trim();
        m.toEmail = toEmail == null ? "" : toEmail.trim();
        m.body = body == null ? "" : body.trim();
        m.ts = System.currentTimeMillis();
        return m;
    }

    // ------------------------------------------------------------------ 信封 JSON

    /** 序列化成信封 JSON（写入邮件头）。 */
    public String toEnvelopeJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("v", VERSION);
            o.put("id", id);
            o.put("from", fromEmail);
            o.put("callsign", fromCallsign == null ? "" : fromCallsign);
            o.put("to", toEmail);
            o.put("type", "chat");
            o.put("ts", ts);
            o.put("body", body == null ? "" : body);
            if (hasGeo) {
                JSONObject g = new JSONObject();
                g.put("lat", lat);
                g.put("lon", lon);
                g.put("hae", hae);
                g.put("ce", ce);
                g.put("le", le);
                g.put("src", geoSrc == null ? "gnss" : geoSrc);
                g.put("ts", geoTs);
                g.put("age", geoAge);
                o.put("geo", g);
            }
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    /** 从信封 JSON 解析；解析失败返回 {@code null}。 */
    public static MailMessage fromEnvelopeJson(String json) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        try {
            JSONObject o = new JSONObject(json);
            MailMessage m = new MailMessage();
            m.id = o.optString("id", UUID.randomUUID().toString());
            m.fromEmail = o.optString("from", "");
            m.fromCallsign = o.optString("callsign", "");
            m.toEmail = o.optString("to", "");
            m.body = o.optString("body", "");
            m.ts = o.optLong("ts", System.currentTimeMillis());
            JSONObject g = o.optJSONObject("geo");
            if (g != null) {
                double glat = g.optDouble("lat", Double.NaN);
                double glon = g.optDouble("lon", Double.NaN);
                if (Double.isFinite(glat) && Double.isFinite(glon)
                        && Math.abs(glat) > 1e-6 && Math.abs(glon) > 1e-6
                        && glat >= -90 && glat <= 90 && glon >= -180 && glon <= 180) {
                    m.hasGeo = true;
                    m.lat = glat;
                    m.lon = glon;
                    m.hae = g.optDouble("hae", 0d);
                    m.ce = g.optDouble("ce", 8d);
                    m.le = g.optDouble("le", 12d);
                    m.geoSrc = g.optString("src", "gnss");
                    m.geoTs = g.optLong("ts", m.ts);
                    m.geoAge = g.optInt("age", 0);
                }
            }
            return m;
        } catch (Exception e) {
            return null;
        }
    }

    /** 正文展示用：带呼号前缀的首行（对端非 ATAK 时可读）。 */
    public String displayBody() {
        if (fromCallsign != null && !fromCallsign.isEmpty()) {
            return "[" + fromCallsign + "] " + body;
        }
        return body == null ? "" : body;
    }
}
