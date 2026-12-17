# evalmetrics

[![CI](https://github.com/zips/evalmetrics/actions/workflows/ci.yml/badge.svg)](https://github.com/zips/evalmetrics/actions/workflows/ci.yml)

Score LLM answers against references in Java: exact match, F1, ROUGE, BLEU and edit similarity, with the same numbers as the Python packages that papers use.

When a Java service runs an LLM, its evaluations usually end up in a Python side project, because that is where the scoring code lives. evalmetrics brings the standard scores to the JVM. Each one is checked against the reference implementation on 413 test answers (SQuAD's script for exact match and F1, Google's rouge-score, sacrebleu), so a number from your Java pipeline means the same as one in a paper. One small library and a command-line tool, no dependencies, Java 17 or later.

```console
$ java -jar evalmetrics.jar answers.jsonl
3 records

  exact_match  0.0000
  f1           0.7381
  rouge1       0.7048
  rouge2       0.3250
  rougeL       0.5460
  bleu         0.2536
  edit         0.3198
```

## Install

```bash
git clone https://github.com/zips/evalmetrics && cd evalmetrics
sh build.sh          # makes evalmetrics.jar with the JDK alone
mvn package          # or with Maven: target/evalmetrics-0.1.0.jar
sh test.sh           # the tests
```

## Use it from Java

```java
import io.github.zips.evalmetrics.Metrics;
import java.util.List;

List<String> refs = List.of("The capital of France is Paris.");
String answer = "Paris is the capital of France.";

Metrics.exactMatch(answer, refs);      // 0.0
Metrics.f1(answer, refs);              // 1.0   same words, different order
Metrics.rougeL(answer, refs);          // 0.667
Metrics.bleu(answer, refs);            // 0.291
Metrics.editSimilarity(answer, refs);  // 0.387
```

Every method takes the answer and a list of references, and returns a score from 0 to 1. With several references you get the best score against any of them (BLEU pools the references instead, as sacrebleu does). The methods keep no state and are safe to call from many threads.

## Use it from the command line

The input is JSONL with the answer and a reference, or a list of references, on each line:

```json
{"prediction": "Paris is the capital of France.", "reference": "The capital of France is Paris."}
{"prediction": "42", "reference": ["42", "forty-two"]}
```

```bash
java -jar evalmetrics.jar answers.jsonl                          # averages
java -jar evalmetrics.jar --json answers.jsonl                   # averages as one JSON object
java -jar evalmetrics.jar --items --metrics f1,rougeL answers.jsonl   # each line's scores
java -jar evalmetrics.jar --pred output --ref gold answers.jsonl # other field names
java -jar evalmetrics.jar --fail-under f1=0.8 answers.jsonl      # exit 1 if the average F1 drops below 0.8
```

`--fail-under` turns it into a quality gate: run it in CI against a fixed set of questions and the build fails when a prompt or model change makes answers worse. It can be repeated for several metrics.

## The metrics

| Name | What it measures | Matches |
| --- | --- | --- |
| `exact_match` | 1 if the answer equals a reference after normalising case, punctuation, articles and spaces | SQuAD v2.0 evaluation script |
| `f1` | Overlap of the normalised words, as precision and recall combined | SQuAD v2.0 evaluation script |
| `rouge1` | Overlap of single words (F-measure) | rouge-score 0.1.2, no stemming |
| `rouge2` | Overlap of word pairs (F-measure) | rouge-score 0.1.2, no stemming |
| `rougeL` | Longest common sequence of words (F-measure) | rouge-score 0.1.2, no stemming |
| `bleu` | N-gram precision up to 4 words with a brevity penalty | sacrebleu 2.6 `sentence_bleu`, 13a tokenizer, exp smoothing, divided by 100 |
| `edit` | 1 minus the Levenshtein distance over the longer length, by Unicode character | |

`scripts/make_reference_scores.py` scores 413 test answers with the Python packages and writes them to `src/test/resources/reference_scores.jsonl`. CI runs it on every push, then the Java tests require all seven scores to match on every answer. To run that comparison yourself:

```bash
pip install sacrebleu==2.6.0 rouge-score==0.1.2
python scripts/make_reference_scores.py
sh test.sh
```

## Which one to use

- Short factual answers (a name, a number, a date): `exact_match` and `f1`.
- Summaries and longer answers: `rougeL` and `rouge1`.
- Translation or rewriting toward a fixed wording: `bleu`.
- Near-exact strings such as codes, IDs or formatted output: `edit`.

## Limits

- These scores compare wording. A correct answer phrased differently from the reference scores low. For open-ended answers, use them as a tripwire for regressions next to a judge model or human review, not as a measure of quality on their own.
- ROUGE keeps only the letters a to z and digits, like rouge-score, so it is not meant for languages written in other scripts. Exact match, F1, BLEU and edit similarity handle any language.
- BLEU is a corpus-level metric. Here it is computed per answer and averaged, as sacrebleu's `sentence_bleu` does, which is not the same number as corpus BLEU over the whole file.
- No stemming in ROUGE.

MIT licensed.
