package com.cyanbukkit.observer.ui;

import com.cyanbukkit.observer.ObserverClient;
import com.cyanbukkit.observer.ai.OpenAiChatClient;
import com.cyanbukkit.observer.config.ApiEndpoint;
import com.cyanbukkit.observer.config.ConfigManager;
import com.cyanbukkit.observer.config.ObserverConfig;
import com.cyanbukkit.observer.recording.ObservationFeed;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParser;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.MutableText;
import net.minecraft.text.OrderedText;
import net.minecraft.text.Style;
import net.minecraft.text.Text;

/**
 * Unified observer hub: fixed left sidebar with function buttons, large right content panel.
 * Pages: 0 观测控制 / 1 实时记录 / 2 AI 对话 / 3 录制文件(JSONL) / 4 生成插件 / 5 AI 设置.
 * All former standalone screens are embedded here; opening it never records or sends requests.
 */
public final class ObserverHubScreen extends Screen {
    private static final com.google.gson.Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String[] PAGES = {"观测控制", "实时记录", "AI 对话", "录制文件", "生成插件", "AI 设置"};
    private static final String[] FILTERS = {"重点", "收包", "发包", "状态", "动作", "菜单", "全部"};
    private static final String[] ROLES = {"全部", "系统提示", "发送摘要", "AI 回复"};
    private static final int SIDEBAR_X = 8;
    private static final int SIDEBAR_W = 100;
    private static final long TRACE_SCAN_LINE_CAP = 200_000;

    private final Screen parent;
    private int page;
    private String status = "";

    // ---- page 0: 观测控制 ----
    private boolean recordingAuthorized;

    // ---- page 1: 实时记录 ----
    private int filter;
    private int offset;
    private boolean paused;
    private List<ObservationFeed.Event> held = List.of();
    private List<ObservationFeed.Event> heldImportant = List.of();
    private boolean browsingMenus;
    private List<Map<String, Object>> menuRows = List.of();
    private List<ObservationFeed.Event> visible = List.of();
    private ObservationFeed.Event selected;
    private Map<String, Object> selectedMenu;
    private TextFieldWidget search;
    private String query = "";
    private int detailOffset;
    private boolean menuSlots;
    private Map<String, Object> cachedDetails;
    private int cachedWidth = -1;
    private List<String> cachedLines = List.of();

    // ---- page 2: AI 对话 ----
    private long selectedId = -1;
    private int chatOffset;
    private int roleFilter = 3;
    private boolean followLatest = true;
    private boolean followTail = true;
    private long lastRebuildNanos;
    private OpenAiChatClient.Conversation cachedConversation;
    private int cachedChatWidth = -1;
    private int cachedChatFilter = -1;
    private List<ChatLine> chatLines = List.of();
    private record ChatLine(String text, int color) { }

    // ---- page 3: 录制文件 ----
    private List<TraceFile> traceFiles;
    private int traceOffset;
    private TraceFile selectedTrace;
    private List<String> traceInfo = List.of("点击左侧文件查看详情。");
    private record TraceFile(Path path, String name, long bytes, String modified) { }

    // ---- page 4: 生成插件 ----
    private ButtonWidget genStartButton;
    private ButtonWidget genStopButton;
    private String genStatus = "生成实验性 Bukkit/Paper 源码；不自动编译、安装或运行。";
    private int genOffset;
    private boolean choosingGenerationSource;
    private int generationTraceOffset;
    private int generationReportOffset;
    private List<Path> generationReports = List.of();
    private record GenRow(String text, int color) { }

    // ---- page 5: AI 设置 ----
    private ObserverConfig draft;
    private String temperatureText;
    private String timeoutText;
    private String concurrencyText;
    private int settingsPage;
    private CompletableFuture<String> connectionTest;
    private ButtonWidget testButton;

    public ObserverHubScreen(Screen parent) { this(parent, 0); }

    public ObserverHubScreen(Screen parent, int page) {
        super(Text.literal("Labs 观测器"));
        this.parent = parent;
        this.page = Math.clamp(page, 0, PAGES.length - 1);
        this.recordingAuthorized = ObserverClient.isObservationAuthorized();
    }

    private boolean tooSmall() { return width < 400 || height < 240; }
    private int cx() { return SIDEBAR_X + SIDEBAR_W + 10; }
    private int cw() { return width - cx() - 10; }
    private int listBottom() { return height - 60; }

    @Override protected void init() {
        if (tooSmall()) {
            addDrawableChild(ButtonWidget.builder(Text.literal("关闭 / 调小GUI比例"), b -> close())
                    .dimensions(10, Math.max(0, height - 26), Math.max(1, width - 20), 20).build());
            return;
        }
        for (int i = 0; i < PAGES.length; i++) {
            final int target = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(PAGES[i]), b -> {
                page = target; status = ""; clearAndInit();
            }).dimensions(SIDEBAR_X, 36 + i * 24, SIDEBAR_W, 20).build());
        }
        addDrawableChild(ButtonWidget.builder(Text.literal("关闭"), b -> close())
                .dimensions(SIDEBAR_X, height - 26, SIDEBAR_W, 20).build());
        switch (page) {
            case 0 -> initControl();
            case 1 -> initLive();
            case 2 -> initChat();
            case 3 -> initFiles();
            case 4 -> initGeneration();
            default -> initSettings();
        }
    }

    // ---------- page 0: 观测控制 ----------
    private void initControl() {
        int cx = cx(), cw = cw(), half = (cw - 6) / 2;
        addDrawableChild(ButtonWidget.builder(toggleLabel("确认当前世界/服务器已授权观测", recordingAuthorized), b -> {
            recordingAuthorized = !recordingAuthorized;
            ObserverClient.setObservationAuthorized(recordingAuthorized);
            recordingAuthorized = ObserverClient.isObservationAuthorized();
            b.setMessage(toggleLabel("确认当前世界/服务器已授权观测", recordingAuthorized));
        }).dimensions(cx, 44, cw, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("开始录制"), b -> startRecording())
                .dimensions(cx, 72, half, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("停止录制"), b -> {
            ObserverClient.stopRecording();
            status = "已停止；本地分析只读取已结束的完整会话。";
        }).dimensions(cx + half + 6, 72, half, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("本地分析（不联网）"), b -> analyze(false, null))
                .dimensions(cx, 100, half, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("AI 菜单流程（计费）"), b -> analyze(true, null))
                .dimensions(cx + half + 6, 100, half, 20).build());
    }

    private static Text toggleLabel(String label, boolean value) {
        return Text.literal(label + "：" + (value ? "开启" : "关闭"));
    }

    private void startRecording() {
        if (!recordingAuthorized) { status = "请先明确确认当前世界/服务器允许你进行观测。"; return; }
        if (client.getNetworkHandler() == null || client.player == null) {
            status = "请先加入已获授权的测试世界/服务器。"; return;
        }
        if (ObserverClient.isRecording()) { status = "已在录制中；请勿重复启动。"; return; }
        try {
            ObserverClient.setObservationAuthorized(recordingAuthorized);
            ObserverClient.startRecording(client.getNetworkHandler().getConnection());
            status = "已开始本地观测；完成操作后先停止，再分析。";
            // Return to the world so this screen does not pollute menu observations.
            close();
        } catch (IOException | RuntimeException e) {
            status = "无法开始录制，请检查本地输出目录和游戏连接。";
        }
    }

    private void analyze(boolean withAi, Path explicit) {
        if (ObserverClient.isRecording()) { status = "请先停止录制，分析只读取已结束的完整会话。"; return; }
        if (withAi) {
            ObserverConfig saved = ConfigManager.get();
            if (!saved.enabled || !saved.consent) {
                status = "请在「AI 设置」隐私页启用 AI、同意发送脱敏证据并保存后再分析。"; return;
            }
        }
        ObserverClient.analyzeTrace(withAi, explicit);
        status = withAi ? "已手动请求 AI 分析（可能计费）；请求与回复见「AI 对话」页。"
                : "已请求本地分析（不会联网）；结果见聊天和本地报告。";
        if (withAi) { page = 2; clearAndInit(); }
    }

    private void renderControl(DrawContext ctx) {
        int cx = cx(), cw = cw();
        var counts = ObserverClient.feed().counts();
        Path active = ObserverClient.activeTrace();
        line(ctx, (active == null ? "未录制" : "录制中 → " + active.getFileName()) + "  收=" + counts.getOrDefault("S2C", 0L)
                + " 发=" + counts.getOrDefault("C2S", 0L) + " 状态=" + counts.getOrDefault("STATE", 0L), cx, 132, cw,
                active == null ? 0xFFBBBBBB : 0xFFACEEAC);
        line(ctx, "实时记录 / AI 对话 / 录制文件：用左侧按钮切换查看。", cx, 148, cw, 0xFFBBBBBB);
        line(ctx, "完成AI分析后可到「生成插件」生成源码；任务列表可见，可能多次计费。", cx, 162, cw, 0xFFFFCC77);
        line(ctx, ObserverClient.analysisStatus(), cx, height - 40, cw, 0xFFFFDD88);
        line(ctx, status == null ? "" : status, cx, height - 24, cw, 0xFFFFDD99);
    }

    // ---------- page 1: 实时记录 ----------
    private void initLive() {
        int cx = cx(), cw = cw();
        int bw = Math.max(30, (cw - 18) / 7);
        for (int i = 0; i < FILTERS.length; i++) {
            final int f = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(FILTERS[i]), b -> {
                filter = f; offset = 0; browsingMenus = f == 5; selectedMenu = null; selected = null;
            }).dimensions(cx + i * (bw + 3), 34, bw, 20).build());
        }
        search = new TextFieldWidget(textRenderer, cx, 58, Math.max(80, cw - 176), 20, Text.literal("筛选包名、标题、字段"));
        search.setMaxLength(128);
        search.setText(query);
        search.setChangedListener(v -> { query = v; offset = 0; });
        addDrawableChild(search);
        addDrawableChild(ButtonWidget.builder(Text.literal(paused ? "继续刷新" : "暂停刷新"), b -> {
            paused = !paused;
            if (paused) { held = ObserverClient.feed().snapshot(); heldImportant = ObserverClient.feed().importantSnapshot(); }
            b.setMessage(Text.literal(paused ? "继续刷新" : "暂停刷新"));
        }).dimensions(cx + cw - 172, 58, 82, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("最新菜单"), b -> {
            var menus = ObserverClient.feed().menus();
            if (!menus.isEmpty()) { selectedMenu = menus.getLast(); selected = null; detailOffset = 0; menuSlots = true; }
        }).dimensions(cx + cw - 86, 58, 82, 20).build());
        int bw4 = (cw - 9) / 4;
        String[] labels = {"↑较早", "↓较新", "详情↑", "详情↓"};
        for (int i = 0; i < labels.length; i++) {
            final int action = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(labels[i]), b -> {
                switch (action) {
                    case 0 -> offset += 8;
                    case 1 -> offset = Math.max(0, offset - 8);
                    case 2 -> detailOffset = Math.max(0, detailOffset - 8);
                    default -> detailOffset += 8;
                }
            }).dimensions(cx + i * (bw4 + 3), height - 30, bw4, 20).build());
        }
    }

    private void renderLive(DrawContext ctx) {
        int cx = cx(), cw = cw();
        var counts = ObserverClient.feed().counts();
        line(ctx, (ObserverClient.isRecording() ? "录制中" : "未录制 / 保留最近记录") + "  收=" + counts.getOrDefault("S2C", 0L)
                + " 发=" + counts.getOrDefault("C2S", 0L) + " 状态=" + counts.getOrDefault("STATE", 0L)
                + " · 仅本地，菜单无需Marker", cx, 21, cw, 0xFFBBBBBB);
        boolean important = filter == 0 || filter == 3 || filter == 4 || filter == 5;
        List<ObservationFeed.Event> source = paused ? (important ? heldImportant : held)
                : (important ? ObserverClient.feed().importantSnapshot() : ObserverClient.feed().snapshot());
        List<ObservationFeed.Event> rows = source.stream().filter(this::matches).toList();
        int listW = Math.max(200, (cw - 10) / 2);
        int capacity = Math.max(1, (listBottom() - 84) / 15);
        offset = Math.min(offset, Math.max(0, rows.size() - 1));
        List<ObservationFeed.Event> drawn = new ArrayList<>();
        int y = 84;
        if (browsingMenus) {
            var menus = ObserverClient.feed().menus();
            List<Map<String, Object>> shown = new ArrayList<>();
            offset = Math.min(offset, Math.max(0, menus.size() - 1));
            for (int i = menus.size() - 1 - offset; i >= 0 && shown.size() < capacity; i--) {
                var menu = menus.get(i); shown.add(menu);
                ctx.fill(cx, y - 2, cx + listW, y + 12, menu == selectedMenu ? 0xAA345978 : 0x77303030);
                line(ctx, "菜单#" + menu.get("generation") + " " + menu.get("title") + " [" + menu.get("status") + "]",
                        cx + 3, y, listW - 6, 0xFF9FDBFF);
                y += 15;
            }
            menuRows = shown;
        }
        for (int i = rows.size() - 1 - offset; !browsingMenus && i >= 0 && drawn.size() < capacity; i--) {
            var event = rows.get(i); drawn.add(event);
            boolean active = selected != null && event.sequence() == selected.sequence();
            ctx.fill(cx, y - 2, cx + listW, y + 12, active ? 0xAA345978 : 0x77303030);
            int color = "S2C".equals(event.direction()) ? 0xFF9FDBFF : "C2S".equals(event.direction()) ? 0xFFFFCE8B : 0xFFACEEAC;
            String text = String.format(java.util.Locale.ROOT, "#%d %.2fs %s %s", event.sequence(), event.elapsedNs() / 1e9, label(event), event.summary());
            line(ctx, text, cx + 3, y, listW - 6, color);
            y += 15;
        }
        visible = drawn;
        int dx = cx + listW + 10;
        int dw = width - 10 - dx;
        ctx.fill(dx, 82, width - 10, listBottom(), 0x88222222);
        List<String> details = detailLines(dw - 10);
        detailOffset = Math.min(detailOffset, Math.max(0, details.size() - 1));
        for (int i = detailOffset, n = 0; i < details.size() && n < Math.max(1, (listBottom() - 84) / 11); i++, n++)
            line(ctx, details.get(i), dx + 4, 84 + n * 11, dw - 8, 0xFFE5E5E5);
        line(ctx, "仅保留最近512条界面事件；完整记录仍写JSONL。点击行查看详情，滚轮翻页。", cx, height - 55, cw, 0xFFBBBBBB);
        line(ctx, ObserverClient.analysisStatus(), cx, height - 43, cw, 0xFFFFDD88);
    }

    private boolean matches(ObservationFeed.Event e) {
        boolean kind = switch (filter) {
            case 0 -> !"packet".equals(e.kind()) || !ObservationFeed.isBackgroundPacket(e.packetId());
            case 1 -> "packet".equals(e.kind()) && "S2C".equals(e.direction());
            case 2 -> "packet".equals(e.kind()) && "C2S".equals(e.direction());
            case 3 -> e.kind().endsWith("_diff") || "client_menu_metadata".equals(e.kind());
            case 4 -> "semantic_action".equals(e.kind());
            case 5 -> "menu_snapshot".equals(e.kind());
            default -> true;
        };
        return kind && (query.isBlank() || (e.packetId() + " " + e.summary()).toLowerCase(java.util.Locale.ROOT).contains(query.toLowerCase(java.util.Locale.ROOT)));
    }

    private static String label(ObservationFeed.Event e) {
        if ("menu_snapshot".equals(e.kind())) return "菜单";
        if ("semantic_action".equals(e.kind())) return "动作";
        return "S2C".equals(e.direction()) ? "收" : "C2S".equals(e.direction()) ? "发(尝试)" : "状态";
    }

    private List<String> detailLines(int maxWidth) {
        Map<String, Object> data = selectedMenu != null ? selectedMenu : selected == null ? null : selected.details();
        if (data == null) return List.of("点击左侧记录，或点「最新菜单」。", "收包=解码后；发包=写入尝试。", "客户端状态可能含本地预测。", "菜单可读详情本地保存。", "AI文字外发需隐私页另行授权。", "提示：显示截断不等于数据不存在；", "使用详情↑↓查看长字段。标题为纯文本展示。 ");
        if (data == cachedDetails && maxWidth == cachedWidth) return cachedLines;
        cachedDetails = data; cachedWidth = maxWidth;
        List<String> out = new ArrayList<>();
        if (selected != null) out.add("#" + selected.sequence() + " " + selected.kind() + " " + selected.packetId());
        if (menuSlots) {
            out.add("标题：" + data.getOrDefault("title", "未知"));
            out.add("sync=" + data.getOrDefault("sync_id", "?") + " · " + data.getOrDefault("status", "未知")
                    + " · 槽=" + data.getOrDefault("slot_count", "?") + " · 截断=" + data.getOrDefault("truncated", false));
            if (data.get("slots") instanceof List<?> slots) for (Object value : slots) {
                if (!(value instanceof Map<?, ?> entry)) continue;
                Object slot = entry.get("slot");
                if (!Boolean.TRUE.equals(entry.get("known"))) { out.add("槽 " + slot + "：未知（非空物品）"); continue; }
                if (!(entry.get("stack") instanceof Map<?, ?> stack)) continue;
                Object count = stack.get("count");
                if (count instanceof Number n && n.intValue() == 0) continue;
                out.add("槽 " + slot + "：" + stack.get("display_name") + " ×" + count);
                out.add("  " + stack.get("item"));
                if (stack.get("lore") instanceof List<?> lore) for (Object loreLine : lore) {
                    String rest = "  " + String.valueOf(loreLine);
                    while (!rest.isEmpty()) {
                        String part = textRenderer.trimToWidth(rest, Math.max(8, maxWidth));
                        if (part.isEmpty()) part = rest.substring(0, 1);
                        out.add(part); rest = rest.substring(part.length());
                    }
                }
            }
            out.add("物品数据完整=" + data.getOrDefault("item_data_complete", false) + "（不等于槽位覆盖完整）");
            out.add("--- 本地字段（含空槽、组件和NBT；界面副本可能截断） ---");
        }
        String json = JSON.toJson(data);
        for (String raw : json.split("\\R")) {
            String rest = raw;
            if (rest.isEmpty()) { out.add(""); continue; }
            while (!rest.isEmpty()) {
                String part = textRenderer.trimToWidth(rest, Math.max(8, maxWidth));
                if (part.isEmpty()) part = rest.substring(0, 1);
                out.add(part); rest = rest.substring(part.length());
                if (out.size() >= 4096) { out.add("界面详情行数达到4096上限；完整字段请看本地JSONL。"); cachedLines = List.copyOf(out); return cachedLines; }
            }
        }
        cachedLines = List.copyOf(out);
        return cachedLines;
    }

    // ---------- page 2: AI 对话 ----------
    private void initChat() {
        int cx = cx(), cw = cw();
        int bw = (cw - 16) / 5;
        for (int i = 0; i < ROLES.length; i++) {
            final int role = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(ROLES[i]), b -> {
                roleFilter = role; chatOffset = 0; followTail = role == 3;
            }).dimensions(cx + i * (bw + 4), 34, bw, 20).build());
        }
        addDrawableChild(ButtonWidget.builder(Text.literal("停止请求"), b -> OpenAiChatClient.cancelConversation(selectedId))
                .dimensions(cx + 4 * (bw + 4), 34, bw, 20).build());
        String[] nav = {"上一请求", "下一请求", "上一页", "下一页", "到末尾"};
        for (int i = 0; i < nav.length; i++) {
            final int action = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(nav[i]), b -> {
                switch (action) {
                    case 0 -> selectRelative(-1);
                    case 1 -> selectRelative(1);
                    case 2 -> { followTail = false; chatOffset = Math.max(0, chatOffset - chatCapacity()); }
                    case 3 -> { followTail = false; chatOffset += chatCapacity(); }
                    default -> { followTail = true; chatOffset = Integer.MAX_VALUE; }
                }
            }).dimensions(cx + i * (bw + 4), height - 30, bw, 20).build());
        }
    }

    private int chatBoxBottom() { return height - 58; }
    private int chatCapacity() { return Math.max(1, (chatBoxBottom() - 85) / 11); }

    private void selectRelative(int direction) {
        var history = OpenAiChatClient.conversations();
        if (history.isEmpty()) return;
        int index = history.size() - 1;
        for (int i = 0; i < history.size(); i++) if (history.get(i).id() == selectedId) { index = i; break; }
        int next = Math.clamp(index + direction, 0, history.size() - 1);
        selectedId = history.get(next).id();
        followLatest = next == history.size() - 1;
        followTail = roleFilter == 3;
        chatOffset = 0;
    }

    private void renderChat(DrawContext ctx) {
        int cx = cx(), cw = cw();
        var history = OpenAiChatClient.conversations();
        OpenAiChatClient.Conversation current = history.stream().filter(c -> c.id() == selectedId).findFirst().orElse(null);
        if ((current == null || followLatest) && !history.isEmpty()) {
            current = history.getLast();
            if (selectedId != current.id()) { selectedId = current.id(); chatOffset = 0; }
        }
        String heading = current == null ? "尚无请求；从「观测控制」页手动发起 AI 分析。"
                : "#" + current.id() + " " + current.type() + " · " + current.model() + " · " + current.requestedAt();
        line(ctx, heading, cx, 58, cw, 0xFF9FDBFF);
        line(ctx, current == null ? ObserverClient.analysisStatus() : current.status(), cx, 70, cw, 0xFFFFDD88);
        rebuildChat(current, cw - 22);
        if (followTail) chatOffset = Math.max(0, chatLines.size() - chatCapacity());
        chatOffset = Math.clamp(chatOffset, 0, Math.max(0, chatLines.size() - chatCapacity()));
        ctx.fill(cx, 82, width - 10, chatBoxBottom(), 0x99222222);
        ctx.enableScissor(cx, 82, width - 10, chatBoxBottom());
        for (int n = 0; n < chatCapacity() && chatOffset + n < chatLines.size(); n++) {
            ChatLine chatLine = chatLines.get(chatOffset + n);
            line(ctx, chatLine.text(), cx + 6, 85 + n * 11, cw - 22, chatLine.color());
        }
        ctx.disableScissor();
        line(ctx, "最近8次请求 · " + (chatLines.isEmpty() ? 0 : chatOffset + 1) + "/" + chatLines.size()
                + "行 · " + (followTail ? "跟随回复" : "浏览历史") + " · 不显示Key · 滚轮翻页", cx, height - 52, cw, 0xFFAAAAAA);
    }

    private void rebuildChat(OpenAiChatClient.Conversation conversation, int maxWidth) {
        if (cachedConversation == conversation && cachedChatWidth == maxWidth && cachedChatFilter == roleFilter) return;
        long now = System.nanoTime();
        if (conversation != null && conversation.pending() && cachedConversation != null && cachedConversation.id() == conversation.id()
                && cachedChatWidth == maxWidth && cachedChatFilter == roleFilter
                && now - lastRebuildNanos < java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(150)) return;
        lastRebuildNanos = now;
        cachedConversation = conversation; cachedChatWidth = maxWidth; cachedChatFilter = roleFilter;
        ArrayList<ChatLine> out = new ArrayList<>();
        if (conversation == null) {
            out.add(new ChatLine("本页面不会自动发送请求。", 0xFFE5E5E5));
            out.add(new ChatLine("请求前：保存配置，启用 AI 并同意证据外发。", 0xFFE5E5E5));
            out.add(new ChatLine("HTTP 需明确授权，Key 和证据将以明文传输。", 0xFFFFCC77));
        } else {
            out.add(new ChatLine(conversation.parameters(), 0xFFAAAAAA));
            for (var message : conversation.messages()) {
                boolean show = switch (roleFilter) {
                    case 1 -> "system".equals(message.role());
                    case 2 -> "user".equals(message.role());
                    case 3 -> "assistant".equals(message.role()) || "error".equals(message.role());
                    default -> true;
                };
                if (!show) continue;
                int color = switch (message.role()) {
                    case "system" -> 0xFFBBBBBB;
                    case "user" -> 0xFF9FDBFF;
                    case "assistant" -> 0xFFACEEAC;
                    default -> 0xFFFFAA88;
                };
                String label = switch (message.role()) {
                    case "system" -> "系统提示";
                    case "user" -> "发送内容（实际消息，非原始轨迹）";
                    case "assistant" -> "AI 回复（未经人工验证）";
                    default -> "请求错误";
                };
                out.add(new ChatLine("--- " + label + " ---", color));
                if (!wrapChat(out, message.content(), maxWidth, color)) break;
                out.add(new ChatLine("", color));
            }
        }
        chatLines = List.copyOf(out);
    }

    private boolean wrapChat(ArrayList<ChatLine> out, String text, int maxWidth, int color) {
        for (String raw : text.replace("\t", "    ").split("\\R", -1)) {
            String rest = raw;
            if (rest.isEmpty()) out.add(new ChatLine("", color));
            while (!rest.isEmpty()) {
                if (out.size() >= 12000) {
                    out.add(new ChatLine("显示达到12000行上限；分析全文仍保存在本地报告。", 0xFFFFCC77));
                    return false;
                }
                String part = textRenderer.trimToWidth(rest, Math.max(8, maxWidth));
                if (part.isEmpty()) part = rest.substring(0, Character.charCount(rest.codePointAt(0)));
                out.add(new ChatLine(part, color));
                rest = rest.substring(part.length());
            }
        }
        return true;
    }

    // ---------- page 3: 录制文件 ----------
    private void initFiles() {
        int cx = cx(), cw = cw();
        if (traceFiles == null) reloadTraceFiles();
        addDrawableChild(ButtonWidget.builder(Text.literal("刷新列表"), b -> {
            reloadTraceFiles(); selectedTrace = null; traceInfo = List.of("点击左侧文件查看详情。");
        }).dimensions(cx + cw - 84, 32, 84, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("本地分析此文件"), b -> analyzeSelected(false))
                .dimensions(cx + cw - 254, height - 30, 124, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("AI 分析此文件（计费）"), b -> analyzeSelected(true))
                .dimensions(cx + cw - 126, height - 30, 126, 20).build());
    }

    private void analyzeSelected(boolean withAi) {
        if (selectedTrace == null) { status = "先在左侧选择一个录制文件。"; return; }
        if (ObserverClient.activeTrace() != null && ObserverClient.activeTrace().equals(selectedTrace.path())) {
            status = "该文件正在录制中；请先停止录制再分析。"; return;
        }
        analyze(withAi, selectedTrace.path());
    }

    private void reloadTraceFiles() {
        List<TraceFile> out = new ArrayList<>();
        Path dir = ObserverClient.observationsDir();
        if (Files.isDirectory(dir)) {
            try (var stream = Files.list(dir)) {
                for (Path p : stream.filter(p -> p.getFileName().toString().endsWith(".jsonl"))
                        .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList()) {
                    String modified = TIME.format(Files.getLastModifiedTime(p).toInstant().atZone(ZoneId.systemDefault()));
                    out.add(new TraceFile(p, p.getFileName().toString(), Files.size(p), modified));
                }
            } catch (IOException e) {
                status = "无法读取录制目录。";
            }
        }
        traceFiles = out;
        traceOffset = 0;
    }

    private void selectTrace(TraceFile file) {
        selectedTrace = file;
        List<String> info = new ArrayList<>();
        info.add("文件：" + file.name());
        info.add("大小：" + formatSize(file.bytes) + " · 修改：" + file.modified());
        Path active = ObserverClient.activeTrace();
        if (active != null && active.equals(file.path())) info.add("● 正在录制此文件（需先停止再分析）");
        else if (file.path().equals(ObserverClient.lastTrace())) info.add("● 最近使用 / 完成的录制");
        try (BufferedReader reader = Files.newBufferedReader(file.path(), StandardCharsets.UTF_8)) {
            Map<String, Long> kinds = new LinkedHashMap<>();
            String first = null;
            String last = null;
            long count = 0;
            boolean capped = false;
            String row;
            while ((row = reader.readLine()) != null) {
                if (count >= TRACE_SCAN_LINE_CAP) { capped = true; break; }
                count++;
                if (first == null) first = row;
                last = row;
                int key = row.indexOf("\"kind\":\"");
                if (key >= 0) {
                    int end = row.indexOf('"', key + 8);
                    if (end > key + 8) kinds.merge(row.substring(key + 8, end), 1L, Long::sum);
                }
            }
            info.add("事件行数：" + count + (capped ? "+（界面统计已达上限，文件完整）" : ""));
            if (first != null) {
                try {
                    var head = JsonParser.parseString(first).getAsJsonObject();
                    if (head.has("session")) info.add("会话ID：" + head.get("session").getAsString());
                } catch (RuntimeException ignored) { }
            }
            if (!kinds.isEmpty()) {
                StringBuilder summary = new StringBuilder("事件类型：");
                kinds.entrySet().stream().limit(10).forEach(e -> summary.append(e.getKey()).append('=').append(e.getValue()).append(' '));
                if (kinds.size() > 10) summary.append("…共").append(kinds.size()).append("类");
                info.add(summary.toString());
            }
            if (first != null) info.add("首行：" + abbreviate(first));
            if (last != null && !last.equals(first)) info.add("末行：" + abbreviate(last));
            if (last != null && !last.contains("session_end")) info.add("⚠ 未见 session_end 结束标记；可能是未正常停止的录制。");
        } catch (IOException e) {
            info.add("读取失败；文件可能被占用或已移动。");
        }
        traceInfo = List.copyOf(info);
    }

    private static String abbreviate(String line) {
        return line.length() <= 220 ? line : line.substring(0, 220) + "…";
    }

    private static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return (bytes / 1024) + " KB";
        return String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }

    private void renderFiles(DrawContext ctx) {
        int cx = cx(), cw = cw();
        line(ctx, "本地目录 observations/ · 共 " + traceFiles.size() + " 个录制 · 点击文件查看，新→旧排序",
                cx, 38, cw - 96, 0xFFBBBBBB);
        int listW = Math.max(210, (cw - 10) * 2 / 5);
        int capacity = Math.max(1, (listBottom() - 56) / 14);
        traceOffset = Math.clamp(traceOffset, 0, Math.max(0, traceFiles.size() - capacity));
        Path active = ObserverClient.activeTrace();
        int y = 56;
        for (int i = traceOffset; i < traceFiles.size() && i < traceOffset + capacity; i++) {
            TraceFile file = traceFiles.get(i);
            boolean isSelected = file == selectedTrace;
            ctx.fill(cx, y - 2, cx + listW, y + 11, isSelected ? 0xAA345978 : 0x77303030);
            boolean recording = active != null && active.equals(file.path());
            String name = (recording ? "● " : "") + file.name().replace(".jsonl", "");
            line(ctx, name, cx + 3, y, listW - 56, recording ? 0xFFFFCE8B : isSelected ? 0xFF9FDBFF : 0xFFE5E5E5);
            String size = formatSize(file.bytes);
            ctx.drawTextWithShadow(textRenderer, size, cx + listW - textRenderer.getWidth(size) - 4, y, 0xFFAAAAAA);
            y += 14;
        }
        if (traceFiles.isEmpty())
            line(ctx, "暂无录制文件；在「观测控制」页授权并开始录制。", cx + 3, y, listW - 6, 0xFFBBBBBB);
        int dx = cx + listW + 10;
        int dw = width - 10 - dx;
        ctx.fill(dx, 54, width - 10, listBottom(), 0x88222222);
        int lineY = 58;
        for (String info : traceInfo) {
            String rest = info;
            while (!rest.isEmpty() && lineY < listBottom() - 10) {
                String part = textRenderer.trimToWidth(rest, Math.max(8, dw - 10));
                if (part.isEmpty()) part = rest.substring(0, 1);
                int color = info.startsWith("⚠") ? 0xFFFFCC77 : info.startsWith("●") ? 0xFFACEEAC : 0xFFE5E5E5;
                line(ctx, part, dx + 4, lineY, dw - 8, color);
                rest = rest.substring(part.length());
                lineY += 11;
            }
        }
        line(ctx, status == null ? "" : status, cx, height - 44, cw, 0xFFFFDD99);
    }

    // ---------- page 4: 生成插件 ----------
    private void initGeneration() {
        int cx = cx(), cw = cw();
        if (choosingGenerationSource) { initGenerationSourcePicker(); return; }
        int bw = (cw - 12) / 3;
        genStartButton = addDrawableChild(ButtonWidget.builder(Text.literal("生成插件（多次计费）"), b -> {
            genStatus = ObserverClient.startPluginGeneration(); genOffset = 0;
        }).dimensions(cx, 60, bw, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("选择录制文件 + 对应 AI 报告"), b -> {
            choosingGenerationSource = true; reloadTraceFiles(); reloadGenerationReports(); clearAndInit();
        }).dimensions(cx, 34, cw, 20).build());
        genStopButton = addDrawableChild(ButtonWidget.builder(Text.literal("停止全部子代理"), b -> {
            ObserverClient.cancelPluginGeneration(); genStatus = "已请求停止；已生成文件保留。";
        }).dimensions(cx + bw + 6, 60, bw, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("查看 AI 请求"), b -> { page = 2; clearAndInit(); })
                .dimensions(cx + 2 * (bw + 6), 60, bw, 20).build());
        int half = (cw - 6) / 2;
        addDrawableChild(ButtonWidget.builder(Text.literal("上一页"), b -> genOffset = Math.max(0, genOffset - genCapacity()))
                .dimensions(cx, height - 30, half, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("下一页"), b -> genOffset += genCapacity())
                .dimensions(cx + half + 6, height - 30, half, 20).build());
    }

    private int genBoxBottom() { return height - 54; }
    private int genCapacity() { return Math.max(1, (genBoxBottom() - 124) / 12); }

    private void initGenerationSourcePicker() {
        genStartButton = null; genStopButton = null;
        int half = (cw() - 6) / 2;
        addDrawableChild(ButtonWidget.builder(Text.literal("刷新文件 / 报告"), b -> {
            reloadTraceFiles(); reloadGenerationReports();
        }).dimensions(cx(), 34, half, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("返回生成任务"), b -> {
            choosingGenerationSource = false; clearAndInit();
        }).dimensions(cx() + half + 6, 34, half, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("使用所选配对"), b -> {
            if (ObserverClient.generationTrace() == null || ObserverClient.generationReport() == null) {
                genStatus = "请选择一个录制及其对应的 AI 报告。"; return;
            }
            genStatus = "已选择单个来源；点击生成后会校验并重新读取该录制。";
            choosingGenerationSource = false; clearAndInit();
        }).dimensions(cx(), height - 30, cw(), 20).build());
    }

    private void reloadGenerationReports() {
        generationReportOffset = 0;
        Path trace = ObserverClient.generationTrace();
        try {
            generationReports = trace == null ? List.of() : com.cyanbukkit.observer.generation.GenerationSource.reports(trace);
        } catch (IOException | RuntimeException e) { generationReports = List.of(); genStatus = "无法读取对应分析目录。"; }
    }

    private int generationPickerCapacity() { return Math.max(1, (height - 124) / 24); }

    private void renderGenerationSourcePicker(DrawContext ctx) {
        int half = (cw() - 8) / 2, right = cx() + half + 8, bottom = height - 48;
        line(ctx, "1. 单个原始录制 JSONL", cx(), 61, half, 0xFF9FDBFF);
        line(ctx, "2. 该录制的 AI 报告", right, 61, half, 0xFF9FDBFF);
        int capacity = generationPickerCapacity();
        generationTraceOffset = Math.clamp(generationTraceOffset, 0, Math.max(0, traceFiles.size() - capacity));
        generationReportOffset = Math.clamp(generationReportOffset, 0, Math.max(0, generationReports.size() - capacity));
        ctx.fill(cx(), 74, cx() + half, bottom, 0x88222222);
        ctx.fill(right, 74, width - 10, bottom, 0x88222222);
        Path trace = ObserverClient.generationTrace(), report = ObserverClient.generationReport();
        for (int n = 0; n < capacity && n + generationTraceOffset < traceFiles.size(); n++) {
            TraceFile file = traceFiles.get(n + generationTraceOffset);
            int y = 76 + n * 24;
            boolean chosen = file.path().toAbsolutePath().normalize().equals(trace);
            ctx.fill(cx(), y - 2, cx() + half, y + 20, chosen ? 0xAA345978 : 0x77303030);
            String name = file.name().replace(".jsonl", "");
            String time = name.length() >= 19 ? name.substring(0, 19) : name;
            String id = name.length() > 19 ? name.substring(Math.max(19, name.length() - 8)) : "";
            line(ctx, (chosen ? "[已选] " : "") + time, cx() + 3, y, half - 6, 0xFFE5E5E5);
            line(ctx, "ID " + id + " · " + formatSize(file.bytes()), cx() + 3, y + 11, half - 6, 0xFFAAAAAA);
        }
        for (int n = 0; n < capacity && n + generationReportOffset < generationReports.size(); n++) {
            Path file = generationReports.get(n + generationReportOffset);
            int y = 76 + n * 24;
            boolean chosen = file.toAbsolutePath().normalize().equals(report);
            ctx.fill(right, y - 2, width - 10, y + 20, chosen ? 0xAA345978 : 0x77303030);
            String name = file.getFileName().toString();
            String time = name;
            try {
                long timestamp = Long.parseLong(name.split("-", 3)[1]);
                time = TIME.format(java.time.Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()));
            } catch (RuntimeException ignored) { }
            line(ctx, (chosen ? "[已选] " : "") + time, right + 3, y, half - 6, 0xFFE5E5E5);
            line(ctx, "报告ID " + name.substring(Math.max(0, name.length() - 13), name.length() - 5),
                    right + 3, y + 11, half - 6, 0xFFAAAAAA);
        }
        if (generationReports.isEmpty()) line(ctx, trace == null ? "先选择左侧录制。" : "此录制暂无 AI 报告；先在录制页分析。",
                right + 3, 78, half - 6, 0xFFFFCC77);
        line(ctx, "单选配对 · 换录制会清空报告 · 两侧滚轮翻页", cx(), height - 42, cw(), 0xFFBBBBBB);
    }

    private void renderGeneration(DrawContext ctx) {
        int cx = cx(), cw = cw();
        if (choosingGenerationSource) { renderGenerationSourcePicker(ctx); return; }
        var snapshot = ObserverClient.generationSnapshot();
        boolean running = snapshot != null && snapshot.running();
        if (genStartButton != null) genStartButton.active = ObserverClient.canGeneratePlugin() && !running;
        if (genStopButton != null) genStopButton.active = running;
        line(ctx, "本次选择：" + ObserverClient.generationSource(), cx, 84, cw, 0xFF9FDBFF);
        if (snapshot != null) line(ctx, "列表任务源：" + ObserverClient.generationTaskSource(), cx, 95, cw, 0xFFAAAAAA);
        line(ctx, snapshot == null ? genStatus : snapshot.status(), cx, 110, cw, 0xFFFFDD88);
        List<GenRow> rows = new ArrayList<>();
        if (snapshot == null || snapshot.tasks().isEmpty()) {
            rows.add(new GenRow("先选择单个录制及对应报告；支持历史文件，无需重新 AI 分析。", 0xFFE5E5E5));
            rows.add(new GenRow("生成前重新扫描该录制，向 AI 发送脱敏对照与报告；可能多次计费。", 0xFFFFCC77));
            rows.add(new GenRow("玩法取证 → 完整流程与接口 → 子代理按依赖并发 → 统一整合 → 逐项核对。", 0xFF9FDBFF));
            rows.add(new GenRow("子代理最大并发：" + ConfigManager.get().generationMaxConcurrency + "；在 API 配置中设置（1=串行）。", 0xFF9FDBFF));
            rows.add(new GenRow("原始录制/NBT不外发；未知服务端规则保留TODO。", 0xFFBBBBBB));
            rows.add(new GenRow("每次运行创建新目录，失败停止，不自动重试。", 0xFFBBBBBB));
        } else {
            for (var task : snapshot.tasks()) {
                int color = switch (task.status()) {
                    case "completed" -> 0xFFACEEAC;
                    case "running" -> 0xFF9FDBFF;
                    case "failed", "cancelled", "blocked" -> 0xFFFFAA88;
                    default -> 0xFFBBBBBB;
                };
                String taskLabel = switch (task.status()) {
                    case "completed" -> "已生成";
                    case "running" -> "生成中";
                    case "failed" -> "失败";
                    case "cancelled" -> "已取消";
                    case "blocked" -> "已阻塞";
                    default -> "待执行";
                };
                String stage = switch (task.stage()) {
                    case "framework" -> "框架";
                    case "gameplay" -> "玩法";
                    default -> "整合";
                };
                rows.add(new GenRow("[" + stage + " / " + taskLabel + "] " + task.id() + " · " + task.title(), color));
                if (!task.covers().isEmpty()) rows.add(new GenRow("  流程：" + String.join("、", task.covers()), 0xFF9FDBFF));
                for (String file : task.files()) rows.add(new GenRow("  " + file, 0xFFAAAAAA));
            }
        }
        genOffset = Math.clamp(genOffset, 0, Math.max(0, rows.size() - genCapacity()));
        ctx.fill(cx, 120, width - 10, genBoxBottom(), 0x99222222);
        ctx.enableScissor(cx, 120, width - 10, genBoxBottom());
        for (int n = 0; n < genCapacity() && genOffset + n < rows.size(); n++) {
            GenRow row = rows.get(genOffset + n);
            line(ctx, row.text(), cx + 5, 124 + n * 12, cw - 10, row.color());
        }
        ctx.disableScissor();
        String output = snapshot != null && snapshot.outputDirectory() != null ? snapshot.outputDirectory().toString()
                : "输出：游戏目录/observations/generated-plugins/";
        line(ctx, output, cx, height - 50, cw, 0xFFBBBBBB);
        line(ctx, "源码未经编译验证；审查后在输出目录运行 mvn package。", cx, height - 40, cw, 0xFFFFCC77);
    }

    // ---------- page 5: AI 设置 ----------
    private void initSettings() {
        ConfigManager.initialize(FabricLoader.getInstance().getConfigDir());
        if (draft == null) {
            draft = ConfigManager.get();
            temperatureText = Double.toString(draft.temperature);
            timeoutText = Integer.toString(draft.timeoutSeconds);
            concurrencyText = Integer.toString(draft.generationMaxConcurrency);
            String warning = ConfigManager.loadWarning();
            if (status.isEmpty() && warning != null) status = warning;
        }
        int cx = cx(), cw = cw(), half = (cw - 6) / 2;
        String[] tabs = {"API 配置", "隐私与授权"};
        for (int i = 0; i < tabs.length; i++) {
            final int tab = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(tabs[i]), b -> { settingsPage = tab; clearAndInit(); })
                    .dimensions(cx + i * (half + 6), 32, half, 20).build());
        }
        if (settingsPage == 0) {
            int labelW = 76;
            int fieldX = cx + labelW;
            int fieldW = Math.max(1, cw - labelW);
            field(fieldX, 60, fieldW, "API 地址", draft.baseUrl, 2048, v -> draft.baseUrl = v, false);
            field(fieldX, 86, fieldW, "模型", draft.model, 128, v -> draft.model = v, false);
            field(fieldX, 112, fieldW, "API Key", draft.apiKey, 2048, v -> draft.apiKey = v, true);
            int tempW = Math.max(1, (fieldW - 6) / 2);
            field(fieldX, 138, tempW, "温度 0–2", temperatureText, 12, v -> temperatureText = v, false);
            toggle(fieldX + tempW + 6, 138, fieldW - tempW - 6, "流式响应", draft.stream, v -> draft.stream = v);
            field(fieldX, 164, tempW, "超时（秒）", timeoutText, 3, v -> timeoutText = v, false);
            field(fieldX + tempW + 6, 164, fieldW - tempW - 6, "子代理最大并发 1–8",
                    concurrencyText, 1, v -> concurrencyText = v, false);
        } else {
            toggle(cx, 58, cw, "启用 AI 分析", draft.enabled, v -> draft.enabled = v);
            toggle(cx, 80, cw, "同意发送脱敏证据", draft.consent, v -> draft.consent = v);
            toggle(cx, 102, cw, "允许菜单标题/物品名/Lore外发", draft.includeMenuTextForAi, v -> draft.includeMenuTextForAi = v);
            toggle(cx, 124, cw, "将 Key 明文存入本地配置", draft.persistApiKey, v -> draft.persistApiKey = v);
            toggle(cx, 146, cw, "允许 HTTP 明文传输（Key/证据不加密）", draft.allowHttp, v -> draft.allowHttp = v);
        }
        testButton = addDrawableChild(ButtonWidget.builder(Text.literal("测试连接（可能计费）"), b -> testConnection())
                .dimensions(cx, height - 30, half, 20).build());
        testButton.active = connectionTest == null || connectionTest.isDone();
        addDrawableChild(ButtonWidget.builder(Text.literal("保存"), b -> saveSettings())
                .dimensions(cx + half + 6, height - 30, half, 20).build());
    }

    private void field(int x, int y, int fieldWidth, String label, String value, int max,
                       java.util.function.Consumer<String> listener, boolean secret) {
        TextFieldWidget field = secret ? new MaskedKeyField(x, y, fieldWidth, 20)
                : new TextFieldWidget(textRenderer, x, y, fieldWidth, 20, Text.literal(label));
        field.setMaxLength(max);
        field.setText(value == null ? "" : value);
        field.setChangedListener(listener);
        addDrawableChild(field);
    }

    private void toggle(int x, int y, int buttonWidth, String label, boolean value,
                        java.util.function.Consumer<Boolean> setter) {
        addDrawableChild(ButtonWidget.builder(toggleLabel(label, value), button -> {
            boolean next = button.getMessage().getString().endsWith("关闭");
            setter.accept(next);
            button.setMessage(toggleLabel(label, next));
        }).dimensions(x, y, buttonWidth, 20).build());
    }

    private ObserverConfig candidate() {
        ObserverConfig value = draft.copy();
        try {
            value.temperature = Double.parseDouble(temperatureText.strip());
            value.timeoutSeconds = Integer.parseInt(timeoutText.strip());
            value.generationMaxConcurrency = Integer.parseInt(concurrencyText.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("请填写有效温度、整数超时秒数和 1–8 的子代理并发数。");
        }
        value.validate();
        ApiEndpoint.normalize(value.baseUrl, value.allowLocalhostHttp, value.allowHttp);
        return value;
    }

    private void saveSettings() {
        try {
            ConfigManager.save(candidate());
            status = "已保存；观测授权在当前连接内保留，断开后重置。";
        } catch (IOException | IllegalArgumentException e) { status = e.getMessage(); }
    }

    private void testConnection() {
        if (connectionTest != null && !connectionTest.isDone()) return;
        try {
            ObserverConfig value = candidate();
            status = "正在发送一次最小测试请求（不发送证据，不自动重试）…";
            testButton.active = false;
            connectionTest = OpenAiChatClient.testConnection(value);
            connectionTest.whenComplete((message, failure) -> client.execute(() -> {
                if (failure == null) status = message;
                else if (failure instanceof com.cyanbukkit.observer.ai.AiException) status = failure.getMessage();
                else if (failure.getCause() instanceof com.cyanbukkit.observer.ai.AiException) status = failure.getCause().getMessage();
                else status = "连接测试失败，未自动重试。";
                if (testButton != null) testButton.active = true;
            }));
        } catch (IllegalArgumentException e) {
            status = e.getMessage();
            testButton.active = true;
        }
    }

    private void renderSettings(DrawContext ctx) {
        int cx = cx(), cw = cw();
        if (settingsPage == 0) {
            String[] labels = {"API 地址", "模型", "API Key", "温度 0–2", "超时 / 并发"};
            for (int i = 0; i < labels.length; i++)
                ctx.drawTextWithShadow(textRenderer, labels[i], cx, 66 + i * 26, 0xFFE0E0E0);
            if (height >= 270) {
                line(ctx, "超时：5–180秒；子代理并发：1–8（1=串行）。", cx, 190, cw, 0xFFAAAAAA);
                line(ctx, "Key留空用环境变量；流式超时为首段/空闲等待。", cx, 202, cw, 0xFFAAAAAA);
            }
        } else {
            line(ctx, "菜单文字可能含人名；授权后发送有限可读文本，可能留存/计费。", cx, 176, cw, 0xFFFFCC77);
            line(ctx, "HTTP 会明文传输 Key 和证据；保存 Key 也为明文，请勿分享。", cx, 188, cw, 0xFFFFCC77);
            line(ctx, "AI分析/生成均可能计费；仅生成独立源码，不恢复原JAR。", cx, 200, cw, 0xFFAAAAAA);
        }
        line(ctx, status == null ? "" : status, cx, height - 44, cw, 0xFFFFDD99);
    }

    // ---------- shared ----------
    @Override public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        if (tooSmall()) {
            line(ctx, "请增大窗口或调小 GUI 比例以使用观测面板", 10, Math.max(12, height / 2), width - 20, 0xFFFFCC77);
            return;
        }
        ctx.drawCenteredTextWithShadow(textRenderer, title, width / 2, 7, 0xFFFFFFFF);
        // Active page accent + sidebar divider.
        ctx.fill(SIDEBAR_X - 4, 36 + page * 24, SIDEBAR_X - 1, 56 + page * 24, 0xFF7FB8FF);
        ctx.fill(cx() - 5, 30, cx() - 4, height - 6, 0x44FFFFFF);
        line(ctx, "· " + PAGES[page] + " ·", cx(), 9, cw(), 0xFF9FDBFF);
        switch (page) {
            case 0 -> renderControl(ctx);
            case 1 -> renderLive(ctx);
            case 2 -> renderChat(ctx);
            case 3 -> renderFiles(ctx);
            case 4 -> renderGeneration(ctx);
            default -> renderSettings(ctx);
        }
    }

    @Override public boolean mouseClicked(net.minecraft.client.gui.Click click, boolean doubled) {
        int cx = cx();
        if (page == 1 && !tooSmall()) {
            int listW = Math.max(200, (cw() - 10) / 2);
            if (click.x() >= cx && click.x() < cx + listW && click.y() >= 82 && click.y() < listBottom()) {
                int index = (int) ((click.y() - 82) / 15);
                if (browsingMenus && index >= 0 && index < menuRows.size()) {
                    selectedMenu = menuRows.get(index); selected = null; detailOffset = 0; menuSlots = true; return true;
                }
                if (!browsingMenus && index >= 0 && index < visible.size()) {
                    selected = visible.get(index); selectedMenu = null; detailOffset = 0;
                    menuSlots = "menu_snapshot".equals(selected.kind()); return true;
                }
            }
        }
        if (page == 3 && !tooSmall() && traceFiles != null) {
            int listW = Math.max(210, (cw() - 10) * 2 / 5);
            int capacity = Math.max(1, (listBottom() - 56) / 14);
            if (click.x() >= cx && click.x() < cx + listW && click.y() >= 54 && click.y() < listBottom()) {
                int index = (int) ((click.y() - 54) / 14);
                int fileIndex = traceOffset + index;
                if (index >= 0 && fileIndex >= 0 && fileIndex < traceFiles.size() && index < capacity) {
                    selectTrace(traceFiles.get(fileIndex));
                    return true;
                }
            }
        }
        if (page == 4 && choosingGenerationSource && !tooSmall() && traceFiles != null
                && click.y() >= 74 && click.y() < height - 48) {
            int half = (cw() - 8) / 2, right = cx + half + 8;
            int index = (int) ((click.y() - 74) / 24);
            if (index < generationPickerCapacity()) {
                if (click.x() >= cx && click.x() < cx + half && index + generationTraceOffset < traceFiles.size()) {
                    ObserverClient.selectGenerationTrace(traceFiles.get(index + generationTraceOffset).path());
                    reloadGenerationReports(); return true;
                }
                if (click.x() >= right && click.x() < width - 10 && index + generationReportOffset < generationReports.size()) {
                    ObserverClient.selectGenerationReport(generationReports.get(index + generationReportOffset)); return true;
                }
            }
        }
        return super.mouseClicked(click, doubled);
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (tooSmall()) return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        int cx = cx(), cw = cw();
        if (page == 1) {
            int listW = Math.max(200, (cw - 10) / 2);
            if (mouseX >= cx + listW + 10) detailOffset = Math.max(0, detailOffset - (int) (verticalAmount * 3));
            else offset = Math.max(0, offset - (int) (verticalAmount * 3));
            return true;
        }
        if (page == 2) {
            followTail = false;
            chatOffset = Math.max(0, chatOffset - (int) (verticalAmount * 3));
            return true;
        }
        if (page == 3 && traceFiles != null) {
            traceOffset = Math.max(0, traceOffset - (int) (verticalAmount * 2));
            return true;
        }
        if (page == 4) {
            if (choosingGenerationSource) {
                if (mouseX >= cx + (cw - 8) / 2 + 8) generationReportOffset = Math.max(0, generationReportOffset - (int) (verticalAmount * 2));
                else generationTraceOffset = Math.max(0, generationTraceOffset - (int) (verticalAmount * 2));
            } else genOffset = Math.max(0, genOffset - (int) (verticalAmount * 3));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    private void line(DrawContext ctx, String text, int x, int y, int maxWidth, int color) {
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(text, Math.max(1, maxWidth)), x, y, color);
    }

    @Override public void close() {
        if (connectionTest != null && !connectionTest.isDone()) connectionTest.cancel(true);
        client.setScreen(parent);
    }

    @Override public boolean shouldPause() { return false; }

    private final class MaskedKeyField extends TextFieldWidget {
        private MaskedKeyField(int x, int y, int fieldWidth, int fieldHeight) {
            super(ObserverHubScreen.this.textRenderer, x, y, fieldWidth, fieldHeight, Text.literal("API Key（隐藏）"));
            addFormatter((text, offset) -> OrderedText.styledForwardsVisitedString("*".repeat(text.length()), Style.EMPTY));
        }
        @Override protected MutableText getNarrationMessage() { return Text.literal("API Key，内容已隐藏"); }
    }
}
