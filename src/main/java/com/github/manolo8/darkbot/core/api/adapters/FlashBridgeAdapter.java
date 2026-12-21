package com.github.manolo8.darkbot.core.api.adapters;

import com.github.manolo8.darkbot.core.BotInstaller;
import com.github.manolo8.darkbot.utils.StartupParams;
import eu.darkbot.api.FlashBridge;
import eu.darkbot.api.managers.ConfigAPI;
import eu.darkbot.api.managers.HeroAPI;
import eu.darkbot.api.managers.HeroItemsAPI;

/**
 * {@link KekkaPlayerAdapter} on FlashBridge, which has the same native methods.
 */
public class FlashBridgeAdapter extends KekkaPlayerAdapter {

    public FlashBridgeAdapter(StartupParams params, FlashBridge flashBridge, BotInstaller botInstaller,
                              HeroItemsAPI heroItems, HeroAPI hero, ConfigAPI config) {
        super(params, flashBridge, botInstaller, heroItems, hero, config);
    }

    @Override
    public String getVersion() {
        return "FlashBridge-" + window.getVersion();
    }

    @Override
    public void reload(boolean useFakeDailyLogin) {
        // No version check: FlashBridge has always had normalReload
        if (useFakeDailyLogin) handler.reload();
        else window.normalReload();
    }
}
