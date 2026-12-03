package com.cyanbukkit.observer.ui;

import com.cyanbukkit.observer.ObserverClient;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

/** Opening this screen is local-only. Each run requires the explicit charged generation button. */
public final class PluginGenerationScreen extends Screen {
    private final Screen parent;
    private ButtonWidget startButton, stopButton;
    private String status = "生成实验性 Bukkit/Paper 源码；不自动编译、安装或运行。";
    private int offset;
    private record Row(String text, int color) { }

    public PluginGenerationScreen(Screen parent) {
        super(Text.literal("Labs · 插件生成任务"));
        this.parent = parent;
    }

    private boolean tooSmall() { return width < 300 || height < 230; }
    private int capacity() { return Math.max(1, (height - 147) / 12); }

    @Override protected void init() {
        if (tooSmall()) {
            addDrawableChild(ButtonWidget.builder(Text.literal("返回 / 调小 GUI 比例"), b -> close())
                    .dimensions(10, Math.max(0, height - 26), Math.max(1, width - 20), 20).build());
            return;
        }
        int bw = (width - 30) / 3;
        startButton = addDrawableChild(ButtonWidget.builder(Text.literal("生成插件（多次计费）"), b -> {
            status = ObserverClient.startPluginGeneration(); offset = 0;
        }).dimensions(10, 49, bw, 20).build());
        stopButton = addDrawableChild(ButtonWidget.builder(Text.literal("停止后续生成"), b -> {
            ObserverClient.cancelPluginGeneration(); status = "已请求停止；已生成文件保留。";
        }).dimensions(15 + bw, 49, bw, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("查看 AI 请求"), b -> client.setScreen(new AiConversationScreen(this)))
                .dimensions(20 + 2 * bw, 49, bw, 20).build());
        int nav = (width - 30) / 3;
        addDrawableChild(ButtonWidget.builder(Text.literal("上一页"), b -> offset = Math.max(0, offset - capacity()))
                .dimensions(10, height - 26, nav, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("下一页"), b -> offset += capacity())
                .dimensions(15 + nav, height - 26, nav, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("返回（任务继续）"), b -> close())
                .dimensions(20 + 2 * nav, height - 26, nav, 20).build());
    }

    @Override public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        var snapshot = ObserverClient.generationSnapshot();
        boolean running = snapshot != null && snapshot.running();
        if (startButton != null) startButton.active = ObserverClient.canGeneratePlugin() && !running;
        if (stopButton != null) stopButton.active = running;
        super.render(ctx, mouseX, mouseY, delta);
        ctx.drawCenteredTextWithShadow(textRenderer, title, width / 2, 9, 0xFFFFFFFF);
        if (tooSmall()) return;
        line(ctx, "本次生成源：" + ObserverClient.generationSource(), 10, 25, 0xFF9FDBFF);
        if (snapshot != null) line(ctx, "列表任务源：" + ObserverClient.generationTaskSource(), 10, 36, 0xFFAAAAAA);
        line(ctx, snapshot == null ? status : snapshot.status(), 10, 76, 0xFFFFDD88);
        List<Row> rows = new ArrayList<>();
        if (snapshot == null || snapshot.tasks().isEmpty()) {
            rows.add(new Row("先规划任务列表，再按依赖顺序逐项生成完整文件。", 0xFFE5E5E5));
            rows.add(new Row("点击生成会发送分析摘要与已有生成代码，可能多次计费。", 0xFFFFCC77));
            rows.add(new Row("原始录制/NBT不外发；未知服务端规则保留TODO。", 0xFFBBBBBB));
            rows.add(new Row("每次运行创建新目录，失败停止，不自动重试。", 0xFFBBBBBB));
        } else {
            for (var task : snapshot.tasks()) {
                int color = switch (task.status()) {
                    case "completed" -> 0xFFACEEAC;
                    case "running" -> 0xFF9FDBFF;
                    case "failed", "cancelled" -> 0xFFFFAA88;
                    default -> 0xFFBBBBBB;
                };
                String label = switch (task.status()) {
                    case "completed" -> "已生成";
                    case "running" -> "生成中";
                    case "failed" -> "失败";
                    case "cancelled" -> "已取消";
                    default -> "待执行";
                };
                rows.add(new Row("[" + label + "] " + task.id() + " · " + task.title(), color));
                for (String file : task.files()) rows.add(new Row("  " + file, 0xFFAAAAAA));
            }
        }
        offset = Math.clamp(offset, 0, Math.max(0, rows.size() - capacity()));
        ctx.fill(10, 92, width - 10, height - 51, 0x99222222);
        ctx.enableScissor(10, 92, width - 10, height - 51);
        for (int n = 0; n < capacity() && offset + n < rows.size(); n++) {
            Row row = rows.get(offset + n);
            line(ctx, row.text(), 15, 96 + n * 12, row.color());
        }
        ctx.disableScissor();
        String output = snapshot != null && snapshot.outputDirectory() != null ? snapshot.outputDirectory().toString()
                : "输出：游戏目录/observations/generated-plugins/";
        line(ctx, output, 10, height - 46, 0xFFBBBBBB);
        line(ctx, "源码未经编译验证；审查后在输出目录运行 mvn package。", 10, height - 36, 0xFFFFCC77);
    }

    private void line(DrawContext ctx, String text, int x, int y, int color) {
        ctx.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(text, Math.max(1, width - x - 12)), x, y, color);
    }
    @Override public boolean mouseScrolled(double mouseX, double mouseY, double horizontal, double vertical) {
        offset = Math.max(0, offset - (int) (vertical * 3)); return true;
    }
    @Override public void close() { client.setScreen(parent); }
    @Override public boolean shouldPause() { return false; }
}
