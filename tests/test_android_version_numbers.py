"""The version of the Android app is written in several places. A forgotten one stops the hosted checks only after an hour."""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
PLACES = (".github/workflows/android.yml", "scripts/android-hosted-workspace-qa.sh")
UPGRADE = "android/app/src/androidTest/java/com/goreecloud/ai/preview/WorkspaceUpgradeTest.java"


def read(name):
    return (ROOT / name).read_text(encoding="utf-8")


class AndroidVersionTest(unittest.TestCase):
    def test_every_place_names_the_same_version(self):
        gradle = read("android/app/build.gradle")
        code = re.search(r"\bversionCode (\d+)\b", gradle)[1]
        name = re.search(r"\bversionName ['\"]([^'\"]+)['\"]", gradle)[1]
        for place in PLACES:
            # Build 5 is the old version that the upgrade test starts from.
            found = {pair for pair in re.findall(r"versionCode='(\d+)' versionName='([^']+)'", read(place)) if pair[0] != "5"}
            self.assertEqual({(code, name)}, found, place)
        self.assertEqual({code}, set(re.findall(r"= target\((\d+)\)", read(UPGRADE))) - {"5"})


if __name__ == "__main__":
    unittest.main()
