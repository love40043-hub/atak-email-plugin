package com.atakmap.plugins.atakemail;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;

import com.atakmap.android.chat.ChatDatabase;
import com.atakmap.android.chat.ChatManagerMapComponent;
import com.atakmap.android.chat.GeoChatConnector;
import com.atakmap.android.contact.Contact;
import com.atakmap.android.contact.ContactConnectorManager;
import com.atakmap.android.contact.Connector;
import com.atakmap.android.contact.Contacts;
import com.atakmap.android.contact.GroupContact;
import com.atakmap.android.contact.IndividualContact;
import com.atakmap.android.contact.PluginConnector;
import com.atakmap.android.cot.CotMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapItem;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.maps.Marker;
import com.atakmap.android.util.IconUtilities;
import com.atakmap.coremap.maps.assets.Icon;
import com.atakmap.comms.CotDispatcher;
import com.atakmap.comms.NetConnectString;
import com.atakmap.coremap.cot.event.CotDetail;
import com.atakmap.coremap.cot.event.CotEvent;
import com.atakmap.coremap.cot.event.CotPoint;
import com.atakmap.coremap.maps.coords.GeoPoint;
import com.atakmap.coremap.maps.time.CoordinatedTime;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 邮件 ↔ ATAK 原生会话桥（0.2 纯文字）。
 *
 * <p>两条链路：</p>
 * <ul>
 *   <li>出站：原生会话里发给「邮件联系人」的消息 → {@link PluginConnector} 广播接管
 *       → SMTP 发到对方邮箱。</li>
 *   <li>入站：IMAP 轮询拉到新邮件 → 还原联系人 → 构造 {@code b-t-f} GeoChat CoT 注入
 *       内部分发器，兜底写聊天库，落进原生单聊会话。</li>
 * </ul>
 *
 * <p>网络 IO 全部走单线程后台执行器；ATAK 联系人 / 会话操作回主线程。总开关关闭时
 * 必须摘掉联系人上的 {@link PluginConnector}——否则 ATAK 会跳过网络投递、消息被插件
 * 接管后又不发，直接丢失。</p>
 */
public final class EmailChatBridge {

    private static final String TAG = "AtakEmail.Bridge";

    /** 插件连接器的广播 Action（即 connectionString）。 */
    public static final String CONNECTOR_ACTION = "com.atakmap.plugins.atakemail.CHAT";

    /** 「邮件联系人」分组 uid（固定，重启后靠它认回自己的组）。 */
    private static final String GROUP_UID = "atakemail.contacts";
    private static final String GROUP_NAME = "邮件联系人";

    private static final String PREF_LAST_UID = "imap_last_uid";

    /** 默认轮询间隔（秒）：设置为 0 时用这个值。 */
    private static final int DEFAULT_POLL_SECONDS = 12;
    private static final int MAX_DEDUP = 500;
    /** 首装 / 游标重置时，桥接层兜底硬上限封数（传输层已按拉取策略裁剪）。 */
    private static final int HARD_CAP = 200;

    /**
     * 占位回环端口：GeoChat 连接器指向这里，仅用于让 ATAK 把联系人识别为
     * 「可聊天对象」并在点击时打开原生单聊。出站消息由 PluginConnector 广播
     * 接管、不走 UDP，因此这里不需要真正监听该端口。
     */
    private static final int CHAT_PORT = 18091;

    private static EmailChatBridge instance;

    private final Context context;
    /** 插件上下文：Resources 指向插件包，仅用于解析插件自有 drawable 资源。 */
    private final Context pluginContext;
    private final MapView mapView;
    private final Handler ui = new Handler(Looper.getMainLooper());

    /** 单线程后台执行器：SMTP 发送 / IMAP 拉取都在这上面跑，禁止主线程网络 IO。 */
    private final ExecutorService io = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "atakemail-io");
        t.setDaemon(true);
        return t;
    });

    private BroadcastReceiver pluginRx;
    private ContactConnectorManager.ContactConnectorHandler pluginHandler;
    private boolean installed;
    private boolean polling;
    private long lastUid;

    /** 落点分组 Overlay，由 MapComponent 注册后注入；为空则不画地图落点。 */
    private static EmailMapOverlay markerOverlay;

    public static void setMarkerOverlay(EmailMapOverlay overlay) {
        markerOverlay = overlay;
    }

    /** 落点过期扫描周期（毫秒）。 */
    private static final long MARKER_PRUNE_INTERVAL_MS = 30_000L;

    private final Runnable markerPruneTask = new Runnable() {
        @Override
        public void run() {
            pruneExpiredMarkers();
            if (installed) {
                ui.postDelayed(this, MARKER_PRUNE_INTERVAL_MS);
            }
        }
    };

    /** 最近一次轮询状态（供设置页回显）：成功条数 / 错误摘要。 */
    private static volatile String lastPollStatus = "尚未轮询";
    private static volatile boolean lastPollOk = true;

    /** 出站去重（messageId）。 */
    private final Set<String> seenOut = new LinkedHashSet<>();
    /** 入站去重（信封 id / Message-ID）。 */
    private final Set<String> seenIn = new LinkedHashSet<>();

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!polling) {
                return;
            }
            pollOnce(false);
            ui.postDelayed(this, intervalMs());
        }
    };

    private EmailChatBridge(Context context, MapView mapView, Context pluginContext) {
        this.context = context;
        this.pluginContext = pluginContext != null ? pluginContext : context;
        this.mapView = mapView;
        this.lastUid = EmailPrefs.inst() == null ? 0
                : EmailPrefs.inst().getLong(PREF_LAST_UID, 0);
    }

    // ------------------------------------------------------------ 静态接入

    /** 插件入口构造并按开关状态挂接。 */
    public static void attach(Context context, MapView mapView, Context pluginContext) {
        if (instance == null) {
            instance = new EmailChatBridge(context, mapView, pluginContext);
        }
        instance.applyState();
    }

    /** 开关 / 设置变化后重新核对挂接状态。 */
    public static void refresh() {
        if (instance != null) {
            instance.applyState();
        }
    }

    /** 插件卸载时清理。 */
    public static void detach() {
        if (instance != null) {
            instance.uninstall();
            instance = null;
        }
    }

    /** 设置页读取最近一次收信状态。 */
    public static String pollStatus() {
        return lastPollStatus;
    }

    public static boolean pollOk() {
        return lastPollOk;
    }

    /**
     * 清除 IMAP 增量游标，下一轮按首装口径、依当前拉取策略（封数 / 天数）补拉历史邮件。
     * 用于旧版本残留游标导致历史邮件被增量查询跳过的情况。
     */
    public static void resetCursor() {
        if (instance == null) {
            return;
        }
        instance.lastUid = 0;
        if (EmailPrefs.inst() != null) {
            EmailPrefs.inst().edit().remove(PREF_LAST_UID).apply();
        }
        lastPollStatus = "正在重新拉取最近邮件…";
        lastPollOk = true;
        if (instance.installed) {
            instance.pollOnce(true);
        }
    }

    private void applyState() {
        if (EmailPrefs.enabled()) {
            install();
        } else {
            uninstall();
        }
    }

    // ------------------------------------------------------------ 生命周期

    private void install() {
        if (installed) {
            return;
        }
        installed = true;
        registerPluginReceiver();
        registerContactHandler();
        syncContacts();
        dumpHierarchy();
        startPolling();
        ui.postDelayed(markerPruneTask, MARKER_PRUNE_INTERVAL_MS);
        Log.i(TAG, "installed");
    }

    private void uninstall() {
        if (!installed) {
            return;
        }
        installed = false;
        stopPolling();
        ui.removeCallbacks(markerPruneTask);
        clearMarkers();
        unregisterPluginReceiver();
        unregisterContactHandler();
        detachConnectors();
        Log.i(TAG, "uninstalled");
    }

    // ------------------------------------------------- 插件发送通道（广播接管）

    private void registerPluginReceiver() {
        if (pluginRx != null) {
            return;
        }
        try {
            pluginRx = new BroadcastReceiver() {
                @Override
                public void onReceive(Context ctx, Intent intent) {
                    try {
                        if (intent == null) {
                            return;
                        }
                        Bundle msg = intent.getBundleExtra("MESSAGE");
                        if (msg == null) {
                            Object o = intent.getParcelableExtra("MESSAGE");
                            if (o instanceof Bundle) {
                                msg = (Bundle) o;
                            }
                        }
                        if (msg == null) {
                            return;
                        }
                        String convId = msg.getString("conversationId");
                        String text = msg.getString("message");
                        String senderUid = msg.getString("senderUid");
                        String mid = msg.getString("messageId");
                        Log.i(TAG, "plugin rx: conv=" + convId + " name="
                                + msg.getString("conversationName") + " sender=" + senderUid
                                + " text=" + truncate(text, 20));
                        handleOutgoing(convId, senderUid, text, mid);
                    } catch (Throwable t) {
                        Log.w(TAG, "plugin rx: " + t.getMessage());
                    }
                }
            };
            AtakBroadcast.DocumentedIntentFilter filter =
                    new AtakBroadcast.DocumentedIntentFilter(CONNECTOR_ACTION);
            AtakBroadcast.getInstance().registerReceiver(pluginRx, filter);
            Log.i(TAG, "plugin channel ready, action=" + CONNECTOR_ACTION);
        } catch (Throwable t) {
            Log.w(TAG, "register receiver failed: " + t.getMessage());
            pluginRx = null;
        }
    }

    private void unregisterPluginReceiver() {
        BroadcastReceiver rx = pluginRx;
        pluginRx = null;
        if (rx == null) {
            return;
        }
        try {
            AtakBroadcast.getInstance().unregisterReceiver(rx);
        } catch (Throwable t) {
            Log.w(TAG, "unregister: " + t.getMessage());
        }
    }

    /**
     * 自注册一个处理 {@code connector.plugin} 的连接器处理器。
     *
     * <p>ATAK 原生只给 geochat / 电话 / 短信等类型注册了处理器，没有 plugin 类型；
     * 联系人带 PluginConnector 时，点击走连接器管理器找不到处理器就会无反应。
     * 这里兜底：收到 plugin 类型的发起请求时，直接打开对应的原生单聊会话。</p>
     */
    private void registerContactHandler() {
        try {
            pluginHandler = new ContactConnectorManager.ContactConnectorHandler() {
                @Override
                public String getDescription() {
                    return "ATAK Email plugin chat";
                }

                @Override
                public String getName() {
                    return "Email";
                }

                @Override
                public boolean isSupported(String type) {
                    return PluginConnector.CONNECTOR_TYPE.equals(type)
                            || GeoChatConnector.CONNECTOR_TYPE.equals(type);
                }

                @Override
                public boolean hasFeature(ContactConnectorManager.ConnectorFeature feature) {
                    return false;
                }

                @Override
                public Object getFeature(String uid,
                                         ContactConnectorManager.ConnectorFeature feature,
                                         String a, String b) {
                    return null;
                }

                @Override
                public boolean handleContact(String type, String uid, String connStr) {
                    if (TextUtils.isEmpty(uid)) {
                        return false;
                    }
                    try {
                        ChatManagerMapComponent cm = ChatManagerMapComponent.getInstance();
                        if (cm != null) {
                            cm.openConversation(uid, true);
                            return true;
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "open conv: " + t.getMessage());
                    }
                    return false;
                }
            };
            ContactConnectorManager mgr = CotMapComponent.getInstance()
                    .getContactConnectorMgr();
            if (mgr != null) {
                mgr.addContactHandler(pluginHandler);
            }
        } catch (Throwable t) {
            Log.w(TAG, "register contact handler: " + t.getMessage());
        }
    }

    private void unregisterContactHandler() {
        ContactConnectorManager.ContactConnectorHandler h = pluginHandler;
        pluginHandler = null;
        if (h == null) {
            return;
        }
        try {
            ContactConnectorManager mgr = CotMapComponent.getInstance()
                    .getContactConnectorMgr();
            if (mgr != null) {
                mgr.removeContactHandler(h);
            }
        } catch (Throwable t) {
            Log.w(TAG, "unregister contact handler: " + t.getMessage());
        }
    }

    /** 原生会话发出的消息 → 地址簿查邮箱 → 后台 SMTP 发送。 */
    private void handleOutgoing(String convId, String senderUid, String text, String mid) {
        Log.i(TAG, "handleOutgoing conv=" + convId + " sender=" + senderUid
                + " text=" + truncate(text, 20));
        if (TextUtils.isEmpty(convId) || TextUtils.isEmpty(text)
                || text.trim().isEmpty()) {
            return;
        }
        String self = selfAtakUid();
        if (!TextUtils.isEmpty(senderUid) && !senderUid.equals(self)) {
            Log.i(TAG, "skip: sender not self");
            return; // 对方发来 / 兜底补写的消息，不回环转发
        }
        AddressBook.Entry entry = AddressBook.findByUid(convId);
        if (entry == null) {
            Log.i(TAG, "skip: no address-book entry for conv " + convId);
            return; // 不是邮件联系人，交给 ATAK 原生链路
        }

        String body = text.trim();
        int max = EmailPrefs.maxLen();
        if (max > 0 && body.length() > max) {
            ui.post(() -> Toast.makeText(context,
                    "正文超过 " + max + " 字，未发送", Toast.LENGTH_SHORT).show());
            return;
        }

        if (!TextUtils.isEmpty(mid)) {
            synchronized (seenOut) {
                if (!seenOut.add(mid)) {
                    return;
                }
                if (seenOut.size() > MAX_DEDUP) {
                    seenOut.clear();
                    seenOut.add(mid);
                }
            }
        }

        final String toEmail = entry.email;
        final String callsign = TextUtils.isEmpty(entry.callsign)
                ? EmailPrefs.myName() : entry.callsign;
        io.submit(() -> {
            MailMessage out = MailMessage.outbound(
                    EmailPrefs.myEmail(), callsign, toEmail, body);
            if (EmailPrefs.attachGeo()) {
                GeoPoint p = selfPoint();
                if (p != null && p.isValid()) {
                    out.hasGeo = true;
                    out.lat = p.getLatitude();
                    out.lon = p.getLongitude();
                    double alt = p.getAltitude();
                    out.hae = Double.isFinite(alt) ? alt : 0d;
                    out.ce = 8d;
                    out.le = 12d;
                    out.geoSrc = "gnss";
                    out.geoTs = System.currentTimeMillis();
                    out.geoAge = 0;
                }
            }
            MailTransport.Result r = MailTransport.send(out, toEmail);
            ui.post(() -> Toast.makeText(context, r.message,
                    r.ok ? Toast.LENGTH_SHORT : Toast.LENGTH_LONG).show());
        });
    }

    // ------------------------------------------------------------ 联系人

    private GroupContact ensureGroup() {
        try {
            Contacts contacts = Contacts.getInstance();
            if (contacts == null) {
                return null;
            }
            Contact existing = contacts.getContactByUuid(GROUP_UID);
            if (existing instanceof GroupContact) {
                return (GroupContact) existing;
            }
            GroupContact root = contacts.getRootGroup();
            GroupContact group = new GroupContact(GROUP_UID, GROUP_NAME);
            if (root != null) {
                contacts.addContact(root, group);
            } else {
                contacts.addContact(group);
            }
            return group;
        } catch (Throwable t) {
            Log.w(TAG, "ensureGroup: " + t.getMessage());
            return null;
        }
    }

    /** 把地址簿里的常驻条目同步成 ATAK 联系人并挂上插件连接器。 */
    private void syncContacts() {
        try {
            Contacts contacts = Contacts.getInstance();
            for (AddressBook.Entry e : AddressBook.load()) {
                if (!e.isPinned()) {
                    // auto 临时映射不进常驻列表；历史版本若误挂过，这里摘除残留
                    if (contacts != null) {
                        contacts.removeContactByUuid(e.uid);
                    }
                    continue;
                }
                upsertContact(e, displayName(e));
            }
            pruneRootMailContacts();
            dumpHierarchy();
        } catch (Throwable t) {
            Log.w(TAG, "syncContacts: " + t.getMessage());
        }
    }

    /** 设置页增删地址后，重新同步 ATAK 联系人列表。 */
    public static void syncAddressBook() {
        if (instance != null && instance.installed) {
            instance.syncContacts();
        }
    }

    /** 诊断：递归打印 root 组与邮件组的真实 _contacts 树，定位重复平铺来源。 */
    private void dumpHierarchy() {
        try {
            Contacts contacts = Contacts.getInstance();
            GroupContact root = contacts.getRootGroup();
            Log.i(TAG, "== root tree (sync _contacts) ==");
            dumpGroup(root, "  ");
            Contact g = contacts.getContactByUuid(GROUP_UID);
            if (g instanceof GroupContact) {
                Log.i(TAG, "== mail group direct ==");
                dumpGroup((GroupContact) g, "  ");
            } else {
                Log.i(TAG, "mail group not found in contactStore");
            }
            dumpStore(contacts, root);
        } catch (Throwable t) {
            Log.w(TAG, "dump: " + t.getMessage());
        }
    }

    /** 反射读取组内部 _contacts Map。 */
    @SuppressWarnings("unchecked")
    private Map<String, Contact> internalMap(GroupContact g) {
        if (g == null) {
            return null;
        }
        try {
            Field f = GroupContact.class.getDeclaredField("_contacts");
            f.setAccessible(true);
            return (Map<String, Contact>) f.get(g);
        } catch (Throwable t) {
            Log.w(TAG, "reflect _contacts: " + t.getMessage());
            return null;
        }
    }

    private boolean isMailUid(String uid) {
        if (TextUtils.isEmpty(uid)) {
            return false;
        }
        if (uid.startsWith("mail-")) {
            return true;
        }
        return AddressBook.findByUid(uid) != null;
    }

    /**
     * 兜底清理：邮件来源联系人不得出现在顶层 root 列表。
     *
     * <p>原生 GeoChatService 收到陌生发件人 CoT 后会单参 {@code addContact} 把联系人
     * 挂到 rootGroup（绕过插件分组），导致邮件联系人在第一级平铺。这里反射从
     * root._contacts 摘除邮件来源的 IndividualContact；auto 临时壳同时从 contactStore
     * 清除，manual/atak 常驻条目保留在「邮件联系人」分组内。</p>
     */
    /**
     * 按联系人反查地址簿条目。原生 GeoChatService 建档出来的壳，其 uid 存的是
     * 显示名本身（如 "Google"、"7517104"），而不是 senderUid（mail-xxx），
     * 因此需同时按 uid、显示名、邮箱前缀多字段匹配。
     */
    private AddressBook.Entry matchMailEntry(Contact c) {
        if (c == null) {
            return null;
        }
        String uid = c.getUID();
        String name = c.getName();
        for (AddressBook.Entry e : AddressBook.load()) {
            if (e.uid != null && e.uid.equals(uid)) {
                return e;
            }
            if (!TextUtils.isEmpty(name)) {
                if (name.equals(displayName(e)) || name.equals(AddressBook.prefixOf(e.email))) {
                    return e;
                }
            }
            if (e.email != null && e.email.equalsIgnoreCase(uid)) {
                return e;
            }
        }
        return null;
    }

    private void pruneRootMailContacts() {
        try {
            Contacts contacts = Contacts.getInstance();
            if (contacts == null) {
                return;
            }
            GroupContact root = contacts.getRootGroup();
            List<String> removedRoot = new ArrayList<>();

            Map<String, Contact> rootMap = internalMap(root);
            if (rootMap != null) {
                synchronized (rootMap) {
                    Iterator<Map.Entry<String, Contact>> it = rootMap.entrySet().iterator();
                    while (it.hasNext()) {
                        Map.Entry<String, Contact> ent = it.next();
                        Contact c = ent.getValue();
                        if (c instanceof IndividualContact && matchMailEntry(c) != null) {
                            it.remove();
                            removedRoot.add(c.getUID());
                        }
                    }
                }
            }

            // contactStore 内 auto 临时壳清除；pinned（manual/atak）条目保留
            List<String> removedStore = new ArrayList<>();
            for (Contact c : contacts.getAllContacts()) {
                if (!(c instanceof IndividualContact)) {
                    continue;
                }
                AddressBook.Entry e = matchMailEntry(c);
                if (e == null) {
                    continue;
                }
                if (!e.isPinned()) {
                    contacts.removeContactByUuid(c.getUID());
                    removedStore.add(c.getUID());
                }
            }

            if (!removedRoot.isEmpty() || !removedStore.isEmpty()) {
                Log.i(TAG, "prune root mail contacts: root=" + removedRoot
                        + " store=" + removedStore);
                if (root != null) {
                    try {
                        Method m = GroupContact.class.getDeclaredMethod("refreshImpl");
                        m.setAccessible(true);
                        m.invoke(root);
                    } catch (Throwable ignore) {
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "prune: " + t.getMessage());
        }
    }

    /** 诊断：全量打印 contactStore 与 root._contacts，标注邮件来源。 */
    private void dumpStore(Contacts contacts, GroupContact root) {
        try {
            Log.i(TAG, "== contactStore all ==");
            for (Contact c : contacts.getAllContacts()) {
                Log.i(TAG, "  [store] " + c.getUID() + " / " + c.getName()
                        + (c instanceof GroupContact ? " [group]" : "")
                        + (isMailUid(c.getUID()) ? " [mail]" : ""));
            }
            Map<String, Contact> rootMap = internalMap(root);
            if (rootMap != null) {
                Log.i(TAG, "== root._contacts size=" + rootMap.size() + " ==");
                for (Map.Entry<String, Contact> e : rootMap.entrySet()) {
                    Contact c = e.getValue();
                    Log.i(TAG, "  [root] " + c.getUID() + " / " + c.getName()
                            + (c instanceof GroupContact ? " [group]" : "")
                            + (isMailUid(c.getUID()) ? " [mail]" : ""));
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "dumpStore: " + t.getMessage());
        }
    }

    private void dumpGroup(GroupContact group, String indent) {
        if (group == null) {
            return;
        }
        for (Contact c : group.getAllContacts(false)) {
            Log.i(TAG, indent + c.getUID() + " / " + c.getName()
                    + (c instanceof GroupContact ? " [group]" : ""));
            if (c instanceof GroupContact) {
                dumpGroup((GroupContact) c, indent + "  ");
            }
        }
    }

    /** 设置页地址簿条目直接打开与该联系人的原生单聊（绕开列表连接器按钮链路）。 */
    public static void openChat(String uid) {
        if (instance == null || TextUtils.isEmpty(uid)) {
            return;
        }
        try {
            Contacts contacts = Contacts.getInstance();
            Contact c = contacts == null ? null : contacts.getContactByUuid(uid);
            ChatManagerMapComponent cm = ChatManagerMapComponent.getInstance();
            if (c instanceof IndividualContact && cm != null) {
                cm.openConversation((IndividualContact) c, true);
            }
        } catch (Throwable t) {
            Log.w(TAG, "openChat: " + t.getMessage());
        }
    }

    /** 设置页删除地址后，把对应 ATAK 联系人一并移除。 */
    public static void removeEntry(String uid) {
        if (instance == null || TextUtils.isEmpty(uid)) {
            return;
        }
        try {
            Contacts contacts = Contacts.getInstance();
            if (contacts != null) {
                contacts.removeContactByUuid(uid);
            }
        } catch (Throwable t) {
            Log.w(TAG, "removeEntry: " + t.getMessage());
        }
    }

    private IndividualContact upsertContact(AddressBook.Entry e, String callsign) {
        try {
            Contacts contacts = Contacts.getInstance();
            if (contacts == null) {
                return null;
            }
            if (e != null && !e.isPinned()) {
                return null; // auto 临时映射不建常驻联系人
            }
            String name = TextUtils.isEmpty(callsign) ? e.email : callsign;
            Contact existing = contacts.getContactByUuid(e.uid);
            if (existing instanceof IndividualContact) {
                IndividualContact ic = (IndividualContact) existing;
                if (TextUtils.isEmpty(ic.getName()) || ic.getName().equals(e.uid)) {
                    ic.setName(name);
                }
                markMetaContact(ic);
                attachPluginConnector(ic);
                GroupContact group = ensureGroup();
                if (group != null) {
                    contacts.addContact(group, ic);
                }
                return ic;
            }
            // 构造器签名为 (name, uid)：第一参是显示名，第二参才是 contactUUID，
            // 顺序传反会导致联系人 UID 被存成名字、出站按 uid 反查地址簿落空。
            IndividualContact ic = new IndividualContact(name, e.uid);
            ic.setName(name);
            markMetaContact(ic);
            attachPluginConnector(ic);
            GroupContact group = ensureGroup();
            if (group != null) {
                contacts.addContact(group, ic);
            } else {
                contacts.addContact(ic);
            }
            return ic;
        } catch (Throwable t) {
            Log.w(TAG, "upsertContact: " + t.getMessage());
            return null;
        }
    }

    /**
     * 标记为「非位置型」联系人：绕过联系人面板的 FOV 视野过滤与未读过滤。
     * 邮件联系人没有地图坐标，不置此标记会被列表隐藏（参照聊天广播联系人做法）。
     */
    private void markMetaContact(IndividualContact ic) {
        try {
            ic.getExtras().putBoolean("metaGroup", true);
        } catch (Throwable t) {
            Log.w(TAG, "mark meta: " + t.getMessage());
        }
    }

    private void attachPluginConnector(IndividualContact ic) {
        try {
            if (!ic.hasConnector(PluginConnector.CONNECTOR_TYPE)) {
                ic.addConnector(new PluginConnector(CONNECTOR_ACTION));
            }
            ensureGeoChatConnector(ic);
            StringBuilder sb = new StringBuilder("connectors[");
            for (Connector c : ic.getConnectors(false)) {
                sb.append(c.getConnectionType()).append(",");
            }
            sb.append("]");
            Log.i(TAG, "attach " + ic.getUID() + " / " + ic.getName() + " " + sb);
        } catch (Throwable t) {
            Log.w(TAG, "attach connector: " + t.getMessage());
        }
    }

    /**
     * 补一个 ATAK 原生识别的 GeoChat 连接器。
     *
     * <p>只有 {@code connector.plugin} 时，联系人列表点击会交给连接器管理器找
     * 「plugin 类型 handler」，而 ATAK 没有注册该 handler，结果点不开单聊；
     * 挂上 {@code connector.geochat} 后点击走 {@code GeoChatConnectorHandler}
     * 打开原生会话窗口。出站发送仍由 PluginConnector 广播接管，UDP 只是占位。</p>
     */
    private void ensureGeoChatConnector(IndividualContact ic) {
        try {
            if (ic == null || ic.hasConnector(GeoChatConnector.CONNECTOR_TYPE)) {
                return;
            }
            GeoChatConnector gc = new GeoChatConnector(
                    new NetConnectString("udp", "127.0.0.1", CHAT_PORT));
            gc.setCallsign(ic.getName());
            ic.addConnector(gc);
        } catch (Throwable t) {
            Log.w(TAG, "geochat connector: " + t.getMessage());
        }
    }

    /** 总开关关闭：摘掉本插件挂的连接器，避免消息被接管后丢失。 */
    private void detachConnectors() {
        try {
            Contacts contacts = Contacts.getInstance();
            Contact existing = contacts == null ? null
                    : contacts.getContactByUuid(GROUP_UID);
            if (!(existing instanceof GroupContact)) {
                return; // 组还没建过，无需摘连接器
            }
            GroupContact group = (GroupContact) existing;
            List<String> uids = group.getContactUids();
            if (uids == null) {
                return;
            }
            for (String u : uids) {
                Contact c = contacts.getContactByUuid(u);
                if (c instanceof IndividualContact) {
                    IndividualContact ic = (IndividualContact) c;
                    if (ic.hasConnector(PluginConnector.CONNECTOR_TYPE)) {
                        ic.removeConnector(PluginConnector.CONNECTOR_TYPE);
                    }
                    if (ic.hasConnector(GeoChatConnector.CONNECTOR_TYPE)) {
                        ic.removeConnector(GeoChatConnector.CONNECTOR_TYPE);
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "detach connectors: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------ 收信轮询

    private void startPolling() {
        if (polling) {
            return;
        }
        polling = true;
        ui.postDelayed(pollTask, 1500L);
    }

    private void stopPolling() {
        polling = false;
        ui.removeCallbacks(pollTask);
    }

    private long intervalMs() {
        int sec = EmailPrefs.pollInterval();
        if (sec <= 0) {
            sec = DEFAULT_POLL_SECONDS;
        }
        return sec * 1000L;
    }

    private void pollOnce(boolean manual) {
        final long baseUid = lastUid;
        final boolean firstRun = baseUid <= 0;
        io.submit(() -> {
            // 自动收信首装：不拉历史旧邮件，只把游标对齐到当前最新 UID，之后只收新到邮件。
            if (!manual && firstRun) {
                try {
                    long max = MailTransport.currentMaxUid();
                    if (max > 0) {
                        lastUid = max;
                        if (EmailPrefs.inst() != null) {
                            EmailPrefs.inst().edit().putLong(PREF_LAST_UID, max).apply();
                        }
                        lastPollOk = true;
                        int total = MailTransport.lastFolderCount;
                        lastPollStatus = "已对齐，等待新邮件"
                                + (total >= 0 ? "（收件箱 " + total + " 封未拉取）" : "");
                    } else {
                        lastPollOk = true;
                        lastPollStatus = "收件箱为空，等待新邮件";
                    }
                } catch (Throwable t) {
                    lastPollOk = false;
                    String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                    lastPollStatus = "对齐失败：" + truncate(msg, 50);
                    Log.w(TAG, "align cursor: " + msg);
                }
                return;
            }
            List<MailMessage> list;
            try {
                list = MailTransport.pollImap(baseUid);
            } catch (Throwable t) {
                String msg = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                lastPollOk = false;
                String host = EmailPrefs.imapHost();
                String who = EmailPrefs.myEmail();
                String where = TextUtils.isEmpty(host) ? "（IMAP 主机未填）"
                        : "（" + host + " / " + who + "）";
                lastPollStatus = "IMAP 错误：" + truncate(msg, 50) + where;
                Log.w(TAG, "imap poll: " + msg);
                return;
            }
            if (list == null || list.isEmpty()) {
                lastPollOk = true;
                int raw = MailTransport.lastRawCount;
                int total = MailTransport.lastFolderCount;
                String tail = total >= 0 ? "（收件箱共 " + total + " 封）" : "";
                lastPollStatus = raw > 0
                        ? "已连接，" + raw + " 封正文为空已跳过" + tail
                        : "已连接，无新邮件" + tail;
                return;
            }
            long maxUid = baseUid;
            for (MailMessage mm : list) {
                if (mm.serverUid > maxUid) {
                    maxUid = mm.serverUid;
                }
            }
            // 增量边界过滤：邮箱回吐的、UID 不大于游标的旧邮件丢弃；UID 缺失(0)的兜底邮件保留。
            List<MailMessage> pending = new ArrayList<>();
            for (MailMessage mm : list) {
                if (mm.serverUid != 0 && mm.serverUid <= baseUid) {
                    continue;
                }
                pending.add(mm);
            }
            // 首装补拉历史：传输层已按拉取策略（封数 / 天数）裁剪，这里只做兜底硬上限。
            if (firstRun && pending.size() > HARD_CAP) {
                pending = pending.subList(pending.size() - HARD_CAP, pending.size());
            }
            final List<MailMessage> toHandle = pending;
            final long newUid = maxUid;
            lastPollOk = true;
            lastPollStatus = "上次拉取 " + toHandle.size() + " 封";
            ui.post(() -> {
                for (MailMessage mm : toHandle) {
                    handleInbound(mm);
                }
            });
            ui.postDelayed(() -> {
                pruneRootMailContacts();
                dumpHierarchy();
            }, 500L);
            lastUid = newUid;
            if (EmailPrefs.inst() != null) {
                EmailPrefs.inst().edit().putLong(PREF_LAST_UID, newUid).apply();
            }
        });
    }

    /** 入站邮件 → 还原 / 建档联系人 → 注入原生会话。 */
    private void handleInbound(MailMessage mm) {
        if (mm == null || TextUtils.isEmpty(mm.body)) {
            return;
        }
        AddressBook.Entry entry = AddressBook.findByEmail(mm.fromEmail);
        if (entry == null && EmailPrefs.whitelistOnly()) {
            return; // 白名单模式：地址簿外的发件人丢弃
        }
        if (entry == null) {
            // 自动建档为临时映射（auto）：保证会话 uid 稳定、可回复，但不进常驻联系人列表
            String uid = AddressBook.syntheticUid(mm.fromEmail);
            String call = TextUtils.isEmpty(mm.fromCallsign)
                    ? AddressBook.prefixOf(mm.fromEmail) : AddressBook.normalizeCall(mm.fromCallsign);
            entry = new AddressBook.Entry(uid, mm.fromEmail, call,
                    AddressBook.SOURCE_AUTO);
            AddressBook.upsert(entry);
        }

        String dedupKey = !TextUtils.isEmpty(mm.id) ? mm.id : mm.messageIdHeader;
        if (!TextUtils.isEmpty(dedupKey)) {
            synchronized (seenIn) {
                if (!seenIn.add(dedupKey)) {
                    return;
                }
                if (seenIn.size() > MAX_DEDUP) {
                    seenIn.clear();
                    seenIn.add(dedupKey);
                }
            }
        }

        String callsign = displayName(entry);
        upsertContact(entry, callsign);
        injectChat(entry.uid, callsign, mm.body, mm);
        placeLocationMarker(entry, callsign, mm);
    }

    // ------------------------------------------------- CoT 注入 + 兜底写库

    /** 把一条收到的消息注入 ATAK 内置聊天（b-t-f GeoChat）。 */
    private void injectChat(String uid, String call, String text, MailMessage mm) {
        String convId = uid;
        String selfUid = selfAtakUid();
        long now = System.currentTimeMillis();

        CotEvent event = new CotEvent();
        event.setType("b-t-f");
        event.setUID("GeoChat." + uid + "." + Long.toHexString(now));
        event.setHow("h-g-i-g-o");
        event.setTime(new CoordinatedTime(now));
        event.setStart(new CoordinatedTime(now));
        event.setStale(new CoordinatedTime(now + 300_000L));

        double lat;
        double lon;
        double hae;
        double ce;
        double le;
        if (mm != null && mm.hasGeo) {
            // 用对端坐标；无坐标时回退自车位置占位，绝不编造 0,0。
            lat = mm.lat;
            lon = mm.lon;
            hae = mm.hae;
            ce = mm.ce;
            le = mm.le;
        } else {
            GeoPoint self = selfPoint();
            if (self != null && self.isValid()) {
                lat = self.getLatitude();
                lon = self.getLongitude();
                double alt = self.getAltitude();
                hae = Double.isFinite(alt) ? alt : 0d;
            } else {
                lat = 0d;
                lon = 0d;
                hae = 9999999d;
            }
            ce = 8d;
            le = 12d;
        }
        event.setPoint(new CotPoint(lat, lon, hae, ce, le));

        CotDetail detail = new CotDetail("detail");

        CotDetail chat = new CotDetail("__chat");
        chat.setAttribute("id", convId);
        // chatroom 必须是联系人名字原样：解析端按名字反查联系人 uid，
        // 带后缀会匹配不到，消息被丢进「所有聊天室」。
        chat.setAttribute("chatroom", call);
        chat.setAttribute("senderCallsign", call);
        chat.setAttribute("senderUid", uid);
        chat.setAttribute("groupOwner", "false");
        chat.setAttribute("parent", "RootContactGroup");
        detail.addChild(chat);

        CotDetail grp = new CotDetail("chatgrp");
        grp.setAttribute("id", convId);
        grp.setAttribute("uid0", uid);
        grp.setAttribute("uid1", selfUid);
        detail.addChild(grp);

        CotDetail contact = new CotDetail("contact");
        contact.setAttribute("callsign", call);
        detail.addChild(contact);

        CotDetail link = new CotDetail("link");
        link.setAttribute("uid", uid);
        link.setAttribute("type", "a-f-G-U-C");
        link.setAttribute("relation", "p-p");
        detail.addChild(link);

        CotDetail remarks = new CotDetail("remarks");
        remarks.setInnerText(text);
        detail.addChild(remarks);

        event.setDetail(detail);

        // 边界诊断：派发前转储 CoT XML，核对 remarks 内完整正文是否随事件发出。
        try {
            Log.i(TAG, "cotDump len=" + text.length() + " xml=" + event.toString());
        } catch (Throwable ignored) {
        }

        boolean dispatched = false;
        try {
            CotDispatcher dispatcher = CotMapComponent.getInstance()
                    .getInternalDispatcher();
            if (dispatcher != null) {
                dispatcher.dispatch(event, null);
                dispatched = true;
            }
        } catch (Throwable t) {
            Log.w(TAG, "cot dispatch: " + t.getMessage());
        }

        boolean stored = false;
        try {
            stored = ChatDatabase.getInstance(context)
                    .getChatMessageFromEventUID(event.getUID()) != null;
        } catch (Throwable ignored) {
        }
        if (!stored) {
            persistFallback(uid, call, convId, selfUid, text, now, dispatched);
        }
        Log.i(TAG, "inbound " + call + " len=" + text.length() + ": " + truncate(text, 30));
    }

    private void persistFallback(String uid, String call, String convId,
                                 String selfUid, String text, long now,
                                 boolean dispatched) {
        try {
            Bundle b = new Bundle();
            b.putString("conversationId", convId);
            b.putString("conversationName", call);
            b.putString("messageId", UUID.randomUUID().toString());
            b.putString("message", text);
            b.putString("protocol", "GeoChat");
            b.putString("senderUid", uid);
            b.putString("senderCallsign", call);
            b.putString("senderName", call);
            ArrayList<String> dests = new ArrayList<>();
            dests.add(selfUid);
            b.putStringArrayList("destinations", dests);
            ChatDatabase db = ChatDatabase.getInstance(context);
            db.addChat(b);
        } catch (Throwable t) {
            Log.w(TAG, "persist fallback: " + t.getMessage());
        }
    }

    // ------------------------------------------------------------ 工具

    private String displayName(AddressBook.Entry e) {
        if (e == null) {
            return "";
        }
        String call = AddressBook.normalizeCall(e.callsign);
        if (!TextUtils.isEmpty(call)) {
            return call;
        }
        return AddressBook.prefixOf(e.email);
    }

    private String selfAtakUid() {
        try {
            if (mapView != null && mapView.getSelfMarker() != null) {
                return mapView.getSelfMarker().getUID();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private GeoPoint selfPoint() {
        try {
            if (mapView != null && mapView.getSelfMarker() != null) {
                GeoPoint p = mapView.getSelfMarker().getPoint();
                if (p != null && p.isValid()) {
                    return p;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ------------------------------------------------- 地图落点（对端坐标）

    /** 落点 Marker 的 UID 前缀，保证同一联系人来信只刷新位置、不产生重复标记。 */
    private static final String MARKER_UID_PREFIX = "email_marker_";
    /** 过期时间戳（epoch ms）写入的 meta 键；"0" 表示不过期。 */
    private static final String META_EXPIRE_AT = "expireAt";

    /**
     * 把一封带坐标入站邮件的对端位置落到地图上。同一联系人再次来信会刷新位置与
     * 过期时间；仅在主线程操作 MapGroup。
     */
    private void placeLocationMarker(AddressBook.Entry entry, String callsign, MailMessage mm) {
        if (mapView == null || markerOverlay == null || entry == null) {
            return;
        }
        if (mm == null || !mm.hasGeo) {
            return;
        }
        final MapGroup group = markerOverlay.getMarkerGroup();
        if (group == null) {
            return;
        }
        final String label = (callsign == null || callsign.isEmpty()) ? entry.email : callsign;
        final long staleSec = EmailPrefs.markerStaleSeconds();
        final long expireAt = staleSec <= 0L ? 0L : System.currentTimeMillis() + staleSec * 1000L;
        ui.post(() -> {
            try {
                final String markerUid = MARKER_UID_PREFIX + entry.uid;
                MapItem existing = group.deepFindUID(markerUid);
                if (existing != null) {
                    existing.removeFromGroup();
                }
                GeoPoint point = new GeoPoint(mm.lat, mm.lon, mm.hae);
                Marker marker = group.createMarker(point, markerUid);
                if (marker == null) {
                    Log.w(TAG, "createMarker null for uid=" + markerUid);
                    return;
                }
                // 非友军通用观测点类型，避免被 MilSym 按单位 / 气象符号套默认图形。
                marker.setType("a-n-G");
                marker.setTitle(label);
                marker.setMetaString("email", entry.email);
                marker.setMetaString("callsign", label);
                marker.setMetaString(META_EXPIRE_AT, String.valueOf(expireAt));
                marker.setClickable(true);
                marker.setVisible(true);
                try {
                    IconUtilities.setIcon(pluginContext, marker, R.drawable.ic_marker_blue, false);
                    Icon base = marker.getIcon();
                    if (base != null) {
                        marker.setIcon(base.buildUpon().setSize(32, 32).build());
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "marker icon: " + t.getMessage());
                }
                marker.persist(mapView.getMapEventDispatcher(), null, getClass());
                Log.i(TAG, "marker placed uid=" + markerUid + " point="
                        + mm.lat + "," + mm.lon + " expireAt=" + expireAt);
            } catch (Throwable t) {
                Log.w(TAG, "place location marker: " + t.getMessage());
            }
        });
    }

    /** 扫描落点分组，移除已过期的 Marker（过期时间由设置项控制；0 = 不过期）。 */
    private void pruneExpiredMarkers() {
        if (mapView == null || markerOverlay == null) {
            return;
        }
        final MapGroup group = markerOverlay.getMarkerGroup();
        if (group == null) {
            return;
        }
        final long now = System.currentTimeMillis();
        for (MapItem item : group.getItems()) {
            try {
                long expireAt = Long.parseLong(item.getMetaString(META_EXPIRE_AT, "0"));
                if (expireAt > 0L && expireAt < now) {
                    item.removeFromGroup();
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /** 卸载时清空全部邮件落点。 */
    private void clearMarkers() {
        if (markerOverlay == null) {
            return;
        }
        final MapGroup group = markerOverlay.getMarkerGroup();
        if (group != null) {
            group.clearItems();
        }
    }

    private static String truncate(String s, int n) {
        if (s == null) {
            return "";
        }
        return s.length() <= n ? s : s.substring(0, n) + "…";
    }
}
