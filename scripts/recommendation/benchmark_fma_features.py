"""Artist-disjoint semantic retrieval using published FMA numeric metadata only.

No audio downloads, listener preferences, model activation or FMA test features.
The mean/std representations here are NOT Aria PCM descriptor V1/V2.
"""
import argparse
import csv
import hashlib
import io
import json
import math
import statistics
import zipfile
from collections import Counter, defaultdict
from pathlib import Path

from audit_fma_metadata import (FREETZAN_SHA256, GENRES, MAX_ROWS, archive_digests, audit,
                                denylist, identity, member)

ARCHIVE_SHA256 = "d9527a5297a65da31c5676484d5047c3e2b8a8060ce72a46e26158be736bf265"
FEATURE_MEMBER_LIMIT = 1024 * 1024 * 1024
FEATURE_SIZES = {"chroma_stft": 12, "chroma_cqt": 12, "chroma_cens": 12, "tonnetz": 6,
                 "mfcc": 20, "rmse": 1, "zcr": 1, "spectral_centroid": 1,
                 "spectral_bandwidth": 1, "spectral_contrast": 7, "spectral_rolloff": 1}
STATS = ("mean", "std", "skew", "kurtosis", "median", "min", "max")
EXPECTED = {(feature, stat, f"{i:02d}") for feature, count in FEATURE_SIZES.items()
            for stat in STATS for i in range(1, count + 1)}
SELECTED = tuple((feature, stat, f"{i:02d}") for stat in ("mean", "std")
                 for feature in sorted(FEATURE_SIZES) if not feature.startswith("chroma") and feature != "tonnetz"
                 for i in range(1, FEATURE_SIZES[feature] + 1))
MEAN_DIMENSIONS = len(SELECTED) // 2
K = 10


def read_features(stream, candidates):
    reader = csv.reader(stream)
    feature, stats, number, index = next(reader), next(reader), next(reader), next(reader)
    if any(len(row) != 519 for row in (feature, stats, number, index)):
        raise ValueError("unexpected FMA feature header width")
    if [feature[0], stats[0], number[0]] != ["feature", "statistics", "number"] or index[0] != "track_id" or any(index[1:]):
        raise ValueError("unexpected FMA feature multiheader")
    keys = list(zip(feature[1:], stats[1:], number[1:]))
    if len(keys) != len(set(keys)) or set(keys) != EXPECTED:
        raise ValueError("unexpected FMA feature schema")
    indices = [keys.index(key) + 1 for key in SELECTED]
    features, seen = {}, set()
    invalid = 0
    for i, row in enumerate(reader, 1):
        if i > MAX_ROWS or len(row) != 519:
            raise ValueError("invalid or oversized FMA feature table")
        track = identity(row[0])
        # Skip non-candidates before reading numeric values; no test vectors retained.
        if track not in candidates:
            continue
        if track in seen:
            raise ValueError("duplicate candidate feature identity")
        seen.add(track)
        try:
            vector = tuple(float(row[j]) for j in indices)
        except ValueError:
            invalid += 1
            continue
        if not all(math.isfinite(v) and abs(v) <= 1e12 for v in vector) or any(v < 0 for v in vector[MEAN_DIMENSIONS:]):
            invalid += 1
            continue
        features[track] = vector
    return features, {"invalid_feature_rows": invalid, "missing_feature_rows": len(set(candidates) - seen)}


def evaluate(candidates, features):
    if len(candidates) > 2_000 or not set(features) <= set(candidates):
        raise ValueError("invalid candidate support")
    if any(phase not in {"CALIBRATION", "VALIDATION"} or genre not in GENRES or not name
           for phase, artist, name, genre in candidates.values()):
        raise ValueError("invalid candidate phase")
    phases = {phase: [i for i in sorted(candidates) if candidates[i][0] == phase]
              for phase in ("CALIBRATION", "VALIDATION")}
    cal, val = phases["CALIBRATION"], phases["VALIDATION"]
    for field in (1, 2):
        if {candidates[i][field] for i in cal} & {candidates[i][field] for i in val}:
            raise ValueError("artist crosses feature benchmark phases")
    if any(len(v) != len(SELECTED) or not all(math.isfinite(x) and abs(x) <= 1e12 for x in v)
           or any(x < 0 for x in v[MEAN_DIMENSIONS:]) for v in features.values()):
        raise ValueError("invalid numeric features")
    donors = [i for i in cal if i in features]
    queries = [i for i in val if i in features]
    support = {"calibration_candidates": len(cal), "validation_candidates": len(val),
               "donors": len(donors), "queries_with_features": len(queries),
               "validation_missing_features": len(val) - len(queries)}
    if len(donors) < 12 or len({candidates[i][2] for i in donors}) < 4:
        return {"status": "INSUFFICIENT_CALIBRATION", **support}
    # Fit scaling using donors ONLY. Missing/constant dimensions never get imputed.
    means = [statistics.fmean(features[i][j] for i in donors) for j in range(len(SELECTED))]
    scales = [statistics.pstdev(features[i][j] for i in donors) for j in range(len(SELECTED))]
    static = [j for j in range(MEAN_DIMENSIONS) if scales[j] > 1e-12]
    extended = static + [j for j in range(MEAN_DIMENSIONS, len(SELECTED)) if scales[j] > 1e-12]
    if not static or len(extended) == len(static):
        return {"status": "INSUFFICIENT_FEATURE_VARIANCE", **support}
    vectors = {i: {j: (features[i][j] - means[j]) / scales[j] for j in extended}
               for i in donors + queries}
    # Hash tie-break fixed independently of labels. No genre enters distance or scaling.
    ties = {i: hashlib.sha256(f"aria-fma-retrieval-v1|{i}".encode()).digest() for i in donors}
    labels = {i: candidates[i][3] for i in donors}
    counts = Counter(labels.values())
    depth = min(K, len(donors))
    discounts = [1.0 / math.log2(rank + 2.0) for rank in range(depth)]
    scores = []
    unsupported = Counter()
    for q in queries:
        genre = candidates[q][3]
        if not counts[genre]:
            unsupported[genre] += 1
            continue
        ideal = sum(discounts[:min(depth, counts[genre])])
        def rank(dimensions):
            def distance(i):
                return sum((vectors[q][j] - vectors[i][j]) ** 2 for j in dimensions) / len(dimensions)
            top = sorted(donors, key=lambda i: (distance(i), ties[i]))[:depth]
            hits = [labels[i] == genre for i in top]
            return (sum(hits) / depth, sum(d for d, hit in zip(discounts, hits) if hit) / ideal)
        expected = counts[genre] / len(donors)
        scores.append((candidates[q][2], genre, rank(static), rank(extended),
                       (expected, expected * sum(discounts) / ideal)))
    def summarize(rows):
        n = len(rows)
        return {"queries": n, "artist_name_groups": len({row[0] for row in rows}),
                **{label: {"precision_at_10": statistics.fmean(r[i][0] for r in rows) if rows else None,
                           "ndcg_at_10": statistics.fmean(r[i][1] for r in rows) if rows else None}
                   for i, label in ((2, "mean"), (3, "mean_std"), (4, "uniform"))}}
    artists = defaultdict(list)
    for row in scores:
        artists[row[0]].append(row)
    artist_summaries = [summarize(rows) for rows in artists.values()]
    macro_artist = {label: {metric: statistics.fmean(row[label][metric] for row in artist_summaries)
                            if artist_summaries else None for metric in ("precision_at_10", "ndcg_at_10")}
                    for label in ("mean", "mean_std", "uniform")}
    return {"status": "SEMANTIC_RETRIEVAL_ONLY", **support, "mean_dimensions": len(static),
            "mean_std_dimensions": len(extended), "unsupported_genre_queries": sum(unsupported.values()),
            "unsupported_genres": dict(sorted(unsupported.items())), "overall": summarize(scores),
            "macro_artist": macro_artist,
            "genres": {genre: summarize([r for r in scores if r[1] == genre])
                       for genre in sorted({r[1] for r in scores})},
            "ndcg_wins_ties_losses_mean_std": [sum((r[3][1] - r[2][1] > 1e-12) for r in scores),
                                             sum(abs(r[3][1] - r[2][1]) <= 1e-12 for r in scores),
                                             sum((r[3][1] - r[2][1] < -1e-12) for r in scores)]}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("fma_metadata_zip", type=Path)
    parser.add_argument("freetzan_metadata_csv", type=Path)
    args = parser.parse_args()
    csv.field_size_limit(2 * 1024 * 1024)
    with args.freetzan_metadata_csv.open("rb") as stream:
        data = stream.read(4 * 1024 * 1024 + 1)
    if len(data) > 4 * 1024 * 1024 or hashlib.sha256(data).hexdigest() != FREETZAN_SHA256:
        raise ValueError("FreeTZAN exclusion inventory digest mismatch")
    denied = denylist(io.StringIO(data.decode("utf-8-sig"), newline=""))
    if len(denied[0]) != 1200 or archive_digests(args.fma_metadata_zip) != ARCHIVE_SHA256:
        raise ValueError("source inventory or archive digest mismatch")
    candidates = {}
    with zipfile.ZipFile(args.fma_metadata_zip) as archive:
        with member(archive, "fma_metadata/tracks.csv") as curated, member(archive, "fma_metadata/raw_tracks.csv") as raw:
            summary = audit(curated, raw, denied, candidate_sink=candidates.update)
        if summary["source_tracks"] != 106574 or len(candidates) != sum(x["candidates"] for x in summary["phases"].values()):
            raise ValueError("metadata inventory mismatch")
        with member(archive, "fma_metadata/features.csv", FEATURE_MEMBER_LIMIT) as stream:
            features, missing = read_features(stream, candidates)
    result = evaluate(candidates, features)
    result.update(missing)
    result.update(archive_sha256=ARCHIVE_SHA256, audio_authorized=False, test_sealed=True,
                  rights_review_required=True, descriptor="published_fma_mean_std_v1",
                  limitation="Top-level genre retrieval, not listening preferences or Aria PCM model quality.")
    print("ARIA_FMA_FEATURE_RETRIEVAL " + json.dumps(result, sort_keys=True, allow_nan=False))


if __name__ == "__main__":
    main()
