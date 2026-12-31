"""Hosted fixtures for the deployment wrapper. Never start Gradle or a client."""

from contextlib import redirect_stdout
import io
import os
from pathlib import Path
import subprocess
import sys
from types import SimpleNamespace
import unittest
from unittest.mock import patch

import capacity_resources as wrapper

HOSTED = {"GITHUB_ACTIONS": "true", "RUNNER_ENVIRONMENT": "github-hosted", "RUNNER_OS": "Linux"}


class CapacityResourcesTest(unittest.TestCase):
    def test_report_and_status(self):
        usage = SimpleNamespace(ru_utime=3.5, ru_stime=1, ru_maxrss=3072)
        cases = (("standalone", None, 0, 0), ("mods", None, 1, 1),
                 ("mods", "control", -9, 137), ("mods", "nearest", 0, 0))
        for variant, arm, rc, expected in cases:
            env = dict(HOSTED)
            if arm:
                env["BA_CAPACITY_SEARCH"] = arm
            console = io.StringIO()
            with (self.subTest(variant=variant, arm=arm), patch.dict(os.environ, env, clear=True),
                  patch.object(sys, "argv", ["capacity_resources.py", variant]),
                  patch.object(subprocess, "run", return_value=SimpleNamespace(returncode=rc)) as run,
                  patch.object(wrapper.time, "monotonic", side_effect=[1, 7]),
                  patch.object(wrapper.resource, "getrusage", return_value=usage) as stats,
                  patch.object(Path, "is_dir", return_value=True),
                  patch.object(Path, "write_text", autospec=True) as save, redirect_stdout(console)):
                self.assertEqual(wrapper.main(), expected)
                run.assert_called_once_with(["bash", "main/hosted-capacity.sh", variant])
                stats.assert_called_once_with(wrapper.resource.RUSAGE_CHILDREN)
                line = (f"BA_CAPACITY_RESOURCE exit={rc} wallSec=6.000 userSec=3.500 "
                        "systemSec=1.000 maxChildRssKiB=3072\n")
                self.assertEqual(console.getvalue(), line)
                name = f"capacity-search-{arm}" if arm else f"capacity-{variant}"
                save.assert_called_once_with(Path("evidence", name, "resources.log"), line, encoding="utf-8")

    def test_reject_mixed_or_unknown_arms(self):
        for variant, arm in (("standalone", "nearest"), ("mods", ""), ("mods", "../control")):
            with (self.subTest(variant=variant, arm=arm),
                  patch.dict(os.environ, dict(HOSTED, BA_CAPACITY_SEARCH=arm), clear=True),
                  patch.object(sys, "argv", ["capacity_resources.py", variant]),
                  patch.object(subprocess, "run") as run):
                with self.assertRaises(SystemExit):
                    wrapper.main()
                run.assert_not_called()


if __name__ == "__main__":
    unittest.main()
