import importlib.util
import os
from pathlib import Path
import select
import signal
import subprocess
import sys
import unittest


SCRIPT = Path(__file__).resolve().parents[1] / "scripts" / "graphics-measure.py"
spec = importlib.util.spec_from_file_location("graphics_measure", SCRIPT)
graphics_measure = importlib.util.module_from_spec(spec)
spec.loader.exec_module(graphics_measure)


class MeasurementTerminationTest(unittest.TestCase):
    def test_kills_descendant_when_leader_exits_on_sigterm(self):
        grandchild = (
            "import signal, time; "
            "signal.signal(signal.SIGTERM, signal.SIG_IGN); "
            "print('ready', flush=True); "
            "time.sleep(30)"
        )
        leader = (
            "import subprocess, sys, time; "
            f"subprocess.Popen([sys.executable, '-c', {grandchild!r}]); "
            "time.sleep(30)"
        )
        child = subprocess.Popen(
            [sys.executable, "-c", leader], stdout=subprocess.PIPE,
            start_new_session=True, text=True
        )
        cleaned = False
        try:
            self.assertEqual(child.stdout.readline().strip(), "ready")
            graphics_measure.terminate_process_group(child, grace_seconds=0.2)
            self.assertEqual(child.returncode, -signal.SIGTERM)
            # The descendant inherited stdout: EOF proves no descendant still
            # holds the pipe open after the group cleanup.
            ready, _, _ = select.select([child.stdout], [], [], 2)
            self.assertTrue(ready, "descendant survived and kept stdout open")
            self.assertEqual(os.read(child.stdout.fileno(), 1), b"")
            cleaned = True
        finally:
            if not cleaned:
                try:
                    os.killpg(child.pid, signal.SIGKILL)
                except (ProcessLookupError, PermissionError):
                    pass
            child.wait(timeout=2)
            child.stdout.close()

    def test_escalates_when_child_ignores_sigterm(self):
        code = (
            "import signal, time; "
            "signal.signal(signal.SIGTERM, signal.SIG_IGN); "
            "print('ready', flush=True); "
            "time.sleep(30)"
        )
        child = subprocess.Popen(
            [sys.executable, "-c", code], stdout=subprocess.PIPE, start_new_session=True, text=True
        )
        try:
            self.assertEqual(child.stdout.readline().strip(), "ready")
            graphics_measure.terminate_process_group(child, grace_seconds=0.2)
            self.assertEqual(child.returncode, -signal.SIGKILL)
        finally:
            if child.poll() is None:
                child.kill()
                child.wait(timeout=2)
            child.stdout.close()

    def test_already_exited_process_is_safe(self):
        child = subprocess.Popen([sys.executable, "-c", "pass"], start_new_session=True)
        child.wait(timeout=2)
        graphics_measure.terminate_process_group(child, grace_seconds=0.2)
        self.assertEqual(child.returncode, 0)


if __name__ == "__main__":
    unittest.main()
