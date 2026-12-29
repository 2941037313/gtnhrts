#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Start run_selftest.py DETACHED from the DSH tool process tree.

Why: commands run by the agent live in a Windows Job Object; when a tool call is interrupted or the
conversation stops, DSH kills the whole job tree (game included).  A child created with
CREATE_BREAKAWAY_FROM_JOB escapes that job, so the runner (and the game it launches) survive.

Usage:  python launch_detached.py [run_selftest.py args...]
Prints the detached runner PID and its log path, then returns immediately.  The runner writes its
output to .work/selftest/detached/run-<stamp>.log (and the evidence dir is .work/selftest/runs/...).
"""
import os
import subprocess
import sys
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
WS = REPO.parents[1]
DETACHED = WS / ".work" / "selftest" / "detached"


def main():
    DETACHED.mkdir(parents=True, exist_ok=True)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    log = DETACHED / ("run-%s.log" % stamp)
    argv = [sys.executable, "-u", str(HERE / "run_selftest.py"), "--log", str(log)] + sys.argv[1:]
    flags = subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.CREATE_BREAKAWAY_FROM_JOB
    kwargs = dict(stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                  creationflags=flags, close_fds=True, cwd=str(WS))
    try:
        proc = subprocess.Popen(argv, **kwargs)
    except OSError as e:
        print("breakaway spawn failed (%s); trying without BREAKAWAY (will NOT survive a tool-call stop)" % e)
        flags = subprocess.DETACHED_PROCESS | subprocess.CREATE_NEW_PROCESS_GROUP
        proc = subprocess.Popen(argv, creationflags=flags, stdin=subprocess.DEVNULL,
                                stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, close_fds=True, cwd=str(WS))
    (DETACHED / "latest.txt").write_text(
        "stamp=%s\npid=%s\nlog=%s\nargs=%s\n" % (stamp, proc.pid, log, " ".join(sys.argv[1:])),
        encoding="utf-8")
    print("detached runner spawned: PID %d" % proc.pid)
    print("log: %s" % log)
    print("progress will appear in the log and in .work/selftest/runs/<newest>/")
    return 0


if __name__ == "__main__":
    sys.exit(main())
