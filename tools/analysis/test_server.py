import unittest

from tools.verify_server import at_diversion


class DiversionTest(unittest.TestCase):
    def test_diversion_checks_the_verified_support_on_both_peers(self):
        summary = dict(diversion=dict(status="VERIFIED", site=dict(support=dict(x=4, y=70, z=9))))
        player = dict(x=4.65, y=71.0001, z=9.5)
        server = [4.65, 71, 9.5]
        for name in ("divert", "divert-cancel", "divert-exit"):
            self.assertTrue(at_diversion(name, summary, server, player))
            self.assertFalse(at_diversion(name, summary, [7.65, 71, 9.5], dict(player, x=7.65)))
            self.assertFalse(at_diversion(name, summary, [4.65, 72, 9.5], dict(player, y=72)))
            self.assertFalse(at_diversion(name, summary, server, dict(player, x=4.67)))
            self.assertFalse(at_diversion(name, summary, [4.67, 71, 9.5], player))
            self.assertFalse(at_diversion(name, {}, server, player))
        summary["diversion"]["status"] = "FAILED"
        self.assertFalse(at_diversion("divert", summary, server, player))

    def test_nearby_uses_the_selected_point_not_the_requested_goal(self):
        requested = dict(x=.5, y=-60, z=384.5)
        selected = dict(requested, z=383.5)
        summary = dict(nearby=dict(requested=requested, selected=selected))
        self.assertTrue(at_diversion("nearby-exit", summary, [.5, -60, 383.5], selected))
        self.assertFalse(at_diversion("nearby-exit", summary, [.5, -60, 384.5], requested))
        self.assertFalse(at_diversion("nearby-exit", {}, [.5, -60, 383.5], selected))
