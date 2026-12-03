package com.cyanbukkit.observer.ui;

import com.cyanbukkit.observer.ObserverClient;
import com.cyanbukkit.observer.recording.ObservationFeed;
import com.google.gson.GsonBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

/** Bounded local-only inspector. Opening this screen never starts recording or sends an AI request. */
public final class ObservationScreen extends Screen {
    private static final com.google.gson.Gson JSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String[] FILTERS = {"重点", "收包", "发包", "状态", "动作", "菜单", "全部"};
    private final Screen parent;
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

    public ObservationScreen(Screen parent) { super(Text.literal("Labs 观测器 · 实时记录")); this.parent = parent; }
    private boolean narrow() { return width < 580; }
    private int listWidth() { return narrow() ? width - 20 : Math.max(230, (width - 30) / 2); }
    private int listBottom() { return narrow() ? Math.max(114, height / 2 - 12) : height - 64; }

    @Override protected void init() {
        if (width < 300 || height < 230) {
            addDrawableChild(ButtonWidget.builder(Text.literal("关闭 / 调小GUI比例"), b -> close())
                    .dimensions(10, Math.max(0, height - 26), Math.max(1, width - 20), 20).build());
            return;
        }
        int buttonWidth = Math.max(32, Math.min(70, (width - 45) / 7));
        for (int i = 0; i < FILTERS.length; i++) {
            final int f = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(FILTERS[i]), b -> { filter = f; offset = 0; browsingMenus = f == 5; selectedMenu = null; selected = null; })
                    .dimensions(10 + i * (buttonWidth + 4), 32, buttonWidth, 20).build());
        }
        search = new TextFieldWidget(textRenderer, 10, 57, Math.max(80, width - 200), 20, Text.literal("筛选包名、标题、字段"));
        search.setMaxLength(128); search.setText(query);
        search.setChangedListener(v -> { query = v; offset = 0; }); addDrawableChild(search);
        addDrawableChild(ButtonWidget.builder(Text.literal(paused ? "继续刷新" : "暂停刷新"), b -> {
            paused = !paused;
            if (paused) { held = ObserverClient.feed().snapshot(); heldImportant = ObserverClient.feed().importantSnapshot(); }
            b.setMessage(Text.literal(paused ? "继续刷新" : "暂停刷新"));
        }).dimensions(width - 184, 57, 86, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("最新菜单"), b -> {
            var menus = ObserverClient.feed().menus();
            if (!menus.isEmpty()) { selectedMenu = menus.getLast(); selected = null; detailOffset = 0; menuSlots = true; }
        }).dimensions(width - 94, 57, 84, 20).build());
        int bottom = height - 26, bw = Math.max(40, (width - 40) / 5);
        String[] labels = {"↑较早", "↓较新", "详情↑", "详情↓", "关闭"};
        for (int i = 0; i < labels.length; i++) {
            final int action = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(labels[i]), b -> {
                switch (action) {
                    case 0 -> offset += 8;
                    case 1 -> offset = Math.max(0, offset - 8);
                    case 2 -> detailOffset = Math.max(0, detailOffset - 8);
                    case 3 -> detailOffset += 8;
                    default -> close();
                }
            }).dimensions(10 + i * (bw + 5), bottom, bw, 20).build());
        }
    }
    @Override public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        if (width < 300 || height < 230) {
            line(ctx, "请增大窗口或调小 GUI 比例以查看实时记录", 10, Math.max(12, height / 2), width - 20, 0xFFFFCC77); return;
        }
        ctx.drawCenteredTextWithShadow(textRenderer, title, width / 2, 7, 0xFFFFFFFF);
        var counts = ObserverClient.feed().counts();
        line(ctx, (ObserverClient.isRecording() ? "录制中" : "未录制 / 保留最近记录") + "  收=" + counts.getOrDefault("S2C", 0L)
                + " 发=" + counts.getOrDefault("C2S", 0L) + " 状态=" + counts.getOrDefault("STATE", 0L)
                + " · 仅本地，菜单无需Marker", 10, 20, width - 20, 0xFFBBBBBB);
        boolean important = filter == 0 || filter == 3 || filter == 4 || filter == 5;
        List<ObservationFeed.Event> source = paused ? (important ? heldImportant : held)
                : (important ? ObserverClient.feed().importantSnapshot() : ObserverClient.feed().snapshot());
        List<ObservationFeed.Event> rows = source.stream().filter(this::matches).toList();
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
                ctx.fill(10, y - 2, 10 + listWidth(), y + 12, menu == selectedMenu ? 0xAA345978 : 0x77303030);
                line(ctx, "菜单#" + menu.get("generation") + " " + menu.get("title") + " [" + menu.get("status") + "]",
                        13, y, listWidth() - 6, 0xFF9FDBFF); y += 15;
            }
            menuRows = shown;
        }
        for (int i = rows.size() - 1 - offset; !browsingMenus && i >= 0 && drawn.size() < capacity; i--) {
            var event = rows.get(i); drawn.add(event);
            boolean active = selected != null && event.sequence() == selected.sequence();
            ctx.fill(10, y - 2, 10 + listWidth(), y + 12, active ? 0xAA345978 : 0x77303030);
            int color = "S2C".equals(event.direction()) ? 0xFF9FDBFF : "C2S".equals(event.direction()) ? 0xFFFFCE8B : 0xFFACEEAC;
            String text = String.format(java.util.Locale.ROOT, "#%d %.2fs %s %s", event.sequence(), event.elapsedNs() / 1e9, label(event), event.summary());
            line(ctx, text, 13, y, listWidth() - 6, color); y += 15;
        }
        visible = drawn;
        int dx = narrow() ? 10 : listWidth() + 20;
        int dy = narrow() ? listBottom() + 6 : 84;
        int dw = width - dx - 10, dh = height - 64 - dy;
        ctx.fill(dx, dy - 2, width - 10, height - 62, 0x88222222);
        List<String> details = detailLines(dw - 10);
        detailOffset = Math.min(detailOffset, Math.max(0, details.size() - 1));
        for (int i = detailOffset, n = 0; i < details.size() && n < Math.max(1, dh / 11); i++, n++)
            line(ctx, details.get(i), dx + 4, dy + n * 11, dw - 8, 0xFFE5E5E5);
        line(ctx, "仅保留最近512条界面事件；完整记录仍写JSONL。点击行查看详情。", 10, height - 57, width - 20, 0xFFBBBBBB);
        line(ctx, ObserverClient.analysisStatus(), 10, height - 43, width - 20, 0xFFFFDD88);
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
    @Override public boolean mouseClicked(net.minecraft.client.gui.Click click, boolean doubled) {
        if (click.x() >= 10 && click.x() < 10 + listWidth() && click.y() >= 82 && click.y() < listBottom()) {
            int index = (int) ((click.y() - 82) / 15);
            if (browsingMenus && index >= 0 && index < menuRows.size()) {
                selectedMenu = menuRows.get(index); selected = null; detailOffset = 0; menuSlots = true; return true;
            }
            if (!browsingMenus && index >= 0 && index < visible.size()) {
                selected = visible.get(index); selectedMenu = null; detailOffset = 0;
                menuSlots = "menu_snapshot".equals(selected.kind()); return true;
            }
        }
        return super.mouseClicked(click, doubled);
    }
    private void line(DrawContext ctx, String text, int x, int y, int maxWidth, int color) {
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(text, Math.max(1, maxWidth)), x, y, color);
    }
    @Override public void close() { client.setScreen(parent); }
    @Override public boolean shouldPause() { return false; }
}
