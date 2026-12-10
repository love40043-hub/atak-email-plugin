package com.atakmap.plugins.atakemail;

import android.content.Context;
import android.content.Intent;
import android.util.Log;

import com.atakmap.android.dropdown.DropDownMapComponent;
import com.atakmap.android.ipc.AtakBroadcast;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.overlay.MapOverlayParent;

/**
 * 插件入口：注册设置页的广播接收器。
 */
public final class AtakEmailMapComponent extends DropDownMapComponent {

    private static final String TAG = "AtakEmail.MapComponent";

    private EmailSettingsReceiver settingsReceiver;
    private EmailMapOverlay emailOverlay;

    @Override
    public void onCreate(Context context, Intent intent, MapView view) {
        // prefs/数据库落在 ATAK data 目录（插件进程用 ATAK 的 uid，插件包私有目录不可写）。
        final Context atakCtx = view != null ? view.getContext() : context;
        EmailPrefs.init(atakCtx);
        // 卸载重装后清空残留在宿主目录的旧配置（覆盖安装不清）。
        EmailPrefs.verifyFreshInstall();

        settingsReceiver = new EmailSettingsReceiver(view);
        AtakBroadcast.DocumentedIntentFilter filter =
                new AtakBroadcast.DocumentedIntentFilter();
        filter.addAction(EmailSettingsReceiver.SHOW_SETTINGS);
        registerDropDownReceiver(settingsReceiver, filter);

        // 注册落点分组 Overlay（必须在任何 createMarker 之前完成）。onCreate 传入的
        // context 是插件上下文（Resources 指向插件包），用于解析插件自有 drawable；
        // 存储/Toast 仍走 atakCtx，不能混用。
        final MapOverlayParent parent = MapOverlayParent.getOrAddParent(
                view,
                EmailMapOverlay.PARENT_ID,
                "邮件",
                EmailMapOverlay.buildIconUri(context),
                0,
                false);
        emailOverlay = new EmailMapOverlay(view, context);
        view.getMapOverlayManager().addOverlay(parent, emailOverlay);
        EmailChatBridge.setMarkerOverlay(emailOverlay);
        Log.i(TAG, "marker overlay registered: " + EmailMapOverlay.OVERLAY_ID);

        // 邮件 ↔ 原生会话桥：按总开关状态挂接 / 卸载收发链路。
        EmailChatBridge.attach(atakCtx, view, context);

        Log.i(TAG, "email plugin initialized, enabled=" + EmailPrefs.enabled());
    }

    @Override
    protected void onDestroyImpl(Context context, MapView view) {
        EmailChatBridge.detach();
        EmailChatBridge.setMarkerOverlay(null);
        if (emailOverlay != null) {
            final MapOverlayParent parent = MapOverlayParent.getParent(view, EmailMapOverlay.PARENT_ID);
            if (parent != null) {
                view.getMapOverlayManager().removeOverlay(parent, emailOverlay);
            } else {
                view.getMapOverlayManager().removeOverlay(emailOverlay);
            }
            emailOverlay = null;
        }
        if (settingsReceiver != null) {
            settingsReceiver.dispose();
            settingsReceiver = null;
        }
    }
}