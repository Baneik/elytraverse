import unittest

from tools.verify_baseline import planner_result


class PlannerResultTest(unittest.TestCase):
    work = ("Work[generated=303, enqueued=273, popped=8, expanded=8, merged=20, steps=1906, "
            "fitTrials=0, fitSteps=0, verificationSteps=72, sweeps=2289, emptySweeps=1749]")
    banner = "Picked up JAVA_TOOL_OPTIONS: -Dsteps=42 -Dexample=private-value\n"

    def test_extracts_status_and_steps_from_the_same_report(self):
        report = "VERIFIED reason=SUCCESS 34.031ms " + self.work
        for prefix in ("", self.banner):
            output = prefix + report + "\r\nexecution=SUCCESS ticks=72 rockets=0\r\n"
            self.assertEqual(planner_result(output, "air.task"), ("VERIFIED", "1906"))
        limited = "STEP_LIMIT 181.851ms " + self.work.replace("steps=1906", "steps=200000")
        self.assertEqual(planner_result(self.banner + limited, "endurance.task"), ("STEP_LIMIT", "200000"))

    def test_other_work_counters_can_change(self):
        for work in ("steps=1, visited=5", "fitSteps=5, steps=1", "steps=1"):
            report = f"REJECTED reason=BLOCKED 21.337ms Work[{work}]"
            self.assertEqual(planner_result(report, "blocked.task"), ("REJECTED", "1"))

    def test_rejects_missing_malformed_or_ambiguous_reports_without_echoing_options(self):
        report = "REJECTED reason=BLOCKED 21.337ms " + self.work
        for text in ("", "INVALID_INPUT", report.replace("steps=1906", "steps=bad"),
                     report.replace("steps=1906", "fit_steps=1"), report.replace("steps=1906", "steps=1, steps=2"),
                     report.replace("REJECTED", "UNEXPECTED"), report + "\n" + report):
            with self.assertRaises(RuntimeError) as error:
                planner_result(self.banner + text, "blocked.task")
            self.assertIn("blocked.task", str(error.exception))
            self.assertNotIn("private-value", str(error.exception))
