"""SmartVision Phase 2 Visual Video Replay & Validation Dashboard.

Zero-dependency stdlib HTTP server at http://127.0.0.1:8765/.
Serves:
  - Continuous video replay of real SANPO-Real sequences with YOLO26n + ByteTrack boxes,
    official panoptic GT boxes, 8x8 proxy depth heatmap, hazard decisions, suppression
    reasons, expected vs actual spoken messages, and clickable failure markers.
  - Summary comparison table (Baseline 320/416/640 vs bounded tuning candidates).
  - Confusion matrices (class, LEFT/CENTRE/RIGHT, risk).
  - Interactive human annotation saver for missing hazard/speech labels.
"""

from __future__ import annotations

import http.server
import json
import mimetypes
import socketserver
import urllib.parse
from pathlib import Path
from typing import Any

PORT = 8765

HTML_PAGE = r"""<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8"/>
<meta name="viewport" content="width=device-width,initial-scale=1"/>
<title>SmartVision Phase 2 — Video Replay &amp; Validation Dashboard</title>
<style>
  :root {
    --bg: #0f172a; --card: #1e293b; --border: #334155;
    --text: #f8fafc; --muted: #94a3b8;
    --accent: #38bdf8; --ok: #22c55e; --warn: #f59e0b; --crit: #ef4444; --gt: #a78bfa;
  }
  * { box-sizing: border-box; }
  body { margin: 0; font-family: system-ui, -apple-system, Segoe UI, Roboto, sans-serif; background: var(--bg); color: var(--text); }
  header { padding: 12px 18px; background: #020617; border-bottom: 1px solid var(--border); display: flex; flex-wrap: wrap; align-items: center; gap: 12px; justify-content: space-between; }
  header h1 { font-size: 1.05rem; margin: 0; letter-spacing: 0.2px; }
  .badge { font-size: 0.72rem; padding: 3px 8px; border-radius: 999px; font-weight: 600; border: 1px solid var(--border); background: #0f172a; }
  .badge-warn { color: #fde68a; border-color: #f59e0b; }
  .badge-crit { color: #fecaca; border-color: #ef4444; }
  .badge-ok { color: #bbf7d0; border-color: #22c55e; }
  nav { display: flex; gap: 6px; }
  nav button { background: var(--card); color: var(--text); border: 1px solid var(--border); padding: 7px 14px; border-radius: 6px; cursor: pointer; font-weight: 600; }
  nav button.active { background: var(--accent); color: #020617; border-color: var(--accent); }
  main { padding: 14px 18px; max-width: 1480px; margin: 0 auto; }
  .controls { display: flex; flex-wrap: wrap; gap: 10px; margin-bottom: 12px; background: var(--card); padding: 10px 12px; border-radius: 8px; border: 1px solid var(--border); align-items: center; }
  select, button, input[type=text], textarea { background: #0f172a; color: var(--text); border: 1px solid var(--border); border-radius: 6px; padding: 6px 9px; font-size: 0.85rem; }
  button:hover { border-color: var(--accent); cursor: pointer; }
  .grid { display: grid; grid-template-columns: minmax(0, 1.55fr) minmax(320px, 1fr); gap: 14px; }
  @media (max-width: 980px) { .grid { grid-template-columns: 1fr; } }
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 8px; padding: 12px; margin-bottom: 12px; }
  .card h2 { font-size: 0.92rem; margin: 0 0 8px 0; color: var(--accent); }
  canvas#frameCanvas { width: 100%; height: auto; display: block; background: #000; border-radius: 6px; border: 1px solid var(--border); }
  .playback { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; margin-top: 8px; }
  .timeline-wrap { position: relative; margin-top: 8px; }
  .timeline-markers { height: 14px; position: relative; background: #020617; border-radius: 4px; border: 1px solid var(--border); overflow: hidden; }
  .t-dot { position: absolute; top: 0; bottom: 0; width: 4px; cursor: pointer; opacity: 0.9; }
  input[type=range] { width: 100%; }
  .kv { display: grid; grid-template-columns: 140px 1fr; gap: 4px 10px; font-size: 0.82rem; }
  .kv div.k { color: var(--muted); }
  .tof-grid { display: grid; grid-template-columns: repeat(8, 1fr); gap: 2px; margin-top: 6px; }
  .tof-cell { font-size: 0.65rem; text-align: center; padding: 4px 0; border-radius: 2px; color: #fff; font-weight: 600; }
  table { width: 100%; border-collapse: collapse; font-size: 0.8rem; }
  th, td { border: 1px solid var(--border); padding: 6px 8px; text-align: left; vertical-align: top; }
  th { background: #020617; color: var(--accent); }
  .pill-CRITICAL { background: #7f1d1d; color: #fecaca; padding: 2px 7px; border-radius: 4px; font-weight: 700; }
  .pill-WARNING { background: #78350f; color: #fde68a; padding: 2px 7px; border-radius: 4px; font-weight: 700; }
  .pill-AWARENESS { background: #1e3a5f; color: #bae6fd; padding: 2px 7px; border-radius: 4px; font-weight: 700; }
  .pill-NONE { background: #1f2937; color: #cbd5e1; padding: 2px 7px; border-radius: 4px; }
  .hidden { display: none; }
  .speech-box { background: #020617; border-left: 4px solid var(--accent); padding: 8px 10px; border-radius: 4px; font-size: 0.86rem; margin: 6px 0; }
  .speech-box.spoken { border-left-color: var(--ok); }
  .speech-box.crit { border-left-color: var(--crit); }
  .legend { display: flex; flex-wrap: wrap; gap: 10px; font-size: 0.74rem; color: var(--muted); margin-top: 6px; }
  .swatch { display: inline-block; width: 11px; height: 11px; border-radius: 2px; vertical-align: middle; margin-right: 3px; }
</style>
</head>
<body>
<header>
  <div>
    <h1>SmartVision Validation Phase 2 — Actual YOLO26n + Kotlin Pipeline Replay</h1>
    <div style="margin-top:4px;display:flex;gap:6px;flex-wrap:wrap">
      <span class="badge badge-warn">SANPO-Real train split ONLY (CC BY 4.0)</span>
      <span class="badge badge-crit">Physical glasses metrics: NOT_MEASURED</span>
      <span class="badge badge-ok" id="statusBadge">Loading...</span>
    </div>
  </div>
  <nav>
    <button class="active" data-tab="replay">Video Replay</button>
    <button data-tab="metrics">Metrics &amp; Tuning</button>
    <button data-tab="failures">Failures</button>
    <button data-tab="confusion">Confusion Matrices</button>
  </nav>
</header>

<main>
  <!-- TAB 1: VIDEO REPLAY -->
  <section id="tab-replay">
    <div class="controls">
      <label>Config:
        <select id="cfgSelect"></select>
      </label>
      <label>Session:
        <select id="sessSelect"></select>
      </label>
      <label><input type="checkbox" id="chkGt" checked/> Show GT (dashed)</label>
      <label><input type="checkbox" id="chkPred" checked/> Show YOLO+Track</label>
      <label><input type="checkbox" id="chkZones" checked/> L/C/R lines</label>
    </div>

    <div class="grid">
      <div>
        <div class="card">
          <canvas id="frameCanvas" width="640" height="360"></canvas>
          <div class="legend">
            <span><i class="swatch" style="background:#22c55e"></i>YOLO + ByteTrack prediction</span>
            <span><i class="swatch" style="background:#a78bfa"></i>SANPO panoptic GT (dashed)</span>
            <span><i class="swatch" style="background:#ef4444"></i>Failure: miss/false Stop</span>
            <span><i class="swatch" style="background:#f59e0b"></i>Wrong side / ID switch</span>
            <span><i class="swatch" style="background:#38bdf8"></i>Spoken utterance</span>
          </div>
          <div class="playback">
            <button id="btnPrev" title="Left Arrow">&laquo; Prev</button>
            <button id="btnPlay" title="Space">&#9654; Play</button>
            <button id="btnNext" title="Right Arrow">Next &raquo;</button>
            <label>Speed:
              <select id="speedSelect">
                <option value="0.5">0.5x</option>
                <option value="1" selected>1x (15 fps)</option>
                <option value="2">2x</option>
                <option value="4">4x</option>
              </select>
            </label>
            <span id="frameLabel" style="font-size:0.84rem;color:var(--muted)">Frame 0 / 0</span>
          </div>
          <div class="timeline-wrap">
            <input type="range" id="scrubber" min="0" max="0" value="0"/>
            <div class="timeline-markers" id="markers"></div>
          </div>
        </div>
      </div>

      <div>
        <div class="card">
          <h2>Current Frame Decision &amp; Speech</h2>
          <div class="kv" id="decisionKv"></div>
          <div class="speech-box" id="expectedSpeech">Expected (GT/proxy): —</div>
          <div class="speech-box spoken" id="actualSpeech">Actual Kotlin TTS: —</div>
        </div>

        <div class="card">
          <h2 id="tofTitle">Depth Proxy 8&times;8 (EXTERNAL_PROXY)</h2>
          <div id="tofArea" class="tof-grid"></div>
          <div id="tofNote" style="font-size:0.74rem;color:var(--muted);margin-top:6px"></div>
        </div>

        <div class="card">
          <h2>Annotate Frame (Dev Labels Only)</h2>
          <div style="display:flex;gap:6px;flex-wrap:wrap;margin-bottom:6px">
            <select id="annRisk">
              <option value="NONE">Expected: NONE (silent)</option>
              <option value="AWARENESS">Expected: AWARENESS</option>
              <option value="WARNING">Expected: WARNING</option>
              <option value="CRITICAL">Expected: CRITICAL (Stop)</option>
            </select>
            <select id="annSide">
              <option value="">Side: unspecified</option>
              <option value="LEFT">LEFT</option>
              <option value="CENTRE">CENTRE</option>
              <option value="RIGHT">RIGHT</option>
            </select>
          </div>
          <input type="text" id="annText" placeholder="Expected concise voice phrase (optional)" style="width:100%;margin-bottom:6px"/>
          <button id="btnSaveAnn">Save Independent Label</button>
          <span id="annStatus" style="font-size:0.78rem;color:var(--ok);margin-left:8px"></span>
        </div>
      </div>
    </div>

    <div class="card">
      <h2>Ground Truth vs Predictions (Current Frame)</h2>
      <div id="diffTable"></div>
    </div>
  </section>

  <!-- TAB 2: METRICS & TUNING -->
  <section id="tab-metrics" class="hidden">
    <div class="card">
      <h2>Baseline vs Resolution &amp; Tuning Comparison (Real YOLO26n + Kotlin Pipeline)</h2>
      <div style="overflow-x:auto" id="metricsTable"></div>
      <p style="font-size:0.78rem;color:var(--muted);margin-top:8px">
        All external video/proxy-depth metrics are temporally correlated across consecutive frames; Wilson/Clopper-Pearson bounds are optimistic lower bounds. Physical glasses, ToF, IMU, and Vivo phone end-to-audible latency remain <b>NOT_MEASURED</b>.
      </p>
    </div>
    <div class="card">
      <h2>Taxonomy Blind Spots (SANPO-Real Obstacles Not Named by COCO-80)</h2>
      <div id="blindSpotArea"></div>
    </div>
  </section>

  <!-- TAB 3: FAILURES -->
  <section id="tab-failures" class="hidden">
    <div class="card">
      <h2>Worst Failure Examples (Click any row to jump to Video Replay)</h2>
      <div style="overflow-x:auto" id="failuresTable"></div>
    </div>
  </section>

  <!-- TAB 4: CONFUSION MATRICES -->
  <section id="tab-confusion" class="hidden">
    <div class="card">
      <h2>Direction Confusion Matrix (LEFT / CENTRE / RIGHT)</h2>
      <div id="dirCmArea"></div>
    </div>
    <div class="card">
      <h2>Risk Severity Confusion Matrix (Expected Proxy Depth vs Actual Kotlin Hazard)</h2>
      <div id="riskCmArea"></div>
    </div>
    <div class="card">
      <h2>Class Confusion Matrix (SANPO Panoptic GT vs YOLO26n COCO Predictions)</h2>
      <div style="overflow-x:auto" id="clsCmArea"></div>
    </div>
  </section>
</main>

<script>
let summary = null;
let currentRun = null;
let sessionData = null;
let traceByFrame = {};
let frameIdx = 0;
let playTimer = null;
let currentImg = new Image();

document.querySelectorAll('nav button').forEach(btn => {
  btn.onclick = () => {
    document.querySelectorAll('nav button').forEach(b => b.classList.remove('active'));
    btn.classList.add('active');
    const tab = btn.dataset.tab;
    document.querySelectorAll('main section').forEach(s => s.classList.add('hidden'));
    document.getElementById('tab-' + tab).classList.remove('hidden');
  };
});

async function init() {
  const r = await fetch('/api/summary');
  summary = await r.json();
  document.getElementById('statusBadge').textContent =
    summary.runs.length ? `${summary.runs.length} runs | ${summary.total_sessions} sessions | ${summary.total_frames} frames` : 'No Phase 2 runs yet';

  const cfgSel = document.getElementById('cfgSelect');
  cfgSel.innerHTML = '';
  summary.runs.forEach((run, i) => {
    const o = document.createElement('option');
    o.value = run.config_id;
    o.textContent = `${run.config_id} [${run.mode}] (${run.partition})`;
    cfgSel.appendChild(o);
  });
  const sessSel = document.getElementById('sessSelect');
  sessSel.innerHTML = '';
  summary.sessions.forEach(s => {
    const o = document.createElement('option');
    o.value = s.session_id;
    o.textContent = `${s.session_id} (${s.frame_count}f, ${s.dev_partition}, GT=${s.gt_instance_total})`;
    sessSel.appendChild(o);
  });
  cfgSel.onchange = loadSelection;
  sessSel.onchange = loadSelection;

  renderMetricsTable();
  if (summary.runs.length > 0 && summary.sessions.length > 0) {
    await loadSelection();
  }
}

async function loadSelection() {
  stopPlay();
  const cfgId = document.getElementById('cfgSelect').value;
  const sid = document.getElementById('sessSelect').value;
  currentRun = summary.runs.find(x => x.config_id === cfgId) || summary.runs[0];
  const resp = await fetch(`/api/playback?config_id=${encodeURIComponent(cfgId)}&session_id=${encodeURIComponent(sid)}`);
  const data = await resp.json();
  sessionData = data.session;
  traceByFrame = {};
  (data.trace || []).forEach(t => { traceByFrame[t.frame_idx] = t; });
  frameIdx = 0;
  const scrub = document.getElementById('scrubber');
  scrub.max = Math.max(0, (sessionData.frames.length - 1));
  scrub.value = 0;
  renderMarkers();
  renderFailuresAndCms();
  showFrame(0);
}

function renderMarkers() {
  const wrap = document.getElementById('markers');
  wrap.innerHTML = '';
  if (!sessionData || !sessionData.frames.length) return;
  const n = sessionData.frames.length;
  sessionData.frames.forEach((fr, i) => {
    const t = traceByFrame[fr.frame_idx];
    if (!t) return;
    let color = null;
    if (t.hazard && t.hazard.risk_level === 'CRITICAL') color = '#ef4444';
    else if (t.audio_emitted) color = '#38bdf8';
    else if (t.detections && t.detections.some(d => d.track_id !== null) && fr.gt_instances.some(g => g.coco_aligned && g.p10_depth_m_proxy && g.p10_depth_m_proxy < 2.5)) color = null;
    const hasMiss = fr.gt_instances.some(g => g.coco_aligned && g.p10_depth_m_proxy && g.p10_depth_m_proxy < 2.5) && (!t.detections || t.detections.length === 0);
    if (hasMiss) color = '#ef4444';
    if (!color) return;
    const dot = document.createElement('div');
    dot.className = 't-dot';
    dot.style.left = `${(i / Math.max(1, n - 1)) * 100}%`;
    dot.style.background = color;
    dot.title = `Frame ${fr.frame_idx} (${fr.timestamp_ms} ms)` + (t.audio_message ? `: ${t.audio_message}` : '');
    dot.onclick = () => showFrame(i);
    wrap.appendChild(dot);
  });
}

function showFrame(idx) {
  if (!sessionData || !sessionData.frames.length) return;
  frameIdx = Math.max(0, Math.min(sessionData.frames.length - 1, idx));
  document.getElementById('scrubber').value = frameIdx;
  const fr = sessionData.frames[frameIdx];
  const tr = traceByFrame[fr.frame_idx] || null;
  document.getElementById('frameLabel').textContent =
    `Frame ${fr.frame_idx} / ${sessionData.frames.length - 1} | t=${fr.timestamp_ms} ms | luma=${fr.mean_luma} | blur=${fr.blur_var}`;

  currentImg = new Image();
  currentImg.onload = () => drawOverlay(fr, tr);
  currentImg.src = `/media/${sessionData.session_id}/${fr.frame_file}`;

  // Decision inspector
  const kv = document.getElementById('decisionKv');
  const hz = tr && tr.hazard ? tr.hazard : null;
  const dec = tr && tr.decision ? tr.decision : null;
  const risk = hz ? hz.risk_level : 'NONE';
  kv.innerHTML = [
    ['Mode / Provenance', tr ? `${tr.mode} (${tr.resolution}p)` : '—'],
    ['Risk Severity', `<span class="pill-${risk}">${risk}</span>`],
    ['Direction / Object', hz ? `${hz.direction || 'withheld'} / ${hz.object_label || 'depth-only'}` : '—'],
    ['Distance (mm)', hz && hz.distance_mm !== null ? `${hz.distance_mm} mm (${hz.distance_reliable ? 'associated' : 'unassociated'})` : 'UNAVAILABLE'],
    ['Assoc. Reason', hz ? hz.association_reason : '—'],
    ['SM Lifecycle', dec ? `${dec.lifecycle} | shouldSpeak=${dec.should_speak}` : '—'],
    ['Suppression', dec && dec.suppression_reason ? dec.suppression_reason : 'none'],
    ['Audio Status', tr ? tr.audio_status : '—'],
    ['Shadow 2D Note', tr && tr.shadow_note ? tr.shadow_note : 'n/a'],
    ['Latency (desktop)', tr ? `YOLO=${tr.inference_ms_desktop} ms | Kotlin=${tr.pipeline_ms_jvm} ms` : '—'],
  ].map(([k, v]) => `<div class="k">${k}</div><div>${v}</div>`).join('');

  // Expected vs Actual speech
  const closestGt = fr.gt_instances.find(g => g.p10_depth_m_proxy !== null);
  let expStr = 'Silence (no GT obstacle < 2.0 m proxy depth)';
  if (closestGt && closestGt.p10_depth_m_proxy < 0.5) expStr = `CRITICAL: Stop. ${closestGt.label} ${closestGt.direction} (~${closestGt.p10_depth_m_proxy} m proxy)`;
  else if (closestGt && closestGt.p10_depth_m_proxy < 1.0) expStr = `WARNING: Caution ${closestGt.label} ${closestGt.direction} (~${closestGt.p10_depth_m_proxy} m proxy)`;
  else if (closestGt && closestGt.p10_depth_m_proxy < 2.0) expStr = `AWARENESS: ${closestGt.label} ${closestGt.direction} (~${closestGt.p10_depth_m_proxy} m proxy)`;
  document.getElementById('expectedSpeech').textContent = `Expected (proxy GT): ${expStr}`;

  const actEl = document.getElementById('actualSpeech');
  actEl.className = 'speech-box ' + (tr && tr.audio_emitted ? (risk === 'CRITICAL' ? 'crit' : 'spoken') : '');
  actEl.textContent = tr && tr.audio_emitted
    ? `Actual Kotlin TTS SPOKE: "${tr.audio_message}"`
    : `Actual Kotlin TTS: [SILENT] (${tr ? tr.audio_status : 'no trace'})`;

  // ToF 8x8 heatmap
  const tofArea = document.getElementById('tofArea');
  const tofNote = document.getElementById('tofNote');
  if (tr && tr.mode === 'EXTERNAL_PROXY_DEPTH' && fr.tof_8x8_mm_proxy) {
    document.getElementById('tofTitle').textContent = '8x8 Depth Grid (EXTERNAL_PROXY Stereo — NOT physical VL53L5CX)';
    tofArea.innerHTML = fr.tof_8x8_mm_proxy.map(mm => {
      if (mm >= 65535) return `<div class="tof-cell" style="background:#334155">INV</div>`;
      const bg = mm < 500 ? '#dc2626' : mm < 1000 ? '#d97706' : mm < 2000 ? '#0284c7' : '#15803d';
      return `<div class="tof-cell" style="background:${bg}">${mm}</div>`;
    }).join('');
    tofNote.textContent = tr.tof_summary
      ? `L=${tr.tof_summary.left_mm ?? '—'} | C=${tr.tof_summary.centre_mm ?? '—'} | R=${tr.tof_summary.right_mm ?? '—'} mm | valid=${tr.tof_summary.valid_zones}/64 | closing=${tr.tof_summary.max_closing_mps} m/s`
      : '';
  } else {
    document.getElementById('tofTitle').textContent = 'Depth Sensor: UNAVAILABLE (VIDEO_ONLY mode)';
    tofArea.innerHTML = '';
    tofNote.textContent = 'VIDEO_ONLY mode provides zero depth or IMU measurements to the Kotlin pipeline.';
  }

  // Diff table
  const gtRows = fr.gt_instances.map(g =>
    `<tr><td>GT (${g.coco_aligned ? 'COCO-aligned' : 'Blind spot'})</td><td>${g.label} #${g.instance_id}</td><td>${g.direction}</td><td>${g.p10_depth_m_proxy !== null ? g.p10_depth_m_proxy + ' m proxy' : '—'}</td></tr>`
  ).join('');
  const predRows = (tr && tr.detections ? tr.detections : []).map(d =>
    `<tr><td>PRED (YOLO+Track)</td><td>${d.label} ${(d.conf*100).toFixed(0)}% [ID=${d.track_id ?? '—'}]</td><td>${d.direction}</td><td>${d.dist_mm !== null ? d.dist_mm + ' mm (' + (d.dist_certain ? 'certain' : 'uncert') + ')' : '—'}</td></tr>`
  ).join('');
  document.getElementById('diffTable').innerHTML =
    `<table><thead><tr><th>Source</th><th>Class / ID</th><th>Side</th><th>Distance</th></tr></thead><tbody>${gtRows}${predRows || '<tr><td colspan="4">No predictions</td></tr>'}</tbody></table>`;
}

function drawOverlay(fr, tr) {
  const cv = document.getElementById('frameCanvas');
  const ctx = cv.getContext('2d');
  ctx.clearRect(0, 0, cv.width, cv.height);
  ctx.drawImage(currentImg, 0, 0, cv.width, cv.height);

  if (document.getElementById('chkZones').checked) {
    ctx.save();
    ctx.strokeStyle = 'rgba(255,255,255,0.45)';
    ctx.setLineDash([4, 4]);
    [0.333, 0.667].forEach(x => {
      ctx.beginPath(); ctx.moveTo(x * cv.width, 0); ctx.lineTo(x * cv.width, cv.height); ctx.stroke();
    });
    ctx.restore();
  }

  if (document.getElementById('chkGt').checked && fr.gt_instances) {
    ctx.save();
    ctx.setLineDash([6, 4]);
    ctx.lineWidth = 2;
    ctx.font = '11px system-ui';
    fr.gt_instances.forEach(g => {
      const [x1, y1, x2, y2] = g.box;
      ctx.strokeStyle = g.coco_aligned ? '#a78bfa' : '#94a3b8';
      ctx.strokeRect(x1*cv.width, y1*cv.height, (x2-x1)*cv.width, (y2-y1)*cv.height);
      const lbl = `GT:${g.label}${g.p10_depth_m_proxy ? ' ' + g.p10_depth_m_proxy + 'm' : ''}`;
      ctx.fillStyle = 'rgba(15,23,42,0.78)';
      ctx.fillRect(x1*cv.width, Math.max(0, y2*cv.height - 14), ctx.measureText(lbl).width + 6, 14);
      ctx.fillStyle = '#ddd6fe';
      ctx.fillText(lbl, x1*cv.width + 3, Math.max(11, y2*cv.height - 3));
    });
    ctx.restore();
  }

  if (document.getElementById('chkPred').checked && tr && tr.detections) {
    ctx.save();
    ctx.lineWidth = 2.5;
    ctx.font = 'bold 12px system-ui';
    tr.detections.forEach(d => {
      const [x1, y1, x2, y2] = d.box;
      ctx.strokeStyle = d.dist_certain ? '#f59e0b' : '#22c55e';
      ctx.strokeRect(x1*cv.width, y1*cv.height, (x2-x1)*cv.width, (y2-y1)*cv.height);
      const lbl = `${d.label} ${(d.conf*100).toFixed(0)}% #${d.track_id ?? '-'} ${d.direction[0]}` + (d.dist_mm ? ` ${d.dist_mm}mm` : '');
      const tw = ctx.measureText(lbl).width;
      const ty = Math.max(14, y1*cv.height);
      ctx.fillStyle = 'rgba(2,6,23,0.85)';
      ctx.fillRect(x1*cv.width, ty - 14, tw + 8, 16);
      ctx.fillStyle = '#bbf7d0';
      ctx.fillText(lbl, x1*cv.width + 4, ty - 2);
    });
    ctx.restore();
  }
}

function renderMetricsTable() {
  if (!summary || !summary.runs.length) return;
  const rows = summary.runs.map(r => `<tr>
    <td><b>${r.config_id}</b></td>
    <td>${r.mode}</td>
    <td>${r.partition}</td>
    <td>${r.resolution}</td>
    <td>${r.low_light_mode}</td>
    <td>${r.total_frames}</td>
    <td>${r.detection.precision}</td>
    <td>${r.detection.recall}</td>
    <td>${r.detection.f1}</td>
    <td>${r.detection.map50_aligned}</td>
    <td>${r.tracking.id_switches}</td>
    <td>${r.guidance.audio_emitted_count}</td>
    <td>${r.guidance.repeated_noncritical}</td>
    <td>${r.guidance.false_stops}</td>
    <td>${r.guidance.unsupported_claims_count}</td>
    <td>${r.latency.inference_p50_ms_desktop} / ${r.latency.inference_p95_ms_desktop}</td>
    <td>${r.latency.kotlin_pipeline_p50_ms_jvm}</td>
  </tr>`).join('');
  document.getElementById('metricsTable').innerHTML = `<table>
    <thead><tr>
      <th>Config</th><th>Mode</th><th>Split</th><th>Res</th><th>Low-Light</th><th>Frames</th>
      <th>Prec</th><th>Rec</th><th>F1</th><th>mAP@0.5</th><th>ID Sw</th>
      <th>Spoken</th><th>Repeat</th><th>False Stop</th><th>Unsupp.</th>
      <th>YOLO p50/p95 ms</th><th>Kotlin p50 ms</th>
    </tr></thead><tbody>${rows}</tbody></table>`;

  const bs = summary.runs[0].taxonomy_blind_spots;
  document.getElementById('blindSpotArea').innerHTML =
    `<p style="font-size:0.84rem">${bs.note} Total non-COCO GT instances in first run: <b>${bs.total_non_coco_gt_instances}</b></p>` +
    `<table><thead><tr><th>SANPO Class</th><th>Instances</th></tr></thead><tbody>` +
    Object.entries(bs.by_class).map(([k, v]) => `<tr><td>${k}</td><td>${v}</td></tr>`).join('') + `</tbody></table>`;
}

function renderMatrix(elId, obj) {
  const keys = Object.keys(obj || {});
  if (!keys.length) { document.getElementById(elId).innerHTML = '<p>No entries.</p>'; return; }
  const cols = Array.from(new Set(keys.flatMap(k => Object.keys(obj[k])))).sort();
  const body = keys.map(r => `<tr><th>${r}</th>` + cols.map(c => `<td>${obj[r][c] || 0}</td>`).join('') + `</tr>`).join('');
  document.getElementById(elId).innerHTML = `<table><thead><tr><th>GT \\ Pred</th>${cols.map(c=>`<th>${c}</th>`).join('')}</tr></thead><tbody>${body}</tbody></table>`;
}

function renderFailuresAndCms() {
  if (!currentRun) return;
  const frows = (currentRun.worst_failures || []).map(f => `<tr style="cursor:pointer" onclick="jumpToFailure('${f.session_id}', ${f.frame_idx})">
    <td>${f.severity}</td><td>${f.type}</td><td>${f.session_id}</td><td>${f.frame_idx}</td><td>${f.timestamp_ms}</td><td>${f.detail}</td>
  </tr>`).join('');
  document.getElementById('failuresTable').innerHTML = frows
    ? `<table><thead><tr><th>Sev</th><th>Type</th><th>Session</th><th>Frame</th><th>ts (ms)</th><th>Detail</th></tr></thead><tbody>${frows}</tbody></table>`
    : '<p>No failures recorded for this run.</p>';

  renderMatrix('dirCmArea', currentRun.confusion_matrices.direction_confusion);
  renderMatrix('riskCmArea', currentRun.confusion_matrices.risk_confusion);
  renderMatrix('clsCmArea', currentRun.confusion_matrices.class_confusion);
}

async function jumpToFailure(sid, fidx) {
  document.querySelector('nav button[data-tab="replay"]').click();
  document.getElementById('sessSelect').value = sid;
  await loadSelection();
  const pos = sessionData.frames.findIndex(f => f.frame_idx === fidx);
  if (pos >= 0) showFrame(pos);
}

function stopPlay() {
  if (playTimer) { clearInterval(playTimer); playTimer = null; }
  document.getElementById('btnPlay').innerHTML = '&#9654; Play';
}

document.getElementById('btnPlay').onclick = () => {
  if (playTimer) { stopPlay(); return; }
  const spd = parseFloat(document.getElementById('speedSelect').value);
  const fps = (sessionData ? sessionData.fps : 15) * spd;
  document.getElementById('btnPlay').innerHTML = '&#10074;&#10074; Pause';
  playTimer = setInterval(() => {
    if (frameIdx >= sessionData.frames.length - 1) stopPlay();
    else showFrame(frameIdx + 1);
  }, Math.max(25, Math.round(1000 / fps)));
};
document.getElementById('btnPrev').onclick = () => { stopPlay(); showFrame(frameIdx - 1); };
document.getElementById('btnNext').onclick = () => { stopPlay(); showFrame(frameIdx + 1); };
document.getElementById('scrubber').oninput = e => { stopPlay(); showFrame(parseInt(e.target.value, 10)); };
['chkGt', 'chkPred', 'chkZones'].forEach(id => {
  document.getElementById(id).onchange = () => { if (sessionData) drawOverlay(sessionData.frames[frameIdx], traceByFrame[sessionData.frames[frameIdx].frame_idx]); };
});
document.addEventListener('keydown', e => {
  if (e.target.tagName === 'INPUT' || e.target.tagName === 'TEXTAREA') return;
  if (e.code === 'Space') { e.preventDefault(); document.getElementById('btnPlay').click(); }
  if (e.code === 'ArrowRight') showFrame(frameIdx + 1);
  if (e.code === 'ArrowLeft') showFrame(frameIdx - 1);
});

document.getElementById('btnSaveAnn').onclick = async () => {
  if (!sessionData) return;
  const fr = sessionData.frames[frameIdx];
  const payload = {
    session_id: sessionData.session_id,
    frame_idx: fr.frame_idx,
    timestamp_ms: fr.timestamp_ms,
    expected_risk: document.getElementById('annRisk').value,
    expected_side: document.getElementById('annSide').value,
    expected_phrase: document.getElementById('annText').value.trim(),
    split: sessionData.dev_partition,
  };
  const resp = await fetch('/api/annotate', {
    method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(payload)
  });
  const res = await resp.json();
  document.getElementById('annStatus').textContent = res.ok ? 'Saved to human_labels.jsonl' : ('Error: ' + res.error);
};

init();
</script>
</body>
</html>
"""


def start(repo_root: Path, port: int = PORT) -> None:
    seq_root = repo_root / "validation" / "data" / "sanpo_sequences"
    phase2_dir = repo_root / "validation" / "runs" / "phase2"
    labels_file = repo_root / "validation" / "data" / "labels" / "human_labels.jsonl"

    class Handler(http.server.BaseHTTPRequestHandler):
        def log_message(self, format: str, *args: Any) -> None:
            return  # keep console clean

        def _send_json(self, obj: Any, code: int = 200) -> None:
            raw = json.dumps(obj).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self) -> None:
            parsed = urllib.parse.urlparse(self.path)
            path = parsed.path
            qs = urllib.parse.parse_qs(parsed.query)

            if path in ("/", "/index.html"):
                raw = HTML_PAGE.encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)
                return

            if path == "/api/summary":
                summary_file = phase2_dir / "phase2_summary.json"
                runs = []
                if summary_file.exists():
                    runs = json.loads(summary_file.read_text(encoding="utf-8")).get("runs", [])
                sessions = []
                total_frames = 0
                manifest_file = seq_root / "manifest.json"
                if manifest_file.exists():
                    m = json.loads(manifest_file.read_text(encoding="utf-8"))
                    sessions = m.get("sessions", [])
                    total_frames = m.get("total_frames", 0)
                self._send_json({"runs": runs, "sessions": sessions, "total_sessions": len(sessions), "total_frames": total_frames})
                return

            if path == "/api/playback":
                cfg_id = qs.get("config_id", [""])[0]
                sid = qs.get("session_id", [""])[0]
                sd = seq_root / sid / "session_data.json"
                if not sd.exists():
                    self._send_json({"error": "Session not found"}, 404)
                    return
                sdata = json.loads(sd.read_text(encoding="utf-8"))
                trace_rows = []
                summary_file = phase2_dir / "phase2_summary.json"
                if summary_file.exists():
                    runs = json.loads(summary_file.read_text(encoding="utf-8")).get("runs", [])
                    match = next((r for r in runs if r["config_id"] == cfg_id), None)
                    if match and match.get("trace_file"):
                        tf = Path(match["trace_file"])
                        if not tf.is_absolute():
                            tf = repo_root / tf
                        if tf.exists():
                            with tf.open("r", encoding="utf-8") as fh:
                                for ln in fh:
                                    if f'"{sid}"' in ln:
                                        row = json.loads(ln)
                                        if row.get("session_id") == sid:
                                            trace_rows.append(row)
                self._send_json({"session": sdata, "trace": trace_rows})
                return

            if path.startswith("/media/"):
                rel = urllib.parse.unquote(path[len("/media/"):]).lstrip("/")
                target = (seq_root / rel).resolve()
                if not str(target).startswith(str(seq_root.resolve())) or not target.is_file():
                    self.send_error(404)
                    return
                ctype = mimetypes.guess_type(str(target))[0] or "application/octet-stream"
                data = target.read_bytes()
                self.send_response(200)
                self.send_header("Content-Type", ctype)
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)
                return

            self.send_error(404)

        def do_POST(self) -> None:
            if self.path != "/api/annotate":
                self.send_error(404)
                return
            ln = int(self.headers.get("Content-Length", "0"))
            body = json.loads(self.rfile.read(ln).decode("utf-8"))
            if str(body.get("split", "")).lower() in ("sealed", "test", "locked", "final"):
                self._send_json({"ok": False, "error": "Cannot annotate sealed/test split."}, 400)
                return
            labels_file.parent.mkdir(parents=True, exist_ok=True)
            with labels_file.open("a", encoding="utf-8") as fh:
                fh.write(json.dumps(body) + "\n")
            self._send_json({"ok": True})

    socketserver.TCPServer.allow_reuse_address = True
    chosen_port = None
    httpd = None
    for candidate in range(port, port + 10):
        try:
            httpd = socketserver.TCPServer(("127.0.0.1", candidate), Handler)
            chosen_port = candidate
            break
        except OSError:
            continue
    if httpd is None or chosen_port is None:
        raise RuntimeError(f"Could not bind dashboard server on ports {port}..{port+9}")
    with httpd:
        print(f"SmartVision Phase 2 Visual Dashboard running at http://127.0.0.1:{chosen_port}/ (Ctrl+C to stop)", flush=True)
        httpd.serve_forever()


if __name__ == "__main__":
    start(Path(__file__).resolve().parents[2])
