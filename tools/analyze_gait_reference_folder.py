#!/usr/bin/env python3
"""Summarize motion in every gait/gesture reference clip.

This creates dense optical-flow features for later retargeting review.
It does NOT synthesize a new walk cycle or transfer another person's identity.
"""
from __future__ import annotations

import json
from pathlib import Path

import cv2
import numpy as np

INPUT = Path("motion_refs/videos")
OUTPUT = Path("motion_refs/analysis")
GRID = (12, 20)
PREVIEW = (180, 320)


def analyze(path: Path) -> dict:
    cap = cv2.VideoCapture(str(path))
    if not cap.isOpened():
        raise RuntimeError(f"Cannot open {path}")
    fps = float(cap.get(cv2.CAP_PROP_FPS) or 8.0)
    count = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    width = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
    height = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    ok, frame = cap.read()
    if not ok:
        raise RuntimeError(f"Cannot read first frame: {path}")
    previous = cv2.cvtColor(cv2.resize(frame, PREVIEW), cv2.COLOR_BGR2GRAY)
    flows = []
    while True:
        ok, frame = cap.read()
        if not ok:
            break
        gray = cv2.cvtColor(cv2.resize(frame, PREVIEW), cv2.COLOR_BGR2GRAY)
        flow = cv2.calcOpticalFlowFarneback(
            previous, gray, None, 0.5, 3, 15, 3, 5, 1.2, 0
        )
        flows.append(cv2.resize(flow, GRID, interpolation=cv2.INTER_AREA).astype(np.float16))
        previous = gray
    cap.release()
    data = np.stack(flows) if flows else np.zeros((0, GRID[1], GRID[0], 2), np.float16)
    OUTPUT.mkdir(parents=True, exist_ok=True)
    np.savez_compressed(OUTPUT / f"{path.stem}_flow.npz", flow=data, fps=np.float32(fps))
    magnitude = np.linalg.norm(data.astype(np.float32), axis=-1) if len(data) else np.zeros((0, GRID[1], GRID[0]))
    per_second = []
    step = max(1, round(fps))
    for start in range(0, len(magnitude), step):
        part = magnitude[start:start + step]
        per_second.append({
            "start_s": round(start / fps, 3),
            "end_s": round(min(start + len(part), len(magnitude)) / fps, 3),
            "mean_flow": round(float(part.mean()), 4),
            "p95_flow": round(float(np.percentile(part, 95)), 4)
        })
    return {
        "file": path.name,
        "resolution": f"{width}x{height}",
        "fps": round(fps, 3),
        "frames": count,
        "duration_s": round(count / fps, 3),
        "flow_frames": len(data),
        "flow_grid": f"{GRID[0]}x{GRID[1]}",
        "per_second": per_second
    }


def main() -> None:
    clips = sorted(INPUT.glob("*.mp4"))
    if len(clips) != 8:
        raise SystemExit(f"Expected 8 motion references in {INPUT}, found {len(clips)}")
    reports = [analyze(path) for path in clips]
    report = {
        "purpose": "dense optical-flow reference analysis",
        "identity_source": "14 original heroine videos",
        "references": reports,
        "status": {
            "dense_flow": True,
            "pose_keypoints": False,
            "motion_retargeting": False,
            "reference_person_playback": False
        },
        "note": "Flow is movement evidence only; it is not a retargeted animation."
    }
    OUTPUT.mkdir(parents=True, exist_ok=True)
    (OUTPUT / "gait_analysis.json").write_text(
        json.dumps(report, ensure_ascii=False, indent=2) + "\n",
        encoding="utf-8"
    )
    print(f"Analyzed {len(clips)} gait/gesture reference clips -> {OUTPUT}")


if __name__ == "__main__":
    main()
