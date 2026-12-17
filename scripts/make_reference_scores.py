"""Build src/test/resources/reference_scores.jsonl: answers, references and the scores
the reference Python implementations give them. The Java tests must reproduce every one.

    pip install sacrebleu==2.6.0 rouge-score==0.1.2
    python scripts/make_reference_scores.py
"""

import collections
import json
import os
import random
import re
import string

import sacrebleu
from rouge_score import rouge_scorer

# The SQuAD v2.0 evaluation script's answer normalisation and scores.
def normalize_answer(s):
    def remove_articles(text):
        return re.sub(re.compile(r"\b(a|an|the)\b", re.UNICODE), " ", text)

    def white_space_fix(text):
        return " ".join(text.split())

    def remove_punc(text):
        exclude = set(string.punctuation)
        return "".join(ch for ch in text if ch not in exclude)

    return white_space_fix(remove_articles(remove_punc(s.lower())))


def squad_f1(gold, pred):
    gold_toks = normalize_answer(gold).split()
    pred_toks = normalize_answer(pred).split()
    common = collections.Counter(gold_toks) & collections.Counter(pred_toks)
    num_same = sum(common.values())
    if len(gold_toks) == 0 or len(pred_toks) == 0:
        return float(gold_toks == pred_toks)
    if num_same == 0:
        return 0.0
    precision = num_same / len(pred_toks)
    recall = num_same / len(gold_toks)
    return 2 * precision * recall / (precision + recall)


def levenshtein(a, b):
    previous = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        current = [i]
        for j, cb in enumerate(b, 1):
            current.append(min(current[j - 1] + 1, previous[j] + 1, previous[j - 1] + (ca != cb)))
        previous = current
    return previous[-1]


def edit(pred, ref):
    longer = max(len(pred), len(ref))
    return 1.0 if longer == 0 else 1 - levenshtein(pred, ref) / longer


SCORER = rouge_scorer.RougeScorer(["rouge1", "rouge2", "rougeL"], use_stemmer=False)

WORDS = ("the a an cat dog sat on mat Paris is capital of France 1999 3.14 1,000 well-known it's "
         "model answer RAG retrieval New-York U.S. e.g. 50% $20 "
         + "caf\u00e9 na\u00efve \u00c9cole Stra\u00dfe \u0394\u03ad\u03bb\u03c4\u03b1 \u65e5\u672c").split()
PUNCT = list(",.;:!?\"'()[]{}-") + [" -- ", " & ", " &amp; ", "\t", "  "]


def sentence(rng, n):
    out = []
    for _ in range(n):
        out.append(rng.choice(WORDS))
        if rng.random() < 0.25:
            out.append(rng.choice(PUNCT))
    text = " ".join(out)
    return text.capitalize() if rng.random() < 0.5 else text


def variant(rng, text):
    words = text.split(" ")
    for _ in range(rng.randint(0, 3)):
        action = rng.random()
        if action < 0.4 and words:
            words[rng.randrange(len(words))] = rng.choice(WORDS)
        elif action < 0.7 and len(words) > 1:
            del words[rng.randrange(len(words))]
        else:
            words.insert(rng.randrange(len(words) + 1), rng.choice(WORDS))
    out = " ".join(words)
    return out.upper() if rng.random() < 0.1 else out


def cases():
    fixed = [
        ("The cat sat on the mat.", ["the cat sat on the mat"]),
        ("Paris", ["Paris, France", "paris"]),
        ("", [""]),
        ("", ["something"]),
        ("something", [""]),
        ("a an the", ["the"]),
        ("1,000 people", ["1000 people"]),
        ("caf\u00e9 au lait", ["cafe au lait"]),
        ("It is the capital of France.", ["Paris is the capital of France.", "The capital of France is Paris."]),
        ("well-known U.S. model -- 3.14!", ["the well-known U.S. model, 3.14"]),
        ("x", ["x"]),
        ("word word word word", ["word"]),
        ("trailing space   ", ["trailing space"]),
    ]
    yield from fixed
    rng = random.Random(2026)
    for _ in range(400):
        reference = sentence(rng, rng.randint(1, 18))
        prediction = variant(rng, reference) if rng.random() < 0.8 else sentence(rng, rng.randint(0, 18))
        references = [reference] + [variant(rng, reference) for _ in range(rng.randint(0, 2))]
        yield prediction, references


def main():
    os.makedirs("src/test/resources", exist_ok=True)
    with open("src/test/resources/reference_scores.jsonl", "w", encoding="utf-8") as out:
        for prediction, references in cases():
            rouge = [SCORER.score(r, prediction) for r in references]
            record = {
                "prediction": prediction,
                "references": references,
                "exact_match": max(float(normalize_answer(prediction) == normalize_answer(r)) for r in references),
                "f1": max(squad_f1(r, prediction) for r in references),
                "rouge1": max(s["rouge1"].fmeasure for s in rouge),
                "rouge2": max(s["rouge2"].fmeasure for s in rouge),
                "rougeL": max(s["rougeL"].fmeasure for s in rouge),
                "bleu": sacrebleu.sentence_bleu(prediction, references).score / 100,
                "edit": max(edit(prediction, r) for r in references),
            }
            out.write(json.dumps(record, ensure_ascii=True) + "\n")


if __name__ == "__main__":
    main()
