"""Hosted fixtures for fixed, unzoomed poses. No Minecraft acceptance here."""

import os
import unittest

from integration.hd1_distance import HOLDS, choose, hold_geometry
from soak.validate import hosted


def poses():
    return [(name, [0, 65, z], {"NATO": [-1, 64, 0], "EDC": [1, 64, 0]})
            for name, z in zip(HOLDS, (40, 28, 12, 28, 40), strict=True)]


class DistanceChecks(unittest.TestCase):
    def test_boundary_and_fresh_identity(self):
        self.assertEqual(choose(24**2, "far"), "near")
        self.assertEqual(choose(32**2, "near"), "far")
        self.assertEqual(choose(28**2, "near"), "near")
        self.assertEqual(choose(28**2, "far"), "far")
        self.assertEqual(choose(28**2), "far")
        for bad in (True, -1, float("nan"), float("inf"), "28"):
            with self.subTest(bad=bad), self.assertRaises(ValueError):
                choose(bad)

    def test_actual_squared_distances(self):
        result = hold_geometry(poses(), poses())
        self.assertEqual(result["GAP_APPROACH"], {"NATO": 786, "EDC": 786})
        self.assertEqual(result["GAP_APPROACH"], result["GAP_RETREAT"])
        self.assertEqual(result["FAR"], result["FAR_RETURN"])

    def test_wrong_side_of_gap(self):
        for distance in (24, 32):
            arm = poses()
            for i in (1, 3):
                arm[i][2]["EDC"] = [0, 65, 28 - distance]
            with self.subTest(distance=distance), self.assertRaisesRegex(ValueError, "GAP_APPROACH EDC"):
                hold_geometry(arm, arm)

    def test_mismatched_scene_or_return(self):
        arm = poses()
        arm[3][1][2] = 29
        with self.assertRaisesRegex(ValueError, "across arms"):
            hold_geometry(arm, poses())
        with self.assertRaisesRegex(ValueError, "return pose"):
            hold_geometry(arm, arm)
        arm = poses()
        del arm[2][2]["NATO"]
        with self.assertRaisesRegex(ValueError, "actor side"):
            hold_geometry(arm, arm)

    def test_invalid_coordinate(self):
        arm = poses()
        arm[2][1][0] = float("nan")
        with self.assertRaisesRegex(ValueError, "finite"):
            hold_geometry(arm, arm)


if __name__ == "__main__":
    hosted(os.environ)
    unittest.main()
