package org.icu.registry.etl;

import org.bson.Document;
import org.icu.registry.api.ExportStorageService;
import org.icu.registry.domain.CohortPatient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 轨迹先导分析：结果缓存于 registry.trajectory_pilot_run（非 SmartCare）。
 * - 有效期内 run() 直接回缓存；force=true 强制重算并落库
 * - 定时任务按 TTL 自动重算刷新
 */
@Service
public class TrajectoryPilotService {
    private static final Logger log = LoggerFactory.getLogger(TrajectoryPilotService.class);
    private static final String[] VITALS = {"HR", "RR", "MAP", "SpO2"};
    private static final String[] WINDOWS = {"0_6h", "6_24h", "24_48h", "48_72h"};
    private static final int DIM = VITALS.length * WINDOWS.length;
    /** 结果缓存有效期：6 小时 */
    public static final long CACHE_TTL_MS = 6L * 60 * 60 * 1000;
    public static final String COLLECTION = "trajectory_pilot_run";

    private final AtomicBoolean computing = new AtomicBoolean(false);

    @Autowired @Qualifier("registryTemplate") private MongoTemplate registry;
    @Autowired @Qualifier("smartcareTemplate") private MongoTemplate smartcare;
    @Autowired private ExportStorageService exportStorage;

    /** 是否有未过期缓存 */
    public boolean isCacheFresh() {
        Document latest = findLatest();
        if (latest == null) return false;
        Object created = latest.get("createdAt");
        long ts = toEpochMs(created);
        return ts > 0 && (System.currentTimeMillis() - ts) < CACHE_TTL_MS;
    }

    public Map<String, Object> cacheInfo() {
        Document latest = findLatest();
        Map<String, Object> out = new LinkedHashMap<>();
        if (latest == null) {
            out.put("hasCache", false);
            return out;
        }
        long ts = toEpochMs(latest.get("createdAt"));
        long ageMs = ts > 0 ? System.currentTimeMillis() - ts : -1;
        out.put("hasCache", true);
        out.put("runId", latest.get("_id"));
        out.put("createdAt", latest.get("createdAt"));
        out.put("ageMinutes", ageMs < 0 ? null : ageMs / 60000);
        out.put("fresh", ageMs >= 0 && ageMs < CACHE_TTL_MS);
        out.put("ttlHours", CACHE_TTL_MS / 3600000);
        out.put("expiresAt", ts > 0 ? new Date(ts + CACHE_TTL_MS) : null);
        out.put("storage", "sepsis_registry." + COLLECTION);
        return out;
    }

    /**
     * @param force true=忽略缓存强制重算；false=缓存未过期直接返回
     */
    public Map<String, Object> run(boolean force) {
        if (!force && isCacheFresh()) {
            Map<String, Object> cached = latest();
            if (!cached.isEmpty()) {
                cached.put("fromCache", true);
                cached.put("cacheNote", "缓存有效期内直接返回，未重新计算");
                return cached;
            }
        }
        if (!computing.compareAndSet(false, true)) {
            Map<String, Object> busy = new LinkedHashMap<>();
            busy.put("busy", true);
            busy.put("message", "已有计算在进行，请稍候再试");
            return busy;
        }
        try {
            Map<String, Object> result = doRun();
            // 新结果落库后作废旧 CSV，避免 latest 与 export.csv 的 runId 不一致
            try {
                exportStorage.invalidate(ExportStorageService.KEY_TRAJECTORY);
            } catch (Exception e) {
                log.warn("invalidate trajectory csv failed: {}", e.getMessage());
            }
            result.put("fromCache", false);
            // 刚落库即为新鲜缓存，供前端按钮/文案判断
            result.put("cacheFresh", true);
            result.put("savedTo", "sepsis_registry." + COLLECTION);
            return result;
        } finally {
            computing.set(false);
        }
    }

    /** 兼容旧调用：默认尊重缓存 */
    public Map<String, Object> run() {
        return run(false);
    }

    /** 定时：每 6 小时若缓存过期则自动重算刷新 */
    @Scheduled(initialDelay = 120_000, fixedDelay = 6L * 60 * 60 * 1000)
    public void scheduledRefresh() {
        try {
            if (isCacheFresh()) {
                log.info("trajectory_pilot cache still fresh, skip scheduled refresh");
                return;
            }
            if (!computing.compareAndSet(false, true)) return;
            try {
                long t0 = System.currentTimeMillis();
                doRun();
                try {
                    exportStorage.invalidate(ExportStorageService.KEY_TRAJECTORY);
                } catch (Exception e) {
                    log.warn("invalidate trajectory csv failed: {}", e.getMessage());
                }
                log.info("trajectory_pilot scheduled refresh done in {} ms", System.currentTimeMillis() - t0);
            } finally {
                computing.set(false);
            }
        } catch (Exception e) {
            log.warn("trajectory_pilot scheduled refresh failed: {}", e.getMessage());
        }
    }

    private Document findLatest() {
        return registry.findOne(new Query().with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(1),
                Document.class, COLLECTION);
    }

    private static long toEpochMs(Object created) {
        if (created instanceof Date) return ((Date) created).getTime();
        if (created instanceof Instant) return ((Instant) created).toEpochMilli();
        return -1;
    }

    private Map<String, Object> doRun() {
        long started = System.currentTimeMillis();
        Document phenotypeRun = registry.findOne(
                new Query().with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(1),
                Document.class, "phenotype_run");
        if (phenotypeRun == null) throw new IllegalStateException("尚无在线分型结果，请先在「动态分型」运行分型");
        String sourceRunId = String.valueOf(phenotypeRun.get("_id"));
        List<Document> assignments = registry.find(
                new Query(Criteria.where("runId").is(sourceRunId)),
                Document.class, "phenotype_assignment");
        Map<String, CohortPatient> cohort = new HashMap<>();
        for (CohortPatient p : registry.findAll(CohortPatient.class)) {
            if (p.getPatientId() != null) cohort.put(p.getPatientId(), p);
        }

        List<double[]> rawRows = new ArrayList<>();
        List<Integer> years = new ArrayList<>();
        List<String> patientIds = new ArrayList<>();
        Map<String, Instant> t0ByPid = new HashMap<>();
        Map<String, Integer> yearsByPid = new HashMap<>();
        String[] features = featureNames();
        for (Document a : assignments) {
            String patientId = a.getString("patientId");
            CohortPatient p = patientId == null ? null : cohort.get(patientId);
            if (p == null || p.getIcuAdmissionTime() == null) continue;
            Object featureObj = a.get("features");
            if (!(featureObj instanceof Map)) continue;
            Map<?, ?> featureMap = (Map<?, ?>) featureObj;
            double[] raw = new double[DIM];
            int nonNull = 0;
            for (int j = 0; j < DIM; j++) {
                Object v = featureMap.get(features[j]);
                if (v instanceof Number) { raw[j] = ((Number) v).doubleValue(); nonNull++; }
                else raw[j] = Double.NaN;
            }
            if (nonNull < 10) continue;
            int activeWindows = 0;
            for (int w = 0; w < WINDOWS.length; w++) {
                boolean active = false;
                for (int v = 0; v < VITALS.length; v++) if (!Double.isNaN(raw[w * VITALS.length + v])) active = true;
                if (active) activeWindows++;
            }
            if (activeWindows < 3) continue;
            int year = ZonedDateTime.ofInstant(p.getIcuAdmissionTime(), ZoneId.systemDefault()).getYear();
            years.add(year);
            rawRows.add(raw);
            patientIds.add(patientId);
            Instant t0 = instant(a.get("t0"));
            if (t0 == null) t0 = p.getIcuAdmissionTime();
            t0ByPid.put(patientId, t0);
            yearsByPid.put(patientId, year);
        }

        List<double[]> train = new ArrayList<>(), test = new ArrayList<>();
        List<String> trainPids = new ArrayList<>(), testPids = new ArrayList<>();
        Map<String, Integer> vitalClassByPid = new HashMap<>();
        for (int i = 0; i < rawRows.size(); i++) {
            if (years.get(i) <= 2024) { train.add(rawRows.get(i)); trainPids.add(patientIds.get(i)); }
            else if (years.get(i) >= 2025) { test.add(rawRows.get(i)); testPids.add(patientIds.get(i)); }
        }
        if (train.size() < 100 || test.size() < 100) {
            throw new IllegalStateException("时间切分样本不足：训练期 " + train.size() + " 人，验证期 " + test.size() + " 人");
        }

        Preprocess prep = preprocessFit(train);
        double[][] xtrain = preprocessApply(train, prep);
        double[][] xtest = preprocessApply(test, prep);

        List<Gmm> fitTableModels = new ArrayList<>();
        List<Map<String, Object>> bicComparison = new ArrayList<>();
        for (int k = 2; k <= 5; k++) {
            List<Gmm> models = new ArrayList<>();
            for (int seed = 41; seed <= 45; seed++) {
                Gmm m = gmmFit(xtrain, k, seed);
                if (m != null) models.add(m);
            }
            if (models.isEmpty()) continue;
            Gmm model = models.stream().min(Comparator.comparingDouble(m -> m.bic)).orElseThrow();
            double[][] trainP = posterior(xtrain, model);
            int[] labels0 = argmaxRows(trainP);
            int[] sizes0 = classSizes(labels0, k);
            double avepp = meanMaxPosterior(trainP);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("k", k);
            row.put("bic", round(model.bic, 2));
            List<Integer> sortedSizes = new ArrayList<>();
            for (int s : sizes0) sortedSizes.add(s);
            Collections.sort(sortedSizes);
            row.put("sizes", sortedSizes);
            row.put("mean_max_posterior", round(avepp, 4));
            bicComparison.add(row);
            boolean ok = true;
            for (int s : sizes0) if (s < 0.05 * train.size()) { ok = false; break; }
            if (ok) fitTableModels.add(model);
        }

        Gmm model = null;
        for (Gmm m : fitTableModels) if (m.k == 3) { model = m; break; }
        if (model == null) throw new IllegalStateException("预设 K=3 未满足最小 5% 类别占比规则");

        int[] order = classOrder(model);
        int[] oldToNew = new int[model.k];
        for (int newC = 0; newC < order.length; newC++) oldToNew[order[newC]] = newC;

        double[][] trainP = posterior(xtrain, model);
        double[][] testP = posterior(xtest, model);
        int[] ytrain = remap(argmaxRows(trainP), oldToNew);
        int[] ytest = remap(argmaxRows(testP), oldToNew);
        for (int i = 0; i < trainPids.size(); i++) vitalClassByPid.put(trainPids.get(i), ytrain[i] + 1);
        for (int i = 0; i < testPids.size(); i++) vitalClassByPid.put(testPids.get(i), ytest[i] + 1);

        double[][] earlyTrain = firstCols(xtrain, 8);
        double[][] earlyTest = firstCols(xtest, 8);
        double[][] predictor = softmaxFit(earlyTrain, ytrain, model.k);
        double[][] predicted = softmaxPredict(earlyTest, predictor);
        Map<String, Object> predMetrics = metrics(ytest, predicted, model.k);
        predMetrics.put("brier", round(brierScore(ytest, predicted, model.k), 4));
        predMetrics.put("roc", rocPoints(ytest, predicted, model.k - 1));
        predMetrics.put("pr", prPoints(ytest, predicted, model.k - 1));
        predMetrics.put("auprc", auprc(ytest, predicted, model.k - 1));
        predMetrics.put("bootstrap_ci", bootstrapCi(ytest, predicted, model.k, 500));
        predMetrics.put("calibration", calibrationBins(ytest, predicted, model.k - 1, 10));

        // Multi-timepoint: use first 4 / 8 / 12 features (≈0–6h / 0–24h / 0–48h) to predict full-72h class
        List<Map<String, Object>> multiTime = new ArrayList<>();
        int[][] cutpoints = {{4, 6}, {8, 24}, {12, 48}};
        for (int[] cut : cutpoints) {
            double[][] xt = firstCols(xtrain, cut[0]);
            double[][] xv = firstCols(xtest, cut[0]);
            double[][] w = softmaxFit(xt, ytrain, model.k);
            double[][] p = softmaxPredict(xv, w);
            Map<String, Object> m = metrics(ytest, p, model.k);
            m.put("time_hours", cut[1]);
            m.put("feature_cut", cut[0]);
            m.put("brier", round(brierScore(ytest, p, model.k), 4));
            m.put("roc", rocPoints(ytest, p, model.k - 1));
            m.put("pr", prPoints(ytest, p, model.k - 1));
            m.put("auprc", auprc(ytest, p, model.k - 1));
            multiTime.add(m);
        }

        // Softmax coefficient importance on 0–24h features (mean |w| across classes)
        String[] earlyNames = new String[8];
        String[] allNames = featureNames();
        System.arraycopy(allNames, 0, earlyNames, 0, 8);
        List<Map<String, Object>> importance = softmaxImportance(predictor, earlyNames);

        // Permutation importance of0–24h features on validation accuracy
        List<Map<String, Object>> permImportance = permutationImportance(
                earlyTest, ytest, predictor, earlyNames, model.k, 15);

        // Train vs test feature shift (raw units, before z) + label shift
        List<Map<String, Object>> featureShift = featureShift(train, test, allNames);
        Map<String, Object> labelShift = labelShift(ytrain, ytest, model.k);

        // Age subgroup for 0–24h vital trajectory prediction (test set)
        List<Map<String, Object>> ageSubgroups = ageSubgroupPrediction(
                testPids, ytest, earlyTest, predictor, model.k);

        // Infection-source-like subgroup from diagnosis text
        List<Map<String, Object>> infectionSubgroups = infectionSubgroupPrediction(
                testPids, ytest, earlyTest, predictor, model.k);

        // PCA on train+test (16-dim four-window Z), return subsampled points for scatter
        List<Map<String, Object>> pcaPoints = pcaScatter(xtrain, xtest, ytrain, ytest, 400);

        List<Map<String, Object>> classProfiles = new ArrayList<>();
        int[] trainClassCounts = new int[model.k];
        int[] testClassCounts = new int[model.k];
        for (int i = 0; i < ytrain.length; i++) trainClassCounts[ytrain[i]]++;
        for (int i = 0; i < ytest.length; i++) testClassCounts[ytest[i]]++;
        for (int newC = 0; newC < order.length; newC++) {
            int oldC = order[newC];
            double[] means = model.means[oldC];
            double earlySev = orientedSeverity(means, 0);
            double lateSev = orientedSeverity(means, 12);
            double fraction = 0;
            for (double[] p : trainP) fraction += p[oldC];
            fraction /= trainP.length;
            Map<String, Object> profile = new LinkedHashMap<>();
            profile.put("class", newC + 1);
            profile.put("training_fraction", round(fraction, 4));
            profile.put("training_n", trainClassCounts[newC]);
            profile.put("validation_n", testClassCounts[newC]);
            profile.put("early_oriented_vital_z", round(earlySev, 3));
            profile.put("late_oriented_vital_z", round(lateSev, 3));
            profile.put("late_minus_early_z", round(lateSev - earlySev, 3));
            classProfiles.add(profile);
        }

        List<Map<String, Object>> outcomesByClass = outcomesByClass(testPids, ytest, model.k);
        List<Map<String, Object>> variabilityByClass = variabilityByClass(testPids, ytest, t0ByPid, model.k);
        Map<String, Object> hrSdLow = hrSdLowMortality(testPids, ytest, t0ByPid);
        List<Map<String, Object>> baselineByClass = baselineByClass(testPids, ytest, model.k);
        Map<String, Object> adjustedMortality = adjustedMortality(testPids, ytest, model.k);
        Map<String, Object> sofaRebuild = sofaRebuild(t0ByPid, yearsByPid, vitalClassByPid);

        String runId = UUID.randomUUID().toString().replace("-", "");
        Date createdAt = new Date();
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("runId", runId);
        report.put("createdAt", createdAt);
        report.put("generated_at", Instant.ofEpochMilli(createdAt.getTime()).toString());
        report.put("source_run", sourceRunId);
        report.put("source_model_hash", phenotypeRun.get("modelHash"));
        report.put("n", rawRows.size());
        report.put("train_n", train.size());
        report.put("test_n", test.size());
        report.put("train_years", "2022–2024");
        report.put("test_years", "2025–2026");
        report.put("selected_k", model.k);
        report.put("selection_rule", "K=3 prespecified; BIC K=2–5 descriptive");
        report.put("bic_comparison", bicComparison);
        report.put("training_average_max_posterior", round(meanMaxPosterior(trainP), 4));
        report.put("validation_average_max_posterior", round(meanMaxPosterior(testP), 4));
        report.put("class_profiles", classProfiles);
        report.put("outcomes_by_class", outcomesByClass);
        report.put("baseline_by_class", baselineByClass);
        report.put("adjusted_mortality", adjustedMortality);
        report.put("variability_by_class", variabilityByClass);
        report.put("hr_sd_low_mortality", hrSdLow);
        report.put("sofa_rebuild", sofaRebuild);
        report.put("early24h_prediction", predMetrics);
        report.put("multi_timepoint", multiTime);
        report.put("feature_importance", importance);
        report.put("permutation_importance", permImportance);
        report.put("feature_shift", featureShift);
        report.put("label_shift", labelShift);
        report.put("age_subgroups", ageSubgroups);
        report.put("infection_subgroups", infectionSubgroups);
        report.put("pca_points", pcaPoints);
        report.put("method", "四窗生命体征 GMM + 0–6/24/48h softmax；床旁 SD；调整死亡；原始分项重建 SOFA 轨迹（若可）");
        report.put("researchOnly", true);
        report.put("clinicalUseStatus", "不可用于临床诊疗或治疗决策");

        Document stored = new Document(report);
        stored.remove("runId");
        stored.remove("createdAt");
        stored.remove("fromCache");
        stored.remove("cacheFresh");
        stored.remove("cacheNote");
        stored.remove("savedTo");
        stored.remove("busy");
        stored.remove("message");
        stored.put("_id", runId);
        stored.put("createdAt", createdAt);
        stored.put("computedAt", createdAt);
        stored.put("cacheVersion", 1);
        registry.save(stored, COLLECTION);
        report.put("runId", runId);
        report.put("createdAt", createdAt);
        report.put("elapsedMs", System.currentTimeMillis() - started);
        return report;
    }

    public Map<String, Object> latest() {
        Document run = findLatest();
        if (run == null) return Collections.emptyMap();
        Map<String, Object> out = new LinkedHashMap<>(run);
        out.remove("_id");
        out.put("runId", run.get("_id"));
        out.put("createdAt", run.get("createdAt"));
        // attach cache meta
        long ts = toEpochMs(run.get("createdAt"));
        long ageMs = ts > 0 ? System.currentTimeMillis() - ts : -1;
        out.put("fromCache", true);
        out.put("ageMinutes", ageMs < 0 ? null : ageMs / 60000);
        out.put("cacheFresh", ageMs >= 0 && ageMs < CACHE_TTL_MS);
        out.put("ttlHours", CACHE_TTL_MS / 3600000);
        out.put("storage", "sepsis_registry." + COLLECTION);
        return out;
    }

    public String exportCsv() {
        Document run = findLatest();
        if (run == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "尚无先导结果");
        StringBuilder csv = new StringBuilder();
        csv.append("section,key,value\n");
        append(csv, "meta", "runId", run.get("_id"));
        append(csv, "meta", "generated_at", run.get("generated_at"));
        append(csv, "meta", "source_run", run.get("source_run"));
        append(csv, "meta", "n", run.get("n"));
        append(csv, "meta", "train_n", run.get("train_n"));
        append(csv, "meta", "test_n", run.get("test_n"));
        append(csv, "meta", "selected_k", run.get("selected_k"));
        append(csv, "meta", "training_average_max_posterior", run.get("training_average_max_posterior"));
        append(csv, "meta", "validation_average_max_posterior", run.get("validation_average_max_posterior"));

        Object predObj = run.get("early24h_prediction");
        if (predObj instanceof Map) {
            Map<?, ?> pred = (Map<?, ?>) predObj;
            append(csv, "prediction", "accuracy", pred.get("accuracy"));
            append(csv, "prediction", "macro_f1", pred.get("macro_f1"));
            append(csv, "prediction", "highest_late_vital_burden_auc", pred.get("highest_late_vital_burden_auc"));
            append(csv, "prediction", "highest_late_vital_burden_sensitivity", pred.get("highest_late_vital_burden_sensitivity"));
        }

        Object profilesObj = run.get("class_profiles");
        if (profilesObj instanceof List) {
            for (Object item : (List<?>) profilesObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> p = (Map<?, ?>) item;
                Object cls = p.get("class");
                append(csv, "class_profile", cls + ".training_fraction", p.get("training_fraction"));
                append(csv, "class_profile", cls + ".training_n", p.get("training_n"));
                append(csv, "class_profile", cls + ".validation_n", p.get("validation_n"));
                append(csv, "class_profile", cls + ".early_oriented_vital_z", p.get("early_oriented_vital_z"));
                append(csv, "class_profile", cls + ".late_oriented_vital_z", p.get("late_oriented_vital_z"));
                append(csv, "class_profile", cls + ".late_minus_early_z", p.get("late_minus_early_z"));
            }
        }

        Object outcomesObj = run.get("outcomes_by_class");
        if (outcomesObj instanceof List) {
            for (Object item : (List<?>) outcomesObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> p = (Map<?, ?>) item;
                Object cls = p.get("class");
                append(csv, "outcome", cls + ".known_outcomes_n", p.get("known_outcomes_n"));
                append(csv, "outcome", cls + ".hospital_deaths", p.get("hospital_deaths"));
                append(csv, "outcome", cls + ".mortality_pct", p.get("mortality_pct"));
                append(csv, "outcome", cls + ".icu_los_median_hours", p.get("icu_los_median_hours"));
            }
        }

        Object varObj = run.get("variability_by_class");
        if (varObj instanceof List) {
            for (Object item : (List<?>) varObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> p = (Map<?, ?>) item;
                Object cls = p.get("class");
                for (String metric : new String[]{"hr_sd_median", "rr_sd_median", "map_sd_median", "spo2_sd_median", "n"}) {
                    append(csv, "variability", cls + "." + metric, p.get(metric));
                }
            }
        }

        Object hrObj = run.get("hr_sd_low_mortality");
        if (hrObj instanceof Map) {
            Map<?, ?> h = (Map<?, ?>) hrObj;
            for (String key : new String[]{"low_n", "high_n", "low_deaths", "high_deaths",
                    "low_mortality_pct", "high_mortality_pct", "threshold_bpm", "note"}) {
                append(csv, "hr_sd", key, h.get(key));
            }
        }

        Object bicObj = run.get("bic_comparison");
        if (bicObj instanceof List) {
            for (Object item : (List<?>) bicObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) item;
                Object k = m.get("k");
                append(csv, "bic", "k" + k + ".bic", m.get("bic"));
                append(csv, "bic", "k" + k + ".mean_max_posterior", m.get("mean_max_posterior"));
            }
        }

        Object cmObj = predObj instanceof Map ? ((Map<?, ?>) predObj).get("confusion_matrix") : null;
        if (cmObj instanceof List) {
            int i = 0;
            for (Object rowObj : (List<?>) cmObj) {
                if (!(rowObj instanceof List)) continue;
                int j = 0;
                for (Object cell : (List<?>) rowObj) {
                    append(csv, "confusion_matrix", "true" + (i + 1) + "_pred" + (j + 1), cell);
                    j++;
                }
                i++;
            }
        }

        Object multiObj = run.get("multi_timepoint");
        if (multiObj instanceof List) {
            for (Object item : (List<?>) multiObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) item;
                Object th = m.get("time_hours");
                append(csv, "multi_timepoint", "t" + th + ".accuracy", m.get("accuracy"));
                append(csv, "multi_timepoint", "t" + th + ".macro_f1", m.get("macro_f1"));
                append(csv, "multi_timepoint", "t" + th + ".brier", m.get("brier"));
                append(csv, "multi_timepoint", "t" + th + ".auc", m.get("highest_late_vital_burden_auc"));
            }
        }

        Object impObj = run.get("feature_importance");
        if (impObj instanceof List) {
            for (Object item : (List<?>) impObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> p = (Map<?, ?>) item;
                append(csv, "importance", String.valueOf(p.get("feature")), p.get("importance"));
            }
        }

        if (predObj instanceof Map) {
            append(csv, "prediction", "auprc", ((Map<?, ?>) predObj).get("auprc"));
            Object pr = ((Map<?, ?>) predObj).get("pr");
            if (pr instanceof List) {
                int i = 0;
                for (Object item : (List<?>) pr) {
                    if (!(item instanceof Map)) continue;
                    Map<?, ?> pt = (Map<?, ?>) item;
                    append(csv, "pr_curve", "pt" + (i++) + ".recall", pt.get("recall"));
                    append(csv, "pr_curve", "pt" + (i - 1) + ".precision", pt.get("precision"));
                }
            }
        }

        Object multiPr = run.get("multi_timepoint");
        if (multiPr instanceof List) {
            for (Object item : (List<?>) multiPr) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) item;
                Object th = m.get("time_hours");
                Object pr = m.get("pr");
                if (!(pr instanceof List)) continue;
                int i = 0;
                for (Object ptObj : (List<?>) pr) {
                    if (!(ptObj instanceof Map)) continue;
                    Map<?, ?> pt = (Map<?, ?>) ptObj;
                    append(csv, "pr_curve", "t" + th + "_pt" + (i++) + ".recall", pt.get("recall"));
                    append(csv, "pr_curve", "t" + th + "_pt" + (i - 1) + ".precision", pt.get("precision"));
                }
            }
        }

        Object baseObj = run.get("baseline_by_class");
        if (baseObj instanceof List) {
            for (Object item : (List<?>) baseObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> p = (Map<?, ?>) item;
                Object cls = p.get("class");
                for (String key : new String[]{"n", "age_median", "male_pct", "icd_source_pct"}) {
                    append(csv, "baseline", cls + "." + key, p.get(key));
                }
            }
        }

        Object adjObj = run.get("adjusted_mortality");
        if (adjObj instanceof Map) {
            Map<?, ?> a = (Map<?, ?>) adjObj;
            append(csv, "adjusted", "n", a.get("n"));
            append(csv, "adjusted", "deaths", a.get("deaths"));
            append(csv, "adjusted", "note", a.get("note"));
            Object terms = a.get("terms");
            if (terms instanceof List) {
                for (Object item : (List<?>) terms) {
                    if (!(item instanceof Map)) continue;
                    Map<?, ?> t = (Map<?, ?>) item;
                    String name = String.valueOf(t.get("term"));
                    append(csv, "adjusted", name + ".or", t.get("or"));
                    append(csv, "adjusted", name + ".ci_low", t.get("ci_low"));
                    append(csv, "adjusted", name + ".ci_high", t.get("ci_high"));
                    append(csv, "adjusted", name + ".p", t.get("p"));
                }
            }
        }

        Object multiA = run.get("multi_timepoint");
        if (multiA instanceof List) {
            for (Object item : (List<?>) multiA) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> m = (Map<?, ?>) item;
                append(csv, "multi_timepoint", "t" + m.get("time_hours") + ".auprc", m.get("auprc"));
            }
        }

        Object sofaObj = run.get("sofa_rebuild");
        if (sofaObj instanceof Map) {
            Map<?, ?> s = (Map<?, ?>) sofaObj;
            for (String key : new String[]{"eligible_n", "windows_ge4comp", "note", "selected_k",
                    "mean_max_posterior", "mortality_by_class"}) {
                append(csv, "sofa_rebuild", key, s.get(key));
            }
            Object classes = s.get("classes");
            if (classes instanceof List) {
                for (Object item : (List<?>) classes) {
                    if (!(item instanceof Map)) continue;
                    Map<?, ?> c = (Map<?, ?>) item;
                    Object cls = c.get("class");
                    for (String key : new String[]{"n", "mean_sofa_0_6h", "mean_sofa_48_72h",
                            "known_outcomes_n", "hospital_deaths", "mortality_pct"}) {
                        append(csv, "sofa_rebuild", cls + "." + key, c.get(key));
                    }
                }
            }
            append(csv, "sofa_rebuild", "train_n", s.get("train_n"));
            append(csv, "sofa_rebuild", "test_n", s.get("test_n"));
            append(csv, "sofa_rebuild", "random_train_n", s.get("random_train_n"));
            append(csv, "sofa_rebuild", "random_test_n", s.get("random_test_n"));
            append(csv, "sofa_rebuild", "vital_sofa_crosstab_n", s.get("vital_sofa_crosstab_n"));
            append(csv, "sofa_rebuild", "vital_sofa_raw_agreement", s.get("vital_sofa_raw_agreement"));
            Object early = s.get("early_prediction");
            if (early instanceof List) {
                for (Object item : (List<?>) early) {
                    if (!(item instanceof Map)) continue;
                    Map<?, ?> m = (Map<?, ?>) item;
                    Object th = m.get("time_hours");
                    append(csv, "sofa_early", "temporal_t" + th + ".accuracy", m.get("accuracy"));
                    append(csv, "sofa_early", "temporal_t" + th + ".macro_f1", m.get("macro_f1"));
                    append(csv, "sofa_early", "temporal_t" + th + ".auc", m.get("highest_late_vital_burden_auc"));
                    append(csv, "sofa_early", "temporal_t" + th + ".auprc", m.get("auprc"));
                    append(csv, "sofa_early", "temporal_t" + th + ".brier", m.get("brier"));
                }
            }
            Object earlyR = s.get("early_prediction_random");
            if (earlyR instanceof List) {
                for (Object item : (List<?>) earlyR) {
                    if (!(item instanceof Map)) continue;
                    Map<?, ?> m = (Map<?, ?>) item;
                    Object th = m.get("time_hours");
                    append(csv, "sofa_early", "random_t" + th + ".accuracy", m.get("accuracy"));
                    append(csv, "sofa_early", "random_t" + th + ".macro_f1", m.get("macro_f1"));
                    append(csv, "sofa_early", "random_t" + th + ".auc", m.get("highest_late_vital_burden_auc"));
                    append(csv, "sofa_early", "random_t" + th + ".auprc", m.get("auprc"));
                }
            }
        }

        Object ageObj = run.get("age_subgroups");
        if (ageObj instanceof List) {
            for (Object item : (List<?>) ageObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> g = (Map<?, ?>) item;
                Object name = g.get("group");
                append(csv, "age_subgroup", name + ".n", g.get("n"));
                append(csv, "age_subgroup", name + ".accuracy", g.get("accuracy"));
                append(csv, "age_subgroup", name + ".macro_f1", g.get("macro_f1"));
                append(csv, "age_subgroup", name + ".auc", g.get("auc"));
                append(csv, "age_subgroup", name + ".auprc", g.get("auprc"));
            }
        }

        Object infObj = run.get("infection_subgroups");
        if (infObj instanceof List) {
            for (Object item : (List<?>) infObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> g = (Map<?, ?>) item;
                Object name = g.get("group");
                append(csv, "infection_subgroup", name + ".n", g.get("n"));
                append(csv, "infection_subgroup", name + ".accuracy", g.get("accuracy"));
                append(csv, "infection_subgroup", name + ".macro_f1", g.get("macro_f1"));
                append(csv, "infection_subgroup", name + ".auc", g.get("auc"));
                append(csv, "infection_subgroup", name + ".auprc", g.get("auprc"));
            }
        }

        Object permObj = run.get("permutation_importance");
        if (permObj instanceof List) {
            for (Object item : (List<?>) permObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> p = (Map<?, ?>) item;
                append(csv, "perm_importance", String.valueOf(p.get("feature")), p.get("importance"));
            }
        }
        Object shiftObj = run.get("feature_shift");
        if (shiftObj instanceof List) {
            for (Object item : (List<?>) shiftObj) {
                if (!(item instanceof Map)) continue;
                Map<?, ?> sft = (Map<?, ?>) item;
                String f = String.valueOf(sft.get("feature"));
                append(csv, "feature_shift", f + ".train_mean", sft.get("train_mean"));
                append(csv, "feature_shift", f + ".test_mean", sft.get("test_mean"));
                append(csv, "feature_shift", f + ".abs_mean_diff_z", sft.get("abs_mean_diff_z"));
            }
        }
        Object labelObj = run.get("label_shift");
        if (labelObj instanceof Map) {
            Map<?, ?> ls = (Map<?, ?>) labelObj;
            append(csv, "label_shift", "train_fractions", ls.get("train_fractions"));
            append(csv, "label_shift", "test_fractions", ls.get("test_fractions"));
            append(csv, "label_shift", "max_abs_diff", ls.get("max_abs_diff"));
        }

        if (predObj instanceof Map) {
            Object ci = ((Map<?, ?>) predObj).get("bootstrap_ci");
            if (ci instanceof Map) {
                Map<?, ?> c = (Map<?, ?>) ci;
                for (String key : new String[]{"reps", "accuracy_lo", "accuracy_hi",
                        "auc_lo", "auc_hi", "auprc_lo", "auprc_hi", "macro_f1_lo", "macro_f1_hi"}) {
                    append(csv, "bootstrap_ci", key, c.get(key));
                }
            }
            Object cal = ((Map<?, ?>) predObj).get("calibration");
            if (cal instanceof List) {
                int i = 0;
                for (Object item : (List<?>) cal) {
                    if (!(item instanceof Map)) continue;
                    Map<?, ?> b = (Map<?, ?>) item;
                    append(csv, "calibration", "bin" + (i++) + ".mean_pred", b.get("mean_pred"));
                    append(csv, "calibration", "bin" + (i - 1) + ".frac_positive", b.get("frac_positive"));
                    append(csv, "calibration", "bin" + (i - 1) + ".n", b.get("n"));
                }
            }
        }
        return csv.toString();
    }

    private static void append(StringBuilder csv, String section, String key, Object value) {
        csv.append(section).append(',').append(esc(key)).append(',').append(esc(value == null ? "" : String.valueOf(value))).append('\n');
    }

    private static String esc(String v) {
        if (v == null) v = "";
        if (v.contains(",") || v.contains("\"") || v.contains("\n")) {
            return '"' + v.replace("\"", "\"\"") + '"';
        }
        return v;
    }

    private static String[] featureNames() {
        String[] names = new String[DIM];
        for (int w = 0; w < WINDOWS.length; w++)
            for (int v = 0; v < VITALS.length; v++)
                names[w * VITALS.length + v] = VITALS[v] + "_" + WINDOWS[w] + "_mean";
        return names;
    }

    private static double orientedSeverity(double[] means, int offset) {
        double sum = 0;
        for (int v = 0; v < 4; v++) {
            double sign = (VITALS[v].equals("HR") || VITALS[v].equals("RR")) ? 1 : -1;
            sum += means[offset + v] * sign;
        }
        return sum / 4.0;
    }

    private static int[] classOrder(Gmm model) {
        Integer[] idx = new Integer[model.k];
        for (int i = 0; i < model.k; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble(c -> orientedSeverity(model.means[c], 12)));
        int[] order = new int[model.k];
        for (int i = 0; i < model.k; i++) order[i] = idx[i];
        return order;
    }

    private static int[] remap(int[] labels, int[] oldToNew) {
        int[] out = new int[labels.length];
        for (int i = 0; i < labels.length; i++) out[i] = oldToNew[labels[i]];
        return out;
    }

    private List<Map<String, Object>> outcomesByClass(List<String> pids, int[] labels, int k) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (pids.isEmpty()) return out;
        Set<String> idSet = new HashSet<>(pids);

        // SmartCare.patient is source of truth for death/discharge type (registry.outcome may lag)
        Map<String, Document> scByPid = new HashMap<>();
        List<Object> scKeys = new ArrayList<>();
        for (String pid : idSet) {
            scKeys.add(pid);
            if (org.bson.types.ObjectId.isValid(pid)) scKeys.add(new org.bson.types.ObjectId(pid));
        }
        Query scq = new Query(Criteria.where("_id").in(scKeys));
        scq.fields().include("dischargedType").include("dischargeType").include("status")
                .include("dischargedStatus").include("patientStatus").include("_id");
        for (Document d : smartcare.find(scq, Document.class, "patient")) {
            scByPid.put(String.valueOf(d.get("_id")), d);
        }

        Map<String, CohortPatient> cohortByPid = new HashMap<>();
        for (CohortPatient p : registry.find(
                Query.query(Criteria.where("patientId").in(idSet)), CohortPatient.class)) {
            if (p.getPatientId() != null) cohortByPid.put(p.getPatientId(), p);
        }

        for (int c = 0; c < k; c++) {
            int known = 0, deaths = 0;
            List<Double> losList = new ArrayList<>();
            for (int i = 0; i < pids.size(); i++) {
                if (labels[i] != c) continue;
                String pid = pids.get(i);
                CohortPatient cp = cohortByPid.get(pid);
                Document sc = scByPid.get(pid);

                boolean outcomeKnown = false;
                boolean dead = false;

                if (sc != null) {
                    for (String key : new String[]{"dischargedType", "dischargeType", "dischargeOutcome", "outcome"}) {
                        Object v = sc.get(key);
                        if (v != null && !String.valueOf(v).isBlank()) {
                            outcomeKnown = true;
                            if (isDeathType(String.valueOf(v))) dead = true;
                            break;
                        }
                    }
                    // status alone: only treat as known when discharged; death only if type says so
                    Object st = sc.get("status");
                    if (!outcomeKnown && st != null && "discharged".equalsIgnoreCase(String.valueOf(st))) {
                        outcomeKnown = true;
                    }
                }

                if (!outcomeKnown && cp != null && cp.getDemographics() != null) {
                    Object dt = cp.getDemographics().get("dischargedType");
                    if (dt == null) dt = cp.getDemographics().get("dischargeType");
                    if (dt != null && !String.valueOf(dt).isBlank()) {
                        outcomeKnown = true;
                        dead = isDeathType(String.valueOf(dt));
                    }
                }

                if (outcomeKnown) {
                    known++;
                    if (dead) deaths++;
                }
                // 负 LOS（出院早于入科）不纳入中位数
                if (cp != null && cp.getIcuAdmissionTime() != null && cp.getIcuDischargeTime() != null
                        && !cp.getIcuDischargeTime().isBefore(cp.getIcuAdmissionTime())) {
                    double hours = java.time.Duration.between(cp.getIcuAdmissionTime(), cp.getIcuDischargeTime()).toMinutes() / 60.0;
                    losList.add(hours);
                }
            }
            Collections.sort(losList);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("class", c + 1);
            row.put("known_outcomes_n", known);
            row.put("hospital_deaths", deaths);
            row.put("mortality_pct", known == 0 ? null : round(100.0 * deaths / known, 1));
            row.put("icu_los_n", losList.size());
            row.put("icu_los_median_hours", losList.isEmpty() ? null : round(losList.get(losList.size() / 2), 1));
            out.add(row);
        }
        return out;
    }

    private static boolean isDeathType(String dischargeType) {
        if (dischargeType == null) return false;
        String s = dischargeType.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return s.contains("死亡") || s.contains("非医嘱") || s.contains("病亡")
                || s.equals("dead") || s.equals("death") || s.contains("expired");
    }

    private static final String[] BEDSIDE_CODES = {"param_HR", "param_resp", "param_HuXiPinLv", "param_nibp_m", "param_spo2"};
    private static final java.util.regex.Pattern NUMBER =
            java.util.regex.Pattern.compile("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?");

    /**
     * Per-class median SD of HR/RR/MAP/SpO2 within four T0-relative windows
     * from SmartCare.bedside (deduped by minute+value).
     */
    private List<Map<String, Object>> variabilityByClass(List<String> pids, int[] labels,
                                                         Map<String, Instant> t0ByPid, int k) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (pids.isEmpty()) return out;
        Map<Integer, List<double[]>> valuesByClass = new HashMap<>(); // per class: list of [16 SD slots] or NaN
        for (int c = 0; c < k; c++) valuesByClass.put(c, new ArrayList<>());

        // Collect per-patient window values: pid -> [window][vital] -> list
        Map<String, List<List<List<Double>>>> byPid = new HashMap<>();
        Set<String> idSet = new HashSet<>(pids);
        List<Object> keys = new ArrayList<>();
        for (String pid : idSet) {
            keys.add(pid);
            if (org.bson.types.ObjectId.isValid(pid)) keys.add(new org.bson.types.ObjectId(pid));
        }
        Query q = new Query(Criteria.where("pid").in(keys)
                .and("code").in(Arrays.asList(BEDSIDE_CODES)).and("valid").ne(false));
        q.fields().include("pid").include("code").include("time").include("strVal");
        try (var it = smartcare.stream(q, Document.class, "bedside")) {
            while (it.hasNext()) {
                Document d = it.next();
                String pid = string(d.get("pid"));
                Instant t0 = t0ByPid.get(pid);
                if (t0 == null) continue;
                Instant time = instant(d.get("time"));
                if (time == null) continue;
                double hours = java.time.Duration.between(t0, time).toMillis() / 3600000.0;
                if (hours < 0 || hours >= 72) continue;
                int vital = vitalIndex(string(d.get("code")));
                if (vital < 0) continue;
                int window = hours < 6 ? 0 : hours < 24 ? 1 : hours < 48 ? 2 : 3;
                String raw = string(d.get("strVal")).replace(",", "");
                java.util.regex.Matcher m = NUMBER.matcher(raw);
                if (!m.find()) continue;
                double value;
                try { value = Double.parseDouble(m.group()); } catch (NumberFormatException e) { continue; }
                if (!Double.isFinite(value)) continue;
                List<List<List<Double>>> windows = byPid.get(pid);
                if (windows == null) {
                    windows = new ArrayList<>();
                    for (int w = 0; w < 4; w++) {
                        List<List<Double>> vs = new ArrayList<>();
                        for (int v = 0; v < 4; v++) vs.add(new ArrayList<>());
                        windows.add(vs);
                    }
                    byPid.put(pid, windows);
                }
                windows.get(window).get(vital).add(value);
            }
        }

        for (int i = 0; i < pids.size(); i++) {
            List<List<List<Double>>> windows = byPid.get(pids.get(i));
            double[] sd = new double[16]; // 4 windows × 4 vitals; NaN if <3 points
            if (windows != null) {
                for (int w = 0; w < 4; w++)
                    for (int v = 0; v < 4; v++) {
                        List<Double> pts = windows.get(w).get(v);
                        sd[w * 4 + v] = pts.size() >= 3 ? sampleSd(pts) : Double.NaN;
                    }
            }
            valuesByClass.get(labels[i]).add(sd);
        }

        for (int c = 0; c < k; c++) {
            List<double[]> rows = valuesByClass.get(c);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("class", c + 1);
            row.put("n", rows.size());
            // median SD by vital over 0–24h (windows 0+1) and 0–72h (all windows)
            row.put("hr_sd_median", medianOfWindowSd(rows, 0, 1, 0)); // HR vital=0
            row.put("rr_sd_median", medianOfWindowSd(rows, 0, 1, 1));
            row.put("map_sd_median", medianOfWindowSd(rows, 0, 1, 2));
            row.put("spo2_sd_median", medianOfWindowSd(rows, 0, 1, 3));
            row.put("hr_sd_0_6h_median", medianOfWindowSd(rows, 0, 0, 0));
            row.put("hr_sd_48_72h_median", medianOfWindowSd(rows, 3, 3, 0));
            row.put("hr_sd_0_72h_median", medianOfWindowSd(rows, 0, 3, 0));
            out.add(row);
        }
        return out;
    }

    /** HR SD < 10 bpm (0–24h) vs ≥10 — coarse mortality comparison on validation set. */
    private Map<String, Object> hrSdLowMortality(List<String> pids, int[] labels,
                                                 Map<String, Instant> t0ByPid) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("threshold_bpm", 10);
        out.put("note", "验证集 0–24h HR 样本 SD；粗死亡率，未调整；对应原文 HR SD<10 的简化描述");
        // Reuse variability load for HR 0-24 only via lightweight pass
        Map<String, Double> hrSd = new HashMap<>();
        Set<String> idSet = new HashSet<>(pids);
        List<Object> keys = new ArrayList<>();
        for (String pid : idSet) {
            keys.add(pid);
            if (org.bson.types.ObjectId.isValid(pid)) keys.add(new org.bson.types.ObjectId(pid));
        }
        Query q = new Query(Criteria.where("pid").in(keys)
                .and("code").in("param_HR").and("valid").ne(false));
        q.fields().include("pid").include("time").include("strVal");
        Map<String, List<Double>> pts = new HashMap<>();
        try (var it = smartcare.stream(q, Document.class, "bedside")) {
            while (it.hasNext()) {
                Document d = it.next();
                String pid = string(d.get("pid"));
                Instant t0 = t0ByPid.get(pid);
                if (t0 == null) continue;
                Instant time = instant(d.get("time"));
                if (time == null) continue;
                double hours = java.time.Duration.between(t0, time).toMillis() / 3600000.0;
                if (hours < 0 || hours >= 24) continue;
                String raw = string(d.get("strVal")).replace(",", "");
                java.util.regex.Matcher m = NUMBER.matcher(raw);
                if (!m.find()) continue;
                double value;
                try { value = Double.parseDouble(m.group()); } catch (NumberFormatException e) { continue; }
                if (!Double.isFinite(value)) continue;
                pts.computeIfAbsent(pid, x -> new ArrayList<>()).add(value);
            }
        }
        for (Map.Entry<String, List<Double>> e : pts.entrySet()) {
            if (e.getValue().size() >= 3) hrSd.put(e.getKey(), sampleSd(e.getValue()));
        }

        Map<String, Document> scByPid = new HashMap<>();
        Query scq = new Query(Criteria.where("_id").in(keys));
        scq.fields().include("dischargedType").include("dischargeType").include("status").include("_id");
        for (Document d : smartcare.find(scq, Document.class, "patient")) {
            scByPid.put(String.valueOf(d.get("_id")), d);
        }

        int lowN = 0, highN = 0, lowD = 0, highD = 0;
        for (int i = 0; i < pids.size(); i++) {
            Double sd = hrSd.get(pids.get(i));
            if (sd == null) continue;
            Document sc = scByPid.get(pids.get(i));
            Boolean dead = deathFromSmartcare(sc);
            if (dead == null) continue;
            if (sd < 10) {
                lowN++;
                if (dead) lowD++;
            } else {
                highN++;
                if (dead) highD++;
            }
        }
        out.put("low_n", lowN);
        out.put("high_n", highN);
        out.put("low_deaths", lowD);
        out.put("high_deaths", highD);
        out.put("low_mortality_pct", lowN == 0 ? null : round(100.0 * lowD / lowN, 1));
        out.put("high_mortality_pct", highN == 0 ? null : round(100.0 * highD / highN, 1));
        return out;
    }

    private Boolean deathFromSmartcare(Document sc) {
        if (sc == null) return null;
        for (String key : new String[]{"dischargedType", "dischargeType", "dischargeOutcome", "outcome"}) {
            Object v = sc.get(key);
            if (v != null && !String.valueOf(v).isBlank()) return isDeathType(String.valueOf(v));
        }
        Object st = sc.get("status");
        if (st != null && "discharged".equalsIgnoreCase(String.valueOf(st))) return false;
        return null;
    }

    /**
     * Rebuild SOFA-like window totals from raw sources, fit GMM K=3,
     * evaluate early-window prediction under temporal split, and cross-tab vs vital trajectory.
     */
    private Map<String, Object> sofaRebuild(Map<String, Instant> t0ByPid,
                                            Map<String, Integer> yearsByPid,
                                            Map<String, Integer> vitalClassByPid) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("note", "原始分项重建：P/F或FiO2+PO2、PLT、TBIL、MAP/升压药、Cr/尿量、GCS；缺项不记0；≥4/6分项且≥3窗才纳入");
        if (t0ByPid.isEmpty()) {
            out.put("eligible_n", 0);
            out.put("classes", Collections.emptyList());
            return out;
        }
        Set<String> pids = t0ByPid.keySet();
        List<Object> keys = new ArrayList<>();
        for (String pid : pids) {
            keys.add(pid);
            if (org.bson.types.ObjectId.isValid(pid)) keys.add(new org.bson.types.ObjectId(pid));
        }

        // pid -> window -> component-specific value lists (NOT mixed)
        Map<String, List<Map<String, List<Double>>>> obs = new HashMap<>();
        for (String pid : pids) {
            List<Map<String, List<Double>>> wins = new ArrayList<>();
            for (int w = 0; w < 4; w++) {
                Map<String, List<Double>> comps = new HashMap<>();
                // resp split by type
                comps.put("po2", new ArrayList<>());
                comps.put("fio2", new ArrayList<>());
                comps.put("pf", new ArrayList<>());
                comps.put("plt", new ArrayList<>());
                comps.put("bili", new ArrayList<>());
                comps.put("cr", new ArrayList<>());   // creatinine only
                comps.put("uo", new ArrayList<>());   // urine only
                comps.put("map", new ArrayList<>());
                comps.put("pressor", new ArrayList<>());
                comps.put("gcs", new ArrayList<>());
                wins.add(comps);
            }
            obs.put(pid, wins);
        }

        // Labs (patientId is string in registry)
        Query labQ = new Query(Criteria.where("patientId").in(pids)
                .and("itemCode").in(Arrays.asList("PLT", "TBIL", "sCr", "cr", "CREA", "PO2", "P/F")));
        labQ.fields().include("patientId").include("itemCode").include("eventTime").include("value").include("result");
        for (Document d : registry.find(labQ, Document.class, "lab_series")) {
            String pid = d.getString("patientId");
            Instant t0 = t0ByPid.get(pid);
            if (t0 == null) continue;
            Instant time = instant(d.get("eventTime"));
            int w = windowIndex(t0, time);
            if (w < 0) continue;
            String code = d.getString("itemCode");
            Double val = numberValue(d.get("value"), d.get("result"));
            if (val == null) continue;
            Map<String, List<Double>> comps = obs.get(pid).get(w);
            switch (code) {
                case "PLT": comps.get("plt").add(val); break;
                case "TBIL": comps.get("bili").add(val); break;
                case "sCr": case "cr": case "CREA": comps.get("cr").add(val); break;
                case "PO2": comps.get("po2").add(val); break; // mmHg
                case "P/F": {
                    double pf = val >= 10 ? val : val * 100;
                    comps.get("pf").add(pf);
                    break;
                }
            }
        }

        // Bedside: FiO2, MAP, urine, GCS — query with string+ObjectId keys
        Query bedQ = new Query(Criteria.where("pid").in(keys)
                .and("code").in(Arrays.asList("param_FiO2", "param_XiYangNongdu", "param_nibp_m",
                        "param_niaoLiang", "param_score_gcs_obs")));
        bedQ.fields().include("pid").include("code").include("time").include("strVal");
        try (var it = smartcare.stream(bedQ, Document.class, "bedside")) {
            while (it.hasNext()) {
                Document d = it.next();
                String pid = string(d.get("pid"));
                Instant t0 = t0ByPid.get(pid);
                if (t0 == null) continue;
                int w = windowIndex(t0, instant(d.get("time")));
                if (w < 0) continue;
                String code = string(d.get("code"));
                Double val = numberValue(null, d.get("strVal"));
                if (val == null) continue;
                Map<String, List<Double>> comps = obs.get(pid).get(w);
                switch (code) {
                    case "param_FiO2":
                    case "param_XiYangNongdu": {
                        // store as FiO2 % only
                        double pct = val <= 1.5 ? val * 100 : val;
                        if (pct >= 21 && pct <= 100) comps.get("fio2").add(pct);
                        break;
                    }
                    case "param_nibp_m": comps.get("map").add(val); break;
                    case "param_niaoLiang": comps.get("uo").add(val); break; // volume marker, scored separately
                    case "param_score_gcs_obs": comps.get("gcs").add(val); break;
                }
            }
        }

        // GCS from score collection (string + ObjectId keys)
        Query gcsQ = new Query(Criteria.where("pid").in(keys).and("scoreType").is("gcsScore").and("valid").is(true));
        gcsQ.fields().include("pid").include("time").include("totalScore").include("score");
        for (Document d : smartcare.find(gcsQ, Document.class, "score")) {
            String pid = string(d.get("pid"));
            Instant t0 = t0ByPid.get(pid);
            if (t0 == null) continue;
            int w = windowIndex(t0, instant(d.get("time")));
            if (w < 0) continue;
            Double g = numberValue(d.get("totalScore"), d.get("score"));
            if (g != null) obs.get(pid).get(w).get("gcs").add(g);
        }

        // Vasopressors for CV (string + ObjectId keys)
        Query drugQ = new Query(Criteria.where("pid").in(keys));
        drugQ.fields().include("pid").include("startTime").include("drugList");
        try (var it = smartcare.stream(drugQ, Document.class, "drugExe")) {
            while (it.hasNext()) {
                Document d = it.next();
                String pid = string(d.get("pid"));
                Instant t0 = t0ByPid.get(pid);
                if (t0 == null) continue;
                int w = windowIndex(t0, instant(d.get("startTime")));
                if (w < 0) continue;
                Object list = d.get("drugList");
                if (!(list instanceof List)) continue;
                boolean hit = false;
                for (Object o : (List<?>) list) {
                    if (!(o instanceof Document)) continue;
                    Document item = (Document) o;
                    String name = string(item.get("name")) + " " + string(item.get("drugName"))
                            + " " + string(item.get("productName"));
                    if (vasopressorMatch(name)) { hit = true; break; }
                }
                if (hit) obs.get(pid).get(w).get("pressor").add(1.0);
            }
        }

        // Score windows
        List<String> eligible = new ArrayList<>();
        Map<String, double[]> sofaByPid = new HashMap<>();
        Map<String, int[]> compCounts = new HashMap<>();
        int windowsGe4 = 0;
        for (String pid : pids) {
            double[] totals = new double[]{Double.NaN, Double.NaN, Double.NaN, Double.NaN};
            int[] counts = new int[4];
            int okWins = 0;
            for (int w = 0; w < 4; w++) {
                Map<String, List<Double>> comps = obs.get(pid).get(w);
                int scored = 0;
                double sum = 0;
                Double respScore = scoreResp(comps.get("pf"), comps.get("po2"), comps.get("fio2"));
                if (respScore != null) { scored++; sum += respScore; }
                Double plt = scorePlt(comps.get("plt"));
                if (plt != null) { scored++; sum += plt; }
                Double bili = scoreBili(comps.get("bili"));
                if (bili != null) { scored++; sum += bili; }
                Double cv = scoreCv(comps.get("map"), comps.get("pressor"));
                if (cv != null) { scored++; sum += cv; }
                Double renal = scoreRenal(comps.get("cr"), comps.get("uo"));
                if (renal != null) { scored++; sum += renal; }
                Double gcs = scoreGcs(comps.get("gcs"));
                if (gcs != null) { scored++; sum += gcs; }
                counts[w] = scored;
                if (scored >= 4) {
                    totals[w] = sum;
                    okWins++;
                    windowsGe4++;
                }
            }
            compCounts.put(pid, counts);
            sofaByPid.put(pid, totals);
            if (okWins >= 3) eligible.add(pid);
        }

        out.put("eligible_n", eligible.size());
        out.put("windows_ge4comp", windowsGe4);
        out.put("cohort_n", pids.size());

        if (eligible.size() < 50) {
            out.put("note", out.get("note") + "；合格样本不足50，未拟合 SOFA GMM");
            out.put("classes", Collections.emptyList());
            return out;
        }

        // Feature: 4 window SOFA totals (fill missing with row mean of available windows)
        List<String> ePids = eligible;
        double[][] xRaw = new double[ePids.size()][4];
        for (int i = 0; i < ePids.size(); i++) {
            double[] t = sofaByPid.get(ePids.get(i));
            double fill = 0; int nf = 0;
            for (double v : t) if (!Double.isNaN(v)) { fill += v; nf++; }
            fill = nf == 0 ? 0 : fill / nf;
            for (int w = 0; w < 4; w++) xRaw[i][w] = Double.isNaN(t[w]) ? fill : t[w];
        }

        // Temporal split indices BEFORE any fit (no leakage for early-prediction eval)
        List<Integer> trainIdx = new ArrayList<>(), testIdx = new ArrayList<>();
        for (int i = 0; i < ePids.size(); i++) {
            Integer y = yearsByPid.get(ePids.get(i));
            if (y == null) continue;
            if (y <= 2024) trainIdx.add(i);
            else if (y >= 2025) testIdx.add(i);
        }
        boolean leakageSafeEarlyEval = trainIdx.size() >= 50 && testIdx.size() >= 50;
        List<Integer> fitIdx = leakageSafeEarlyEval ? trainIdx : new ArrayList<>();
        if (!leakageSafeEarlyEval) {
            // Descriptive GMM on all eligible; early-prediction eval will be skipped
            for (int i = 0; i < ePids.size(); i++) fitIdx.add(i);
            out.put("note", out.get("note") + "；时间训练样本不足50，SOFA类为全量描述性拟合，不做无泄露早期预测评估");
        }

        // Fit z-score on fit set only
        double[] mean = new double[4];
        double[] sd = new double[4];
        for (int j = 0; j < 4; j++) {
            double m = 0;
            for (int i : fitIdx) m += xRaw[i][j];
            m /= fitIdx.size();
            double v = 0;
            for (int i : fitIdx) v += (xRaw[i][j] - m) * (xRaw[i][j] - m);
            double s = Math.sqrt(v / fitIdx.size());
            if (s < 1e-9) s = 1;
            mean[j] = m; sd[j] = s;
        }
        double[][] xFit = new double[fitIdx.size()][4];
        for (int r = 0; r < fitIdx.size(); r++)
            for (int j = 0; j < 4; j++) xFit[r][j] = (xRaw[fitIdx.get(r)][j] - mean[j]) / sd[j];

        // Fit GMM on fit set
        Gmm best = null;
        for (int seed = 51; seed <= 55; seed++) {
            Gmm m = gmmFit(xFit, 3, seed);
            if (m != null && (best == null || m.bic < best.bic)) best = m;
        }
        if (best == null) {
            out.put("note", out.get("note") + "；SOFA GMM 拟合失败");
            out.put("classes", Collections.emptyList());
            return out;
        }
        final Gmm sofaModel = best;

        // Order classes by late-window mean ascending
        Integer[] order = new Integer[3];
        for (int i = 0; i < 3; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingDouble(c -> sofaModel.means[c][3]));

        // Label ALL eligible by posterior to TRAIN model (test never seen in fit)
        double[][] xAll = new double[ePids.size()][4];
        for (int i = 0; i < ePids.size(); i++)
            for (int j = 0; j < 4; j++) xAll[i][j] = (xRaw[i][j] - mean[j]) / sd[j];
        double[][] allP = posterior(xAll, sofaModel);
        int[] rawLabels = argmaxRows(allP);
        int[] labels = new int[rawLabels.length];
        for (int i = 0; i < labels.length; i++) {
            for (int newC = 0; newC < 3; newC++) if (order[newC] == rawLabels[i]) labels[i] = newC;
        }
        double[][] trainP = posterior(xFit, sofaModel);
        // remap fit posterior columns to ordered classes for mean_max_posterior
        double[][] trainPOrdered = new double[trainP.length][3];
        for (int i = 0; i < trainP.length; i++)
            for (int newC = 0; newC < 3; newC++) trainPOrdered[i][newC] = trainP[i][order[newC]];

        // Outcomes per SOFA class
        List<Map<String, Object>> classes = new ArrayList<>();
        for (int c = 0; c < 3; c++) {
            List<String> classPids = new ArrayList<>();
            List<Integer> idxs = new ArrayList<>();
            for (int i = 0; i < labels.length; i++) if (labels[i] == c) { classPids.add(ePids.get(i)); idxs.add(i); }
            double s06 = 0, s48 = 0; int n06 = 0, n48 = 0;
            for (int i : idxs) {
                double[] t = sofaByPid.get(ePids.get(i));
                if (!Double.isNaN(t[0])) { s06 += t[0]; n06++; }
                if (!Double.isNaN(t[3])) { s48 += t[3]; n48++; }
            }
            int[] zeros = new int[classPids.size()];
            List<Map<String, Object>> ocList = outcomesByClass(classPids, zeros, 1);
            Map<String, Object> outcome = ocList.isEmpty() ? new LinkedHashMap<>() : ocList.get(0);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("class", c + 1);
            row.put("n", classPids.size());
            row.put("mean_sofa_0_6h", n06 == 0 ? null : round(s06 / n06, 2));
            row.put("mean_sofa_48_72h", n48 == 0 ? null : round(s48 / n48, 2));
            row.put("known_outcomes_n", outcome.get("known_outcomes_n"));
            row.put("hospital_deaths", outcome.get("hospital_deaths"));
            row.put("mortality_pct", outcome.get("mortality_pct"));
            classes.add(row);
        }

        out.put("selected_k", 3);
        out.put("mean_max_posterior", round(meanMaxPosterior(trainPOrdered), 4));
        out.put("bic", round(sofaModel.bic, 2));
        out.put("classes", classes);
        out.put("leakage_control", leakageSafeEarlyEval
                ? "z与GMM仅在≤2024训练集拟合；测试集仅做变换与后验打标"
                : "时间训练不足50：类为全量描述性拟合，未做无泄露早期预测评估");
        out.put("fit_n", fitIdx.size());
        out.put("method", "四窗SOFA总分对角GMM K=3；按48–72h均值升序命名C1→C3（恢复向→恶化向）");

        // Temporal split early prediction — only when leakage-safe fit was used
        List<String> sTrain = new ArrayList<>(), sTest = new ArrayList<>();
        for (String pid : ePids) {
            Integer y = yearsByPid.get(pid);
            if (y == null) continue;
            if (y <= 2024) sTrain.add(pid);
            else if (y >= 2025) sTest.add(pid);
        }
        Map<String, Integer> sofaClassByPid = new HashMap<>();
        for (int i = 0; i < ePids.size(); i++) sofaClassByPid.put(ePids.get(i), labels[i] + 1);

        if (leakageSafeEarlyEval) {
            double[][] xt = sofaFeatures(sofaByPid, sTrain, false);
            double[][] xv = sofaFeatures(sofaByPid, sTest, false);
            int[] yt = new int[sTrain.size()], yv = new int[sTest.size()];
            for (int i = 0; i < sTrain.size(); i++) yt[i] = sofaClassByPid.get(sTrain.get(i)) - 1;
            for (int i = 0; i < sTest.size(); i++) yv[i] = sofaClassByPid.get(sTest.get(i)) - 1;
            zFitApply(xt, xv);

            // t=6h: first window only; t=24h: first two windows
            List<Map<String, Object>> sofaMulti = new ArrayList<>();
            int[][] cuts = {{1, 6}, {2, 24}};
            for (int[] cut : cuts) {
                double[][] a = firstCols(xt, cut[0]);
                double[][] b = firstCols(xv, cut[0]);
                double[][] w = softmaxFit(a, yt, 3);
                double[][] p = softmaxPredict(b, w);
                Map<String, Object> m = metrics(yv, p, 3);
                m.put("time_hours", cut[1]);
                m.put("brier", round(brierScore(yv, p, 3), 4));
                m.put("auprc", auprc(yv, p, 2));
                m.put("roc", rocPoints(yv, p, 2));
                m.put("pr", prPoints(yv, p, 2));
                sofaMulti.add(m);
            }
            out.put("early_prediction", sofaMulti);
            out.put("train_n", sTrain.size());
            out.put("test_n", sTest.size());
        }

        // Random-split sensitivity (paper: random vs temporal AUC)
        if (ePids.size() >= 80) {
            List<String> shuffled = new ArrayList<>(ePids);
            Collections.shuffle(shuffled, new Random(2026));
            int cut = shuffled.size() / 2;
            List<String> rTrain = shuffled.subList(0, cut);
            List<String> rTest = shuffled.subList(cut, shuffled.size());
            if (rTrain.size() >= 40 && rTest.size() >= 40) {
                double[][] xt = sofaFeatures(sofaByPid, rTrain, false);
                double[][] xv = sofaFeatures(sofaByPid, rTest, false);
                int[] yt = new int[rTrain.size()], yv = new int[rTest.size()];
                for (int i = 0; i < rTrain.size(); i++) yt[i] = sofaClassByPid.get(rTrain.get(i)) - 1;
                for (int i = 0; i < rTest.size(); i++) yv[i] = sofaClassByPid.get(rTest.get(i)) - 1;
                zFitApply(xt, xv);
                List<Map<String, Object>> randomMulti = new ArrayList<>();
                int[][] cuts = {{1, 6}, {2, 24}};
                for (int[] cut2 : cuts) {
                    double[][] a = firstCols(xt, cut2[0]);
                    double[][] b = firstCols(xv, cut2[0]);
                    double[][] w = softmaxFit(a, yt, 3);
                    double[][] p = softmaxPredict(b, w);
                    Map<String, Object> m = metrics(yv, p, 3);
                    m.put("time_hours", cut2[1]);
                    m.put("brier", round(brierScore(yv, p, 3), 4));
                    m.put("auprc", auprc(yv, p, 2));
                    randomMulti.add(m);
                }
                out.put("early_prediction_random", randomMulti);
                out.put("random_train_n", rTrain.size());
                out.put("random_test_n", rTest.size());
            }
        }

        // Cross-tab vital trajectory × SOFA class (patients in both)
        int[][] cross = new int[3][3];
        int crossN = 0;
        for (String pid : ePids) {
            Integer vc = vitalClassByPid.get(pid);
            Integer sc = sofaClassByPid.get(pid);
            if (vc == null || sc == null || vc < 1 || vc > 3 || sc < 1 || sc > 3) continue;
            cross[vc - 1][sc - 1]++;
            crossN++;
        }
        if (crossN >= 30) {
            List<List<Integer>> crossList = new ArrayList<>();
            for (int[] row : cross) {
                List<Integer> r = new ArrayList<>();
                for (int v : row) r.add(v);
                crossList.add(r);
            }
            out.put("vital_sofa_crosstab", crossList);
            out.put("vital_sofa_crosstab_n", crossN);
            // simple agreement: diagonal / n after best permutation is hard; report raw diagonal fraction
            int diag = cross[0][0] + cross[1][1] + cross[2][2];
            out.put("vital_sofa_raw_agreement", round(100.0 * diag / crossN, 1));
        }
        return out;
    }

    /** 4 window SOFA totals, NaN→row mean fill. */
    private static double[][] sofaFeatures(Map<String, double[]> sofaByPid, List<String> pids, boolean unused) {
        double[][] x = new double[pids.size()][4];
        for (int i = 0; i < pids.size(); i++) {
            double[] t = sofaByPid.get(pids.get(i));
            double fill = 0; int nf = 0;
            for (double v : t) if (!Double.isNaN(v)) { fill += v; nf++; }
            fill = nf == 0 ? 0 : fill / nf;
            for (int w = 0; w < 4; w++) x[i][w] = Double.isNaN(t[w]) ? fill : t[w];
        }
        return x;
    }

    /** Mean accuracy drop when each early feature is shuffled on validation set. */
    private List<Map<String, Object>> permutationImportance(double[][] x, int[] y,
                                                            double[][] w, String[] names, int k, int repeats) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (x.length < 20) return out;
        double[][] baseP = softmaxPredict(x, w);
        int baseCorrect = 0;
        for (int i = 0; i < y.length; i++) {
            int best = 0;
            for (int c = 1; c < k; c++) if (baseP[i][c] > baseP[i][best]) best = c;
            if (best == y[i]) baseCorrect++;
        }
        double baseAcc = (double) baseCorrect / y.length;
        Random rng = new Random(42);
        for (int j = 0; j < x[0].length && j < names.length; j++) {
            double drops = 0;
            for (int r = 0; r < repeats; r++) {
                double[][] xp = new double[x.length][];
                for (int i = 0; i < x.length; i++) xp[i] = x[i].clone();
                for (int i = xp.length - 1; i > 0; i--) {
                    int n = rng.nextInt(i + 1);
                    double tmp = xp[i][j];
                    xp[i][j] = xp[n][j];
                    xp[n][j] = tmp;
                }
                double[][] p = softmaxPredict(xp, w);
                int correct = 0;
                for (int i = 0; i < y.length; i++) {
                    int best = 0;
                    for (int c = 1; c < k; c++) if (p[i][c] > p[i][best]) best = c;
                    if (best == y[i]) correct++;
                }
                drops += baseAcc - (double) correct / y.length;
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("feature", names[j]);
            row.put("importance", round(drops / repeats, 4));
            row.put("baseline_accuracy", round(baseAcc, 4));
            out.add(row);
        }
        out.sort((a, b) -> Double.compare((Double) b.get("importance"), (Double) a.get("importance")));
        return out;
    }

    /** Train vs test raw feature mean difference in train-SD units (top movers). */
    private List<Map<String, Object>> featureShift(List<double[]> train, List<double[]> test, String[] names) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (train.isEmpty() || test.isEmpty()) return out;
        for (int j = 0; j < names.length; j++) {
            double tm = 0, tsd = 0, vm = 0;
            int tn = 0, vn = 0;
            for (double[] r : train) if (!Double.isNaN(r[j])) { tm += r[j]; tn++; }
            for (double[] r : test) if (!Double.isNaN(r[j])) { vm += r[j]; vn++; }
            if (tn < 5 || vn < 5) continue;
            tm /= tn; vm /= vn;
            for (double[] r : train) if (!Double.isNaN(r[j])) tsd += (r[j] - tm) * (r[j] - tm);
            tsd = Math.sqrt(tsd / Math.max(1, tn - 1));
            if (tsd < 1e-9) tsd = 1;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("feature", names[j]);
            row.put("train_mean", round(tm, 3));
            row.put("test_mean", round(vm, 3));
            row.put("abs_mean_diff_z", round(Math.abs(vm - tm) / tsd, 3));
            out.add(row);
        }
        out.sort((a, b) -> Double.compare((Double) b.get("abs_mean_diff_z"), (Double) a.get("abs_mean_diff_z")));
        if (out.size() > 16) return new ArrayList<>(out.subList(0, 16));
        return out;
    }

    /** Class label distribution train vs test. */
    private Map<String, Object> labelShift(int[] ytrain, int[] ytest, int k) {
        Map<String, Object> out = new LinkedHashMap<>();
        double[] tr = new double[k], te = new double[k];
        for (int l : ytrain) if (l >= 0 && l < k) tr[l]++;
        for (int l : ytest) if (l >= 0 && l < k) te[l]++;
        List<Double> trF = new ArrayList<>(), teF = new ArrayList<>();
        double maxDiff = 0;
        for (int c = 0; c < k; c++) {
            double a = ytrain.length == 0 ? 0 : tr[c] / ytrain.length;
            double b = ytest.length == 0 ? 0 : te[c] / ytest.length;
            trF.add(round(a, 4));
            teF.add(round(b, 4));
            maxDiff = Math.max(maxDiff, Math.abs(a - b));
        }
        out.put("train_fractions", trF);
        out.put("test_fractions", teF);
        out.put("max_abs_diff", round(maxDiff, 4));
        out.put("note", "轨迹类占比 train vs test；偏移大时时间验证预测会变差");
        return out;
    }

    /** Keyword-based infection source buckets from diagnosis fields (paper Table 2 style). */
    private List<Map<String, Object>> infectionSubgroupPrediction(List<String> testPids, int[] ytest,
                                                                 double[][] earlyTest, double[][] predictor, int k) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (testPids.isEmpty()) return out;
        Set<String> idSet = new HashSet<>(testPids);
        Map<String, CohortPatient> byPid = new HashMap<>();
        for (CohortPatient p : registry.find(
                Query.query(Criteria.where("patientId").in(idSet)), CohortPatient.class)) {
            if (p.getPatientId() != null) byPid.put(p.getPatientId(), p);
        }
        double[][] probs = softmaxPredict(earlyTest, predictor);
        Map<String, List<Integer>> groups = new LinkedHashMap<>();
        for (int i = 0; i < testPids.size(); i++) {
            CohortPatient p = byPid.get(testPids.get(i));
            if (p == null) continue;
            String src = infectionSource(p);
            groups.computeIfAbsent(src, x -> new ArrayList<>()).add(i);
        }
        for (Map.Entry<String, List<Integer>> e : groups.entrySet()) {
            List<Integer> idx = e.getValue();
            if (idx.size() < 30) continue;
            int[] ys = new int[idx.size()];
            double[][] ps = new double[idx.size()][k];
            for (int i = 0; i < idx.size(); i++) {
                int src = idx.get(i);
                ys[i] = ytest[src];
                System.arraycopy(probs[src], 0, ps[i], 0, k);
            }
            Map<String, Object> m = metrics(ys, ps, k);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("group", e.getKey());
            row.put("n", idx.size());
            row.put("accuracy", m.get("accuracy"));
            row.put("macro_f1", m.get("macro_f1"));
            row.put("auc", m.get("highest_late_vital_burden_auc"));
            row.put("auprc", auprc(ys, ps, k - 1));
            row.put("brier", brierScore(ys, ps, k));
            out.add(row);
        }
        out.sort((a, b) -> Integer.compare((Integer) b.get("n"), (Integer) a.get("n")));
        return out;
    }

    private static String infectionSource(CohortPatient p) {
        StringBuilder text = new StringBuilder();
        if (p.getDiagnosisLabel() != null) text.append(p.getDiagnosisLabel()).append(' ');
        if (p.getDemographics() != null) {
            Object d = p.getDemographics().get("admissionDiagnosis");
            if (d != null) text.append(d);
            Object d2 = p.getDemographics().get("primaryDiagnosis");
            if (d2 != null) text.append(' ').append(d2);
        }
        String t = text.toString();
        if (t.isBlank()) return "未知";
        if (t.contains("肺") || t.contains("呼吸") || t.contains("肺炎") || t.toLowerCase(Locale.ROOT).contains("pneumonia")) return "肺部";
        if (t.contains("腹") || t.contains("肝胆") || t.contains("消化")) return "腹部";
        if (t.contains("尿") || t.contains("肾") || t.contains("泌尿")) return "泌尿";
        if (t.contains("皮肤") || t.contains("软组织") || t.contains("创面")) return "皮肤软组织";
        if (t.contains("血流") || t.contains("菌血症") || t.contains("败血症") && t.contains("血")) return "血流";
        return "其他/未知";
    }

    /** Age &lt;65 vs ≥65 metrics for the fixed 0–24h vital predictor on test set. */
    private List<Map<String, Object>> ageSubgroupPrediction(List<String> testPids, int[] ytest,
                                                            double[][] earlyTest, double[][] predictor, int k) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (testPids.isEmpty()) return out;
        Set<String> idSet = new HashSet<>(testPids);
        Map<String, CohortPatient> byPid = new HashMap<>();
        for (CohortPatient p : registry.find(
                Query.query(Criteria.where("patientId").in(idSet)), CohortPatient.class)) {
            if (p.getPatientId() != null) byPid.put(p.getPatientId(), p);
        }
        double[][] probs = softmaxPredict(earlyTest, predictor);

        List<Integer> idxYoung = new ArrayList<>(), idxOld = new ArrayList<>();
        for (int i = 0; i < testPids.size(); i++) {
            CohortPatient p = byPid.get(testPids.get(i));
            if (p == null) continue;
            Double age = ageOf(p);
            if (age == null) continue;
            if (age < 65) idxYoung.add(i); else idxOld.add(i);
        }
        for (Object[] grp : new Object[][]{{"<65", idxYoung}, {"≥65", idxOld}}) {
            @SuppressWarnings("unchecked")
            List<Integer> idx = (List<Integer>) grp[1];
            if (idx.size() < 30) continue;
            int[] ys = new int[idx.size()];
            double[][] ps = new double[idx.size()][k];
            for (int i = 0; i < idx.size(); i++) {
                int src = idx.get(i);
                ys[i] = ytest[src];
                System.arraycopy(probs[src], 0, ps[i], 0, k);
            }
            Map<String, Object> m = metrics(ys, ps, k);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("group", grp[0]);
            row.put("n", idx.size());
            row.put("accuracy", m.get("accuracy"));
            row.put("macro_f1", m.get("macro_f1"));
            row.put("auc", m.get("highest_late_vital_burden_auc"));
            row.put("auprc", auprc(ys, ps, k - 1));
            row.put("brier", brierScore(ys, ps, k));
            out.add(row);
        }
        return out;
    }

    private static void zFitApply(double[][] train, double[][] test) {
        for (int j = 0; j < train[0].length; j++) {
            double mean = 0;
            for (double[] r : train) mean += r[j];
            mean /= train.length;
            double var = 0;
            for (double[] r : train) var += (r[j] - mean) * (r[j] - mean);
            double sd = Math.sqrt(var / train.length);
            if (sd < 1e-9) sd = 1;
            for (double[] r : train) r[j] = (r[j] - mean) / sd;
            for (double[] r : test) r[j] = (r[j] - mean) / sd;
        }
    }

    private static int windowIndex(Instant t0, Instant time) {
        if (t0 == null || time == null) return -1;
        double hours = java.time.Duration.between(t0, time).toMillis() / 3600000.0;
        if (hours < 0 || hours >= 72) return -1;
        if (hours < 6) return 0;
        if (hours < 24) return 1;
        if (hours < 48) return 2;
        return 3;
    }

    private static Double numberValue(Object primary, Object secondary) {
        Object v = primary != null ? primary : secondary;
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v == null) return null;
        String s = String.valueOf(v).replace(",", "");
        java.util.regex.Matcher m = NUMBER.matcher(s);
        if (m.find()) try { return Double.parseDouble(m.group()); } catch (NumberFormatException ignored) { }
        return null;
    }

    private static boolean vasopressorMatch(String name) {
        String t = name.toLowerCase(Locale.ROOT);
        String[] terms = {"去甲肾上腺素", "肾上腺素", "多巴胺", "多巴酚丁胺", "间羟胺", "去氧肾上腺素",
                "血管加压素", "垂体后叶", "特利加压素", "norepinephrine", "epinephrine", "dopamine",
                "dobutamine", "vasopressin", "terlipressin", "phenylephrine"};
        for (String term : terms) if (t.contains(term)) return true;
        return false;
    }

    /**
     * Respiratory SOFA from separated P/F, PaO2, FiO2 lists.
     * Prefer explicit P/F; only then PaO2/(FiO2/100). Never treat FiO2% as P/F.
     */
    private static Double scoreResp(List<Double> pfVals, List<Double> po2Vals, List<Double> fio2Vals) {
        Double pf = null;
        if (pfVals != null) {
            for (double v : pfVals) {
                if (v >= 50 && v <= 800) {
                    if (pf == null || v < pf) pf = v; // worst (lowest) P/F
                }
            }
        }
        if (pf == null && po2Vals != null && fio2Vals != null && !po2Vals.isEmpty() && !fio2Vals.isEmpty()) {
            double po2 = median(po2Vals);
            double fio2 = median(fio2Vals);
            if (fio2 > 0) pf = po2 / (fio2 / 100.0);
        }
        if (pf == null) return null;
        if (pf >= 400) return 0.0;
        if (pf >= 300) return 1.0;
        if (pf >= 200) return 2.0;
        if (pf >= 100) return 3.0;
        return 4.0;
    }

    private static Double scorePlt(List<Double> vals) {
        if (vals == null || vals.isEmpty()) return null;
        double plt = median(vals); // ×10^9/L
        if (plt > 1000) plt = plt / 1000.0;
        if (plt < 20) return 4.0;
        if (plt < 50) return 3.0;
        if (plt < 100) return 2.0;
        if (plt < 150) return 1.0;
        return 0.0;
    }

    /** Vincent 1996 SOFA bilirubin (mg/dL): <1.2=0, 1.2–1.9=1, 2.0–5.9=2, 6.0–11.9=3, ≥12=4. */
    private static Double scoreBili(List<Double> vals) {
        if (vals == null || vals.isEmpty()) return null;
        double b = median(vals);
        // μmol/L is typical in CN labs: convert when value cannot be mg/dL SOFA range
        // mg/dL SOFA max relevant is ~12; values >20 are almost certainly μmol/L
        // 20 μmol/L ≈ 1.17 mg/dL (score 0), 50 μmol/L ≈ 2.92 mg/dL (score 2)
        if (b > 20) b = b / 17.1;
        if (b >= 12.0) return 4.0;
        if (b >= 6.0) return 3.0;
        if (b >= 2.0) return 2.0;
        if (b >= 1.2) return 1.0;
        return 0.0;
    }

    private static Double scoreCv(List<Double> mapVals, List<Double> pressorVals) {
        boolean pressor = pressorVals != null && !pressorVals.isEmpty();
        Double map = null;
        if (mapVals != null) {
            for (double v : mapVals) {
                if (v > 20 && v < 200) {
                    if (map == null || v < map) map = v;
                }
            }
        }
        if (pressor) return 3.0; // dose tiers collapsed (no reliable dose)
        if (map != null && map < 70) return 1.0;
        if (map != null) return 0.0;
        return null;
    }

    /**
     * Renal SOFA from SEPARATED creatinine and urine lists.
     * Cr (mg/dL): ≥5.0=4, 3.5–4.9=3, 2.0–3.4=2, 1.2–1.9=1, else 0.
     * UO: only applied when we have a windowed volume interpreted as low-output marker;
     * Cr scores alone are used when UO missing. Never mix raw Cr μmol/L with mL.
     */
    private static Double scoreRenal(List<Double> crVals, List<Double> uoVals) {
        Double cr = null;
        if (crVals != null && !crVals.isEmpty()) {
            double raw = median(crVals);
            // unit: if clearly μmol/L (≥30 and not already mg/dL range), convert
            if (raw >= 30) cr = raw / 88.4;
            else cr = raw; // already mg/dL-like
            if (cr < 0) cr = null;
        }
        // Urine: treat window total volume as mL; only escalate score when VERY low
        // (conservative: do not let mid-range Cr+normal UO force score 4)
        Double uo = null;
        if (uoVals != null && !uoVals.isEmpty()) {
            double sum = 0;
            for (double v : uoVals) if (v >= 0 && v < 10000) sum += v;
            if (uoVals.size() > 0) uo = sum; // window sum as volume proxy
        }

        int s = 0;
        boolean haveCr = cr != null;
        if (haveCr) {
            if (cr >= 5.0) s = 4;
            else if (cr >= 3.5) s = 3;
            else if (cr >= 2.0) s = 2;
            else if (cr >= 1.2) s = 1;
            else s = 0;
        }
        // UO escalation only if volume extremely low AND we treat it as 24h-equivalent;
        // for short windows be conservative: only uo < 100 (clear oliguria marker) escalates to ≥3
        if (uo != null) {
            if (uo < 100) s = Math.max(s, 4);
            else if (uo < 200) s = Math.max(s, 3);
            else if (!haveCr && uo < 500) s = Math.max(s, 3);
        }
        if (!haveCr && uo == null) return null;
        if (!haveCr && uo != null && uo >= 500) return 0.0;
        return (double) s;
    }

    private static Double scoreGcs(List<Double> vals) {
        if (vals == null || vals.isEmpty()) return null;
        double g = median(vals);
        if (g > 15) return 0.0;
        if (g >= 13) return 1.0;
        if (g >= 10) return 2.0;
        if (g >= 6) return 3.0;
        return 4.0;
    }

    private static double median(List<Double> vals) {
        List<Double> s = new ArrayList<>(vals);
        Collections.sort(s);
        return s.get(s.size() / 2);
    }

    private static int vitalIndex(String code) {
        if ("param_HR".equals(code)) return 0;
        if ("param_resp".equals(code) || "param_HuXiPinLv".equals(code)) return 1;
        if ("param_nibp_m".equals(code)) return 2;
        if ("param_spo2".equals(code)) return 3;
        return -1;
    }

    private static double sampleSd(List<Double> pts) {
        int n = pts.size();
        double mean = 0;
        for (double v : pts) mean += v;
        mean /= n;
        double var = 0;
        for (double v : pts) var += (v - mean) * (v - mean);
        return n <= 1 ? 0 : Math.sqrt(var / (n - 1));
    }

    private static Double medianOfWindowSd(List<double[]> rows, int wFrom, int wTo, int vital) {
        List<Double> vals = new ArrayList<>();
        for (double[] sd : rows) {
            List<Double> win = new ArrayList<>();
            for (int w = wFrom; w <= wTo; w++) {
                double v = sd[w * 4 + vital];
                if (!Double.isNaN(v)) win.add(v);
            }
            if (!win.isEmpty()) {
                Collections.sort(win);
                vals.add(win.get(win.size() / 2));
            }
        }
        if (vals.isEmpty()) return null;
        Collections.sort(vals);
        return round(vals.get(vals.size() / 2), 2);
    }

    private static Instant instant(Object value) {
        if (value instanceof Date) return ((Date) value).toInstant();
        if (value instanceof Instant) return (Instant) value;
        if (value instanceof String) {
            try { return Instant.parse((String) value); } catch (Exception ignored) { }
        }
        return null;
    }

    private static String string(Object value) { return value == null ? "" : String.valueOf(value); }

    private static double[][] firstCols(double[][] x, int n) {
        double[][] out = new double[x.length][n];
        for (int i = 0; i < x.length; i++) System.arraycopy(x[i], 0, out[i], 0, n);
        return out;
    }

    private static class Preprocess {
        double[][] params; // med, lo, hi, mean, sd per feature
    }

    private static Preprocess preprocessFit(List<double[]> rows) {
        Preprocess prep = new Preprocess();
        prep.params = new double[DIM][5];
        int n = rows.size();
        for (int j = 0; j < DIM; j++) {
            List<Double> vals = new ArrayList<>();
            for (double[] r : rows) if (!Double.isNaN(r[j])) vals.add(r[j]);
            if (vals.isEmpty()) throw new IllegalStateException("训练集缺少特征 " + featureNames()[j]);
            Collections.sort(vals);
            double lo = quantile(vals, 0.01);
            double hi = quantile(vals, 0.99);
            double med = quantile(vals, 0.5);
            double[] clipped = new double[n];
            double mean = 0;
            for (int i = 0; i < n; i++) {
                double v = Double.isNaN(rows.get(i)[j]) ? med : Math.max(lo, Math.min(hi, rows.get(i)[j]));
                clipped[i] = v;
                mean += v;
            }
            mean /= n;
            double var = 0;
            for (double v : clipped) var += (v - mean) * (v - mean);
            double sd = Math.sqrt(var / n);
            if (sd == 0) sd = 1;
            prep.params[j] = new double[]{med, lo, hi, mean, sd};
        }
        return prep;
    }

    private static double[][] preprocessApply(List<double[]> rows, Preprocess prep) {
        double[][] out = new double[rows.size()][DIM];
        for (int i = 0; i < rows.size(); i++) {
            for (int j = 0; j < DIM; j++) {
                double[] p = prep.params[j];
                double value = Double.isNaN(rows.get(i)[j]) ? p[0] : Math.max(p[1], Math.min(p[2], rows.get(i)[j]));
                out[i][j] = (value - p[3]) / p[4];
            }
        }
        return out;
    }

    private static double quantile(List<Double> sorted, double p) {
        return sorted.get(Math.min(sorted.size() - 1, (int) (p * (sorted.size() - 1))));
    }

    private static class Gmm {
        int k;
        double[][] means;
        double[][] variances;
        double[] weights;
        double ll;
        double bic;
    }

    private static double sqdist(double[] a, double[] b) {
        double s = 0;
        for (int i = 0; i < a.length; i++) { double d = a[i] - b[i]; s += d * d; }
        return s;
    }

    private static double logsumexp(double[] values) {
        double m = Arrays.stream(values).max().orElse(Double.NEGATIVE_INFINITY);
        if (Double.isInfinite(m)) return m;
        double sum = 0;
        for (double v : values) sum += Math.exp(v - m);
        return m + Math.log(sum);
    }

    private static Gmm gmmFit(double[][] x, int k, int seed) {
        int dim = x[0].length;
        Random rng = new Random(seed);
        List<double[]> means = new ArrayList<>();
        means.add(x[rng.nextInt(x.length)].clone());
        while (means.size() < k) {
            double[] ds = new double[x.length];
            double total = 0;
            for (int i = 0; i < x.length; i++) {
                double min = Double.POSITIVE_INFINITY;
                for (double[] c : means) min = Math.min(min, sqdist(x[i], c));
                ds[i] = min; total += min;
            }
            if (total <= 1e-12) { means.add(x[means.size() % x.length].clone()); continue; }
            double point = rng.nextDouble() * total, accum = 0;
            int selected = x.length - 1;
            for (int i = 0; i < x.length; i++) {
                accum += ds[i];
                if (accum >= point) { selected = i; break; }
            }
            means.add(x[selected].clone());
        }
        double[] globalVar = new double[dim];
        for (int j = 0; j < dim; j++) {
            double mean = 0;
            for (double[] r : x) mean += r[j];
            mean /= x.length;
            double v = 0;
            for (double[] r : x) v += (r[j] - mean) * (r[j] - mean);
            globalVar[j] = v / x.length;
        }
        double[][] variances = new double[k][dim];
        for (int c = 0; c < k; c++)
            for (int j = 0; j < dim; j++) variances[c][j] = Math.max(globalVar[j], 0.05);
        double[] weights = new double[k];
        Arrays.fill(weights, 1.0 / k);
        double previous = Double.NEGATIVE_INFINITY;
        double ll = 0;
        for (int iter = 0; iter < 120; iter++) {
            double[][] resp = new double[x.length][k];
            ll = 0;
            for (int i = 0; i < x.length; i++) {
                double[] logs = new double[k];
                for (int c = 0; c < k; c++) {
                    double acc = Math.log(Math.max(weights[c], 1e-12));
                    for (int j = 0; j < dim; j++) {
                        acc += -0.5 * (Math.log(2 * Math.PI * variances[c][j])
                                + (x[i][j] - means.get(c)[j]) * (x[i][j] - means.get(c)[j]) / variances[c][j]);
                    }
                    logs[c] = acc;
                }
                double z = logsumexp(logs);
                ll += z;
                for (int c = 0; c < k; c++) resp[i][c] = Math.exp(logs[c] - z);
            }
            double[] nk = new double[k];
            for (int c = 0; c < k; c++)
                for (int i = 0; i < x.length; i++) nk[c] += resp[i][c];
            for (double n : nk) if (n < 1.5) return null;
            for (int c = 0; c < k; c++) weights[c] = nk[c] / x.length;
            for (int c = 0; c < k; c++)
                for (int j = 0; j < dim; j++) {
                    double s = 0;
                    for (int i = 0; i < x.length; i++) s += resp[i][c] * x[i][j];
                    means.get(c)[j] = s / nk[c];
                }
            for (int c = 0; c < k; c++)
                for (int j = 0; j < dim; j++) {
                    double s = 0;
                    for (int i = 0; i < x.length; i++) s += resp[i][c] * (x[i][j] - means.get(c)[j]) * (x[i][j] - means.get(c)[j]);
                    variances[c][j] = Math.max(s / nk[c], 0.03);
                }
            if (Math.abs(ll - previous) < 1e-5) break;
            previous = ll;
        }
        Gmm model = new Gmm();
        model.k = k;
        model.means = means.toArray(new double[0][]);
        model.variances = variances;
        model.weights = weights;
        model.ll = ll;
        model.bic = -2 * ll + (k * (2 * dim) + k - 1) * Math.log(x.length);
        return model;
    }

    private static double[][] posterior(double[][] x, Gmm model) {
        int dim = x[0].length;
        double[][] out = new double[x.length][model.k];
        for (int i = 0; i < x.length; i++) {
            double[] logs = new double[model.k];
            for (int c = 0; c < model.k; c++) {
                double acc = Math.log(Math.max(model.weights[c], 1e-12));
                for (int j = 0; j < dim; j++) {
                    acc += -0.5 * (Math.log(2 * Math.PI * model.variances[c][j])
                            + (x[i][j] - model.means[c][j]) * (x[i][j] - model.means[c][j]) / model.variances[c][j]);
                }
                logs[c] = acc;
            }
            double z = logsumexp(logs);
            for (int c = 0; c < model.k; c++) out[i][c] = Math.exp(logs[c] - z);
        }
        return out;
    }

    private static int[] argmaxRows(double[][] probs) {
        int[] labels = new int[probs.length];
        for (int i = 0; i < probs.length; i++) {
            int best = 0;
            double max = probs[i][0];
            for (int c = 1; c < probs[i].length; c++) if (probs[i][c] > max) { max = probs[i][c]; best = c; }
            labels[i] = best;
        }
        return labels;
    }

    private static int[] classSizes(int[] labels, int k) {
        int[] sizes = new int[k];
        for (int l : labels) if (l >= 0 && l < k) sizes[l]++;
        return sizes;
    }

    private static double meanMaxPosterior(double[][] probs) {
        double sum = 0;
        for (double[] p : probs) sum += Arrays.stream(p).max().orElse(0);
        return sum / probs.length;
    }

    private static double[][] softmaxFit(double[][] x, int y[], int k) {
        int n = x.length;
        int d = x[0].length + 1;
        int epochs = 1400;
        double lr = 0.035, reg = 0.025;
        double[][] w = new double[k][d];
        for (int epoch = 0; epoch < epochs; epoch++) {
            double[][] grad = new double[k][d];
            double rate = lr / (1 + epoch / 500.0);
            for (int i = 0; i < n; i++) {
                double[] a = new double[d];
                a[0] = 1;
                System.arraycopy(x[i], 0, a, 1, x[i].length);
                double[] z = new double[k];
                for (int c = 0; c < k; c++)
                    for (int j = 0; j < d; j++) z[c] += w[c][j] * a[j];
                double m = Arrays.stream(z).max().orElse(0);
                double sum = 0;
                double[] ex = new double[k];
                for (int c = 0; c < k; c++) { ex[c] = Math.exp(z[c] - m); sum += ex[c]; }
                for (int c = 0; c < k; c++) {
                    double err = ex[c] / sum - (c == y[i] ? 1.0 : 0.0);
                    for (int j = 0; j < d; j++) {
                        grad[c][j] += err * a[j] + (j > 0 ? reg * w[c][j] : 0);
                    }
                }
            }
            double scale = 1.0 / n;
            for (int c = 0; c < k; c++)
                for (int j = 0; j < d; j++) w[c][j] -= rate * grad[c][j] * scale;
        }
        return w;
    }

    private static double[][] softmaxPredict(double[][] x, double[][] w) {
        double[][] out = new double[x.length][w.length];
        for (int i = 0; i < x.length; i++) {
            double[] a = new double[x[i].length + 1];
            a[0] = 1;
            System.arraycopy(x[i], 0, a, 1, x[i].length);
            double[] z = new double[w.length];
            for (int c = 0; c < w.length; c++)
                for (int j = 0; j < a.length; j++) z[c] += w[c][j] * a[j];
            double m = Arrays.stream(z).max().orElse(0);
            double sum = 0;
            for (int c = 0; c < w.length; c++) { z[c] = Math.exp(z[c] - m); sum += z[c]; }
            for (int c = 0; c < w.length; c++) out[i][c] = z[c] / sum;
        }
        return out;
    }

    private static Map<String, Object> metrics(int[] y, double[][] probs, int k) {
        int n = y.length;
        int[] pred = new int[n];
        for (int i = 0; i < n; i++) {
            int best = 0;
            for (int c = 1; c < k; c++) if (probs[i][c] > probs[i][best]) best = c;
            pred[i] = best;
        }
        int[][] cm = new int[k][k];
        for (int i = 0; i < n; i++) cm[y[i]][pred[i]]++;
        double[] f1 = new double[k];
        for (int c = 0; c < k; c++) {
            int tp = cm[c][c];
            int fp = 0, fn = 0;
            for (int i = 0; i < k; i++) {
                if (i != c) { fp += cm[i][c]; fn += cm[c][i]; }
            }
            double precision = tp + fp == 0 ? 0 : (double) tp / (tp + fp);
            double recall = tp + fn == 0 ? 0 : (double) tp / (tp + fn);
            f1[c] = precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
        }
        int correct = 0;
        for (int i = 0; i < n; i++) if (y[i] == pred[i]) correct++;
        double macroF1 = 0;
        for (double v : f1) macroF1 += v;
        macroF1 /= k;

        int[] y3 = new int[n];
        double[] scores = new double[n];
        for (int i = 0; i < n; i++) { y3[i] = y[i] == k - 1 ? 1 : 0; scores[i] = probs[i][k - 1]; }
        Double auc = auc(y3, scores);
        int lastTrue = 0, lastHit = 0;
        for (int i = 0; i < n; i++) if (y[i] == k - 1) { lastTrue++; if (pred[i] == k - 1) lastHit++; }
        Double sens = lastTrue == 0 ? null : (double) lastHit / lastTrue;

        List<List<Integer>> cmList = new ArrayList<>();
        for (int[] row : cm) {
            List<Integer> r = new ArrayList<>();
            for (int v : row) r.add(v);
            cmList.add(r);
        }
        List<Double> f1List = new ArrayList<>();
        for (double v : f1) f1List.add(v);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("accuracy", round((double) correct / n, 4));
        out.put("macro_f1", round(macroF1, 4));
        out.put("f1_by_class", f1List);
        out.put("confusion_matrix", cmList);
        out.put("highest_late_vital_burden_auc", auc == null ? null : round(auc, 4));
        out.put("highest_late_vital_burden_sensitivity", sens == null ? null : round(sens, 4));
        return out;
    }

    /** Bootstrap percentile CI for accuracy, AUROC, AUPRC, macro-F1 (highest-class OvR for AUROC/AUPRC). */
    private static Map<String, Object> bootstrapCi(int[] y, double[][] probs, int k, int reps) {
        Map<String, Object> out = new LinkedHashMap<>();
        int n = y.length;
        if (n < 50) return out;
        Random rng = new Random(7);
        List<Double> accs = new ArrayList<>(), aucs = new ArrayList<>(),
                auprcs = new ArrayList<>(), f1s = new ArrayList<>();
        for (int r = 0; r < reps; r++) {
            int[] ys = new int[n];
            double[][] ps = new double[n][];
            for (int i = 0; i < n; i++) {
                int j = rng.nextInt(n);
                ys[i] = y[j];
                ps[i] = probs[j];
            }
            Map<String, Object> m = metrics(ys, ps, k);
            accs.add((Double) m.get("accuracy"));
            f1s.add((Double) m.get("macro_f1"));
            Object a = m.get("highest_late_vital_burden_auc");
            if (a instanceof Double) aucs.add((Double) a);
            Object ap = auprc(ys, ps, k - 1);
            if (ap instanceof Double) auprcs.add((Double) ap);
        }
        out.put("reps", reps);
        putCi(out, "accuracy", accs);
        putCi(out, "macro_f1", f1s);
        putCi(out, "auc", aucs);
        putCi(out, "auprc", auprcs);
        return out;
    }

    private static void putCi(Map<String, Object> out, String name, List<Double> vals) {
        if (vals.size() < 20) return;
        Collections.sort(vals);
        double lo = vals.get((int) Math.floor(0.025 * (vals.size() - 1)));
        double hi = vals.get((int) Math.ceil(0.975 * (vals.size() - 1)));
        out.put(name + "_lo", round(lo, 4));
        out.put(name + "_hi", round(hi, 4));
        out.put(name + "_median", round(vals.get(vals.size() / 2), 4));
    }

    /** 10-bin reliability for P(highest class) vs observed frequency. */
    private static List<Map<String, Object>> calibrationBins(int[] y, double[][] probs, int pos, int bins) {
        int n = y.length;
        double[][] scored = new double[n][2]; // score, label
        for (int i = 0; i < n; i++) {
            scored[i][0] = probs[i][pos];
            scored[i][1] = y[i] == pos ? 1 : 0;
        }
        Arrays.sort(scored, Comparator.comparingDouble(a -> a[0]));
        List<Map<String, Object>> out = new ArrayList<>();
        int size = Math.max(1, n / bins);
        for (int b = 0; b < bins; b++) {
            int from = b * size;
            int to = (b == bins - 1) ? n : Math.min(n, (b + 1) * size);
            if (from >= to) continue;
            double sumP = 0, sumY = 0;
            for (int i = from; i < to; i++) { sumP += scored[i][0]; sumY += scored[i][1]; }
            int cnt = to - from;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("bin", b + 1);
            row.put("n", cnt);
            row.put("mean_pred", round(sumP / cnt, 4));
            row.put("frac_positive", round(sumY / cnt, 4));
            row.put("range_lo", round(scored[from][0], 4));
            row.put("range_hi", round(scored[to - 1][0], 4));
            out.add(row);
        }
        return out;
    }

    /** Multiclass Brier: mean over samples of sum_c (p_c - 1[y=c])^2 */
    private static double brierScore(int[] y, double[][] probs, int k) {
        double sum = 0;
        for (int i = 0; i < y.length; i++) {
            for (int c = 0; c < k; c++) {
                double t = c == y[i] ? 1.0 : 0.0;
                double d = probs[i][c] - t;
                sum += d * d;
            }
        }
        return sum / Math.max(1, y.length);
    }

    /** Average precision (AUPRC) for one-vs-rest of positive class `pos`. */
    private static Double auprc(int[] y, double[][] probs, int pos) {
        int n = y.length;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble((Integer i) -> probs[i][pos]).reversed());
        int totalPos = 0;
        for (int l : y) if (l == pos) totalPos++;
        if (totalPos == 0) return null;
        int tp = 0, fp = 0;
        double sumPrec = 0;
        int i = 0;
        while (i < n) {
            int j = i;
            double thr = probs[idx[i]][pos];
            int posAtLevel = 0;
            while (j < n && probs[idx[j]][pos] == thr) {
                if (y[idx[j]] == pos) { tp++; posAtLevel++; } else fp++;
                j++;
            }
            if (posAtLevel > 0) {
                double prec = (double) tp / (tp + fp);
                sumPrec += posAtLevel * prec;
            }
            i = j;
        }
        return round(sumPrec / totalPos, 4);
    }

    /** Baseline age/sex/source by class on validation set (Table 2 partial). */
    private List<Map<String, Object>> baselineByClass(List<String> pids, int[] labels, int k) {
        List<Map<String, Object>> out = new ArrayList<>();
        Set<String> idSet = new HashSet<>(pids);
        Map<String, CohortPatient> byPid = new HashMap<>();
        for (CohortPatient p : registry.find(
                Query.query(Criteria.where("patientId").in(idSet)), CohortPatient.class)) {
            if (p.getPatientId() != null) byPid.put(p.getPatientId(), p);
        }
        for (int c = 0; c < k; c++) {
            List<Double> ages = new ArrayList<>();
            int male = 0, sexN = 0, icd = 0, srcN = 0, known = 0;
            for (int i = 0; i < pids.size(); i++) {
                if (labels[i] != c) continue;
                CohortPatient p = byPid.get(pids.get(i));
                if (p == null) continue;
                Double age = ageOf(p);
                if (age != null) ages.add(age);
                if (p.getGender() != null && !p.getGender().isBlank()) {
                    sexN++;
                    if (isMale(p.getGender())) male++;
                }
                if (p.getCohortSource() != null && !p.getCohortSource().isBlank()) {
                    srcN++;
                    if ("icd".equalsIgnoreCase(p.getCohortSource())) icd++;
                }
                known++;
            }
            Collections.sort(ages);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("class", c + 1);
            row.put("n", known);
            row.put("age_median", ages.isEmpty() ? null : round(ages.get(ages.size() / 2), 1));
            row.put("male_pct", sexN == 0 ? null : round(100.0 * male / sexN, 1));
            row.put("icd_source_pct", srcN == 0 ? null : round(100.0 * icd / srcN, 1));
            out.add(row);
        }
        return out;
    }

    /**
     * Logistic: death ~ class2 + class3 + age_per_SD + male + ICD_source (class1 ref).
     * Newton-Raphson; complete cases only.
     */
    private Map<String, Object> adjustedMortality(List<String> pids, int[] labels, int k) {
        Map<String, Object> out = new LinkedHashMap<>();
        Set<String> idSet = new HashSet<>(pids);
        Map<String, CohortPatient> byPid = new HashMap<>();
        for (CohortPatient p : registry.find(
                Query.query(Criteria.where("patientId").in(idSet)), CohortPatient.class)) {
            if (p.getPatientId() != null) byPid.put(p.getPatientId(), p);
        }
        List<Object> keys = new ArrayList<>();
        for (String pid : idSet) {
            keys.add(pid);
            if (org.bson.types.ObjectId.isValid(pid)) keys.add(new org.bson.types.ObjectId(pid));
        }
        Map<String, Document> scByPid = new HashMap<>();
        Query scq = new Query(Criteria.where("_id").in(keys));
        scq.fields().include("dischargedType").include("dischargeType").include("dischargeOutcome")
                .include("outcome").include("status").include("_id");
        for (Document d : smartcare.find(scq, Document.class, "patient")) {
            scByPid.put(String.valueOf(d.get("_id")), d);
        }

        List<double[]> obs = new ArrayList<>();
        for (int i = 0; i < pids.size(); i++) {
            CohortPatient p = byPid.get(pids.get(i));
            if (p == null) continue;
            Double age = ageOf(p);
            if (age == null) continue;
            Boolean dead = deathFromSmartcare(scByPid.get(pids.get(i)));
            if (dead == null) continue;
            if (p.getGender() == null || p.getGender().isBlank()) continue;
            int male = isMale(p.getGender()) ? 1 : 0;
            if (p.getCohortSource() == null || p.getCohortSource().isBlank()) continue;
            int icd = "icd".equalsIgnoreCase(p.getCohortSource()) ? 1 : 0;
            obs.add(new double[]{labels[i], dead ? 1 : 0, age, male, icd});
        }
        out.put("n", obs.size());
        int deaths = 0;
        for (double[] r : obs) deaths += (int) r[1];
        out.put("deaths", deaths);
        if (obs.size() < 50 || deaths < 10 || k < 3) {
            out.put("note", "完整病例或事件数不足，未拟合调整模型");
            out.put("terms", Collections.emptyList());
            return out;
        }
        double am = 0;
        for (double[] r : obs) am += r[2];
        am /= obs.size();
        double asd = 0;
        for (double[] r : obs) asd += (r[2] - am) * (r[2] - am);
        asd = Math.sqrt(asd / obs.size());
        if (asd < 1e-9) asd = 1;

        int pDim = 6;
        double[][] A = new double[obs.size()][pDim];
        double[] Y = new double[obs.size()];
        for (int i = 0; i < obs.size(); i++) {
            double[] r = obs.get(i);
            A[i][0] = 1;
            A[i][1] = r[0] == 1 ? 1 : 0;
            A[i][2] = r[0] == 2 ? 1 : 0;
            A[i][3] = (r[2] - am) / asd;
            A[i][4] = r[3];
            A[i][5] = r[4];
            Y[i] = r[1];
        }
        double[] beta = new double[pDim];
        double[][] info = null;
        for (int iter = 0; iter < 80; iter++) {
            double[] p = new double[A.length];
            for (int i = 0; i < A.length; i++) {
                double z = 0;
                for (int j = 0; j < pDim; j++) z += A[i][j] * beta[j];
                z = Math.max(-30, Math.min(30, z));
                p[i] = 1 / (1 + Math.exp(-z));
            }
            double[] g = new double[pDim];
            info = new double[pDim][pDim];
            for (int i = 0; i < A.length; i++) {
                double w = p[i] * (1 - p[i]);
                for (int j = 0; j < pDim; j++) {
                    g[j] += A[i][j] * (Y[i] - p[i]);
                    for (int l = 0; l < pDim; l++) info[j][l] += A[i][j] * A[i][l] * w;
                }
            }
            double[][] inv = invert(info);
            if (inv == null) {
                out.put("note", "信息矩阵奇异");
                out.put("terms", Collections.emptyList());
                return out;
            }
            double[] step = new double[pDim];
            for (int j = 0; j < pDim; j++)
                for (int l = 0; l < pDim; l++) step[j] += inv[j][l] * g[l];
            double maxStep = 0;
            for (int j = 0; j < pDim; j++) {
                beta[j] += step[j];
                maxStep = Math.max(maxStep, Math.abs(step[j]));
            }
            if (maxStep < 1e-7) break;
        }
        double[][] inv = invert(info);
        if (inv == null) {
            out.put("note", "信息矩阵奇异");
            out.put("terms", Collections.emptyList());
            return out;
        }
        String[] names = {"intercept", "class2_vs1", "class3_vs1", "age_per_SD", "male", "ICD_vs_label"};
        List<Map<String, Object>> terms = new ArrayList<>();
        for (int j = 0; j < pDim; j++) {
            double se = Math.sqrt(Math.max(0, inv[j][j]));
            double b = beta[j];
            double z = se > 0 ? b / se : 0;
            double pval = erfcAbs(z);
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("term", names[j]);
            t.put("or", round(Math.exp(b), 3));
            t.put("ci_low", round(Math.exp(b - 1.96 * se), 3));
            t.put("ci_high", round(Math.exp(b + 1.96 * se), 3));
            t.put("p", round(pval, 6));
            terms.add(t);
        }
        out.put("terms", terms);
        out.put("note", "验证集完整病例；death~class+age+sex+入组来源；class1 参照；未调 T0 选择偏倚");
        return out;
    }

    private static boolean isMale(String gender) {
        if (gender == null) return false;
        String g = gender.trim();
        return g.contains("男") || g.equalsIgnoreCase("M") || g.equalsIgnoreCase("Male");
    }

    private static Double ageOf(CohortPatient p) {
        if (p.getDemographics() != null) {
            Object age = p.getDemographics().get("age");
            if (age instanceof Number) return ((Number) age).doubleValue();
            if (age != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\d+(?:\\.\\d+)?").matcher(String.valueOf(age));
                if (m.find()) try { return Double.parseDouble(m.group()); } catch (NumberFormatException ignored) { }
            }
            Object birthday = p.getDemographics().get("birthday");
            Instant birth = instant(birthday);
            Instant admission = p.getHospitalAdmissionTime() != null ? p.getHospitalAdmissionTime() : p.getIcuAdmissionTime();
            if (birth != null && admission != null) {
                java.time.LocalDate a = java.time.LocalDate.ofInstant(admission, ZoneId.systemDefault());
                java.time.LocalDate b = java.time.LocalDate.ofInstant(birth, ZoneId.systemDefault());
                int years = a.getYear() - b.getYear();
                if (a.isBefore(b.plusYears(years))) years--;
                return (double) years;
            }
        }
        return null;
    }

    private static double[][] invert(double[][] m) {
        int n = m.length;
        double[][] a = new double[n][n * 2];
        for (int i = 0; i < n; i++) {
            System.arraycopy(m[i], 0, a[i], 0, n);
            a[i][n + i] = 1;
        }
        for (int col = 0; col < n; col++) {
            int piv = col;
            for (int r = col + 1; r < n; r++) if (Math.abs(a[r][col]) > Math.abs(a[piv][col])) piv = r;
            if (Math.abs(a[piv][col]) < 1e-12) return null;
            double[] tmp = a[col]; a[col] = a[piv]; a[piv] = tmp;
            double div = a[col][col];
            for (int j = 0; j < 2 * n; j++) a[col][j] /= div;
            for (int r = 0; r < n; r++) {
                if (r == col) continue;
                double f = a[r][col];
                if (f == 0) continue;
                for (int j = 0; j < 2 * n; j++) a[r][j] -= f * a[col][j];
            }
        }
        double[][] inv = new double[n][n];
        for (int i = 0; i < n; i++) System.arraycopy(a[i], n, inv[i], 0, n);
        return inv;
    }

    private static double erfcAbs(double z) {
        return erfc(Math.abs(z) / Math.sqrt(2));
    }

    private static double erfc(double x) {
        double z = Math.abs(x);
        double t = 1 / (1 + z / 2);
        double r = t * Math.exp(-z * z - 1.26551223 + t * (1.00002368 + t * (0.37409196 + t * (0.09678418
                + t * (-0.18628806 + t * (0.27886807 + t * (-1.13520398 + t * (1.48851587
                + t * (-0.82215223 + t * 0.17087277)))))))));
        return x >= 0 ? r : 2 - r;
    }

    /** ROC points for one-vs-rest of positive class `pos` (sorted by score desc). */
    private static List<Map<String, Object>> rocPoints(int[] y, double[][] probs, int pos) {
        int n = y.length;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble((Integer i) -> probs[i][pos]).reversed());
        int totalPos = 0, totalNeg = 0;
        for (int l : y) { if (l == pos) totalPos++; else totalNeg++; }
        List<Map<String, Object>> points = new ArrayList<>();
        points.add(rocPt(0, 0));
        int tp = 0, fp = 0;
        int i = 0;
        while (i < n) {
            int j = i;
            double thr = probs[idx[i]][pos];
            while (j < n && probs[idx[j]][pos] == thr) {
                if (y[idx[j]] == pos) tp++; else fp++;
                j++;
            }
            points.add(rocPt(totalPos == 0 ? 0 : (double) tp / totalPos,
                    totalNeg == 0 ? 0 : (double) fp / totalNeg));
            i = j;
        }
        // downsample to at most ~80 points for payload
        if (points.size() > 80) {
            List<Map<String, Object>> down = new ArrayList<>();
            double step = (points.size() - 1) / 79.0;
            for (int s = 0; s < 80; s++) down.add(points.get((int) Math.round(s * step)));
            return down;
        }
        return points;
    }

    private static Map<String, Object> rocPt(double tpr, double fpr) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("tpr", round(tpr, 4));
        p.put("fpr", round(fpr, 4));
        return p;
    }

    /**
     * Precision–Recall points for OvR of positive class `pos`.
     * Sweep score threshold high→low; each unique score level contributes (recall, precision).
     * Always includes (0, 1) start when there are positives.
     */
    private static List<Map<String, Object>> prPoints(int[] y, double[][] probs, int pos) {
        int n = y.length;
        Integer[] idx = new Integer[n];
        for (int i = 0; i < n; i++) idx[i] = i;
        Arrays.sort(idx, Comparator.comparingDouble((Integer i) -> probs[i][pos]).reversed());
        int totalPos = 0;
        for (int l : y) if (l == pos) totalPos++;
        List<Map<String, Object>> points = new ArrayList<>();
        if (totalPos == 0) return points;
        // start: no predicted positives → recall=0, precision undefined → use 1.0 (sklearn convention for plot start)
        points.add(prPt(0.0, 1.0));
        int tp = 0, fp = 0;
        int i = 0;
        while (i < n) {
            int j = i;
            double thr = probs[idx[i]][pos];
            while (j < n && probs[idx[j]][pos] == thr) {
                if (y[idx[j]] == pos) tp++; else fp++;
                j++;
            }
            double recall = (double) tp / totalPos;
            double precision = (tp + fp) == 0 ? 1.0 : (double) tp / (tp + fp);
            points.add(prPt(recall, precision));
            i = j;
        }
        if (points.size() > 100) {
            List<Map<String, Object>> down = new ArrayList<>();
            double step = (points.size() - 1) / 99.0;
            for (int s = 0; s < 100; s++) down.add(points.get((int) Math.round(s * step)));
            return down;
        }
        return points;
    }

    private static Map<String, Object> prPt(double recall, double precision) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("recall", round(recall, 4));
        p.put("precision", round(precision, 4));
        return p;
    }

    /** Mean |weight| across classes for each early feature (bias excluded). */
    private static List<Map<String, Object>> softmaxImportance(double[][] w, String[] names) {
        int k = w.length;
        int d = w[0].length; // includes bias at 0
        List<Map<String, Object>> out = new ArrayList<>();
        for (int j = 1; j < d; j++) {
            double s = 0;
            for (int c = 0; c < k; c++) s += Math.abs(w[c][j]);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("feature", names[j - 1]);
            row.put("importance", round(s / k, 4));
            out.add(row);
        }
        out.sort((a, b) -> Double.compare((Double) b.get("importance"), (Double) a.get("importance")));
        return out;
    }

    /**
     * Simple PCA via power iteration on covariance of concatenated train+test.
     * Returns subsampled 2-D points with true class labels for scatter plot.
     */
    private static List<Map<String, Object>> pcaScatter(double[][] train, double[][] test,
                                                        int[] ytrain, int[] ytest, int maxPoints) {
        int n = train.length + test.length;
        int dim = train[0].length;
        double[][] all = new double[n][dim];
        int[] labels = new int[n];
        System.arraycopy(train, 0, all, 0, train.length);
        System.arraycopy(ytrain, 0, labels, 0, ytrain.length);
        for (int i = 0; i < test.length; i++) {
            all[train.length + i] = test[i];
            labels[train.length + i] = ytest[i];
        }
        double[] mean = new double[dim];
        for (double[] row : all) for (int j = 0; j < dim; j++) mean[j] += row[j];
        for (int j = 0; j < dim; j++) mean[j] /= n;
        double[][] cov = new double[dim][dim];
        for (double[] row : all) {
            double[] z = new double[dim];
            for (int j = 0; j < dim; j++) z[j] = row[j] - mean[j];
            for (int a = 0; a < dim; a++)
                for (int b = 0; b < dim; b++) cov[a][b] += z[a] * z[b];
        }
        for (int a = 0; a < dim; a++)
            for (int b = 0; b < dim; b++) cov[a][b] /= Math.max(1, n - 1);

        double[] pc1 = powerIteration(cov, 50);
        double[][] cov2 = deflate(cov, pc1);
        double[] pc2 = powerIteration(cov2, 50);

        List<Map<String, Object>> points = new ArrayList<>();
        int stride = Math.max(1, n / maxPoints);
        for (int i = 0; i < n; i += stride) {
            double x1 = 0, x2 = 0;
            for (int j = 0; j < dim; j++) {
                double z = all[i][j] - mean[j];
                x1 += z * pc1[j];
                x2 += z * pc2[j];
            }
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("x", round(x1, 3));
            p.put("y", round(x2, 3));
            p.put("class", labels[i] + 1);
            points.add(p);
        }
        return points;
    }

    private static double[] powerIteration(double[][] cov, int iters) {
        int d = cov.length;
        double[] v = new double[d];
        Arrays.fill(v, 1.0 / Math.sqrt(d));
        for (int t = 0; t < iters; t++) {
            double[] nv = new double[d];
            for (int i = 0; i < d; i++)
                for (int j = 0; j < d; j++) nv[i] += cov[i][j] * v[j];
            double norm = 0;
            for (double x : nv) norm += x * x;
            norm = Math.sqrt(norm);
            if (norm < 1e-12) break;
            for (int i = 0; i < d; i++) v[i] = nv[i] / norm;
        }
        return v;
    }

    private static double[][] deflate(double[][] cov, double[] pc) {
        int d = cov.length;
        double lambda = 0;
        for (int i = 0; i < d; i++)
            for (int j = 0; j < d; j++) lambda += pc[i] * cov[i][j] * pc[j];
        double[][] out = new double[d][d];
        for (int i = 0; i < d; i++)
            for (int j = 0; j < d; j++) out[i][j] = cov[i][j] - lambda * pc[i] * pc[j];
        return out;
    }

    private static Double auc(int[] labels, double[] scores) {
        int pos = 0, neg = 0;
        for (int l : labels) { if (l == 1) pos++; else neg++; }
        if (pos == 0 || neg == 0) return null;
        Integer[] order = new Integer[scores.length];
        for (int i = 0; i < scores.length; i++) order[i] = i;
        Arrays.sort(order, Comparator.comparingDouble(i -> scores[i]));
        double rankSum = 0;
        int i = 0;
        while (i < order.length) {
            int j = i + 1;
            while (j < order.length && scores[order[j]] == scores[order[i]]) j++;
            double avgRank = ((i + 1) + j) / 2.0;
            double labelSum = 0;
            for (int t = i; t < j; t++) labelSum += labels[order[t]];
            rankSum += avgRank * labelSum;
            i = j;
        }
        return (rankSum - pos * (pos + 1) / 2.0) / (pos * neg);
    }

    private static double round(double x, int digits) {
        double scale = Math.pow(10, digits);
        return Math.round(x * scale) / scale;
    }
}
