package com.cyanbukkit.observer;

import com.cyanbukkit.observer.recording.StateDiffer;
import com.cyanbukkit.observer.recording.TraceRecorder;
import com.cyanbukkit.observer.recording.ServerProjection;
import com.cyanbukkit.observer.recording.ObservationFeed;
import com.cyanbukkit.observer.config.ConfigManager;
import com.cyanbukkit.observer.ui.ObserverHubScreen;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import com.mojang.brigadier.arguments.StringArgumentType;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.argument;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.screen.GameMenuScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.network.ClientConnection;
import net.minecraft.network.NetworkPhase;
import net.minecraft.network.packet.BundlePacket;
import net.minecraft.network.packet.Packet;
import net.minecraft.screen.ScreenTexts;
import net.minecraft.text.Text;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.literal;

public final class ObserverClient implements ClientModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("labs-plugin-observer");
    private static final StateDiffer DIFFER = new StateDiffer();
    private static final AtomicLong ERRORS = new AtomicLong();
    private static volatile TraceRecorder recorder;
    private static volatile ClientConnection recordedConnection;
    // Explicit observation consent is scoped to this connection, never persisted globally.
    private static volatile ClientConnection authorizedObservationConnection;
    private static final ServerProjection SERVER_STATE = new ServerProjection();
    private static final AtomicBoolean ANALYZING = new AtomicBoolean();
    private static final ObservationFeed FEED = new ObservationFeed();
    private static volatile String analysisStatus = "尚未分析";
    private static volatile int aiSummaryBytes;
    private static volatile Path latestReport;
    private record GenerationSelection(Path trace, Path report) { }
    private static volatile GenerationSelection generationSelection;
    private static volatile com.cyanbukkit.observer.generation.PluginGenerationSession generationSession;
    private static volatile String generationTaskSource = "";
    private static final AtomicLong ACTIONS = new AtomicLong();
    private static volatile Path lastTrace;
    private static String role = "unknown";
    private static long lastActionNanos;
    private static long tick;
    private static final java.util.List<net.minecraft.item.ItemStack> CLIENT_SLOTS = new java.util.ArrayList<>();
    private static net.minecraft.item.ItemStack clientCursor = net.minecraft.item.ItemStack.EMPTY;
    private static int clientMenuSync = Integer.MIN_VALUE;
    private static net.minecraft.screen.ScreenHandler clientMenuHandler;
    private static net.minecraft.client.gui.screen.Screen capturedScreen;
    private static final java.util.List<net.minecraft.item.ItemStack> PLAYER_SLOTS = new java.util.ArrayList<>();

    @Override
    public void onInitializeClient() {
        ConfigManager.initialize(FabricLoader.getInstance().getConfigDir());
        registerPauseMenuButton();
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
            dispatcher.register(literal("observe").executes(ctx -> { showHelp(); return 1; })
                .then(literal("help").executes(ctx -> { showHelp(); return 1; }))
                .then(literal("view").executes(ctx -> { openObservations(); return 1; }))
                .then(literal("chat").executes(ctx -> { openAiConversation(); return 1; }))
                .then(literal("start").executes(ctx -> {
                    MinecraftClient client = MinecraftClient.getInstance();
                    if (client.getNetworkHandler() == null) {
                        ctx.getSource().sendError(Text.literal("Join your authorized test world first."));
                        return 0;
                    }
                    try {
                        startRecording(client.getNetworkHandler().getConnection());
                        ctx.getSource().sendFeedback(Text.literal("Recording authorized local observations: " + recorder.path()));
                        return 1;
                    } catch (IOException e) {
                        ctx.getSource().sendError(Text.literal("Cannot open trace: " + e.getMessage())); return 0;
                    }
                }))
                .then(literal("stop").executes(ctx -> {
                    stopRecording(); ctx.getSource().sendFeedback(Text.literal("Recording stopped.")); return 1;
                }))
                .then(literal("mark").executes(ctx -> {
                    TraceRecorder r = recorder;
                    if (r != null) r.record("manual_marker", Map.of("client_tick", tick));
                    ctx.getSource().sendFeedback(Text.literal(r == null ? "Not recording." : "Marker saved."));
                    return r == null ? 0 : 1;
                }))
                .then(literal("settings").executes(ctx -> {
                    MinecraftClient client = MinecraftClient.getInstance();
                    client.execute(() -> client.setScreen(new ObserverHubScreen(client.currentScreen, 5)));
                    return 1;
                }))
                .then(literal("analyze").executes(ctx -> { analyzeLatest(false); return 1; })
                    .then(literal("ai").executes(ctx -> { analyzeLatest(true); return 1; })))
                .then(literal("action").then(argument("label", StringArgumentType.word()).executes(ctx -> {
                    String label = StringArgumentType.getString(ctx, "label");
                    if (!java.util.Set.of("wait", "close_menu", "reconnect", "reset", "probe").contains(label)) {
                        ctx.getSource().sendError(Text.literal("允许标签: wait close_menu reconnect reset probe")); return 0;
                    }
                    markAction(label, Map.of()); return 1;
                })))
                .then(literal("role").then(literal("allowed").executes(ctx -> { role = "allowed"; return 1; }))
                    .then(literal("denied").executes(ctx -> { role = "denied"; return 1; }))
                    .then(literal("unknown").executes(ctx -> { role = "unknown"; return 1; })))
                .then(literal("status").executes(ctx -> {
                    TraceRecorder r = recorder;
                    ctx.getSource().sendFeedback(Text.literal(r == null ? "Not recording." :
                        "Trace: " + r.path() + " | dropped=" + r.dropped() + " | extraction_errors=" + ERRORS.get()
                            + " | item_nbt_errors=" + LocalMenuCapture.captureErrors()
                            + " | writer_error=" + (r.failure() != null)));
                    return 1;
                }))));
        ClientTickEvents.END_CLIENT_TICK.register(ObserverClient::snapshot);
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            authorizedObservationConnection = null;
            stopRecording();
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> { stopRecording(); cancelPluginGeneration(); });
        LOG.info("Labs observer initialized; recording is OFF. Use /observe start only on authorized servers.");
    }

    private static void registerPauseMenuButton() {
        ScreenEvents.AFTER_INIT.register((client, screen, scaledWidth, scaledHeight) -> {
            if (!(screen instanceof GameMenuScreen menu) || !menu.shouldShowMenu()) return;
            var buttons = Screens.getButtons(screen);
            Text exitLabel = ScreenTexts.returnToMenuOrDisconnect(client.isInSingleplayer());
            var exit = buttons.stream()
                    .filter(button -> button.getMessage().equals(exitLabel))
                    .findFirst().orElse(null);
            if (exit == null) return;

            // Share the existing bottom row so small GUI sizes need no extra vertical space.
            // AFTER_INIT runs again on resize/return; each fresh menu gets exactly one entry.
            int originalWidth = exit.getWidth();
            int gap = 8;
            int observerWidth = (originalWidth - gap) / 2;
            exit.setWidth(originalWidth - gap - observerWidth);
            buttons.add(ButtonWidget.builder(Text.literal("观测"), ignored ->
                            client.setScreen(new ObserverHubScreen(screen)))
                    .dimensions(exit.getX() + exit.getWidth() + gap, exit.getY(), observerWidth, exit.getHeight())
                    .build());
        });
    }

    public static synchronized void startRecording(ClientConnection connection) throws IOException {
        if (recorder != null) throw new IOException("A recording is already active");
        DIFFER.reset(); SERVER_STATE.reset(); FEED.reset(); tick = 0; ERRORS.set(0); ACTIONS.set(0); lastActionNanos = 0;
        LocalMenuCapture.resetCaptureErrors();
        CLIENT_SLOTS.clear(); PLAYER_SLOTS.clear(); clientCursor = net.minecraft.item.ItemStack.EMPTY;
        clientMenuSync = Integer.MIN_VALUE; clientMenuHandler = null; capturedScreen = null;
        recordedConnection = connection;
        recorder = new TraceRecorder(observationsDir(), 8192);
        lastTrace = recorder.path();
        generationSelection = null;
        recorder.record("environment", Map.of("protocol", 774, "loader", FabricLoader.getInstance().getModContainer("fabricloader").orElseThrow().getMetadata().getVersion().getFriendlyString(),
                "mod", FabricLoader.getInstance().getModContainer("labs-plugin-observer").orElseThrow().getMetadata().getVersion().getFriendlyString(),
                "java", System.getProperty("java.version")));
    }

    public static synchronized void stopRecording() {
        TraceRecorder old = recorder;
        recorder = null; recordedConnection = null;
        if (old != null) {
            old.record("recorder_stats", Map.of("extraction_errors", ERRORS.get(), "item_nbt_errors", LocalMenuCapture.captureErrors()));
            try { old.close(); LOG.info("Trace closed: {} (dropped={})", old.path(), old.dropped()); }
            catch (IOException e) { LOG.error("Trace could not be fully flushed", e); }
        }
    }

    public static void observe(ClientConnection connection, String direction, String stage, Packet<?> packet) {
        TraceRecorder r = recorder;
        if (r == null || connection != recordedConnection) return;
        try {
            if (connection.getPacketListener() == null || connection.getPacketListener().getPhase() != NetworkPhase.PLAY) return;
            if (packet instanceof BundlePacket<?> bundle) {
                for (Packet<?> child : bundle.getPackets()) observe(connection, direction, stage, child);
                return;
            }
            String id = packet.getPacketType().id().toString();
            Map<String, Object> fields = new LinkedHashMap<>(PacketSummary.fields(packet));
            Map<String, Object> local = new LinkedHashMap<>(PacketSummary.localFields(packet));
            local.put("direction", direction);
            local.put("phase", "PLAY");
            local.put("stage", stage);
            local.put("packet_id", id);
            local.put("parse_status", fields.isEmpty() ? "type_only_payload_not_extracted" : "decoded_fields_with_local_item_nbt");
            r.record("packet", local);
            FEED.record("packet", direction, id, local);
            Map<String, Object> menu = FEED.acceptPacket(direction, id, local);
            if (!menu.isEmpty()) {
                // Full snapshots at lifecycle/content boundaries; slot packets already contain their
                // exact local update, so never duplicate all slots for every incremental packet.
                if (id.endsWith(":open_screen") || id.endsWith(":container_set_content") || id.endsWith(":inventory")
                        || id.endsWith(":container_close") || id.endsWith(":close_screen")) r.record("menu_snapshot", menu);
                else r.record("menu_update", Map.of("local_only", true, "generation", menu.get("generation"),
                        "sync_id", menu.get("sync_id"), "revision", menu.get("revision"), "status", menu.get("status"),
                        "packet_id", id, "source", "see_preceding_packet_for_incremental_fields"));
                FEED.record("menu_snapshot", direction, id, menu);
            }
            if (direction.equals("S2C")) {
                Map<String, Object> changes = SERVER_STATE.accept(id, fields);
                if (!changes.isEmpty()) {
                    Map<String, Object> projection = Map.of("source", "decoded_server_projection", "changes", changes);
                    r.record("server_projection_diff", projection);
                    FEED.record("server_projection_diff", "STATE", id, projection);
                }
            }
        } catch (RuntimeException e) {
            ERRORS.incrementAndGet(); // Observation must never interrupt the game connection.
        }
    }

    public static void setRoleLabel(String value) {
        if (!java.util.Set.of("allowed", "denied", "unknown").contains(value)) throw new IllegalArgumentException("Invalid role label");
        role = value;
    }

    public static void markAction(String action, Map<String, ?> details) {
        TraceRecorder r = recorder;
        if (r == null) return;
        try {
            MinecraftClient client = MinecraftClient.getInstance();
            Map<String, Object> context = new LinkedHashMap<>();
            context.put("role", role);
            if (client.player != null) {
                context.put("main_hand", PacketSummary.localStack(client.player.getMainHandStack()));
                context.put("off_hand", PacketSummary.localStack(client.player.getOffHandStack()));
                context.put("cursor", PacketSummary.localStack(client.player.currentScreenHandler.getCursorStack()));
                context.put("sync_id", client.player.currentScreenHandler.syncId);
                context.put("screen_open", client.currentScreen != null);
                if ("click_slot".equals(action) && details.get("slot") instanceof Number number) {
                    int slot = number.intValue();
                    var slots = client.player.currentScreenHandler.slots;
                    if (slot >= 0 && slot < slots.size()) context.put("clicked_stack", PacketSummary.localStack(slots.get(slot).getStack()));
                }
            }
            context.putAll(details);
            long now = r.elapsedNanos();
            context.put("wait_ms", lastActionNanos == 0 ? 0 : (now - lastActionNanos) / 1_000_000);
            lastActionNanos = now;
            Map<String, Object> fields = Map.of("id", "a" + ACTIONS.incrementAndGet(), "action", action,
                    "context", context, "client_tick", tick, "source", "client_intent");
            r.record("semantic_action", fields);
            FEED.record("semantic_action", "ACTION", action, fields);
        } catch (RuntimeException e) { ERRORS.incrementAndGet(); }
    }

    public static boolean isObservationAuthorized() {
        var handler = MinecraftClient.getInstance().getNetworkHandler();
        return handler != null && handler.getConnection() == authorizedObservationConnection;
    }

    public static void setObservationAuthorized(boolean authorized) {
        var handler = MinecraftClient.getInstance().getNetworkHandler();
        authorizedObservationConnection = authorized && handler != null ? handler.getConnection() : null;
    }

    public static Path lastTrace() { return lastTrace; }
    /** Directory holding every completed JSONL trace; created lazily by the recorder. */
    public static Path observationsDir() {
        return FabricLoader.getInstance().getGameDir().resolve("observations");
    }
    /** Trace currently being written, or null when not recording. */
    public static Path activeTrace() {
        TraceRecorder r = recorder;
        return r == null ? null : r.path();
    }
    public static boolean isRecording() { return recorder != null; }
    public static ObservationFeed feed() { return FEED; }
    public static String analysisStatus() { return analysisStatus; }
    public static int aiSummaryBytes() { return aiSummaryBytes; }
    public static Path latestReport() { return latestReport; }
    public static boolean isAnalyzing() { return ANALYZING.get(); }
    public static Path generationTrace() {
        var selection = generationSelection;
        return selection == null ? null : selection.trace();
    }
    public static Path generationReport() {
        var selection = generationSelection;
        return selection == null ? null : selection.report();
    }
    /** Selection changes never alter running tasks or lastTrace/live recording identity. */
    public static synchronized void selectGenerationTrace(Path trace) {
        generationSelection = trace == null ? null : new GenerationSelection(trace.toAbsolutePath().normalize(), null);
    }
    public static synchronized boolean selectGenerationReport(Path report) {
        var selection = generationSelection;
        if (selection == null || report == null) return false;
        Path normalized = report.toAbsolutePath().normalize();
        if (!normalized.getParent().equals(com.cyanbukkit.observer.generation.GenerationSource
                .reportDirectory(selection.trace()).toAbsolutePath().normalize())) return false;
        generationSelection = new GenerationSelection(selection.trace(), normalized);
        return true;
    }
    public static boolean canGeneratePlugin() {
        var input = generationSelection;
        return input != null && input.report() != null && !isRecording() && !ANALYZING.get();
    }
    public static String generationSource() {
        var input = generationSelection;
        return input == null ? "请选择一个录制文件及其对应的 AI 分析报告。"
                : input.trace().getFileName() + " · AI报告 " + (input.report() == null ? "未选择" : input.report().getFileName());
    }
    public static String generationTaskSource() { return generationTaskSource; }
    public static com.cyanbukkit.observer.generation.PluginGenerationSession.Snapshot generationSnapshot() {
        var session = generationSession;
        return session == null ? null : session.snapshot();
    }
    public static synchronized String startPluginGeneration() {
        if (generationSession != null && generationSession.snapshot().running()) return "已有插件生成任务进行中。";
        if (!canGeneratePlugin()) return "请先停止录制，选择单个 JSONL 及其对应的 AI 分析报告。";
        var config = ConfigManager.get();
        if (!config.enabled || !config.consent) return "请先启用 AI、同意发送脱敏证据并保存。";
        GenerationSelection input = generationSelection;
        try {
            config.validate();
            com.cyanbukkit.observer.config.ApiEndpoint.normalize(config.baseUrl, config.allowLocalhostHttp, config.allowHttp);
            config.resolvedApiKey();
            generationSession = new com.cyanbukkit.observer.generation.PluginGenerationSession(
                    FabricLoader.getInstance().getGameDir().resolve("observations").resolve("generated-plugins"),
                    () -> com.cyanbukkit.observer.generation.GenerationSource.load(
                            observationsDir(), input.trace(), input.report(), config.includeMenuTextForAi), payload -> {
                        var current = ConfigManager.get();
                        // Recheck consent before every charged task, but keep the chosen provider/config stable.
                        if (!current.enabled || !current.consent || (config.includeMenuTextForAi && !current.includeMenuTextForAi))
                            return CompletableFuture.failedFuture(new com.cyanbukkit.observer.ai.AiException("AI 授权已撤回；生成已停止。"));
                        return com.cyanbukkit.observer.ai.OpenAiChatClient.generatePlugin(config, payload);
                    }, () -> {
                        var current = ConfigManager.get();
                        if (!current.enabled || !current.consent || (config.includeMenuTextForAi && !current.includeMenuTextForAi))
                            return CompletableFuture.failedFuture(new com.cyanbukkit.observer.ai.AiException("AI 授权已撤回；生成已停止。"));
                        return com.cyanbukkit.observer.ai.OpenAiChatClient.exploreTrace(
                                config, input.trace(), config.includeMenuTextForAi);
                    }, config.generationMaxConcurrency);
            generationTaskSource = input.trace().getFileName() + " · " + input.report().getFileName();
            generationSession.start();
            return "先核对完整玩法证据和接口，再按依赖调度子代理（最大并发 " + config.generationMaxConcurrency
                    + "），最后统一整合与逐项静态核对（多次请求，可能计费）。";
        } catch (IllegalArgumentException | com.cyanbukkit.observer.ai.AiException e) { return e.getMessage(); }
        catch (RuntimeException e) { return "无法准备生成任务；未运行生成代码。"; }
    }
    public static void cancelPluginGeneration() {
        var session = generationSession;
        if (session != null) session.cancel();
    }
    public static void openObservations() {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> client.setScreen(new ObserverHubScreen(client.currentScreen, 1)));
    }
    public static void openAiConversation() {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> client.setScreen(new ObserverHubScreen(client.currentScreen, 2)));
    }
    private static void showHelp() {
        feedback("/observe start | stop | status | view（实时包/菜单） | chat（AI对话） | settings");
        feedback("/observe analyze（本地长局摘要） | analyze ai（仅发≤16KiB摘要，可能计费）");
        feedback("菜单/槽位自动识别，无需 mark；role 仅标注权限，不改变服务器权限。");
    }

    public static void analyzeLatest(boolean withAi) { analyzeTrace(withAi, null); }

    /** Analyze one finished trace. explicit == null falls back to the newest trace on disk. */
    public static void analyzeTrace(boolean withAi, Path explicit) {
        if (recorder != null) { feedback("先 /observe stop，分析只读取已结束的完整会话。"); return; }
        Path trace = explicit;
        if (trace == null) trace = lastTrace;
        if (trace == null) {
            try (var paths = java.nio.file.Files.list(observationsDir())) {
                trace = paths.filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                        .max(java.util.Comparator.comparing(p -> p.getFileName().toString())).orElse(null);
            } catch (IOException ignored) { }
        }
        if (trace == null) { feedback("没有已完成的轨迹。"); return; }
        if (!java.nio.file.Files.isRegularFile(trace)) { feedback("所选录制文件不存在。"); return; }
        if (!ANALYZING.compareAndSet(false, true)) { feedback("已有分析进行中。"); return; }
        Path input = trace;
        lastTrace = input;
        generationSelection = null;
        com.cyanbukkit.observer.config.ObserverConfig aiConfig = ConfigManager.get();
        analysisStatus = "正在流式扫描轨迹；大文件可能需要片刻…";
        aiSummaryBytes = 0;
        feedback(withAi ? "提取菜单交互时间线，仅发送≤16KiB摘要（可能计费）；菜单文字="
                + (aiConfig.includeMenuTextForAi ? "已授权外发" : "不外发，需在隐私页授权") : "正在提取菜单交互时间线与本地报告；不会调用 AI。");
        CompletableFuture.supplyAsync(() -> {
            try {
                Path output = input.getParent().resolve("analysis").resolve(input.getFileName().toString().replace(".jsonl", ""));
                return com.cyanbukkit.observer.analysis.AnalysisPipeline.analyze(input, output, aiConfig.includeMenuTextForAi);
            } catch (IOException e) { throw new java.util.concurrent.CompletionException(e); }
        }).thenCompose(result -> {
            latestReport = result.reportFile;
            aiSummaryBytes = result.evidenceForAi.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            analysisStatus = "本地报告已保存；AI摘要 " + aiSummaryBytes + " 字节";
            feedback("本地报告已保存: " + result.reportFile + " | AI摘要=" + aiSummaryBytes + "字节");
            if (!withAi) return CompletableFuture.completedFuture(result.reportFile);
            if (result.evidenceForAi.isBlank()) return CompletableFuture.failedFuture(new com.cyanbukkit.observer.ai.AiException(
                    "本地报告已完成，但统计超过16KiB摘要预算；未调用AI。请查看本地报告。"));
            analysisStatus = "正在请求 AI（摘要 " + aiSummaryBytes + " 字节）…";
            return com.cyanbukkit.observer.ai.OpenAiChatClient.analyze(aiConfig, result.evidenceForAi)
                    .thenApply(ai -> {
                        try {
                            Path saved = ai.save(result.reportFile.getParent(), input, result.rawSha256, result.evidenceForAi);
                            synchronized (ObserverClient.class) {
                                if (input.equals(lastTrace) && !isRecording() && generationSelection == null)
                                    generationSelection = new GenerationSelection(input.toAbsolutePath().normalize(), saved.toAbsolutePath().normalize());
                            }
                            return saved;
                        }
                        catch (IOException e) { throw new java.util.concurrent.CompletionException(e); }
                    });
        }).whenComplete((output, failure) -> {
            ANALYZING.set(false);
            if (failure == null) {
                analysisStatus = "分析完成；摘要 " + aiSummaryBytes + " 字节";
                feedback("分析完成: " + output);
            } else {
                Throwable cause = failure;
                while (cause.getCause() != null) cause = cause.getCause();
                String safe = cause instanceof com.cyanbukkit.observer.ai.AiException ? cause.getMessage()
                        : cause instanceof java.nio.file.AccessDeniedException ? "没有轨迹读取或报告写入权限。"
                        : cause instanceof java.nio.file.FileSystemException ? "文件读写失败；检查路径、磁盘空间或文件占用。"
                        : cause instanceof IOException ? safeLocalFailure(cause.getMessage())
                        : "本地分析异常；原始轨迹未修改。请检查资源限制或反馈日志。";
                analysisStatus = safe;
                feedback(safe);
            }
        });
    }

    private static String safeLocalFailure(String message) {
        if (message == null) return "本地分析失败；原始轨迹未修改。";
        // Pipeline messages are controlled constants. Never echo arbitrary paths/parser payloads.
        if (message.startsWith("No explicit complete") || message.startsWith("No complete"))
            return "轨迹缺少完整会话结束标记；请先停止录制。";
        if (message.contains("bounded") || message.contains("limit") || message.contains("exceed") || message.contains("容量"))
            return "轨迹超过安全扫描/研究容量；原始文件未修改。可分次录制或使用长局概览。";
        return "轨迹分析失败：会话格式、完整性或输出写入有问题；原始文件未修改。";
    }

    private static void feedback(String message) {
        MinecraftClient client = MinecraftClient.getInstance();
        client.execute(() -> {
            if (client.player != null) client.player.sendMessage(Text.literal("[Observer] " + message), false);
            else LOG.info("{}", message);
        });
    }

    private static void captureClientMenu(MinecraftClient client, TraceRecorder r) {
        var handler = client.player.currentScreenHandler;
        int count = handler.slots.size();
        boolean reset = clientMenuHandler != handler || clientMenuSync != handler.syncId || CLIENT_SLOTS.size() != count;
        if (reset) { CLIENT_SLOTS.clear(); clientMenuSync = handler.syncId; clientMenuHandler = handler; }
        if (reset || capturedScreen != client.currentScreen) {
            capturedScreen = client.currentScreen;
            Map<String, Object> metadata = new LinkedHashMap<>();
            metadata.put("local_only", true); metadata.put("source", "applied_client_state_may_include_prediction");
            metadata.put("sync_id", handler.syncId); metadata.put("revision", handler.getRevision());
            metadata.put("client_tick", tick); metadata.put("slot_count", count);
            metadata.put("handler_class", handler.getClass().getName());
            metadata.put("screen_type", handler == client.player.playerScreenHandler ? "minecraft:player_inventory"
                    : String.valueOf(net.minecraft.registry.Registries.SCREEN_HANDLER.getId(handler.getType())));
            boolean visible = client.currentScreen instanceof net.minecraft.client.gui.screen.ingame.HandledScreen<?> screen
                    && screen.getScreenHandler() == handler;
            metadata.put("handled_screen_visible", visible);
            if (visible) {
                metadata.put("title_text", PacketSummary.localText(client.currentScreen.getTitle()));
                metadata.put("title_raw", LocalMenuCapture.rawText(client.currentScreen.getTitle()));
            }
            metadata.put("slot_layout", handler.slots.stream().map(slot -> Map.of("slot", slot.id,
                    "inventory_slot", slot.getIndex(), "player_inventory", slot.inventory == client.player.getInventory(),
                    "x", slot.x, "y", slot.y)).toList());
            r.record("client_menu_metadata", metadata);
            FEED.record("client_menu_metadata", "STATE", "client_inventory", metadata);
        }
        java.util.List<Map<String, Object>> changed = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            var stack = handler.slots.get(i).getStack();
            var before = reset ? null : CLIENT_SLOTS.get(i);
            if (reset || !net.minecraft.item.ItemStack.areEqual(before, stack)) {
                Map<String, Object> pair = new LinkedHashMap<>();
                pair.put("slot", handler.slots.get(i).id);
                pair.put("inventory_slot", handler.slots.get(i).getIndex());
                pair.put("player_inventory", handler.slots.get(i).inventory == client.player.getInventory());
                pair.put("before", before == null ? null : PacketSummary.localStack(before));
                pair.put("after", PacketSummary.localStack(stack));
                changed.add(pair);
                if (reset) CLIENT_SLOTS.add(stack.copy()); else CLIENT_SLOTS.set(i, stack.copy());
            }
        }
        boolean cursorChanged = reset || !net.minecraft.item.ItemStack.areEqual(clientCursor, handler.getCursorStack());
        if (!changed.isEmpty() || cursorChanged) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("local_only", true); data.put("source", "applied_client_state_may_include_prediction");
            data.put("sync_id", handler.syncId); data.put("client_tick", tick);
            data.put("slot_count", count); data.put("truncated", false);
            data.put("revision", handler.getRevision()); data.put("slot_index_space", "screen_handler");
            data.put("slot_changes", java.util.Collections.unmodifiableList(changed));
            if (cursorChanged) data.put("cursor", PacketSummary.localStack(handler.getCursorStack()));
            r.record("client_menu_diff", data);
            FEED.record("client_menu_diff", "STATE", "client_inventory", data);
            clientCursor = handler.getCursorStack().copy();
        }
    }

    private static void capturePlayerInventory(MinecraftClient client, TraceRecorder r) {
        var inventory = client.player.getInventory();
        boolean reset = PLAYER_SLOTS.size() != inventory.size();
        if (reset) PLAYER_SLOTS.clear();
        java.util.List<Map<String, Object>> changes = new java.util.ArrayList<>();
        for (int i = 0; i < inventory.size(); i++) {
            var stack = inventory.getStack(i);
            var before = reset ? null : PLAYER_SLOTS.get(i);
            if (reset || !net.minecraft.item.ItemStack.areEqual(before, stack)) {
                Map<String, Object> pair = new LinkedHashMap<>();
                pair.put("slot", i); pair.put("before", before == null ? null : PacketSummary.localStack(before));
                pair.put("after", PacketSummary.localStack(stack)); changes.add(pair);
                if (reset) PLAYER_SLOTS.add(stack.copy()); else PLAYER_SLOTS.set(i, stack.copy());
            }
        }
        if (!changes.isEmpty()) {
            var data = Map.<String, Object>of("local_only", true, "source", "applied_client_state_may_include_prediction",
                    "slot_index_space", "player_inventory", "slot_count", inventory.size(), "client_tick", tick,
                    "slot_changes", java.util.Collections.unmodifiableList(changes));
            r.record("client_inventory_diff", data);
            FEED.record("client_inventory_diff", "STATE", "player_inventory", data);
        }
    }

    private static void snapshot(MinecraftClient client) {
        TraceRecorder r = recorder;
        if (r == null || client.player == null || client.getNetworkHandler() == null
                || client.getNetworkHandler().getConnection() != recordedConnection) return;
        try {
            tick++;
            var handler = client.player.currentScreenHandler;
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("sync_id", handler.syncId);
            state.put("screen_open", client.currentScreen != null);
            state.put("slots", handler.slots.stream().map(slot -> PacketSummary.stack(slot.getStack())).toList());
            state.put("cursor", PacketSummary.stack(handler.getCursorStack()));
            state.put("main_hand", PacketSummary.stack(client.player.getMainHandStack()));
            state.put("off_hand", PacketSummary.stack(client.player.getOffHandStack()));
            state.put("health", client.player.getHealth());
            state.put("food", client.player.getHungerManager().getFoodLevel());
            state.put("selected_slot", client.player.getInventory().getSelectedSlot());
            captureClientMenu(client, r);
            capturePlayerInventory(client, r);
            Map<String, Object> diff = DIFFER.update(state);
            if (!diff.isEmpty()) {
                Map<String, Object> fields = Map.of("client_tick", tick,
                        "source", "client_snapshot_may_include_prediction", "changes", diff);
                r.record("visible_state_diff", fields);
                FEED.record("visible_state_diff", "STATE", "client_snapshot", fields);
            }
        } catch (RuntimeException e) { ERRORS.incrementAndGet(); }
    }
}
