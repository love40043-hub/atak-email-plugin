package com.atakmap.plugins.atakemail;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;

/**
 * 插件入口：注册设置页的广播接收器。
 */
public final class AtakEmailMapComponent extends DropDownMapComponent {

    private static final String TAG = "AtakEmail.MapComponent";

    private EmailSettingsReceiver settingsReceiver;

    @Override
    public void onCreate(Context context, Intent intent, MapView view) {
        // 设置存在 ATAK 的 data 目录：插件进程用 ATAK 的 uid，插件包目录不可写。
        EmailPrefs.init(view != null ? view.getContext() : context);

        settingsReceiver = new EmailSettingsReceiver(view);
        AtakBroadcast.DocumentedIntentFilter filter =
                new AtakBroadcast.DocumentedIntentFilter();
        filter.addAction(EmailSettingsReceiver.SHOW_SETTINGS);
        registerDropDownReceiver(settingsReceiver, filter);

        // 邮件 ↔ 原生会话桥：按总开关状态挂接 / 卸载收发链路。
        EmailChatBridge.attach(view != null ? view.getContext() : context, view);

        Log.i(TAG, "email plugin initialized, enabled=" + EmailPrefs.enabled());
    }

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
        EmailChatBridge.detach();
        if (settingsReceiver != null) {
            settingsReceiver.dispose();
            settingsReceiver = null;
        }
    }
}