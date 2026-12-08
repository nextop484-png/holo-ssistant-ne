#!/usr/bin/env python3
"""Prepare exactly 14 source videos as silent VP9 WebM clips with alpha.

Input: source_videos/ (14 videos, natural filename order)
Output: app/src/main/assets/holo/transparent/holo_01.webm ... holo_14.webm
Also writes contact_sheet.jpg and motion_report.csv for manual walk-cycle review.

Requires ffmpeg, ffprobe, rembg[cpu], opencv-python-headless and Pillow.
"""
from __future__ import annotations

import argparse
import csv
import json
import re
import shutil
import subprocess
import sys
from pathlib import Path

import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from rembg import new_session, remove

VIDEO_EXTS = {".mp4", ".mov", ".mkv", ".webm", ".avi", ".m4v"}
WIDTH, HEIGHT = 720, 1280


def natural_key(path: Path):
    return [int(part) if part.isdigit() else part.lower()
            for part in re.split(r"(\d+)", path.name)]


def run_json(args: list[str]) -> dict:
    result = subprocess.run(args, check=True, capture_output=True, text=True)
    return json.loads(result.stdout)


def probe(path: Path) -> tuple[float, float, int, int]:
    info = run_json([
        "ffprobe", "-v", "error", "-select_streams", "v:0",
        "-show_entries", "stream=width,height,avg_frame_rate",
        "-show_entries", "format=duration", "-of", "json", str(path)
    ])
    stream = info["streams"][0]
    num, den = stream["avg_frame_rate"].split("/")
    fps = float(num) / max(float(den), 1.0)
    return float(info["format"]["duration"]), fps, int(stream["width"]), int(stream["height"])


def fit_rgba(image: Image.Image) -> Image.Image:
    image = image.convert("RGBA")
    image.thumbnail((WIDTH, HEIGHT), Image.Resampling.LANCZOS)
    canvas = Image.new("RGBA", (WIDTH, HEIGHT), (0, 0, 0, 0))
    canvas.alpha_composite(image, ((WIDTH - image.width) // 2, (HEIGHT - image.height) // 2))
    return canvas


def make_contact_sheet(samples: list[tuple[str, list[Image.Image]]], target: Path):
    cell_w, cell_h, label_h = 180, 320, 34
    cols = 7
    rows = len(samples)
    sheet = Image.new("RGB", (cols * cell_w, rows * (cell_h + label_h)), "#171717")
    draw = ImageDraw.Draw(sheet)
    for row, (name, frames) in enumerate(samples):
        for col, frame in enumerate(frames[:cols]):
            thumb = frame.copy()
            thumb.thumbnail((cell_w, cell_h), Image.Resampling.LANCZOS)
            x = col * cell_w
            y = row * (cell_h + label_h)
            sheet.paste(thumb.convert("RGB"), (x, y))
            if col == 0:
                draw.text((x + 4, y + cell_h + 7), name[:24], fill="white")
    sheet.save(target, quality=88)


def read_exact(stream, size: int) -> bytes:
    chunks = bytearray()
    while len(chunks) < size:
        part = stream.read(size - len(chunks))
        if not part:
            break
        chunks.extend(part)
    return bytes(chunks)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--input", type=Path, default=Path("source_videos"))
    parser.add_argument("--output", type=Path, default=Path("app/src/main/assets/holo/transparent"))
    parser.add_argument("--fps", type=float, default=24.0)
    parser.add_argument("--max-seconds", type=float, default=0.0, help="0 keeps the full source duration")
    parser.add_argument("--model", default="isnet-general-use")
    args = parser.parse_args()

    for binary in ("ffmpeg", "ffprobe"):
        if not shutil.which(binary):
            sys.exit(f"ERROR: {binary} is required on PATH")

    videos = sorted((p for p in args.input.iterdir()
                     if p.is_file() and p.suffix.lower() in VIDEO_EXTS), key=natural_key)
    if len(videos) != 14:
        sys.exit(f"ERROR: expected exactly 14 source videos in {args.input}, found {len(videos)}")

    args.output.mkdir(parents=True, exist_ok=True)
    session = new_session(args.model)
    contact_samples = []
    report_rows = []
    manifest = []

    for index, source in enumerate(videos, start=1):
        duration, source_fps, source_w, source_h = probe(source)
        clip_duration = duration if args.max_seconds <= 0 else min(duration, args.max_seconds)
        output = args.output / f"holo_{index:02d}.webm"
        cmd = [
            "ffmpeg", "-y", "-v", "error", "-i", str(source),
            "-t", str(clip_duration), "-vf", f"fps={args.fps}",
            "-an", "-f", "rawvideo", "-pix_fmt", "bgr24", "-"
        ]
        decoder = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
        encoder_cmd = [
            "ffmpeg", "-y", "-v", "error",
            "-f", "rawvideo", "-pix_fmt", "rgba", "-s", f"{WIDTH}x{HEIGHT}",
            "-r", str(args.fps), "-i", "-", "-an",
            "-c:v", "libvpx-vp9", "-pix_fmt", "yuva420p",
            "-auto-alt-ref", "0", "-metadata:s:v:0", "alpha_mode=1",
            "-crf", "30", "-b:v", "0", "-deadline", "good",
            "-cpu-used", "4", str(output)
        ]
        encoder = subprocess.Popen(encoder_cmd, stdin=subprocess.PIPE, stderr=subprocess.PIPE)
        frame_bytes = source_w * source_h * 3
        frame_count = 0
        motion_total = 0.0
        previous_gray = None
        samples = []
        sample_slots = {int(k * max(clip_duration * args.fps - 1, 0) / 6) for k in range(7)}

        try:
            while True:
                raw = read_exact(decoder.stdout, frame_bytes)
                if len(raw) != frame_bytes:
                    break
                frame = np.frombuffer(raw, dtype=np.uint8).reshape((source_h, source_w, 3))
                gray = cv2.resize(cv2.cvtColor(frame, cv2.COLOR_BGR2GRAY), (320, 320 * source_h // source_w))
                if previous_gray is not None:
                    flow = cv2.calcOpticalFlowFarneback(
                        previous_gray, gray, None, 0.5, 3, 15, 3, 5, 1.2, 0
                    )
                    motion_total += float(np.mean(np.linalg.norm(flow, axis=2)))
                previous_gray = gray

                rgb = cv2.cvtColor(frame, cv2.COLOR_BGR2RGB)
                cutout = remove(Image.fromarray(rgb), session=session, only_mask=False)
                fitted = fit_rgba(cutout)
                encoder.stdin.write(fitted.tobytes())
                if frame_count in sample_slots:
                    samples.append(fitted.resize((180, 320), Image.Resampling.LANCZOS))
                frame_count += 1
        finally:
            decoder.stdout.close()
            encoder.stdin.close()

        dec_err = decoder.stderr.read().decode("utf-8", "replace")
        enc_err = encoder.stderr.read().decode("utf-8", "replace")
        dec_code, enc_code = decoder.wait(), encoder.wait()
        if dec_code or enc_code or frame_count == 0:
            output.unlink(missing_ok=True)
            sys.exit(f"ERROR processing {source.name}: decoder={dec_code}, encoder={enc_code}\n{dec_err}\n{enc_err}")

        mean_motion = motion_total / max(frame_count - 1, 1)
        report_rows.append({
            "clip": f"holo_{index:02d}.webm",
            "source": source.name,
            "duration_seconds": round(frame_count / args.fps, 2),
            "frames": frame_count,
            "mean_optical_flow": round(mean_motion, 4),
            "note": "motion score is not a walking classifier; review contact sheet"
        })
        contact_samples.append((f"{index:02d}  {source.name}", samples))
        manifest.append({
            "id": index,
            "source": source.name,
            "output": output.name,
            "duration_seconds": round(frame_count / args.fps, 2),
            "fps": args.fps,
            "width": WIDTH,
            "height": HEIGHT,
            "audio": "removed",
            "alpha": "VP9 WebM yuva420p"
        })
        print(f"[{index:02d}/14] {source.name} -> {output.name} ({frame_count} frames)")

    make_contact_sheet(contact_samples, args.output / "contact_sheet.jpg")
    with (args.output / "motion_report.csv").open("w", newline="", encoding="utf-8") as handle:
        writer = csv.DictWriter(handle, fieldnames=report_rows[0].keys())
        writer.writeheader()
        writer.writerows(report_rows)
    (args.output / "manifest.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )
    print(f"Done: prepared 14 alpha WebM clips in {args.output}")


if __name__ == "__main__":
    main()
