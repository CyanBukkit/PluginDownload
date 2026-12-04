package com.cyanbukkit.observer.smoke;

import com.cyanbukkit.observer.ModMenuIntegration;
import com.cyanbukkit.observer.config.ConfigManager;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.util.ScreenshotRecorder;
import java.nio.file.Files;
import java.util.Map;
import com.google.gson.GsonBuilder;

/** Screenshots of the live in-game Mod Menu configuration, no provider call or key. */
public final class SettingsPreviewClient implements ClientModInitializer {
    private int ticks;
    @Override public void onInitializeClient() {
        if (!Boolean.getBoolean("labs.observer.preview")) return;
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.getOverlay() != null) return;
            ticks++;
            if (ticks == 60) client.setScreen(new ModMenuIntegration().getModConfigScreenFactory().create(null));
            if (ticks == 100) ScreenshotRecorder.saveScreenshot(FabricLoader.getInstance().getGameDir().toFile(), "observer-api-settings.png", client.getFramebuffer(), 1, ignored -> {});
            if (ticks == 120) click(client.currentScreen, "隐私与授权");
            if (ticks == 160) ScreenshotRecorder.saveScreenshot(FabricLoader.getInstance().getGameDir().toFile(), "observer-privacy-settings.png", client.getFramebuffer(), 1, ignored -> {});
            if (ticks == 180) click(client.currentScreen, "观测控制");
            if (ticks == 220) ScreenshotRecorder.saveScreenshot(FabricLoader.getInstance().getGameDir().toFile(), "observer-analysis-settings.png", client.getFramebuffer(), 1, ignored -> {});
            if (ticks == 240) {
                var feed = com.cyanbukkit.observer.ObserverClient.feed();
                feed.reset();
                var item = new java.util.LinkedHashMap<String, Object>();
                item.put("item", "minecraft:iron_sword"); item.put("count", 1); item.put("display_name", "锋利铁剑");
                item.put("lore", java.util.List.of("价格：10 铁锭", "点击购买")); item.put("local_only", true);
                var open = java.util.Map.<String, Object>of("sync_id", 7, "screen_type", "minecraft:generic_9x3", "title", "起床战争 · 道具商店", "local_only", true);
                feed.record("packet", "S2C", "minecraft:open_screen", open);
                feed.record("menu_snapshot", "S2C", "minecraft:open_screen", feed.acceptPacket("S2C", "minecraft:open_screen", open));
                var inventory = java.util.Map.<String, Object>of("sync_id", 7, "revision", 1, "stacks", java.util.List.of(item), "cursor", java.util.Map.of("item", "minecraft:air", "count", 0));
                feed.record("packet", "S2C", "minecraft:container_set_content", inventory);
                feed.record("menu_snapshot", "S2C", "minecraft:container_set_content", feed.acceptPacket("S2C", "minecraft:container_set_content", inventory));
                feed.record("packet", "C2S", "minecraft:container_click", java.util.Map.of("slot", 0, "sync_id", 7, "click_type", "PICKUP"));
                feed.record("visible_state_diff", "STATE", "client_snapshot", java.util.Map.of("source", "client_prediction", "changes", java.util.Map.of("health", java.util.Map.of("before", 20, "after", 18))));
                client.setScreen(new com.cyanbukkit.observer.ui.ObserverHubScreen(client.currentScreen, 1));
            }
            if (ticks == 260) ScreenshotRecorder.saveScreenshot(FabricLoader.getInstance().getGameDir().toFile(), "observer-live-events.png", client.getFramebuffer(), 1, ignored -> {});
            if (ticks == 280) click(client.currentScreen, "最新菜单");
            if (ticks == 300) ScreenshotRecorder.saveScreenshot(FabricLoader.getInstance().getGameDir().toFile(), "observer-menu-details.png", client.getFramebuffer(), 1, ignored -> {});
            if (ticks == 330) {
                try {
                    Files.writeString(FabricLoader.getInstance().getGameDir().resolve("settings-preview-result.json"),
                            new GsonBuilder().setPrettyPrinting().create().toJson(Map.of("scope", "live_minecraft_settings_preview",
                            "ai_default_disabled", !ConfigManager.get().enabled, "no_provider_request", true,
                            "widget_count", client.currentScreen.children().size())));
                } catch (Exception e) { throw new RuntimeException(e); }
                client.scheduleStop();
            }
        });
    }
    private static void click(net.minecraft.client.gui.screen.Screen screen, String label) {
        for (var child : screen.children()) if (child instanceof ButtonWidget button && button.getMessage().getString().equals(label)) { button.onPress(new net.minecraft.client.input.KeyInput(257, 0, 0)); return; }
        throw new IllegalStateException("Missing settings tab " + label);
    }
}
