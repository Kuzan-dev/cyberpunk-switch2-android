#!/usr/bin/env python3
"""Automated Cyberpunk 2077 (Switch 2 -> Android) benchmark & visual-check harness.

Drives the game over ADB (USB or Wi-Fi) using DM_CTL (ctl.txt):
- Optionally installs an APK, writes env.txt, relaunches the game, and loads the latest save (Continue).
- Measures steady-state FPS, GPU ms, recording ms, pace-cost breakdown, and top GPU passes (DM_VK_GPUPROF).
- Runs a repeatable driving + camera-pan sequence (ZR + RRight/RLeft) and captures before/after screenshots.
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time
from pathlib import Path

PKG = "dev.nxnative.android.cp77"
NUP = "/sdcard/SW2/Cyberpunk 2077 Ultimate Edition [0400DDB020648000].nup"
APP_FILES = f"/sdcard/Android/data/{PKG}/files"
CTL = f"{APP_FILES}/ctl.txt"
ENV_FILE = f"{APP_FILES}/env.txt"


def adb(serial, *args, check=True, capture=True):
    cmd = ["adb"]
    if serial:
        cmd += ["-s", serial]
    cmd += list(args)
    r = subprocess.run(cmd, text=True, capture_output=capture)
    if check and r.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed ({r.returncode}): {r.stderr}")
    return r.stdout if capture else ""


def detect_serial(user_serial):
    if user_serial:
        return user_serial
    out = adb(None, "devices")
    devs = [l.split()[0] for l in out.splitlines()[1:] if "\tdevice" in l]
    if not devs:
        raise RuntimeError("No ADB device connected")
    return devs[0]


def ctl_send(serial, *lines):
    payload = "".join(f"{l}\n" for l in lines)
    adb(serial, "shell", f"printf '{payload}' >> {CTL}")


def get_stats(serial, wait_s=1.2):
    adb(serial, "logcat", "-c")
    ctl_send(serial, "stats")
    time.sleep(wait_s)
    log = adb(serial, "logcat", "-d", "-s", "nxnative:*")
    m = None
    for line in log.splitlines():
        if "ctl: stats at frame" in line:
            m = line
    if not m:
        return None
    res = {"raw": m}
    patterns = {
        "frame": r"frame (\d+)",
        "fps": r"last 60 frames: ([\d.]+) fps",
        "frame_ms": r"([\d.]+) ms a frame",
        "draws": r"per frame (\d+) draws",
        "skipped_draws": r"\((\d+) skipped\)",
        "dispatches": r"(\d+) dispatches",
        "passes": r"(\d+) render passes",
        "barriers": r"(\d+) full barriers",
        "recording_ms": r"recording ([\d.]+) ms",
        "gpu_ms": r"GPU ([\d.]+) ms",
    }
    for k, pat in patterns.items():
        g = re.search(pat, m)
        if g:
            val = g.group(1)
            res[k] = float(val) if "." in val else int(val)
    return res


def get_pace_cost(serial):
    log = adb(serial, "logcat", "-d", "-s", "nxnative:*")
    line = None
    for l in log.splitlines():
        if "pace cost up to frame" in l:
            line = l
    if not line:
        return None
    res = {"raw": line}
    for k, pat in {
        "recording_ms": r"recording ([\d.]+) ms",
        "draws_ms": r"draws ([\d.]+)",
        "tex_prepare_ms": r"texture prepare ([\d.]+)",
        "sub_start_ms": r"submission start ([\d.]+)",
        "slot_gpu_wait_ms": r"command buffer slot's GPU work ([\d.]+)",
        "commit_ms": r"commit ([\d.]+)",
        "other_ms": r"other records ([\d.]+)",
        "replay_cpu_ms": r"replay thread on a core ([\d.]+) ms",
        "encoder_cpu_ms": r"encoder on a core ([\d.]+) ms",
    }.items():
        g = re.search(pat, line)
        if g:
            res[k] = float(g.group(1))
    return res


def get_gpu_prof(serial):
    adb(serial, "logcat", "-c")
    ctl_send(serial, "env DM_VK_GPUPROF=1")
    time.sleep(2.5)
    ctl_send(serial, "env DM_VK_GPUPROF=0")
    time.sleep(0.8)
    log = adb(serial, "logcat", "-d", "-s", "nxnative:*")
    frames = []
    cur = None
    for line in log.splitlines():
        if "gpu prof: frame " in line:
            if cur:
                frames.append(cur)
            cur = {"header": line.split("gpu prof: ", 1)[1], "steps": []}
        elif cur and "gpu prof:  #" in line:
            cur["steps"].append(line.split("gpu prof:  ", 1)[1])
        elif cur and "gpu prof: steps with mesh" in line:
            cur["compute"] = line.split("gpu prof: ", 1)[1]
    if cur:
        frames.append(cur)
    return frames[-1] if frames else None


def screencap(serial, out_path):
    adb(serial, "shell", "screencap -p /sdcard/cp77_bench.png")
    adb(serial, "pull", "/sdcard/cp77_bench.png", str(out_path))


def wait_for_gameplay(serial, timeout_s=150):
    """Press through splash/title (+ to continue) and main menu (A on Continue) until draws > 800."""
    t0 = time.time()
    step = 0
    print("[bench] waiting for title / menu to render...")
    while time.time() - t0 < timeout_s:
        st = get_stats(serial, wait_s=1.0)
        if st and st.get("draws", 0) > 800:
            print(f"[bench] gameplay detected! frame={st['frame']} draws={st['draws']} fps={st.get('fps')} — dismissing loading screen with B")
            time.sleep(5.0)
            ctl_send(serial, "B~0.3")
            time.sleep(3.0)
            ctl_send(serial, "B~0.3")
            time.sleep(2.0)
            return True
        if st and st.get("frame", 0) > 60:
            # Alternate Plus (title screen "OPRIME + PARA CONTINUAR") and A (main menu "CONTINUAR")
            btn = "Plus~0.2" if (step % 2 == 0) else "A~0.2"
            ctl_send(serial, btn)
            step += 1
            time.sleep(3.0)
        else:
            time.sleep(2.0)
    return False


def drive_sequence(serial):
    print("[bench] running driving + camera pan sequence...")
    steps = [
        ("ZR~2.0", 2.4),
        ("ZR+RRight~1.2", 1.5),
        ("ZR+RLeft~1.2", 1.5),
        ("ZL~0.8", 1.2),
    ]
    for cmd, pause in steps:
        ctl_send(serial, cmd)
        time.sleep(pause)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--serial", default=None)
    ap.add_argument("--apk", default=None, help="APK to install before launch")
    ap.add_argument("--env", action="append", default=[], help="KEY=VAL lines for env.txt")
    ap.add_argument("--no-relaunch", action="store_true", help="Benchmark currently running game")
    ap.add_argument("--no-drive", action="store_true", help="Skip driving sequence")
    ap.add_argument("--tag", default="run", help="Label for output artifacts")
    ap.add_argument("--outdir", default="/home/cristian/.gemini/antigravity-cli/brain/3ccd56b0-7708-49e2-9bda-b749f25e085a/scratch/bench")
    args = ap.parse_args()

    serial = detect_serial(args.serial)
    out_dir = Path(args.outdir) / args.tag
    out_dir.mkdir(parents=True, exist_ok=True)
    print(f"[bench] device={serial} tag={args.tag} out={out_dir}")

    if args.apk:
        print(f"[bench] installing {args.apk}...")
        adb(serial, "install", "-r", args.apk, capture=False)

    if not args.no_relaunch:
        env_text = "".join(f"{e}\n" for e in args.env)
        adb(serial, "shell", f"printf '{env_text}' > {ENV_FILE}")
        adb(serial, "shell", "am", "force-stop", PKG)
        time.sleep(1.5)
        adb(serial, "logcat", "-c")
        adb(
            serial, "shell", "am", "start",
            "-n", f"{PKG}/dev.nxnative.android.MainActivity",
            "--es", "game", f'"{NUP}"',
            "--ez", "run", "true",
        )
        if not wait_for_gameplay(serial):
            print("[bench] ERROR: timed out waiting for gameplay", file=sys.stderr)
            sys.exit(1)
        time.sleep(5.0)
    elif args.env:
        # Apply live via ctl.txt
        ctl_send(serial, *[f"env {e}" for e in args.env])
        time.sleep(5.0)

    # Static measurement
    adb(serial, "logcat", "-c")
    time.sleep(6.0)
    static_stats = get_stats(serial)
    static_pace = get_pace_cost(serial)
    screencap(serial, out_dir / "static.png")

    drive_stats = None
    drive_pace = None
    if not args.no_drive:
        adb(serial, "logcat", "-c")
        drive_sequence(serial)
        drive_stats = get_stats(serial)
        drive_pace = get_pace_cost(serial)
        screencap(serial, out_dir / "drive.png")

    gpu_prof = get_gpu_prof(serial)

    report = {
        "tag": args.tag,
        "env": args.env,
        "static_stats": static_stats,
        "static_pace": static_pace,
        "drive_stats": drive_stats,
        "drive_pace": drive_pace,
        "gpu_prof": gpu_prof,
    }
    (out_dir / "report.json").write_text(json.dumps(report, indent=2))

    print("\n=== BENCHMARK SUMMARY ===")
    if static_stats:
        print(f"Static : {static_stats.get('fps')} fps | frame {static_stats.get('frame_ms')} ms | rec {static_stats.get('recording_ms')} ms | GPU {static_stats.get('gpu_ms')} ms | draws {static_stats.get('draws')}")
    if static_pace:
        print(f"  Pace : draws={static_pace.get('draws_ms')} tex_prep={static_pace.get('tex_prepare_ms')} sub_start={static_pace.get('sub_start_ms')} commit={static_pace.get('commit_ms')} replay_cpu={static_pace.get('replay_cpu_ms')}")
    if drive_stats:
        print(f"Driving: {drive_stats.get('fps')} fps | frame {drive_stats.get('frame_ms')} ms | rec {drive_stats.get('recording_ms')} ms | GPU {drive_stats.get('gpu_ms')} ms | draws {drive_stats.get('draws')}")
    if gpu_prof:
        print(f"GPUProf: {gpu_prof['header']}")
        for s in gpu_prof["steps"][:8]:
            print(f"  {s}")


if __name__ == "__main__":
    main()
