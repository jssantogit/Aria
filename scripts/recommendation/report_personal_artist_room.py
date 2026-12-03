"""Validate aggregate-only Room evidence for canonical artist concentration and polarity."""
import math

CONCENTRATION = "ARIA_PERSONAL_ARTIST_CONCENTRATION_V1,"
MIXED_POLARITY = "ARIA_PERSONAL_ARTIST_MIXED_POLARITY_V1,"
PREFIXES = (CONCENTRATION, MIXED_POLARITY)


def parse_concentration(line):
    cells = line.strip().split(",")
    if len(cells) != 16 or cells[:2] != [CONCENTRATION[:-1], "1"]:
        raise ValueError("invalid Room artist concentration row")
    values = tuple(int(value) for value in cells[2:])
    expected = (162, 128, 128, 0, 128, 1, 4, 2, 2, 2, 3, 2, 1, 1)
    if values != expected:
        raise ValueError("Room artist concentration does not match the bounded fixture")
    (available, raw_count, raw_positive, raw_negative, raw_largest, raw_artists,
     grouped_count, grouped_positive, grouped_negative, grouped_largest,
     grouped_artists, artist_a, artist_b, artist_c) = values
    raw_hhi = (raw_largest / raw_count) ** 2
    grouped_hhi = sum((count / grouped_count) ** 2 for count in (artist_a, artist_b, artist_c))
    return {
        "available_donors": available,
        "reference": {
            "selected_donors": raw_count, "positive_donors": raw_positive,
            "negative_donors": raw_negative, "distinct_artists": raw_artists,
            "largest_artist_share": raw_largest / raw_count, "artist_hhi": raw_hhi,
        },
        "artist_balanced": {
            "selected_donors": grouped_count, "positive_donors": grouped_positive,
            "negative_donors": grouped_negative, "distinct_artists": grouped_artists,
            "largest_artist_share": grouped_largest / grouped_count, "artist_hhi": grouped_hhi,
            "artist_donor_counts": [artist_a, artist_b, artist_c],
        },
    }


def parse_mixed_polarity(line):
    cells = line.strip().split(",")
    if len(cells) != 11 or cells[:2] != [MIXED_POLARITY[:-1], "1"]:
        raise ValueError("invalid Room mixed-polarity row")
    values = tuple(int(value) for value in cells[2:10])
    affinity = float(cells[10])
    if values != (322, 6, 2, 2, 1, 1, 3, 2) or not math.isclose(
        affinity, 2.0 / 3.0, rel_tol=0.0, abs_tol=1e-12
    ):
        raise ValueError("Room mixed-polarity evidence does not match the bounded fixture")
    (available, selected, artist_a_positive, artist_a_negative, artist_b_positive,
     artist_c_positive, artists, support) = values
    return {
        "available_donors": available,
        "selected_donors": selected,
        "artist_a_positive": artist_a_positive,
        "artist_a_negative": artist_a_negative,
        "artist_b_positive": artist_b_positive,
        "artist_c_positive": artist_c_positive,
        "distinct_artists": artists,
        "directional_support": support,
        "affinity": affinity,
        "mixed_artist_abstains": True,
    }


def aggregate(lines):
    concentration_rows = [line for line in lines if line.startswith(CONCENTRATION)]
    mixed_rows = [line for line in lines if line.startswith(MIXED_POLARITY)]
    if len(concentration_rows) != 1 or len(mixed_rows) != 1:
        raise ValueError("expected one Room concentration row and one mixed-polarity row")
    return {
        "status": "SYNTHETIC_ROOM_ARTIST_EVIDENCE_VALIDATED",
        "concentration": parse_concentration(concentration_rows[0]),
        "mixed_polarity": parse_mixed_polarity(mixed_rows[0]),
        "limitations": [
            "fixed synthetic Room fixtures, not real listener data",
            "reference and artist-balanced donor selection are a bounded selector comparison",
            "HHI is derived from the exact synthetic donor counts, not a production-wide estimate",
        ],
    }
