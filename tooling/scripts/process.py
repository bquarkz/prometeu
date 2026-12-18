"""Run and track an owned subprocess group."""

import os
import signal
import subprocess
import time

from configuration import Failure


def run_step(record, name, log, cwd, env, extra, timeout, processes, save):
    started = time.monotonic()
    process = None
    try:
        with log.open("wb") as stream:
            process = subprocess.Popen(
                record["argv"],
                cwd=cwd,
                env=dict(env, **(extra or {})),
                stdout=stream,
                stderr=subprocess.STDOUT,
                start_new_session=True,
            )
            processes.add(process)
            exit_code = process.wait(timeout=timeout)
        record["exitCode"] = exit_code
        if exit_code != 0:
            raise Failure(f"{name} exited {exit_code}; see {log}")
        record["status"] = "PASSED"
    except BaseException as error:
        record["status"] = "FAILED"
        record["error"] = "timeout" if isinstance(error, subprocess.TimeoutExpired) else str(error)
        raise
    finally:
        # Only this command's owned process group; never kill by executable name.
        if process is not None:
            try:
                os.killpg(process.pid, signal.SIGTERM)
                try:
                    process.wait(timeout=3)
                except subprocess.TimeoutExpired:
                    pass
                try:
                    os.killpg(process.pid, signal.SIGKILL)
                except ProcessLookupError:
                    pass
            except ProcessLookupError:
                pass
            process.wait()
        processes.discard(process)
        record["seconds"] = round(time.monotonic() - started, 3)
        save()
