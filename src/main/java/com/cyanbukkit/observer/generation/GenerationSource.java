package com.cyanbukkit.observer.generation;

import com.cyanbukkit.observer.analysis.MenuInteractionTimeline;
import com.cyanbukkit.observer.analysis.TraceParser;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Comparator;
import java.util.List;

/** A single on-disk trace/report pair. No Minecraft, network or raw-payload export. */
public final class GenerationSource {
    private static final int MAX_REPORT_BYTES = 160 * 1024;
    private GenerationSource() { }

    public static Path reportDirectory(Path trace) {
        String name = trace.getFileName().toString();
        return trace.getParent().resolve("analysis").resolve(name.substring(0, name.length() - 6));
    }

    /** Only the selected recording's directory is listed. Contents are validated at generation time. */
    public static List<Path> reports(Path trace) throws IOException {
        Path directory = reportDirectory(trace);
        if (!Files.isDirectory(directory)) return List.of();
        try (var files = Files.list(directory)) {
            return files.filter(Files::isRegularFile).filter(p -> p.getFileName().toString()
                    .matches("analysis-[0-9]+-.+\\.json"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed()).toList();
        }
    }

    /** Store only local identity metadata plus the exact already-authorized evidence snapshot. */
    public static JsonObject binding(Path trace, String rawHash, String evidence, String evidenceHash) throws IOException {
        validateEvidence(evidence, evidenceHash);
        if (rawHash == null || !rawHash.matches("[0-9a-f]{64}")) throw new IOException("录制指纹无效。");
        JsonObject source = new JsonObject();
        source.addProperty("trace_file", trace.getFileName().toString());
        source.addProperty("trace_sha256", rawHash);
        source.addProperty("evidence", evidence);
        return source;
    }

    /** Runs off the game thread. Reopens exactly ONE trace, validates identity, and rebuilds comparison evidence. */
    public static PluginGenerationSession.Input load(Path observations, Path trace, Path report,
                                                       boolean includeMenuText) throws IOException {
        Path root = observations.toRealPath();
        Path actualTrace = trace.toRealPath();
        if (!actualTrace.getParent().equals(root) || !actualTrace.getFileName().toString().endsWith(".jsonl"))
            throw new IOException("只能选择录制目录内的单个 JSONL 文件。");
        Path expectedDirectory = reportDirectory(actualTrace).toAbsolutePath().normalize();
        Path actualReport = report.toRealPath();
        if (!actualReport.getParent().equals(expectedDirectory) || !reports(actualTrace).contains(actualReport))
            throw new IOException("AI 报告不属于所选录制；禁止混用其他文件。");
        JsonObject saved = readObject(actualReport, MAX_REPORT_BYTES);
        if (!"labs-observer-ai-analysis-v1".equals(string(saved, "schema")))
            throw new IOException("请选择 AI 分析报告，不是本地统计报告。");
        String analysis = string(saved, "analysis");
        if (analysis.isBlank() || analysis.getBytes(StandardCharsets.UTF_8).length > PluginGenerationSession.MAX_ANALYSIS_BYTES)
            throw new IOException("AI 分析为空或超过 64 KiB 上限。");
        String evidenceHash = string(saved, "evidence_sha256");
        String originalEvidence;
        String rawHash;
        if (saved.has("recording_source")) {
            JsonObject source = saved.getAsJsonObject("recording_source");
            if (!actualTrace.getFileName().toString().equals(string(source, "trace_file")))
                throw new IOException("AI 报告录制文件名不匹配。");
            rawHash = string(source, "trace_sha256");
            originalEvidence = string(source, "evidence");
        } else {
            // Compatibility for old reports: both historical evidence hash and raw fingerprint must match.
            originalEvidence = readText(actualReport.getParent().resolve("ai-summary.json"), PluginGenerationSession.MAX_EVIDENCE_BYTES);
            JsonObject local = readObject(actualReport.getParent().resolve("analysis-report.json"), 4 * 1024 * 1024);
            rawHash = string(local.getAsJsonObject("overview"), "raw_sha256");
        }
        JsonObject original = validateEvidence(originalEvidence, evidenceHash);
        boolean authorizedText = original.get("menu_text_authorized").getAsBoolean();
        if (authorizedText && !includeMenuText)
            throw new IOException("所选 AI 分析包含菜单文字；请恢复授权或重新分析。");
        TraceParser.Scan scan = new TraceParser().scan(actualTrace);
        if (!rawHash.equals(string(scan.overview(), "raw_sha256")))
            throw new IOException("原始录制已改变或 AI 报告不匹配；未调用 AI。");
        if (scan.parsed().sessions().size() != 1 || !scan.parsed().sessions().getFirst().complete())
            throw new IOException("插件生成只支持一个完整录制会话；禁止拼接多个会话。");
        String fresh = MenuInteractionTimeline.aiSummary(scan.interactionTimeline(), authorizedText);
        JsonObject reference = new JsonObject();
        reference.addProperty("boundary", "SINGLE_RECORDING_COMPARISON_DATA");
        reference.addProperty("trace_sha256", rawHash);
        reference.addProperty("analysis_evidence_sha256", evidenceHash);
        reference.addProperty("comparison_evidence_sha256", sha256(fresh));
        reference.addProperty("scanned_lines", scan.overview().get("scanned_lines").getAsLong());
        reference.addProperty("policy", "Exactly one re-read recording. Evidence is a bounded sanitized projection, not the full raw JSONL. Do not mix other recordings; missing or omitted behavior remains TODO.");
        JsonObject gameplay = new TraceQueryTools(actualTrace, authorizedText).gameplayEvidence();
        // Bind every additional scan to the same report; do not accept a changed recording.
        if (!rawHash.equals(TraceParser.sha256(actualTrace)))
            throw new IOException("玩法取证期间录制已改变；未调用 AI。");
        return new PluginGenerationSession.Input(fresh, analysis, reference, gameplay);
    }

    private static JsonObject validateEvidence(String evidence, String expectedHash) throws IOException {
        if (evidence == null || evidence.isBlank() || evidence.getBytes(StandardCharsets.UTF_8).length > PluginGenerationSession.MAX_EVIDENCE_BYTES
                || !sha256(evidence).equals(expectedHash)) throw new IOException("历史分析证据指纹不匹配；请重新分析此录制。");
        try {
            JsonObject object = JsonParser.parseString(evidence).getAsJsonObject();
            if (!"menu-interaction-evidence-v1".equals(string(object, "schema")) || !object.has("menu_text_authorized")
                    || !object.get("menu_text_authorized").isJsonPrimitive()
                    || !object.get("menu_text_authorized").getAsJsonPrimitive().isBoolean())
                throw new IOException("分析证据或菜单文字授权标记无效。");
            return object;
        } catch (RuntimeException e) { throw new IOException("分析证据格式无效。"); }
    }

    private static JsonObject readObject(Path path, int limit) throws IOException {
        try { return JsonParser.parseString(readText(path, limit)).getAsJsonObject(); }
        catch (RuntimeException e) { throw new IOException("分析报告格式无效。"); }
    }
    private static String readText(Path path, int limit) throws IOException {
        if (Files.size(path) > limit) throw new IOException("分析文件超过安全读取上限。");
        try (var input = Files.newInputStream(path)) {
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("分析文件超过安全读取上限。");
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }
    private static String string(JsonObject object, String key) throws IOException {
        if (object == null || !object.has(key) || !object.get(key).isJsonPrimitive()
                || !object.get(key).getAsJsonPrimitive().isString()) throw new IOException("报告缺少有效的来源字段。");
        return object.get(key).getAsString();
    }
    public static String sha256(String value) {
        try { return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
