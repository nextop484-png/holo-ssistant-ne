import cv2, json
import numpy as np
from pathlib import Path

SOURCES = [("10930.mp4", 25), ("11052.mp4", 24)]
OUT = Path("build/gait-reference")
OUT.mkdir(parents=True, exist_ok=True)
reports = []
for filename, expected_fps in SOURCES:
    cap = cv2.VideoCapture(filename)
    if not cap.isOpened():
        raise RuntimeError(f"Cannot open {filename}")
    fps = cap.get(cv2.CAP_PROP_FPS) or expected_fps
    count = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
    width = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
    height = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
    ok, frame = cap.read()
    if not ok:
        raise RuntimeError(f"Cannot read {filename}")
    prev = cv2.cvtColor(cv2.resize(frame, (180, 320)), cv2.COLOR_BGR2GRAY)
    flows = []
    while True:
        ok, frame = cap.read()
        if not ok:
            break
        gray = cv2.cvtColor(cv2.resize(frame, (180, 320)), cv2.COLOR_BGR2GRAY)
        flow = cv2.calcOpticalFlowFarneback(prev, gray, None, .5, 3, 15, 3, 5, 1.2, 0)
        flows.append(cv2.resize(flow, (12, 20), interpolation=cv2.INTER_AREA).astype(np.float16))
        prev = gray
    cap.release()
    arr = np.stack(flows) if flows else np.zeros((0, 20, 12, 2), np.float16)
    np.savez_compressed(OUT / (Path(filename).stem + "_flow.npz"), flow=arr, fps=np.float32(fps))
    mag = np.linalg.norm(arr.astype(np.float32), axis=-1) if len(arr) else np.zeros((0, 20, 12))
    per_second = []
    step = max(1, round(fps))
    for start in range(0, len(mag), step):
        part = mag[start:start + step]
        per_second.append({
            "start_s": round(start / fps, 3),
            "end_s": round(min(start + len(part), len(mag)) / fps, 3),
            "mean_flow": round(float(part.mean()), 4),
            "p95_flow": round(float(np.percentile(part, 95)), 4)
        })
    reports.append({
        "file": filename, "resolution": f"{width}x{height}", "fps": fps,
        "frames": count, "duration_s": round(count / fps, 4),
        "flow_grid": "12x20", "flow_frames": len(arr), "per_second": per_second,
        "note": "Dense optical flow only; not pose keypoints or a retargeted animation."
    })

report = {
    "purpose": "gait reference only",
    "identity_source": "14 original Holo Assistant source videos",
    "preserve": ["face", "hair", "body identity", "proportions", "clothing", "silhouette"],
    "never_transfer_from_gait_refs": ["face", "hair", "body", "clothing", "background", "camera", "audio"],
    "references": reports,
    "status": {"dense_flow": True, "pose_keypoints": False, "retargeted_animation": False, "alpha_render": False}
}
(OUT / "gait_analysis.json").write_text(json.dumps(report, ensure_ascii=False, indent=2))
print(json.dumps(report, ensure_ascii=False, indent=2))
