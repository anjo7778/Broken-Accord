"""Negative checks on in-memory copies of this job's actual observations. Never change originals."""
import math
import os
import unittest
from unittest.mock import patch

import hd1_pair as pair

pair.hosted()


class RejectionChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.identity = {k: os.environ[k] for k in pair.IDENTITY}
        # Establish a valid unmodified baseline before testing any rejection.
        pair.review(cls.identity)

    def reject(self, mutate, reason, arm="hd1", filename="hd1.json"):
        read = pair.load
        target = pair.ROOT / f"hd1-{arm}" / filename

        def changed(path):
            data = read(path)
            if path == target:
                mutate(data)
            return data

        with patch.object(pair, "load", changed):
            with self.assertRaisesRegex(ValueError, reason):
                pair.check_arm(arm, self.identity)

    def test_attempt_and_job(self):
        self.reject(lambda d: d.update(GITHUB_JOB="client"), "stale")
        self.reject(lambda d: d.update(attempt="0"), "stale", filename="postures.json")
        self.reject(lambda d: d.update(seed=0), "stale", arm="control")

    def test_identity(self):
        self.reject(lambda d: d["motion"][2].update(id=0), "changed actor")
        self.reject(lambda d: d["rows"][1]["edc"].update(generation=-1), "changed actor",
                    filename="postures.json")

    def test_control_and_hd(self):
        self.reject(lambda d: d["settled"][0].update(detail="FAR"), "detail mismatch", "control")
        self.reject(lambda d: d["settled"][3].update(detail="NEAR"), "detail mismatch")
        self.reject(lambda d: d["motion"][0].update(texture="other"), "unexpected atlas")

    def test_motion(self):
        def hide_swap(data):
            next(row for row in data["motion"] if row["threshold"])["rendererSwap"] = False
        self.reject(hide_swap, "detail mismatch")
        self.reject(lambda d: d["motion"].__delitem__(slice(2, 4)), "gap in walking")
        self.reject(lambda d: d["originals"].pop(), "crossing originals")

    def test_short_turn(self):
        def stop_early(data):
            # Keep both crossings and the entire original serial sequence intact.
            for row in data["motion"]:
                if row["side"] == "EDC" and row["squared"] < 23**2:
                    eye, pos = row["camera"], row["actor"]
                    scale = 23 / math.dist(eye, pos)
                    row["actor"] = [a + (b-a)*scale for a, b in zip(eye, pos)]
                    row["squared"] = 23**2
        self.reject(stop_early, "missing shared turn")

    def test_postures_and_cleanup(self):
        def unchanged_body(data):
            stand, crouch = data["rows"]
            crouch["nato"]["bodyY"] = stand["nato"]["bodyY"]
        self.reject(unchanged_body, "body shift", filename="postures.json")
        self.reject(lambda d: d["rows"][1].update(natoSink=0), "posture mismatch", filename="postures.json")
        self.reject(lambda d: d["rows"][0]["nato"].update(camera=[0, 0, 0]), "bad camera",
                    filename="postures.json")
        self.reject(lambda d: d.update(retainedBeforeDisconnect=1), "missing reset")


if __name__ == "__main__":
    unittest.main()
