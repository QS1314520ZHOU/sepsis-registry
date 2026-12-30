package org.icu.registry.etl;

import org.bson.Document;
import org.icu.registry.domain.CohortPatient;
import org.icu.registry.domain.SepsisEpisode;
import org.icu.registry.repository.CohortRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Sort;
import org.springframework.data.util.CloseableIterator;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 在线复用 analysis/run_cluster.py 的四窗生命体征 K-means 口径。 */
@Service
public class KMeansPhenotypeService {
    private static final Logger log = LoggerFactory.getLogger(KMeansPhenotypeService.class);
    private static final String[] VITALS = {"HR", "RR", "MAP", "SpO2"};
    private static final String[] WINDOWS = {"0_6h", "6_24h", "24_48h", "48_72h"};
    private static final String[] CODES = {"param_HR", "param_resp", "param_HuXiPinLv", "param_nibp_m", "param_spo2"};
    private static final Pattern NUMBER = Pattern.compile("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?");
    private static final Pattern AGE = Pattern.compile("^(\\d+(?:\\.\\d+)?)(岁|月|周|天|年)?");

    @Autowired @Qualifier("smartcareTemplate") private MongoTemplate smartcare;
    @Autowired @Qualifier("registryTemplate") private MongoTemplate registry;
    @Autowired private CohortRepository cohortRepository;

    public Map<String, Object> run(int k) {
        if (k < 2 || k > 6) throw new IllegalArgumentException("K 必须在 2 到 6 之间");
        long started = System.currentTimeMillis();
        List<CohortPatient> cohort = cohortRepository.findAll();
        Map<String, CohortPatient> byPatient = new HashMap<>();
        for (CohortPatient p : cohort) if (p.getPatientId() != null) byPatient.put(p.getPatientId(), p);
        Map<String, Instant> t0ByPatient = loadT0s(byPatient.keySet());
        Map<String, FeatureRow> rows = new HashMap<>();
        int adultN = 0;
        for (CohortPatient p : cohort) {
            if (p.getPatientId() == null || !isAdult(p)) continue;
            adultN++;
            FeatureRow r = new FeatureRow(p, t0ByPatient.get(p.getPatientId()));
            rows.put(p.getPatientId(), r);
        }
        Set<String> patientIds = rows.keySet();
        if (!patientIds.isEmpty()) {
            List<Object> pidKeys = new ArrayList<>();
            for (String pid : patientIds) {
                pidKeys.add(pid);
                if (org.bson.types.ObjectId.isValid(pid)) pidKeys.add(new org.bson.types.ObjectId(pid));
            }
            Query q = new Query(Criteria.where("pid").in(pidKeys)
                    .and("code").in(Arrays.asList(CODES)).and("valid").ne(false));
            try (CloseableIterator<Document> iterator = smartcare.stream(q, Document.class, "bedside")) {
                while (iterator.hasNext()) {
                    Document d = iterator.next();
                    addObservation(rows.get(string(d.get("pid"))), d);
                }
            }
        }

        List<FeatureRow> eligible = new ArrayList<>();
        List<double[]> vectors = new ArrayList<>();
        List<FeatureRow> orderedRows = new ArrayList<>(rows.values());
        orderedRows.sort(Comparator.comparing(r -> r.patient.getPatientId()));
        for (FeatureRow r : orderedRows) {
            int observed = 0;
            int activeWindows = 0;
            for (int j = 0; j < r.values.length; j++) if (r.counts[j] > 0) observed++;
            for (int w = 0; w < WINDOWS.length; w++) {
                boolean active = false;
                for (int v = 0; v < VITALS.length; v++) active |= r.counts[w * VITALS.length + v] > 0;
                if (active) activeWindows++;
            }
            if (r.t0 != null && observed >= 10 && activeWindows >= 3) {
                eligible.add(r);
                double[] x = new double[r.values.length];
                for (int j = 0; j < x.length; j++) x[j] = r.counts[j] == 0 ? Double.NaN : r.values[j] / r.counts[j];
                vectors.add(x);
            }
        }
        if (vectors.size() < k) throw new IllegalStateException("符合分型条件的成人患者仅 " + vectors.size() + " 人，无法运行 K=" + k);
        List<Map<String, Object>> preprocessing = standardize(vectors);

        Map<Integer, Fit> bestFits = new LinkedHashMap<>();
        List<Map<String, Object>> metrics = new ArrayList<>();
        for (int candidateK = 2; candidateK <= 6; candidateK++) {
            if (vectors.size() < candidateK) continue;
            Fit best = null;
            for (int seed = 11; seed <= 15; seed++) {
                Fit fit = fit(vectors, candidateK, seed);
                if (best == null || fit.inertia < best.inertia) best = fit;
            }
            bestFits.put(candidateK, best);
            Map<String, Object> metric = new LinkedHashMap<>();
            metric.put("k", candidateK);
            metric.put("inertia", round(best.inertia));
            metric.put("clusterSizes", sizes(best.labels, candidateK));
            metrics.add(metric);
        }
        Fit selected = bestFits.get(k);
        if (selected == null) throw new IllegalStateException("可运行的 K 值不足");

        List<List<Double>> centersZ = new ArrayList<>();
        for (double[] center : selected.centers) {
            List<Double> values = new ArrayList<>();
            for (double value : center) values.add(value);
            centersZ.add(values);
        }
        String modelVersion = "kmeans-four-window-v1";
        String modelHash = modelHash(k, selected.seed, preprocessing, centersZ);

        String runId = UUID.randomUUID().toString();
        Date createdAt = new Date();
        List<Map<String, Object>> clusterSizes = sizes(selected.labels, k);
        Document run = new Document("_id", runId).append("createdAt", createdAt)
                .append("k", k).append("cohortPatients", cohort.size()).append("adultPatients", adultN)
                .append("eligiblePatients", eligible.size()).append("excludedAdults", Math.max(0, adultN - eligible.size()))
                .append("inertia", round(selected.inertia)).append("clusterSizes", clusterSizes)
                .append("kMetrics", metrics).append("featureDefinition", Arrays.asList(featureNames()))
                .append("modelVersion", modelVersion).append("modelHash", modelHash)
                .append("selectedSeed", selected.seed).append("preprocessing", preprocessing)
                .append("clusterCentersZ", centersZ)
                .append("method", "四时间窗特征展开 K-means++；中位数填补、1%/99%缩尾、Z标准化；每个K 5个初始化")
                .append("clinicalStatus", "探索性研究分型，未经临床验证");
        registry.save(run, "phenotype_run");

        List<Document> assignments = new ArrayList<>();
        for (int i = 0; i < eligible.size(); i++) {
            FeatureRow row = eligible.get(i);
            Map<String, Object> rawFeatures = new LinkedHashMap<>();
            for (int j = 0; j < featureNames().length; j++) {
                rawFeatures.put(featureNames()[j], row.counts[j] == 0 ? null : round(row.values[j] / row.counts[j]));
            }
            assignments.add(new Document("runId", runId).append("patientId", row.patient.getPatientId())
                    .append("cluster", selected.labels[i] + 1).append("t0", row.t0 == null ? null : Date.from(row.t0))
                    .append("features", rawFeatures).append("assignedAt", createdAt));
        }
        if (!assignments.isEmpty()) registry.insert(assignments, "phenotype_assignment");
        // 新 run 落库成功后清理历史 assignment，避免集合无限膨胀（查询均按 runId）
        try {
            registry.remove(new Query(Criteria.where("runId").ne(runId)), "phenotype_assignment");
        } catch (Exception e) {
            log.warn("cleanup old phenotype_assignment failed: {}", e.getMessage());
        }
        List<Map<String, Object>> people = new ArrayList<>();
        for (Document d : assignments) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("patientId", d.get("patientId"));
            row.put("cluster", d.get("cluster"));
            row.put("t0", d.get("t0"));
            row.put("features", d.get("features"));
            people.add(row);
        }
        List<Map<String, Object>> profiles = clusterProfiles(people, k);
        run.put("clusterProfiles", profiles);
        registry.save(run, "phenotype_run");
        log.info("K-means phenotype run complete: runId={}, k={}, eligible={}, elapsed={}s",
                runId, k, eligible.size(), (System.currentTimeMillis() - started) / 1000);
        Map<String, Object> out = result(run, assignments, false);
        out.put("assignments", people);
        out.put("clusterProfiles", profiles);
        return out;
    }

    public Map<String, Object> latest() {
        return latest(false);
    }

    public Map<String, Object> latest(boolean includeFeatures) {
        Document run = registry.findOne(new Query().with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(1),
                Document.class, "phenotype_run");
        if (run == null) return Collections.emptyMap();
        Query q = new Query(Criteria.where("runId").is(string(run.get("_id"))))
                .with(Sort.by(Sort.Direction.ASC, "cluster").and(Sort.by(Sort.Direction.ASC, "patientId")));
        List<Document> assignments = registry.find(q, Document.class, "phenotype_assignment");
        return result(run, assignments, includeFeatures);
    }

    /** Apply one persisted research model to a patient without refitting the cohort. */
    public Map<String, Object> score(String patientId, String requestedRunId) {
        if (patientId == null || patientId.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "patientId 不能为空");
        Query runQuery = requestedRunId == null || requestedRunId.isBlank()
                ? new Query().with(Sort.by(Sort.Direction.DESC, "createdAt")).limit(1)
                : Query.query(Criteria.where("_id").is(requestedRunId));
        Document run = registry.findOne(runQuery, Document.class, "phenotype_run");
        if (run == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "未找到指定的分型模型");
        String runId = string(run.get("_id"));
        List<?> preprocessing = asList(run.get("preprocessing"));
        List<?> centers = asList(run.get("clusterCentersZ"));
        int k = run.get("k") instanceof Number ? ((Number) run.get("k")).intValue() : 0;
        if (!"kmeans-four-window-v1".equals(run.get("modelVersion")) || preprocessing.size() != featureNames().length
                || centers.size() != k || k < 2) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "该分型运行没有完整的冻结模型参数，不能进行固定模型推理");
        }

        CohortPatient patient = registry.findOne(Query.query(Criteria.where("patientId").is(patientId)),
                CohortPatient.class, "cohort");
        if (patient == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "队列中未找到该患者");
        if (!isAdult(patient)) throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "该研究模型仅纳入成人队列");
        Map<String, Instant> t0s = loadT0s(Collections.singleton(patientId));
        FeatureRow row = new FeatureRow(patient, t0s.get(patientId));
        if (row.t0 == null) return ineligible("缺少分型时间锚点 T0", runId, run);
        List<Object> scorePidKeys = new ArrayList<>();
        scorePidKeys.add(patientId);
        if (org.bson.types.ObjectId.isValid(patientId)) scorePidKeys.add(new org.bson.types.ObjectId(patientId));
        Query bedsideQuery = new Query(Criteria.where("pid").in(scorePidKeys)
                .and("code").in(Arrays.asList(CODES)).and("valid").ne(false));
        try (CloseableIterator<Document> iterator = smartcare.stream(bedsideQuery, Document.class, "bedside")) {
            while (iterator.hasNext()) addObservation(row, iterator.next());
        }

        int observed = 0, activeWindows = 0;
        for (int j = 0; j < row.counts.length; j++) if (row.counts[j] > 0) observed++;
        for (int w = 0; w < WINDOWS.length; w++) {
            boolean active = false;
            for (int v = 0; v < VITALS.length; v++) active |= row.counts[w * VITALS.length + v] > 0;
            if (active) activeWindows++;
        }
        if (observed < 10 || activeWindows < 3) {
            return ineligible("可观测特征不足（至少10/16项且覆盖至少3个时间窗）", runId, run)
                    .append("observedFeatures", observed).append("activeWindows", activeWindows);
        }

        double[] transformed = new double[featureNames().length];
        for (int j = 0; j < transformed.length; j++) {
            Map<?, ?> p = asMap(preprocessing.get(j));
            double median = number(p.get("median"));
            double lower = number(p.get("lower"));
            double upper = number(p.get("upper"));
            double mean = number(p.get("mean"));
            double sd = number(p.get("sd"));
            double raw = row.counts[j] == 0 ? median : row.values[j] / row.counts[j];
            transformed[j] = (Math.max(lower, Math.min(upper, raw)) - mean) / (sd == 0 ? 1 : sd);
        }
        int best = -1;
        double bestDistance = Double.POSITIVE_INFINITY;
        double secondDistance = Double.POSITIVE_INFINITY;
        for (int c = 0; c < centers.size(); c++) {
            List<?> center = asList(centers.get(c));
            if (center.size() != transformed.length) throw new IllegalStateException("模型中心特征数与模型版本不匹配");
            double d = 0;
            for (int j = 0; j < transformed.length; j++) {
                double delta = transformed[j] - number(center.get(j));
                d += delta * delta;
            }
            if (d < bestDistance) { secondDistance = bestDistance; bestDistance = d; best = c; }
            else if (d < secondDistance) secondDistance = d;
        }

        Date scoredAt = new Date();
        String modelHash = string(run.get("modelHash"));
        int cluster = best + 1;
        registry.insert(new Document("patientId", patientId).append("runId", runId)
                .append("modelHash", modelHash).append("cluster", cluster).append("scoredAt", scoredAt)
                .append("observedFeatures", observed).append("activeWindows", activeWindows)
                .append("researchOnly", true), "phenotype_score_audit");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("eligible", true); out.put("patientId", patientId); out.put("runId", runId);
        out.put("modelVersion", run.get("modelVersion")); out.put("modelHash", modelHash);
        out.put("cluster", cluster); out.put("observedFeatures", observed); out.put("activeWindows", activeWindows);
        out.put("t0", Date.from(row.t0)); out.put("nearestCenterDistance", round(Math.sqrt(bestDistance)));
        out.put("centerDistanceMargin", round(Math.sqrt(secondDistance) - Math.sqrt(bestDistance)));
        out.put("clinicalStatus", "仅供科研验证；未验证临床用途，不得用于治疗决策");
        return out;
    }

    private Document ineligible(String reason, String runId, Document run) {
        return new Document("eligible", false).append("reason", reason).append("runId", runId)
                .append("modelVersion", run.get("modelVersion")).append("modelHash", run.get("modelHash"))
                .append("clinicalStatus", "仅供科研验证；未验证临床用途，不得用于治疗决策");
    }

    private List<?> asList(Object value) { return value instanceof List ? (List<?>) value : Collections.emptyList(); }
    private Map<?, ?> asMap(Object value) { return value instanceof Map ? (Map<?, ?>) value : Collections.emptyMap(); }
    private double number(Object value) { return value instanceof Number ? ((Number) value).doubleValue() : Double.NaN; }

    private Map<String, Object> result(Document run, List<Document> assignments) {
        return result(run, assignments, true);
    }

    private Map<String, Object> result(Document run, List<Document> assignments, boolean includeFeatures) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", string(run.get("_id")));
        out.put("createdAt", run.get("createdAt"));
        out.put("k", run.get("k"));
        out.put("cohortPatients", run.get("cohortPatients"));
        out.put("adultPatients", run.get("adultPatients"));
        out.put("eligiblePatients", run.get("eligiblePatients"));
        out.put("excludedAdults", run.get("excludedAdults"));
        out.put("inertia", run.get("inertia"));
        out.put("clusterSizes", run.get("clusterSizes"));
        out.put("kMetrics", run.get("kMetrics"));
        out.put("featureDefinition", run.get("featureDefinition"));
        out.put("modelVersion", run.get("modelVersion"));
        out.put("modelHash", run.get("modelHash"));
        out.put("selectedSeed", run.get("selectedSeed"));
        out.put("preprocessing", run.get("preprocessing"));
        out.put("clusterCentersZ", run.get("clusterCentersZ"));
        out.put("method", run.get("method"));
        out.put("clinicalStatus", run.get("clinicalStatus"));
        List<Map<String, Object>> people = new ArrayList<>();
        List<Map<String, Object>> profileSource = new ArrayList<>();
        for (Document d : assignments) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("patientId", d.get("patientId"));
            row.put("cluster", d.get("cluster"));
            row.put("t0", d.get("t0"));
            if (includeFeatures) row.put("features", d.get("features"));
            people.add(row);
            Map<String, Object> profileRow = new LinkedHashMap<>(row);
            profileRow.put("features", d.get("features"));
            profileSource.add(profileRow);
        }
        out.put("assignments", people);
        out.put("assignmentCount", people.size());
        out.put("clusterProfiles", clusterProfiles(profileSource, run.get("k") instanceof Number ? ((Number) run.get("k")).intValue() : 0));
        return out;
    }

    private List<Map<String, Object>> clusterProfiles(List<Map<String, Object>> assignments, int k) {
        List<Map<String, Object>> profiles = new ArrayList<>();
        String[] names = featureNames();
        for (int cluster = 1; cluster <= k; cluster++) {
            Map<String, Object> profile = new LinkedHashMap<>();
            profile.put("cluster", cluster);
            Map<String, Object> means = new LinkedHashMap<>();
            for (String name : names) {
                double sum = 0; int n = 0;
                for (Map<String, Object> assignment : assignments) {
                    if (!Integer.valueOf(cluster).equals(assignment.get("cluster"))) continue;
                    Object featureMap = assignment.get("features");
                    Object value = featureMap instanceof Map ? ((Map<?, ?>) featureMap).get(name) : null;
                    if (value instanceof Number) { sum += ((Number) value).doubleValue(); n++; }
                }
                means.put(name, n == 0 ? null : round(sum / n));
            }
            profile.put("features", means);
            profiles.add(profile);
        }
        return profiles;
    }

    private Map<String, Instant> loadT0s(Set<String> patientIds) {
        Map<String, Instant> result = new HashMap<>();
        if (patientIds.isEmpty()) return result;
        for (SepsisEpisode e : registry.find(new Query(Criteria.where("patientId").in(patientIds)), SepsisEpisode.class)) {
            if (e.getT0() == null) continue;
            Instant prev = result.get(e.getPatientId());
            if (prev == null || e.getT0().isBefore(prev)) result.put(e.getPatientId(), e.getT0());
        }
        return result;
    }

    private boolean isAdult(CohortPatient p) {
        Object age = p.getDemographics() == null ? null : p.getDemographics().get("age");
        if (age instanceof Number) return ((Number) age).doubleValue() >= 18;
        if (age != null) {
            Matcher m = AGE.matcher(String.valueOf(age));
            if (m.find()) {
                try {
                    double v = Double.parseDouble(m.group(1));
                    String unit = m.group(2);
                    if (unit == null || unit.equals("岁") || unit.equals("年")) return v >= 18;
                    if (unit.equals("月")) return (v / 12.0) >= 18;
                    if (unit.equals("周")) return (v / 52.0) >= 18;
                    if (unit.equals("天")) return (v / 365.0) >= 18;
                    return v >= 18;
                } catch (NumberFormatException ignored) { }
            }
        }
        Object birthday = p.getDemographics() == null ? null : p.getDemographics().get("birthday");
        Instant birth = instant(birthday);
        Instant admission = p.getHospitalAdmissionTime() != null ? p.getHospitalAdmissionTime() : p.getIcuAdmissionTime();
        if (birth != null && admission != null) {
            int years = LocalDate.ofInstant(admission, ZoneId.systemDefault()).getYear()
                    - LocalDate.ofInstant(birth, ZoneId.systemDefault()).getYear();
            if (LocalDate.ofInstant(admission, ZoneId.systemDefault()).isBefore(
                    LocalDate.ofInstant(birth, ZoneId.systemDefault()).plusYears(years))) years--;
            return years >= 18;
        }
        return false;
    }

    private void addObservation(FeatureRow row, Document d) {
        if (row == null || row.t0 == null) return;
        Instant time = instant(d.get("time"));
        if (time == null) return;
        double hours = Duration.between(row.t0, time).toMillis() / 3600000.0;
        if (hours < 0 || hours >= 72) return;
        String code = string(d.get("code"));
        int vital = "param_HR".equals(code) ? 0 : ("param_resp".equals(code) || "param_HuXiPinLv".equals(code)) ? 1
                : "param_nibp_m".equals(code) ? 2 : "param_spo2".equals(code) ? 3 : -1;
        if (vital < 0) return;
        int window = hours < 6 ? 0 : hours < 24 ? 1 : hours < 48 ? 2 : 3;
        String raw = string(d.get("strVal")).replace(",", "");
        Matcher m = NUMBER.matcher(raw);
        if (!m.find()) return;
        double value;
        try { value = Double.parseDouble(m.group()); } catch (NumberFormatException e) { return; }
        if (!Double.isFinite(value)) return;
        String dedup = (time.toEpochMilli() / 60000) + "|" + String.format(Locale.ROOT, "%.6g", value);
        int index = window * VITALS.length + vital;
        if (!row.seen[index].add(dedup)) return;
        row.values[index] += value;
        row.counts[index]++;
    }

    private List<Map<String, Object>> standardize(List<double[]> vectors) {
        int cols = vectors.get(0).length;
        List<Map<String, Object>> parameters = new ArrayList<>();
        for (int j = 0; j < cols; j++) {
            List<Double> observed = new ArrayList<>();
            for (double[] x : vectors) if (!Double.isNaN(x[j])) observed.add(x[j]);
            if (observed.isEmpty()) {
                for (double[] x : vectors) x[j] = 0;
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("feature", featureNames()[j]); p.put("median", 0.0); p.put("lower", 0.0);
                p.put("upper", 0.0); p.put("mean", 0.0); p.put("sd", 1.0);
                parameters.add(p);
                continue;
            }
            Collections.sort(observed);
            double lo = observed.get((int) (0.01 * (observed.size() - 1)));
            double hi = observed.get((int) (0.99 * (observed.size() - 1)));
            double median = observed.size() % 2 == 1 ? observed.get(observed.size() / 2)
                    : (observed.get(observed.size() / 2 - 1) + observed.get(observed.size() / 2)) / 2.0;
            double mean = 0;
            for (double[] x : vectors) { x[j] = Double.isNaN(x[j]) ? median : Math.max(lo, Math.min(hi, x[j])); mean += x[j]; }
            mean /= vectors.size();
            double variance = 0;
            for (double[] x : vectors) variance += (x[j] - mean) * (x[j] - mean);
            double sd = Math.sqrt(variance / vectors.size());
            if (sd == 0) sd = 1;
            for (double[] x : vectors) x[j] = (x[j] - mean) / sd;
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("feature", featureNames()[j]); p.put("median", median); p.put("lower", lo);
            p.put("upper", hi); p.put("mean", mean); p.put("sd", sd);
            parameters.add(p);
        }
        return parameters;
    }

    private String modelHash(int k, long seed, List<Map<String, Object>> preprocessing, List<List<Double>> centers) {
        try {
            String signature = "kmeans-four-window-v1|k=" + k + "|seed=" + seed + "|features="
                    + Arrays.toString(featureNames()) + "|preprocessing=" + preprocessing + "|centers=" + centers;
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(signature.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format(Locale.ROOT, "%02x", b));
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("无法生成模型校验值", e);
        }
    }

    private Fit fit(List<double[]> x, int k, long seed) {
        Random random = new Random(seed);
        List<double[]> centers = new ArrayList<>();
        centers.add(x.get(random.nextInt(x.size())).clone());
        while (centers.size() < k) {
            double[] distances = new double[x.size()];
            double total = 0;
            for (int i = 0; i < x.size(); i++) {
                double min = Double.POSITIVE_INFINITY;
                for (double[] c : centers) min = Math.min(min, distance(x.get(i), c));
                distances[i] = min; total += min;
            }
            if (total == 0) { centers.add(x.get(centers.size()).clone()); continue; }
            double pick = random.nextDouble() * total, acc = 0;
            int selected = x.size() - 1;
            for (int i = 0; i < distances.length; i++) { acc += distances[i]; if (acc >= pick) { selected = i; break; } }
            centers.add(x.get(selected).clone());
        }
        int[] labels = new int[x.size()]; Arrays.fill(labels, -1);
        for (int iteration = 0; iteration < 100; iteration++) {
            int[] next = new int[x.size()];
            for (int i = 0; i < x.size(); i++) {
                int best = 0; double min = distance(x.get(i), centers.get(0));
                for (int c = 1; c < k; c++) { double d = distance(x.get(i), centers.get(c)); if (d < min) { min = d; best = c; } }
                next[i] = best;
            }
            if (Arrays.equals(labels, next)) break;
            labels = next;
            double[][] sums = new double[k][x.get(0).length]; int[] counts = new int[k];
            for (int i = 0; i < x.size(); i++) { counts[labels[i]]++; for (int j = 0; j < sums[labels[i]].length; j++) sums[labels[i]][j] += x.get(i)[j]; }
            for (int c = 0; c < k; c++) if (counts[c] > 0) for (int j = 0; j < sums[c].length; j++) centers.get(c)[j] = sums[c][j] / counts[c];
        }
        double inertia = 0;
        for (int i = 0; i < x.size(); i++) inertia += distance(x.get(i), centers.get(labels[i]));
        return new Fit(labels, inertia, seed, centers);
    }

    private double distance(double[] a, double[] b) { double d = 0; for (int i = 0; i < a.length; i++) { double x = a[i] - b[i]; d += x * x; } return d; }

    private List<Map<String, Object>> sizes(int[] labels, int k) {
        int[] counts = new int[k]; for (int label : labels) counts[label]++;
        List<Map<String, Object>> result = new ArrayList<>();
        for (int i = 0; i < k; i++) { Map<String, Object> row = new LinkedHashMap<>(); row.put("cluster", i + 1); row.put("patients", counts[i]); result.add(row); }
        return result;
    }

    private String[] featureNames() {
        String[] names = new String[VITALS.length * WINDOWS.length];
        for (int w = 0; w < WINDOWS.length; w++) for (int v = 0; v < VITALS.length; v++) names[w * VITALS.length + v] = VITALS[v] + "_" + WINDOWS[w] + "_mean";
        return names;
    }

    private double round(double x) { return Math.round(x * 10000.0) / 10000.0; }
    private String string(Object value) { return value == null ? "" : String.valueOf(value); }
    private Instant instant(Object value) {
        if (value instanceof Date) return ((Date) value).toInstant();
        if (value instanceof Instant) return (Instant) value;
        if (value instanceof String) {
            try { return Instant.parse((String) value); } catch (Exception ignored) { }
            try { return LocalDate.parse(((String) value).substring(0, 10)).atStartOfDay(ZoneId.systemDefault()).toInstant(); } catch (Exception ignored) { }
        }
        return null;
    }

    private static class FeatureRow {
        final CohortPatient patient;
        final Instant t0;
        final double[] values = new double[VITALS.length * WINDOWS.length];
        final int[] counts = new int[values.length];
        final Set<String>[] seen;
        @SuppressWarnings("unchecked") FeatureRow(CohortPatient patient, Instant t0) {
            this.patient = patient; this.t0 = t0; this.seen = (Set<String>[]) new Set<?>[values.length];
            for (int i = 0; i < seen.length; i++) seen[i] = new HashSet<>();
        }
    }
    private static class Fit {
        final int[] labels; final double inertia; final long seed; final double[][] centers;
        Fit(int[] labels, double inertia, long seed, List<double[]> centers) {
            this.labels = labels; this.inertia = inertia; this.seed = seed;
            this.centers = new double[centers.size()][];
            for (int i = 0; i < centers.size(); i++) this.centers[i] = centers.get(i).clone();
        }
    }
}
