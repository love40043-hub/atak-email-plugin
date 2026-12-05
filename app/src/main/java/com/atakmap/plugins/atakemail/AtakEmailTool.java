package com.atakmap.plugins.atakemail;

import android.content.Context;
import android.graphics.drawable.Drawable;

import com.atak.plugins.impl.AbstractPluginTool;

/**
 * 工具栏图标：点开插件唯一的设置页。
 */
public class AtakEmailTool extends AbstractPluginTool {

    public AtakEmailTool(Context context) {
        super(context,
                context.getString(context.getResources().getIdentifier(
                        "app_name", "string", context.getPackageName())),
                context.getString(context.getResources().getIdentifier(
                        "plugin_description", "string", context.getPackageName())),
                toolbarIcon(context),
                EmailSettingsReceiver.SHOW_SETTINGS);
    }

    private static Drawable toolbarIcon(Context context) {
        try {
            Drawable d = context.getResources().getDrawable(
                    context.getResources().getIdentifier(
                            "ic_atakemail_toolbar", "drawable", context.getPackageName()),
                    context.getTheme());
            if (d != null) {
                d = d.mutate();
                d.clearColorFilter();
            }
            return d;
        } catch (Exception e) {
            return null;
        }
    }
}