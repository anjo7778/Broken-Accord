"""Negative fixtures for the hosted companion build. No gameplay claims."""
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from trauma_build import CASES, PACKAGE, check_jars, check_tests, hosted


class CompanionBuild(unittest.TestCase):
    def setUp(self):
        temp = TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)

    def test_missing_or_skipped_control(self):
        cases = [f'<testcase classname="org.brokenaccord.trauma.ImpactBudgetTest" name="{m}()"/>'
                 for m in sorted(CASES)]
        path = self.root / "TEST-budget.xml"
        for issue in ("none", "duplicate", "skipped"):
            rows = cases.copy()
            if issue == "duplicate":
                rows[0] = rows[1]
            if issue == "skipped":
                rows[0] = rows[0].replace("/>", "><skipped/></testcase>")
            path.write_text(f'<testsuite tests="{len(rows)}" skipped="0" errors="0" failures="0">'
                            + "".join(rows) + "</testsuite>")
            if issue == "none":
                self.assertEqual(check_tests(self.root), sorted(CASES))
            else:
                with self.assertRaises(ValueError):
                    check_tests(self.root)

    def test_companion_isolation(self):
        main, optional = self.root / "main.jar", self.root / "optional.jar"
        metadata = '[[mods]]\nmodId="brokenaccord_trauma"\n'
        for dep in ("brokenaccord", "neoforge", "minecraft"):
            metadata += f'[[dependencies.brokenaccord_trauma]]\nmodId="{dep}"\ntype="required"\n'
        for extra in ("", "org/brokenaccord/Battle.class", "META-INF/jarjar/other.jar", "leak-to-main"):
            with ZipFile(main, "w") as ordinary:
                ordinary.writestr("org/brokenaccord/BattleEffects.class", b"fixture")
                if extra == "leak-to-main":
                    ordinary.writestr(PACKAGE + "Trauma.class", b"fixture")
            with ZipFile(optional, "w") as companion:
                companion.writestr("META-INF/neoforge.mods.toml", metadata)
                for name in ("Trauma", "Spray", "Spray$Drop", "TraumaConfig", "TraumaTrace", "ImpactBudget"):
                    companion.writestr(PACKAGE + name + ".class", b"fixture")
                if extra and extra != "leak-to-main":
                    companion.writestr(extra, b"fixture")
            if not extra:
                self.assertEqual(set(check_jars(main, optional)), {main.name, optional.name})
            else:
                with self.assertRaises(ValueError):
                    check_jars(main, optional)


if __name__ == "__main__":
    hosted()
    unittest.main()
