package com.cyanbukkit.observer.ui;

import com.cyanbukkit.observer.ObserverClient;
import com.cyanbukkit.observer.ai.OpenAiChatClient;
import com.cyanbukkit.observer.config.ApiEndpoint;
import com.cyanbukkit.observer.config.ConfigManager;
import com.cyanbukkit.observer.config.ObserverConfig;
import java.io.IOException;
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

/** Vanilla widgets only; unsaved drafts survive resizing/page changes and never cause requests. */
public final class ObserverSettingsScreen extends Screen {
    private final Screen parent;
    private final ObserverConfig draft;
    private String temperatureText;
    private String timeoutText;
    private String status;
    private int page;
    private boolean recordingAuthorized;
    private CompletableFuture<String> connectionTest;
    private ButtonWidget testButton;

    public ObserverSettingsScreen(Screen parent) {
        super(Text.literal("Labs 观测器 · AI 设置"));
        this.parent = parent;
        ConfigManager.initialize(FabricLoader.getInstance().getConfigDir());
        this.draft = ConfigManager.get();
        temperatureText = Double.toString(draft.temperature);
        timeoutText = Integer.toString(draft.timeoutSeconds);
        status = ConfigManager.loadWarning();
        recordingAuthorized = ObserverClient.isObservationAuthorized();
    }

    public static Screen create(Screen parent) { return new ObserverSettingsScreen(parent); }

    /** Pause-menu entry opens observation controls directly, not the API configuration tab. */
    public static Screen createObservationPage(Screen parent) {
        ObserverSettingsScreen screen = new ObserverSettingsScreen(parent);
        screen.page = 2;
        return screen;
    }

    private boolean tooSmall() { return width < 220 || height < (page == 2 ? 230 : 210); }
    private boolean compact() { return height < 250; }
    private int panelWidth() { return Math.max(1, Math.min(420, width - 24)); }
    private int rowGap() { return compact() ? 24 : 26; }

    @Override protected void init() {
        if (tooSmall()) {
            addDrawableChild(ButtonWidget.builder(Text.literal("关闭"), ignored -> close())
                    .dimensions(Math.max(0, (width - Math.min(160, width)) / 2), Math.max(0, height - 26),
                            Math.max(1, Math.min(160, width)), 20).build());
            return;
        }
        int panelWidth = panelWidth();
        int left = (width - panelWidth) / 2;
        int half = (panelWidth - 6) / 2;
        int tabWidth = (panelWidth - 12) / 3;
        String[] tabs = {"API 配置", "隐私与授权", "观测分析"};
        for (int i = 0; i < tabs.length; i++) {
            final int selected = i;
            addDrawableChild(ButtonWidget.builder(Text.literal(tabs[i]), ignored -> switchPage(selected))
                    .dimensions(left + i * (tabWidth + 6), 24, tabWidth, 20).build());
        }
        if (page == 0) {
            int labelWidth = width < 320 ? Math.min(72, panelWidth / 3) : 96;
            int fieldX = left + labelWidth;
            int fieldWidth = Math.max(1, panelWidth - labelWidth);
            int gap = rowGap();
            field(fieldX, 49, fieldWidth, "API 地址", draft.baseUrl, 2048, value -> draft.baseUrl = value, false);
            field(fieldX, 49 + gap, fieldWidth, "模型", draft.model, 128, value -> draft.model = value, false);
            field(fieldX, 49 + 2 * gap, fieldWidth, "API Key", draft.apiKey, 2048, value -> draft.apiKey = value, true);
            int temperatureWidth = Math.max(1, (fieldWidth - 6) / 2);
            field(fieldX, 49 + 3 * gap, temperatureWidth, "温度 0–2", temperatureText, 12, value -> temperatureText = value, false);
            toggle(fieldX + temperatureWidth + 6, 49 + 3 * gap, fieldWidth - temperatureWidth - 6,
                    "流式响应", draft.stream, value -> draft.stream = value);
            field(fieldX, 49 + 4 * gap, fieldWidth, "超时（秒）", timeoutText, 3, value -> timeoutText = value, false);
        } else if (page == 1) {
            toggle(left, 48, panelWidth, "启用 AI 分析", draft.enabled, value -> draft.enabled = value);
            toggle(left, 70, panelWidth, "同意发送脱敏证据", draft.consent, value -> draft.consent = value);
            toggle(left, 92, panelWidth, "允许菜单标题/物品名/Lore外发", draft.includeMenuTextForAi,
                    value -> draft.includeMenuTextForAi = value);
            toggle(left, 114, panelWidth, "将 Key 明文存入本地配置", draft.persistApiKey, value -> draft.persistApiKey = value);
            toggle(left, 136, panelWidth, "允许 HTTP 明文传输（Key/证据不加密）", draft.allowHttp,
                    value -> draft.allowHttp = value);
        } else {
            toggle(left, 52, panelWidth, "确认当前世界/服务器已授权观测", recordingAuthorized,
                    value -> recordingAuthorized = value);
            addDrawableChild(ButtonWidget.builder(Text.literal("开始录制"), ignored -> startRecording())
                    .dimensions(left, 80, half, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("停止录制"), ignored -> {
                ObserverClient.stopRecording();
                status = "已停止；本地分析只读取已结束的完整会话。";
            }).dimensions(left + half + 6, 80, half, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("本地分析（不联网）"), ignored -> analyze(false))
                    .dimensions(left, 108, half, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("AI 菜单流程（计费）"), ignored -> analyze(true))
                    .dimensions(left + half + 6, 108, half, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("实时记录 / 菜单详情"), ignored ->
                    client.setScreen(new ObservationScreen(this)))
                    .dimensions(left, 134, half, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("AI 对话 / 请求记录"), ignored ->
                    client.setScreen(new AiConversationScreen(this)))
                    .dimensions(left + half + 6, 134, half, 20).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("生成插件 / 有序任务列表"), ignored ->
                    client.setScreen(new PluginGenerationScreen(this)))
                    .dimensions(left, 158, panelWidth, 20).build());
        }
        int third = (panelWidth - 12) / 3;
        int bottom = height - 26;
        String testLabel = width < 320 ? "测试（计费）" : "测试连接（可能计费）";
        testButton = addDrawableChild(ButtonWidget.builder(Text.literal(testLabel), ignored -> testConnection())
                .dimensions(left, bottom, third, 20).build());
        testButton.active = connectionTest == null || connectionTest.isDone();
        addDrawableChild(ButtonWidget.builder(Text.literal("保存"), ignored -> save())
                .dimensions(left + third + 6, bottom, third, 20).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("取消"), ignored -> close())
                .dimensions(left + 2 * (third + 6), bottom, panelWidth - 2 * (third + 6), 20).build());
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

    private static Text toggleLabel(String label, boolean value) {
        return Text.literal(label + "：" + (value ? "开启" : "关闭"));
    }

    private void switchPage(int selected) {
        page = selected;
        clearAndInit();
    }

    private void startRecording() {
        if (!recordingAuthorized) {
            status = "请先明确确认当前世界/服务器允许你进行观测。";
            return;
        }
        if (client.getNetworkHandler() == null || client.player == null) {
            status = "请先加入已获授权的测试世界/服务器。";
            return;
        }
        if (ObserverClient.isRecording()) {
            status = "已在录制中；请勿重复启动。";
            return;
        }
        try {
            ObserverClient.setObservationAuthorized(recordingAuthorized);
            ObserverClient.startRecording(client.getNetworkHandler().getConnection());
            status = "已开始本地观测；完成操作后先停止，再分析。";
            // Return to the world so this settings screen does not pollute menu observations.
            close();
        } catch (IOException | RuntimeException e) {
            status = "无法开始录制，请检查本地输出目录和游戏连接。";
        }
    }

    private void analyze(boolean withAi) {
        if (ObserverClient.isRecording()) {
            status = "请先停止录制，分析只读取已结束的完整会话。";
            return;
        }
        if (withAi) {
            ObserverConfig saved = ConfigManager.get();
            if (!saved.enabled || !saved.consent) {
                status = "请在隐私页启用 AI、同意发送脱敏证据并保存后再分析。";
                return;
            }
        }
        ObserverClient.analyzeLatest(withAi);
        status = withAi ? "已手动请求 AI 分析（可能计费）；请求与回复见 AI 对话。"
                : "已请求本地分析（不会联网）；结果见聊天和本地报告。";
        if (withAi) client.setScreen(new AiConversationScreen(this));
    }

    private ObserverConfig candidate() {
        ObserverConfig value = draft.copy();
        try {
            value.temperature = Double.parseDouble(temperatureText.strip());
            value.timeoutSeconds = Integer.parseInt(timeoutText.strip());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("请填写有效温度和整数超时秒数。");
        }
        value.validate();
        ApiEndpoint.normalize(value.baseUrl, value.allowLocalhostHttp, value.allowHttp);
        return value;
    }

    private void save() {
        try {
            ConfigManager.save(candidate());
            ObserverClient.setObservationAuthorized(recordingAuthorized);
            recordingAuthorized = ObserverClient.isObservationAuthorized();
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

    @Override public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        int panelWidth = panelWidth();
        int left = (width - panelWidth) / 2;
        if (tooSmall()) {
            drawLine(context, "请调小 GUI 比例或增大窗口", 4, Math.max(4, height / 2 - 8), Math.max(1, width - 8), 0xFFFFCC77);
            return;
        }
        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, 9, 0xFFFFFFFF);
        if (page == 0) {
            String[] labels = width < 320 ? new String[]{"地址", "模型", "Key", "温度0–2", "超时秒"}
                    : new String[]{"API 地址", "模型", "API Key", "温度 0–2", "超时（秒）"};
            for (int i = 0; i < labels.length; i++)
                context.drawTextWithShadow(textRenderer, labels[i], left, 55 + i * rowGap(), 0xFFE0E0E0);
            drawLine(context, "流式超时=首段/空闲等待；Key留空用环境变量。", left,
                    compact() ? 169 : 180, panelWidth, 0xFFAAAAAA);
        } else if (page == 1) {
            if (compact()) {
                drawLine(context, "菜单文字可能含人名；HTTP为明文传输。", left, 159, panelWidth, 0xFFFFCC77);
            } else {
                drawLine(context, "菜单文字可能含人名；授权后发送有限可读文本，可能留存/计费。", left, 162, panelWidth, 0xFFFFCC77);
                drawLine(context, "HTTP 会明文传输 Key 和证据；保存 Key 也为明文，请勿分享。", left, 174, panelWidth, 0xFFFFCC77);
                drawLine(context, "AI分析/生成均可能计费；仅生成独立源码，不恢复原JAR。", left, 188, panelWidth, 0xFFAAAAAA);
            }
        } else if (!compact()) {
            drawLine(context, "完成AI分析后生成源码；任务列表可见，可能多次计费。", left, 184, panelWidth, 0xFFFFCC77);
            if (height >= 276)
                drawLine(context, "原始JSONL/NBT不外发；生成代码不自动编译或执行。", left, 198, panelWidth, 0xFFAAAAAA);
        }
        drawLine(context, status == null ? "" : status, left, height - 40, panelWidth, 0xFFFFDD99);
    }

    private void drawLine(DrawContext context, String text, int x, int y, int maxWidth, int color) {
        context.drawTextWithShadow(textRenderer, textRenderer.trimToWidth(text, maxWidth), x, y, color);
    }

    @Override public void close() {
        if (connectionTest != null && !connectionTest.isDone()) connectionTest.cancel(true);
        client.setScreen(parent);
    }

    @Override public boolean shouldPause() { return false; }

    private final class MaskedKeyField extends TextFieldWidget {
        private MaskedKeyField(int x, int y, int fieldWidth, int fieldHeight) {
            super(ObserverSettingsScreen.this.textRenderer, x, y, fieldWidth, fieldHeight, Text.literal("API Key（隐藏）"));
            addFormatter((text, offset) -> OrderedText.styledForwardsVisitedString("*".repeat(text.length()), Style.EMPTY));
        }
        @Override protected MutableText getNarrationMessage() { return Text.literal("API Key，内容已隐藏"); }
    }
}
