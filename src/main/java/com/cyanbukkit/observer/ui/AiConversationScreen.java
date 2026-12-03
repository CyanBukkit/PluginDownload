package com.cyanbukkit.observer.ui;

import com.cyanbukkit.observer.ObserverClient;
import com.cyanbukkit.observer.ai.OpenAiChatClient;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

/** Read-only local transcript. Opening it never sends a request. */
public final class AiConversationScreen extends Screen {
    private final Screen parent;
    private long selectedId = -1;
    private int offset;
    private int roleFilter = 3;
    private boolean followLatest = true;
    private boolean followTail = true;
    private long lastRebuildNanos;
    private OpenAiChatClient.Conversation cached;
    private int cachedWidth = -1;
    private int cachedFilter = -1;
    private List<Line> lines = List.of();
    private record Line(String text, int color) { }

    public AiConversationScreen(Screen parent) {
        super(Text.literal("Labs 观测器 · AI 对话"));
        this.parent = parent;
    }

    private boolean tooSmall() { return width < 300 || height < 220; }
    private int capacity() { return Math.max(1, (height - 123) / 11); }

    @Override protected void init() {
        if (tooSmall()) {
            addDrawableChild(ButtonWidget.builder(Text.literal("返回 / 调小 GUI 比例"), b -> close())
                    .dimensions(10, Math.max(0, height - 26), Math.max(1, width - 20), 20).build());
            return;
        }
        int bw = (width - 40) / 5;
        String[] labels = {"全部", "系统提示", "发送摘要", "AI 回复"};
        for (int i = 0; i < labels.length; i++) {
            final int filter = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(labels[i]), b -> {
                roleFilter = filter; offset = 0; followTail = filter == 3;
            })
                    .dimensions(10 + i * (bw + 5), 30, bw, 20).build());
        }
        addDrawableChild(ButtonWidget.builder(Text.literal("停止请求"), b -> OpenAiChatClient.cancelConversation(selectedId))
                .dimensions(10 + 4 * (bw + 5), 30, bw, 20).build());
        int navWidth = (width - 50) / 7;
        String[] nav = {"上一请求", "下一请求", "上一页", "下一页", "到末尾", "生成插件", "返回"};
        for (int i = 0; i < nav.length; i++) {
            final int action = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(nav[i]), b -> {
                switch (action) {
                    case 0 -> selectRelative(-1);
                    case 1 -> selectRelative(1);
                    case 2 -> { followTail = false; offset = Math.max(0, offset - capacity()); }
                    case 3 -> { followTail = false; offset += capacity(); }
                    case 4 -> { followTail = true; offset = Integer.MAX_VALUE; }
                    case 5 -> client.setScreen(new PluginGenerationScreen(this));
                    default -> close();
                }
            }).dimensions(10 + i * (navWidth + 5), height - 26, navWidth, 20).build());
        }
    }

    private void selectRelative(int direction) {
        var history = OpenAiChatClient.conversations();
        if (history.isEmpty()) return;
        int index = history.size() - 1;
        for (int i = 0; i < history.size(); i++) if (history.get(i).id() == selectedId) { index = i; break; }
        int next = Math.clamp(index + direction, 0, history.size() - 1);
        selectedId = history.get(next).id();
        followLatest = next == history.size() - 1;
        followTail = roleFilter == 3;
        offset = 0;
    }

    @Override public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        super.render(ctx, mouseX, mouseY, delta);
        ctx.drawCenteredTextWithShadow(textRenderer, title, width / 2, 9, 0xFFFFFFFF);
        if (tooSmall()) return;
        var history = OpenAiChatClient.conversations();
        OpenAiChatClient.Conversation selected = history.stream().filter(c -> c.id() == selectedId).findFirst().orElse(null);
        if ((selected == null || followLatest) && !history.isEmpty()) {
            selected = history.getLast();
            if (selectedId != selected.id()) { selectedId = selected.id(); offset = 0; }
        }
        String heading = selected == null ? "尚无请求；从观测分析页手动发起 AI 分析。"
                : "#" + selected.id() + " " + selected.type() + " · " + selected.model() + " · " + selected.requestedAt();
        drawLine(ctx, heading, 10, 55, width - 20, 0xFF9FDBFF);
        drawLine(ctx, selected == null ? ObserverClient.analysisStatus() : selected.status(),
                10, 68, width - 20, 0xFFFFDD88);
        rebuild(selected, width - 32);
        if (followTail) offset = Math.max(0, lines.size() - capacity());
        offset = Math.clamp(offset, 0, Math.max(0, lines.size() - capacity()));
        ctx.fill(10, 80, width - 10, height - 39, 0x99222222);
        ctx.enableScissor(10, 80, width - 10, height - 39);
        for (int n = 0; n < capacity() && offset + n < lines.size(); n++) {
            Line line = lines.get(offset + n);
            drawLine(ctx, line.text(), 16, 83 + n * 11, width - 32, line.color());
        }
        ctx.disableScissor();
        drawLine(ctx, "最近8次请求 · " + (lines.isEmpty() ? 0 : offset + 1) + "/" + lines.size()
                + "行 · " + (followTail ? "跟随回复" : "浏览历史") + " · 不显示Key", 10, height - 36, width - 20, 0xFFAAAAAA);
    }

    private void rebuild(OpenAiChatClient.Conversation conversation, int maxWidth) {
        if (cached == conversation && cachedWidth == maxWidth && cachedFilter == roleFilter) return;
        long now = System.nanoTime();
        if (conversation != null && conversation.pending() && cached != null && cached.id() == conversation.id()
                && cachedWidth == maxWidth && cachedFilter == roleFilter
                && now - lastRebuildNanos < java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(150)) return;
        lastRebuildNanos = now;
        cached = conversation; cachedWidth = maxWidth; cachedFilter = roleFilter;
        ArrayList<Line> out = new ArrayList<>();
        if (conversation == null) {
            out.add(new Line("本页面不会自动发送请求。", 0xFFE5E5E5));
            out.add(new Line("请求前：保存配置，启用 AI 并同意证据外发。", 0xFFE5E5E5));
            out.add(new Line("HTTP 需明确授权，Key 和证据将以明文传输。", 0xFFFFCC77));
        } else {
            out.add(new Line(conversation.parameters(), 0xFFAAAAAA));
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
                out.add(new Line("--- " + label + " ---", color));
                if (!wrap(out, message.content(), maxWidth, color)) break;
                out.add(new Line("", color));
            }
        }
        lines = List.copyOf(out);
    }

    private boolean wrap(ArrayList<Line> out, String text, int maxWidth, int color) {
        for (String raw : text.replace("\t", "    ").split("\\R", -1)) {
            String rest = raw;
            if (rest.isEmpty()) out.add(new Line("", color));
            while (!rest.isEmpty()) {
                if (out.size() >= 12000) {
                    out.add(new Line("显示达到12000行上限；分析全文仍保存在本地报告。", 0xFFFFCC77));
                    return false;
                }
                String part = textRenderer.trimToWidth(rest, Math.max(8, maxWidth));
                if (part.isEmpty()) part = rest.substring(0, Character.charCount(rest.codePointAt(0)));
                out.add(new Line(part, color));
                rest = rest.substring(part.length());
            }
        }
        return true;
    }

    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        followTail = false;
        offset = Math.max(0, offset - (int) (verticalAmount * 3));
        return true;
    }

    private void drawLine(DrawContext ctx, String text, int x, int y, int maxWidth, int color) {
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(text, Math.max(1, maxWidth)), x, y, color);
    }

    @Override public void close() { client.setScreen(parent); }
    @Override public boolean shouldPause() { return false; }
}
