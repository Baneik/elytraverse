import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from client_smoke import verify


class ClientSmokeTest(unittest.TestCase):
    def test_missing_or_duplicated_checks(self):
        navigation = "NAVIGATION CHECKS passed\n"
        walk = "WALK PASSED key=1\n"
        for count in (0, 3, 4, 5):
            with self.assertRaises(ValueError):
                verify(navigation + walk * count, "Ui", False, None)
        passed = navigation + "".join(f"WALK PASSED key={key}\n" for key in range(4))
        self.assertEqual(verify(passed, "Ui", False, None), 5)

    def test_dimensions_require_both_landings(self):
        roof = "DIMENSION VERIFIED NETHER floor=160\n"
        end = "DIMENSION VERIFIED END floor=336\n"
        self.assertEqual(verify(roof + end, "Dimensions", False, None), 2)
        for incomplete in (roof, end, roof + roof, end + end):
            with self.assertRaises(ValueError):
                verify(incomplete, "Dimensions", False, None)

    def test_relief_requires_all_ridges_and_each_vertical_case(self):
        lines = [f"RELIEF Ridge[x={x}]\n" for x in (-64, 0, 72)]
        lines.extend(f"VERTICAL VERIFIED {case}\n" for case in ("SHORT", "MINE", "NETHER"))
        output = "".join(lines)
        self.assertEqual(verify(output, "Relief", False, None), 6)
        for line in lines:
            for invalid in (output.replace(line, ""), output + line):
                with self.assertRaises(ValueError):
                    verify(invalid, "Relief", False, None)
        with self.assertRaises(ValueError):
            verify(output.replace("MINE", "SHORT"), "Relief", False, None)

    def test_legacy_requires_fresh_complete_flight(self):
        with tempfile.TemporaryDirectory() as folder:
            trials = Path(folder)
            run = trials / "20261229-1-abcd"
            run.mkdir()
            ui = "Legacy navigation checks passed\n"
            output = ui + "Elytraverse batch directory " + run.name
            entries = [dict(seed=20261229, trial=dict(id=1, distance=192, tier=1)),
                       dict(id=1, result="SETUP_FAILED", run="", paused=False)]
            manifest = run / "batch.jsonl"
            manifest.write_text("\n".join(map(json.dumps, entries)), encoding="utf-8")
            with self.assertRaises(ValueError):
                verify(output, "Ui", True, trials)
            entries.append(dict(done=1))
            manifest.write_text("\n".join(map(json.dumps, entries)), encoding="utf-8")
            for log in (ui, output, output + output):
                with self.assertRaises(ValueError):
                    verify(log, "Ui", True, trials)
            with patch("client_smoke.batch.analyze", return_value=dict(flags="", outcome="SUCCESS")):
                self.assertEqual(verify(output, "Ui", True, trials), 2)
