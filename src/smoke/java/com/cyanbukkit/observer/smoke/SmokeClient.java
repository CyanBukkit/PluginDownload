package com.cyanbukkit.observer.smoke;

import com.cyanbukkit.observer.ObserverClient;
import com.cyanbukkit.observer.PacketSummary;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.netty.channel.embedded.EmbeddedChannel;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.NetworkPhase;
import net.minecraft.network.NetworkSide;
import net.minecraft.network.listener.ClientPlayPacketListener;
import net.minecraft.network.packet.c2s.play.HandSwingC2SPacket;
import net.minecraft.network.packet.c2s.play.PlayerInteractItemC2SPacket;
import net.minecraft.network.packet.s2c.play.BundleS2CPacket;
import net.minecraft.network.packet.s2c.play.HealthUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.OpenScreenS2CPacket;
import net.minecraft.network.packet.s2c.play.ScreenHandlerSlotUpdateS2CPacket;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.screen.ScreenHandlerType;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;

/** Development-only harness. Exercises transformed real Minecraft classes, not a remote server. */
public final class SmokeClient implements ClientModInitializer {
    private boolean ran;
    @Override public void onInitializeClient() {
        if (!Boolean.getBoolean("labs.observer.smoke")) return;
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (ran) return;
            ran = true;
            var result = new java.util.LinkedHashMap<String, Object>();
            try {
                runChecks(result);
                result.put("passed", true);
            } catch (Throwable e) {
                result.put("passed", false);
                result.put("error", e.toString());
                e.printStackTrace();
            } finally {
                ObserverClient.stopRecording();
                try {
                    Files.writeString(FabricLoader.getInstance().getGameDir().resolve("smoke-result.json"),
                            new GsonBuilder().setPrettyPrinting().create().toJson(result));
                } catch (Exception e) { throw new RuntimeException(e); }
                client.scheduleStop();
            }
        });
    }

    private void runChecks(Map<String, Object> result) throws Exception {
        var connection = new ClientConnection(NetworkSide.CLIENTBOUND);
        var listener = (ClientPlayPacketListener) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{ClientPlayPacketListener.class}, (proxy, method, args) -> {
                    return switch (method.getName()) {
                        case "getSide" -> NetworkSide.CLIENTBOUND;
                        case "getPhase" -> NetworkPhase.PLAY;
                        case "isConnectionOpen", "accepts" -> true;
                        case "toString" -> "SmokeListener";
                        default -> null;
                    };
                });
        // A decoded-packet fixture has no login/codec pipeline; seed only the PLAY listener.
        // setInitialPacketListener is exclusively for a server HANDSHAKE listener in 1.21.11.
        var listenerField = ClientConnection.class.getDeclaredField("packetListener");
        listenerField.setAccessible(true);
        listenerField.set(connection, listener);
        var channel = new EmbeddedChannel(connection);
        var disconnectedConnection = new ClientConnection(NetworkSide.CLIENTBOUND);
        var health = new HealthUpdateS2CPacket(17.0f, 18, 2.0f);
        var swing = new HandSwingC2SPacket(Hand.MAIN_HAND);
        var use = new PlayerInteractItemC2SPacket(Hand.OFF_HAND, 42, 0, 0);
        var screen = new OpenScreenS2CPacket(3, ScreenHandlerType.GENERIC_9X3, Text.literal("PRIVATE_SERVER_TEXT"));
        var reward = new ItemStack(Items.DIAMOND, 2);
        reward.set(net.minecraft.component.DataComponentTypes.CUSTOM_NAME, Text.literal("菜单奖励"));
        reward.set(net.minecraft.component.DataComponentTypes.LORE,
                new net.minecraft.component.type.LoreComponent(List.of(Text.literal("点击领取奖励"))));
        var customNbt = net.minecraft.nbt.StringNbtReader.readCompound(
                "{plugin:{button:13b,price:1234567890123456789L,values:[I;1,2,3],bytes:[B;1b,-2b],longs:[L;4L,5L]},payload:\"PRIVATE_NBT_MARKER\"}");
        reward.set(net.minecraft.component.DataComponentTypes.CUSTOM_DATA,
                net.minecraft.component.type.NbtComponent.of(customNbt));
        reward.remove(net.minecraft.component.DataComponentTypes.RARITY);
        checkItemNbt(reward, customNbt, result);
        var slot = new ScreenHandlerSlotUpdateS2CPacket(3, 2, 13, reward);
        var contents = new java.util.ArrayList<ItemStack>(java.util.Collections.nCopies(63, ItemStack.EMPTY));
        contents.set(13, reward);
        var full = new net.minecraft.network.packet.s2c.play.InventoryS2CPacket(3, 1, contents, ItemStack.EMPTY);
        check(!PacketSummary.fields(screen).toString().contains("PRIVATE_SERVER_TEXT"), "screen title privacy");
        result.put("privacy_whitelist", true);
        // Build the actual Mod Menu factory screen and verify its widgets initialize.
        var client = net.minecraft.client.MinecraftClient.getInstance();
        var settings = new com.cyanbukkit.observer.ModMenuIntegration().getModConfigScreenFactory().create(null);
        client.setScreen(settings);
        check(settings.children().size() >= 10, "settings widgets created");
        check(!com.cyanbukkit.observer.config.ConfigManager.get().enabled, "AI stays off by default");
        client.setScreen(null);
        result.put("modmenu_settings_screen", true);
        ObserverClient.startRecording(connection);
        try {
            connection.send(swing);
            connection.send(use);
            channel.runPendingTasks();
            channel.writeInbound(health);
            channel.writeInbound(new BundleS2CPacket(List.of(screen, full, slot)));
            ObserverClient.observe(disconnectedConnection, "S2C", "decoded_receive", health);
        } finally {
            ObserverClient.stopRecording();
            channel.finishAndReleaseAll();
        }
        var directory = FabricLoader.getInstance().getGameDir().resolve("observations");
        java.nio.file.Path trace;
        try (var files = Files.list(directory)) {
            trace = files.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                    .max(java.util.Comparator.comparing(p -> p.getFileName().toString())).orElseThrow();
        }
        List<JsonObject> rows = new ArrayList<>();
        for (String line : Files.readAllLines(trace)) rows.add(JsonParser.parseString(line).getAsJsonObject());
        var packets = rows.stream().filter(r -> r.get("kind").getAsString().equals("packet")).toList();
        var ids = packets.stream().map(r -> r.getAsJsonObject("fields").get("packet_id").getAsString()).toList();
        check(packets.size() == 6, "exactly six packet observations; no bundle duplication or other connection leak: " + ids);
        check(packets.stream().filter(r -> r.getAsJsonObject("fields").get("direction").getAsString().equals("C2S")).count() == 2, "send mixin");
        check(packets.stream().filter(r -> r.getAsJsonObject("fields").get("direction").getAsString().equals("S2C")).count() == 4, "receive mixin and bundle expansion");
        check(Files.readString(trace).contains("PRIVATE_SERVER_TEXT"), "local menu title automatically captured without marker");
        var menus = rows.stream().filter(r -> r.get("kind").getAsString().equals("menu_snapshot")).toList();
        check(menus.size() >= 1, "open creates automatic menu snapshot without marker");
        check(ObserverClient.feed().menus().getLast().get("title").equals("PRIVATE_SERVER_TEXT"), "menu retains title across slot update");
        check(((List<?>) ObserverClient.feed().menus().getLast().get("slots")).size() == 63, "all 63 slots including empty slots retained");
        check(ObserverClient.feed().menus().getLast().get("contents_complete").equals(true), "full inventory received");
        check(Files.readString(trace).contains("菜单奖励") && Files.readString(trace).contains("点击领取奖励"), "name and lore captured locally");
        check(ObserverClient.feed().counts().get("S2C") == 4, "live feed receive counters");
        check(ObserverClient.feed().counts().get("C2S") == 2, "live feed send attempt counters");
        var analysis = com.cyanbukkit.observer.analysis.AnalysisPipeline.analyze(trace, directory.resolve("smoke-analysis"));
        check(!Files.readString(analysis.evidenceFile).contains("PRIVATE_SERVER_TEXT"), "local menu text excluded from exported evidence");
        check(!analysis.evidenceForAi.contains("PRIVATE_SERVER_TEXT") && !analysis.evidenceForAi.contains("菜单奖励")
                && !analysis.evidenceForAi.contains("点击领取奖励"), "local menu title/name/lore excluded from AI");
        check(analysis.evidenceForAi.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 16 * 1024, "AI summary bounded to 16KiB");
        check(Files.readString(trace).contains("PRIVATE_NBT_MARKER"), "full NBT saved locally");
        check(!analysis.evidenceForAi.contains("PRIVATE_NBT_MARKER"), "raw NBT excluded from AI");
        result.put("automatic_menu_title_local_only", true);
        result.put("realtime_feed", true);
        result.put("ai_summary_bytes", analysis.evidenceForAi.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        check(rows.getLast().get("dropped").getAsLong() == 0, "no queue drops");
        result.put("minecraft", "1.21.11");
        result.put("scope", "real_client_mixin_embedded_netty_decoded_packets_not_live_server");
        result.put("c2s_packets", 2); result.put("s2c_packets", 4);
        result.put("bundle_expansion", true); result.put("connection_isolation", true);
        result.put("dropped", 0); result.put("packet_ids", ids); result.put("trace", trace.toString());
    }
    private static void checkItemNbt(ItemStack stack, net.minecraft.nbt.NbtCompound custom, Map<String, Object> result) throws Exception {
        var captured = PacketSummary.localStack(stack);
        check(Boolean.TRUE.equals(captured.get("item_data_complete")), "item encoding complete: " + captured.get("capture_errors"));
        var nbt = net.minecraft.nbt.StringNbtReader.readCompound((String) captured.get("item_nbt_snbt"));
        var restored = ItemStack.OPTIONAL_CODEC.parse(net.minecraft.nbt.NbtOps.INSTANCE, nbt).getOrThrow();
        check(ItemStack.areEqual(stack, restored), "item NBT roundtrip including removed component");
        check(custom.equals(net.minecraft.nbt.StringNbtReader.readCompound((String) captured.get("custom_data_snbt"))),
                "custom NBT preserves nested values, long precision and typed arrays");
        check(((List<?>) captured.get("removed_components")).contains("minecraft:rarity"), "removed component retained");
        var empty = PacketSummary.localStack(ItemStack.EMPTY);
        check(Boolean.TRUE.equals(empty.get("item_data_complete")), "empty stack fully captured");
        var large = new ItemStack(net.minecraft.item.Items.STONE);
        var data = new net.minecraft.nbt.NbtCompound(); data.putString("payload", "x".repeat(50000));
        large.set(net.minecraft.component.DataComponentTypes.CUSTOM_DATA, net.minecraft.component.type.NbtComponent.of(data));
        var full = PacketSummary.localStack(large);
        check(data.equals(net.minecraft.nbt.StringNbtReader.readCompound((String) full.get("custom_data_snbt"))),
                "raw NBT not silently cut at UI 32KiB budget");
        result.put("item_nbt_roundtrip", true); result.put("typed_arrays_and_long_precision", true);
        result.put("large_nbt_preserved", true); result.put("removed_components_captured", true);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
