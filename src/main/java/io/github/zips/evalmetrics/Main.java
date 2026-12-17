package io.github.zips.evalmetrics;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

/** Score a JSONL file of model answers against references. */
public final class Main {

    static final String VERSION = "0.1.0";

    /** Every metric, in the order they are reported. */
    static final Map<String, BiFunction<String, List<String>, Double>> METRICS = new LinkedHashMap<>();

    static {
        METRICS.put("exact_match", Metrics::exactMatch);
        METRICS.put("f1", Metrics::f1);
        METRICS.put("rouge1", Metrics::rouge1);
        METRICS.put("rouge2", Metrics::rouge2);
        METRICS.put("rougeL", Metrics::rougeL);
        METRICS.put("bleu", Metrics::bleu);
        METRICS.put("edit", Metrics::editSimilarity);
    }

    static final String USAGE = String.join("\n",
        "usage: evalmetrics [options] [FILE]",
        "",
        "Reads JSONL (FILE or standard input). Each line holds a model answer and one",
        "reference or a list of references, and gets every score. Prints the averages.",
        "",
        "  --pred NAME          field with the model's answer (default: prediction)",
        "  --ref NAME           field with the reference text or list (default: reference)",
        "  --metrics LIST       comma-separated subset of: " + String.join(", ", METRICS.keySet()),
        "  --items              write each line's scores as JSONL instead of the averages",
        "  --json               write the averages as one JSON object",
        "  --fail-under M=V     exit 1 if the average of metric M is below V (repeatable)",
        "  --version",
        "");

    private Main() {}

    public static void main(String[] args) throws IOException {
        System.exit(run(args, System.in, System.out, System.err));
    }

    static int run(String[] args, java.io.InputStream stdin, PrintStream out, PrintStream err) throws IOException {
        String predField = "prediction";
        String refField = "reference";
        List<String> chosen = new ArrayList<>(METRICS.keySet());
        boolean items = false;
        boolean json = false;
        Map<String, Double> floors = new LinkedHashMap<>();
        String path = null;

        for (int k = 0; k < args.length; k++) {
            String arg = args[k];
            String next = k + 1 < args.length ? args[k + 1] : null;
            switch (arg) {
                case "-h": case "--help":
                    out.print(USAGE);
                    return 0;
                case "--version":
                    out.println("evalmetrics " + VERSION);
                    return 0;
                case "--items": items = true; break;
                case "--json": json = true; break;
                case "--pred":
                case "--ref":
                    if (next == null || next.isEmpty()) return usage(err, arg + " needs a field name");
                    if (arg.equals("--pred")) predField = next; else refField = next;
                    k++;
                    break;
                case "--metrics":
                    if (next == null) return usage(err, "--metrics needs a list");
                    chosen = new ArrayList<>();
                    for (String name : next.split(",")) {
                        name = name.trim();
                        if (!METRICS.containsKey(name)) return usage(err, "unknown metric " + name);
                        if (!chosen.contains(name)) chosen.add(name);
                    }
                    if (chosen.isEmpty()) return usage(err, "--metrics needs at least one metric");
                    k++;
                    break;
                case "--fail-under":
                    if (next == null || !next.contains("=")) return usage(err, "--fail-under needs METRIC=VALUE, for example f1=0.7");
                    String name = next.substring(0, next.indexOf('='));
                    if (!METRICS.containsKey(name)) return usage(err, "unknown metric " + name);
                    try {
                        floors.put(name, Double.parseDouble(next.substring(next.indexOf('=') + 1)));
                    } catch (NumberFormatException e) {
                        return usage(err, "--fail-under needs a number after '='");
                    }
                    k++;
                    break;
                default:
                    if (arg.startsWith("-") && !arg.equals("-")) return usage(err, "unknown option " + arg);
                    if (path != null) return usage(err, "only one FILE can be given");
                    path = arg;
            }
        }
        if (items && json) return usage(err, "--items and --json cannot be used together");
        for (String name : floors.keySet()) {
            if (!chosen.contains(name)) return usage(err, "--fail-under uses " + name + ", which --metrics leaves out");
        }

        BufferedReader reader;
        try {
            reader = path == null || path.equals("-")
                ? new BufferedReader(new InputStreamReader(stdin, StandardCharsets.UTF_8))
                : Files.newBufferedReader(Path.of(path), StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            err.println("evalmetrics: " + path + " does not exist");
            return 1;
        }

        Map<String, Double> sums = new LinkedHashMap<>();
        for (String name : chosen) sums.put(name, 0.0);
        int count = 0;
        int lineNumber = 0;
        try (reader) {
            String line;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                if (line.isBlank()) continue;
                String prediction;
                List<String> references;
                try {
                    Object parsed = Json.parse(line);
                    if (!(parsed instanceof Map)) throw new IllegalArgumentException("not a JSON object");
                    Map<?, ?> record = (Map<?, ?>) parsed;
                    prediction = text(record, predField);
                    references = texts(record, refField);
                } catch (IllegalArgumentException e) {
                    err.println("evalmetrics: line " + lineNumber + ": " + e.getMessage());
                    return 1;
                }
                count++;
                StringBuilder row = new StringBuilder("{\"line\": " + lineNumber);
                for (String name : chosen) {
                    double score = METRICS.get(name).apply(prediction, references);
                    sums.merge(name, score, Double::sum);
                    row.append(", ").append(Json.quote(name)).append(": ").append(Json.number(score));
                }
                if (items) out.println(row.append('}'));
            }
        }
        if (count == 0) {
            err.println("evalmetrics: no records to score");
            return 1;
        }

        Map<String, Double> means = new LinkedHashMap<>();
        for (Map.Entry<String, Double> e : sums.entrySet()) means.put(e.getKey(), e.getValue() / count);

        if (json) {
            StringBuilder object = new StringBuilder("{\"count\": " + count);
            means.forEach((name, mean) -> object.append(", ").append(Json.quote(name)).append(": ").append(Json.number(mean)));
            out.println(object.append('}'));
        } else if (!items) {
            out.printf(Locale.ROOT, "%d records%n%n", count);
            for (Map.Entry<String, Double> e : means.entrySet()) out.printf(Locale.ROOT, "  %-12s %.4f%n", e.getKey(), e.getValue());
        }

        int code = 0;
        for (Map.Entry<String, Double> floor : floors.entrySet()) {
            double mean = means.get(floor.getKey());
            if (mean < floor.getValue()) {
                err.printf(Locale.ROOT, "evalmetrics: %s is %.4f, below %s%n", floor.getKey(), mean, floor.getValue());
                code = 1;
            }
        }
        return code;
    }

    private static String text(Map<?, ?> record, String field) {
        Object value = record.get(field);
        if (value instanceof String) return (String) value;
        throw new IllegalArgumentException(record.containsKey(field) ? "\"" + field + "\" is not a string" : "no \"" + field + "\" field");
    }

    private static List<String> texts(Map<?, ?> record, String field) {
        Object value = record.get(field);
        if (value instanceof String) return List.of((String) value);
        if (value instanceof List && !((List<?>) value).isEmpty()) {
            List<String> out = new ArrayList<>();
            for (Object item : (List<?>) value) {
                if (!(item instanceof String)) throw new IllegalArgumentException("\"" + field + "\" must hold only strings");
                out.add((String) item);
            }
            return out;
        }
        throw new IllegalArgumentException(record.containsKey(field)
            ? "\"" + field + "\" must be a string or a non-empty list of strings"
            : "no \"" + field + "\" field");
    }

    private static int usage(PrintStream err, String message) {
        err.println("evalmetrics: " + message);
        err.println();
        err.print(USAGE);
        return 2;
    }
}
