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
