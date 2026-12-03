package com.cyanbukkit.observer.analysis;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.*;
import java.util.*;

/** Run on a Java21 + Gson classpath. Never reads any server truth source. */
public final class AnalysisCli {
    private AnalysisCli() {}
    public static void main(String[] args) throws Exception {
        if (args.length == 6 && "--train".equals(args[0]) && "--test".equals(args[2]) && "--out".equals(args[4])) {
            AnalysisPipeline.Result result = AnalysisPipeline.analyze(paths(Path.of(args[1])), paths(Path.of(args[3])), Path.of(args[5]));
            System.out.println(result.reportFile);
        } else if (args.length == 2) {
            AnalysisPipeline.Result result = AnalysisPipeline.analyze(Path.of(args[0]), Path.of(args[1]));
            System.out.println(result.reportFile);
        } else if (args.length == 3) {
            AnalysisPipeline.Result result = AnalysisPipeline.analyze(paths(Path.of(args[0])), paths(Path.of(args[1])), Path.of(args[2]));
            System.out.println(result.reportFile);
        } else if (args.length == 4 && "predict".equals(args[0])) {
            BehaviorModel model = BehaviorModel.load(Path.of(args[1]));
            JsonObject context = JsonParser.parseString(args[3]).getAsJsonObject();
            System.out.println(new com.google.gson.Gson().toJson(model.newRuntime().predict(args[2], context)));
        } else {
            throw new IllegalArgumentException("Usage: AnalysisCli traceOrDirectory outputDirectory | trainingDirectory heldOutDirectory outputDirectory | predict frozenModel action sanitizedContextJson");
        }
    }
    private static List<Path> paths(Path path) throws Exception {
        if (!Files.isDirectory(path)) return List.of(path);
        try (var stream = Files.list(path)) {
            return stream.filter(Files::isRegularFile).filter(p -> p.getFileName().toString().endsWith(".jsonl")).sorted(Comparator.comparing(p -> p.getFileName().toString())).toList();
        }
    }
}
