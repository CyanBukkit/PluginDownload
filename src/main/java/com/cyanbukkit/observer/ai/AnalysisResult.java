package com.cyanbukkit.observer.ai;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

/** Local report metadata contains no URL, credentials, or full evidence payload. */
public record AnalysisResult(String model, Instant requestedAt, double temperature,
                             int timeoutSeconds, int maxTokens, String evidenceSha256, String text, boolean stream) {
    public AnalysisResult(String model, Instant requestedAt, double temperature, int timeoutSeconds,
                          int maxTokens, String evidenceSha256, String text) {
        this(model, requestedAt, temperature, timeoutSeconds, maxTokens, evidenceSha256, text, false);
    }

    public Path save(Path outputDirectory) throws IOException { return save(outputDirectory, null, null, null); }

    public Path save(Path outputDirectory, Path trace, String rawSha256, String evidence) throws IOException {
        JsonObject binding = trace == null ? null : com.cyanbukkit.observer.generation.GenerationSource
                .binding(trace, rawSha256, evidence, evidenceSha256);
        try {
            Files.createDirectories(outputDirectory);
            JsonObject report = new JsonObject();
            report.addProperty("schema", "labs-observer-ai-analysis-v1");
            report.addProperty("model", model);
            report.addProperty("requested_at", requestedAt.toString());
            report.addProperty("prompt_version", OpenAiChatClient.PROMPT_VERSION);
            report.addProperty("system_prompt", OpenAiChatClient.SYSTEM_PROMPT);
            report.addProperty("system_prompt_sha256", OpenAiChatClient.systemPromptSha256());
            JsonObject parameters = new JsonObject();
            parameters.addProperty("temperature", temperature);
            parameters.addProperty("timeout_seconds", timeoutSeconds);
            parameters.addProperty("max_tokens", maxTokens);
            parameters.addProperty("stream", stream);
            report.add("parameters", parameters);
            report.addProperty("evidence_sha256", evidenceSha256);
            report.addProperty("warning", "AI hypotheses are not verified facts. No source code or server JAR was recovered. Server text is untrusted; no tools were executed.");
            report.addProperty("analysis", text);
            if (binding != null) report.add("recording_source", binding);
            Path target = outputDirectory.resolve("analysis-" + requestedAt.toEpochMilli() + "-" + UUID.randomUUID() + ".json");
            Files.writeString(target, new GsonBuilder().setPrettyPrinting().create().toJson(report),
                    StandardCharsets.UTF_8, java.nio.file.StandardOpenOption.CREATE_NEW);
            return target;
        } catch (IOException | SecurityException e) {
            throw new IOException("无法保存本地 AI 分析报告，请检查输出目录权限。");
        }
    }
}
