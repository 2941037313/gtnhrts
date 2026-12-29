#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""RTS Foreman in-game self-test runner (2026-12-25).

Automates one full acceptance run WITHOUT PrismLauncher (Prism's network/OAuth path is flaky on this
machine) and WITHOUT the user touching the game:

  1. preflight: candidate jar, no game running, hot-deploy dir empty
  2. backup current mods/rtsforeman-0.0.3.jar, install the candidate jar
  3. back up the test save + config/rtsforeman, write the trigger file
  4. start the game directly (java + Prism NewLaunch stdin protocol) with -Drtsforeman.selftest=1
  5. wait for the in-game harness report (auto main menu -> auto enter save -> checks -> mc.shutdown)
  6. collect evidence under .work/selftest/runs/<runId>/
  7. by DEFAULT leave the game RUNNING in the world (user 2026-12-25: 不要随便退游戏 费劲); the save/ledger
     are only restored with --exit-game (or if the game already exited). FAIL -> try to restore the
     previous mods jar; PASS -> leave candidate installed (D2-A).

Never calls package.ps1, never changes VERSION, never pushes.  The access token is read from
Prism's accounts.json and only written to the game process' stdin; it is never printed or saved.
"""
import argparse
import hashlib
import json
import os
import re
import shutil
import socket
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
WS = REPO.parents[1]
PRISM = WS / "rts-foreman-handoff-0.0.3" / "game" / "PrismLauncher"
INSTANCE_NAME = "GT_New_Horizons_2.9.3_Java_17-26"
INSTANCE = PRISM / "instances" / INSTANCE_NAME
GAME = INSTANCE / ".minecraft"
MODS = GAME / "mods"
MOD_JAR = MODS / "rtsforeman-0.0.3.jar"
SAVES = GAME / "saves"
SELFTEST = WS / ".work" / "selftest"
RUNS = SELFTEST / "runs"
TEMPLATE = SELFTEST / "prism-launch-template.json"
TRIGGER = GAME / "rtsforeman-selftest.trigger"
REPORT = GAME / "rtsforeman-selftest-report.json"
HOT_CLASSES = WS / ".work" / "hot-deploy" / "hot" / "classes"
DEFAULT_SAVE = "新的世界 (1)"


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def port_open(port):
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=0.4):
            return True
    except OSError:
        return False


def copy_tree(src, dst, skip=()):
    src = Path(src)
    dst = Path(dst)
    if dst.exists():
        shutil.rmtree(dst)
    shutil.copytree(src, dst, ignore=shutil.ignore_patterns(*skip))


def tail(path, limit=4000):
    try:
        data = Path(path).read_bytes()
        return data[-limit:].decode("utf-8", "replace")
    except OSError:
        return ""


def main():
    ap = argparse.ArgumentParser(description="RTS Foreman in-game self-test runner")
    ap.add_argument("--jar", default=str(REPO / "build" / "libs" / "rtsforeman-0.0.3.jar"),
                    help="candidate jar (default: build/libs/rtsforeman-0.0.3.jar)")
    ap.add_argument("--save", default=DEFAULT_SAVE, help="test save folder to enter (default: 新的世界 (1))")
    ap.add_argument("--scenarios", default="boot,mouse", help="comma separated (default: boot,mouse)")
    ap.add_argument("--timeout", type=int, default=480, help="seconds to wait for the report (default 480)")
    ap.add_argument("--keep-open-on-fail", action="store_true")
    ap.add_argument("--exit-game", action="store_true",
                    help="after the report: end the self-test game and restore the save/ledger (default: LEAVE THE GAME RUNNING)")
    ap.add_argument("--restore-jar-on-pass", action="store_true",
                    help="restore the previous mods jar even when the run passes")
    ap.add_argument("--allow-running", action="store_true", help="(debug) ignore listening game ports")
    ap.add_argument("--log", default="", help="redirect stdout/stderr to this file (used by launch_detached.py)")
    args = ap.parse_args()
    if args.log:
        Path(args.log).parent.mkdir(parents=True, exist_ok=True)
        logf = open(args.log, "a", encoding="utf-8", buffering=1)
        sys.stdout = logf
        sys.stderr = logf

    jar_src = Path(args.jar).resolve()
    if not jar_src.is_file():
        print("ERROR: candidate jar not found:", jar_src)
        return 2
    save_dir = SAVES / args.save
    if not save_dir.is_dir():
        print("ERROR: save folder not found:", save_dir)
        return 2
    # --- preflight ---------------------------------------------------------------------------
    problems = []
    if not args.allow_running and (port_open(25575) or port_open(25576)):
        problems.append("a game is already listening on 25575/25576 (do not start a test while it runs)")
    hot_files = sum(1 for _ in HOT_CLASSES.rglob("*.class")) if HOT_CLASSES.is_dir() else 0
    if hot_files:
        problems.append("hot-deploy classes present (%d *.class under %s) - hot deploy must stay off" % (hot_files, HOT_CLASSES))
    if not TEMPLATE.is_file():
        problems.append("missing launch template: %s" % TEMPLATE)
    if problems:
        print("PREFLIGHT FAILED:")
        for p in problems:
            print("  -", p)
        return 2

    run_id = datetime.now().strftime("%Y%m%d-%H%M%S")
    run_dir = RUNS / run_id
    run_dir.mkdir(parents=True, exist_ok=True)
    started = time.time()
    meta = {
        "runId": run_id, "startedAt": datetime.now().isoformat(timespec="seconds"),
        "jar": str(jar_src), "jarSha256": sha256(jar_src),
        "save": args.save, "scenarios": [s.strip() for s in args.scenarios.split(",") if s.strip()],
        "prism": str(PRISM), "instance": str(INSTANCE),
    }
    print("run:", run_id)
    print("candidate jar:", jar_src.name, meta["jarSha256"][:16] + "...")

    # --- backup + install candidate jar -------------------------------------------------------
    prev_jar = run_dir / "prev-rtsforeman.jar"
    if MOD_JAR.is_file():
        shutil.copy2(MOD_JAR, prev_jar)
    shutil.copy2(jar_src, MOD_JAR)
    installed_sha = sha256(MOD_JAR)
    if installed_sha != meta["jarSha256"]:
        print("ERROR: installed jar sha mismatch")
        return 2

    # --- backup save + ledger config ---------------------------------------------------------
    world_before = run_dir / "world-before"
    copy_tree(save_dir, world_before, skip=("session.lock",))
    ledger_dir = GAME / "config" / "rtsforeman"
    ledger_before = run_dir / "config-rtsforeman-before"
    if ledger_dir.is_dir():
        copy_tree(ledger_dir, ledger_before)

    # --- trigger ----------------------------------------------------------------------------
    if TRIGGER.exists():
        TRIGGER.unlink()
    if REPORT.exists():
        REPORT.unlink()
    trigger = {
        "runId": run_id,
        "world": args.save,
        "scenarios": meta["scenarios"],
        "keepOpenOnFail": bool(args.keep_open_on_fail),
    }
    TRIGGER.write_text(json.dumps(trigger, ensure_ascii=False), encoding="utf-8")
    progress_path = GAME / "rtsforeman-selftest-progress.txt"
    if progress_path.exists():
        progress_path.unlink()

    # --- launch directly (bypassing PrismLauncher) --------------------------------------------
    tmpl = json.loads(TEMPLATE.read_text(encoding="utf-8-sig"))
    accounts = json.loads((PRISM / "accounts.json").read_text(encoding="utf-8"))["accounts"]
    acc = next(a for a in accounts if a.get("active"))
    username = acc["profile"]["name"]
    uid = acc["profile"]["id"]
    token = acc["ygg"]["token"]
    uuid = uid if "-" in uid else "%s-%s-%s-%s-%s" % (uid[0:8], uid[8:12], uid[12:16], uid[16:20], uid[20:32])
    cfg = (INSTANCE / "instance.cfg").read_text(encoding="utf-8-sig")
    m = re.search(r"(?m)^JavaPath=(.+)$", cfg)
    java_exe = Path(m.group(1).strip()).with_name("java.exe")
    jvm = []
    for a in tmpl["jvmArgs"]:
        if a == "-cp" and "-Drtsforeman.selftest=true" not in jvm:
            jvm.append("-Drtsforeman.selftest=true")
        jvm.append(a)
    jvm.append("org.prismlauncher.EntryPoint")

    game_args = [
        "--username", username,
        "--version", "1.7.10",
        "--gameDir", str(GAME),
        "--assetsDir", str(PRISM / "assets"),
        "--assetIndex", "1.7.10",
        "--uuid", uuid,
        "--accessToken", token,
        "--userProperties", "{}",
        "--userType", "mojang",
        "--tweakClass", "cpw.mods.fml.common.launcher.FMLTweaker",
        "--width", "1280",
        "--height", "720",
    ]
    lines = ["mainClass com.gtnewhorizons.retrofuturabootstrap.MainStartOnFirstThread"]
    lines += ["param " + a for a in game_args]
    lines += [
        "windowParams 1280x720",
        "traits feature:is_quick_play_multiplayer",
        "traits feature:is_quick_play_singleplayer",
        "launcher standard",
        "launch",
    ]
    # private TEMP for LWJGL native extraction; SDL_JOYSTICK_DIRECTINPUT=0 avoids a DirectInput
    # haptic-init failure of SDL in this non-interactive launch context.
    game_tmp = SELFTEST / "tmp"
    game_tmp.mkdir(parents=True, exist_ok=True)
    env = dict(os.environ)
    env.update({"TEMP": str(game_tmp), "TMP": str(game_tmp), "SDL_JOYSTICK_DIRECTINPUT": "0"})

    console_path = run_dir / "console.log"
    console_f = open(console_path, "wb")
    proc = subprocess.Popen(
        [str(java_exe)] + jvm,
        cwd=str(GAME), stdin=subprocess.PIPE, stdout=console_f, stderr=subprocess.STDOUT,
        env=env, creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0,
    )
    print("launched game PID", proc.pid, "(direct java, self-test mode)")
    try:
        proc.stdin.write(("\n".join(lines) + "\n").encode("utf-8"))
        proc.stdin.flush()
        proc.stdin.close()
    except Exception as e:
        print("stdin write error:", e)

    report = None
    deadline = time.time() + args.timeout
    last_note = 0
    seen_progress = 0
    while time.time() < deadline:
        if progress_path.is_file():
            try:
                txt = progress_path.read_text(encoding="utf-8", errors="replace")
                if len(txt) > seen_progress:
                    for ln in txt[seen_progress:].splitlines():
                        print("  [harness]", ln, flush=True)
                    seen_progress = len(txt)
            except OSError:
                pass
        if REPORT.is_file():
            time.sleep(2.5)  # let the harness flush and mc.shutdown start
            break
        if proc.poll() is not None:
            break
        el = int(time.time() - started)
        if el - last_note >= 20:
            last_note = el
            print("  ... waiting (%ds) fml=%d bytes" % (el, (GAME / "logs" / "fml-client-latest.log").stat().st_size
                                                           if (GAME / "logs" / "fml-client-latest.log").exists() else 0), flush=True)
        time.sleep(2)

    # read report before shutting down the process
    report_raw = ""
    if REPORT.is_file():
        report_raw = REPORT.read_text(encoding="utf-8", errors="replace")
        try:
            report = json.loads(report_raw)
        except Exception as e:
            report = None
            print("report parse error:", e)

    # --- game lifetime -------------------------------------------------------------------------
    # Default 2026-12-25: DO NOT quit the game after the run (user: 不要随便退游戏 费劲).
    # The client stays in the world, RTS view enabled after camera checks; user can keep playing.
    # --exit-game restores the old behaviour (end the process + restore save/ledger).
    exit_game = bool(args.exit_game)
    if exit_game:
        if proc.poll() is None:
            time.sleep(5)
        if proc.poll() is None:
            print("stopping game process (PID %d) [--exit-game]" % proc.pid)
            proc.terminate()
            try:
                proc.wait(timeout=12)
            except subprocess.TimeoutExpired:
                proc.kill()
    console_f.close()

    # --- collect evidence --------------------------------------------------------------------
    if REPORT.is_file():
        shutil.copy2(REPORT, run_dir / "report.json")
    fml = GAME / "logs" / "fml-client-latest.log"
    def safe_copy(src, dst):
        try:
            shutil.copy2(src, dst)
            return True
        except OSError as e:
            print("  (copy failed: %s -> %s: %s)" % (src, dst, e))
            return False
    if fml.is_file():
        safe_copy(fml, run_dir / "fml-client-latest.log")
    if progress_path.is_file():
        safe_copy(progress_path, run_dir / "progress.txt")
    shots_dir = run_dir / "screenshots"
    shots_dir.mkdir(exist_ok=True)
    for p in (GAME / "screenshots").glob("selftest-*-%s.png" % run_id):
        safe_copy(p, shots_dir / p.name)
    new_crashes = []
    cdir = GAME / "crash-reports"
    if cdir.is_dir():
        for p in cdir.glob("crash-*.txt"):
            if p.stat().st_mtime >= started - 2:
                new_crashes.append(p.name)
                safe_copy(p, run_dir / p.name)

    # --- restore world + ledger (only when the game is no longer holding the save) ------------
    game_alive = proc.poll() is None
    restore_world = exit_game or not game_alive
    if restore_world:
        try:
            if save_dir.exists():
                shutil.rmtree(save_dir)
            shutil.copytree(world_before, save_dir)
            if ledger_before.is_dir():
                copy_tree(ledger_before, ledger_dir)
            meta["worldRestored"] = True
        except Exception as e:
            meta["worldRestored"] = False
            meta["worldRestoreError"] = str(e)
    else:
        meta["worldRestored"] = False
        meta["worldRestoreNote"] = "game left running; save/ledger not restored (snapshot kept in world-before / config-rtsforeman-before)"

    # --- jar disposition ---------------------------------------------------------------------
    status = report.get("status") if isinstance(report, dict) else "FAIL"
    jar_disposition = ""
    if status == "PASS" and not args.restore_jar_on_pass:
        jar_disposition = "candidate left installed in mods"
    else:
        try:
            if prev_jar.is_file():
                shutil.copy2(prev_jar, MOD_JAR)
                jar_disposition = "previous jar restored in mods"
            else:
                jar_disposition = "WARNING: no previous jar to restore"
        except OSError as e:
            jar_disposition = "WARNING: could not restore previous jar (%s); candidate still in mods" % e
    meta["status"] = status
    meta["jarDisposition"] = jar_disposition
    meta["newCrashReports"] = new_crashes
    meta["elapsedSeconds"] = int(time.time() - started)
    meta["gameLeftRunning"] = (proc.poll() is None)
    meta["gamePid"] = proc.pid
    if TRIGGER.exists():
        try:
            TRIGGER.unlink()
        except OSError:
            pass
    meta["finishedAt"] = datetime.now().isoformat(timespec="seconds")
    (run_dir / "run.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf-8")

    # --- summary ----------------------------------------------------------------------------
    print("=" * 72)
    if isinstance(report, dict):
        print("SELFTEST %s  pass=%s fail=%s skip=%s warn=%s  (%.0fs)" % (
            report.get("status"), report.get("pass"), report.get("fail"), report.get("skip"), report.get("warn", 0), meta["elapsedSeconds"]))
        for r in report.get("results", []):
            print("  [%s] %-22s %s" % (r.get("status"), r.get("id"), r.get("detail", "")[:200]))
        for n in report.get("notes", []):
            print("  note:", n[:240])
    else:
        print("SELFTEST FAIL - no harness report was produced")
        crash_note = ("new crash reports: " + ", ".join(new_crashes)) if new_crashes else "no new crash reports"
        print("  ", crash_note)
        print("  --- fml tail ---")
        print(tail(fml, 2500))
        print("  --- console tail ---")
        print(tail(console_path, 1500))
    print("evidence:", run_dir)
    print("jar:", jar_disposition)
    if proc.poll() is None:
        view_on = isinstance(report, dict) and any(
            r.get("id") == "selftest.view" and r.get("status") == "PASS" for r in report.get("results", []))
        print("game: LEFT RUNNING (PID %d) - %s" % (proc.pid,
              "RTS view on (use /rtsforeman view off to exit view)" if view_on else "RTS view not confirmed"))
    else:
        print("game: exited (code %s)" % proc.returncode)
    print("=" * 72)
    return 0 if status == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
