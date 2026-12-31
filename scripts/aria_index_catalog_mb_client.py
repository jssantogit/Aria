#!/usr/bin/env python3
"""Rate-limited MusicBrainz client with persistent cache and dump fallback."""
from __future__ import annotations

import json
import random
import time
import urllib.error
import urllib.request
from pathlib import Path

UA = "AriaCatalogDepthStudy/1.0 (https://github.com/jssantogit/Aria)"
MIN_INTERVAL_S = 1.05
RETRYABLE = {429, 500, 502, 503, 504}


class MusicBrainzClient:
    def __init__(self, cache_dir: Path, min_interval: float = MIN_INTERVAL_S):
        self.cache_dir = Path(cache_dir)
        self.cache_dir.mkdir(parents=True, exist_ok=True)
        self.min_interval = min_interval
        self._last = 0.0

    def _path(self, key: str) -> Path:
        safe = key.replace("/", "_").replace("?", "_").replace("&", "_").replace("=", "_")
        return self.cache_dir / f"{safe}.json"

    def get_cached(self, key: str) -> dict | None:
        path = self._path(key)
        if not path.exists():
            return None
        try:
            return json.loads(path.read_text(encoding="utf-8"))
        except (OSError, json.JSONDecodeError):
            return None

    def put_cached(self, key: str, payload: dict) -> None:
        path = self._path(key)
        tmp = path.with_suffix(".tmp")
        tmp.write_text(json.dumps(payload, ensure_ascii=False), encoding="utf-8")
        tmp.replace(path)

    def _throttle(self) -> None:
        wait = self.min_interval - (time.monotonic() - self._last)
        if wait > 0:
            time.sleep(wait)

    def get(self, path: str, retries: int = 6) -> tuple[str, dict | None, int]:
        cached = self.get_cached(path)
        if cached is not None:
            return "cache", cached, 0
        url = "https://musicbrainz.org/ws/2/" + path
        last_status = "transport_or_decode_error"
        for attempt in range(retries + 1):
            self._throttle()
            req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "application/json"})
            try:
                with urllib.request.urlopen(req, timeout=20) as response:
                    self._last = time.monotonic()
                    status = response.status
                    if status == 200:
                        payload = json.loads(response.read().decode("utf-8"))
                        self.put_cached(path, payload)
                        return "http200", payload, attempt
                    last_status = f"http{status}"
                    if status not in RETRYABLE:
                        return last_status, None, attempt
            except urllib.error.HTTPError as exc:
                self._last = time.monotonic()
                last_status = f"http{exc.code}"
                if exc.code not in RETRYABLE:
                    return last_status, None, attempt
            except (urllib.error.URLError, TimeoutError, json.JSONDecodeError, OSError):
                self._last = time.monotonic()
                last_status = "transport_or_decode_error"
            if attempt < retries:
                delay = min(32.0, (2 ** attempt) + random.uniform(0, 0.75))
                time.sleep(delay)
        return last_status, None, retries


def backoff_delay(attempt: int, jitter: float = 0.0) -> float:
    return min(32.0, (2 ** attempt) + jitter)
