#!/usr/bin/env python3
"""Read the Index V2 promotion record. Only an enabled allowlist can promote."""
from __future__ import annotations

import json
from pathlib import Path
from typing import Any

STRONG = {"AMS_ISRC_MATCH", "AMS_EXPLICIT_LINK_MATCH"}
DEFAULT_RECORD = Path(__file__).resolve().parents[1] / "docs" / "aria-index-v2-promotion.json"


def load_promotion(path: Path | None = None) -> dict[str, Any]:
    record = json.loads((path or DEFAULT_RECORD).read_text(encoding="utf-8"))
    if record.get("schema") != "aria-index-v2-promotion-v1":
        raise ValueError("unsupported promotion schema")
    promoted = record.get("promoted") or []
    if record.get("enabled") is True:
        if len(promoted) != 11:
            raise ValueError("enabled promotion must list exactly the 11 V-pop A entries")
        seen = set()
        for row in promoted:
            if row.get("route") != "v-pop" or row.get("tier") != "A":
                raise ValueError("promotion record contains a slice other than V-pop A")
            if row.get("identity_status") not in STRONG or row.get("semantic_verdict") != "YES":
                raise ValueError("promotion requires strong identity proof and semantic YES")
            if row.get("proof") not in {"isrc", "apple_link"}:
                raise ValueError("metadata is not promotion proof")
            mbid = str(row.get("mbid") or "")
            if not mbid or mbid in seen:
                raise ValueError("promotion MBID missing or duplicated")
            seen.add(mbid)
    return record


def promoted_entries(record: dict[str, Any] | None = None) -> list[dict[str, Any]]:
    record = record or load_promotion()
    if record.get("enabled") is not True:
        return []
    return list(record.get("promoted") or [])


def is_promoted(route: str, tier: str, mbid: str, record: dict[str, Any] | None = None) -> bool:
    key = (route, tier, mbid)
    return any(
        (row.get("route"), row.get("tier"), row.get("mbid")) == key
        for row in promoted_entries(record)
    )


def slice_status(route: str, tier: str, record: dict[str, Any] | None = None) -> str:
    record = record or load_promotion()
    entries = [row for row in promoted_entries(record) if row.get("route") == route and row.get("tier") == tier]
    if route == "v-pop" and tier == "A" and len(entries) == 11:
        return "promoted"
    return "pending"
