"""Aggregate local-personal session diagnostics without identities or event exports."""
import argparse
import json
from pathlib import Path

from report_discovery_replay import PROFILES, MODES

SESSION = "ARIA_PERSONAL_SESSION_V1,"
RECOVERY = "ARIA_PERSONAL_RECOVERY_V1,"
CONDITIONS = ("clean", "sparse", "noisy", "absent", "taste")
WORLDS = {12345: 394, 67890: 395}
MAX_BYTES = 32 * 1024 * 1024


def validate_arm(values):
    if len(values) != 7:
        raise ValueError("invalid arm width")
    hit, first, second, onset, unseen, unseen_hit, completed = (
        int(v) if i != 3 or v else None for i, v in enumerate(values))
    if not (0 <= first <= 4 and 0 <= second <= 4 and hit == first + second):
        raise ValueError("invalid relevant exposure counts")
    if onset is not None and not (0 <= onset <= 5 and hit >= 3):
        raise ValueError("invalid sustained onset")
    if not 0 <= completed <= unseen_hit <= min(unseen, hit) or not 0 <= unseen <= 8:
        raise ValueError("invalid discovery exposure counts")
    return (hit, first, second, onset, unseen, unseen_hit, completed)


def parse(line):
    cells = line.strip().split(",")
    if cells[0] == SESSION[:-1]:
        if len(cells) != 20:
            raise ValueError("invalid personal session width")
        _, ordinal, profile, mode, condition, steps, *values = cells
        if ordinal != "390" or condition not in CONDITIONS or steps != "8":
            raise ValueError("unexpected personal session key")
        a, b = validate_arm(values[:7]), validate_arm(values[7:])
        if condition == "absent" and a != b:
            raise ValueError("missing metadata must preserve baseline")
        key = ("session", condition, profile, mode)
        promotions = None
    elif cells[0] == RECOVERY[:-1]:
        if len(cells) != 21:
            raise ValueError("invalid recovery width")
        _, world, ordinal, profile, mode, steps, promotion, *values = cells
        world, ordinal, promotions = int(world), int(ordinal), int(promotion)
        if WORLDS.get(world) != ordinal or steps != "8" or not 0 <= promotions <= 8:
            raise ValueError("unexpected recovery key")
        a, b = validate_arm(values[::2]), validate_arm(values[1::2])
        if promotions == 0 and a != b:
            raise ValueError("inactive recovery changed results")
        key = ("recovery", world, profile, mode)
    else:
        raise ValueError("unexpected metric prefix")
    if profile not in PROFILES or mode not in MODES:
        raise ValueError("unexpected profile or rating mode")
    return key, (a, b, promotions)


def summarize(rows):
    n = len(rows)

    def arm(index):
        values = [r[index] for r in rows]
        totals = [sum(v[j] for v in values) for j in (0, 1, 2, 4, 5, 6)]
        onset = [v[3] for v in values if v[3] is not None]
        return dict(zip(("relevant_exposures", "first_half_relevant", "second_half_relevant",
                         "unseen_exposures", "unseen_relevant", "unseen_relevant_completed"), totals),
                    relevance_rate=totals[0] / (8 * n) if n else None,
                    unseen_completion_rate=totals[5] / totals[4] if totals[4] else None,
                    sustained_sessions=len(onset), no_sustained_sessions=n-len(onset),
                    mean_onset_index_among_sustained=sum(onset)/len(onset) if onset else None)

    wins = sum(b[0] > a[0] for a, b, _ in rows)
    ties = sum(b[0] == a[0] for a, b, _ in rows)
    onset_gained = sum(a[3] is None and b[3] is not None for a, b, _ in rows)
    onset_lost = sum(a[3] is not None and b[3] is None for a, b, _ in rows)
    both_onset = [(a[3], b[3]) for a, b, _ in rows if a[3] is not None and b[3] is not None]
    promotions = [p for _, _, p in rows if p is not None]
    return {"pairs": n, "reference": arm(0), "challenger": arm(1),
            "relevance_wins_ties_losses": [wins, ties, n-wins-ties],
            "sustained_gained": onset_gained, "sustained_lost": onset_lost,
            "both_sustained": len(both_onset),
            "mean_paired_onset_delta": sum(b-a for a,b in both_onset)/len(both_onset) if both_onset else None,
            "recovery_promotions": sum(promotions) if promotions else None,
            "recovery_active_pairs": sum(p > 0 for p in promotions) if promotions else None}


def aggregate(lines):
    seen = {}
    for line in lines:
        for prefix in (SESSION, RECOVERY):
            if prefix in line:
                key, value = parse(line[line.index(prefix):])
                if key in seen:
                    raise ValueError("duplicate personal session cell")
                seen[key] = value
                break
    expected = {("session", c, p, m) for c in CONDITIONS for p in PROFILES for m in MODES}
    expected |= {("recovery", w, p, m) for w in WORLDS for p in PROFILES for m in MODES}
    if seen.keys() != expected:
        raise ValueError("incomplete personal session matrix")
    sessions = {k: v for k, v in seen.items() if k[0] == "session"}
    recovery = {k: v for k, v in seen.items() if k[0] == "recovery"}
    return {"status": "SYNTHETIC_CALIBRATION_ONLY", "rows": len(seen),
            "conditions": {c: summarize([v for k,v in sessions.items() if k[1] == c]) for c in CONDITIONS},
            "clean_profiles": {p: summarize([v for k,v in sessions.items() if k[1] == "clean" and k[2] == p])
                               for p in PROFILES},
            "recovery": summarize(list(recovery.values())),
            "recovery_worlds": {str(w): summarize([v for k,v in recovery.items() if k[1] == w]) for w in WORLDS},
            "recovery_profiles": {p: summarize([v for k,v in recovery.items() if k[2] == p]) for p in PROFILES},
            "recovery_modes": {m: summarize([v for k,v in recovery.items() if k[3] == m]) for m in MODES},
            "notes": "Actual synthetic exposures, not top-K membership. Onset is first index of three consecutive relevant exposures; missing onset is not zero or evidence of taste recovery. Conditions share underlying histories; no real-user causal claims."}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("log", type=Path)
    args = parser.parse_args()
    with args.log.open("rb") as stream:
        raw = stream.read(MAX_BYTES + 1)
    if len(raw) > MAX_BYTES:
        raise ValueError("log too large")
    print(json.dumps(aggregate(raw.decode("utf-8").splitlines()), sort_keys=True, indent=2, allow_nan=False))


if __name__ == "__main__":
    main()
