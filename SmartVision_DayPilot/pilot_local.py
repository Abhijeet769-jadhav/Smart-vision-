"""SmartVision Phase 3A Local DayPilot Runner (OpenCV + LiteRT + Ultralytics).

Preserves original `pilot.py` untouched while:
  - Serving the local Grouping & Annotation Review Desk without requiring FFmpeg/imageio_ffmpeg.
  - Generating auto-annotation suggestions strictly for `train` split using the local
    `app/src/main/assets/models/yolo26n_640_int8.tflite` (LiteRT XNNPACK; zero download).
  - Never exposing `test` or `dark` clips to suggestions, review queue, or training.
  - Never auto-approving labels or auto-freezing splits on the user's behalf.
  - Running baseline vs fine-tuned YOLO26n training + optional experimental LiteRT export
    without ever overwriting `app/src/main/assets/models/`.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import random
import secrets
import shutil
import sys
import time
import uuid
import webbrowser
from collections import Counter, defaultdict
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from typing import Any
from urllib.parse import urlparse

import cv2
import numpy as np

BASE = Path(__file__).resolve().parent
ROOT = BASE.parent
SOURCE = ROOT / "videos"
WORK = BASE / "local"
STATE = WORK / "pilot.json"
AUDIT = WORK / "audit_report.json"
FRAMES = WORK / "frames"
REVIEW = WORK / "review"
DRAFT = WORK / "suggestions"
MODELS_DIR = ROOT / "app" / "src" / "main" / "assets" / "models"
LABELS_FILE = ROOT / "app" / "src" / "main" / "assets" / "labels" / "coco_labels.txt"

NAMES = (
    "person|bicycle|car|motorcycle|airplane|bus|train|truck|boat|traffic light|fire hydrant|stop sign|"
    "parking meter|bench|bird|cat|dog|horse|sheep|cow|elephant|bear|zebra|giraffe|backpack|umbrella|"
    "handbag|tie|suitcase|frisbee|skis|snowboard|sports ball|kite|baseball bat|baseball glove|skateboard|"
    "surfboard|tennis racket|bottle|wine glass|cup|fork|knife|spoon|bowl|banana|apple|sandwich|orange|"
    "broccoli|carrot|hot dog|pizza|donut|cake|chair|couch|potted plant|bed|dining table|toilet|tv|"
    "laptop|mouse|remote|keyboard|cell phone|microwave|oven|toaster|sink|refrigerator|book|clock|vase|"
    "scissors|teddy bear|hair drier|toothbrush"
).split("|")


def save(path: Path, value: Any) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(f"{path.name}.{uuid.uuid4().hex}.tmp")
    tmp.write_text(json.dumps(value, indent=2, ensure_ascii=False, allow_nan=False), encoding="utf-8")
    tmp.replace(path)


def read(path: Path, default: Any = None) -> Any:
    return json.loads(path.read_text(encoding="utf-8")) if path.exists() else default


def digest(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def ensure_audited() -> dict[str, Any]:
    if not STATE.exists():
        import pilot_audit
        pilot_audit.audit_and_extract()
    return read(STATE, {})


def group_split(clips: dict[str, Any]) -> dict[str, str]:
    groups: dict[str, list[str]] = defaultdict(list)
    for h, c in clips.items():
        groups[c["group"].strip().casefold()].append(h)
    sets: dict[str, str] = {}
    for g, ids in groups.items():
        if any(clips[i]["scene"] == "dark" for i in ids):
            sets[g] = "dark"
    active = [g for g in groups if g not in sets]
    if len(active) < 3:
        raise ValueError("Need at least 3 independent non-dark groups to separate train, val, and test.")
    sizes = {g: len(groups[g]) for g in active}
    indoor = {g: sum(clips[i]["scene"] == "indoor" for i in groups[g]) for g in active}
    total = sum(sizes.values())
    ni = sum(indoor.values())
    rnd = random.Random(42)
    best = None
    for _ in range(3000):
        rnd.shuffle(active)
        a = rnd.randint(1, len(active) - 2)
        b = rnd.randint(a + 1, len(active) - 1)
        choices = [active[:a], active[a:b], active[b:]]
        score = 0.0
        for sub, ratio in zip(choices, [0.6, 0.2, 0.2]):
            n = sum(sizes[g] for g in sub)
            di = sum(indoor[g] for g in sub)
            score += abs(n - ratio * total) + 0.7 * abs(di - ratio * ni)
            if sum(x > 0 for x in indoor.values()) >= 3 and not di:
                score += 2.0
        if best is None or score < best[0]:
            best = (score, choices)
    assert best is not None
    for split, sub in zip(["train", "val", "test"], best[1]):
        for g in sub:
            sets[g] = split
    return {h: sets[c["group"].strip().casefold()] for h, c in clips.items()}


def frame_set(data: dict[str, Any]) -> dict[str, str]:
    return {
        key: c["split"]
        for c in data["clips"].values()
        if c.get("split") in ("train", "val")
        for key in c["frames"]
    }


def checked_boxes(boxes: Any) -> list[list[Any]]:
    if not isinstance(boxes, list):
        raise ValueError("Missing box list.")
    clean = []
    for b in boxes:
        if not isinstance(b, list) or len(b) != 5 or type(b[0]) != int or b[0] not in range(len(NAMES)):
            raise ValueError("Invalid class index.")
        _, x, y, w, h = b
        if not all(isinstance(f, (float, int)) and math.isfinite(f) for f in b[1:]) or min(w, h) <= 0:
            raise ValueError("Invalid box size.")
        if min(x - w / 2, y - h / 2) < -1e-4 or max(x + w / 2, y + h / 2) > 1.0001:
            raise ValueError("Invalid box bounds.")
        clean.append([int(b[0]), round(float(x), 6), round(float(y), 6), round(float(w), 6), round(float(h), 6)])
    return clean


def locked() -> dict[str, Any]:
    data = read(STATE, {})
    if not data.get("locked"):
        raise SystemExit("Confirm recording groups on the desk (01_OPEN.bat) first.")
    seen: dict[str, str] = {}
    for h, c in data["clips"].items():
        g = c["group"].strip().casefold()
        if c["split"] != seen.setdefault(g, c["split"]):
            raise SystemExit(f"Split conflict in group '{g}'.")
        if c["scene"] == "dark" and c["split"] != "dark":
            raise SystemExit(f"Dark clip leaked into split '{c['split']}'.")
    return data


def suggest_with_local_litert(conf: float = 0.25, resolution: int = 640) -> dict[str, Any]:
    """Generate auto-annotation proposals strictly for `train` split using local LiteRT YOLO26n."""
    from ai_edge_litert.interpreter import Interpreter

    data = locked()
    model_path = MODELS_DIR / f"yolo26n_{resolution}_int8.tflite"
    if not model_path.exists():
        raise SystemExit(f"Local LiteRT model missing: {model_path}")

    if LABELS_FILE.exists():
        file_labels = [ln.strip() for ln in LABELS_FILE.read_text(encoding="utf-8").splitlines() if ln.strip()]
        if file_labels != NAMES:
            raise SystemExit("Class-order mismatch between coco_labels.txt and DayPilot NAMES!")

    interp = Interpreter(model_path=str(model_path), num_threads=4)
    interp.allocate_tensors()
    in_det = interp.get_input_details()[0]
    out_det = interp.get_output_details()[0]

    generated = 0
    skipped = 0
    total_boxes = 0
    todo = frame_set(data)
    for k, split in todo.items():
        if split != "train":
            continue
        if (REVIEW / f"{k}.json").exists() or (DRAFT / f"{k}.json").exists():
            skipped += 1
            continue
        img_path = FRAMES / f"{k}.jpg"
        bgr = cv2.imread(str(img_path), cv2.IMREAD_COLOR)
        if bgr is None:
            continue
        h, w = bgr.shape[:2]
        scale = min(resolution / max(w, 1), resolution / max(h, 1))
        nw = max(1, int(round(w * scale)))
        nh = max(1, int(round(h * scale)))
        px = (resolution - nw) // 2
        py = (resolution - nh) // 2
        canvas = np.full((resolution, resolution, 3), 114, dtype=np.uint8)
        canvas[py : py + nh, px : px + nw] = cv2.resize(bgr, (nw, nh), interpolation=cv2.INTER_LINEAR)
        rgb = cv2.cvtColor(canvas, cv2.COLOR_BGR2RGB).astype(np.float32) / 255.0

        interp.set_tensor(in_det["index"], rgb[np.newaxis, ...])
        interp.invoke()
        raw = interp.get_tensor(out_det["index"])[0]  # [300, 6]

        boxes = []
        for row in raw:
            score = float(row[4])
            if score < conf:
                continue
            cls_id = int(round(float(row[5])))
            if cls_id not in range(len(NAMES)):
                continue
            x1, y1, x2, y2 = float(row[0]), float(row[1]), float(row[2]), float(row[3])
            scale_in = float(resolution) if (x2 <= 2.0 and y2 <= 2.0 and x1 >= -0.5) else 1.0
            ox1 = max(0.0, min(1.0, ((x1 * scale_in - px) / scale) / w))
            oy1 = max(0.0, min(1.0, ((y1 * scale_in - py) / scale) / h))
            ox2 = max(0.0, min(1.0, ((x2 * scale_in - px) / scale) / w))
            oy2 = max(0.0, min(1.0, ((y2 * scale_in - py) / scale) / h))
            bw, bh = ox2 - ox1, oy2 - oy1
            if bw > 0.004 and bh > 0.004:
                boxes.append([cls_id, (ox1 + ox2) / 2.0, (oy1 + oy2) / 2.0, bw, bh])

        boxes = checked_boxes(boxes)
        save(DRAFT / f"{k}.json", boxes)
        generated += 1
        total_boxes += len(boxes)

    summary = {
        "model": model_path.name,
        "conf": conf,
        "train_frames_suggested": generated,
        "train_frames_skipped_existing": skipped,
        "total_proposed_boxes": total_boxes,
        "val_frames_left_blank": sum(1 for sp in todo.values() if sp == "val"),
    }
    print(json.dumps(summary, indent=2), flush=True)
    return summary


def prepare_dataset(data: dict[str, Any]) -> tuple[Path, Path]:
    valid: dict[str, tuple[str, list[list[Any]]]] = {}
    ignored: list[str] = []
    todo = frame_set(data)
    for k, split in todo.items():
        a = read(REVIEW / f"{k}.json")
        if a and a.get("status") == "reviewed":
            valid[k] = (split, checked_boxes(a["boxes"]))
        elif a and a.get("status") == "exclude":
            ignored.append(k)
    pending = len(todo) - len(valid) - len(ignored)
    if pending > 0:
        raise SystemExit(f"{pending} pending frames remain. Complete review in the desk before training.")
    for part in ("train", "val"):
        if not any(boxes for sp, boxes in valid.values() if sp == part):
            raise SystemExit(f"Need positive reviewed labels in {part}.")

    run = WORK / "runs" / (time.strftime("%Y%m%d_%H%M%S") + "_" + uuid.uuid4().hex[:6])
    run.mkdir(parents=True, exist_ok=True)
    root = run / "dataset"
    seen_hashes: dict[str, str] = {}
    counts: dict[str, Counter[str]] = defaultdict(Counter)
    packed: Counter[str] = Counter()

    for k, (split, boxes) in valid.items():
        src = FRAMES / f"{k}.jpg"
        ih = digest(src)
        if seen_hashes.setdefault(ih, split) != split:
            raise SystemExit("Identical frame detected across train and val! Recheck groups.")
        name = k.replace("/", "_")
        dst_img = root / "images" / split / f"{name}.jpg"
        dst_lbl = root / "labels" / split / f"{name}.txt"
        dst_img.parent.mkdir(parents=True, exist_ok=True)
        dst_lbl.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src, dst_img)
        dst_lbl.write_text("".join(" ".join(map(str, b)) + "\n" for b in boxes), encoding="utf-8")
        counts[split].update(NAMES[b[0]] for b in boxes)
        packed[split] += 1

    spec = root / "day.yaml"
    spec.write_text(
        f"path: {json.dumps(root.as_posix())}\ntrain: images/train\nval: images/val\nnames: {json.dumps(NAMES)}\n",
        encoding="utf-8",
    )
    save(
        run / "counts.json",
        {
            "images": dict(packed),
            "instances": {k: dict(v) for k, v in counts.items()},
            "excluded": ignored,
            "manifest_sha256": digest(STATE),
        },
    )
    return run, spec


def train_and_export(args: argparse.Namespace) -> None:
    if args.epochs < 1 or args.batch < 1 or args.size < 32 or args.size % 32:
        raise SystemExit("Use positive epochs/batch and imgsz divisible by 32.")
    data = locked()
    run, spec = prepare_dataset(data)
    print(f"Dataset prepared at {spec}", flush=True)
    if args.prepare_only:
        return

    (WORK / "settings").mkdir(exist_ok=True)
    os.environ["YOLO_CONFIG_DIR"] = str(WORK / "settings")
    os.environ["YOLO_AUTOINSTALL"] = "false"

    import torch
    import ultralytics
    from ultralytics import YOLO, settings

    settings.update({k: False for k in ("sync", "hub", "wandb", "comet", "clearml", "mlflow", "dvc", "raytune") if k in settings})

    base_pt = WORK / "yolo26n.pt"
    base_net = YOLO(str(base_pt) if base_pt.exists() else "yolo26n.pt")
    if [base_net.names[i] for i in range(len(base_net.names))] != NAMES:
        raise SystemExit("Unexpected class mapping in yolo26n.pt!")

    env_info = {
        "ultralytics": ultralytics.__version__,
        "torch": str(torch.__version__),
        "cuda_available": bool(torch.cuda.is_available()),
        "python": sys.version,
        "weights_sha256": digest(base_pt) if base_pt.exists() else None,
        "production_assets_untouched": True,
    }
    save(run / "environment.json", env_info)

    opts = {
        "data": str(spec),
        "imgsz": args.size,
        "batch": args.batch,
        "workers": 0,
        "project": str(run),
        "device": 0 if torch.cuda.is_available() else "cpu",
        "plots": True,
    }

    def score(net: Any, name: str) -> dict[str, Any]:
        out = net.val(**opts, split="val", name=name)
        vals = {str(k): float(v) if math.isfinite(float(v)) else None for k, v in out.results_dict.items()}
        save(run / f"{name}.json", vals)
        return vals

    baseline = score(base_net, "baseline")
    tuned_net = YOLO(str(base_pt) if base_pt.exists() else "yolo26n.pt")
    tuned_net.train(
        **opts,
        epochs=args.epochs,
        patience=5,
        seed=42,
        freeze=10,
        lr0=0.001,
        optimizer="AdamW",
        mosaic=0.0,
        fliplr=0.0,
        cache=False,
        amp=False,
        name="day_candidate",
    )
    best = Path(tuned_net.trainer.best)
    if not best.is_file():
        raise SystemExit("No best checkpoint produced.")
    best_net = YOLO(str(best))
    candidate = score(best_net, "candidate")

    # Export experimental candidate LiteRT (.tflite) inside local/runs/<run>/ ONLY (never overwrites app assets!)
    exported_tflite = None
    export_note = "not_attempted"
    try:
        out_exp = best_net.export(format="tflite", imgsz=args.size)
        exported_tflite = str(out_exp)
        export_note = "exported_experimental_only"
    except Exception as exc:
        export_note = f"export_failed: {exc}"

    summary = {
        "scope": "DayPilot phone validation frames only. No sealed test or live glasses evaluation.",
        "production_models_modified": False,
        "baseline": baseline,
        "candidate": candidate,
        "best_pt": str(best),
        "best_sha256": digest(best),
        "exported_tflite": exported_tflite,
        "export_note": export_note,
        "class_order_verified": ([best_net.names[i] for i in range(len(best_net.names))] == NAMES),
    }
    save(run / "comparison.json", summary)
    print(json.dumps(summary, indent=2), flush=True)


def serve(port: int = 8770, open_browser: bool = True) -> None:
    data = ensure_audited()
    audit = read(AUDIT, {})
    audit_by_sha = {c["sha256"]: c for c in audit.get("clips", [])}
    token = secrets.token_hex(12)

    class Handler(BaseHTTPRequestHandler):
        def log_message(self, *args: Any) -> None:
            return

        def send_content(self, obj: Any, typ: str = "application/json", status: int = 200) -> None:
            if typ == "application/json":
                obj = json.dumps(obj).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", typ)
            self.send_header("Cache-Control", "no-store")
            self.send_header("Referrer-Policy", "no-referrer")
            self.send_header("Content-Length", str(len(obj)))
            self.end_headers()
            self.wfile.write(obj)

        def api(self, method: str) -> None:
            prefix = f"/{token}/"
            if not self.path.startswith(prefix):
                self.send_error(404)
                return
            q = urlparse(self.path).path[len(prefix) :]
            try:
                if method == "GET":
                    if not q:
                        return self.send_content((BASE / "desk.html").read_bytes(), "text/html; charset=utf-8")
                    if q == "state":
                        visible = []
                        for h, c in data["clips"].items():
                            ar = audit_by_sha.get(h, {})
                            visible.append({
                                "id": h,
                                **c,
                                "mean_luma": ar.get("mean_luma"),
                                "light_bucket": ar.get("light_bucket"),
                                "res": f"{ar.get('oriented_w', '?')}x{ar.get('oriented_h', '?')}",
                                "orientation": ar.get("orientation"),
                                "fps": ar.get("fps"),
                                "mean_blur_var": ar.get("mean_blur_var"),
                            })
                        visible.sort(key=lambda x: (0 if x.get("light_bucket") == "DARK" else (1 if x.get("light_bucket") == "DIM_OR_INDOOR" else 2), x["name"]))
                        todo = frame_set(data)
                        done = [i for i in todo if (REVIEW / f"{i}.json").exists()]
                        suggested = [i for i in todo if (DRAFT / f"{i}.json").exists()]
                        return self.send_content({
                            "locked": bool(data.get("locked")),
                            "clips": visible,
                            "names": NAMES,
                            "done": done,
                            "suggested": suggested,
                            "errors": data.get("errors", []),
                            "duplicates": data.get("duplicates", []),
                            "near_dups_count": len(audit.get("near_duplicates_and_related", [])),
                            "related_groups": audit.get("proposed_related_groups", []),
                        })
                    k = q.split("/", 1)[-1]
                    if data.get("locked"):
                        allowed = frame_set(data)
                    else:
                        allowed = {c["frames"][len(c["frames"]) // 2]: "preview" for c in data["clips"].values()}
                    if k not in allowed:
                        raise ValueError("Frame unavailable (test/dark clips are protected).")
                    if q.startswith("image/"):
                        return self.send_content((FRAMES / f"{k}.jpg").read_bytes(), "image/jpeg")
                    if q.startswith("label/") and data.get("locked"):
                        val = read(REVIEW / f"{k}.json")
                        if not val:
                            val = {
                                "boxes": read(DRAFT / f"{k}.json", []) if allowed[k] == "train" else [],
                                "status": "pending",
                            }
                        return self.send_content(val)
                elif method == "POST":
                    size = int(self.headers.get("Content-Length", "0"))
                    if not (0 < size < 2_000_000):
                        raise ValueError("Invalid request size.")
                    obj = json.loads(self.rfile.read(size))
                    if q in ("preview", "freeze") and not data.get("locked"):
                        clips = {h: dict(c) for h, c in data["clips"].items()}
                        for h, c in clips.items():
                            row = obj[h]
                            if not row["group"].strip() or row["scene"] not in ("outdoor", "indoor", "dark"):
                                raise ValueError("Check group names and lighting tags.")
                            c.update(group=row["group"].strip(), scene=row["scene"])
                        plan = group_split(clips)
                        data["clips"] = clips
                        if q == "freeze":
                            for h, c in clips.items():
                                c["split"] = plan[h]
                            data["locked"] = True
                        save(STATE, data)
                        return self.send_content(plan)
                    if q == "suggest" and data.get("locked"):
                        res = suggest_with_local_litert(conf=0.25, resolution=640)
                        return self.send_content(res)
                    if q == "review" and data.get("locked"):
                        k = obj["key"]
                        if k not in frame_set(data) or obj["status"] not in ("reviewed", "exclude"):
                            raise ValueError("Invalid review target.")
                        checked_boxes(obj["boxes"])
                        save(REVIEW / f"{k}.json", {"status": obj["status"], "boxes": obj["boxes"], "note": str(obj.get("note", ""))[:500]})
                        return self.send_content({"ok": True})
                raise ValueError("Unknown request.")
            except Exception as exc:
                self.send_content({"error": str(exc)}, status=400)

        def do_GET(self) -> None:
            self.api("GET")

        def do_POST(self) -> None:
            self.api("POST")

    chosen = None
    httpd = None
    for cand in range(port, port + 15):
        try:
            httpd = ThreadingHTTPServer(("127.0.0.1", cand), Handler)
            chosen = cand
            break
        except OSError:
            continue
    if httpd is None or chosen is None:
        raise RuntimeError(f"Unable to bind desk port in {port}..{port+14}")
    url = f"http://127.0.0.1:{chosen}/{token}/"
    print(f"DAYPILOT_URL={url}", flush=True)
    save(WORK / "desk_url.txt", {"url": url, "port": chosen})
    if open_browser:
        try:
            webbrowser.open(url)
        except Exception:
            pass
    try:
        httpd.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("command", choices=["desk", "suggest", "train"])
    ap.add_argument("--size", type=int, default=416)
    ap.add_argument("--epochs", type=int, default=20)
    ap.add_argument("--batch", type=int, default=4)
    ap.add_argument("--port", type=int, default=8770)
    ap.add_argument("--no-browser", action="store_true")
    ap.add_argument("--prepare-only", action="store_true")
    args = ap.parse_args()
    if args.command == "desk":
        serve(port=args.port, open_browser=not args.no_browser)
    elif args.command == "suggest":
        suggest_with_local_litert()
    else:
        train_and_export(args)
