"""Research-only, locally available vital-sign trajectory prediction pilot.

This is not a reproduction of the cited SOFA/GBTM paper. It fits a diagonal
Gaussian-mixture latent-class model on the existing four-window vital features
and trains a small softmax classifier using only the first 24h to predict the
full-window class in a temporal holdout. Aggregate results only are written.
"""
import json
import math
import os
import random
import uuid
from collections import Counter
from datetime import datetime, timezone
from pathlib import Path

from bson import ObjectId
from pymongo import MongoClient

URI = os.environ.get("MONGODB_URI", "mongodb://127.0.0.1:27017")
REGISTRY = os.environ.get("REGISTRY_DATABASE", "sepsis_registry")
OUT = Path(__file__).with_name("pilot_sepsis_trajectory_prediction.md")
VITALS = ("HR", "RR", "MAP", "SpO2")
WINDOWS = ("0_6h", "6_24h", "24_48h", "48_72h")
FEATURES = [f"{v}_{w}_mean" for w in WINDOWS for v in VITALS]
DIM = len(FEATURES)


def quantile(values, p):
    a = sorted(values)
    return a[min(len(a) - 1, int(p * (len(a) - 1)))]


def preprocess_fit(rows):
    params, out = [], [[0.0] * DIM for _ in rows]
    for j in range(DIM):
        vals = [r[j] for r in rows if r[j] is not None]
        if not vals:
            raise ValueError(f"train split has no observations for {FEATURES[j]}")
        lo, hi = quantile(vals, .01), quantile(vals, .99)
        med = quantile(vals, .5) if len(vals) % 2 else (quantile(vals, .5) + sorted(vals)[len(vals)//2]) / 2
        clipped = [med if r[j] is None else max(lo, min(hi, r[j])) for r in rows]
        mean = sum(clipped) / len(clipped)
        sd = math.sqrt(sum((v - mean) ** 2 for v in clipped) / len(clipped)) or 1.0
        for i, value in enumerate(clipped):
            out[i][j] = (value - mean) / sd
        params.append((med, lo, hi, mean, sd))
    return params, out


def preprocess_apply(rows, params):
    out = []
    for row in rows:
        x = []
        for value, (med, lo, hi, mean, sd) in zip(row, params):
            value = med if value is None else max(lo, min(hi, value))
            x.append((value - mean) / sd)
        out.append(x)
    return out


def sqdist(a, b):
    return sum((x - y) ** 2 for x, y in zip(a, b))


def logsumexp(values):
    m = max(values)
    return m + math.log(sum(math.exp(v - m) for v in values))


def gmm_fit(x, k, seed, max_iter=120):
    rng = random.Random(seed)
    means = [x[rng.randrange(len(x))][:]]
    while len(means) < k:
        ds = [min(sqdist(row, c) for c in means) for row in x]
        total = sum(ds)
        if total <= 1e-12:
            means.append(x[len(means) % len(x)][:])
            continue
        point, accum = rng.random() * total, 0.0
        selected = len(x) - 1
        for i, d in enumerate(ds):
            accum += d
            if accum >= point:
                selected = i
                break
        means.append(x[selected][:])
    global_var = [sum((r[j] - sum(q[j] for q in x) / len(x)) ** 2 for r in x) / len(x) for j in range(DIM)]
    variances = [[max(v, .05) for v in global_var] for _ in range(k)]
    weights = [1.0 / k] * k
    previous = float("-inf")
    for _ in range(max_iter):
        resp, ll = [], 0.0
        for row in x:
            logs = [math.log(max(weights[c], 1e-12)) - .5 * sum(
                math.log(2 * math.pi * variances[c][j]) + (row[j] - means[c][j]) ** 2 / variances[c][j]
                for j in range(DIM)) for c in range(k)]
            z = logsumexp(logs)
            ll += z
            resp.append([math.exp(v - z) for v in logs])
        nk = [sum(r[c] for r in resp) for c in range(k)]
        if min(nk) < 1.5:
            return None
        weights = [n / len(x) for n in nk]
        means = [[sum(resp[i][c] * x[i][j] for i in range(len(x))) / nk[c] for j in range(DIM)] for c in range(k)]
        variances = [[max(sum(resp[i][c] * (x[i][j] - means[c][j]) ** 2 for i in range(len(x))) / nk[c], .03)
                      for j in range(DIM)] for c in range(k)]
        if abs(ll - previous) < 1e-5:
            break
        previous = ll
    return {"k": k, "means": means, "variances": variances, "weights": weights, "ll": ll,
            "bic": -2 * ll + (k * (2 * DIM) + k - 1) * math.log(len(x))}


def posterior(x, model):
    rows = []
    for row in x:
        logs = [math.log(max(model["weights"][c], 1e-12)) - .5 * sum(
            math.log(2 * math.pi * model["variances"][c][j]) + (row[j] - model["means"][c][j]) ** 2 / model["variances"][c][j]
            for j in range(DIM)) for c in range(model["k"])]
        z = logsumexp(logs)
        rows.append([math.exp(v - z) for v in logs])
    return rows


def class_order(model):
    # Descriptive order only: rank classes by late-window oriented vital-sign z score.
    def severity(c):
        m = model["means"][c]
        return sum(m[12 + v] * (1 if VITALS[v] in ("HR", "RR") else -1) for v in range(4)) / 4
    return sorted(range(model["k"]), key=severity)


def softmax_fit(x, y, k, epochs=1400, lr=.035, reg=.025):
    d = len(x[0]) + 1
    w = [[0.0] * d for _ in range(k)]
    for epoch in range(epochs):
        grad = [[0.0] * d for _ in range(k)]
        rate = lr / (1 + epoch / 500)
        for row, target in zip(x, y):
            a = [1.0] + row
            z = [sum(w[c][j] * a[j] for j in range(d)) for c in range(k)]
            m = max(z)
            ex = [math.exp(v - m) for v in z]
            probs = [v / sum(ex) for v in ex]
            for c in range(k):
                err = probs[c] - (1.0 if c == target else 0.0)
                for j in range(d):
                    grad[c][j] += err * a[j] + (reg * w[c][j] if j else 0.0)
        scale = 1 / len(x)
        for c in range(k):
            for j in range(d):
                w[c][j] -= rate * grad[c][j] * scale
    return w


def softmax_predict(x, w):
    result = []
    for row in x:
        a = [1.0] + row
        z = [sum(wc[j] * a[j] for j in range(len(a))) for wc in w]
        m = max(z)
        ex = [math.exp(v - m) for v in z]
        den = sum(ex)
        result.append([v / den for v in ex])
    return result


def auc(labels, scores):
    pos = sum(labels)
    neg = len(labels) - pos
    if not pos or not neg:
        return None
    pairs = sorted(zip(scores, labels))
    rank_sum, i = 0.0, 0
    while i < len(pairs):
        j = i + 1
        while j < len(pairs) and pairs[j][0] == pairs[i][0]:
            j += 1
        avg_rank = ((i + 1) + j) / 2
        rank_sum += avg_rank * sum(label for _, label in pairs[i:j])
        i = j
    return (rank_sum - pos * (pos + 1) / 2) / (pos * neg)


def metrics(y, probs, k):
    pred = [max(range(k), key=lambda c: p[c]) for p in probs]
    cm = [[sum(1 for a, b in zip(y, pred) if a == i and b == j) for j in range(k)] for i in range(k)]
    f1 = []
    for c in range(k):
        tp = cm[c][c]
        fp = sum(cm[i][c] for i in range(k) if i != c)
        fn = sum(cm[c][j] for j in range(k) if j != c)
        precision = tp / (tp + fp) if tp + fp else 0
        recall = tp / (tp + fn) if tp + fn else 0
        f1.append(2 * precision * recall / (precision + recall) if precision + recall else 0)
    y3 = [1 if v == k - 1 else 0 for v in y]
    return {"accuracy": sum(a == b for a, b in zip(y, pred)) / len(y),
            "macro_f1": sum(f1) / k, "f1_by_class": f1, "confusion_matrix": cm,
            "highest_late_vital_burden_auc": auc(y3, [p[k - 1] for p in probs]),
            "highest_late_vital_burden_sensitivity": (cm[-1][-1] / sum(cm[-1])) if sum(cm[-1]) else None}


def main():
    client = MongoClient(URI, serverSelectionTimeoutMS=5000)
    client.admin.command("ping")
    db = client[REGISTRY]
    run = db.phenotype_run.find_one(sort=[("createdAt", -1)])
    if not run:
        raise SystemExit("No online phenotype run found")
    assignments = list(db.phenotype_assignment.find({"runId": str(run["_id"])},
                       {"_id": 0, "patientId": 1, "features": 1}))
    cohort = {p["patientId"]: p for p in db.cohort.find({}, {"patientId": 1, "icuAdmissionTime": 1})}
    data = []
    for a in assignments:
        p = cohort.get(a["patientId"])
        if not p or not p.get("icuAdmissionTime"):
            continue
        year = p["icuAdmissionTime"].year if hasattr(p["icuAdmissionTime"], "year") else int(str(p["icuAdmissionTime"])[:4])
        raw = [a.get("features", {}).get(f) for f in FEATURES]
        if sum(v is not None for v in raw) < 10:
            continue
        if sum(any(raw[w * 4 + v] is not None for v in range(4)) for w in range(4)) < 3:
            continue
        data.append((year, raw))
    train = [r for y, r in data if y <= 2024]
    test = [r for y, r in data if y >= 2025]
    if len(train) < 100 or len(test) < 100:
        raise SystemExit(f"Temporal split too small: train={len(train)}, test={len(test)}")
    params, xtrain = preprocess_fit(train)
    xtest = preprocess_apply(test, params)
    candidates = []
    fit_table = []
    for k in range(2, 6):
        models = [gmm_fit(xtrain, k, seed) for seed in range(41, 46)]
        models = [m for m in models if m is not None]
        if not models:
            continue
        model = min(models, key=lambda m: m["bic"])
        train_p = posterior(xtrain, model)
        labels0 = [max(range(k), key=lambda c: p[c]) for p in train_p]
        sizes0 = Counter(labels0)
        avepp = sum(max(p) for p in train_p) / len(train_p)
        fit_table.append({"k": k, "bic": round(model["bic"], 2), "sizes": sorted(sizes0.values()), "mean_max_posterior": round(avepp, 4)})
        if min(sizes0.values()) >= .05 * len(train):
            candidates.append((model, train_p))
    if not candidates:
        raise SystemExit("No 2-5 class GMM solution met the minimum 5% class-size rule")
    # Prespecify three classes for comparison with the cited paper; do not let
    # the small local training set select an overparameterized 4/5-class GMM.
    selected = [pair for pair in candidates if pair[0]["k"] == 3]
    if not selected:
        raise SystemExit("Prespecified K=3 failed the 5% minimum class-size rule")
    model, train_p = selected[0]
    order = class_order(model)
    old_to_new = {old: new for new, old in enumerate(order)}
    ytrain = [old_to_new[max(range(model["k"]), key=lambda c: p[c])] for p in train_p]
    test_p = posterior(xtest, model)
    ytest = [old_to_new[max(range(model["k"]), key=lambda c: p[c])] for p in test_p]
    early_train = [r[:8] for r in xtrain]
    early_test = [r[:8] for r in xtest]
    # stable scale early features using same train-derived scaling; first 8 columns only
    predictor = softmax_fit(early_train, ytrain, model["k"])
    predicted = softmax_predict(early_test, predictor)
    pred_metrics = metrics(ytest, predicted, model["k"])
    final_profiles = []
    for new_c, old_c in enumerate(order):
        means = model["means"][old_c]
        early_sev = sum(means[v] * (1 if VITALS[v] in ("HR", "RR") else -1) for v in range(4)) / 4
        late_sev = sum(means[12 + v] * (1 if VITALS[v] in ("HR", "RR") else -1) for v in range(4)) / 4
        final_profiles.append({"class": new_c + 1, "training_fraction": round(sum(p[old_c] for p in train_p) / len(train_p), 4),
                               "early_oriented_vital_z": round(early_sev, 3), "late_oriented_vital_z": round(late_sev, 3),
                               "late_minus_early_z": round(late_sev - early_sev, 3)})
    report = {
        "generated_at": datetime.now(timezone.utc).astimezone().isoformat(timespec="seconds"),
        "source_run": str(run["_id"]), "source_model_hash": run.get("modelHash"),
        "n": len(data), "train_n": len(train), "test_n": len(test),
        "train_years": "2022–2024", "test_years": "2025–2026",
        "selected_k": model["k"], "selection_rule": "K=3 prespecified for comparison; BIC K=2–5 reported descriptively",
        "bic_comparison": fit_table,
        "training_average_max_posterior": round(sum(max(p) for p in train_p) / len(train_p), 4),
        "validation_average_max_posterior": round(sum(max(p) for p in test_p) / len(test_p), 4),
        "class_profiles": final_profiles, "early24h_prediction": pred_metrics,
        "method": "本地先导分析：训练期拟合对角协方差 GMM (K=2–5, BIC, 5 seeds)；基于全72h四项生命体征均值定义后续轨迹类；softmax 使用0–24h八个特征预测时间验证集轨迹类。",
    }
    lines = [
        "# 脓毒症生命体征轨迹预测先导分析（非原文复现）", "",
        f"运行时间：{report['generated_at']}",
        f"来源：本机 MongoDB `{REGISTRY}`；队列 {report['n']} 人，训练期 {report['train_n']} 人（2022–2024），时间验证 {report['test_n']} 人（2025–2026）。",
        f"输入：HR、RR、MAP、SpO₂ 在 0–6、6–24、24–48、48–72 小时的四窗均值；有效条件沿用至少10/16特征且覆盖至少3窗。",
        f"轨迹类：训练期内比较 K=2–5 的 BIC，主分析预先固定 K=3（与论文类别数相同，避免本地小训练集选出过多类）。轨迹类仅按后期生命体征负荷排序，不能解释为 SOFA 恢复/临床恶化分型。",
        f"0–24h 预测时间验证集完整72h轨迹类：准确率 {pred_metrics['accuracy']:.3f}，macro-F1 {pred_metrics['macro_f1']:.3f}；最高后期生命体征负荷类 one-vs-rest AUROC {pred_metrics['highest_late_vital_burden_auc'] if pred_metrics['highest_late_vital_burden_auc'] is not None else '不可计算'}。",
        f"训练/验证平均最大 GMM 后验概率：{report['training_average_max_posterior']} / {report['validation_average_max_posterior']}。",
        "", "## 类数比较", "", "```json", json.dumps(fit_table, ensure_ascii=False, indent=2), "```",
        "", "## 轨迹轮廓", "", "```json", json.dumps(final_profiles, ensure_ascii=False, indent=2), "```",
        "", "## 时间验证预测", "", "```json", json.dumps(pred_metrics, ensure_ascii=False, indent=2), "```",
        "", "## 解释边界", "",
        "这是用本地可用生命体征做的探索性方法学先导，不是原文 SOFA-GBTM 模型，不是临床恶化事件预测，也不能用于治疗决策。轨迹类别由同一队列的全72小时生命体征定义，再由前24小时预测；它评估的是“早期生命体征能否预测后续生命体征轨迹类别”。",
        "当前 SOFA 数据不能支持原文复现：有效 SOFA 467 条、382 人；按 T0 划分后只有 199 人至少有一个窗口、6 人至少有两个窗口。原文开发队列外还有 1,213 人时间验证队列及 MIMIC-III/eICU 外部验证，这些都不在当前本地队列中。",
        "验证集是 2025–2026 年当前队列，且入选样本要求完整72小时内达到特征覆盖门槛，因此结果不能解释为真实部署性能。需要补充临床核准的 SOFA/乳酸/器官支持时序、预先定义恶化终点和独立时间/医院验证，才能升级为论文级研究。",
    ]
    OUT.write_text("\n".join(lines) + "\n", encoding="utf-8")
    stored = dict(report)
    stored["_id"] = uuid.uuid4().hex
    stored["createdAt"] = datetime.now(timezone.utc)
    stored["researchOnly"] = True
    stored["clinicalUseStatus"] = "不可用于临床诊疗或治疗决策"
    db.trajectory_pilot_run.insert_one(stored)
    print(json.dumps(report, ensure_ascii=False))


if __name__ == "__main__":
    main()
