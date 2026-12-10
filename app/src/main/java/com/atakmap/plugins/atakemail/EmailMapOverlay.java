package com.atakmap.plugins.atakemail;

import android.content.Context;

import com.atakmap.android.maps.MapGroup;
import com.atakmap.android.maps.MapView;
import com.atakmap.android.overlay.DefaultMapGroupOverlay;

/**
 * 邮件对端落点的地图分组 Overlay。
 *
 * <p>必须通过 {@code MapOverlayManager.addOverlay} 注册后，分组才进入 ATAK 渲染
 * 管线；直接往 rootGroup addGroup 的分组不在渲染树里，Marker 不可见（参照天气插件
 * 的踩坑记录）。落点由 {@link EmailChatBridge} 经 {@link #getMarkerGroup()} 增删。</p>
 */
public final class EmailMapOverlay extends DefaultMapGroupOverlay {

    /** 覆盖管理器里父级文件夹的稳定 ID。 */
    public static final String PARENT_ID = "atakemail.overlay";
    /** 本落点分组的稳定 ID。 */
    public static final String OVERLAY_ID = "atakemail.marker";
    /** 分组在覆盖管理器里的显示名。 */
    public static final String GROUP_NAME = "邮件落点";

    public EmailMapOverlay(final MapView mapView, final Context pluginContext) {
        super(mapView,
                OVERLAY_ID,
                getOrCreateGroup(mapView),
                buildIconUri(pluginContext),
                null);
    }

    /** 落点 Marker 挂载的分组。 */
    public MapGroup getMarkerGroup() {
        return getRootGroup();
    }

    private static MapGroup getOrCreateGroup(final MapView mapView) {
        final MapGroup root = mapView.getRootGroup();
        MapGroup group = root.findMapGroup(GROUP_NAME);
        if (group == null) {
            group = root.addGroup(GROUP_NAME);
        }
        return group;
    }

    public static String buildIconUri(final Context pluginContext) {
        return "android.resource://"
                + pluginContext.getPackageName()
                + "/" + R.drawable.ic_atakemail;
    }
}
