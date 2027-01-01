import unittest
from aria_chart_positions import DAY, MARKETS, record


def sample(t):
    return [dict(market=m, observed_at=t, position=i, id=str(i), title=str(i),
                 isrc=f"USABC20{i:05}", credit="artist", duration_ms=123456)
            for m in MARKETS for i in range(1, 101)]


class ChartPositions(unittest.TestCase):
    def test_window_order_and_market_isolation(self):
        state = {"batches": {"legacy": {}}}
        record(state, "first", sample(10))
        early = record(state, "early", sample(10 + DAY - 1))
        self.assertNotIn("changes", early["br"])
        rows = sample(10 + DAY)
        rows[0]["position"], rows[1]["position"] = 2, 1
        rows[0]["id"] = "replacement"
        report = record(state, "today", rows[::-1])
        self.assertEqual(report["br"]["changes"]["replacement"], -1)
        self.assertEqual(report["br"]["changes"]["2"], 1)
        self.assertEqual(report["br"]["aliases"], 1)
        self.assertEqual(report["jp"]["stable"], 100)
        self.assertEqual(report, record(state, "today", rows))
        self.assertNotIn("changes", record(state, "late", sample(16 * DAY))["br"])

    def test_no_guess_for_conflicts_duplicates_or_new_entries(self):
        state = {}
        record(state, "one", sample(1))
        rows = sample(1 + DAY)
        rows[0]["id"] = "changed"
        rows[1]["isrc"] = rows[0]["isrc"]
        rows[2].update(id="new", isrc="USXYZ2099999")
        rows[3].update(id="other", duration_ms=150000)
        result = record(state, "two", rows)["br"]
        self.assertEqual((result["conflicts"], result["unmatched"], result["stable"]), (1, 4, 96))

    def test_incomplete_or_duplicate_position_fails(self):
        rows = sample(1)
        with self.assertRaises(ValueError):
            record({}, "one", rows[:-1])
        rows[0]["position"] = 2
        with self.assertRaises(ValueError):
            record({}, "one", rows)


if __name__ == "__main__":
    unittest.main()
