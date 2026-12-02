import unittest

from report_personal_context import aggregate, CONTEXT_KEYS, LANE_KEYS, PROFILES, MODES


def fixtures():
    context, lane = [], []
    for (w,o), offset in CONTEXT_KEYS.items():
        for p in PROFILES:
            for m in MODES:
                a = ["2","1","1","","1","1","0"]
                active = offset == 2
                b = ["4","1","3","5","2","2","1"] if active else a
                values = ",".join(x for pair in zip(a,b) for x in pair)
                next_ndcg = 0.5 if active else 0.4
                next_precision = 0.4 if active else 0.3
                context.append(f"ARIA_PERSONAL_CONTEXT_V1,{w},{o},{p},{m},8,{offset},{int(active)},{int(active)},{int(active)},"
                               f"0.4,{next_ndcg},{round(next_ndcg-0.4, 6)},0.3,{next_precision},{round(next_precision-0.3, 6)},{values}")
    for w,o in LANE_KEYS:
        for p in PROFILES:
            for m in MODES:
                # Two unseen targets: one improved, one excluded and lost.
                values = ["4","1","6","2","1","0","20.0","0.5","0.2","0.3",
                          "0.5","0.5","0.1","0.5","0.2","0.5","0","1","1","0","1","0","1"]
                lane.append(f"ARIA_PERSONAL_LANE_V1,{w},{o},{p},{m}," + ",".join(values))
    return context, lane


class PersonalContextReportTest(unittest.TestCase):
    def test_distinct_denominators_and_offsets(self):
        context, lane = fixtures()
        result = aggregate(context+lane)
        self.assertEqual(result["context_rows"], 60)
        self.assertEqual(result["lane_rows"], 30)
        self.assertEqual(result["context"]["context_supported_decisions"], 30)
        self.assertEqual(result["context"]["context_score_changed_decisions"], 30)
        self.assertEqual(result["context"]["context_order_changed_decisions"], 30)
        self.assertAlmostEqual(result["context"]["ndcg_reference"], 0.4)
        self.assertAlmostEqual(result["context"]["ndcg_context"], 0.45)
        self.assertAlmostEqual(result["context"]["ndcg_delta"], 0.05)
        self.assertEqual((result["context"]["ndcg_wins"], result["context"]["ndcg_ties"], result["context"]["ndcg_losses"]), (30,30,0))
        self.assertAlmostEqual(result["context"]["precision_delta"], 0.05)
        self.assertAlmostEqual(result["context_by_start_offset_days"]["2"]["ndcg_delta"], 0.1)
        self.assertAlmostEqual(result["context_by_start_offset_days"]["0"]["ndcg_delta"], 0.0)
        self.assertEqual(result["context_by_start_offset_days"]["0"]["context_supported_pairs"], 0)
        self.assertEqual(result["context_by_start_offset_days"]["2"]["sustained_gained"], 30)
        self.assertEqual(result["context_drift_by_start_offset_days"]["2"]["pairs"], 6)
        d = result["lane"]
        self.assertEqual(d["manual_choices"], 120)
        self.assertEqual(d["empty_lanes"], 30)
        self.assertEqual(d["unseen_choices"], 60)
        self.assertEqual(d["qualified_targets"], 30)
        self.assertEqual(d["target_coverage"], 0.5)
        self.assertEqual(d["all_unseen_metrics"]["challenger_hit"], 0.5)
        self.assertEqual(d["paired_transitions"], [0,30,30,0,30,0,30])

    def test_matrix_and_context_inactive_guard(self):
        c,l = fixtures()
        for broken in (c[:-1]+l, c+l+l[:1]):
            with self.assertRaises(ValueError):
                aggregate(broken)
        active = next(i for i,x in enumerate(c) if ",8,2,1," in x)
        broken = list(c)
        broken[active] = broken[active].replace(",8,2,1,", ",8,2,0,")
        with self.assertRaises(ValueError):
            aggregate(broken+l)
        invalid_metrics = list(c)
        invalid_metrics[active] = invalid_metrics[active].replace(",8,2,1,1,1,", ",8,2,1,0,1,")
        with self.assertRaises(ValueError):
            aggregate(invalid_metrics+l)
        invalid_order = list(c)
        invalid_order[active] = invalid_order[active].replace(",8,2,1,1,1,", ",8,2,1,1,0,")
        with self.assertRaises(ValueError):
            aggregate(invalid_order+l)
        invalid_ndcg = list(c)
        invalid_ndcg[active] = invalid_ndcg[active].replace(",0.4,0.5,0.1,", ",0.4,0.5,0.2,")
        with self.assertRaises(ValueError):
            aggregate(invalid_ndcg+l)
        invalid_precision = list(c)
        invalid_precision[active] = invalid_precision[active].replace(",0.3,0.4,0.1,", ",0.3,0.4,0.2,")
        with self.assertRaises(ValueError):
            aggregate(invalid_precision+l)
        missing_precision = list(c)
        missing_precision[active] = missing_precision[active].replace(",0.3,0.4,0.1,", ",0.3,,0.1,")
        with self.assertRaises(ValueError):
            aggregate(missing_precision+l)

    def test_lane_projection_support_and_finite_rates(self):
        c,l = fixtures()
        for bad in (l[0].replace(",4,1,6,2,1,0,", ",4,1,6,2,0,0,"),
                    l[0].replace(",20.0,0.5,", ",20.0,NaN,"),
                    l[0].replace(",4,1,6,2,1,0,", ",4,4,6,2,1,0,"),
                    l[0].replace(",20.0,0.5,", ",21.0,0.5,")):
            with self.assertRaises(ValueError):
                aggregate(c+[bad]+l[1:])


if __name__ == "__main__":
    unittest.main()
