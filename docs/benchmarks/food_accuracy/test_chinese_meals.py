import unittest
from chinese_meals import compare, indexed, templates, GROUPS


def macros(kcal):
    return dict(calories=kcal, protein_g=20, carbs_g=30, fat_g=8)


class ChineseMealTest(unittest.TestCase):
    def setUp(self):
        self.row = dict(id="rice", group=GROUPS[0], split="demo", cluster="pan",
                        served=macros(690), consumed=macros(570))
        self.before = {"rice": {"photo": macros(720), "confirmed": macros(720)}}

    def test_two_references_and_threshold(self):
        after = {"rice": {"photo": macros(720), "confirmed": macros(684)}}
        report = compare({"rice": self.row}, self.before, after, "demo")
        self.assertEqual(1, report["wins"])
        self.assertTrue(report["samples"]["rice"]["before"]["photo"]["hit"])
        self.assertIsNone(report["accuracy_gate"])

    def test_portion_uses_served_reference(self):
        after = {"rice": {"portion": macros(690)}}
        result = compare({"rice": self.row}, self.before, after, "demo")["samples"]["rice"]
        self.assertEqual("missing", result["before"]["portion"]["failure"])
        self.assertEqual(0, result["after"]["portion"]["error_kcal"])

    def test_missing_and_timeout_stay_in_denominator(self):
        for candidate in ({}, {"rice": {"confirmed": "timeout"}}):
            group = compare({"rice": self.row}, self.before, candidate, "demo")["groups"]["all"]
            self.assertEqual(1, group["after"]["confirmed"]["n"])
            self.assertEqual(0, group["after"]["confirmed"]["within_20pct"])

    def test_reject_duplicate_and_leaked_samples(self):
        with self.assertRaises(ValueError):
            indexed([self.row, self.row])
        leaked = dict(self.row, split="dev", id="copy")
        with self.assertRaises(ValueError):
            compare(indexed([self.row, leaked]), {}, {}, "demo")

    def test_dev_allows_sealed_blind_rows(self):
        samples = indexed(row for row, _ in templates())
        self.assertEqual(100, len(samples))
        self.assertEqual(20, sum(row["split"] == "dev" for row in samples.values()))
        for key, row in samples.items():
            if row["split"] == "dev":
                row.update(cluster=key, source="fixture", reviewer="test", served=macros(680), consumed=macros(590))
        report = compare(samples, {}, {}, "dev")
        self.assertEqual(20, report["groups"]["all"]["after"]["confirmed"]["n"])
        self.assertIsNone(report["accuracy_gate"])

    def test_blind_quota_and_paired_improvement(self):
        rows = {}
        for group in GROUPS:
            for i in range(16):
                key = group + str(i)
                rows[key] = dict(self.row, id=key, split="blind", source="fixture", reviewer="test",
                                 cluster=key, group=group)
        run = {key: {"confirmed": macros(570)} for key in rows}
        self.assertFalse(compare(rows, run, run, "blind")["accuracy_gate"])
        absent = compare(rows, {}, run, "blind")
        self.assertFalse(absent["accuracy_gate"])
        self.assertEqual(0, absent["wins"])
        before = dict(run)
        for key in list(rows)[:4]:
            before[key] = {"confirmed": "timeout"}
        valid = compare(rows, before, run, "blind")
        self.assertTrue(valid["accuracy_gate"])
        self.assertEqual(4, valid["net"])
        self.assertEqual(2, len(valid["net_percentage_points_ci95"]))
        with self.assertRaises(ValueError):
            duplicate = dict(rows)
            duplicate[GROUPS[0] + "1"] = dict(rows[GROUPS[0] + "1"], cluster=GROUPS[0] + "0")
            compare(duplicate, before, run, "blind")
        with self.assertRaises(ValueError):
            compare(dict(list(rows.items())[1:]), {}, {}, "blind")
