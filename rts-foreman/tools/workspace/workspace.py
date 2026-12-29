"""One-shot launcher for the current RTS Foreman integrated test world."""
from pathlib import Path
import argparse
import subprocess
import sys
import tempfile
import zipfile

TOOLS = Path(__file__).resolve().parent
MOD = TOOLS.parents[1]
WORK = MOD.parents[1] / ".work"
ROOT = WORK / "work-area" / "world-3"
BIN = MOD.parent / "game/PrismLauncher/java/java-runtime-epsilon/bin"


def run(action):
    # Use the known local RTS endpoint to locate the self-test JVM, never a hardcoded PID.
    result = subprocess.check_output([
        "powershell.exe", "-NoProfile", "-Command",
        "(Get-NetTCPConnection -LocalAddress 127.0.0.1 -LocalPort 25575 -State Listen "
        "-ErrorAction Stop).OwningProcess"
    ], text=True, timeout=25).strip()
    if not result.isdecimal():
        raise RuntimeError("没有找到唯一的本地 Foreman 游戏进程")
    runs = ROOT / "runs"
    runs.mkdir(parents=True, exist_ok=True)
    d = Path(tempfile.mkdtemp(prefix=action + "-", dir=runs))
    (d / "command").write_text(action, encoding="utf-8")
    subprocess.run([BIN / "javac.exe", "--release", "17", "-encoding", "UTF-8",
                    "-d", d, TOOLS / "AreaAgent.java"], check=True)
    with zipfile.ZipFile(d / "agent.jar", "w") as agent:
        agent.writestr("META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\nAgent-Class: AreaAgent\r\n\r\n")
        agent.write(d / "AreaAgent.class", "AreaAgent.class")
    source = MOD / "build/libs/rtsforeman-0.0.3.jar"
    runtime = ROOT / "snapshot.jar"
    if source.is_file():
        with zipfile.ZipFile(source) as compiled:
            classes = [n for n in compiled.namelist()
                       if n.startswith("com/rtsforeman/tools/WorkAreaSnapshot")
                       and n.endswith(".class")]
            if classes:
                with zipfile.ZipFile(d / "new.jar", "w") as helper:
                    for name in classes:
                        helper.writestr(name, compiled.read(name))
                (d / "new.jar").replace(runtime)
    if not runtime.is_file():
        raise RuntimeError("未找到工作区工具，请先构建 reobfJar")
    (d / "snapshot.jar").write_bytes(runtime.read_bytes())
    subprocess.run([BIN / "java.exe", "--add-modules", "jdk.attach",
                    "-cp", d, "AreaAgent", result, d], check=True)
    if (d / "error.txt").exists():
        raise RuntimeError((d / "error.txt").read_text(encoding="utf-8"))
    print((d / "result.txt").read_text(encoding="utf-8"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("save", "restore", "undo", "initial"))
    try:
        run(parser.parse_args().action)
    except Exception as exc:
        print("工作区操作未完成，请先核对现场和备份。", exc, file=sys.stderr)
        sys.exit(1)
