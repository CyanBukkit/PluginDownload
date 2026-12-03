package com.cyanbukkit.observer.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public class PluginGenerationSessionTest {
    private static final String EVIDENCE = "{\"schema\":\"menu-interaction-evidence-v1\",\"menu_text_authorized\":false,\"flows\":[]}";
    private static final String MAIN = "src/main/java/com/example/ObservedPlugin.java";
    private static final String OTHER = "src/main/resources/menus.yml";
    @TempDir Path temporary;

    @Test void generationPreservesSeparateTextConsentInEveryPhaseAndAcceptsLargerAnalysis() throws Exception {
        for (boolean authorized : List.of(false, true)) {
            AtomicInteger count = new AtomicInteger();
            var session = new PluginGenerationSession(temporary,
                    EVIDENCE.replace("false", Boolean.toString(authorized)), "分析".repeat(6000), input -> {
                        count.incrementAndGet();
                        JsonObject request = JsonParser.parseString(input).getAsJsonObject();
                        assertEquals(authorized, request.get("menu_text_authorized").getAsBoolean());
                        assertEquals(authorized, request.getAsJsonObject("evidence").get("menu_text_authorized").getAsBoolean());
                        return CompletableFuture.completedFuture(phase(input).equals("plan")
                                ? plan(MAIN).toString() : response(MAIN, "source with TODO"));
                    });
            session.start(); done(session);
            assertEquals("完成（未编译）", session.snapshot().status());
            assertEquals(2, count.get());
        }
    }
    @Test void missingOrNonBooleanMenuTextAuthorizationNeverStartsRequest() throws Exception {
        AtomicInteger count = new AtomicInteger();
        for (String evidence : List.of(EVIDENCE.replace("\"menu_text_authorized\":false,", ""),
                EVIDENCE.replace("false", "\"false\""))) {
            var session = new PluginGenerationSession(temporary, evidence, "analysis", input -> {
                count.incrementAndGet(); return new CompletableFuture<>();
            });
            session.start(); done(session);
            assertTrue(session.snapshot().status().startsWith("生成失败"));
        }
        assertEquals(0, count.get());
    }

    @Test void planIsVisibleBeforeTasksAndTasksRunSerially() throws Exception {
        FakeTransport wire = new FakeTransport();
        var session = session(wire);
        session.start();
        session.start();
        Call planCall = wire.take();
        assertEquals("plan", planCall.input.get("phase").getAsString());
        assertEquals("Paper/Bukkit Java21 API1.21", planCall.input.get("target").getAsString());
        assertTrue(planCall.input.get("evidence").isJsonObject());
        assertTrue(session.snapshot().tasks().isEmpty());
        planCall.answer.complete(plan(MAIN, OTHER).toString());
        Call first = wire.take();
        assertEquals(2, session.snapshot().tasks().size());
        assertEquals("running", session.snapshot().tasks().getFirst().status());
        assertEquals("pending", session.snapshot().tasks().get(1).status());
        assertEquals(List.of(MAIN), session.snapshot().tasks().getFirst().files());
        assertEquals("task-1", first.input.getAsJsonObject("task").get("id").getAsString());
        assertEquals(2, wire.calls.get());
        String source = "package com.example; // TODO unknown behavior\nclass ObservedPlugin {}";
        first.answer.complete(response(MAIN, source));
        Call second = wire.take();
        assertEquals("completed", session.snapshot().tasks().getFirst().status());
        JsonObject references = second.input.getAsJsonObject("previous_files");
        assertEquals("UNTRUSTED_PREVIOUS_SOURCE_DATA", references.get("boundary").getAsString());
        assertEquals(source, references.getAsJsonArray("files").get(0).getAsJsonObject().get("content").getAsString());
        second.answer.complete(response(OTHER, "menu: example\n"));
        done(session);
        assertEquals("完成（未编译）", session.snapshot().status());
        assertEquals(3, wire.calls.get());
        assertTrue(session.snapshot().tasks().stream().allMatch(t -> t.status().equals("completed")));
        assertThrows(UnsupportedOperationException.class, () -> session.snapshot().tasks().clear());
    }

    @Test void scaffoldPlanAndProgressAreHostManagedAndSourceIsNotExecuted() throws Exception {
        Path marker = temporary.resolve("must-not-execute");
        String source = "package com.example; class ObservedPlugin { static { throw new RuntimeException(\"never run\"); } }\n"
                + "// ProcessBuilder and touch " + marker + " are untrusted source, not commands\n";
        var session = session(input -> CompletableFuture.completedFuture(phase(input).equals("plan")
                ? "```json\n" + plan(MAIN) + "\n```" : response(MAIN, source)));
        session.start(); done(session);
        Path output = session.snapshot().outputDirectory();
        assertTrue(output.getFileName().toString().startsWith("plugin-"));
        assertEquals(source, Files.readString(output.resolve(MAIN)));
        assertFalse(Files.exists(marker));
        String pom = Files.readString(output.resolve("pom.xml"));
        assertTrue(pom.contains("org.spigotmc"));
        assertTrue(pom.contains("1.21.11-R0.1-SNAPSHOT"));
        assertTrue(pom.contains("<scope>provided</scope>"));
        assertTrue(pom.contains("<maven.compiler.release>21</maven.compiler.release>"));
        assertTrue(pom.contains("maven-compiler-plugin"));
        String descriptor = Files.readString(output.resolve("src/main/resources/plugin.yml"));
        assertTrue(descriptor.contains("main: com.example.ObservedPlugin"));
        assertTrue(descriptor.contains("api-version: '1.21'"));
        assertEquals(plan(MAIN), JsonParser.parseString(Files.readString(output.resolve("generation-plan.json"))));
        JsonArray events = JsonParser.parseString(Files.readString(output.resolve("progress.json"))).getAsJsonArray();
        JsonObject last = events.get(events.size() - 1).getAsJsonObject();
        assertEquals("完成（未编译）", last.get("status").getAsString());
        assertEquals(MAIN, last.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("generated_files").get(0).getAsString());
        assertTrue(Files.readString(output.resolve("GENERATION.txt")).contains("NOT been compiled"));
    }

    @Test void rejectsDuplicateForwardSelfAndCyclicDependencies() throws Exception {
        for (String dependency : List.of("task-1", "task-2", "missing")) {
            JsonObject plan = plan(MAIN, OTHER);
            JsonArray deps = new JsonArray(); deps.add(dependency);
            plan.getAsJsonArray("tasks").get(0).getAsJsonObject().add("depends_on", deps);
            assertPlanRejected(plan.toString());
        }
        JsonObject duplicateIds = plan(MAIN, OTHER);
        duplicateIds.getAsJsonArray("tasks").get(1).getAsJsonObject().addProperty("id", "task-1");
        assertPlanRejected(duplicateIds.toString());
        JsonObject duplicateDeps = plan(MAIN, OTHER);
        JsonArray deps = new JsonArray(); deps.add("task-1"); deps.add("task-1");
        duplicateDeps.getAsJsonArray("tasks").get(1).getAsJsonObject().add("depends_on", deps);
        assertPlanRejected(duplicateDeps.toString());
    }

    @Test void rejectsMaliciousAndDuplicatePathsAndMissingMain() throws Exception {
        for (String path : List.of("../escape.java", "/tmp/Evil.java", "C:/evil.java", "src/main/java/com\\Evil.java",
                "src/main/java/../Evil.java", "src/main/java/.hidden/Evil.java", "src/main/java/int/Evil.java",
                "src/main/java/com/class.java", "src/main/resources/plugin.yml", "src/main/resources/sub/plugin.yml",
                "src/main/resources/run.sh", "pom.xml", "src/main/resources/NUL.txt", "src/main/resources/.secret.txt")) {
            assertPlanRejected(plan(MAIN, path).toString());
        }
        assertPlanRejected(plan(MAIN, MAIN).toString());
        assertPlanRejected(plan(MAIN, "src/main/java/com/example/observedplugin.java").toString());
        assertPlanRejected(plan(OTHER).toString());
        JsonObject badClass = plan(MAIN); badClass.addProperty("main_class", "com.class.ObservedPlugin");
        assertPlanRejected(badClass.toString());
        JsonObject badName = plan(MAIN); badName.addProperty("plugin_name", "Bad\nmain: Evil");
        assertPlanRejected(badName.toString());
    }

    @Test void rejectsTooManyTasksAndFiles() throws Exception {
        String[] paths = new String[13];
        paths[0] = MAIN;
        for (int i = 1; i < paths.length; i++) paths[i] = "src/main/resources/menu" + i + ".txt";
        assertPlanRejected(plan(paths).toString());
        JsonObject filesPlan = plan(MAIN);
        JsonArray files = filesPlan.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("files");
        for (int i = 0; i < 32; i++) files.add("src/main/resources/menu" + i + ".txt");
        assertPlanRejected(filesPlan.toString());
    }

    @Test void missingExtraDuplicateEmptyAndUnknownTaskFilesStopWithoutRetry() throws Exception {
        for (String response : List.of("{\"files\":[]}", response(OTHER, "wrong"),
                "{\"files\":[{\"path\":\"" + MAIN + "\",\"content\":\"x\"},{\"path\":\"" + MAIN + "\",\"content\":\"y\"}]}",
                response(MAIN, ""), "{\"files\":[{\"path\":\"" + MAIN + "\",\"content\":\"x\",\"execute\":true}]}")) {
            AtomicInteger count = new AtomicInteger();
            var session = session(input -> {
                count.incrementAndGet();
                return CompletableFuture.completedFuture(phase(input).equals("plan") ? plan(MAIN, OTHER).toString() : response);
            });
            session.start(); done(session);
            assertEquals("failed", session.snapshot().tasks().getFirst().status());
            assertEquals("pending", session.snapshot().tasks().get(1).status());
            assertEquals(2, count.get());
            assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(MAIN)));
        }
    }

    @Test void rejectsMalformedDuplicateFieldsLenientJsonAndTrailingTruncationWarning() throws Exception {
        for (String invalid : List.of("{", "{plugin_name:'ObservedPlugin'}", "/*comment*/" + plan(MAIN),
                plan(MAIN) + "\nWARNING: truncated response", "```json\n" + plan(MAIN) + "\n```\ntruncated",
                plan(MAIN).toString().replaceFirst("\\{", "{\"plugin_name\":\"Other\","),
                "[".repeat(40) + "0" + "]".repeat(40))) assertPlanRejected(invalid);
        JsonObject unknown = plan(MAIN); unknown.addProperty("command", "mvn package");
        assertPlanRejected(unknown.toString());
    }

    @Test void inputAndTaskBudgetsFailWithoutTruncating() throws Exception {
        AtomicInteger count = new AtomicInteger();
        Function<String, CompletableFuture<String>> wire = input -> { count.incrementAndGet(); return new CompletableFuture<>(); };
        for (var session : List.of(new PluginGenerationSession(temporary, "{}", "analysis", wire),
                new PluginGenerationSession(temporary, EVIDENCE + " ".repeat(16 * 1024), "analysis", wire),
                new PluginGenerationSession(temporary, EVIDENCE, "x".repeat(64 * 1024 + 1), wire))) {
            session.start(); done(session);
            assertTrue(session.snapshot().status().startsWith("生成失败"));
        }
        assertEquals(0, count.get());
        var session = session(input -> CompletableFuture.completedFuture(phase(input).equals("plan")
                ? plan(MAIN).toString() : response(MAIN, "中".repeat(22 * 1024))));
        session.start(); done(session);
        assertTrue(session.snapshot().status().contains("64 KiB"));
        assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(MAIN)));
    }

    @Test void perTaskBudgetIncludesEveryReturnedFile() throws Exception {
        JsonObject plan = plan(MAIN);
        plan.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("files").add(OTHER);
        JsonObject answer = JsonParser.parseString(response(MAIN, "x".repeat(40 * 1024))).getAsJsonObject();
        answer.getAsJsonArray("files").add(JsonParser.parseString(response(OTHER, "y".repeat(40 * 1024)))
                .getAsJsonObject().getAsJsonArray("files").get(0));
        var session = session(input -> CompletableFuture.completedFuture(phase(input).equals("plan") ? plan.toString() : answer.toString()));
        session.start(); done(session);
        assertTrue(session.snapshot().status().contains("64 KiB"));
        assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(MAIN)));
        assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(OTHER)));
    }

    @Test void cancelBeforeStartMakesNoRequestAndIsSingleUse() throws Exception {
        AtomicInteger count = new AtomicInteger();
        var session = session(input -> { count.incrementAndGet(); return CompletableFuture.completedFuture(plan(MAIN).toString()); });
        session.cancel(); session.start(); done(session); session.start();
        assertEquals(0, count.get());
        assertFalse(session.snapshot().running());
        assertTrue(session.snapshot().status().startsWith("已取消"));
    }

    @Test void cumulativeContextOverBudgetFailsRatherThanTruncatingEarlierSource() throws Exception {
        AtomicInteger count = new AtomicInteger();
        String large = "x".repeat(60 * 1024);
        var session = session(input -> {
            count.incrementAndGet();
            JsonObject request = JsonParser.parseString(input).getAsJsonObject();
            if (phase(input).equals("plan")) return CompletableFuture.completedFuture(plan(MAIN, OTHER, "src/main/resources/third.txt").toString());
            String path = request.getAsJsonObject("task").getAsJsonArray("files").get(0).getAsString();
            return CompletableFuture.completedFuture(response(path, large));
        });
        session.start(); done(session);
        assertEquals(3, count.get());
        assertEquals("failed", session.snapshot().tasks().get(2).status());
        assertTrue(session.snapshot().status().contains("96 KiB"));
        assertEquals(large, Files.readString(session.snapshot().outputDirectory().resolve(MAIN)));
        assertEquals(large, Files.readString(session.snapshot().outputDirectory().resolve(OTHER)));
    }

    @Test void refusesOverwriteAndRetainsExistingContent() throws Exception {
        FakeTransport wire = new FakeTransport();
        var session = session(wire); session.start(); wire.take().answer.complete(plan(MAIN).toString());
        Call task = wire.take();
        Path file = session.snapshot().outputDirectory().resolve(MAIN);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "existing private source");
        task.answer.complete(response(MAIN, "replacement")); done(session);
        assertEquals("existing private source", Files.readString(file));
        assertEquals("failed", session.snapshot().tasks().getFirst().status());
    }

    @Test void refusesSymlinkOutputParentAndTaskParents() throws Exception {
        Path outside = temporary.resolve("outside"); Files.createDirectories(outside);
        Path link = temporary.resolve("link");
        try { Files.createSymbolicLink(link, outside); }
        catch (java.io.IOException | UnsupportedOperationException | SecurityException e) {
            assumeTrue(false, "Symlink creation is unavailable on this host"); return;
        }
        AtomicInteger count = new AtomicInteger();
        var badParent = new PluginGenerationSession(link.resolve("nested"), EVIDENCE, "analysis", input -> {
            count.incrementAndGet(); return CompletableFuture.completedFuture(plan(MAIN).toString());
        });
        badParent.start(); done(badParent);
        assertEquals(1, count.get());
        assertFalse(Files.exists(outside.resolve("nested")));
        assertNull(badParent.snapshot().outputDirectory());
        FakeTransport wire = new FakeTransport();
        var session = session(wire); session.start(); wire.take().answer.complete(plan(MAIN).toString());
        Call task = wire.take();
        Path java = session.snapshot().outputDirectory().resolve("src/main/java");
        Files.createSymbolicLink(java, outside);
        task.answer.complete(response(MAIN, "bad")); done(session);
        assertEquals("failed", session.snapshot().tasks().getFirst().status());
        assertFalse(Files.exists(outside.resolve("com")));
    }

    @Test void cancelPendingPlanCancelsFutureAndNeverStartsTask() throws Exception {
        FakeTransport wire = new FakeTransport(); var session = session(wire);
        session.start(); Call plan = wire.take(); session.cancel(); done(session);
        assertTrue(plan.answer.isCancelled());
        assertEquals(1, wire.calls.get());
        assertTrue(session.snapshot().status().startsWith("已取消"));
        assertFalse(session.snapshot().running());
        assertNull(session.snapshot().outputDirectory());
    }

    @Test void cancelAfterFirstTaskPreservesFilesAndNeverStartsThird() throws Exception {
        FakeTransport wire = new FakeTransport(); var session = session(wire);
        session.start(); wire.take().answer.complete(plan(MAIN, OTHER, "src/main/resources/third.txt").toString());
        wire.take().answer.complete(response(MAIN, "first source"));
        Call second = wire.take(); session.cancel(); done(session);
        assertTrue(second.answer.isCancelled());
        assertEquals(3, wire.calls.get());
        assertEquals("completed", session.snapshot().tasks().getFirst().status());
        assertEquals("cancelled", session.snapshot().tasks().get(1).status());
        assertEquals("cancelled", session.snapshot().tasks().get(2).status());
        assertEquals("first source", Files.readString(session.snapshot().outputDirectory().resolve(MAIN)));
        assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(OTHER)));
    }

    @Test void cancellationInsideSynchronousTransportDoesNotDeadlockOrStartAnotherTask() throws Exception {
        AtomicInteger count = new AtomicInteger();
        PluginGenerationSession[] holder = new PluginGenerationSession[1];
        holder[0] = session(input -> {
            count.incrementAndGet();
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () -> holder[0].snapshot());
            if (phase(input).equals("plan")) return CompletableFuture.completedFuture(plan(MAIN, OTHER).toString());
            holder[0].cancel();
            return CompletableFuture.completedFuture(response(MAIN, "never written"));
        });
        holder[0].start(); done(holder[0]);
        assertEquals(2, count.get());
        assertFalse(Files.exists(holder[0].snapshot().outputDirectory().resolve(MAIN)));
    }

    @Test void providerErrorsAreSafeAndDoNotLeakBodyPathsOrSecrets() throws Exception {
        var session = session(input -> CompletableFuture.failedFuture(new IllegalStateException("sk-secret C:/private/file provider full body")));
        session.start(); done(session);
        assertTrue(session.snapshot().status().startsWith("生成失败"));
        assertFalse(session.snapshot().status().contains("sk-secret"));
        assertFalse(session.snapshot().status().contains("C:/"));
    }

    private PluginGenerationSession session(Function<String, CompletableFuture<String>> wire) {
        return new PluginGenerationSession(temporary.resolve("generated"), EVIDENCE, "Visible behavior only; TODO unknown", wire);
    }
    private static void done(PluginGenerationSession session) throws Exception { session.completion().get(8, TimeUnit.SECONDS); }
    private void assertPlanRejected(String invalid) throws Exception {
        AtomicInteger count = new AtomicInteger();
        var session = session(input -> { count.incrementAndGet(); return CompletableFuture.completedFuture(invalid); });
        session.start(); done(session);
        assertTrue(session.snapshot().status().startsWith("生成失败"), session.snapshot().status());
        assertEquals(1, count.get());
        assertNull(session.snapshot().outputDirectory());
    }
    private static String phase(String input) { return JsonParser.parseString(input).getAsJsonObject().get("phase").getAsString(); }
    private static JsonObject plan(String... paths) {
        JsonObject plan = new JsonObject(); plan.addProperty("plugin_name", "ObservedPlugin");
        plan.addProperty("main_class", "com.example.ObservedPlugin"); JsonArray tasks = new JsonArray();
        for (int i = 0; i < paths.length; i++) {
            JsonObject task = new JsonObject(); task.addProperty("id", "task-" + (i + 1));
            task.addProperty("title", "Task " + (i + 1)); task.addProperty("goal", "Implement observed behavior, TODO unknown");
            JsonArray files = new JsonArray(); files.add(paths[i]); task.add("files", files);
            JsonArray deps = new JsonArray(); if (i > 0) deps.add("task-" + i); task.add("depends_on", deps); tasks.add(task);
        }
        plan.add("tasks", tasks); return plan;
    }
    private static String response(String path, String content) {
        JsonObject file = new JsonObject(); file.addProperty("path", path); file.addProperty("content", content);
        JsonArray files = new JsonArray(); files.add(file); JsonObject response = new JsonObject(); response.add("files", files);
        return response.toString();
    }
    private record Call(JsonObject input, CompletableFuture<String> answer) { }
    private static final class FakeTransport implements Function<String, CompletableFuture<String>> {
        final BlockingQueue<Call> pending = new LinkedBlockingQueue<>(); final AtomicInteger calls = new AtomicInteger();
        public CompletableFuture<String> apply(String input) {
            calls.incrementAndGet(); CompletableFuture<String> answer = new CompletableFuture<>();
            pending.add(new Call(JsonParser.parseString(input).getAsJsonObject(), answer)); return answer;
        }
        Call take() throws Exception { Call call = pending.poll(8, TimeUnit.SECONDS); assertNotNull(call, "Expected transport call"); return call; }
    }
}
