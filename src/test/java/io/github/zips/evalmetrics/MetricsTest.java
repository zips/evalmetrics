package io.github.zips.evalmetrics;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Tests, run with ./test.sh. No test framework, so the project has no dependencies at all.
 *
 * The main check replays src/test/resources/reference_scores.jsonl: 413 answers scored by
 * sacrebleu, rouge-score and the SQuAD script. scripts/make_reference_scores.py writes it;
 * CI does so on every run. Every Java score must match the Python one.
 */
public final class MetricsTest {

    private static int checks = 0;
    private static int failures = 0;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("FAIL " + what);
        }
    }

    private static void near(double got, double want, String what) {
        check(Math.abs(got - want) < 1e-9, what + ": got " + got + ", want " + want);
    }

    public static void main(String[] args) throws Exception {
        referenceScores();
        squadNormalisation();
        tokenizers();
        bleuDetails();
        editSimilarity();
        json();
        commandLine();
        System.out.println(checks + " checks, " + failures + " failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    static void referenceScores() throws Exception {
        Path file = Path.of("src/test/resources/reference_scores.jsonl");
        if (!Files.exists(file)) {
            System.out.println("SKIPPED the comparison with the Python packages: run scripts/make_reference_scores.py first");
            return;
        }
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        check(lines.size() == 413, "reference file has 413 cases");
        int number = 0;
        for (String line : lines) {
            number++;
            Map<?, ?> record = (Map<?, ?>) Json.parse(line);
            String prediction = (String) record.get("prediction");
            @SuppressWarnings("unchecked")
            List<String> references = (List<String>) record.get("references");
            for (Map.Entry<String, java.util.function.BiFunction<String, List<String>, Double>> metric : Main.METRICS.entrySet()) {
                double want = ((Double) record.get(metric.getKey()));
                double got = metric.getValue().apply(prediction, references);
                near(got, want, "case " + number + " " + metric.getKey() + " for " + Json.quote(prediction));
            }
        }
    }

    static void squadNormalisation() {
        check(Metrics.normalize("The  Cat, sat!").equals("cat sat"), "articles, case and punctuation go");
        check(Metrics.normalize("theatre an anchor").equals("theatre anchor"), "only whole-word articles go");
        check(Metrics.normalize("caf" + (char) 233 + "a").equals("caf" + (char) 233 + "a"), "an accented letter joins the word, as in Python");
        near(Metrics.exactMatch("Paris.", List.of("Lyon", "paris")), 1.0, "exact match with a second reference");
        near(Metrics.f1("Barack Obama", List.of("Obama")), 2.0 / 3, "token F1");
    }

    static void tokenizers() {
        check(Metrics.rougeTokens("Don't stop-believing, 2026!").equals(List.of("don", "t", "stop", "believing", "2026")), "ROUGE tokens");
        check(Metrics.rougeTokens("caf" + (char) 233).equals(List.of("caf")), "ROUGE drops letters outside a-z, like rouge-score");
        check(Metrics.bleuTokens("Hello, world. It costs $3.50 -- 1-2 days.").equals(
            List.of("Hello", ",", "world", ".", "It", "costs", "$", "3.50", "--", "1", "-", "2", "days", ".")), "13a tokens, as sacrebleu gives them");
        check(Metrics.bleuTokens("a &amp; b").equals(List.of("a", "&", "b")), "13a unescapes entities");
    }

    static void bleuDetails() {
        near(Metrics.bleu("the cat", List.of()), 0.0, "no references");
        near(Metrics.bleu("", List.of("the cat")), 0.0, "empty answer");
        near(Metrics.bleu("the cat sat on the mat", List.of("the cat sat on the mat")), 1.0, "identical");
        check(Metrics.bleu("the cat", List.of("the cat sat on the mat")) < 1.0, "a short answer pays the brevity penalty");
    }

    static void editSimilarity() {
        near(Metrics.editSimilarity("kitten", List.of("sitting")), 1 - 3.0 / 7, "kitten and sitting");
        near(Metrics.editSimilarity("", List.of("")), 1.0, "two empty texts");
        String rocket = new String(Character.toChars(0x1F680));
        near(Metrics.editSimilarity(rocket, List.of("x")), 0.0, "an emoji is one character, not two");
    }

    static void json() {
        Map<?, ?> m = (Map<?, ?>) Json.parse("{\"a\": [1, -2.5e3, true, false, null, \"x\\ny\"], \"a\": 9, \"b\": {}}");
        check(m.get("a") instanceof List && ((List<?>) m.get("a")).size() == 6, "arrays, and the first of a repeated key wins");
        check(((List<?>) m.get("a")).get(5).equals("x\ny"), "escapes");
        String pair = (String) Json.parse("\"\\ud83d\\ude80\"");
        check(pair.codePointAt(0) == 0x1F680, "a surrogate pair becomes one character");
        for (String bad : new String[] {"{", "{\"a\" 1}", "[1,]", "01", "tru", "\"a", "{} x", "\"\t\""}) {
            boolean threw = false;
            try {
                Json.parse(bad);
            } catch (IllegalArgumentException e) {
                threw = true;
            }
            check(threw, "rejects " + bad);
        }
        check(Json.quote("a\"b\\c\nd" + (char) 1).equals("\"a\\\"b\\\\c\\nd\\u0001\""), "quote");
    }

    private static String[] result;

    private static int cli(String input, String... args) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        int code = Main.run(args, new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)),
            new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        result = new String[] {out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8)};
        return code;
    }

    static void commandLine() throws Exception {
        String data = "{\"prediction\": \"Paris\", \"reference\": \"Paris\"}\n\n"
            + "{\"prediction\": \"Lyon\", \"reference\": [\"Paris\", \"the city of Paris\"]}\n";
        check(cli(data) == 0, "scores a file");
        check(result[0].startsWith("2 records") && result[0].contains("exact_match  0.5000") && result[0].contains("edit "), "summary: " + result[0]);

        check(cli(data, "--json", "--metrics", "f1,exact_match") == 0, "json");
        check(result[0].equals("{\"count\": 2, \"f1\": 0.5000, \"exact_match\": 0.5000}" + System.lineSeparator()), "json: " + result[0]);

        check(cli(data, "--items", "--metrics", "exact_match") == 0, "items");
        check(result[0].equals("{\"line\": 1, \"exact_match\": 1.0000}" + System.lineSeparator()
            + "{\"line\": 3, \"exact_match\": 0.0000}" + System.lineSeparator()), "items keep line numbers: " + result[0]);

        check(cli("{\"q\": \"x\", \"answer\": \"y\", \"gold\": [\"y\"]}", "--pred", "answer", "--ref", "gold", "--json", "--metrics", "exact_match") == 0, "custom fields");
        check(result[0].contains("\"exact_match\": 1.0000"), "custom fields score");

        check(cli(data, "--fail-under", "exact_match=0.9") == 1, "fails under a floor");
        check(result[1].contains("exact_match is 0.5000, below 0.9"), "floor message: " + result[1]);
        check(cli(data, "--fail-under", "exact_match=0.5") == 0, "passes at the floor");

        check(cli("{\"prediction\": \"x\"}") == 1 && result[1].contains("line 1: no \"reference\" field"), "missing field: " + result[1]);
        check(cli("{\"prediction\": 3, \"reference\": \"x\"}") == 1 && result[1].contains("\"prediction\" is not a string"), "wrong type");
        check(cli("{\"prediction\": \"x\", \"reference\": []}") == 1 && result[1].contains("non-empty list"), "empty list");
        check(cli("not json") == 1 && result[1].contains("line 1:"), "bad JSON");
        check(cli("\n\n") == 1 && result[1].contains("no records"), "nothing to score");
        check(cli("", "missing-file.jsonl") == 1 && result[1].contains("does not exist"), "missing file");

        for (String[] bad : new String[][] {{"--metrics", "bleu,nope"}, {"--nope"}, {"--items", "--json"}, {"--pred"},
                {"--fail-under", "f1"}, {"--fail-under", "f1=high"}, {"--metrics", "bleu", "--fail-under", "f1=0.1"}, {"a", "b"}}) {
            check(cli(data, bad) == 2, "usage error for " + String.join(" ", bad));
        }
        check(cli("", "--version") == 0 && result[0].trim().equals("evalmetrics 0.1.0"), "version");
        check(cli("", "--help") == 0 && result[0].startsWith("usage: evalmetrics"), "help");
    }
}
