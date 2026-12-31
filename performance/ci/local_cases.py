"""Hosted-only paired trace tests, using the existing complete spectator fixture."""
import json


class LocalCases:
    def test_local_pair(self):
        plain, fast = self.root / "control", self.root / "nearest"
        plain.mkdir()
        fast.mkdir()
        script = "compare-spectators.py"
        direct = dict(mode="control", searches=0, boundPasses=0, boundSearches=0,
                      warmupBindings=0, warmupSetupNanos=0, bindings=0,
                      rosterEntries=0, distances=0, predicates=0,
                      blockedNearest=0, selected=0, resizes=0, localDistances=9300, localPredicates=3540,
                      localSearchNanos=12_000_000, localSetupNanos=0, serverAllocatedBytes=45678)
        indexed = dict(mode="nearest", searches=600, boundPasses=215, boundSearches=600,
                       warmupBindings=1, warmupSetupNanos=963210, bindings=0,
                       rosterEntries=9400, distances=4750, predicates=715,
                       blockedNearest=126, selected=500, resizes=0, localDistances=0, localPredicates=0,
                       localSearchNanos=6_000_000, localSetupNanos=1_200_000)
        self.write_activity(plain, local=direct)
        self.write_activity(fast, local=indexed)
        result = json.loads(self.invoke(script, "--local-pair", plain, fast))
        measures = result["fallbackWork"]
        self.assertEqual(measures["nearest"]["skippedAlliedDistances"], 4650)
        self.assertEqual(measures["control"]["distancesPerSearch"], 15.5)
        self.assertEqual(measures["nearest"]["microsPerSearchIncludingSetup"], 12)
        self.assertEqual(measures["nearestMinusControl"]["microsPerSearchIncludingSetup"], -8)
        self.assertNotIn("serverAllocatedBytes", measures["nearestMinusControl"])
        self.invoke(script, "--local-pair", fast, plain, failure="matched targeting activity")
        self.invoke(script, "--activity-pair", plain, fast, failure="Activity pair requires")
        for folder, name, cases in (
                (fast, "nearest", [(dict(searches=599), "coverage"), (dict(selected=499), "coverage"),
                                   (dict(boundPasses=0), "coverage"), (dict(boundSearches=599), "coverage"),
                                   (dict(warmupBindings=2), "coverage"), (dict(bindings=1), "coverage"),
                                   (dict(rosterEntries=4700), "coverage"), (dict(localDistances=1), "coverage"),
                                   (dict(predicates=4900), "coverage"), (dict(blockedNearest=601), "coverage"),
                                   (dict(resizes=False), "Invalid local"), (dict(localSetupNanos=0), "Invalid local")]),
                (plain, "control", [(dict(searches=1), "original loop"), (dict(localDistances=9700), "original loop"),
                                    (dict(localPredicates=0), "original loop"),
                                    (dict(serverAllocatedBytes=-1), "Invalid local")])):
            trace = folder / "trace.log"
            original = trace.read_text(encoding="utf-8")
            lines = original.splitlines()
            index, = [i for i, line in enumerate(lines) if line.startswith("BA_PROFILE_RESULT ")]
            for change, cause in cases:
                with self.subTest(name=name, change=change):
                    row = result[name]
                    changed = row | dict(localSearch=row["localSearch"] | change)
                    lines[index] = "BA_PROFILE_RESULT " + json.dumps(changed)
                    trace.write_text("\n".join(lines) + "\n", encoding="utf-8")
                    self.invoke(script, "--local-pair", plain, fast, failure=cause)
            trace.write_text(original, encoding="utf-8")
        self.write_activity(fast, local=indexed, particles="MINIMAL")
        self.invoke(script, "--local-pair", plain, fast, failure="different particles")
