package com.cyanbukkit.observer;

import com.cyanbukkit.observer.ui.ObserverHubScreen;
import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;

/** Optional Mod Menu entrypoint; normal gameplay does not initialize or contact an AI service. */
public final class ModMenuIntegration implements ModMenuApi {
    @Override public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return parent -> new ObserverHubScreen(parent, 5);
    }
}
