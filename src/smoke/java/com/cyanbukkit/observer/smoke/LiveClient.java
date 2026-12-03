package com.cyanbukkit.observer.smoke;

import com.cyanbukkit.observer.ObserverClient;
import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.TitleScreen;
import net.minecraft.client.gui.screen.multiplayer.ConnectScreen;
import net.minecraft.client.network.ServerAddress;
import net.minecraft.client.network.ServerInfo;
import net.minecraft.item.Items;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.util.Hand;
import net.fabricmc.loader.api.FabricLoader;

/** Development-only authorized localhost experiment driver. Uses normal semantic game actions. */
public final class LiveClient implements ClientModInitializer {
    private final List<Map<String, Object>> cases = new ArrayList<>();
    private final List<Runnable> steps = new ArrayList<>();
    private int index, waitTicks, connectedTicks;
    private long started;
    private boolean connecting, finished, waitForWorld;
    private String variant;
    private int before;
    private String currentCase;
    private final List<String> caseTraces = new ArrayList<>();

    @Override public void onInitializeClient() {
        if (!Boolean.getBoolean("labs.observer.live")) return;
        started = System.nanoTime();
        String[] variants = System.getProperty("labs.observer.variants", "A,B,C").split(",");
        for (String value : variants) plan(value);
        steps.add(this::finish);
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }
    private void tick(MinecraftClient client) {
        if (finished) return;
        try {
            if (System.nanoTime() - started > 600_000_000_000L) throw new IllegalStateException("live experiment exceeded 10 minute budget");
            if (!connecting) { connecting = true; connect(client); return; }
            if (client.player == null || client.getNetworkHandler() == null || client.interactionManager == null) {
                if (waitForWorld) return;
                if (connectedTicks > 0) throw new IllegalStateException("unexpected disconnect during " + currentCase);
                return;
            }
            connectedTicks++;
            if (waitForWorld) { waitForWorld = false; waitTicks = 40; }
            if (connectedTicks < 40) return;
            if (waitTicks-- > 0) return;
            if (index < steps.size()) steps.get(index++).run();
        } catch (Throwable failure) {
            cases.add(Map.of("case", currentCase == null ? "connection" : currentCase, "passed", false, "error", failure.toString()));
            finish();
        }
    }
    private void connect(MinecraftClient client) {
        String address = "127.0.0.1:" + Integer.getInteger("labs.observer.port", 25575);
        var info = new ServerInfo("Authorized Observer Lab", address, ServerInfo.ServerType.OTHER);
        ConnectScreen.connect(new TitleScreen(), client, ServerAddress.parse(address), info, false, null);
    }
    private MinecraftClient client() { return MinecraftClient.getInstance(); }
    private void command(String command) { client().getNetworkHandler().sendChatCommand(command); waitTicks = 30; }
    private void action(Runnable step) { steps.add(step); }
    private void plan(String v) {
        if (v.equals("N")) {
            action(() -> { variant = "N"; beginCase("no_plugin_no_action"); waitTicks = 100; });
            action(() -> { expect(!menu() && diamonds() == 0, "no-plugin idle baseline"); endCase(); });
            action(() -> { beginCase("no_plugin_empty_hand"); use(Hand.MAIN_HAND); });
            action(() -> { expect(!menu() && diamonds() == 0, "no-plugin empty hand has no lab reward"); endCase(); });
            return;
        }
        action(() -> { variant = v; if (!v.equals("R")) command("lab variant " + v); });
        scenario("wrong_item", () -> { client().player.getInventory().setSelectedSlot(1); use(Hand.MAIN_HAND); }, () -> expect(!menu(), "wrong item must not open menu"));
        scenario("offhand", () -> {
            // Swap main/offhand through the normal inventory action, then use the actual compass offhand.
            client().interactionManager.clickSlot(0, 36, 40, SlotActionType.SWAP, client().player);
            waitTicks = 20;
        }, () -> { use(Hand.OFF_HAND); });
        action(() -> { expect(!menu(), "offhand is outside target's main-hand behavior"); endCase(); });
        prepare("denied"); action(() -> command("lab role denied"));
        action(() -> { ObserverClient.setRoleLabel("denied"); beginCase("denied"); use(Hand.MAIN_HAND); });
        action(() -> { expect(!menu(), "denied role must not open menu"); endCase(); });
        prepare("first_and_immediate_repeat");
        action(() -> { beginCase("first_and_immediate_repeat"); use(Hand.MAIN_HAND); });
        action(() -> { expect(menu(), "correct main hand opens menu"); before = diamonds(); click(0); });
        action(() -> { expect(diamonds() == before, "irrelevant slot must not reward"); click(13); });
        action(() -> { expect(diamonds() == before + 1, "first reward"); click(13); });
        action(() -> { expect(diamonds() == before + 1, "immediate repeat blocked"); endCase(); });
        prepare("close_reopen_after_cooldown");
        action(() -> { beginCase("close_reopen_after_cooldown"); use(Hand.MAIN_HAND); });
        action(() -> { expect(menu(), "menu open"); before = diamonds(); click(13); });
        action(() -> { expect(diamonds() == before + 1, "first reward"); ObserverClient.markAction("close_menu", Map.of()); client().player.closeHandledScreen(); waitTicks = 120; });
        action(() -> { ObserverClient.markAction("wait", Map.of("wait_ms", 6000)); use(Hand.MAIN_HAND); });
        action(() -> { expect(menu(), "menu reopens"); click(13); });
        action(() -> { expect(diamonds() == before + (variant.equals("C") ? 2 : 1), "after cooldown repeat distinguishes A/B from C"); endCase(); });
        prepare("reconnect_persistence");
        action(() -> { beginCase("reconnect_persistence"); use(Hand.MAIN_HAND); });
        action(() -> { before = diamonds(); click(13); });
        action(() -> {
            expect(diamonds() == before + 1, "reward before reconnect");
            ObserverClient.markAction("reconnect", Map.of()); ObserverClient.stopRecording();
            client().disconnect(new TitleScreen(), false); waitForWorld = true; connect(client());
        });
        action(() -> { start(); waitTicks = 120; });
        action(() -> { ObserverClient.markAction("wait", Map.of("wait_ms", 6000)); use(Hand.MAIN_HAND); });
        action(() -> { expect(menu(), "menu after reconnect"); click(13); });
        action(() -> { expect(diamonds() == before + (variant.equals("C") ? 2 : 1), "persistent claim state across reconnect"); endCase(); });
    }
    private void scenario(String name, Runnable probe, Runnable check) {
        prepare(name); action(() -> { beginCase(name); probe.run(); }); action(() -> { check.run(); if (!name.equals("offhand")) endCase(); });
    }
    private void prepare(String name) {
        action(() -> { ObserverClient.stopRecording(); command("lab reset"); ObserverClient.setRoleLabel("allowed"); });
    }
    private void beginCase(String name) {
        currentCase = variant + ":" + name;
        caseTraces.clear();
        start();
    }
    private void start() {
        try {
            ObserverClient.startRecording(client().getNetworkHandler().getConnection());
            caseTraces.add(ObserverClient.lastTrace().toString());
        }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    private void endCase() {
        ObserverClient.stopRecording();
        cases.add(Map.of("variant", variant, "case", currentCase, "passed", true,
                "trace", ObserverClient.lastTrace().toString(), "traces", List.copyOf(caseTraces), "diamonds", diamonds()));
        waitTicks = 10;
    }
    private void use(Hand hand) { client().interactionManager.interactItem(client().player, hand); waitTicks = 50; }
    private void click(int slot) {
        client().interactionManager.clickSlot(client().player.currentScreenHandler.syncId, slot, 0, SlotActionType.PICKUP, client().player);
        waitTicks = 50;
    }
    private boolean menu() { return client().player.currentScreenHandler.syncId != 0 && client().player.currentScreenHandler.slots.size() == 63; }
    private int diamonds() {
        int total = 0;
        for (int i = 0; i < client().player.getInventory().size(); i++) {
            var stack = client().player.getInventory().getStack(i);
            if (stack.isOf(Items.DIAMOND)) total += stack.getCount();
        }
        return total;
    }
    private static void expect(boolean condition, String message) { if (!condition) throw new AssertionError(message); }
    private void finish() {
        if (finished) return;
        finished = true; ObserverClient.stopRecording();
        var result = Map.of("scope", "real_fabric_client_loopback_spigot_1.21.11", "passed",
                !cases.isEmpty() && cases.stream().allMatch(c -> Boolean.TRUE.equals(c.get("passed"))),
                "cases", cases, "elapsed_seconds", (System.nanoTime() - started) / 1_000_000_000L,
                "limits", "single trial per scenario; client tick waits not exact server cooldown boundaries; no model truth leakage");
        try {
            Files.writeString(FabricLoader.getInstance().getGameDir().resolve("live-result.json"), new GsonBuilder().setPrettyPrinting().create().toJson(result));
        } catch (Exception e) { throw new RuntimeException(e); }
        client().scheduleStop();
    }
}
