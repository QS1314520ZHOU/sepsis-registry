"""Validate the latest persisted online K-means run against local MongoDB data.

Uses only aggregate outputs in the report; never writes patient IDs or raw records.
The analysis is exploratory and is not a clinical-effectiveness study.
"""
import itertools
import json
import math
import os
import random
from collections import Counter, defaultdict
from datetime import datetime, timezone
from pathlib import Path

from bson import ObjectId
from pymongo import MongoClient

URI = os.environ.get("MONGODB_URI", "mongodb://127.0.0.1:27017")
REGISTRY = os.environ.get("REGISTRY_DATABASE", "sepsis_registry")
SMARTCARE = os.environ.get("SMARTCARE_DATABASE", "SmartCare")
OUT = Path(__file__).with_name("online_kmeans_real_validation.md")
FEATURES = [f"{v}_{w}_mean" for w in ("0_6h", "6_24h", "24_48h", "48_72h")
            for v in ("HR", "RR", "MAP", "SpO2")]


def ari(a, b):
    n = len(a)
    cells, rows, cols = Counter(), Counter(), Counter()
    for x, y in zip(a, b):
        cells[x, y] += 1
        rows[x] += 1
        cols[y] += 1
    choose2 = lambda z: z * (z - 1) / 2
    nij = sum(choose2(v) for v in cells.values())
    ai = sum(choose2(v) for v in rows.values())
    bj = sum(choose2(v) for v in cols.values())
    total = choose2(n)
    expected = ai * bj / total if total else 0
    denom = 0.5 * (ai + bj) - expected
    return (nij - expected) / denom if denom else 1.0


def dist(a, b):
    return sum((u - v) ** 2 for u, v in zip(a, b))


def fit(x, k, seed):
    rng = random.Random(seed)
    centers = [x[rng.randrange(len(x))][:]]
    while len(centers) < k:
        ds = [min(dist(row, c) for c in centers) for row in x]
        total = sum(ds)
        if total == 0:
            centers.append(x[len(centers)][:])
            continue
        pick, acc = rng.random() * total, 0
        for i, d in enumerate(ds):
            acc += d
            if acc >= pick:
                centers.append(x[i][:])
                break
    labels = [-1] * len(x)
    for _ in range(100):
        new = [min(range(k), key=lambda c: dist(row, centers[c])) for row in x]
        if new == labels:
            break
        labels = new
        groups = [[x[i] for i, lab in enumerate(labels) if lab == c] for c in range(k)]
        for c, group in enumerate(groups):
            if group:
                centers[c] = [sum(row[j] for row in group) / len(group) for j in range(len(x[0]))]
    inertia = sum(dist(row, centers[lab]) for row, lab in zip(x, labels))
    return labels, centers, inertia


def assign(x, centers):
    return [min(range(len(centers)), key=lambda c: dist(row, centers[c])) for row in x]


def standardize(raw):
    x = [row[:] for row in raw]
    for j in range(len(FEATURES)):
        vals = sorted(row[j] for row in x if row[j] is not None)
        lo = vals[int(.01 * (len(vals) - 1))]
        hi = vals[int(.99 * (len(vals) - 1))]
        mid = len(vals) // 2
        med = vals[mid] if len(vals) % 2 else (vals[mid - 1] + vals[mid]) / 2
        for row in x:
            row[j] = med if row[j] is None else max(lo, min(hi, row[j]))
        mean = sum(row[j] for row in x) / len(x)
        sd = math.sqrt(sum((row[j] - mean) ** 2 for row in x) / len(x)) or 1
        for row in x:
            row[j] = (row[j] - mean) / sd
    return x


def apply_frozen_model(raw, preprocessing, centers):
    transformed = []
    for row in raw:
        values = []
        for value, p in zip(row, preprocessing):
            clipped = p["median"] if value is None else max(p["lower"], min(p["upper"], value))
            values.append((clipped - p["mean"]) / (p["sd"] or 1))
        transformed.append(values)
    return assign(transformed, centers)


def outcome_stats(assignments, labels, patients, count_nonmedical):
    known = [[], []]
    for row, label in zip(assignments, labels):
        p = patients.get(row["patientId"])
        if not p:
            continue
        typ = str(p.get("dischargedType") or "").strip()
        if not typ:
            continue
        dead = typ == "死亡" or (count_nonmedical and "非医嘱" in typ)
        known[label].append(dead)
    n1, n2 = map(len, known)
    d1, d2 = (sum(x) for x in known)
    s1, s2 = n1 - d1, n2 - d2
    if min(d1, d2, s1, s2) > 0:
        odds = d2 * s1 / (s2 * d1)
        se = math.sqrt(1 / d1 + 1 / s1 + 1 / d2 + 1 / s2)
        ci = (math.exp(math.log(odds) - 1.96 * se), math.exp(math.log(odds) + 1.96 * se))
        chi2 = (n1 + n2) * (d1 * s2 - s1 * d2) ** 2 / (n1 * n2 * (d1 + d2) * (s1 + s2))
        p = math.erfc(math.sqrt(chi2 / 2))
    else:
        odds, ci, p = None, None, None
    return {"known": [n1, n2], "deaths": [d1, d2],
            "mortality_pct": [round(100 * d1 / n1, 2) if n1 else None,
                              round(100 * d2 / n2, 2) if n2 else None],
            "odds_ratio_cluster2_vs1": round(odds, 4) if odds is not None else None,
            "or_95ci": [round(v, 4) for v in ci] if ci else None,
            "chi_square_p": p}


def adjusted_logistic(assignments, labels, patients, cohort_meta, count_nonmedical):
    complete = []
    for row, cluster in zip(assignments, labels):
        pid = row["patientId"]
        patient = patients.get(pid)
        meta = cohort_meta.get(pid)
        if not patient or not meta:
            continue
        typ = str(patient.get("dischargedType") or "").strip()
        if not typ:
            continue
        birthday = (meta.get("demographics") or {}).get("birthday")
        admission = meta.get("hospitalAdmissionTime") or meta.get("icuAdmissionTime")
        if not birthday or not admission:
            continue
        age = admission.year - birthday.year - ((admission.month, admission.day) < (birthday.month, birthday.day))
        gender = str(meta.get("gender") or "").lower()
        if gender not in ("男", "女", "m", "f", "male", "female"):
            continue
        died = typ == "死亡" or (count_nonmedical and "非医嘱" in typ)
        complete.append((int(cluster == 1), int(died), age,
                         int(gender in ("男", "m", "male")), int(meta.get("cohortSource") == "icd")))
    if len(complete) < 20:
        return {"n": len(complete), "error": "insufficient complete cases"}
    ages = [x[2] for x in complete]
    mean = sum(ages) / len(ages)
    sd = math.sqrt(sum((a - mean) ** 2 for a in ages) / len(ages)) or 1
    design = [[1, c, (age - mean) / sd, male, icd] for c, y, age, male, icd in complete]
    y = [x[1] for x in complete]
    p = [0.5] * len(y)
    beta = [0.0] * 5

    def inverse(matrix):
        n = len(matrix)
        a = [matrix[i][:] + [float(i == j) for j in range(n)] for i in range(n)]
        for j in range(n):
            q = max(range(j, n), key=lambda i: abs(a[i][j]))
            a[j], a[q] = a[q], a[j]
            v = a[j][j]
            if abs(v) < 1e-10:
                raise ArithmeticError("singular logistic information matrix")
            a[j] = [z / v for z in a[j]]
            for i in range(n):
                if i != j:
                    v = a[i][j]
                    a[i] = [u - v * w for u, w in zip(a[i], a[j])]
        return [r[n:] for r in a]

    for _ in range(100):
        p = [1 / (1 + math.exp(-max(-30, min(30, sum(a * b for a, b in zip(row, beta)))))) for row in design]
        grad = [sum(row[j] * (yi - pi) for row, yi, pi in zip(design, y, p)) for j in range(5)]
        info = [[sum(row[j] * row[k] * pi * (1 - pi) for row, pi in zip(design, p)) for k in range(5)] for j in range(5)]
        inv = inverse(info)
        step = [sum(inv[j][k] * grad[k] for k in range(5)) for j in range(5)]
        beta = [b + s for b, s in zip(beta, step)]
        if max(map(abs, step)) < 1e-7:
            break
    se = [math.sqrt(inverse(info)[i][i]) for i in range(5)]
    z = beta[1] / se[1]
    return {"n": len(complete), "deaths": sum(y), "cluster2_vs1_or": round(math.exp(beta[1]), 4),
            "or_95ci": [round(math.exp(beta[1] - 1.96 * se[1]), 4), round(math.exp(beta[1] + 1.96 * se[1]), 4)],
            "wald_p": math.erfc(abs(z) / math.sqrt(2)),
            "covariates": ["年龄（每SD）", "性别", "ICD入组来源"]}


def main():
    client = MongoClient(URI, serverSelectionTimeoutMS=5000)
    client.admin.command("ping")
    reg, sc = client[REGISTRY], client[SMARTCARE]
    run = reg.phenotype_run.find_one(sort=[("createdAt", -1)])
    if not run:
        raise SystemExit("No persisted phenotype_run exists")
    rows = list(reg.phenotype_assignment.find({"runId": str(run["_id"])}, {"_id": 0, "patientId": 1, "cluster": 1, "features": 1}))
    rows.sort(key=lambda r: r["patientId"])
    if not rows:
        raise SystemExit("Latest phenotype run has no assignments")
    raw = [[r.get("features", {}).get(f) for f in FEATURES] for r in rows]
    observed_counts = [sum(v is not None for v in row) for row in raw]
    if min(observed_counts) < 10:
        raise SystemExit("Eligibility audit failed: at least one patient has fewer than 10 observed cells")
    labels = [int(r["cluster"]) - 1 for r in rows]
    if any(v not in (0, 1) for v in labels):
        raise SystemExit("Expected current K=2 run for this validation script")
    frozen_labels = apply_frozen_model(raw, run["preprocessing"], run["clusterCentersZ"])
    frozen_match_pct = round(100 * sum(a == b for a, b in zip(labels, frozen_labels)) / len(labels), 4)

    # Bootstrap/resample: standardize WITHIN each resample (fit on subsample only) to avoid leakage
    seed_fits_labels = []
    # For seed ARI on full data: fit clustering on raw→per-fit preprocess is heavy;
    # standardize once for seed-stability only (uses all points equally — acceptable for ARI among seeds)
    x = standardize([row[:] for row in raw])
    seed_fits = [fit(x, 2, seed) for seed in range(101, 111)]
    seed_ari = [ari(seed_fits[i][0], seed_fits[j][0])
                for i, j in itertools.combinations(range(len(seed_fits)), 2)]
    online_ari = [ari(labels, result[0]) for result in seed_fits]
    bootstrap_ari = []
    rng = random.Random(800)
    n = len(x)
    for rep in range(20):
        take = sorted(rng.sample(range(n), int(.8 * n)))
        # fit standardization on the 80% subsample only, then assign full x with those params
        sub_raw = [raw[i] for i in take]
        sub_x = standardize([row[:] for row in sub_raw])
        model = min((fit(sub_x, 2, 800 + rep * 5 + seed) for seed in range(5)), key=lambda z: z[2])
        # map centers back: standardize full with sub mean/sd is complex; assign using sub model on sub_x only
        # compare sub labels to frozen labels on same indices
        frozen_sub = [labels[i] for i in take]
        # ARI between model labels on subsample and online labels on same subsample
        sub_model_labels = model[0]
        bootstrap_ari.append(ari(frozen_sub, sub_model_labels))

    ids = []
    for r in rows:
        try:
            ids.append(ObjectId(r["patientId"]))
        except Exception:
            pass
    pdocs = sc.patient.find({"_id": {"$in": ids}}, {"dischargedType": 1})
    patient_outcomes = {str(p["_id"]): p for p in pdocs}
    cohort_meta = {p["patientId"]: p for p in reg.cohort.find({"patientId": {"$in": [r["patientId"] for r in rows]}},
                  {"patientId": 1, "gender": 1, "cohortSource": 1, "demographics": 1,
                   "hospitalAdmissionTime": 1, "icuAdmissionTime": 1})}
    outcome = outcome_stats(rows, labels, patient_outcomes, True)
    direct_death = outcome_stats(rows, labels, patient_outcomes, False)
    adjusted = adjusted_logistic(rows, labels, patient_outcomes, cohort_meta, False)
    counts = Counter(labels)
    report = {
        "run_id": str(run["_id"]), "run_time": run.get("createdAt").isoformat() if run.get("createdAt") else None,
        "model_version": run.get("modelVersion"), "model_hash": run.get("modelHash"),
        "selected_seed": run.get("selectedSeed"),
        "cohort": run.get("cohortPatients"), "adult_n": run.get("adultPatients"),
        "eligible_n": len(rows), "cluster_n": [counts[0], counts[1]],
        "frozen_model_assignment_match_pct": frozen_match_pct,
        "inertia": run.get("inertia"), "min_observed_cells": min(observed_counts),
        "mean_observed_cells": round(sum(observed_counts) / len(observed_counts), 3),
        "seed_pairwise_ari_mean": round(sum(seed_ari) / len(seed_ari), 4),
        "seed_pairwise_ari_min": round(min(seed_ari), 4),
        "online_vs_seed_ari_mean": round(sum(online_ari) / len(online_ari), 4),
        "online_vs_seed_ari_min": round(min(online_ari), 4),
        "subsample_ari_mean": round(sum(bootstrap_ari) / len(bootstrap_ari), 4),
        "subsample_ari_min": round(min(bootstrap_ari), 4),
        "outcomes_including_nonmedical": outcome, "direct_death_only": direct_death,
        "adjusted_direct_death": adjusted,
        "k_metrics": run.get("kMetrics", []),
    }
    text = [
        "# 在线 K-means 真实数据验证", "", f"验证时间：{datetime.now().astimezone().isoformat(timespec='seconds')}",
        f"数据：本机 MongoDB `{REGISTRY}` / `{SMARTCARE}`；队列 {report['cohort']} 人，成人 {report['adult_n']} 人。",
        f"模型版本：`{report['model_version']}`；模型 SHA-256：`{report['model_hash']}`；选中 seed：{report['selected_seed']}。",
        f"当前 K=2 纳入 {report['eligible_n']} 人，分组 {report['cluster_n'][0]} / {report['cluster_n'][1]}；惯性 {report['inertia']}。",
        f"用保存的预处理参数和簇中心回投既有队列，与已存标签一致率：{report['frozen_model_assignment_match_pct']}%。",
        f"观测特征数：最少 {report['min_observed_cells']}/16，均值 {report['mean_observed_cells']}/16。",
        f"10 次不同随机初始化的两两 ARI 均值/最小值：{report['seed_pairwise_ari_mean']} / {report['seed_pairwise_ari_min']}；相对在线标签 ARI 均值/最小值：{report['online_vs_seed_ari_mean']} / {report['online_vs_seed_ari_min']}。",
        f"20 次 80% 子抽样内拟合与在线标签的 ARI 均值/最小值：{report['subsample_ari_mean']} / {report['subsample_ari_min']}。",
        f"按项目要求（死亡 + 非医嘱离院计死亡）：各组已知结局 {outcome['known']} 人，死亡 {outcome['deaths']} 人，死亡率 {outcome['mortality_pct']}%；未调整 OR(组2 vs 组1)={outcome['odds_ratio_cluster2_vs1']}，95%CI={outcome['or_95ci']}，Pearson p={outcome['chi_square_p']}。",
        f"仅按源字段‘死亡’定义：死亡 {direct_death['deaths']} 人，死亡率 {direct_death['mortality_pct']}%；调整年龄、性别、ICD入组来源后 OR(组2 vs 组1)={adjusted.get('cluster2_vs1_or')}，95%CI={adjusted.get('or_95ci')}，Wald p={adjusted.get('wald_p')}（完整病例 n={adjusted.get('n')}）。",
        "", "K=2–6 的惯性与组大小见下方 JSON：", "", "```json", json.dumps(report["k_metrics"], ensure_ascii=False, indent=2), "```",
        "", "解释限制：ARI 是算法分群稳定性指标；死亡关联是未调整的观察性分析，不代表治疗效应，也不能作为临床分型用药依据。", ""
    ]
    OUT.write_text("\n".join(text), encoding="utf-8")
    print(json.dumps(report, ensure_ascii=False))
    client.close()


if __name__ == "__main__":
    main()
