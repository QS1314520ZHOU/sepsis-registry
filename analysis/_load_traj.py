# -*- coding: utf-8 -*-
import json
from pathlib import Path

# Load trajectory latest
p = Path(r"D:\sepsis-registry\analysis\_latest_traj.json")
if not p.exists():
    raise SystemExit("missing traj json")
t = p.read_text(encoding="utf-8-sig").strip()
if t.startswith("﻿"):
    t = t[1:]
try:
    d = json.loads(t)
except Exception:
    i = t.find("{")
    d = json.loads(t[i:])
if isinstance(d, str):
    d = json.loads(d)
print("type", type(d).__name__)
if isinstance(d, dict):
    print("keys", sorted(d.keys())[:30])
    print("pca", len(d.get("pca_points") or []))
    print("profiles", d.get("class_profiles"))
    sr = d.get("sofa_rebuild") or {}
    print("sofa_classes", sr.get("classes"))
    e = d.get("early24h_prediction") or {}
    print("roc", len(e.get("roc") or []), "auc", e.get("highest_late_vital_burden_auc"))
    print("multi", [(m.get("time_hours"), m.get("accuracy"), m.get("highest_late_vital_burden_auc")) for m in (d.get("multi_timepoint") or [])])
    print("imp", (d.get("feature_importance") or [])[:6])
    print("perm", (d.get("permutation_importance") or [])[:6])
    print("bic", d.get("bic_comparison"))
    # normalize save
    p.write_text(json.dumps(d, ensure_ascii=False), encoding="utf-8")
    print("saved")
else:
    print("not dict", d)
