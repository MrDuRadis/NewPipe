# SPDX-License-Identifier: GPL-3.0-or-later
"""Validate the public probe verdict without an emulator or credentials."""
from pathlib import Path
import runpy
import unittest

verdict = runpy.run_path(str(Path(__file__).with_name("run-playback-probe.py")))["verdict"]


def report(mode="live", status="PASS", pos=121050, target=121000,
           audio="CONFIRMED", video="CONFIRMED"):
    return (f"INSTRUMENTATION_STATUS: sabrProbe={mode} {status} positionMs={pos} "
            f"targetMs={target} audio={audio} video={video}\r\n"
            "OK (1 test)\r\nINSTRUMENTATION_CODE: -1\r\n")


class ProbeTest(unittest.TestCase):
    def test_requires_both_explicit_confirmations(self):
        for state in ("PENDING", "UNSEEN", "INVALID"):
            for track in ("audio", "video"):
                output = report(**{track: state})
                self.assertIn("PROTECTION_UNCONFIRMED", verdict("live", output, 0))
        self.assertIn("ATTESTATION_REQUIRED", verdict("live", report(video="REQUIRED"), 0))

    def test_observed_refusal_survives_instrumentation_failure(self):
        output = report(status="ATTESTATION_REQUIRED", audio="PENDING", video="REQUIRED",
                        pos=55875)
        self.assertEqual("live ATTESTATION_REQUIRED positionMs=55875 targetMs=121000 "
                         "audio=PENDING video=REQUIRED", verdict("live", output, 1))

    def test_modes_duration_and_exit_status(self):
        for mode, target in (("offline", 4000), ("live", 90000), ("live", 121000)):
            good = report(mode, pos=target, target=target)
            self.assertTrue(verdict(mode, good, 0).startswith(mode + " PASS "))
            self.assertEqual("PROBE_INCOMPLETE", verdict(mode, good, 1))
            self.assertEqual("PROBE_INCOMPLETE", verdict(
                mode, report(mode, pos=target - 1, target=target), 0))
        self.assertEqual("PROBE_INVALID_TARGET", verdict("live", report(target=4000), 0))

    def test_rejects_malformed_duplicate_and_legacy_results(self):
        for output in (report() * 2, report(video="SENSITIVE_TEXT"),
                       report("offline"), report() + "INSTRUMENTATION_STATUS: sabrProbe=x",
                       "INSTRUMENTATION_STATUS: sabrProbe=live PASS positionMs=121000"):
            self.assertEqual("PROBE_MISSING_VERDICT", verdict("live", output, 0))


if __name__ == "__main__":
    unittest.main()
