"""Official Google SANPO-Real HTTPS metadata lister, dry-run planner, and bounded smoke-test importer.

License: CC BY 4.0 (https://google-research-datasets.github.io/sanpo_dataset/)
Official splits: train_session_ids.txt (development/selection only), test_session_ids.txt (untouched).
"""

from __future__ import annotations

import argparse
import gzip
import hashlib
import json
import urllib.request
from pathlib import Path
from typing import Any

BUCKET_API = "https://storage.googleapis.com/storage/v1/b/gresearch/o"
PUBLIC_BASE = "https://storage.googleapis.com/gresearch"
DEFAULT_CAP_BYTES = 2 * 1024 * 1024 * 1024  # 2 GiB pilot transfer cap


def fetch_json(url: str, timeout: int = 15) -> dict[str, Any]:
    with urllib.request.urlopen(url, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def download_file(url: str, dst: Path, timeout: int = 30) -> tuple[int, str]:
    dst.parent.mkdir(parents=True, exist_ok=True)
    h = hashlib.sha256()
    total = 0
    with urllib.request.urlopen(url, timeout=timeout) as resp, dst.open("wb") as f:
        while True:
            chunk = resp.read(65536)
            if not chunk:
                break
            f.write(chunk)
            h.update(chunk)
            total += len(chunk)
    return total, h.hexdigest()


def list_train_sessions(limit: int = 3) -> list[str]:
    url = f"{PUBLIC_BASE}/sanpo_dataset/v0/sanpo-real/splits/train_session_ids.txt"
    with urllib.request.urlopen(url, timeout=15) as resp:
        lines = [ln.strip() for ln in resp.read().decode("utf-8").splitlines() if ln.strip()]
    return lines[:limit]


def build_smoke_plan(session_ids: list[str], frames_per_session: int = 5) -> dict[str, Any]:
    plan_items: list[dict[str, Any]] = []
    total_bytes = 0
    for sid in session_ids:
        prefix_base = f"sanpo_dataset/v0/sanpo-real/{sid}"
        vf = fetch_json(f"{BUCKET_API}?prefix={prefix_base}/camera_head/left/video_frames/&maxResults={frames_per_session}")
        dm = fetch_json(f"{BUCKET_API}?prefix={prefix_base}/camera_head/left/depth_maps/&maxResults={frames_per_session}")
        desc = fetch_json(f"{BUCKET_API}?prefix={prefix_base}/description.json&maxResults=1")
        poses = fetch_json(f"{BUCKET_API}?prefix={prefix_base}/camera_head/camera_poses.csv&maxResults=1")

        files = []
        for group in (desc.get("items", []), poses.get("items", []), vf.get("items", []), dm.get("items", [])):
            for it in group:
                sz = int(it.get("size", 0))
                files.append({"gcs_path": it["name"], "bytes": sz})
                total_bytes += sz
        plan_items.append({"session_id": sid, "split": "train_development", "file_count": len(files), "files": files})
    return {
        "dataset": "SANPO_REAL",
        "license": "CC BY 4.0",
        "attribution": "Google Research SANPO Dataset (https://google-research-datasets.github.io/sanpo_dataset/)",
        "split_source": "sanpo-real/splits/train_session_ids.txt",
        "sessions": plan_items,
        "total_bytes": total_bytes,
        "cap_bytes": DEFAULT_CAP_BYTES,
        "within_cap": total_bytes <= DEFAULT_CAP_BYTES,
    }


def execute_smoke_download(plan: dict[str, Any], out_root: Path, dry_run: bool = True) -> dict[str, Any]:
    if not plan["within_cap"]:
        raise RuntimeError(f"Plan exceeds 2 GiB cap: {plan['total_bytes']} bytes")
    manifest_records: list[dict[str, Any]] = []
    downloaded_bytes = 0
    for s in plan["sessions"]:
        sid = s["session_id"]
        for f in s["files"]:
            rel = f["gcs_path"].replace(f"sanpo_dataset/v0/sanpo-real/{sid}/", "")
            dst = out_root / sid / rel
            if dry_run:
                manifest_records.append({"session_id": sid, "rel_path": rel, "bytes": f["bytes"], "status": "DRY_RUN"})
            else:
                if dst.exists() and dst.stat().st_size == f["bytes"]:
                    h = hashlib.sha256(dst.read_bytes()).hexdigest()
                    sz = dst.stat().st_size
                else:
                    sz, h = download_file(f"{PUBLIC_BASE}/{f['gcs_path']}", dst)
                downloaded_bytes += sz
                manifest_records.append({"session_id": sid, "rel_path": rel, "bytes": sz, "sha256": h, "status": "IMPORTED"})
    summary = {
        "dataset": "SANPO_REAL",
        "dry_run": dry_run,
        "session_count": len(plan["sessions"]),
        "file_count": len(manifest_records),
        "downloaded_bytes": downloaded_bytes,
        "files": manifest_records,
    }
    if not dry_run:
        out_root.mkdir(parents=True, exist_ok=True)
        (out_root / "import_manifest.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    return summary


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--sessions", type=int, default=3)
    ap.add_argument("--frames", type=int, default=5)
    ap.add_argument("--out", default="validation/data/sanpo_real")
    ap.add_argument("--download", action="store_true")
    args = ap.parse_args()

    sids = list_train_sessions(limit=args.sessions)
    plan = build_smoke_plan(sids, frames_per_session=args.frames)
    print(json.dumps({"sessions": sids, "total_bytes": plan["total_bytes"], "within_cap": plan["within_cap"]}, indent=2))
    res = execute_smoke_download(plan, Path(args.out), dry_run=not args.download)
    print(json.dumps({"dry_run": res["dry_run"], "file_count": res["file_count"], "downloaded_bytes": res["downloaded_bytes"]}, indent=2))


if __name__ == "__main__":
    main()
