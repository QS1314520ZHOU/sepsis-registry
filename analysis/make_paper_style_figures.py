# -*- coding: utf-8 -*-
"""Closer recreation of paper Fig.2 / Fig.3 using local pilot data."""
import csv
import json
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

plt.rcParams.update({
    "font.family": "DejaVu Sans",
    "font.size": 10,
    "axes.titlesize": 11,
    "axes.labelsize": 10,
    "legend.fontsize": 8,
    "figure.dpi": 150,
    "savefig.dpi": 220,
    "savefig.bbox": "tight",
})

OUT = Path(r"D:\sepsis-registry\analysis\figures")
OUT.mkdir(parents=True, exist_ok=True)

# Nature-ish palette
GREEN, ORANGE, RED = "#2E8B57", "#E67E22", "#C0392B"
BLUE = "#1F77B4"
COLORS = [GREEN, ORANGE, RED, "#7C3AED", "#888888"]
MARKERS = ["o", "s", "^", "D", "v"]

traj = json.loads(Path(r"D:\sepsis-registry\analysis\_latest_traj.json").read_text(encoding="utf-8"))
profiles = traj["class_profiles"]
pca = traj.get("pca_points") or []
roc = (traj.get("early24h_prediction") or {}).get("roc") or []
multi = traj.get("multi_timepoint") or []
imp = traj.get("feature_importance") or []
perm = traj.get("permutation_importance") or []
bic = traj.get("bic_comparison") or []
sofa_cls = ((traj.get("sofa_rebuild") or {}).get("classes")) or []
auc_main = (traj.get("early24h_prediction") or {}).get("highest_late_vital_burden_auc") or 0
sel_k = traj.get("selected_k", 3)

cluster_z = {}
with open(r"D:\sepsis-registry\analysis\cluster_profiles_zscore.csv", encoding="utf-8-sig") as f:
    for row in csv.DictReader(f):
        cluster_z[int(row["cluster"])] = row

def cc(i):
    return COLORS[i % len(COLORS)]

# ===================== FIGURE 2 =====================
fig = plt.figure(figsize=(13.5, 12.5))
gs = fig.add_gridspec(3, 3, height_ratios=[1.05, 1.15, 0.65], hspace=0.42, wspace=0.28)

# --- a PCA (markers like paper) ---
ax = fig.add_subplot(gs[0, 0])
for cls in sorted({p["class"] for p in pca}):
    xs = [p["x"] for p in pca if p["class"] == cls]
    ys = [p["y"] for p in pca if p["class"] == cls]
    ax.scatter(xs, ys, s=36, c=cc(cls - 1), marker=MARKERS[(cls - 1) % 5],
               alpha=0.85, label=f"Class {cls}", edgecolors="white", linewidths=0.4)
ax.set_xlabel("Principal Component 1")
ax.set_ylabel("Principal Component 2")
ax.set_title("a. PCA: Trajectory Separation")
ax.axhline(0, color="#D1D5DB", lw=0.7)
ax.axvline(0, color="#D1D5DB", lw=0.7)
ax.legend(frameon=False, loc="upper right", fontsize=8)
ax.set_facecolor("#FAFAFA")

# --- b SOFA trajectories with shaded bands ---
ax = fig.add_subplot(gs[0, 1])
# continuous-ish: interpolate 0→60 with slight curve using early/late
xs_line = np.linspace(3, 60, 20)
for i, c in enumerate(sofa_cls):
    y0 = c.get("mean_sofa_0_6h")
    y1 = c.get("mean_sofa_48_72h")
    if y0 is None or y1 is None:
        continue
    # linear in hours between window midpoints
    ys = y0 + (y1 - y0) * (xs_line - 3) / (60 - 3)
    ax.plot(xs_line, ys, color=cc(i), lw=2.6, label=f"C{c['class']} (n={c['n']})")
    ax.fill_between(xs_line, ys - 0.35, ys + 0.35, color=cc(i), alpha=0.15, linewidth=0)
    ax.plot([3, 60], [y0, y1], marker=MARKERS[i], ms=8, color=cc(i), linestyle="none")
ax.set_xlabel("Hours from T0 (window midpoint)")
ax.set_ylabel("Mean SOFA")
ax.set_title("b. Rebuilt SOFA Trajectories")
ax.legend(frameon=False, fontsize=7.5, loc="best")
ax.grid(axis="y", alpha=0.3)
ax.set_facecolor("#FAFAFA")

# --- c Distribution (paper Fig.2d style, bottom of top row for now) ---
ax = fig.add_subplot(gs[0, 2])
names = [f"Class {p['class']}" for p in profiles]
fracs = [100 * p["training_fraction"] for p in profiles]
y = np.arange(len(names))
ax.barh(y, fracs, color=[cc(i) for i in range(len(names))], height=0.62,
        edgecolor="white")
ax.set_yticks(y)
ax.set_yticklabels(names)
ax.invert_yaxis()
ax.set_xlabel("% of training cohort")
ax.set_title("d. Distribution among Trajectory Groups")
for i, v in enumerate(fracs):
    ax.text(v + 1.0, i, f"{v:.1f}%", va="center", fontsize=10, fontweight="bold")
ax.set_xlim(0, max(fracs) * 1.22 if fracs else 50)
ax.grid(axis="x", alpha=0.3)
ax.set_facecolor("#FAFAFA")

# --- multi-panel vitals (paper Fig.2c style) 2 rows ---
vitals = [
    ("HR", "Heart Rate (z)"),
    ("RR", "Respiratory Rate (z)"),
    ("MAP", "MAP (z)"),
    ("SpO2", "O₂ Saturation (z)"),
]
windows = ["0_6h", "6_24h", "24_48h", "48_72h"]
xw = np.array([3.0, 15.0, 36.0, 60.0])
# SOFA panel in multi-row too for paper parity
ax = fig.add_subplot(gs[1, 0])
for i, c in enumerate(sofa_cls):
    y0, y1 = c.get("mean_sofa_0_6h"), c.get("mean_sofa_48_72h")
    if y0 is None or y1 is None:
        continue
    ys = np.linspace(y0, y1, 4)
    ax.plot(xw, ys, marker=MARKERS[i], ms=6, lw=2.2, color=cc(i),
            label=f"C{c['class']}")
ax.set_xlabel("Hours"); ax.set_ylabel("SOFA Score")
ax.set_title("SOFA"); ax.legend(frameon=False, fontsize=7)
ax.grid(alpha=0.25); ax.set_facecolor("#FAFAFA")

for vi, (vkey, vlabel) in enumerate(vitals):
    ax = fig.add_subplot(gs[1, vi + 1] if vi < 2 else gs[2, vi - 2])
    # first two vitals in row1 remaining slots - actually row1 has 3 slots used by a,b,d
    # Put4 vitals in row2 (3 slots) + row3 - rearrange:
    pass

# Clear unused approach: row2 = 3 vitals, row3 = SpO2 + early-late + BIC
# But gs[1,:] already has SOFA at [1,0]. Put HR,RR at [1,1],[1,2]
# row2: MAP, SpO2, early-late; drop separate BIC or put BIC in place of something

# Rebuild clean: close and redo layout
plt.close(fig)

fig = plt.figure(figsize=(13.5, 13.5))
gs = fig.add_gridspec(4, 3, height_ratios=[1.0, 1.0, 1.0, 0.55], hspace=0.55, wspace=0.28)

# Row0: a PCA | b SOFA | c (empty for distribution later)
ax = fig.add_subplot(gs[0, 0])
for cls in sorted({p["class"] for p in pca}):
    xs = [p["x"] for p in pca if p["class"] == cls]
    ys = [p["y"] for p in pca if p["class"] == cls]
    ax.scatter(xs, ys, s=34, c=cc(cls - 1), marker=MARKERS[(cls - 1) % 5],
               alpha=0.85, label=f"Class {cls}", edgecolors="white", linewidths=0.4)
ax.set_xlabel("PC1"); ax.set_ylabel("PC2")
ax.set_title("a. PCA: Trajectory Separation")
ax.axhline(0, color="#D1D5DB", lw=0.7); ax.axvline(0, color="#D1D5DB", lw=0.7)
ax.legend(frameon=False, fontsize=8, loc="upper right")
ax.set_facecolor("#FAFAFA")

ax = fig.add_subplot(gs[0, 1])
xs_line = np.linspace(3, 60, 24)
for i, c in enumerate(sofa_cls):
    y0, y1 = c.get("mean_sofa_0_6h"), c.get("mean_sofa_48_72h")
    if y0 is None or y1 is None:
        continue
    ys = y0 + (y1 - y0) * (xs_line - 3) / 57.0
    ax.plot(xs_line, ys, color=cc(i), lw=2.6, label=f"C{c['class']} n={c['n']}")
    ax.fill_between(xs_line, ys - 0.35, ys + 0.35, color=cc(i), alpha=0.15, linewidth=0)
    ax.plot([3, 60], [y0, y1], marker=MARKERS[i], ms=8, color=cc(i), ls="none")
ax.set_xlabel("Hours from T0"); ax.set_ylabel("Mean SOFA")
ax.set_title("b. Rebuilt SOFA Trajectories")
ax.legend(frameon=False, fontsize=7.5)
ax.grid(axis="y", alpha=0.3); ax.set_facecolor("#FAFAFA")

ax = fig.add_subplot(gs[0, 2])
names = [f"Class {p['class']}" for p in profiles]
fracs = [100 * p["training_fraction"] for p in profiles]
y = np.arange(len(names))
ax.barh(y, fracs, color=[cc(i) for i in range(len(names))], height=0.62, edgecolor="white")
ax.set_yticks(y); ax.set_yticklabels(names); ax.invert_yaxis()
ax.set_xlabel("% of training cohort")
ax.set_title("d. Distribution among Trajectory Groups")
for i, v in enumerate(fracs):
    ax.text(v + 1.0, i, f"{v:.1f}%", va="center", fontsize=10, fontweight="bold")
ax.set_xlim(0, max(fracs) * 1.22 if fracs else 50)
ax.grid(axis="x", alpha=0.3); ax.set_facecolor("#FAFAFA")

# Row1: HR, RR, MAP
for vi, (vkey, vlabel) in enumerate(vitals[:3]):
    ax = fig.add_subplot(gs[1, vi])
    for cl in sorted(cluster_z):
        row = cluster_z[cl]
        ys = [float(row[f"{vkey}_{w}_mean"]) for w in windows]
        ax.plot(xw, ys, marker=MARKERS[(cl - 1) % 5], ms=5.5, lw=2.2,
                color=cc(cl - 1), label=f"Group {cl}")
    ax.set_xlabel("Hours"); ax.set_ylabel(vlabel)
    ax.set_title(vlabel.replace(" (z)", ""))
    ax.axhline(0, color="#D1D5DB", lw=0.7, ls="--")
    ax.legend(frameon=False, fontsize=7); ax.grid(alpha=0.25)
    ax.set_facecolor("#FAFAFA")

# Row2: SpO2, Early→Late, BIC
ax = fig.add_subplot(gs[2, 0])
for cl in sorted(cluster_z):
    row = cluster_z[cl]
    ys = [float(row[f"SpO2_{w}_mean"]) for w in windows]
    ax.plot(xw, ys, marker=MARKERS[(cl - 1) % 5], ms=5.5, lw=2.2,
            color=cc(cl - 1), label=f"Group {cl}")
ax.set_xlabel("Hours"); ax.set_ylabel("O₂ Saturation (z)")
ax.set_title("O₂ Saturation")
ax.axhline(0, color="#D1D5DB", lw=0.7, ls="--")
ax.legend(frameon=False, fontsize=7); ax.grid(alpha=0.25)
ax.set_facecolor("#FAFAFA")

ax = fig.add_subplot(gs[2, 1])
for i, p in enumerate(profiles):
    ax.plot([3, 60], [p["early_oriented_vital_z"], p["late_oriented_vital_z"]],
            marker=MARKERS[i], ms=7, lw=2.5, color=cc(i),
            label=f"C{p['class']} Δ={p['late_minus_early_z']:+.2f}")
ax.set_xticks([3, 60]); ax.set_xticklabels(["0–6h", "48–72h"])
ax.set_ylabel("Oriented vital burden (Z)")
ax.set_title("Early → Late burden (GMM)")
ax.axhline(0, color="#D1D5DB", lw=0.7, ls="--")
ax.legend(frameon=False, fontsize=7.5); ax.grid(axis="y", alpha=0.25)
ax.set_facecolor("#FAFAFA")

ax = fig.add_subplot(gs[2, 2])
if bic:
    ks = [m["k"] for m in bic]
    bics = [m["bic"] for m in bic]
    ax.plot(ks, bics, marker="o", color=BLUE, lw=2.2)
    for k, b in zip(ks, bics):
        if k == sel_k:
            ax.scatter([k], [b], s=110, facecolors="none", edgecolors=BLUE, lw=2.2)
            ax.annotate("prespecified", (k, b), textcoords="offset points",
                        xytext=(10, 10), fontsize=8, color=BLUE)
    ax.set_xlabel("K"); ax.set_ylabel("BIC")
    ax.set_title("Model selection (lower better)")
    ax.grid(alpha=0.25); ax.set_facecolor("#FAFAFA")

# Row3 footer note
ax = fig.add_subplot(gs[3, :])
ax.axis("off")
ax.text(0.5, 0.5,
        "Local vital-sign trajectory pilot · PCA / SOFA rebuild / windowed vital patterns / distribution / BIC\n"
        "NOT a reproduction of SOFA-GBTM paper groups (Rapid/Slow/Deterioration); mortality shown for rebuilt SOFA classes only.",
        ha="center", va="center", fontsize=9, color="#374151",
        bbox=dict(boxstyle="round,pad=0.5", facecolor="#F3F4F6", edgecolor="#E5E7EB"))

fig.suptitle("Figure 2-style: Local sepsis trajectory analysis", fontsize=13, fontweight="bold", y=0.995)
fig.savefig(OUT / "fig2_local_trajectory_style.png")
fig.savefig(OUT / "fig2_local_trajectory_style.pdf")
plt.close(fig)
print("fig2 ok")

# ===================== FIGURE 3 =====================
fig, axes = plt.subplots(1, 3, figsize=(13.5, 4.4))

# a ROC
ax = axes[0]
# sort multi for consistent colors
order = sorted(multi, key=lambda m: m.get("time_hours") or 0)
# always draw main 24h from early24h roc first if present
if roc:
    ax.plot([p["fpr"] for p in roc], [p["tpr"] for p in roc],
            color=BLUE, lw=2.4, label=f"0–24h (AUC={auc_main:.2f})")
for m in order:
    th = m.get("time_hours")
    mroc = m.get("roc") or []
    if not mroc or th == 24:
        continue
    col = {6: ORANGE, 48: GREEN}.get(th, "#888")
    ax.plot([p["fpr"] for p in mroc], [p["tpr"] for p in mroc],
            color=col, lw=2.0,
            label=f"0–{th}h (AUC={m.get('highest_late_vital_burden_auc') or 0:.2f})")
ax.plot([0, 1], [0, 1], ls="--", color="#9CA3AF", lw=1.2, label="Chance (AUC=0.50)")
ax.set_xlabel("False Positive Rate")
ax.set_ylabel("True Positive Rate")
ax.set_title("a. ROC Curves")
ax.legend(frameon=False, fontsize=7.5, loc="lower right")
ax.set_xlim(-0.02, 1.02); ax.set_ylim(-0.02, 1.02)
ax.grid(alpha=0.2); ax.set_facecolor("#FAFAFA")

# b Precision-Recall curves (paper Fig.3b style)
ax = axes[1]
main_pr = (traj.get("early24h_prediction") or {}).get("pr") or []
if main_pr:
    ax.plot([p["recall"] for p in main_pr], [p["precision"] for p in main_pr],
            color=BLUE, lw=2.4,
            label=f"0–24h (AUPRC={(traj.get('early24h_prediction') or {}).get('auprc') or 0:.2f})")
for m in order:
    th = m.get("time_hours")
    mpr = m.get("pr") or []
    if not mpr or th == 24:
        continue
    col = {6: ORANGE, 48: GREEN}.get(th, "#888")
    ax.plot([p["recall"] for p in mpr], [p["precision"] for p in mpr],
            color=col, lw=2.0,
            label=f"0–{th}h (AUPRC={m.get('auprc') or 0:.2f})")
# chance line: prevalence approx from last precision at recall=1
if main_pr:
    base = main_pr[-1].get("precision") or 0.43
    ax.axhline(base, ls="--", color="#9CA3AF", lw=1.2,
               label=f"Chance (≈{base:.2f})")
ax.set_xlabel("Recall")
ax.set_ylabel("Precision")
ax.set_title("b. Precision–Recall Curves")
ax.legend(frameon=False, fontsize=7.5, loc="upper right")
ax.set_xlim(-0.02, 1.02); ax.set_ylim(0, 1.05)
ax.grid(alpha=0.2); ax.set_facecolor("#FAFAFA")

# c feature importance
ax = axes[2]
items = sorted(perm or imp, key=lambda x: x.get("importance") or 0, reverse=True)[:10]
if items:
    ypos = np.arange(len(items))
    vals = [it.get("importance") or 0 for it in items]
    labels = [it["feature"].replace("_mean", "").replace("_", " ") for it in items]
    cols = [BLUE if i < 5 else "#9CA3AF" for i in range(len(items))]
    ax.barh(ypos, vals, color=cols, height=0.72)
    ax.set_yticks(ypos); ax.set_yticklabels(labels, fontsize=7.5)
    ax.invert_yaxis()
    ax.set_xlabel("Permutation Δaccuracy" if perm else "|weight|")
    ax.set_title("c. Feature Importance")
    ax.grid(axis="x", alpha=0.25); ax.set_facecolor("#FAFAFA")

fig.suptitle("Figure 3-style: Local model evaluation (temporal holdout; no external cohorts)",
             fontsize=12.5, fontweight="bold")
fig.tight_layout(rect=[0, 0, 1, 0.93])
fig.savefig(OUT / "fig3_local_model_style.png")
fig.savefig(OUT / "fig3_local_model_style.pdf")
plt.close(fig)
print("fig3 ok")

# also write fig3 with PR only as dedicated panel set if needed
print("multi pr available:", all((m.get("pr") or m.get("time_hours")==24) for m in multi) if multi else False)
print("main pr", len((traj.get("early24h_prediction") or {}).get("pr") or []))

for f in sorted(OUT.glob("fig*")):
    print(f.name, f.stat().st_size)
