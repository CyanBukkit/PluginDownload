package com.cyanbukkit.observer.generation;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

public class PluginGenerationSessionTest {
    private static final String EVIDENCE = """
            {"schema":"menu-interaction-evidence-v1","menu_text_authorized":false,"flows":[
            {"flow_id":"menu-1","steps":[{"evidence_id":"s:e1"},{"evidence_id":"s:e2"}]}]}
            """;
    private static final String MAIN = "src/main/java/com/example/ObservedPlugin.java";
    private static final String STATE = "src/main/java/com/example/GameState.java";
    private static final String GAME = "src/main/java/com/example/Gameplay.java";
    private static final String OTHER = "src/main/resources/menus.yml";
    private static final String SUCCESS = "源码已生成并通过流程静态核对（未编译、未运行）";
    private static final String STATE_SOURCE = "package com.example; public enum GameState { WAITING, PLAYING, FINISHED }\n";
    private static final String GAME_SOURCE = """
            package com.example;
            public final class Gameplay {
                private GameState state = GameState.WAITING;
                public void start() { if (state == GameState.WAITING) state = GameState.PLAYING; }
                public void finish() { if (state == GameState.PLAYING) state = GameState.FINISHED; }
                public void reset() { state = GameState.WAITING; }
                public String state() { return state.name(); }
            }
            """;
    private static final String MAIN_SOURCE = """
            package com.example;
            public final class ObservedPlugin {
                private final Gameplay game = new Gameplay();
                public void start() { game.start(); }
                public void finish() { game.finish(); }
                public void reset() { game.reset(); }
                public String state() { return game.state(); }
            }
            """;
    @TempDir Path temporary;

    @Test void completeWorkflowRunsInOrderThenCompilesAndExercisesSyntheticLifecycle() throws Exception {
        FakeTransport wire = new FakeTransport();
        var session = session(wire);
        session.start(); session.start();
        Call design = wire.take();
        assertEquals("design", phase(design));
        assertTrue(session.snapshot().tasks().isEmpty());
        design.answer.complete(workflow().toString());
        Call planning = wire.take();
        assertEquals("plan", phase(planning));
        assertEquals(workflow(), planning.input.getAsJsonObject("workflow"));
        planning.answer.complete(plan().toString());
        Call framework = wire.take();
        assertEquals(3, session.snapshot().tasks().size());
        assertEquals("framework", session.snapshot().tasks().getFirst().stage());
        assertEquals("running", session.snapshot().tasks().getFirst().status());
        assertEquals("pending", session.snapshot().tasks().get(1).status());
        assertEquals(plan(), framework.input.getAsJsonObject("plan"));
        framework.answer.complete(response(STATE, STATE_SOURCE));
        Call gameplay = wire.take();
        assertEquals(STATE_SOURCE, prior(gameplay, STATE));
        assertEquals("gameplay", gameplay.input.getAsJsonObject("task").get("stage").getAsString());
        gameplay.answer.complete(response(GAME, GAME_SOURCE));
        Call integration = wire.take();
        assertEquals(GAME_SOURCE, prior(integration, GAME));
        integration.answer.complete(response(MAIN, MAIN_SOURCE));
        Call review = wire.take();
        assertEquals("review", phase(review));
        assertTrue(session.snapshot().running());
        assertEquals(MAIN_SOURCE, prior(review, MAIN));
        review.answer.complete(review(true).toString());
        done(session);
        assertEquals(SUCCESS, session.snapshot().status());
        assertEquals(6, wire.calls.get());
        assertTrue(session.snapshot().tasks().stream().allMatch(t -> t.status().equals("completed")));
        assertThrows(UnsupportedOperationException.class, () -> session.snapshot().tasks().clear());
        Path output = session.snapshot().outputDirectory();
        assertEquals(workflow(), JsonParser.parseString(Files.readString(output.resolve("docs/workflow.json"))));
        assertTrue(JsonParser.parseString(Files.readString(output.resolve("docs/flow-review-1.json")))
                .getAsJsonObject().get("passed").getAsBoolean());
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "Behavioral fixture requires the configured JDK 21");
        Path classes = Files.createDirectory(temporary.resolve("classes"));
        assertEquals(0, compiler.run(null, null, null, "-d", classes.toString(),
                output.resolve(STATE).toString(), output.resolve(GAME).toString(), output.resolve(MAIN).toString()));
        try (var loader = new java.net.URLClassLoader(new java.net.URL[]{classes.toUri().toURL()}, null)) {
            Class<?> type = loader.loadClass("com.example.ObservedPlugin");
            Object game = type.getConstructor().newInstance();
            assertEquals("WAITING", type.getMethod("state").invoke(game));
            type.getMethod("finish").invoke(game);
            assertEquals("WAITING", type.getMethod("state").invoke(game));
            type.getMethod("start").invoke(game);
            assertEquals("PLAYING", type.getMethod("state").invoke(game));
            type.getMethod("finish").invoke(game);
            assertEquals("FINISHED", type.getMethod("state").invoke(game));
            type.getMethod("start").invoke(game);
            assertEquals("FINISHED", type.getMethod("state").invoke(game));
            type.getMethod("reset").invoke(game);
            assertEquals("WAITING", type.getMethod("state").invoke(game));
        }
        JsonArray journal = JsonParser.parseString(Files.readString(output.resolve("progress.json"))).getAsJsonArray();
        assertEquals(SUCCESS, journal.get(journal.size() - 1).getAsJsonObject().get("status").getAsString());
    }

    @Test void consentSourceBindingAndLargeAnalysisSurviveEveryPhase() throws Exception {
        for (boolean authorized : List.of(false, true)) {
            AtomicInteger calls = new AtomicInteger(), loads = new AtomicInteger();
            Thread caller = Thread.currentThread();
            JsonObject reference = json("{\"trace_sha256\":\"single-trace\"}");
            String analysis = "分析".repeat(6000);
            var session = new PluginGenerationSession(temporary, () -> {
                assertNotSame(caller, Thread.currentThread()); loads.incrementAndGet();
                return new PluginGenerationSession.Input(EVIDENCE.replace("false", Boolean.toString(authorized)), analysis, reference);
            }, input -> {
                calls.incrementAndGet();
                JsonObject request = json(input);
                assertEquals(authorized, request.get("menu_text_authorized").getAsBoolean());
                assertEquals(authorized, request.getAsJsonObject("evidence").get("menu_text_authorized").getAsBoolean());
                assertEquals(reference, request.getAsJsonObject("recording_reference"));
                assertEquals(analysis, request.get("analysis").getAsString());
                return CompletableFuture.completedFuture(answer(request));
            });
            session.start(); done(session);
            assertEquals(SUCCESS, session.snapshot().status());
            assertEquals(6, calls.get()); assertEquals(1, loads.get());
            assertEquals(reference, JsonParser.parseString(Files.readString(session.snapshot().outputDirectory().resolve("generation-source.json"))));
        }
    }

    @Test void explorerRunsFirstAndItsWholeSurveyReachesDesignAndReview() throws Exception {
        AtomicInteger explores = new AtomicInteger(), calls = new AtomicInteger();
        String survey = "等待→开始→战斗→结算→重置，末尾机制不能丢失";
        var session = new PluginGenerationSession(temporary, () -> new PluginGenerationSession.Input(EVIDENCE, "analysis", null), input -> {
            calls.incrementAndGet();
            JsonObject request = json(input);
            assertEquals(1, explores.get());
            assertTrue(request.get("analysis").getAsString().endsWith(survey));
            return CompletableFuture.completedFuture(answer(request));
        }, () -> { explores.incrementAndGet(); return CompletableFuture.completedFuture(survey); });
        session.start(); done(session);
        assertEquals(SUCCESS, session.snapshot().status()); assertEquals(6, calls.get());
    }

    @Test void oversizedSurveyIsRejectedWithoutDroppingEndingMechanisms() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        var session = new PluginGenerationSession(temporary, () -> new PluginGenerationSession.Input(EVIDENCE, "x".repeat(60 * 1024), null),
                input -> { calls.incrementAndGet(); return new CompletableFuture<>(); },
                () -> CompletableFuture.completedFuture("y".repeat(8 * 1024)));
        session.start(); done(session);
        assertTrue(session.snapshot().status().contains("未截断完整流程")); assertEquals(0, calls.get());
    }

    @Test void designCannotSkipEvidenceOrInventReferencesOrDuplicateRequirements() throws Exception {
        for (String bad : List.of("missing", "invented", "duplicate", "empty")) {
            JsonObject design = workflow();
            JsonArray requirements = design.getAsJsonArray("requirements");
            if (bad.equals("missing")) requirements.get(0).getAsJsonObject().getAsJsonArray("evidence_ids").remove(2);
            if (bad.equals("invented")) requirements.get(0).getAsJsonObject().getAsJsonArray("evidence_ids").add("s:e999");
            if (bad.equals("duplicate")) requirements.add(requirements.get(0).deepCopy());
            if (bad.equals("empty")) requirements.remove(0);
            AtomicInteger calls = new AtomicInteger();
            var session = session(input -> { calls.incrementAndGet(); return CompletableFuture.completedFuture(design.toString()); });
            session.start(); done(session);
            assertFailed(session); assertEquals(1, calls.get()); assertNull(session.snapshot().outputDirectory());
        }
    }

    @Test void planRejectsMissingCoverageWrongOrderAndDisconnectedIntegration() throws Exception {
        for (String flaw : List.of("no-gameplay", "no-integration", "wrong-order", "missing-gameplay-cover", "missing-integration-cover", "detached", "main-not-last")) {
            JsonObject plan = plan(); JsonArray tasks = plan.getAsJsonArray("tasks");
            if (flaw.equals("no-gameplay")) tasks.get(1).getAsJsonObject().addProperty("stage", "framework");
            if (flaw.equals("no-integration")) tasks.get(2).getAsJsonObject().addProperty("stage", "gameplay");
            if (flaw.equals("wrong-order")) tasks.get(0).getAsJsonObject().addProperty("stage", "integration");
            if (flaw.equals("missing-gameplay-cover")) tasks.get(1).getAsJsonObject().add("covers", new JsonArray());
            if (flaw.equals("missing-integration-cover")) tasks.get(2).getAsJsonObject().add("covers", new JsonArray());
            if (flaw.equals("detached")) tasks.get(2).getAsJsonObject().add("depends_on", strings("task-1"));
            if (flaw.equals("main-not-last")) {
                tasks.get(0).getAsJsonObject().add("files", strings(MAIN));
                tasks.get(2).getAsJsonObject().add("files", strings(STATE));
            }
            assertPlanRejected(plan.toString());
        }
    }

    @Test void planRejectsDuplicateForwardSelfCyclicAndUnknownDependencies() throws Exception {
        for (String dependency : List.of("task-1", "task-2", "missing")) {
            JsonObject plan = plan();
            plan.getAsJsonArray("tasks").get(0).getAsJsonObject().add("depends_on", strings(dependency));
            assertPlanRejected(plan.toString());
        }
        JsonObject duplicate = plan(); duplicate.getAsJsonArray("tasks").get(1).getAsJsonObject().addProperty("id", "task-1");
        assertPlanRejected(duplicate.toString());
        duplicate = plan(); duplicate.getAsJsonArray("tasks").get(1).getAsJsonObject().add("depends_on", strings("task-1", "task-1"));
        assertPlanRejected(duplicate.toString());
    }

    @Test void planRejectsUnsafePathsCaseCollisionsAndInvalidNames() throws Exception {
        for (String path : List.of("../escape.java", "/tmp/Evil.java", "C:/evil.java", "src/main/java/com\\Evil.java",
                "src/main/java/../Evil.java", "src/main/java/.hidden/Evil.java", "src/main/java/int/Evil.java",
                "src/main/java/com/class.java", "src/main/resources/plugin.yml", "src/main/resources/sub/plugin.yml",
                "src/main/resources/run.sh", "pom.xml", "src/main/resources/NUL.txt", "src/main/resources/.secret.txt",
                "src/main/java/com/example/gamestate.java")) {
            JsonObject plan = plan(); plan.getAsJsonArray("tasks").get(1).getAsJsonObject().getAsJsonArray("files").add(path);
            assertPlanRejected(plan.toString());
        }
        JsonObject invalid = plan(); invalid.addProperty("main_class", "com.class.Plugin"); assertPlanRejected(invalid.toString());
        invalid = plan(); invalid.addProperty("plugin_name", "Bad\nmain: Evil"); assertPlanRejected(invalid.toString());
        invalid = plan(); invalid.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("files").add(STATE);
        assertPlanRejected(invalid.toString());
    }

    @Test void taskAndFileLimitsAllowLargerProjectsButRemainBounded() throws Exception {
        JsonObject manyTasks = plan(); JsonArray tasks = manyTasks.getAsJsonArray("tasks");
        for (int i = 0; i < PluginGenerationSession.MAX_TASKS; i++) tasks.add(tasks.get(2).deepCopy());
        assertPlanRejected(manyTasks.toString());
        JsonObject manyFiles = plan(); JsonArray files = manyFiles.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("files");
        for (int i = 0; i < PluginGenerationSession.MAX_FILES; i++) files.add("src/main/resources/menu" + i + ".txt");
        assertPlanRejected(manyFiles.toString());
        JsonObject larger = plan(); files = larger.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("files");
        for (int i = 0; i < 40; i++) files.add("src/main/resources/menu" + i + ".txt");
        var session = session(input -> {
            JsonObject request = json(input);
            if (phase(request).equals("plan")) return CompletableFuture.completedFuture(larger.toString());
            return CompletableFuture.completedFuture(answer(request));
        });
        session.start(); done(session); assertEquals(SUCCESS, session.snapshot().status());
    }

    @Test void integrationCanRewriteOnlyAFileOwnedByADependency() throws Exception {
        JsonObject plan = plan();
        plan.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("files").add(MAIN);
        var session = session(input -> {
            JsonObject request = json(input);
            if (phase(request).equals("plan")) return CompletableFuture.completedFuture(plan.toString());
            if (phase(request).equals("task") && request.getAsJsonObject("task").get("stage").getAsString().equals("framework"))
                return CompletableFuture.completedFuture(response(STATE, STATE_SOURCE, MAIN, "package com.example; public class ObservedPlugin {}"));
            return CompletableFuture.completedFuture(answer(request));
        });
        session.start(); done(session);
        assertEquals(SUCCESS, session.snapshot().status());
        assertEquals(MAIN_SOURCE, Files.readString(session.snapshot().outputDirectory().resolve(MAIN)));
        JsonObject invalid = plan();
        invalid.getAsJsonArray("tasks").get(1).getAsJsonObject().getAsJsonArray("files").add(STATE);
        invalid.getAsJsonArray("tasks").get(1).getAsJsonObject().add("depends_on", new JsonArray());
        assertPlanRejected(invalid.toString());
    }

    @Test void reviewFindsMissingWiringThenRepairsAndReviewsAgain() throws Exception {
        AtomicInteger reviews = new AtomicInteger();
        var session = session(input -> {
            JsonObject request = json(input);
            if (phase(request).equals("review")) {
                assertEquals(MAIN_SOURCE, prior(request, MAIN));
                return CompletableFuture.completedFuture(review(reviews.incrementAndGet() > 1).toString());
            }
            return CompletableFuture.completedFuture(answer(request));
        });
        session.start(); done(session);
        assertEquals(SUCCESS, session.snapshot().status()); assertEquals(2, reviews.get());
        assertEquals(4, session.snapshot().tasks().size());
        assertEquals("repair-1", session.snapshot().tasks().getLast().id());
        assertTrue(Files.exists(session.snapshot().outputDirectory().resolve("docs/flow-review-2.json")));
    }

    @Test void repeatedMissingBehaviorStopsAfterTwoRepairsWithoutClaimingCompletion() throws Exception {
        AtomicInteger reviews = new AtomicInteger();
        var session = session(input -> {
            JsonObject request = json(input);
            if (phase(request).equals("review")) { reviews.incrementAndGet(); return CompletableFuture.completedFuture(review(false).toString()); }
            return CompletableFuture.completedFuture(answer(request));
        });
        session.start(); done(session); assertFailed(session);
        assertEquals(3, reviews.get()); assertEquals(5, session.snapshot().tasks().size());
        assertTrue(session.snapshot().status().contains("两轮修补上限"));
        assertEquals(MAIN_SOURCE, Files.readString(session.snapshot().outputDirectory().resolve(MAIN)));
    }

    @Test void reviewRejectsMissingDuplicateFakeCitationsAndUnplannedRepairs() throws Exception {
        for (String flaw : List.of("omitted", "duplicate", "fake", "no-proof", "outside", "new-file")) {
            JsonObject review = review(flaw.equals("outside") || flaw.equals("new-file") ? false : true);
            JsonArray checks = review.getAsJsonArray("checks");
            if (flaw.equals("omitted")) checks.remove(0);
            if (flaw.equals("duplicate")) checks.add(checks.get(0).deepCopy());
            if (flaw.equals("fake")) checks.get(0).getAsJsonObject().getAsJsonArray("citations").get(0).getAsJsonObject().addProperty("snippet", "fabricated source");
            if (flaw.equals("no-proof")) checks.get(0).getAsJsonObject().add("citations", new JsonArray());
            if (flaw.equals("outside")) review.getAsJsonObject("repair").add("files", strings("../external.java"));
            if (flaw.equals("new-file")) review.getAsJsonObject("repair").add("files", strings(OTHER));
            var session = session(input -> CompletableFuture.completedFuture(phase(json(input)).equals("review") ? review.toString() : answer(json(input))));
            session.start(); done(session); assertFailed(session); assertEquals(3, session.snapshot().tasks().size());
        }
    }

    @Test void unknownRulesNeverBecomeAClaimOfFullCompletion() throws Exception {
        JsonObject design = workflow(); design.getAsJsonArray("requirements").get(0).getAsJsonObject().getAsJsonArray("unknowns").add("未观察到奖励概率");
        var session = session(input -> CompletableFuture.completedFuture(phase(json(input)).equals("design") ? design.toString() : answer(json(input))));
        session.start(); done(session);
        assertTrue(session.snapshot().status().contains("待确认规则"));
        assertFalse(session.snapshot().status().contains("通过"));
    }

    @Test void truncatedEvidenceNeverBecomesAClaimOfCompleteCoverage() throws Exception {
        for (String flag : List.of("\"omitted_menu_flows\":2", "\"budget_omitted_steps\":1", "\"contents_missing_or_truncated\":true")) {
            String evidence = EVIDENCE.replace("\"flows\":", flag + ",\"flows\":");
            var session = new PluginGenerationSession(temporary, evidence, "analysis",
                    input -> CompletableFuture.completedFuture(answer(json(input))));
            session.start(); done(session);
            assertTrue(session.snapshot().status().contains("完整性未验证"), session.snapshot().status());
            assertFalse(session.snapshot().status().contains("通过"));
            assertTrue(json(Files.readString(session.snapshot().outputDirectory().resolve("docs/flow-review-1.json")))
                    .get("evidence_incomplete").getAsBoolean());
        }
    }

    @Test void everyRequirementNeedsBothImplementationAndIntegrationCoverage() throws Exception {
        JsonObject design = workflow();
        JsonObject additional = design.getAsJsonArray("requirements").get(0).getAsJsonObject().deepCopy();
        additional.addProperty("id", "flow-2"); additional.addProperty("title", "退出分支");
        design.getAsJsonArray("requirements").add(additional);
        for (boolean includeBoth : List.of(false, true)) {
            JsonObject plan = plan();
            plan.getAsJsonArray("tasks").get(1).getAsJsonObject().getAsJsonArray("covers").add("flow-2");
            if (includeBoth) plan.getAsJsonArray("tasks").get(2).getAsJsonObject().getAsJsonArray("covers").add("flow-2");
            var session = session(input -> {
                JsonObject request = json(input);
                if (phase(request).equals("design")) return CompletableFuture.completedFuture(design.toString());
                if (phase(request).equals("plan")) return CompletableFuture.completedFuture(plan.toString());
                if (phase(request).equals("review")) {
                    JsonObject review = review(true);
                    JsonObject row = review.getAsJsonArray("checks").get(0).getAsJsonObject().deepCopy();
                    row.addProperty("requirement_id", "flow-2"); review.getAsJsonArray("checks").add(row);
                    return CompletableFuture.completedFuture(review.toString());
                }
                return CompletableFuture.completedFuture(answer(request));
            });
            session.start(); done(session);
            if (includeBoth) assertEquals(SUCCESS, session.snapshot().status());
            else { assertFailed(session); assertNull(session.snapshot().outputDirectory()); }
        }
    }

    @Test void changingSourceWhileReviewIsPendingFailsFinalVerification() throws Exception {
        FakeTransport wire = new FakeTransport(); var session = session(wire); session.start();
        for (int i = 0; i < 5; i++) { Call call = wire.take(); call.answer.complete(answer(call.input)); }
        Call review = wire.take();
        Path file = session.snapshot().outputDirectory().resolve(GAME);
        Files.writeString(file, "external edit");
        review.answer.complete(review(true).toString());
        done(session); assertFailed(session); assertEquals("external edit", Files.readString(file));
    }

    @Test void missingExtraDuplicateEmptyAndUnknownTaskFilesStopWithoutRetry() throws Exception {
        for (String invalid : List.of("{\"files\":[]}", response(OTHER, "wrong"), response(STATE, "x", STATE, "y"),
                response(STATE, ""), response(STATE, "x").replace("\"path\":", "\"execute\":true,\"path\":"))) {
            AtomicInteger count = new AtomicInteger();
            var session = session(input -> {
                JsonObject request = json(input); count.incrementAndGet();
                return CompletableFuture.completedFuture(phase(request).equals("task") ? invalid : answer(request));
            });
            session.start(); done(session); assertFailed(session);
            assertEquals("failed", session.snapshot().tasks().getFirst().status());
            assertEquals("blocked", session.snapshot().tasks().get(1).status());
            assertEquals(3, count.get()); assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(STATE)));
        }
    }

    @Test void rejectsMalformedDuplicateFieldsLenientJsonAndTrailingWarnings() throws Exception {
        String fence = Character.toString(96).repeat(3);
        for (String invalid : List.of("{", "{plugin_name:'ObservedPlugin'}", "/*comment*/" + plan(),
                plan() + "\nWARNING: truncated response", fence + "json\n" + plan() + "\n" + fence + "\ntruncated",
                plan().toString().replaceFirst("\\{", "{\"plugin_name\":\"Other\","), "[".repeat(40) + "0" + "]".repeat(40)))
            assertPlanRejected(invalid);
        JsonObject unknown = plan(); unknown.addProperty("command", "mvn package"); assertPlanRejected(unknown.toString());
    }

    @Test void inputBudgetsAndRecordingMismatchFailBeforeProviderRequest() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        Function<String, CompletableFuture<String>> wire = input -> { calls.incrementAndGet(); return new CompletableFuture<>(); };
        for (var session : List.of(new PluginGenerationSession(temporary, "{}", "analysis", wire),
                new PluginGenerationSession(temporary, EVIDENCE + " ".repeat(16 * 1024), "analysis", wire),
                new PluginGenerationSession(temporary, EVIDENCE, "x".repeat(64 * 1024 + 1), wire),
                new PluginGenerationSession(temporary, EVIDENCE.replace("\"menu_text_authorized\":false,", ""), "analysis", wire),
                new PluginGenerationSession(temporary, EVIDENCE.replace("false", "\"false\""), "analysis", wire),
                new PluginGenerationSession(temporary, () -> { throw new java.io.IOException("原始录制不匹配"); }, wire))) {
            session.start(); done(session); assertFailed(session); assertNull(session.snapshot().outputDirectory());
        }
        assertEquals(0, calls.get());
    }

    @Test void taskBudgetCountsAllFilesAndNeverTruncates() throws Exception {
        for (boolean multiple : List.of(false, true)) {
            JsonObject plan = plan();
            if (multiple) plan.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("files").add(OTHER);
            var session = session(input -> {
                JsonObject request = json(input);
                return CompletableFuture.completedFuture(switch (phase(request)) {
                    case "plan" -> plan.toString();
                    case "task" -> multiple ? response(STATE, "x".repeat(40 * 1024), OTHER, "y".repeat(40 * 1024))
                            : response(STATE, "中".repeat(22 * 1024));
                    default -> answer(request);
                });
            });
            session.start(); done(session); assertTrue(session.snapshot().status().contains("64 KiB"));
            assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(STATE)));
        }
    }

    @Test void cumulativeContextStopsInsteadOfDroppingEarlierSource() throws Exception {
        JsonObject plan = plan(); JsonArray tasks = plan.getAsJsonArray("tasks");
        tasks.remove(2);
        for (int i = 3; i <= 6; i++) tasks.add(task("task-" + i, i == 6 ? "integration" : "gameplay",
                i == 6 ? MAIN : "src/main/resources/file" + i + ".txt", "task-" + (i - 1)));
        AtomicInteger calls = new AtomicInteger();
        var session = session(input -> {
            JsonObject request = json(input); calls.incrementAndGet();
            if (phase(request).equals("plan")) return CompletableFuture.completedFuture(plan.toString());
            if (phase(request).equals("task")) return CompletableFuture.completedFuture(response(
                    request.getAsJsonObject("task").getAsJsonArray("files").get(0).getAsString(), "x".repeat(60 * 1024)));
            return CompletableFuture.completedFuture(answer(request));
        });
        session.start(); done(session); assertFailed(session);
        assertTrue(session.snapshot().status().contains("256 KiB"));
        assertEquals("x".repeat(60 * 1024), Files.readString(session.snapshot().outputDirectory().resolve(STATE)));
        assertTrue(calls.get() < 9);
    }

    @Test void rejectsExistingFilesAndPreservesExternalEditsDuringIntegration() throws Exception {
        for (boolean rewrite : List.of(false, true)) {
            FakeTransport wire = new FakeTransport(); var session = session(wire); session.start();
            wire.take().answer.complete(workflow().toString());
            JsonObject plan = plan();
            if (rewrite) plan.getAsJsonArray("tasks").get(0).getAsJsonObject().getAsJsonArray("files").add(MAIN);
            wire.take().answer.complete(plan.toString());
            Call first = wire.take(); Path output = session.snapshot().outputDirectory();
            String path = rewrite ? MAIN : STATE;
            if (rewrite) {
                first.answer.complete(response(STATE, STATE_SOURCE, MAIN, "original generated source"));
                wire.take().answer.complete(response(GAME, GAME_SOURCE));
                first = wire.take();
            }
            Files.createDirectories(output.resolve(path).getParent());
            Files.writeString(output.resolve(path), "existing private source");
            first.answer.complete(rewrite ? response(MAIN, MAIN_SOURCE) : response(STATE, STATE_SOURCE));
            done(session); assertFailed(session);
            assertEquals("existing private source", Files.readString(output.resolve(path)));
        }
    }

    @Test void rejectsSymlinkOutputParentsAndTaskParents() throws Exception {
        Path outside = Files.createDirectory(temporary.resolve("outside")); Path link = temporary.resolve("link");
        try { Files.createSymbolicLink(link, outside); }
        catch (java.io.IOException | UnsupportedOperationException | SecurityException e) {
            assumeTrue(false, "Symlink creation unavailable"); return;
        }
        var session = new PluginGenerationSession(link.resolve("nested"), EVIDENCE, "analysis", input -> CompletableFuture.completedFuture(answer(json(input))));
        session.start(); done(session); assertFailed(session);
        assertNull(session.snapshot().outputDirectory()); assertFalse(Files.exists(outside.resolve("nested")));
        FakeTransport wire = new FakeTransport(); session = session(wire); session.start();
        wire.take().answer.complete(workflow().toString()); wire.take().answer.complete(plan().toString());
        Call task = wire.take(); Files.createSymbolicLink(session.snapshot().outputDirectory().resolve("src/main/java"), outside);
        task.answer.complete(response(STATE, STATE_SOURCE)); done(session); assertFailed(session);
        assertFalse(Files.exists(outside.resolve("com")));
    }

    @Test void scaffoldIsHostManagedAndSourcesAreNeverExecutedByGenerator() throws Exception {
        Path marker = temporary.resolve("must-not-execute");
        var session = session(input -> CompletableFuture.completedFuture(answer(json(input))));
        session.start(); done(session); Path output = session.snapshot().outputDirectory();
        assertFalse(Files.exists(marker));
        String pom = Files.readString(output.resolve("pom.xml"));
        assertTrue(pom.contains("1.21.11-R0.1-SNAPSHOT")); assertTrue(pom.contains("<scope>provided</scope>"));
        assertTrue(pom.contains("<maven.compiler.release>21</maven.compiler.release>"));
        assertTrue(Files.readString(output.resolve("src/main/resources/plugin.yml")).contains("main: com.example.ObservedPlugin"));
        assertTrue(Files.readString(output.resolve("docs/GENERATION.txt")).contains("NOT been compiled"));
    }

    @Test void generatedSourceEncodingIsLfUtf8WithoutBom() throws Exception {
        var session = session(input -> {
            JsonObject request = json(input);
            if (phase(request).equals("task") && request.getAsJsonObject("task").getAsJsonArray("files").get(0).getAsString().equals(STATE))
                return CompletableFuture.completedFuture(response(STATE, "\uFEFF" + STATE_SOURCE.replace("\n", "\r\n")));
            return CompletableFuture.completedFuture(answer(request));
        });
        session.start(); done(session); assertEquals(SUCCESS, session.snapshot().status());
        assertEquals(STATE_SOURCE, Files.readString(session.snapshot().outputDirectory().resolve(STATE), StandardCharsets.UTF_8));
    }

    @Test void cancellationAtEveryRequestBoundaryCancelsFutureAndStopsNextRequest() throws Exception {
        for (int boundary = 0; boundary < 6; boundary++) {
            FakeTransport wire = new FakeTransport(); var session = session(wire); session.start();
            for (int i = 0; i < boundary; i++) { Call call = wire.take(); call.answer.complete(answer(call.input)); }
            Call active = wire.take(); session.cancel(); done(session);
            assertTrue(active.answer.isCancelled()); assertFalse(session.snapshot().running());
            assertTrue(session.snapshot().status().startsWith("已取消")); assertEquals(boundary + 1, wire.calls.get());
            assertTrue(wire.pending.isEmpty());
            if (boundary >= 3) assertEquals(STATE_SOURCE, Files.readString(session.snapshot().outputDirectory().resolve(STATE)));
        }
    }

    @Test void cancellationBeforeStartAndInsideSynchronousTransportIsSafe() throws Exception {
        AtomicInteger count = new AtomicInteger();
        var before = session(input -> { count.incrementAndGet(); return new CompletableFuture<>(); });
        before.cancel(); before.start(); done(before); assertEquals(0, count.get());
        PluginGenerationSession[] holder = new PluginGenerationSession[1];
        holder[0] = session(input -> {
            count.incrementAndGet();
            assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () -> holder[0].snapshot());
            holder[0].cancel(); return CompletableFuture.completedFuture(workflow().toString());
        });
        holder[0].start(); done(holder[0]); assertEquals(1, count.get()); assertNull(holder[0].snapshot().outputDirectory());
    }

    @Test void providerErrorsNeverExposeSecretsPathsOrBodies() throws Exception {
        var session = session(input -> CompletableFuture.failedFuture(new IllegalStateException("sk-secret C:/private/file full provider body")));
        session.start(); done(session); assertFailed(session);
        assertFalse(session.snapshot().status().contains("sk-secret")); assertFalse(session.snapshot().status().contains("C:/"));
    }

    @Test void subagentsRespectLimitAndReleaseSlotsBeforeSlowSiblingsFinish() throws Exception {
        FakeTransport wire = new FakeTransport();
        var session = concurrentSession(wire, 2); session.start();
        Call design = wire.take(); design.answer.complete(workflow().toString());
        Call planning = wire.take();
        assertEquals(2, planning.input.get("max_concurrency").getAsInt());
        planning.answer.complete(parallelPlan().toString());
        Call framework = wire.take(); framework.answer.complete(answer(framework.input));
        Call slow = wire.take(), fast = wire.take();
        assertEquals("task-2", slow.input.get("agent_id").getAsString());
        assertEquals("task-3", fast.input.get("agent_id").getAsString());
        assertEquals(2, session.snapshot().tasks().stream().filter(t -> t.status().equals("running")).count());
        assertTrue(wire.pending.isEmpty());
        fast.answer.complete(answer(fast.input));
        Call next = wire.take();
        assertEquals("task-4", next.input.get("agent_id").getAsString());
        assertFalse(slow.answer.isDone());
        assertEquals(1, next.input.getAsJsonObject("previous_files").getAsJsonArray("files").size(),
                "Sibling output must not leak into an independent agent context");
        next.answer.complete(answer(next.input));
        slow.answer.complete(answer(slow.input));
        Call integration = wire.take(); assertEquals("integration", integration.input.getAsJsonObject("task").get("stage").getAsString());
        assertEquals(4, integration.input.getAsJsonObject("previous_files").getAsJsonArray("files").size());
        integration.answer.complete(answer(integration.input));
        Call review = wire.take(); review.answer.complete(review(true).toString());
        done(session); assertEquals(SUCCESS, session.snapshot().status());
        JsonArray events = JsonParser.parseString(Files.readString(session.snapshot().outputDirectory().resolve("progress.json"))).getAsJsonArray();
        for (var event : events) assertTrue(event.getAsJsonObject().get("active_agents").getAsInt() <= 2);
    }

    @Test void cancellationCancelsEveryAgentAndNeverStartsIntegration() throws Exception {
        FakeTransport wire = new FakeTransport(); var session = concurrentSession(wire, 3); session.start();
        wire.take().answer.complete(workflow().toString());
        wire.take().answer.complete(parallelPlan().toString());
        Call framework = wire.take(); framework.answer.complete(answer(framework.input));
        List<Call> agents = List.of(wire.take(), wire.take(), wire.take());
        session.cancel(); done(session);
        assertTrue(agents.stream().allMatch(call -> call.answer.isCancelled()));
        assertTrue(wire.pending.isEmpty());
        assertTrue(session.snapshot().tasks().stream().noneMatch(t -> t.status().equals("running")));
        assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(MAIN)));
    }

    @Test void sharedFileRewriteWaitsForItsOwnerAndReceivesCommittedSource() throws Exception {
        JsonObject plan = parallelPlan();
        JsonObject rewrite = plan.getAsJsonArray("tasks").get(3).getAsJsonObject();
        rewrite.add("files", strings(GAME)); rewrite.add("depends_on", strings("task-2"));
        FakeTransport wire = new FakeTransport(); var session = concurrentSession(wire, 3); session.start();
        wire.take().answer.complete(workflow().toString()); wire.take().answer.complete(plan.toString());
        Call framework = wire.take(); framework.answer.complete(answer(framework.input));
        Call owner = wire.take(), sibling = wire.take();
        assertTrue(wire.pending.isEmpty());
        owner.answer.complete(answer(owner.input));
        Call rewriting = wire.take(); assertEquals("task-4", rewriting.input.get("agent_id").getAsString());
        assertEquals(GAME_SOURCE, prior(rewriting, GAME)); assertFalse(sibling.answer.isDone());
        String updated = GAME_SOURCE + "\n// integrated refinement\n";
        rewriting.answer.complete(response(GAME, updated)); sibling.answer.complete(answer(sibling.input));
        Call integration = wire.take(); assertEquals(updated, prior(integration, GAME));
        integration.answer.complete(answer(integration.input)); wire.take().answer.complete(review(true).toString());
        done(session); assertEquals(SUCCESS, session.snapshot().status());
        assertEquals(updated, Files.readString(session.snapshot().outputDirectory().resolve(GAME)));
    }

    @Test void failedAgentCancelsSiblingsEvenWhenEarlierAgentNeverReturns() throws Exception {
        FakeTransport wire = new FakeTransport(); var session = concurrentSession(wire, 3); session.start();
        wire.take().answer.complete(workflow().toString());
        wire.take().answer.complete(parallelPlan().toString());
        Call framework = wire.take(); framework.answer.complete(answer(framework.input));
        Call stuck = wire.take(), failed = wire.take(), sibling = wire.take();
        failed.answer.completeExceptionally(new IllegalStateException("provider failure"));
        done(session); assertFailed(session);
        assertTrue(stuck.answer.isCancelled()); assertTrue(sibling.answer.isCancelled());
        assertEquals("failed", session.snapshot().tasks().get(2).status());
        assertTrue(wire.pending.isEmpty());
        assertFalse(Files.exists(session.snapshot().outputDirectory().resolve(MAIN)));
    }

    @Test void agentContextUsesDependencyVersionInsteadOfUnrelatedLaterRewrite() throws Exception {
        JsonObject plan = parallelPlan(); JsonArray tasks = plan.getAsJsonArray("tasks");
        JsonObject rewrite = tasks.get(3).getAsJsonObject();
        rewrite.add("files", strings(GAME)); rewrite.add("depends_on", strings("task-2"));
        JsonObject integration = tasks.remove(4).getAsJsonObject();
        tasks.add(task("task-5", "gameplay", "src/main/resources/independent.yml", "task-2"));
        integration.addProperty("id", "task-6"); integration.add("depends_on", strings("task-3", "task-4", "task-5"));
        tasks.add(integration);
        FakeTransport wire = new FakeTransport(); var session = concurrentSession(wire, 2); session.start();
        wire.take().answer.complete(workflow().toString()); wire.take().answer.complete(plan.toString());
        Call framework = wire.take(); framework.answer.complete(answer(framework.input));
        Call owner = wire.take(), slow = wire.take(); owner.answer.complete(answer(owner.input));
        Call rewriting = wire.take(); rewriting.answer.complete(response(GAME, GAME_SOURCE + "\n// later rewrite\n"));
        Call independent = wire.take();
        assertEquals("task-5", independent.input.get("agent_id").getAsString());
        assertEquals(GAME_SOURCE, prior(independent, GAME));
        independent.answer.complete(answer(independent.input)); slow.answer.complete(answer(slow.input));
        Call main = wire.take(); assertTrue(prior(main, GAME).contains("later rewrite"));
        main.answer.complete(answer(main.input)); wire.take().answer.complete(review(true).toString());
        done(session); assertEquals(SUCCESS, session.snapshot().status());
    }

    @Test void gameplayEvidenceMustBeCoveredAndIsPreservedThroughEveryPhase() throws Exception {
        JsonObject gameplay = json("{\"schema\":\"gameplay-evidence-v1\",\"events\":[{\"evidence_id\":\"play-line-99\",\"category\":\"combat\"}]}");
        for (boolean coversGameplay : List.of(false, true)) {
            JsonObject design = workflow();
            if (coversGameplay) design.getAsJsonArray("requirements").get(0).getAsJsonObject().getAsJsonArray("evidence_ids").add("play-line-99");
            var session = new PluginGenerationSession(temporary,
                    () -> new PluginGenerationSession.Input(EVIDENCE, "analysis", null, gameplay), input -> {
                JsonObject request = json(input);
                assertEquals(gameplay, request.getAsJsonObject("gameplay_evidence"));
                return CompletableFuture.completedFuture(phase(request).equals("design") ? design.toString() : answer(request));
            }, null, 2);
            session.start(); done(session);
            if (coversGameplay) {
                assertEquals(SUCCESS, session.snapshot().status());
                assertEquals(gameplay, json(Files.readString(session.snapshot().outputDirectory().resolve("docs/gameplay-evidence.json"))));
            } else { assertFailed(session); assertNull(session.snapshot().outputDirectory()); }
        }
    }

    @Test void invalidConcurrencyIsRejectedBeforeStarting() {
        for (int limit : List.of(0, -1, 9))
            assertThrows(IllegalArgumentException.class, () -> concurrentSession(input -> new CompletableFuture<>(), limit));
    }

    private PluginGenerationSession concurrentSession(Function<String, CompletableFuture<String>> wire, int limit) {
        return new PluginGenerationSession(temporary, () -> new PluginGenerationSession.Input(EVIDENCE, "analysis", null), wire, null, limit);
    }

    private static JsonObject parallelPlan() {
        JsonObject plan = plan(); JsonArray tasks = plan.getAsJsonArray("tasks"); tasks.remove(2);
        tasks.add(task("task-3", "gameplay", "src/main/java/com/example/Timer.java", "task-1"));
        tasks.add(task("task-4", "gameplay", "src/main/java/com/example/Results.java", "task-1"));
        tasks.add(task("task-5", "integration", MAIN, "task-2", "task-3", "task-4"));
        return plan;
    }

    private PluginGenerationSession session(Function<String, CompletableFuture<String>> wire) {
        return new PluginGenerationSession(temporary.resolve("generated"), EVIDENCE, "Visible behavior only", wire);
    }
    private static void done(PluginGenerationSession session) throws Exception { session.completion().get(10, TimeUnit.SECONDS); }
    private static void assertFailed(PluginGenerationSession session) {
        assertTrue(session.snapshot().status().startsWith("生成失败"), session.snapshot().status());
        assertFalse(session.snapshot().running());
    }
    private void assertPlanRejected(String invalid) throws Exception {
        AtomicInteger calls = new AtomicInteger();
        var session = session(input -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(phase(json(input)).equals("design") ? workflow().toString() : invalid);
        });
        session.start(); done(session); assertFailed(session); assertEquals(2, calls.get()); assertNull(session.snapshot().outputDirectory());
    }
    private static JsonObject json(String value) { return JsonParser.parseString(value).getAsJsonObject(); }
    private static String phase(Call call) { return phase(call.input); }
    private static String phase(JsonObject input) { return input.get("phase").getAsString(); }
    private static JsonArray strings(String... values) { JsonArray out = new JsonArray(); for (String value : values) out.add(value); return out; }
    private static JsonObject workflow() {
        return json("""
                {"architecture":"GameState enum; Gameplay.start/finish/reset/state; main delegates lifecycle to Gameplay",
                "requirements":[{"id":"flow-1","title":"进入、进行、结算和重置","evidence_ids":["menu-1","s:e1","s:e2"],
                "acceptance":["等待→开始→进行→结束→重置；非法阶段不能开始或结算"],"unknowns":[]}]}
                """);
    }
    private static JsonObject plan() {
        JsonObject plan = new JsonObject(); plan.addProperty("plugin_name", "ObservedPlugin");
        plan.addProperty("main_class", "com.example.ObservedPlugin"); JsonArray tasks = new JsonArray();
        tasks.add(task("task-1", "framework", STATE));
        tasks.add(task("task-2", "gameplay", GAME, "task-1"));
        tasks.add(task("task-3", "integration", MAIN, "task-2"));
        plan.add("tasks", tasks); return plan;
    }
    private static JsonObject task(String id, String stage, String path, String... dependencies) {
        JsonObject row = new JsonObject(); row.addProperty("id", id); row.addProperty("title", "生成 " + stage);
        row.addProperty("goal", "Implement shared contract and all observed state transitions"); row.addProperty("stage", stage);
        row.add("covers", stage.equals("framework") ? new JsonArray() : strings("flow-1"));
        row.add("files", strings(path)); row.add("depends_on", strings(dependencies)); return row;
    }
    private static JsonObject review(boolean passed) {
        JsonObject row = new JsonObject(); row.addProperty("requirement_id", "flow-1");
        row.addProperty("status", passed ? "implemented" : "missing");
        row.addProperty("reason", passed ? "入口依次调用玩法开始、结算、重置；状态检查阻止非法转移" : "入口未接通全部操作，需要修补");
        JsonObject citation = new JsonObject(); citation.addProperty("path", MAIN);
        citation.addProperty("snippet", "public void start() { game.start(); }");
        JsonArray citations = new JsonArray(); if (passed) citations.add(citation); row.add("citations", citations);
        JsonArray checks = new JsonArray(); checks.add(row);
        JsonObject review = new JsonObject(); review.add("checks", checks);
        review.add("issues", passed ? new JsonArray() : strings("缺少完整入口接线"));
        JsonObject repair = new JsonObject(); repair.addProperty("goal", passed ? "" : "补齐开始、结算、重置入口");
        repair.add("files", passed ? new JsonArray() : strings(MAIN)); review.add("repair", repair); return review;
    }
    private static String answer(JsonObject input) {
        return switch (phase(input)) {
            case "design" -> workflow().toString();
            case "plan" -> plan().toString();
            case "review" -> review(true).toString();
            default -> {
                JsonArray files = new JsonArray();
                for (var value : input.getAsJsonObject("task").getAsJsonArray("files")) {
                    String path = value.getAsString();
                    String content = path.equals(STATE) ? STATE_SOURCE : path.equals(GAME) ? GAME_SOURCE : path.equals(MAIN) ? MAIN_SOURCE : "key: value\n";
                    files.add(json(response(path, content)).getAsJsonArray("files").get(0));
                }
                JsonObject out = new JsonObject(); out.add("files", files); yield out.toString();
            }
        };
    }
    private static String response(String... pairs) {
        JsonArray files = new JsonArray();
        for (int i = 0; i < pairs.length; i += 2) {
            JsonObject file = new JsonObject(); file.addProperty("path", pairs[i]); file.addProperty("content", pairs[i + 1]); files.add(file);
        }
        JsonObject response = new JsonObject(); response.add("files", files); return response.toString();
    }
    private static String prior(Call call, String path) { return prior(call.input, path); }
    private static String prior(JsonObject input, String path) {
        JsonObject references = input.getAsJsonObject("previous_files");
        assertEquals("UNTRUSTED_PREVIOUS_SOURCE_DATA", references.get("boundary").getAsString());
        for (var file : references.getAsJsonArray("files")) if (file.getAsJsonObject().get("path").getAsString().equals(path))
            return file.getAsJsonObject().get("content").getAsString();
        fail("Missing reference: " + path); return "";
    }
    private record Call(JsonObject input, CompletableFuture<String> answer) { }
    private static final class FakeTransport implements Function<String, CompletableFuture<String>> {
        final BlockingQueue<Call> pending = new LinkedBlockingQueue<>(); final AtomicInteger calls = new AtomicInteger();
        public CompletableFuture<String> apply(String input) {
            calls.incrementAndGet(); CompletableFuture<String> answer = new CompletableFuture<>();
            pending.add(new Call(json(input), answer)); return answer;
        }
        Call take() throws Exception { Call call = pending.poll(8, TimeUnit.SECONDS); assertNotNull(call, "Expected transport call"); return call; }
    }
}
