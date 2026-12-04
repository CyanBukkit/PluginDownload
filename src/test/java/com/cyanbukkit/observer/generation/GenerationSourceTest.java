package com.cyanbukkit.observer.generation;

import com.cyanbukkit.observer.ai.AnalysisResult;
import com.cyanbukkit.observer.analysis.MenuInteractionTimeline;
import com.cyanbukkit.observer.analysis.TraceParser;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class GenerationSourceTest {
    @TempDir Path root;

    @Test void persistedReportReopensOnlyItsSingleRecordingWithoutInMemoryAnalysis() throws Exception {
        Path trace = trace("first", true);
        Path report = report(trace, false, "first analysis");
        Path other = trace("second", true);
        Path otherReport = report(other, false, "unrelated analysis");
        assertEquals(List.of(report), GenerationSource.reports(trace));
        assertEquals(List.of(otherReport), GenerationSource.reports(other));
        var input = GenerationSource.load(root, trace, report, false);
        assertEquals("first analysis", input.analysis());
        assertEquals("SINGLE_RECORDING_COMPARISON_DATA", input.recordingReference().get("boundary").getAsString());
        assertTrue(input.recordingReference().get("trace_sha256").getAsString().matches("[0-9a-f]{64}"));
        assertFalse(input.evidence().contains("RAW_NBT_SECRET_CANARY"));
        assertFalse(input.evidence().contains("private-session-first"));
        assertFalse(JsonParser.parseString(input.evidence()).getAsJsonObject()
                .getAsJsonArray("flows").get(0).getAsJsonObject().has("title"));
        assertThrows(IOException.class, () -> GenerationSource.load(root, trace, otherReport, false));
    }

    @Test void copiedReportRenamedTraceAndModifiedTraceCannotBeMixed() throws Exception {
        Path first = trace("first", true);
        Path report = report(first, false, "first analysis");
        Path second = trace("second", true);
        Path directory = GenerationSource.reportDirectory(second);
        Files.createDirectories(directory);
        Path copied = Files.copy(report, directory.resolve(report.getFileName()));
        assertThrows(IOException.class, () -> GenerationSource.load(root, second, copied, false));
        // Even altering the name metadata cannot make an unrelated recording match its raw fingerprint.
        JsonObject saved = JsonParser.parseString(Files.readString(copied)).getAsJsonObject();
        saved.getAsJsonObject("recording_source").addProperty("trace_file", second.getFileName().toString());
        Files.writeString(copied, saved.toString());
        assertThrows(IOException.class, () -> GenerationSource.load(root, second, copied, false));
        Files.writeString(first, Files.readString(first).replace("diamond", "emerald"));
        assertThrows(IOException.class, () -> GenerationSource.load(root, first, report, false));
    }

    @Test void oldReportRequiresBothStoredEvidenceHashAndRawFingerprint() throws Exception {
        Path trace = trace("legacy", true);
        var scan = new TraceParser().scan(trace);
        String evidence = MenuInteractionTimeline.aiSummary(scan.interactionTimeline(), false);
        Path directory = GenerationSource.reportDirectory(trace);
        Path report = new AnalysisResult("test", Instant.now(), 0.2, 30, 100,
                GenerationSource.sha256(evidence), "legacy analysis").save(directory);
        Files.writeString(directory.resolve("ai-summary.json"), evidence);
        JsonObject local = new JsonObject(); local.add("overview", scan.overview());
        Files.writeString(directory.resolve("analysis-report.json"), local.toString());
        assertEquals("legacy analysis", GenerationSource.load(root, trace, report, false).analysis());
        Files.writeString(directory.resolve("ai-summary.json"), evidence + " ");
        assertThrows(IOException.class, () -> GenerationSource.load(root, trace, report, false));
    }

    @Test void snapshotSurvivesOverwrittenSummaryAndTextConsentCannotBeBypassed() throws Exception {
        Path trace = trace("one", true);
        Path report = report(trace, true, "authorized text analysis");
        Files.writeString(report.getParent().resolve("ai-summary.json"), "a later summary");
        assertThrows(IOException.class, () -> GenerationSource.load(root, trace, report, false));
        var input = GenerationSource.load(root, trace, report, true);
        assertTrue(input.evidence().contains("商店"));
        assertTrue(JsonParser.parseString(input.evidence()).getAsJsonObject().get("menu_text_authorized").getAsBoolean());
    }

    @Test void evidenceSnapshotTamperingFailsBeforeGeneration() throws Exception {
        Path trace = trace("one", true);
        Path report = report(trace, false, "analysis");
        JsonObject saved = JsonParser.parseString(Files.readString(report)).getAsJsonObject();
        saved.getAsJsonObject("recording_source").addProperty("evidence", "{}");
        Files.writeString(report, saved.toString());
        assertThrows(IOException.class, () -> GenerationSource.load(root, trace, report, false));
    }

    @Test void incompleteAndConcatenatedSessionsNeverGenerateOnePlugin() throws Exception {
        Path incomplete = trace("incomplete", false);
        Path report = report(incomplete, false, "analysis");
        assertThrows(IOException.class, () -> GenerationSource.load(root, incomplete, report, false));
        Path first = trace("one", true), second = trace("two", true);
        Files.writeString(first, Files.readString(first) + Files.readString(second));
        Path mergedReport = report(first, false, "two-session report");
        assertThrows(IOException.class, () -> GenerationSource.load(root, first, mergedReport, false));
    }

    private Path report(Path trace, boolean text, String analysis) throws Exception {
        var scan = new TraceParser().scan(trace);
        String evidence = MenuInteractionTimeline.aiSummary(scan.interactionTimeline(), text);
        return new AnalysisResult("test", Instant.now(), 0.2, 30, 100, GenerationSource.sha256(evidence), analysis)
                .save(GenerationSource.reportDirectory(trace), trace, scan.overview().get("raw_sha256").getAsString(), evidence);
    }

    private Path trace(String name, boolean complete) throws Exception {
        Path path = root.resolve(name + ".jsonl");
        String session = "private-session-" + name;
        String rows = """
                {"session":"%s","seq":1,"elapsed_ns":0,"kind":"session_start","fields":{}}
                {"session":"%s","seq":2,"elapsed_ns":10,"kind":"packet","fields":{"direction":"S2C","packet_id":"minecraft:open_screen","sync_id":1,"screen_type":"minecraft:generic_9x1","title":"商店"}}
                {"session":"%s","seq":3,"elapsed_ns":20,"kind":"packet","fields":{"direction":"S2C","packet_id":"minecraft:container_set_content","sync_id":1,"stacks":[{"item":"minecraft:diamond","count":1,"nbt":"RAW_NBT_SECRET_CANARY"}]}}
                """.formatted(session, session, session);
        if (complete) rows += "{\"session\":\"" + session + "\",\"elapsed_ns\":30,\"kind\":\"session_end\",\"dropped\":0}\n";
        Files.writeString(path, rows);
        return path;
    }
}
