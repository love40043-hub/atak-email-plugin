package com.atakmap.plugins.atakemail;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.atakmap.android.contact.Contact;
import com.atakmap.android.contact.Contacts;
import com.atakmap.android.contact.IndividualContact;
import com.atakmap.android.dropdown.DropDown;
import com.atakmap.android.dropdown.DropDownReceiver;
import com.atakmap.android.gui.ImportFileBrowserDialog;
import com.atakmap.android.maps.MapView;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 插件唯一界面：设置页。
 *
 * <p>0.1 只做配置：总开关、身份、SMTP/IMAP 分开填、收信策略、发信开关、
 * 邮件地址簿、连通性自检。收发消息本身在 0.2 接入 ATAK 原生会话，
 * 插件不再有第二个页面。</p>
 */
public class EmailSettingsReceiver extends DropDownReceiver
        implements DropDown.OnStateListener {

    public static final String SHOW_SETTINGS =
            "com.atakmap.plugins.atakemail.SHOW_SETTINGS";

    private static final int C_PANEL = 0xFF1E1E1E;
    private static final int C_TEXT = 0xFFE8E8E8;
    private static final int C_LABEL = 0xFF9E9E9E;
    private static final int C_ACCENT = 0xFF4FC3F7;
    private static final int C_OK = 0xFF66BB6A;
    private static final int C_ERR = 0xFFEF5350;
    private static final int C_FIELD = 0xFF333333;
    private static final int C_LINE = 0xFF3A3A3A;

    private static final String[] SEC_OPTIONS = {"SSL", "STARTTLS", "无"};

    private static final String[] FETCH_MODE_LABELS = {"按邮件数量", "按最近天数"};
    private static final String[] FETCH_MODE_VALUES = {
            EmailPrefs.FETCH_MODE_COUNT, EmailPrefs.FETCH_MODE_DAYS
    };

    private static final String[] POLL_LABELS = {"实时（12 秒）", "30 秒", "1 分钟", "2 分钟", "5 分钟"};
    private static final int[] POLL_VALUES = {0, 30, 60, 120, 300};
    private static final String[] STALE_LABELS = {"不过期", "1 分钟", "5 分钟", "15 分钟", "30 分钟"};
    private static final int[] STALE_VALUES = {0, 60, 300, 900, 1800};

    private final MapView mapView;
    private final Context ctx;

    private ScrollView panel;
    private LinearLayout settingsZone;
    private LinearLayout bookList;

    private Switch enableSwitch;
    private Switch attachGeoSwitch;
    private Switch showGeoSwitch;
    private Switch whitelistSwitch;

    private EditText myEmailField;
    private EditText myNameField;
    private EditText hostField;
    private EditText portField;
    private EditText authField;
    private EditText maxLenField;

    private Button tabSmtp;
    private Button tabImap;
    private Button testButton;
    private TextView testResult;
    private TextView pollStatusView;
    private TextView bookEmpty;
    private TextView tipDisabled;
    private Spinner secSpinner;
    private Spinner pollSpinner;
    private Spinner staleSpinner;
    private Spinner fetchModeSpinner;
    private EditText fetchValueField;
    private TextView fetchValueLabel;
    private TextView fetchHint;
    private TextView protoHint;

    private boolean protoSmtp = true;
    /** 构建期间禁止控件回写 prefs，否则会覆盖尚未加载的值。 */
    private boolean loading = true;

    public EmailSettingsReceiver(MapView mapView) {
        super(mapView);
        this.mapView = mapView;
        this.ctx = mapView != null ? mapView.getContext() : null;
        if (ctx != null) {
            EmailPrefs.init(ctx);
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !SHOW_SETTINGS.equals(intent.getAction())) {
            return;
        }
        if (panel == null) {
            buildUi();
        }
        loadValues();
        renderAddressBook();
        refreshEnabledState();
        showDropDown(panel,
                HALF_WIDTH, FULL_HEIGHT,
                FULL_WIDTH, HALF_HEIGHT,
                false, this);
    }

    // ================================================================== 构建

    private void buildUi() {
        LinearLayout root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(C_PANEL);
        root.setPadding(dp(16), dp(14), dp(16), dp(20));

        // ---- 标题
        LinearLayout titleRow = new LinearLayout(ctx);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView title = new TextView(ctx);
        title.setText("邮件插件");
        title.setTextColor(C_TEXT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);

        TextView ver = new TextView(ctx);
        ver.setText(" " + BuildConfig.PLUGIN_VERSION);
        ver.setTextColor(C_LABEL);
        ver.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);

        titleRow.addView(title);
        titleRow.addView(ver);
        root.addView(titleRow);

        // ---- 总开关
        LinearLayout master = new LinearLayout(ctx);
        master.setOrientation(LinearLayout.HORIZONTAL);
        master.setGravity(Gravity.CENTER_VERTICAL);
        master.setPadding(0, dp(14), 0, dp(6));

        LinearLayout masterText = new LinearLayout(ctx);
        masterText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lpText = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        masterText.setLayoutParams(lpText);

        TextView masterTitle = new TextView(ctx);
        masterTitle.setText("插件总开关");
        masterTitle.setTextColor(C_TEXT);
        masterTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);

        TextView masterHint = new TextView(ctx);
        masterHint.setText("关闭后不登录邮箱、不接管发送，联系人里也不出现邮件入口");
        masterHint.setTextColor(C_LABEL);
        masterHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);

        masterText.addView(masterTitle);
        masterText.addView(masterHint);

        enableSwitch = new Switch(ctx);
        enableSwitch.setText("");
        master.addView(masterText);
        master.addView(enableSwitch);
        root.addView(master);

        // 关闭状态下不禁用任何输入：用户需要能先把服务器和授权码填好再打开开关。
        tipDisabled = new TextView(ctx);
        tipDisabled.setText("插件当前已关闭：下面填写的配置会保存，但不会开始收信或接管发送。");
        tipDisabled.setTextColor(0xFFFFB74D);
        tipDisabled.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tipDisabled.setPadding(dp(2), dp(2), dp(2), dp(6));
        root.addView(tipDisabled);

        root.addView(divider());

        // ---- 除总开关外的全部内容
        settingsZone = new LinearLayout(ctx);
        settingsZone.setOrientation(LinearLayout.VERTICAL);

        // ===== 我的身份
        settingsZone.addView(section("我的身份"));

        myEmailField = field("邮箱地址", InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        settingsZone.addView(labelled("我的邮箱", myEmailField));

        myNameField = field("默认取 ATAK 呼号", InputType.TYPE_CLASS_TEXT);
        settingsZone.addView(labelled("显示名", myNameField));

        // ===== 服务器
        settingsZone.addView(section("服务器"));
        settingsZone.addView(tabs());

        protoHint = new TextView(ctx);
        protoHint.setTextColor(C_LABEL);
        protoHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        protoHint.setPadding(0, dp(2), 0, dp(6));
        settingsZone.addView(protoHint);

        hostField = field("如 smtp.qq.com", InputType.TYPE_CLASS_TEXT);
        settingsZone.addView(labelled("服务器地址", hostField));

        portField = field("465", InputType.TYPE_CLASS_NUMBER);
        settingsZone.addView(labelled("端口", portField));

        secSpinner = spinner(SEC_OPTIONS);
        settingsZone.addView(labelledView("加密方式", secSpinner));

        authField = field("邮箱授权码，不是登录密码",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        settingsZone.addView(authRow());

        testButton = new Button(ctx);
        testButton.setText("测试连接");
        testButton.setAllCaps(false);
        testButton.setTextColor(Color.WHITE);
        testButton.setBackground(roundRect(C_FIELD, dp(8)));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        tlp.topMargin = dp(10);
        testButton.setLayoutParams(tlp);
        testButton.setOnClickListener(v -> runProbe());
        settingsZone.addView(testButton);

        testResult = new TextView(ctx);
        testResult.setText("");
        testResult.setTextColor(C_LABEL);
        testResult.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        testResult.setPadding(dp(2), dp(8), dp(2), dp(2));
        settingsZone.addView(testResult);

        // ===== 收信
        settingsZone.addView(section("收信"));

        pollStatusView = new TextView(ctx);
        pollStatusView.setTextColor(C_LABEL);
        pollStatusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        pollStatusView.setPadding(dp(2), dp(2), dp(2), dp(2));
        settingsZone.addView(pollStatusView);

        // 收信间隔：自动收新邮件的轮询频率（仅增量收新，不拉历史）。
        pollSpinner = spinner(POLL_LABELS);
        settingsZone.addView(labelledView("收信间隔", pollSpinner));

        // 拉取范围：按封数 / 按天数
        fetchModeSpinner = spinner(FETCH_MODE_LABELS);
        settingsZone.addView(labelledView("拉取范围", fetchModeSpinner));

        LinearLayout fetchRow = new LinearLayout(ctx);
        fetchRow.setOrientation(LinearLayout.VERTICAL);
        fetchValueLabel = new TextView(ctx);
        fetchValueLabel.setTextColor(C_LABEL);
        fetchValueLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        fetchValueLabel.setPadding(dp(2), 0, 0, dp(3));
        fetchValueField = field("20", InputType.TYPE_CLASS_NUMBER);
        fetchRow.addView(fetchValueLabel);
        fetchRow.addView(fetchValueField);
        settingsZone.addView(fetchRow);

        fetchHint = new TextView(ctx);
        fetchHint.setTextColor(C_LABEL);
        fetchHint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        fetchHint.setPadding(0, 0, 0, dp(6));
        settingsZone.addView(fetchHint);

        Button refetchBtn = new Button(ctx);
        refetchBtn.setText("重新拉取最近邮件");
        refetchBtn.setAllCaps(false);
        refetchBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        refetchBtn.setTextColor(Color.WHITE);
        refetchBtn.setBackground(roundRect(C_FIELD, dp(6)));
        refetchBtn.setPadding(dp(14), dp(4), dp(14), dp(4));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        rlp.topMargin = dp(2);
        refetchBtn.setLayoutParams(rlp);
        refetchBtn.setOnClickListener(v -> {
            EmailChatBridge.resetCursor();
            String desc = EmailPrefs.FETCH_MODE_DAYS.equals(EmailPrefs.fetchMode())
                    ? "最近 " + EmailPrefs.fetchDays() + " 天"
                    : "最近 " + EmailPrefs.fetchCount() + " 封";
            Toast.makeText(ctx, "已重置收信游标，正在拉取" + desc + "…",
                    Toast.LENGTH_SHORT).show();
            refreshPollStatus();
        });
        settingsZone.addView(refetchBtn);

        whitelistSwitch = addSwitchRow(settingsZone, "只收白名单", "仅处理地址簿内的发件人");

        // ===== 发信
        settingsZone.addView(section("发信"));
        attachGeoSwitch = addSwitchRow(settingsZone, "附带坐标", "消息里带上当前位置");
        showGeoSwitch = addSwitchRow(settingsZone, "正文显示坐标",
                "关闭后对方仍能看到地图落点，但邮件正文不带坐标文字");

        staleSpinner = spinner(STALE_LABELS);
        settingsZone.addView(labelledView("落点保留时长", staleSpinner));

        maxLenField = field("2000", InputType.TYPE_CLASS_NUMBER);
        settingsZone.addView(labelled("单封字数上限", maxLenField));

        // ===== 地址簿
        LinearLayout bookHead = new LinearLayout(ctx);
        bookHead.setOrientation(LinearLayout.HORIZONTAL);
        bookHead.setGravity(Gravity.CENTER_VERTICAL);
        bookHead.setPadding(0, dp(18), 0, dp(6));

        TextView bookTitle = new TextView(ctx);
        bookTitle.setText("邮件地址簿");
        bookTitle.setTextColor(C_ACCENT);
        bookTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bookTitle.setLayoutParams(blp);

        Button addBtn = new Button(ctx);
        addBtn.setText("添加");
        addBtn.setAllCaps(false);
        addBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        addBtn.setTextColor(Color.WHITE);
        addBtn.setBackground(roundRect(C_FIELD, dp(6)));
        addBtn.setPadding(dp(14), dp(4), dp(14), dp(4));
        addBtn.setOnClickListener(v -> chooseAddSource());

        bookHead.addView(bookTitle);
        bookHead.addView(addBtn);
        settingsZone.addView(bookHead);

        bookEmpty = new TextView(ctx);
        bookEmpty.setText("还没有地址。点「添加」，从 ATAK 联系人里挑，或直接填对方邮箱。");
        bookEmpty.setTextColor(C_LABEL);
        bookEmpty.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        bookEmpty.setPadding(0, dp(4), 0, dp(8));
        settingsZone.addView(bookEmpty);

        bookList = new LinearLayout(ctx);
        bookList.setOrientation(LinearLayout.VERTICAL);
        settingsZone.addView(bookList);

        TextView foot = new TextView(ctx);
        foot.setText("0.1 仅提供配置与连通性自检；收发消息在 0.2 接入 ATAK 原生会话。");
        foot.setTextColor(0xFF6E6E6E);
        foot.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        foot.setPadding(0, dp(18), 0, 0);
        settingsZone.addView(foot);

        root.addView(settingsZone);

        ScrollView sv = new ScrollView(ctx);
        sv.setFillViewport(true);
        sv.addView(root);
        panel = sv;

        wireListeners();
    }

    private void wireListeners() {
        enableSwitch.setOnCheckedChangeListener((b, checked) -> {
            if (loading) {
                return;
            }
            EmailPrefs.setEnabled(checked);
            refreshEnabledState();
            EmailChatBridge.refresh();
            Toast.makeText(ctx,
                    checked ? "邮件插件已启用" : "邮件插件已关闭",
                    Toast.LENGTH_SHORT).show();
        });

        myEmailField.addTextChangedListener(saver(v -> {
            EmailPrefs.setMyEmail(v);
            applyPresets(v);
        }));
        myNameField.addTextChangedListener(saver(v -> EmailPrefs.setMyName(v)));
        hostField.addTextChangedListener(saver(v -> {
            if (protoSmtp) {
                EmailPrefs.setSmtpHost(v);
            } else {
                EmailPrefs.setImapHost(v);
            }
        }));
        portField.addTextChangedListener(saver(v -> {
            int p = parseInt(v, protoSmtp ? 465 : 993);
            if (protoSmtp) {
                EmailPrefs.setSmtpPort(p);
            } else {
                EmailPrefs.setImapPort(p);
            }
        }));
        authField.addTextChangedListener(saver(EmailPrefs::setAuthCode));
        maxLenField.addTextChangedListener(saver(v -> EmailPrefs.setMaxLen(parseInt(v, 2000))));

        secSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (loading) {
                    return;
                }
                if (protoSmtp) {
                    EmailPrefs.setSmtpSecurity(SEC_OPTIONS[pos]);
                } else {
                    EmailPrefs.setImapSecurity(SEC_OPTIONS[pos]);
                }
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        pollSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (loading) {
                    return;
                }
                EmailPrefs.setPollInterval(POLL_VALUES[pos]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        staleSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (loading) {
                    return;
                }
                EmailPrefs.setMarkerStaleSeconds(STALE_VALUES[pos]);
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        fetchModeSpinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int pos, long id) {
                if (loading) {
                    return;
                }
                EmailPrefs.setFetchMode(FETCH_MODE_VALUES[pos]);
                refreshFetchValueField();
                applyFetchModeUi();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        fetchValueField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                if (loading) {
                    return;
                }
                int n = parseInt(s == null ? "" : s.toString(), 0);
                if (EmailPrefs.FETCH_MODE_DAYS.equals(EmailPrefs.fetchMode())) {
                    EmailPrefs.setFetchDays(n);
                } else {
                    EmailPrefs.setFetchCount(n);
                }
            }
        });

        whitelistSwitch.setOnCheckedChangeListener((b, c) -> {
            if (!loading) {
                EmailPrefs.setWhitelistOnly(c);
            }
        });
        attachGeoSwitch.setOnCheckedChangeListener((b, c) -> {
            if (loading) {
                return;
            }
            EmailPrefs.setAttachGeo(c);
            refreshEnabledState();
        });
        showGeoSwitch.setOnCheckedChangeListener((b, c) -> {
            if (!loading) {
                EmailPrefs.setShowGeoInBody(c);
            }
        });
    }

    // ================================================================== 取值

    private void loadValues() {
        loading = true;

        enableSwitch.setChecked(EmailPrefs.enabled());

        myEmailField.setText(EmailPrefs.myEmail());
        myNameField.setText(EmailPrefs.myName());

        refreshPollStatus();
        whitelistSwitch.setChecked(EmailPrefs.whitelistOnly());
        attachGeoSwitch.setChecked(EmailPrefs.attachGeo());
        showGeoSwitch.setChecked(EmailPrefs.showGeoInBody());
        maxLenField.setText(String.valueOf(EmailPrefs.maxLen()));

        int fetchPos = EmailPrefs.FETCH_MODE_DAYS.equals(EmailPrefs.fetchMode()) ? 1 : 0;
        fetchModeSpinner.setSelection(fetchPos);
        refreshFetchValueField();
        applyFetchModeUi();

        int pollSec = EmailPrefs.pollInterval();
        int pollPos = 0;
        for (int i = 0; i < POLL_VALUES.length; i++) {
            if (POLL_VALUES[i] == pollSec) {
                pollPos = i;
                break;
            }
        }
        pollSpinner.setSelection(pollPos);

        int staleSec = EmailPrefs.markerStaleSeconds();
        int stalePos = 0;
        for (int i = 0; i < STALE_VALUES.length; i++) {
            if (STALE_VALUES[i] == staleSec) {
                stalePos = i;
                break;
            }
        }
        staleSpinner.setSelection(stalePos);

        applyPresets(EmailPrefs.myEmail());
        protoSmtp = true;
        bindServerFields();
        updateTabs();

        loading = false;
    }

    /** 邮箱已填但服务器主机留空时，按域名自动带出 SMTP/IMAP 预设；手填过的不覆盖。 */
    private void applyPresets(String email) {
        if (TextUtils.isEmpty(email) || !email.contains("@")) {
            return;
        }
        if (EmailPrefs.smtpHost().trim().isEmpty()) {
            MailPresets.Server s = MailPresets.smtp(email);
            if (s != null) {
                EmailPrefs.setSmtpHost(s.host);
                EmailPrefs.setSmtpPort(s.port);
                EmailPrefs.setSmtpSecurity(s.security);
            }
        }
        if (EmailPrefs.imapHost().trim().isEmpty()) {
            MailPresets.Server s = MailPresets.imap(email);
            if (s != null) {
                EmailPrefs.setImapHost(s.host);
                EmailPrefs.setImapPort(s.port);
                EmailPrefs.setImapSecurity(s.security);
            }
        }
    }

    /** 把当前协议那一组配置填进输入框。 */
    private void bindServerFields() {
        if (protoSmtp) {
            hostField.setText(EmailPrefs.smtpHost());
            portField.setText(String.valueOf(EmailPrefs.smtpPort()));
            secSpinner.setSelection(indexOf(SEC_OPTIONS, EmailPrefs.smtpSecurity()));
        } else {
            hostField.setText(EmailPrefs.imapHost());
            portField.setText(String.valueOf(EmailPrefs.imapPort()));
            secSpinner.setSelection(indexOf(SEC_OPTIONS, EmailPrefs.imapSecurity()));
        }
        authField.setText(EmailPrefs.authCode());
        testResult.setText("");
    }

    private void updateTabs() {
        tabSmtp.setBackground(roundRect(protoSmtp ? C_ACCENT : C_FIELD, dp(8)));
        tabSmtp.setTextColor(protoSmtp ? 0xFF101010 : C_TEXT);
        tabImap.setBackground(roundRect(protoSmtp ? C_FIELD : C_ACCENT, dp(8)));
        tabImap.setTextColor(protoSmtp ? C_TEXT : 0xFF101010);
        protoHint.setText(protoSmtp
                ? "SMTP 负责发信，常用端口 465（SSL）/ 587（STARTTLS）"
                : "IMAP 负责收信，常用端口 993（SSL）/ 143（STARTTLS）");
    }

    private void refreshEnabledState() {
        boolean on = enableSwitch.isChecked();
        tipDisabled.setVisibility(on ? View.GONE : View.VISIBLE);

        // 子项依赖：主开关关掉后，正文坐标没有意义，弱化但不禁止编辑。
        boolean geo = attachGeoSwitch.isChecked();
        showGeoSwitch.setAlpha(geo ? 1f : 0.45f);
    }

    /** 按当前拉取模式回填数值框（临时屏蔽回写，避免串到另一模式）。 */
    private void refreshFetchValueField() {
        boolean days = EmailPrefs.FETCH_MODE_DAYS.equals(EmailPrefs.fetchMode());
        loading = true;
        fetchValueField.setText(String.valueOf(
                days ? EmailPrefs.fetchDays() : EmailPrefs.fetchCount()));
        loading = false;
    }

    /** 按当前拉取模式更新标签与提示文案。 */
    private void applyFetchModeUi() {
        boolean days = EmailPrefs.FETCH_MODE_DAYS.equals(EmailPrefs.fetchMode());
        fetchValueLabel.setText(days ? "拉取天数（天）" : "拉取数量（封）");
        fetchHint.setText(days
                ? "只保留最近 N 天内的邮件（1–30）；无日期的邮件保留"
                : "首装 / 重置游标时补拉最近 N 封（1–200）");
    }

    // ================================================================== 轮询状态

    private void refreshPollStatus() {
        if (pollStatusView == null) {
            return;
        }
        String s = EmailChatBridge.pollStatus();
        pollStatusView.setText("收信状态：" + s);
        pollStatusView.setTextColor(EmailChatBridge.pollOk() ? C_LABEL : C_ERR);
    }

    // ================================================================== 自检

    private void runProbe() {
        final boolean smtp = protoSmtp;
        final String host = hostField.getText().toString().trim();
        final int port = parseInt(portField.getText().toString(), smtp ? 465 : 993);
        final String sec = SEC_OPTIONS[secSpinner.getSelectedItemPosition()];
        final String user = myEmailField.getText().toString().trim();
        final String pass = authField.getText().toString();

        if (host.isEmpty()) {
            testResult.setTextColor(C_ERR);
            testResult.setText("先填服务器地址");
            return;
        }

        testButton.setEnabled(false);
        testButton.setText("测试中…");
        testResult.setTextColor(C_LABEL);
        testResult.setText((smtp ? "SMTP" : "IMAP") + " 连接中，最多等 10 秒…");

        new Thread(() -> {
            MailProbe.Result r;
            try {
                r = smtp
                        ? MailProbe.testSmtp(host, port, sec, user, pass)
                        : MailProbe.testImap(host, port, sec, user, pass);
            } catch (Throwable t) {
                r = new MailProbe.Result(false, "异常：" + t.getClass().getSimpleName());
            }
            final MailProbe.Result result = r;
            mapView.post(() -> {
                if (panel == null) {
                    return;
                }
                testButton.setEnabled(true);
                testButton.setText("测试连接");
                testResult.setTextColor(result.ok ? C_OK : C_ERR);
                testResult.setText((smtp ? "SMTP：" : "IMAP：") + result.message);
            });
        }, "atak-email-probe").start();
    }

    // ================================================================== 地址簿

    private void renderAddressBook() {
        bookList.removeAllViews();
        List<AddressBook.Entry> all = AddressBook.load();
        List<AddressBook.Entry> list = new java.util.ArrayList<>();
        for (AddressBook.Entry e : all) {
            if (e.isPinned()) {
                list.add(e);
            }
        }
        bookEmpty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);

        for (AddressBook.Entry e : list) {
            LinearLayout row = new LinearLayout(ctx);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(10), dp(8), dp(6), dp(8));
            row.setBackground(roundRect(0xFF262626, dp(8)));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            row.setLayoutParams(rlp);

            LinearLayout texts = new LinearLayout(ctx);
            texts.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            texts.setLayoutParams(tlp);

            TextView name = new TextView(ctx);
            String who = (e.callsign == null || e.callsign.trim().isEmpty())
                    ? e.email : e.callsign;
            name.setText(who);
            name.setTextColor(C_TEXT);
            name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);

            TextView mail = new TextView(ctx);
            mail.setText(e.email + (e.isManual() ? "  ·  手动" : ""));
            mail.setTextColor(C_LABEL);
            mail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);

            texts.addView(name);
            texts.addView(mail);

            TextView chat = new TextView(ctx);
            chat.setText("聊");
            chat.setTextColor(C_ACCENT);
            chat.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            chat.setPadding(dp(12), dp(2), dp(12), dp(2));
            chat.setOnClickListener(v -> EmailChatBridge.openChat(e.uid));

            TextView del = new TextView(ctx);
            del.setText("×");
            del.setTextColor(0xFFEF9A9A);
            del.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
            del.setPadding(dp(12), dp(2), dp(10), dp(2));
            del.setOnClickListener(v -> confirmDelete(e));

            row.addView(texts);
            row.addView(chat);
            row.addView(del);
            row.setOnClickListener(v -> editEntry(e));
            bookList.addView(row);
        }
    }

    private void chooseAddSource() {
        final String[] items = {"从 ATAK 联系人选择", "手动输入邮箱"};
        new AlertDialog.Builder(ctx)
                .setTitle("添加邮件地址")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        pickAtakContact();
                    } else {
                        editEntry(null);
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickAtakContact() {
        List<Contact> all = new ArrayList<>();
        try {
            all = Contacts.getInstance().getAllContacts();
        } catch (Exception ignored) {
        }
        List<String> names = new ArrayList<>();
        final List<Contact> pickable = new ArrayList<>();
        for (Contact c : all) {
            if (c instanceof IndividualContact) {
                String n = c.getName();
                if (n != null && !n.trim().isEmpty()) {
                    names.add(n);
                    pickable.add(c);
                }
            }
        }
        if (names.isEmpty()) {
            Toast.makeText(ctx, "ATAK 联系人列表为空", Toast.LENGTH_SHORT).show();
            return;
        }
        String[] arr = names.toArray(new String[0]);
        new AlertDialog.Builder(ctx)
                .setTitle("选择联系人")
                .setItems(arr, (d, which) -> {
                    Contact c = pickable.get(which);
                    AddressBook.Entry existing = AddressBook.findByUid(c.getUid());
                    editEntry(new AddressBook.Entry(
                            c.getUid(),
                            existing == null ? "" : existing.email,
                            c.getName(),
                            AddressBook.SOURCE_ATAK));
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /** 新建（entry 为 null）或编辑一个地址。 */
    private void editEntry(AddressBook.Entry entry) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(4));

        EditText callField = new EditText(ctx);
        callField.setHint("呼号 / 名称");
        callField.setSingleLine(true);
        callField.setTextColor(C_TEXT);
        callField.setHintTextColor(C_LABEL);

        EditText mailField = new EditText(ctx);
        mailField.setHint("邮箱地址");
        mailField.setSingleLine(true);
        mailField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        mailField.setTextColor(C_TEXT);
        mailField.setHintTextColor(C_LABEL);

        if (entry != null) {
            callField.setText(entry.callsign);
            mailField.setText(entry.email);
        }

        box.addView(callField);
        box.addView(mailField);

        new AlertDialog.Builder(ctx)
                .setTitle(entry == null ? "新增地址" : "编辑地址")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String mail = mailField.getText().toString().trim();
                    if (mail.isEmpty() || !mail.contains("@")) {
                        Toast.makeText(ctx, "邮箱格式不对", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String call = AddressBook.normalizeCall(callField.getText().toString());
                    String uid = entry != null ? entry.uid : AddressBook.syntheticUid(mail);
                    String source = entry != null ? entry.source : AddressBook.SOURCE_MANUAL;
                    AddressBook.upsert(new AddressBook.Entry(uid, mail, call, source));
                    renderAddressBook();
                    EmailChatBridge.syncAddressBook();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void confirmDelete(AddressBook.Entry e) {
        new AlertDialog.Builder(ctx)
                .setTitle("删除地址")
                .setMessage(e.email)
                .setPositiveButton("删除", (d, w) -> {
                    AddressBook.remove(e.uid);
                    renderAddressBook();
                    EmailChatBridge.removeEntry(e.uid);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ================================================================== 小部件

    private TextView section(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(C_ACCENT);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tv.setPadding(0, dp(18), 0, dp(6));
        return tv;
    }

    private View divider() {
        View v = new View(ctx);
        v.setBackgroundColor(C_LINE);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        lp.topMargin = dp(6);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout tabs() {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        rlp.topMargin = dp(2);
        row.setLayoutParams(rlp);

        tabSmtp = new Button(ctx);
        tabSmtp.setText("SMTP 发信");
        tabSmtp.setAllCaps(false);
        tabSmtp.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        l1.rightMargin = dp(4);
        tabSmtp.setLayoutParams(l1);

        tabImap = new Button(ctx);
        tabImap.setText("IMAP 收信");
        tabImap.setAllCaps(false);
        tabImap.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        l2.leftMargin = dp(4);
        tabImap.setLayoutParams(l2);

        tabSmtp.setOnClickListener(v -> switchProto(true));
        tabImap.setOnClickListener(v -> switchProto(false));

        row.addView(tabSmtp);
        row.addView(tabImap);
        return row;
    }

    private void switchProto(boolean smtp) {
        if (protoSmtp == smtp) {
            return;
        }
        protoSmtp = smtp;
        updateTabs();
        loading = true;
        bindServerFields();
        loading = false;
    }

    private EditText field(String hint, int inputType) {
        EditText e = new EditText(ctx);
        e.setHint(hint);
        e.setHintTextColor(C_LABEL);
        e.setTextColor(C_TEXT);
        e.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setBackground(roundRect(C_FIELD, dp(8)));
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        e.setLayoutParams(lp);
        return e;
    }

    private LinearLayout authRow() {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView tv = new TextView(ctx);
        tv.setText("授权码");
        tv.setTextColor(C_LABEL);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setPadding(dp(2), 0, 0, dp(3));

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        fLp.rightMargin = dp(8);
        authField.setLayoutParams(fLp);

        Button readBtn = new Button(ctx);
        readBtn.setText("读取TXT");
        readBtn.setAllCaps(false);
        readBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        readBtn.setTextColor(Color.WHITE);
        readBtn.setBackground(roundRect(C_FIELD, dp(6)));
        readBtn.setPadding(dp(14), dp(4), dp(14), dp(4));
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        readBtn.setLayoutParams(bLp);
        readBtn.setOnClickListener(v -> pickAuthFromTxt());

        row.addView(authField);
        row.addView(readBtn);
        box.addView(tv);
        box.addView(row);
        return box;
    }

    /** 拉起 ATAK 原生文件浏览器，从下载目录选一个 .txt 读授权码。 */
    private void pickAuthFromTxt() {
        File startDir = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS);
        ImportFileBrowserDialog.show(
                "选择授权码文本",
                startDir.getAbsolutePath(),
                new String[]{"txt"},
                new ImportFileBrowserDialog.DialogDismissed() {
                    @Override
                    public void onFileSelected(File f) {
                        readAuthFile(f);
                    }

                    @Override
                    public void onDialogClosed() {
                    }
                },
                ctx);
    }

    private void readAuthFile(File f) {
        if (f == null) {
            return;
        }
        new Thread(() -> {
            String raw;
            try (java.io.InputStream in = new java.io.FileInputStream(f)) {
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                }
                raw = new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (Throwable t) {
                mapView.post(() -> Toast.makeText(ctx,
                        "读取失败：" + t.getClass().getSimpleName(),
                        Toast.LENGTH_SHORT).show());
                return;
            }
            final String code = cleanAuthCode(raw);
            mapView.post(() -> {
                if (code.isEmpty()) {
                    Toast.makeText(ctx, "文件里没识别到可用授权码",
                            Toast.LENGTH_SHORT).show();
                    return;
                }
                authField.setText(code);
                EmailPrefs.setAuthCode(code);
                Toast.makeText(ctx, "已填入授权码（" + code.length() + " 位）",
                        Toast.LENGTH_SHORT).show();
            });
        }, "atak-email-auth-read").start();
    }

    /** 清洗 TXT 内容：去 BOM / 空白 / 包裹引号，冒号前缀只取冒号后段。 */
    static String cleanAuthCode(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.replace("\uFEFF", "");
        s = s.replaceAll("\\s+", "");
        s = s.replaceAll("^[\"'“”‘’「」]+", "");
        s = s.replaceAll("[\"'“”‘’「」]+$", "");
        for (String sep : new String[]{":", "："}) {
            int i = s.lastIndexOf(sep);
            if (i >= 0) {
                s = s.substring(i + 1);
            }
        }
        return s;
    }

    private LinearLayout labelled(String label, View control) {
        return labelledView(label, control);
    }

    private LinearLayout labelledView(String label, View control) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(C_LABEL);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        tv.setPadding(dp(2), 0, 0, dp(3));

        box.addView(tv);
        box.addView(control);
        return box;
    }

    private Spinner spinner(String[] items) {
        Spinner s = new Spinner(ctx);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(
                ctx, android.R.layout.simple_spinner_item, items);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(adapter);
        s.setBackground(roundRect(C_FIELD, dp(8)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lp.bottomMargin = dp(8);
        s.setLayoutParams(lp);
        return s;
    }

    private Switch addSwitchRow(LinearLayout parent, String title, String hint) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        LinearLayout texts = new LinearLayout(ctx);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView t = new TextView(ctx);
        t.setText(title);
        t.setTextColor(C_TEXT);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);

        TextView h = new TextView(ctx);
        h.setText(hint);
        h.setTextColor(C_LABEL);
        h.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);

        texts.addView(t);
        texts.addView(h);

        Switch sw = new Switch(ctx);
        row.addView(texts);
        row.addView(sw);
        parent.addView(row);
        return sw;
    }

    private GradientDrawable roundRect(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v,
                ctx.getResources().getDisplayMetrics()));
    }

    private static int indexOf(String[] arr, String v) {
        if (v != null) {
            for (int i = 0; i < arr.length; i++) {
                if (arr[i].equals(v)) {
                    return i;
                }
            }
        }
        return 0;
    }

    private static int indexOf(int[] arr, int v) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] == v) {
                return i;
            }
        }
        return 0;
    }

    private static int parseInt(String s, int def) {
        try {
            int v = Integer.parseInt(s.trim());
            return v > 0 ? v : def;
        } catch (Exception e) {
            return def;
        }
    }

    private interface StrSetter {
        void set(String v);
    }

    private static TextWatcher saver(final StrSetter setter) {
        return new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                setter.set(s == null ? "" : s.toString());
            }
        };
    }

    // ================================================================== 生命周期

    @Override
    public void onDropDownVisible(boolean v) {
    }

    @Override
    public void onDropDownClose() {
    }

    @Override
    public void onDropDownSizeChanged(double width, double height) {
    }

    @Override
    public void onDropDownSelectionRemoved() {
    }

    @Override
    public void disposeImpl() {
    }
}