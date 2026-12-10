package com.atakmap.plugins.atakemail;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 邮件地址簿：ATAK 联系人 uid ↔ 邮箱地址的映射。
 *
 * <p>不使用 contact 自带的 email 字段。那个字段是 CoT 属性 {@code emailAddress}，
 * 只能读（{@code CotMapComponent} 的 emailViewReceiver 读出来构造 EmailConnector），
 * 没有写入口，而且联系人若来自 TAK Server，每次 CoT 更新都会覆盖用户手填的值。
 * 因此地址簿由插件自己维护。</p>
 */
public final class AddressBook {

    public static final String SOURCE_ATAK = "atak";
    public static final String SOURCE_MANUAL = "manual";
    /** 收到陌生发件人邮件自动建档：仅作会话/回复映射，不挂常驻联系人列表。 */
    public static final String SOURCE_AUTO = "auto";

    private static final String KEY = "address_book";

    public static final class Entry {
        public String uid;
        public String email;
        public String callsign;
        public String source;

        public Entry(String uid, String email, String callsign, String source) {
            this.uid = uid;
            this.email = email;
            this.callsign = callsign;
            this.source = source;
        }

        public boolean isManual() {
            return SOURCE_MANUAL.equals(source);
        }

        /** 常驻联系人列表：手动添加或原生同步的对端；auto 临时映射不进列表。 */
        public boolean isPinned() {
            return !SOURCE_AUTO.equals(source);
        }
    }

    private AddressBook() {
    }

    // ------------------------------------------------------------------ 读写

    public static List<Entry> load() {
        List<Entry> out = new ArrayList<>();
        if (EmailPrefs.inst() == null) {
            return out;
        }
        String raw = EmailPrefs.inst().getString(KEY, "");
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.getJSONObject(i);
                String email = o.optString("email", "").trim();
                if (email.isEmpty()) {
                    continue;
                }
                out.add(new Entry(
                        o.optString("uid", syntheticUid(email)),
                        email,
                        o.optString("callsign", ""),
                        o.optString("source", SOURCE_MANUAL)));
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    public static void save(List<Entry> list) {
        if (EmailPrefs.inst() == null) {
            return;
        }
        JSONArray arr = new JSONArray();
        for (Entry e : list) {
            try {
                JSONObject o = new JSONObject();
                o.put("uid", e.uid);
                o.put("email", e.email);
                o.put("callsign", e.callsign == null ? "" : e.callsign);
                o.put("source", e.source);
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        EmailPrefs.inst().edit().putString(KEY, arr.toString()).apply();
    }

    /** 按邮箱或 uid 覆盖写入一条。 */
    public static void upsert(Entry entry) {
        if (entry == null || entry.email == null || entry.email.trim().isEmpty()) {
            return;
        }
        String email = entry.email.trim();
        entry.email = email;
        List<Entry> list = load();
        boolean replaced = false;
        for (int i = 0; i < list.size(); i++) {
            Entry e = list.get(i);
            if (e.uid.equals(entry.uid) || e.email.equalsIgnoreCase(email)) {
                list.set(i, entry);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            list.add(entry);
        }
        save(list);
    }

    public static void remove(String uid) {
        List<Entry> list = load();
        List<Entry> keep = new ArrayList<>();
        for (Entry e : list) {
            if (!e.uid.equals(uid)) {
                keep.add(e);
            }
        }
        save(keep);
    }

    public static Entry findByEmail(String email) {
        if (email == null) {
            return null;
        }
        String needle = email.trim().toLowerCase(Locale.US);
        for (Entry e : load()) {
            if (e.email.toLowerCase(Locale.US).equals(needle)) {
                return e;
            }
        }
        return null;
    }

    public static Entry findByUid(String uid) {
        if (uid == null) {
            return null;
        }
        for (Entry e : load()) {
            if (uid.equals(e.uid)) {
                return e;
            }
        }
        return null;
    }

    /** 取邮箱 @ 前的前缀，作为缺省呼号。 */
    public static String prefixOf(String email) {
        if (email == null) {
            return "";
        }
        int at = email.indexOf('@');
        return at > 0 ? email.substring(0, at) : email;
    }

    /** 给没有 ATAK 联系人的邮箱生成稳定 uid，保证会话不因重启而分身。 */
    public static String syntheticUid(String email) {
        String norm = email == null ? "" : email.trim().toLowerCase(Locale.US);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(norm.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder("mail-");
            for (int i = 0; i < 8; i++) {
                sb.append(String.format(Locale.US, "%02x", d[i]));
            }
            return sb.toString();
        } catch (Exception e) {
            return "mail-" + Math.abs(norm.hashCode());
        }
    }

    /** 清洗呼号：去首尾空白与成对包裹的双引号。 */
    public static String normalizeCall(String s) {
        if (s == null) {
            return "";
        }
        String v = s.trim();
        while (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1).trim();
        }
        return v;
    }
}