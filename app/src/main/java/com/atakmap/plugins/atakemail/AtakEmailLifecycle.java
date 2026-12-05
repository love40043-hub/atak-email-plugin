package com.atakmap.plugins.atakemail;

import com.atak.plugins.impl.AbstractPlugin;
import com.atak.plugins.impl.PluginContextProvider;

import gov.tak.api.plugin.IServiceController;

/**
 * 插件生命周期，由 {@code assets/plugin.xml} 注册。
 */
public class AtakEmailLifecycle extends AbstractPlugin {

    public AtakEmailLifecycle(IServiceController serviceController) {
        super(serviceController,
                new AtakEmailTool(serviceController.getService(
                        PluginContextProvider.class).getPluginContext()),
                new AtakEmailMapComponent());
    }
}