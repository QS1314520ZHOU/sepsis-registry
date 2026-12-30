package org.icu.registry.etl;

import org.bson.Document;
import org.icu.registry.domain.AbxRecord;
import org.icu.registry.domain.CohortPatient;
import org.icu.registry.domain.LabPoint;
import org.icu.registry.domain.OutcomeRecord;
import org.icu.registry.domain.SepsisEpisode;
import org.icu.registry.repository.CohortRepository;
import org.icu.registry.repository.RegistryRepository;
import org.icu.registry.service.AntibioticMatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 专病库 ETL：从 SmartCare.patient / diseaseDiagnosis / drugExe / configDrug
 * 与 DataCenter.VI_ICU_ZYBR / VI_ICU_EXAM_ITEM 抽取入队与明细。
 */
@Service
public class EtlService {

    private static final Logger log = LoggerFactory.getLogger(EtlService.class);

    private static final Pattern SEPSIS_ICD = Pattern.compile("A4[01]|R65\\.2|A40", Pattern.CASE_INSENSITIVE);
    private static final List<String> KEY_LABS = List.of(
            "LAC", "Lactate", "乳酸",
            "WBC", "白细胞",
            "PCT", "降钙素原",
            "PLT", "血小板",
            "CREA", "肌酐",
            "TBIL", "总胆红素",
            "CRP", "C反应蛋白");

    @Autowired @Qualifier("smartcareTemplate") private MongoTemplate smartcare;
    @Autowired @Qualifier("datacenterTemplate") private MongoTemplate datacenter;
    @Autowired @Qualifier("registryTemplate") private MongoTemplate registry;
    @Autowired private CohortRepository cohortRepo;
    @Autowired private RegistryRepository registryRepo;
    @Autowired private AntibioticMatcher abxMatcher;

    /** 入队：ICD + diseaseDiagnosis 双通道 */
    public Map<String, Object> buildCohort() {
        long startedAt = System.currentTimeMillis();
        log.info("ETL cohort build started");
        Instant now = Instant.now();
        Map<String, CohortPatient> byPatientId = new LinkedHashMap<>();

        // 通道 1：SmartCare.patient 诊断列表含脓毒症关键词
        List<Document> patientDocs = smartcare.find(new Query(), Document.class, "patient");
        int scanned = 0;
        int diagnosisHits = 0;
        log.info("ETL cohort: scanning {} SmartCare.patient records for diagnosis labels", patientDocs.size());
        for (Document p : patientDocs) {
            scanned++;
            if (scanned % 10000 == 0) {
                log.info("ETL cohort: scanned {}/{} patient records; {} diagnosis candidates", scanned, patientDocs.size(), diagnosisHits);
            }
            String diag = join(p.get("clinicalDiagnosis"), p.get("admissionDiagnosis"),
                    p.get("dischargedDiagnosis"));
            String icd = join(p.get("clinicalDiagnosisCodeList"), p.get("dischargedDiagnosisIcd"));
            boolean hit = (diag != null && diag.contains("脓毒")) || (icd != null && SEPSIS_ICD.matcher(icd).find());
            if (!hit) continue;
            CohortPatient c = toCohort(p, "diagnosis_label", now);
            if (c != null) {
                byPatientId.put(c.getPatientId(), c);
                diagnosisHits++;
            }
        }
        log.info("ETL cohort: diagnosis scan complete; {} candidates", diagnosisHits);

        // 通道 2：DataCenter.VI_ICU_ZYBR ICD — align with SEPSIS_ICD (A40/A41/R65.2)
        log.info("ETL cohort: querying DataCenter.VI_ICU_ZYBR ICD candidates");
        Map<String, Document> dcByPid = new HashMap<>();
        for (Document d : datacenter.find(
                new Query(Criteria.where("diagnoseCode").regex("A4[01]|R65\\.2")), Document.class, "VI_ICU_ZYBR")) {
            String pid = d.getString("pid");
            if (pid == null) continue;
            // keep first diagnosis row per pid (stable order by _id), do not silently overwrite with later rows
            dcByPid.putIfAbsent(pid, d);
        }

        // hisPid → patient 关联
        for (Document p : smartcare.find(
                new Query(Criteria.where("hisPid").exists(true)), Document.class, "patient")) {
            String hisPid = p.getString("hisPid");
            Document dc = hisPid == null ? null : dcByPid.get(hisPid);
            if (dc == null) continue;
            String pid = String.valueOf(p.get("_id"));
            CohortPatient existing = byPatientId.get(pid);
            String codes = dc.getString("diagnoseCode");
            if (existing != null) {
                existing.setSepsisIcdCodes(splitIcd(codes));
                if (existing.getCohortSource() == null) existing.setCohortSource("icd");
            } else {
                CohortPatient c = toCohort(p, "icd", now);
                if (c != null) {
                    c.setSepsisIcdCodes(splitIcd(codes));
                    byPatientId.put(pid, c);
                }
            }
        }
        log.info("ETL cohort: ICD source yielded {} distinct patient IDs; merged cohort has {} patients", dcByPid.size(), byPatientId.size());

        int n = 0;
        for (CohortPatient c : byPatientId.values()) {
            cohortRepo.upsertByPatientId(c);
            n++;
            if (n % 100 == 0) log.info("ETL cohort: persisted {}/{} patients", n, byPatientId.size());
        }
        log.info("ETL cohort build completed: {} patients in {}s", n, (System.currentTimeMillis() - startedAt) / 1000);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("patients", n);
        out.put("icdChannel", dcByPid.size());
        return out;
    }

    /** 为队列中每位患者抽取 episode / labs / abx / outcome */
    public Map<String, Object> extractDetails() {
        long startedAt = System.currentTimeMillis();
        Set<String> abxCodes = loadAbxCodeSet();
        List<CohortPatient> cohort = cohortRepo.findAll();
        int episodes = 0, labPatients = 0, abxPatients = 0, outcomes = 0;
        log.info("ETL details extraction started: {} patients; {} antibiotic dictionary codes", cohort.size(), abxCodes.size());
        long lastProgressLogAt = startedAt;

        for (int index = 0; index < cohort.size(); index++) {
            CohortPatient c = cohort.get(index);
            String pid = c.getPatientId();
            String hisPid = c.getHisPid();

            // ---- episode（每患者一条，T0=入科后首条医嘱） ----
            List<SepsisEpisode> old = registryRepo.findEpisodesByPatient(pid);
            old.forEach(o -> { if (o.getId() != null) registryRepo.deleteById(SepsisEpisode.class, o.getId()); });
            SepsisEpisode ep = new SepsisEpisode();
            ep.setPatientId(pid);
            ep.setHisPid(hisPid);
            ep.setMrn(c.getMrn());
            ep.setT0(resolveT0(hisPid, c.getIcuAdmissionTime()));
            ep.setOnsetAt(c.getEnrolledAt() != null ? c.getEnrolledAt() : c.getIcuAdmissionTime());
            ep.setConfirmationStatus("pending_review");
            ep.setSource(c.getCohortSource());
            ep.setSepticShock(hasShockLabel(pid));
            ep.setCreatedAt(Instant.now());
            ep.setUpdatedAt(Instant.now());
            registryRepo.saveEpisode(ep);
            episodes++;

            // ---- labs ----
            registryRepo.deleteLabsByPatient(pid);
            List<LabPoint> labs = hisPid == null ? List.of() : extractLabs(pid, hisPid, ep);
            if (!labs.isEmpty()) {
                registryRepo.saveLabs(labs);
                labPatients++;
                ep.setPeakLactate(labs.stream()
                        .filter(l -> "LAC".equals(l.getItemCode()) || "乳酸".equals(l.getItemName()))
                        .map(LabPoint::getValue).filter(Objects::nonNull)
                        .max(Double::compare).orElse(null));
                registryRepo.saveEpisode(ep);
            }

            // ---- abx ----
            registryRepo.deleteAbxByPatient(pid);
            List<AbxRecord> abx = extractAbx(pid, ep.getT0(), abxCodes);
            if (!abx.isEmpty()) {
                registryRepo.saveAbx(abx);
                abxPatients++;
            }

            // ---- outcome ----
            registryRepo.deleteOutcomesByPatient(pid);
            OutcomeRecord oc = extractOutcome(pid, c);
            registryRepo.saveOutcomes(List.of(oc));
            outcomes++;

            int completed = index + 1;
            long now = System.currentTimeMillis();
            if (completed % 25 == 0 || completed == cohort.size() || now - lastProgressLogAt >= 30_000) {
                log.info("ETL details progress: {}/{} patients; episodes={}, labPatients={}, abxPatients={}, outcomes={}; elapsed={}s",
                        completed, cohort.size(), episodes, labPatients, abxPatients, outcomes,
                        (now - startedAt) / 1000);
                lastProgressLogAt = now;
            }
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("patients", cohort.size());
        out.put("episodes", episodes);
        out.put("labPatients", labPatients);
        out.put("abxPatients", abxPatients);
        out.put("outcomes", outcomes);
        log.info("ETL details extraction completed: patients={}, episodes={}, labPatients={}, abxPatients={}, outcomes={}, elapsed={}s",
                cohort.size(), episodes, labPatients, abxPatients, outcomes, (System.currentTimeMillis() - startedAt) / 1000);
        return out;
    }

    // ---------------- helpers ----------------

    private Instant resolveT0(String hisPid, Instant fallback) {
        if (hisPid == null) return fallback;
        try {
            Query q = new Query(Criteria.where("pid").is(hisPid));
            // Only orders at/after ICU admission (avoid prior-ward orders pulling T0 early)
            if (fallback != null) {
                q.addCriteria(Criteria.where("orderTime").gte(fallback));
            }
            q.with(org.springframework.data.domain.Sort.by("orderTime").ascending()).limit(1);
            Document first = datacenter.findOne(q, Document.class, "VI_ICU_ZYYZ");
            if (first != null) {
                Object t = first.get("orderTime");
                Instant i = toInstant(t);
                if (i != null) return i;
            }
        } catch (Exception e) {
            log.warn("T0 resolve failed for hisPid={}: {}", hisPid, e.getMessage());
        }
        return fallback;
    }

    private boolean hasShockLabel(String patientId) {
        try {
            long n = smartcare.count(
                    new Query(Criteria.where("pid").is(patientId)
                            .and("propertyType").in("septicShock", "sepsisShock")),
                    "diseaseDiagnosis");
            return n > 0;
        } catch (Exception e) {
            return false;
        }
    }

    private List<LabPoint> extractLabs(String patientId, String hisPid, SepsisEpisode ep) {
        List<LabPoint> out = new ArrayList<>();
        Set<String> seenSourceIds = new HashSet<>();
        // Prefer snapshot table first, then incremental; dedupe by source _id and by code+time
        Set<String> seenKeys = new HashSet<>();
        for (String coll : List.of("VI_ICU_EXAM_ITEM_20261116", "VI_ICU_EXAM_ITEM")) {
            if (out.size() >= 500) break;
            try {
                Query q = new Query(Criteria.where("hisPid").is(hisPid));
                List<Document> docs = datacenter.find(q, Document.class, coll);
                Instant from = ep.getT0() != null ? ep.getT0().minus(Duration.ofHours(48)) : null;
                Instant to = ep.getT0() != null ? ep.getT0().plus(Duration.ofHours(72)) : Instant.now();
                for (Document d : docs) {
                    String code = d.getString("itemCode");
                    String name = d.getString("itemName");
                    if (!matchLab(code, name)) continue;
                    Instant t = toInstant(d.get("authTime"));
                    if (t == null) t = toInstant(d.get("collectTime"));
                    if (t == null) continue;
                    if (from != null && t.isBefore(from)) continue;
                    if (t.isAfter(to)) continue;
                    String srcId = String.valueOf(d.get("_id"));
                    if (!seenSourceIds.add(srcId)) continue;
                    String dedupKey = code + "|" + t.toEpochMilli() + "|" + d.getString("result");
                    if (!seenKeys.add(dedupKey)) continue;
                    LabPoint p = new LabPoint();
                    p.setPatientId(patientId);
                    p.setHisPid(hisPid);
                    p.setEpisodeId(ep.getId());
                    p.setItemCode(code);
                    p.setItemName(name);
                    p.setResult(d.getString("result"));
                    p.setValue(parseDouble(d.getString("result")));
                    p.setUnit(d.getString("unit"));
                    p.setPrintRange(d.getString("printRange"));
                    p.setFlag(d.getString("almFlag"));
                    p.setEventTime(t);
                    p.setSourceCollection("DataCenter." + coll);
                    p.setSourceId(srcId);
                    out.add(p);
                    if (out.size() >= 500) break;
                }
            } catch (Exception e) {
                log.warn("labs extract failed for {} on {}: {}", hisPid, coll, e.getMessage());
            }
        }
        return out;
    }

    private boolean matchLab(String code, String name) {
        if (code != null) {
            String c = code.toUpperCase();
            for (String k : KEY_LABS) {
                if (c.equals(k.toUpperCase())) return true;
            }
        }
        if (name != null) {
            for (String k : KEY_LABS) {
                if (name.contains(k)) return true;
            }
            if (name.contains("乳酸") || name.contains("血小板") || name.contains("肌酐")
                    || name.contains("胆红素") || name.contains("白细胞")) return true;
        }
        return false;
    }

    private List<AbxRecord> extractAbx(String patientId, Instant t0, Set<String> abxCodes) {
        List<AbxRecord> out = new ArrayList<>();
        try {
            Query q = new Query(Criteria.where("pid").is(patientId));
            List<Document> docs = smartcare.find(q, Document.class, "drugExe");
            for (Document d : docs) {
                Instant st = toInstant(d.get("startTime"));
                if (st == null) continue;
                Object drugListObj = d.get("drugList");
                if (!(drugListObj instanceof List)) continue;
                for (Object o : (List<?>) drugListObj) {
                    if (!(o instanceof Document)) continue;
                    Document dl = (Document) o;
                    String name = dl.getString("name");
                    String code = dl.getString("code");
                    String method = abxMatcher.matchMethod(name, code, abxCodes);
                    if (method == null) continue;
                    AbxRecord r = new AbxRecord();
                    r.setPatientId(patientId);
                    r.setDrugCode(code);
                    r.setDrugName(name);
                    r.setDose(dl.get("dose") instanceof Number ? ((Number) dl.get("dose")).doubleValue() : null);
                    r.setUnit(dl.getString("unit"));
                    r.setStartTime(st);
                    r.setEndTime(toInstant(d.get("endTime")));
                    r.setStatus(d.getString("status"));
                    r.setGrade(abxMatcher.isSpecialGrade(name) ? "special" : "ordinary");
                    r.setMatchMethod(method);
                    if (t0 != null) {
                        r.setHoursFromT0(Duration.between(t0, st).toMinutes() / 60.0);
                    }
                    r.setSourceCollection("SmartCare.drugExe");
                    r.setSourceId(String.valueOf(d.get("_id")));
                    out.add(r);
                }
            }
        } catch (Exception e) {
            log.warn("abx extract failed for {}: {}", patientId, e.getMessage());
        }
        return out;
    }

    private OutcomeRecord extractOutcome(String patientId, CohortPatient c) {
        OutcomeRecord oc = new OutcomeRecord();
        oc.setPatientId(patientId);
        oc.setIcuDischargeTime(c.getIcuDischargeTime());
        oc.setHospitalDischargeTime(c.getHospitalDischargeTime());
        // 负 LOS（出院早于入科的源数据错误）→ 置空，避免统计被负值污染
        if (c.getIcuAdmissionTime() != null && c.getIcuDischargeTime() != null
                && !c.getIcuDischargeTime().isBefore(c.getIcuAdmissionTime())) {
            oc.setIcuLosHours((int) Duration.between(c.getIcuAdmissionTime(), c.getIcuDischargeTime()).toHours());
        }
        if (c.getHospitalAdmissionTime() != null && c.getHospitalDischargeTime() != null
                && !c.getHospitalDischargeTime().isBefore(c.getHospitalAdmissionTime())) {
            oc.setHospitalLosHours((int) Duration.between(c.getHospitalAdmissionTime(), c.getHospitalDischargeTime()).toHours());
        }

        boolean stillInIcu = isStillInIcu(c.getStatus());
        Object dischargeType = c.getDemographics() == null ? null : c.getDemographics().get("dischargedType");
        if (dischargeType == null && c.getDemographics() != null) {
            dischargeType = c.getDemographics().get("dischargeType");
        }
        if (stillInIcu) {
            // 在科/待出科：尚无转归，dischargeType 不应写成 status 码（如 "invalid"）
            oc.setDischargeType(null);
            oc.setHospitalDeath(null);
            oc.setIcuDeath(null);
        } else if (isDeathDischarge(c.getStatus())) {
            oc.setDischargeType(c.getStatus());
            oc.setHospitalDeath(true);
            oc.setIcuDeath(true);
        } else if (dischargeType != null && !String.valueOf(dischargeType).isBlank()) {
            String dt = String.valueOf(dischargeType);
            oc.setDischargeType(dt);
            boolean death = isDeathDischarge(dt);
            oc.setHospitalDeath(death);
            oc.setIcuDeath(death);
        } else {
            // 已出科但无转归明细：类型未知，死亡标记保持 null 而非 false
            oc.setDischargeType(null);
            oc.setHospitalDeath(null);
            oc.setIcuDeath(null);
        }
        oc.setDataSource("SmartCare.patient");
        oc.setUpdatedAt(Instant.now());
        return oc;
    }

    private static boolean isStillInIcu(String status) {
        if (status == null || status.isBlank()) return false;
        String s = status.trim();
        return s.equals("invalid") || s.equals("active") || s.equals("admitted") || s.equals("wait_discharged");
    }

    private Set<String> loadAbxCodeSet() {
        Set<String> codes = new HashSet<>();
        try {
            for (Document d : smartcare.find(
                    new Query(Criteria.where("classification").is("抗生素")), Document.class, "configDrug")) {
                String code = d.getString("code");
                if (code != null) codes.add(code);
            }
        } catch (Exception e) {
            log.warn("load abx codes failed: {}", e.getMessage());
        }
        return codes;
    }

    private CohortPatient toCohort(Document p, String source, Instant now) {
        Object idObj = p.get("_id");
        if (idObj == null) return null;
        CohortPatient c = new CohortPatient();
        c.setPatientId(String.valueOf(idObj));
        c.setHisPid(p.getString("hisPid"));
        c.setMrn(p.getString("mrn"));
        c.setName(p.getString("name"));
        c.setGender(p.getString("gender"));
        c.setBed(p.getString("hisBed") != null ? p.getString("hisBed") : p.getString("bed"));
        c.setDept(p.getString("dept"));
        c.setIcuAdmissionTime(toInstant(p.get("icuAdmissionTime")));
        c.setIcuDischargeTime(toInstant(p.get("icuDischargeTime")));
        c.setHospitalAdmissionTime(toInstant(p.get("hospitalTime")));
        c.setHospitalDischargeTime(toInstant(p.get("outTime")) != null
                ? toInstant(p.get("outTime")) : toInstant(p.get("dischargeTime")));
        c.setCohortSource(source);
        c.setEntryCriteria(List.of(source));
        c.setEnrolledAt(now);
        c.setStatus(p.getString("status"));
        Map<String, Object> demo = new HashMap<>();
        demo.put("birthday", p.get("birthday"));
        demo.put("age", p.get("age"));
        demo.put("admissionDiagnosis", p.get("admissionDiagnosis"));
        demo.put("dischargedType", p.get("dischargedType"));
        demo.put("dischargeType", p.get("dischargeType"));
        c.setDemographics(demo);
        c.setUpdatedAt(now);
        return c;
    }

    private boolean isDeathDischarge(String value) {
        if (value == null || value.isBlank()) return false;
        String s = value.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return s.contains("非医嘱")
                || s.contains("死亡") || s.contains("病亡")
                || s.equals("death") || s.equals("dead") || s.contains("expired");
    }

    private static String join(Object... vals) {
        StringBuilder sb = new StringBuilder();
        for (Object v : vals) {
            if (v == null) continue;
            if (v instanceof List) {
                for (Object x : (List<?>) v) if (x != null) sb.append(x).append('|');
            } else {
                sb.append(v).append('|');
            }
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    private static List<String> splitIcd(String codes) {
        if (codes == null) return List.of();
        return Arrays.stream(codes.split("\\|"))
                .map(String::trim)
                .filter(s -> SEPSIS_ICD.matcher(s).find())
                .collect(Collectors.toList());
    }

    private static Instant toInstant(Object o) {
        if (o == null) return null;
        if (o instanceof Date) return ((Date) o).toInstant();
        if (o instanceof Instant) return (Instant) o;
        if (o instanceof String) {
            String s = ((String) o).trim();
            if (s.isEmpty()) return null;
            try {
                return Instant.parse(s);
            } catch (Exception ignored) {
                try {
                    return java.time.OffsetDateTime.parse(s).toInstant();
                } catch (Exception ignored2) {
                    try {
                        return java.time.LocalDateTime.parse(s).atZone(ZoneId.systemDefault()).toInstant();
                    } catch (Exception ignored3) {
                        return null;
                    }
                }
            }
        }
        return null;
    }

    private static Double parseDouble(String s) {
        if (s == null) return null;
        String t = s.replaceAll("[<>≥≤=]", "").trim();
        try {
            return Double.parseDouble(t);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
