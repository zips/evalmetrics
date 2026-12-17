package io.github.zips.evalmetrics;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Scores that compare a model's answer with one or more reference answers.
 *
 * <p>Every score is between 0 and 1. With several references, each score is
 * the best one over the references, except BLEU, which pools them the way
 * sacrebleu does. The methods are stateless and safe to call from many threads.
 *
 * <ul>
 *   <li>{@link #exactMatch} and {@link #f1} follow the SQuAD evaluation script.</li>
 *   <li>{@link #rouge1}, {@link #rouge2} and {@link #rougeL} match Google's rouge-score package without stemming.</li>
 *   <li>{@link #bleu} matches sacrebleu's sentence BLEU (13a tokenizer, exp smoothing), divided by 100.</li>
 *   <li>{@link #editSimilarity} is one minus the Levenshtein distance over the longer length, by Unicode code point.</li>
 * </ul>
 */
public final class Metrics {

    private Metrics() {}

    // SQuAD answer normalisation: lowercase, drop ASCII punctuation, drop articles, squeeze spaces.

    private static final String PUNCTUATION = "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~";
    private static final Pattern ARTICLES = Pattern.compile("\\b(a|an|the)\\b", Pattern.UNICODE_CHARACTER_CLASS);

    /** The text as the SQuAD script compares it. */
    public static String normalize(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        StringBuilder kept = new StringBuilder(lower.length());
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (PUNCTUATION.indexOf(c) < 0) kept.append(c);
        }
        String noArticles = ARTICLES.matcher(kept).replaceAll(" ");
        return String.join(" ", splitWhitespace(noArticles));
    }

    /** 1 when the normalised answer equals a normalised reference, else 0. */
    public static double exactMatch(String prediction, List<String> references) {
        String p = normalize(prediction);
        for (String reference : references) {
            if (p.equals(normalize(reference))) return 1.0;
        }
        return 0.0;
    }

    /** Token-overlap F1 between normalised texts, the SQuAD way. */
    public static double f1(String prediction, List<String> references) {
        double best = 0;
        for (String reference : references) best = Math.max(best, f1(prediction, reference));
        return best;
    }

    private static double f1(String prediction, String reference) {
        List<String> p = splitWhitespace(normalize(prediction));
        List<String> r = splitWhitespace(normalize(reference));
        if (p.isEmpty() || r.isEmpty()) return p.equals(r) ? 1.0 : 0.0;
        int same = overlap(count(p, 1), count(r, 1));
        if (same == 0) return 0.0;
        double precision = (double) same / p.size();
        double recall = (double) same / r.size();
        return 2 * precision * recall / (precision + recall);
    }

    // ROUGE, as in rouge-score: lowercase, keep runs of a-z and 0-9 only.

    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-z0-9]+");

    /** The tokens ROUGE compares. Letters outside a-z are dropped, as in rouge-score. */
    public static List<String> rougeTokens(String text) {
        List<String> tokens = new ArrayList<>();
        for (String token : NON_ALPHANUMERIC.split(text.toLowerCase(Locale.ROOT))) {
            if (!token.isEmpty()) tokens.add(token);
        }
        return tokens;
    }

    /** ROUGE-1 F-measure: overlap of single words. */
    public static double rouge1(String prediction, List<String> references) {
        return bestRougeN(prediction, references, 1);
    }

    /** ROUGE-2 F-measure: overlap of word pairs. */
    public static double rouge2(String prediction, List<String> references) {
        return bestRougeN(prediction, references, 2);
    }

    private static double bestRougeN(String prediction, List<String> references, int n) {
        Map<List<String>, Integer> p = count(rougeTokens(prediction), n);
        double best = 0;
        for (String reference : references) {
            Map<List<String>, Integer> r = count(rougeTokens(reference), n);
            int shared = overlap(p, r);
            double precision = (double) shared / Math.max(total(p), 1);
            double recall = (double) shared / Math.max(total(r), 1);
            best = Math.max(best, fMeasure(precision, recall));
        }
        return best;
    }

    /** ROUGE-L F-measure: based on the longest common subsequence of words. */
    public static double rougeL(String prediction, List<String> references) {
        List<String> p = rougeTokens(prediction);
        double best = 0;
        for (String reference : references) {
            List<String> r = rougeTokens(reference);
            if (p.isEmpty() || r.isEmpty()) continue;
            int lcs = longestCommonSubsequence(r, p);
            best = Math.max(best, fMeasure((double) lcs / p.size(), (double) lcs / r.size()));
        }
        return best;
    }

    private static int longestCommonSubsequence(List<String> a, List<String> b) {
        int[] previous = new int[b.size() + 1];
        int[] current = new int[b.size() + 1];
        for (int i = 1; i <= a.size(); i++) {
            for (int j = 1; j <= b.size(); j++) {
                current[j] = a.get(i - 1).equals(b.get(j - 1)) ? previous[j - 1] + 1 : Math.max(previous[j], current[j - 1]);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.size()];
    }

    private static double fMeasure(double precision, double recall) {
        return precision + recall > 0 ? 2 * precision * recall / (precision + recall) : 0.0;
    }

    // BLEU, as sacrebleu's sentence_bleu: 13a tokenizer, up to 4-grams, exp smoothing, effective order.

    private static final Pattern[] TOKENIZER_13A = {
        Pattern.compile("([\\{-\\~\\[-\\` -\\&\\(-\\+\\:-\\@\\/])"),
        Pattern.compile("([^0-9])([\\.,])"),
        Pattern.compile("([\\.,])([^0-9])"),
        Pattern.compile("([0-9])(-)"),
    };
    private static final String[] TOKENIZER_13A_REPLACEMENT = {" $1 ", "$1 $2 ", " $1 $2", "$1 $2 "};

    /** The tokens sacrebleu's default 13a tokenizer produces. */
    public static List<String> bleuTokens(String text) {
        String line = stripTrailing(text);
        line = line.replace("<skipped>", "").replace("-\n", "").replace("\n", " ");
        if (line.indexOf('&') >= 0) {
            line = line.replace("&quot;", "\"").replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">");
        }
        line = " " + line + " ";
        for (int i = 0; i < TOKENIZER_13A.length; i++) {
            line = TOKENIZER_13A[i].matcher(line).replaceAll(TOKENIZER_13A_REPLACEMENT[i]);
        }
        return splitWhitespace(line);
    }

    // Python's str.rstrip(): remove trailing characters that Python counts as whitespace.
    private static String stripTrailing(String text) {
        int end = text.length();
        while (end > 0 && isPythonSpace(text.charAt(end - 1))) end--;
        return text.substring(0, end);
    }

    /** Sentence BLEU between 0 and 1. With several references, their n-gram counts are pooled. */
    public static double bleu(String prediction, List<String> references) {
        final int maxOrder = 4;
        List<String> hypothesis = bleuTokens(prediction);
        Map<List<String>, Integer> pooled = new HashMap<>();
        List<Integer> referenceLengths = new ArrayList<>();
        for (String reference : references) {
            List<String> tokens = bleuTokens(reference);
            referenceLengths.add(tokens.size());
            for (int n = 1; n <= maxOrder; n++) {
                count(tokens, n).forEach((gram, c) -> pooled.merge(gram, c, Math::max));
            }
        }
        if (referenceLengths.isEmpty()) return 0.0;

        int[] correct = new int[maxOrder];
        int[] total = new int[maxOrder];
        for (int n = 1; n <= maxOrder; n++) {
            for (Map.Entry<List<String>, Integer> e : count(hypothesis, n).entrySet()) {
                total[n - 1] += e.getValue();
                correct[n - 1] += Math.min(e.getValue(), pooled.getOrDefault(e.getKey(), 0));
            }
        }
        int hypLength = hypothesis.size();
        int refLength = closest(hypLength, referenceLengths);

        boolean anyCorrect = false;
        for (int c : correct) anyCorrect |= c > 0;
        if (!anyCorrect) return 0.0;

        double brevity = hypLength < refLength ? (hypLength > 0 ? Math.exp(1 - (double) refLength / hypLength) : 0.0) : 1.0;
        double[] precisions = new double[maxOrder];
        double smooth = 1;
        int order = maxOrder;
        for (int n = 1; n <= maxOrder; n++) {
            if (total[n - 1] == 0) break;
            order = n;  // effective order: only orders with n-grams in the answer count
            if (correct[n - 1] == 0) {
                smooth *= 2;
                precisions[n - 1] = 100.0 / (smooth * total[n - 1]);
            } else {
                precisions[n - 1] = 100.0 * correct[n - 1] / total[n - 1];
            }
        }
        double logSum = 0;
        for (int n = 0; n < order; n++) logSum += precisions[n] > 0 ? Math.log(precisions[n]) : -9999999999.0;
        return brevity * Math.exp(logSum / order) / 100.0;
    }

    private static int closest(int length, List<Integer> candidates) {
        int best = -1;
        int bestDiff = -1;
        for (int candidate : candidates) {
            int diff = Math.abs(length - candidate);
            if (bestDiff == -1 || diff < bestDiff || (diff == bestDiff && candidate < best)) {
                bestDiff = diff;
                best = candidate;
            }
        }
        return best;
    }

    // Edit similarity.

    /** 1 minus the Levenshtein distance divided by the longer length, by Unicode code point. Two empty texts score 1. */
    public static double editSimilarity(String prediction, List<String> references) {
        double best = 0;
        int[] p = prediction.codePoints().toArray();
        for (String reference : references) {
            int[] r = reference.codePoints().toArray();
            int longer = Math.max(p.length, r.length);
            double score = longer == 0 ? 1.0 : 1.0 - (double) levenshtein(p, r) / longer;
            best = Math.max(best, score);
        }
        return best;
    }

    static int levenshtein(int[] a, int[] b) {
        int[] previous = new int[b.length + 1];
        int[] current = new int[b.length + 1];
        for (int j = 0; j <= b.length; j++) previous[j] = j;
        for (int i = 1; i <= a.length; i++) {
            current[0] = i;
            for (int j = 1; j <= b.length; j++) {
                int cost = a[i - 1] == b[j - 1] ? 0 : 1;
                current[j] = Math.min(Math.min(current[j - 1] + 1, previous[j] + 1), previous[j - 1] + cost);
            }
            int[] swap = previous;
            previous = current;
            current = swap;
        }
        return previous[b.length];
    }

    // Shared helpers.

    static List<String> splitWhitespace(CharSequence text) {
        List<String> out = new ArrayList<>();
        int i = 0;
        int n = text.length();
        while (i < n) {
            while (i < n && isPythonSpace(text.charAt(i))) i++;
            int start = i;
            while (i < n && !isPythonSpace(text.charAt(i))) i++;
            if (i > start) out.add(text.subSequence(start, i).toString());
        }
        return out;
    }

    // The characters Python's str.split() treats as whitespace.
    private static boolean isPythonSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || (c >= 0x1C && c <= 0x1F) || c == 0x85;
    }

    private static Map<List<String>, Integer> count(List<String> tokens, int n) {
        Map<List<String>, Integer> counts = new HashMap<>();
        for (int i = 0; i + n <= tokens.size(); i++) counts.merge(List.copyOf(tokens.subList(i, i + n)), 1, Integer::sum);
        return counts;
    }

    private static int overlap(Map<List<String>, Integer> a, Map<List<String>, Integer> b) {
        int shared = 0;
        for (Map.Entry<List<String>, Integer> e : a.entrySet()) shared += Math.min(e.getValue(), b.getOrDefault(e.getKey(), 0));
        return shared;
    }

    private static int total(Map<List<String>, Integer> counts) {
        int sum = 0;
        for (int c : counts.values()) sum += c;
        return sum;
    }
}
