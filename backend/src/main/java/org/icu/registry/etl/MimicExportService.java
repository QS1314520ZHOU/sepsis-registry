package org.icu.registry.etl;

import org.bson.Document;
import org.bson.types.ObjectId;
import org.icu.registry.domain.*;
import org.icu.registry.repository.CohortRepository;
import org.icu.registry.repository.RegistryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.stream.Collectors;

/**
 * MIMIC-III 风格科研导出（中文表头，患者及来源记录 MongoDB _id 原样保留）。
 *
 * 输出表（与 MIMIC-III 同名同列语义）：
 *   patients, admissions, diagnoses_icd, icustays,
 *   labevents, prescriptions, d_icd_diagnoses
 *
 * 标识策略：所有业务表以患者表 _id 关联，并保留来源记录 _id；不导出姓名、住院号、hisPid、身份证、电话、地址。
 */
@Service
public class MimicExportService {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final DateTimeFormatter D = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    @Autowired @Qualifier("datacenterTemplate") private MongoTemplate datacenter;
    @Autowired @Qualifier("smartcareTemplate") private MongoTemplate smartcare;
    @Autowired @Qualifier("registryTemplate") private MongoTemplate registry;
    @Value("${mongodb.registry.database}") private String registryDatabase;
    @Autowired private CohortRepository cohortRepo;
    @Autowired private RegistryRepository registryRepo;

    /** 缓存最近一次导出，避免预览/ZIP/单表反复全量重算。 */
    private volatile CachedExport cache;
    private volatile String labitemsCache;
    private volatile long labitemsCachedAt;

    private static final class CachedExport {
        final Map<String, String> tables;
        final Map<String, String> patientBySubject;
        final long createdAt;
        CachedExport(Map<String, String> tables, Map<String, String> patientBySubject, long createdAt) {
            this.tables = tables;
            this.patientBySubject = patientBySubject;
            this.createdAt = createdAt;
        }
    }

    private static final long CACHE_TTL_MS = 5 * 60_000L;

    /** 一次导出的结果：表名 → CSV 文本（含表头） */
    public Map<String, String> exportAll() {
        CachedExport cached = cache;
        if (cached != null && System.currentTimeMillis() - cached.createdAt < CACHE_TTL_MS) {
            return new LinkedHashMap<>(cached.tables);
        }
        long started = System.currentTimeMillis();
        List<CohortPatient> cohort = cohortRepo.findAll();

        // 研究号重分配（按入科时间排序，保证稳定）
        Map<String, Integer> subjectMap = new LinkedHashMap<>();
        Map<String, Integer> hadmMap = new LinkedHashMap<>();
        Map<String, Integer> icustayMap = new LinkedHashMap<>();
        int sid = 1, hid = 1, iid = 1;
        List<CohortPatient> sorted = cohort.stream()
                .sorted(Comparator.comparing(c -> c.getIcuAdmissionTime() != null
                        ? c.getIcuAdmissionTime() : Instant.EPOCH))
                .collect(Collectors.toList());
        for (CohortPatient p : sorted) {
            subjectMap.put(p.getPatientId(), sid++);
            hadmMap.put(p.getPatientId(), hid++);
            icustayMap.put(p.getPatientId(), iid++);
        }
        Map<String, Document> sourcePatients = loadSourcePatients(sorted);
        Set<String> patientIds = subjectMap.keySet();
        ExportData data = loadExportData(patientIds);

        Map<String, String> out = new LinkedHashMap<>();
        out.put("patients.csv", patientsCsv(sorted, subjectMap));
        out.put("admissions.csv", admissionsCsv(sorted, subjectMap, hadmMap, sourcePatients, data));
        out.put("icustays.csv", icustaysCsv(sorted, subjectMap, hadmMap, icustayMap));
        out.put("diagnoses_icd.csv", diagnosesIcdCsv(sorted, subjectMap, hadmMap));
        out.put("labevents.csv", labeventsCsv(sorted, subjectMap, hadmMap, data));
        out.put("prescriptions.csv", prescriptionsCsv(sorted, subjectMap, hadmMap, icustayMap, data));
        out.put("d_icd_diagnoses.csv", dIcdDiagnosesCsv(sorted));
        out.put("sepsis_episodes.csv", episodesCsv(sorted, subjectMap, hadmMap, data));
        out.put("outcomes.csv", outcomesCsv(sorted, subjectMap, hadmMap, sourcePatients, data));
        out.put("bundle.csv", bundlesCsv(sorted, subjectMap, hadmMap, data));
        out.put("antibiotics_detail.csv", antibioticsCsv(sorted, subjectMap, hadmMap, data));
        out.put("sofa_scores.csv", sofaScoresCsv(sorted, subjectMap, hadmMap));
        out.put("vasopressors.csv", vasopressorsCsv(sorted, subjectMap));
        out.put("fluid_executions.csv", fluidExecutionsCsv(sorted, subjectMap));
        out.put("README.txt", readme());
        Map<String, String> patientBySubject = new HashMap<>();
        for (Map.Entry<String, Integer> e : subjectMap.entrySet()) patientBySubject.put(String.valueOf(e.getValue()), e.getKey());
        for (Map.Entry<String, String> e : new ArrayList<>(out.entrySet())) {
            if (e.getKey().endsWith(".csv") && !e.getKey().equals("vasopressors.csv") && !e.getKey().equals("fluid_executions.csv")) {
                out.put(e.getKey(), localizeAndRelinkCsv(e.getValue(), patientBySubject));
            }
        }
        cache = new CachedExport(out, patientBySubject, System.currentTimeMillis());
        System.out.println("MIMIC export built in " + (System.currentTimeMillis() - started) + " ms");
        return new LinkedHashMap<>(out);
    }

    public Map<String, String> patientBySubjectMap() {
        CachedExport cached = cache;
        if (cached != null && System.currentTimeMillis() - cached.createdAt < CACHE_TTL_MS) {
            return cached.patientBySubject;
        }
        exportAll();
        cached = cache;
        return cached.patientBySubject;
    }

    private static final class ExportData {
        final Map<String, List<SepsisEpisode>> episodes = new HashMap<>();
        final Map<String, List<OutcomeRecord>> outcomes = new HashMap<>();
        final Map<String, List<BundleRecord>> bundles = new HashMap<>();
        final Map<String, List<AbxRecord>> abx = new HashMap<>();
        final Map<String, List<LabPoint>> labs = new HashMap<>();
    }

    private ExportData loadExportData(Set<String> patientIds) {
        ExportData data = new ExportData();
        if (patientIds.isEmpty()) return data;
        for (SepsisEpisode e : registry.find(Query.query(Criteria.where("patientId").in(patientIds)), SepsisEpisode.class)) {
            data.episodes.computeIfAbsent(e.getPatientId(), k -> new ArrayList<>()).add(e);
        }
        for (OutcomeRecord o : registry.find(Query.query(Criteria.where("patientId").in(patientIds)), OutcomeRecord.class)) {
            data.outcomes.computeIfAbsent(o.getPatientId(), k -> new ArrayList<>()).add(o);
        }
        for (BundleRecord b : registry.find(Query.query(Criteria.where("patientId").in(patientIds)), BundleRecord.class)) {
            data.bundles.computeIfAbsent(b.getPatientId(), k -> new ArrayList<>()).add(b);
        }
        for (AbxRecord a : registry.find(Query.query(Criteria.where("patientId").in(patientIds))
                .with(org.springframework.data.domain.Sort.by("startTime").ascending()), AbxRecord.class)) {
            data.abx.computeIfAbsent(a.getPatientId(), k -> new ArrayList<>()).add(a);
        }
        for (LabPoint l : registry.find(Query.query(Criteria.where("patientId").in(patientIds))
                .with(org.springframework.data.domain.Sort.by("eventTime").ascending()), LabPoint.class)) {
            data.labs.computeIfAbsent(l.getPatientId(), k -> new ArrayList<>()).add(l);
        }
        return data;
    }

    private static List<SepsisEpisode> episodesOf(ExportData data, String pid) {
        return data.episodes.getOrDefault(pid, Collections.emptyList());
    }
    private static List<OutcomeRecord> outcomesOf(ExportData data, String pid) {
        return data.outcomes.getOrDefault(pid, Collections.emptyList());
    }
    private static List<BundleRecord> bundlesOf(ExportData data, String pid) {
        return data.bundles.getOrDefault(pid, Collections.emptyList());
    }
    private static List<AbxRecord> abxOf(ExportData data, String pid) {
        return data.abx.getOrDefault(pid, Collections.emptyList());
    }
    private static List<LabPoint> labsOf(ExportData data, String pid) {
        return data.labs.getOrDefault(pid, Collections.emptyList());
    }

    private int dayShift(int subjectId) { return Math.floorMod(subjectId * 137, 3650) + 1; }
    private String shifted(Instant t, int subjectId) { return t == null ? "" : ts(t.plus(Duration.ofDays(dayShift(subjectId)))); }

    private String episodesCsv(List<CohortPatient> cohort, Map<String,Integer> ids, Map<String,Integer> hadms, ExportData data) {
        StringBuilder s=new StringBuilder("episode_id,subject_id,hadm_id,source_id,t0,onset_at,resolved_at,severity,confirmation_status,source,qsofa,sofa,sofa_components,septic_shock,vasopressor_used,peak_lactate,infection_evidence,organ_failure_evidence,outcome\n");
        for(CohortPatient p:cohort) for(SepsisEpisode e:episodesOf(data, p.getPatientId())) {
            int id=ids.get(p.getPatientId()); s.append(csv(e.getId())).append(',').append(id).append(',').append(hadms.get(p.getPatientId())).append(',').append(csv(e.getT0SourceId())).append(',')
              .append(shifted(e.getT0(),id)).append(',').append(shifted(e.getOnsetAt(),id)).append(',').append(shifted(e.getResolvedAt(),id)).append(',')
              .append(csv(e.getSeverity())).append(',').append(csv(e.getConfirmationStatus())).append(',').append(csv(e.getSource())).append(',')
              .append(n(e.getQsofa())).append(',').append(n(e.getSofa())).append(',').append(csv(String.valueOf(e.getSofaComponents()==null?"":e.getSofaComponents()))) .append(',')
              .append(n(e.getSepticShock())).append(',').append(n(e.getVasopressorUsed())).append(',').append(n(e.getPeakLactate())).append(',')
              .append(csv(list(e.getInfectionEvidence()))).append(',').append(csv(list(e.getOrganFailureEvidence()))).append(',').append(csv(e.getOutcome())).append('\n');
        } return s.toString();
    }
    private String outcomesCsv(List<CohortPatient> cohort, Map<String,Integer> ids, Map<String,Integer> hadms, Map<String, Document> sourcePatients, ExportData data) {
        StringBuilder s=new StringBuilder("outcome_id,subject_id,hadm_id,discharge_type,icu_discharge_time,hospital_discharge_time,icu_los_hours,hospital_los_hours,icu_death,hospital_death,death28d,data_source\n");
        for(CohortPatient p:cohort) {
            int id=ids.get(p.getPatientId());
            List<OutcomeRecord> found=outcomesOf(data, p.getPatientId());
            OutcomeRecord o=found.isEmpty()?new OutcomeRecord():found.get(0);
            Document source=sourcePatients.get(p.getPatientId());
            String type=sourceDischargeType(source);
            if(type.isBlank()) type=o.getDischargeType()==null?"":o.getDischargeType();
            if(type.isBlank() && p.getDemographics()!=null) {
                Object saved=p.getDemographics().get("dischargedType");
                if(saved==null) saved=p.getDemographics().get("dischargeType");
                if(saved!=null) type=String.valueOf(saved);
            }
            boolean death=sourceIsDeath(source)||isDeathDischarge(type)||Boolean.TRUE.equals(o.getHospitalDeath());
            Instant icuOut=o.getIcuDischargeTime()!=null?o.getIcuDischargeTime():p.getIcuDischargeTime();
            Instant hospitalOut=o.getHospitalDischargeTime()!=null?o.getHospitalDischargeTime():p.getHospitalDischargeTime();
            s.append(csv(o.getId())).append(',').append(id).append(',').append(hadms.get(p.getPatientId())).append(',').append(csv(type)).append(',').append(shifted(icuOut,id)).append(',').append(shifted(hospitalOut,id)).append(',').append(n(o.getIcuLosHours())).append(',').append(n(o.getHospitalLosHours())).append(',').append(n(o.getIcuDeath())).append(',').append(death?"true":n(o.getHospitalDeath())).append(',').append(n(o.getDeath28d())).append(',').append(csv(o.getDataSource()==null?"SmartCare.patient":o.getDataSource())).append('\n');
        } return s.toString();
    }
    private String bundlesCsv(List<CohortPatient> cohort, Map<String,Integer> ids, Map<String,Integer> hadms, ExportData data) {
        StringBuilder s=new StringBuilder("bundle_id,subject_id,hadm_id,window,deadline,state,items,fail_reasons,rule_version,calculated_at\n");
        for(CohortPatient p:cohort) for(BundleRecord b:bundlesOf(data, p.getPatientId())) {int id=ids.get(p.getPatientId());
            s.append(csv(b.getId())).append(',').append(id).append(',').append(hadms.get(p.getPatientId())).append(',').append(csv(b.getWindow())).append(',').append(shifted(b.getDeadline(),id)).append(',').append(csv(b.getState())).append(',').append(csv(String.valueOf(b.getItems()==null?"":b.getItems()))).append(',').append(csv(list(b.getFailReasons()))).append(',').append(csv(b.getRuleVersion())).append(',').append(shifted(b.getCalculatedAt(),id)).append('\n');
        } return s.toString();
    }
    private String antibioticsCsv(List<CohortPatient> cohort, Map<String,Integer> ids, Map<String,Integer> hadms, ExportData data) {
        StringBuilder s=new StringBuilder("registry_id,subject_id,hadm_id,source_id,drug_code,drug_name,dose,unit,start_time,end_time,status,grade,match_method,hours_from_t0\n");
        for(CohortPatient p:cohort) for(AbxRecord a:abxOf(data, p.getPatientId())) {int id=ids.get(p.getPatientId());
            s.append(csv(a.getId())).append(',').append(id).append(',').append(hadms.get(p.getPatientId())).append(',').append(csv(a.getSourceId())).append(',').append(csv(a.getDrugCode())).append(',').append(csv(cleanDrug(a.getDrugName()))).append(',').append(n(a.getDose())).append(',').append(csv(a.getUnit())).append(',').append(shifted(a.getStartTime(),id)).append(',').append(shifted(a.getEndTime(),id)).append(',').append(csv(a.getStatus())).append(',').append(csv(a.getGrade())).append(',').append(csv(a.getMatchMethod())).append(',').append(n(a.getHoursFromT0())).append('\n');
        } return s.toString();
    }
    private String sofaScoresCsv(List<CohortPatient> cohort, Map<String,Integer> ids, Map<String,Integer> hadms) {
        StringBuilder s=new StringBuilder("source_id,subject_id,hadm_id,score_time,window_start,window_end,score_total,respiratory_score,respiratory_value,platelet_score,platelet_value,bilirubin_score,bilirubin_value,cardiovascular_detail,creatinine_score,creatinine_value,urine_output,gcs_score,valid\n");
        Map<String,CohortPatient> byPid=new HashMap<>();
        for(CohortPatient p:cohort) byPid.put(p.getPatientId(),p);
        List<Object> pidKeys=new ArrayList<>();
        for(String pid:byPid.keySet()){pidKeys.add(pid);if(ObjectId.isValid(pid))pidKeys.add(new ObjectId(pid));}
        Query q=new Query(Criteria.where("pid").in(pidKeys).and("scoreType").is("sofa"));
        q.fields().include("pid").include("_id").include("time").include("sofa").include("valid");
        for(Document d:smartcare.find(q,Document.class,"score")) {
            CohortPatient p=byPid.get(String.valueOf(d.get("pid"))); if(p==null) continue;
            int sid=ids.get(p.getPatientId()); Document f=d.get("sofa",Document.class); if(f==null) f=new Document();
            Document resp=f.get("huXi",Document.class), plt=f.get("plt",Document.class), bili=f.get("tbil",Document.class), cardio=f.get("xunHuan",Document.class), renal=f.get("cr",Document.class), gcs=f.get("gcs",Document.class);
            Document cr=renal==null?null:renal.get("cr",Document.class), urine=renal==null?null:renal.get("nl",Document.class);
            s.append(csv(String.valueOf(d.get("_id")))).append(',').append(sid).append(',').append(hadms.get(p.getPatientId())).append(',')
             .append(shifted(asInstant(d.get("time")),sid)).append(',').append(shifted(asInstant(f.get("startTime")),sid)).append(',').append(shifted(asInstant(f.get("endTime")),sid)).append(',')
             .append(n(f.get("totalScore"))).append(',').append(n(value(resp,"score"))).append(',').append(n(value(resp,"value"))).append(',')
             .append(n(value(plt,"score"))).append(',').append(n(value(plt,"value"))).append(',').append(n(value(bili,"score"))).append(',').append(n(value(bili,"value"))).append(',')
             .append(csv(cardio==null?"":cardio.toJson())).append(',').append(n(value(cr,"score"))).append(',').append(n(value(cr,"value"))).append(',')
             .append(n(value(urine,"value"))).append(',').append(n(value(gcs,"totalScore"))).append(',').append(n(d.get("valid"))).append('\n');
        }
        return s.toString();
    }
    private Object value(Document d,String key) { return d==null?null:d.get(key); }
    private String n(Object v) { return v==null?"":String.valueOf(v); }
    private String list(List<String> v) { return v==null?"":String.join("|",v); }

    private String vasopressorsCsv(List<CohortPatient> cohort, Map<String, Integer> ids) {
        return drugExecutionsCsv(cohort, ids, true);
    }

    private String fluidExecutionsCsv(List<CohortPatient> cohort, Map<String, Integer> ids) {
        return drugExecutionsCsv(cohort, ids, false);
    }

    private String drugExecutionsCsv(List<CohortPatient> cohort, Map<String, Integer> ids, boolean vasopressor) {
        StringBuilder out = new StringBuilder("患者_id,执行_id,药品_id,药品编码,药品名称,剂量,单位,给药途径,开始时间,结束时间,执行状态,数据来源,识别规则\n");
        Set<String> patientIds = cohort.stream().map(CohortPatient::getPatientId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (patientIds.isEmpty()) return out.toString();
        Set<String> liquidCodes = vasopressor ? Collections.emptySet() : loadLiquidDrugCodes();
        List<Object> pidKeys = new ArrayList<>();
        for (String pid : patientIds) {
            pidKeys.add(pid);
            if (ObjectId.isValid(pid)) pidKeys.add(new ObjectId(pid));
        }
        Query query = new Query(Criteria.where("pid").in(pidKeys));
        query.fields().include("pid").include("_id").include("drugList").include("route").include("usage")
                .include("startTime").include("endTime").include("status").include("executeStatus");
        for (Document execution : smartcare.find(query, Document.class, "drugExe")) {
            Object list = execution.get("drugList");
            List<?> items = list instanceof List ? (List<?>) list : Collections.singletonList(execution);
            for (Object obj : items) {
                Document item = obj instanceof Document ? (Document) obj : execution;
                String name = firstString(item, "name", "drugName", "productName", "drug");
                String code = firstString(item, "code", "drugCode", "productCode");
                String route = firstString(item, "route", "usage", "administrationRoute");
                if (route.isBlank()) route = firstString(execution, "route", "usage", "administrationRoute");
                String match = vasopressor ? vasopressorMatch(name, code) : fluidMatch(name, code, route, liquidCodes);
                if (match == null) continue;
                String pid = firstString(execution, "pid");
                Integer shift = ids.get(pid);
                if (shift == null) continue;
                Instant start = asInstant(execution.get("startTime"));
                Instant end = asInstant(execution.get("endTime"));
                out.append(csv(pid)).append(',')
                        .append(csv(String.valueOf(execution.get("_id")))).append(',')
                        .append(csv(item == execution ? "" : String.valueOf(item.get("_id")))).append(',')
                        .append(csv(code)).append(',').append(csv(name)).append(',')
                        .append(csv(value(item, "dose") == null ? "" : String.valueOf(value(item, "dose")))).append(',')
                        .append(csv(firstString(item, "unit", "doseUnit"))).append(',').append(csv(route)).append(',')
                        .append(shifted(start, shift)).append(',').append(shifted(end, shift)).append(',')
                        .append(csv(firstString(execution, "status", "executeStatus"))).append(',')
                        .append("SmartCare.drugExe,").append(csv(match)).append('\n');
            }
        }
        return out.toString();
    }

    private String vasopressorMatch(String name, String code) {
        String text = ((name == null ? "" : name) + " " + (code == null ? "" : code)).toLowerCase(Locale.ROOT);
        String[] terms = {"去甲肾上腺素", "肾上腺素", "多巴胺", "多巴酚丁胺", "间羟胺", "苯肾上腺素", "去氧肾上腺素", "血管加压素", "垂体后叶素", "特利加压素", "norepinephrine", "noradrenaline", "epinephrine", "adrenaline", "dopamine", "dobutamine", "metaraminol", "phenylephrine", "vasopressin", "terlipressin"};
        for (String term : terms) if (text.contains(term.toLowerCase(Locale.ROOT))) return "升压药名称关键词";
        return null;
    }

    private String fluidMatch(String name, String code, String route, Set<String> liquidCodes) {
        String text = (name == null ? "" : name).toLowerCase(Locale.ROOT);
        String c = code == null ? "" : code;
        String[] terms = {"氯化钠", "葡萄糖注射液", "林格", "平衡盐", "复方电解质", "醋酸钠林格", "乳酸钠", "羟乙基淀粉", "白蛋白", "血浆", "注射用水", "冲洗液", "生理盐水", "晶体液", "胶体液", "补液", "溶液", "输液", "injection", "infusion", "saline", "lactated ringer", "ringer's"};
        for (String term : terms) if (text.contains(term.toLowerCase(Locale.ROOT))) return "液体/补液名称匹配";
        if (!c.isBlank() && liquidCodes.contains(c)) return "药品字典液体分类";
        String r = route == null ? "" : route;
        if (r.contains("静脉滴注") || r.contains("静脉输液") || r.contains("输液") || r.contains("持续泵入")) return "给药途径提示液体执行";
        return null;
    }

    private Set<String> loadLiquidDrugCodes() {
        Set<String> codes = new HashSet<>();
        try {
            for (Document d : smartcare.findAll(Document.class, "configDrug")) {
                String classification = firstString(d, "classification", "category", "drugType", "type");
                if (classification.contains("液体") || classification.contains("补液") || classification.contains("晶体")
                        || classification.contains("胶体") || classification.contains("电解质液")) {
                    String code = firstString(d, "code", "drugCode", "productCode");
                    if (!code.isBlank()) codes.add(code);
                }
            }
        } catch (Exception ignored) { }
        return codes;
    }

    private String firstString(Document document, String... keys) {
        if (document == null) return "";
        for (String key : keys) {
            Object value = document.get(key);
            if (value != null && !(value instanceof Document) && !(value instanceof List)) {
                String s = String.valueOf(value).trim();
                if (!s.isBlank()) return s;
            }
        }
        return "";
    }

    private String localizeAndRelinkCsv(String source, Map<String, String> patientBySubject) {
        List<List<String>> rows = parseCsvRecords(source);
        if (rows.isEmpty()) return source;
        List<String> header = rows.get(0);
        int patientIndex = header.indexOf("subject_id");
        Set<String> removed = Set.of("subject_id", "hadm_id", "icustay_id");
        List<Integer> keep = new ArrayList<>();
        for (int i = 0; i < header.size(); i++) if (!removed.contains(header.get(i))) keep.add(i);

        List<List<String>> localized = new ArrayList<>();
        List<String> newHeader = new ArrayList<>();
        if (patientIndex >= 0) newHeader.add("患者_id");
        for (int i : keep) newHeader.add(chineseHeader(header.get(i)));
        localized.add(newHeader);

        for (int r = 1; r < rows.size(); r++) {
            List<String> row = rows.get(r);
            if (row.size() == 1 && row.get(0).isEmpty()) continue;
            List<String> next = new ArrayList<>();
            if (patientIndex >= 0) {
                String subject = patientIndex < row.size() ? row.get(patientIndex) : "";
                next.add(patientBySubject.getOrDefault(subject, ""));
            }
            for (int i : keep) next.add(i < row.size() ? row.get(i) : "");
            localized.add(next);
        }
        StringBuilder result = new StringBuilder();
        for (List<String> row : localized) {
            for (int i = 0; i < row.size(); i++) {
                if (i > 0) result.append(',');
                result.append(csv(row.get(i)));
            }
            result.append('\n');
        }
        return result.toString();
    }

    private List<List<String>> parseCsvRecords(String source) {
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (quoted) {
                if (c == '"' && i + 1 < source.length() && source.charAt(i + 1) == '"') {
                    field.append('"'); i++;
                } else if (c == '"') quoted = false;
                else field.append(c);
            } else if (c == '"') quoted = true;
            else if (c == ',') { row.add(field.toString()); field.setLength(0); }
            else if (c == '\n') { row.add(field.toString()); rows.add(row); row = new ArrayList<>(); field.setLength(0); }
            else if (c != '\r') field.append(c);
        }
        if (field.length() > 0 || !row.isEmpty()) { row.add(field.toString()); rows.add(row); }
        return rows;
    }

    private String chineseHeader(String name) {
        Map<String, String> labels = new HashMap<>();
        String[][] pairs = {
                {"row_id", "行号"}, {"patient_id", "患者_id"}, {"source_id", "来源_id"}, {"registry_id", "专病库记录_id"},
                {"episode_id", "发作_id"}, {"outcome_id", "结局_id"}, {"bundle_id", "集束_id"},
                {"gender", "性别"}, {"dob", "出生日期"}, {"dod", "死亡日期"}, {"dod_hosp", "住院死亡日期"}, {"dod_ssn", "社保死亡日期"},
                {"admittime", "入院时间"}, {"dischtime", "出院时间"}, {"deathtime", "死亡时间"}, {"admission_type", "入院类型"},
                {"admission_location", "入院来源"}, {"discharge_location", "出院去向"}, {"insurance", "支付方式"}, {"language", "语言"},
                {"marital_status", "婚姻状态"}, {"ethnicity", "种族"}, {"edregtime", "急诊登记时间"}, {"edouttime", "急诊离开时间"}, {"hospital_expire_flag", "住院死亡标志"},
                {"first_careunit", "首次监护单元"}, {"last_careunit", "末次监护单元"}, {"intime", "入ICU时间"}, {"outtime", "出ICU时间"}, {"los", "ICU住院天数"},
                {"icd9_code", "诊断编码"}, {"seq_num", "诊断顺序"}, {"long_title", "诊断名称"},
                {"itemid", "检验项目_id"}, {"charttime", "检验时间"}, {"value", "检验结果"}, {"valuenum", "数值结果"}, {"valueuom", "单位"},
                {"flag", "异常标志"}, {"ref_lo", "参考下限"}, {"ref_hi", "参考上限"}, {"item_code", "项目编码"}, {"item_name", "项目名称"}, {"source_collection", "来源数据表"},
                {"drug_type", "药物类别"}, {"drug", "药品名称"}, {"prod_strength", "制剂规格"}, {"form_valuenum", "剂量数值"}, {"form_unit_disp", "剂量单位"},
                {"route", "给药途径"}, {"startdate", "开始日期"}, {"enddate", "结束日期"}, {"doses_per_24_hrs", "每日剂次"}, {"doses_per_24_hrs_unit", "每日剂次单位"},
                {"t0", "脓毒症锚点时间"}, {"onset_at", "发病时间"}, {"resolved_at", "缓解时间"}, {"severity", "严重程度"}, {"confirmation_status", "确认状态"}, {"source", "入组来源"},
                {"qsofa", "qSOFA评分"}, {"sofa", "SOFA评分"}, {"sofa_components", "SOFA分项"}, {"septic_shock", "脓毒性休克"}, {"vasopressor_used", "是否使用升压药"},
                {"peak_lactate", "最高乳酸"}, {"infection_evidence", "感染证据"}, {"organ_failure_evidence", "器官功能障碍证据"}, {"outcome", "结局"},
                {"discharge_type", "离院方式"}, {"icu_discharge_time", "ICU离院时间"}, {"hospital_discharge_time", "医院离院时间"}, {"icu_los_hours", "ICU住院时长_小时"},
                {"hospital_los_hours", "住院时长_小时"}, {"icu_death", "ICU死亡"}, {"hospital_death", "住院死亡"}, {"death28d", "28天死亡"}, {"data_source", "数据来源"},
                {"window", "时间窗"}, {"deadline", "截止时间"}, {"state", "判定状态"}, {"items", "判定项目"}, {"fail_reasons", "未达标原因"}, {"rule_version", "规则版本"}, {"calculated_at", "计算时间"},
                {"drug_code", "药品编码"}, {"drug_name", "药品名称"}, {"dose", "剂量"}, {"unit", "剂量单位"}, {"start_time", "开始时间"}, {"end_time", "结束时间"},
                {"status", "执行状态"}, {"grade", "抗菌药物级别"}, {"match_method", "识别方式"}, {"hours_from_t0", "距脓毒症锚点_小时"},
                {"score_time", "评分时间"}, {"window_start", "评分窗开始"}, {"window_end", "评分窗结束"}, {"score_total", "总分"},
                {"respiratory_score", "呼吸系统评分"}, {"respiratory_value", "氧合指标"}, {"platelet_score", "凝血系统评分"}, {"platelet_value", "血小板"},
                {"bilirubin_score", "肝脏评分"}, {"bilirubin_value", "胆红素"}, {"cardiovascular_detail", "心血管评分详情"}, {"creatinine_score", "肾脏评分"},
                {"creatinine_value", "肌酐"}, {"urine_output", "尿量"}, {"gcs_score", "神经系统评分"}, {"valid", "有效标志"}, {"label", "检验项目名称"}, {"category", "类别"}
        };
        for (String[] pair : pairs) labels.put(pair[0], pair[1]);
        return labels.getOrDefault(name, name);
    }

    private boolean isDeathOutcome(OutcomeRecord o) {
        if (Boolean.TRUE.equals(o.getHospitalDeath())) return true;
        return isDeathDischarge(o.getDischargeType());
    }

    private boolean isDeathDischarge(String dischargeType) {
        if (dischargeType == null) return false;
        String s = dischargeType.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
        return s.contains("非医嘱") || s.contains("死亡") || s.contains("病亡")
                || s.equals("dead") || s.equals("death") || s.contains("expired");
    }

    // ---------------- PATIENTS ----------------
    private String patientsCsv(List<CohortPatient> cohort, Map<String, Integer> subjectMap) {
        StringBuilder sb = new StringBuilder();
        sb.append("subject_id,gender,dob,dod,dod_hosp,dod_ssn\n");
        for (CohortPatient p : cohort) {
            int sid = subjectMap.get(p.getPatientId());
            String gender = normGender(p.getGender());
            String dob = dobYearOnly(p);
            // 死亡：本院结局简化为 dod 可空；MIMIC 的 dod_ssn 不填
            String dod = "";
            String dodHosp = "";
            sb.append(sid).append(',')
              .append(gender).append(',')
              .append(dob).append(',')
              .append(dod).append(',')
              .append(dodHosp).append(',')
              .append("\n");
        }
        return sb.toString();
    }

    // ---------------- ADMISSIONS ----------------
    private String admissionsCsv(List<CohortPatient> cohort,
                                 Map<String, Integer> subjectMap, Map<String, Integer> hadmMap, Map<String, Document> sourcePatients, ExportData data) {
        StringBuilder sb = new StringBuilder();
        sb.append("row_id,subject_id,hadm_id,admittime,dischtime,deathtime,admission_type,")
          .append("admission_location,discharge_location,insurance,language,marital_status,")
          .append("ethnicity,edregtime,edouttime,hospital_expire_flag\n");
        int row = 1;
        for (CohortPatient p : cohort) {
            int sid = subjectMap.get(p.getPatientId());
            int hid = hadmMap.get(p.getPatientId());
            String admittime = shifted(p.getHospitalAdmissionTime() != null
                    ? p.getHospitalAdmissionTime() : p.getIcuAdmissionTime(), sid);
            String dischtime = shifted(p.getHospitalDischargeTime() != null
                    ? p.getHospitalDischargeTime() : p.getIcuDischargeTime(), sid);
            // 院内死亡标志：status 或结局里推断
            int expire = isDead(p, sourcePatients.get(p.getPatientId()), data) ? 1 : 0;
            String deathtime = "";
            sb.append(row++).append(',')
              .append(sid).append(',')
              .append(hid).append(',')
              .append(admittime).append(',')
              .append(dischtime).append(',')
              .append(deathtime).append(',')
              .append("").append(',')
              .append("").append(',')
              .append("").append(',')
              .append("").append(',')
              .append("").append(',')
              .append("").append(',')
              .append("").append(',')
              .append("").append(',')
              .append("").append(',')
              .append(expire).append('\n');
        }
        return sb.toString();
    }

    // ---------------- ICUSTAYS ----------------
    private String icustaysCsv(List<CohortPatient> cohort,
                               Map<String, Integer> subjectMap,
                               Map<String, Integer> hadmMap,
                               Map<String, Integer> icustayMap) {
        StringBuilder sb = new StringBuilder();
        sb.append("row_id,subject_id,hadm_id,icustay_id,first_careunit,last_careunit,")
          .append("intime,outtime,los\n");
        int row = 1;
        for (CohortPatient p : cohort) {
            int sid = subjectMap.get(p.getPatientId());
            int hid = hadmMap.get(p.getPatientId());
            int iid = icustayMap.get(p.getPatientId());
            String intime = shifted(p.getIcuAdmissionTime(), sid);
            String outtime = shifted(p.getIcuDischargeTime(), sid);
            String los = "";
            if (p.getIcuAdmissionTime() != null && p.getIcuDischargeTime() != null) {
                double days = Duration.between(p.getIcuAdmissionTime(), p.getIcuDischargeTime()).toMinutes() / 1440.0;
                los = String.format(Locale.ROOT, "%.2f", days);
            }
            sb.append(row++).append(',')
              .append(sid).append(',')
              .append(hid).append(',')
              .append(iid).append(',')
              .append("MICU").append(',')
              .append("MICU").append(',')
              .append(intime).append(',')
              .append(outtime).append(',')
              .append(los).append('\n');
        }
        return sb.toString();
    }

    // ---------------- DIAGNOSES_ICD ----------------
    private String diagnosesIcdCsv(List<CohortPatient> cohort,
                                   Map<String, Integer> subjectMap,
                                   Map<String, Integer> hadmMap) {
        StringBuilder sb = new StringBuilder();
        sb.append("row_id,subject_id,hadm_id,icd9_code,seq_num\n");
        int row = 1;
        for (CohortPatient p : cohort) {
            int sid = subjectMap.get(p.getPatientId());
            int hid = hadmMap.get(p.getPatientId());
            List<String> codes = new ArrayList<>();
            if (p.getSepsisIcdCodes() != null) codes.addAll(p.getSepsisIcdCodes());
            // demographics 里的入院诊断不带 ICD 码时跳过；有码则全部导出
            int seq = 1;
            for (String c : codes) {
                String code = c.trim().replace(" ", "");
                if (code.isEmpty()) continue;
                sb.append(row++).append(',')
                  .append(sid).append(',')
                  .append(hid).append(',')
                  .append(csv(code)).append(',')
                  .append(seq++).append('\n');
            }
        }
        return sb.toString();
    }

    // ---------------- LABEVENTS ----------------
    /**
     * Deterministic itemid map: sorted unique keys so labevents and labitems always agree.
     */
    private Map<String, Integer> buildItemIdMap(List<CohortPatient> cohort, ExportData data) {
        TreeSet<String> keys = new TreeSet<>();
        for (CohortPatient p : cohort) {
            for (LabPoint l : labsOf(data, p.getPatientId())) {
                keys.add(itemKeyOf(l.getItemCode(), l.getItemName()));
            }
        }
        Set<String> hisPids = new HashSet<>();
        for (CohortPatient p : cohort) if (p.getHisPid() != null) hisPids.add(p.getHisPid());
        for (String source : Arrays.asList("VI_ICU_EXAM_ITEM", "VI_ICU_EXAM_ITEM_20261116")) {
            if (hisPids.isEmpty()) break;
            Query q = new Query(Criteria.where("hisPid").in(hisPids));
            q.fields().include("itemCode").include("itemName");
            for (Document d : datacenter.find(q, Document.class, source)) {
                keys.add(itemKeyOf(d.getString("itemCode"), d.getString("itemName")));
            }
        }
        Map<String, Integer> map = new LinkedHashMap<>();
        int id = 1;
        for (String k : keys) map.put(k, id++);
        return map;
    }

    private static String itemKeyOf(String code, String name) {
        return code != null && !code.isBlank() ? code : (name != null ? name : "UNKNOWN");
    }

    private String labeventsCsv(List<CohortPatient> cohort,
                                Map<String, Integer> subjectMap,
                                Map<String, Integer> hadmMap,
                                ExportData data) {
        StringBuilder sb = new StringBuilder();
        sb.append("row_id,subject_id,hadm_id,registry_id,source_id,itemid,charttime,value,valuenum,valueuom,flag,ref_lo,ref_hi,item_code,item_name,source_collection\n");
        int row = 1;
        Map<String, Integer> itemMap = buildItemIdMap(cohort, data);
        Set<String> dedup = new HashSet<>();
        for (CohortPatient p : cohort) {
            int sid = subjectMap.get(p.getPatientId());
            int hid = hadmMap.get(p.getPatientId());
            List<LabPoint> labs = labsOf(data, p.getPatientId());
            for (LabPoint l : labs) {
                dedup.add(labKey(p.getHisPid(), l.getItemCode(), l.getEventTime(), l.getResult()));
                String key = itemKeyOf(l.getItemCode(), l.getItemName());
                Integer itemid = itemMap.get(key);
                if (itemid == null) continue;
                String valuenum = l.getValue() != null
                        ? String.format(Locale.ROOT, "%.4f", l.getValue()) : "";
                String[] range = parseRange(l.getPrintRange());
                sb.append(row++).append(',')
                  .append(sid).append(',')
                  .append(hid).append(',')
                  .append(csv(l.getId())).append(',')
                  .append(csv(l.getSourceId())).append(',')
                  .append(itemid).append(',')
                  .append(shifted(l.getEventTime(), sid)).append(',')
                  .append(csv(l.getResult() != null ? l.getResult() : "")).append(',')
                  .append(valuenum).append(',')
                  .append(csv(l.getUnit() != null ? l.getUnit() : "")).append(',')
                  .append(csv(l.getFlag() != null ? l.getFlag() : "")).append(',')
                  .append(csv(range[0])).append(',')
                  .append(csv(range[1])).append(',').append(csv(l.getItemCode())).append(',')
                  .append(csv(l.getItemName())).append(',').append(csv(l.getSourceCollection())).append('\n');
            }
        }
        Map<String,CohortPatient> byHisPid = new HashMap<>();
        for (CohortPatient p : cohort) if (p.getHisPid()!=null) byHisPid.put(p.getHisPid(),p);
        for (String source : Arrays.asList("VI_ICU_EXAM_ITEM", "VI_ICU_EXAM_ITEM_20261116")) {
            Query q = new Query(Criteria.where("hisPid").in(byHisPid.keySet()));
            q.fields().include("hisPid").include("itemCode").include("itemName").include("result")
                    .include("authTime").include("printRange").include("unit").include("almFlag").include("_id");
            for (Document d : datacenter.find(q, Document.class, source)) {
                CohortPatient p=byHisPid.get(d.getString("hisPid")); if(p==null) continue;
                String code=d.getString("itemCode"), name=d.getString("itemName"), result=d.getString("result");
                Instant time=asInstant(d.get("authTime"));
                String key=labKey(p.getHisPid(),code,time,result); if(!dedup.add(key)) continue;
                int sid=subjectMap.get(p.getPatientId()), hid=hadmMap.get(p.getPatientId());
                String itemKey=itemKeyOf(code,name);
                Integer itemid=itemMap.get(itemKey);
                if(itemid==null) continue;
                Double value=parseNumber(result); String[] range=parseRange(d.getString("printRange"));
                sb.append(row++).append(',').append(sid).append(',').append(hid).append(',').append(',').append(csv(String.valueOf(d.get("_id")))).append(',').append(itemid).append(',')
                  .append(shifted(time,sid)).append(',').append(csv(result)).append(',').append(value==null?"":String.format(Locale.ROOT,"%.4f",value)).append(',')
                  .append(csv(d.getString("unit"))).append(',').append(csv(d.getString("almFlag"))).append(',').append(csv(range[0])).append(',').append(csv(range[1])).append(',')
                  .append(csv(code)).append(',').append(csv(name)).append(',').append(source).append('\n');
            }
        }
        return sb.toString();
    }

    private String labKey(String pid,String code,Instant time,String result) { return String.valueOf(pid)+"|"+code+"|"+time+"|"+result; }
    private Instant asInstant(Object value) {
        if(value instanceof Date) return ((Date)value).toInstant();
        if(value instanceof Instant) return (Instant)value;
        if(value instanceof String) try { return Instant.parse((String)value); } catch(Exception ignored) {}
        return null;
    }
    private Double parseNumber(String value) {
        if(value==null) return null;
        try { java.util.regex.Matcher m=java.util.regex.Pattern.compile("[-+]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][-+]?\\d+)?").matcher(value.replace(",","")); return m.find()?Double.valueOf(m.group()):null; }
        catch(Exception ignored) { return null; }
    }

    /** 附带 labitems 映射，方便对方解读 itemid — 与 labevents 使用同一确定性 itemid 表 */
    public String labitemsCsv() {
        String cached = labitemsCache;
        if (cached != null && System.currentTimeMillis() - labitemsCachedAt < CACHE_TTL_MS) return cached;
        List<CohortPatient> cohort = cohortRepo.findAll();
        Set<String> patientIds = new HashSet<>();
        for (CohortPatient p : cohort) if (p.getPatientId() != null) patientIds.add(p.getPatientId());
        // Load registry labs for item keys (same as export data scope)
        ExportData data = new ExportData();
        for (LabPoint l : registry.find(Query.query(Criteria.where("patientId").in(patientIds)), LabPoint.class)) {
            data.labs.computeIfAbsent(l.getPatientId(), k -> new ArrayList<>()).add(l);
        }
        Map<String, Integer> itemMap = buildItemIdMap(cohort, data);
        StringBuilder sb = new StringBuilder();
        sb.append("检验项目_id,检验项目名称,类别\n");
        for (Map.Entry<String, Integer> e : itemMap.entrySet()) {
            sb.append(e.getValue()).append(',')
              .append(csv(e.getKey())).append(',')
              .append("lab\n");
        }
        labitemsCache = sb.toString();
        labitemsCachedAt = System.currentTimeMillis();
        return labitemsCache;
    }

    // ---------------- PRESCRIPTIONS ----------------
    private String prescriptionsCsv(List<CohortPatient> cohort,
                                    Map<String, Integer> subjectMap,
                                    Map<String, Integer> hadmMap,
                                    Map<String, Integer> icustayMap,
                                    ExportData data) {
        StringBuilder sb = new StringBuilder();
        sb.append("registry_id,subject_id,hadm_id,icustay_id,source_id,drug_type,drug,")
          .append("prod_strength,form_valuenum,form_unit_disp,route,startdate,enddate,")
          .append("doses_per_24_hrs,doses_per_24_hrs_unit\n");
        int row = 1;
        for (CohortPatient p : cohort) {
            int sid = subjectMap.get(p.getPatientId());
            int hid = hadmMap.get(p.getPatientId());
            int iid = icustayMap.get(p.getPatientId());
            List<AbxRecord> abx = abxOf(data, p.getPatientId());
            for (AbxRecord a : abx) {
                String drug = cleanDrug(a.getDrugName());
                String startdate = date(a.getStartTime() == null ? null : a.getStartTime().plus(Duration.ofDays(dayShift(sid))));
                Instant rawEnd = a.getEndTime() != null ? a.getEndTime() : a.getStartTime();
                String enddate = date(rawEnd == null ? null : rawEnd.plus(Duration.ofDays(dayShift(sid))));
                sb.append(csv(a.getId())).append(',')
                  .append(sid).append(',')
                  .append(hid).append(',')
                  .append(iid).append(',')
                  .append(csv(a.getSourceId())).append(',')
                .append("").append(',')
                  .append(csv(drug)).append(',')
                  .append(a.getDose() != null
                          ? String.format(Locale.ROOT, "%.4f", a.getDose()) : "").append(',')
                  .append(a.getDose() != null
                          ? String.format(Locale.ROOT, "%.4f", a.getDose()) : "").append(',')
                  .append(csv(a.getUnit() != null ? a.getUnit() : "")).append(',')
                .append("").append(',')
                  .append(startdate).append(',')
                  .append(enddate).append(',')
                  .append("").append(',')
                  .append("").append('\n');
            }
        }
        return sb.toString();
    }

    // ---------------- D_ICD_DIAGNOSES ----------------
    private String dIcdDiagnosesCsv(List<CohortPatient> cohort) {
        StringBuilder sb = new StringBuilder();
        sb.append("source_id,icd9_code,long_title\n");
        try {
            Set<String> wanted = new LinkedHashSet<>();
            for (CohortPatient p : cohort) {
                if (p.getSepsisIcdCodes() != null) wanted.addAll(p.getSepsisIcdCodes());
            }
            if (wanted.isEmpty()) return sb.toString();
            Map<String, Document> byCode = new HashMap<>();
            for (Document d : datacenter.find(
                    new Query(Criteria.where("icdCode").in(wanted)), Document.class, "VI_ICU_ICD")) {
                String code = firstString(d, "icdCode");
                if (!code.isBlank()) byCode.putIfAbsent(code.trim(), d);
            }
            for (String code : wanted) {
                String t = code.trim();
                if (t.isEmpty()) continue;
                Document source = byCode.get(t);
                if (source == null) {
                    for (Map.Entry<String, Document> e : byCode.entrySet()) {
                        if (e.getKey().startsWith(t) || t.startsWith(e.getKey())) { source = e.getValue(); break; }
                    }
                }
                String title = source == null ? "" : firstString(source, "icdName");
                sb.append(csv(source == null ? "" : String.valueOf(source.get("_id")))).append(',').append(csv(t)).append(',').append(csv(title)).append('\n');
            }
        } catch (Exception e) {
            // 字典查不到就留空标题
        }
        return sb.toString();
    }

    // ---------------- README ----------------
    private String readme() {
        return String.join("\n",
                "脓毒症专病库 → MIMIC-III 风格科研导出",
                "================================================",
                "",
                "导出时间: " + LocalDateTime.now().format(TS),
                "来源: 本院 SmartCare / DataCenter / " + registryDatabase,
                "",
                "【表清单】",
                "  patients.csv           患者（含患者_id，其他表使用患者_id关联）",
                "  admissions.csv         住院（hadm_id, 入出院时间, 死亡标志）",
                "  icustays.csv           ICU 入住（icustay_id, intime/outtime/los）",
                "  diagnoses_icd.csv      诊断 ICD 编码",
                "  d_icd_diagnoses.csv    ICD 编码字典（本院接口中心）",
                "  labevents.csv          检验结果（itemid/charttime/valuenum）",
                "  labitems.csv           检验项目字典（itemid ↔ 项目名）",
                "  prescriptions.csv      用药执行（抗菌药为主）",
                "  sepsis_episodes.csv    脓毒症发作、评分与休克变量",
                "  outcomes.csv           ICU/住院结局及死亡变量",
                "  bundle.csv             集束化治疗判定（当前可能为空）",
                "  antibiotics_detail.csv 抗菌药执行明细（本院字段）",
                "  sofa_scores.csv       SmartCare 自动 SOFA 总分与分项时序",
                "  vasopressors.csv      升压药执行明细（SmartCare.drugExe）",
                "  fluid_executions.csv  液体/输液执行明细（SmartCare.drugExe）",
                "",
                "【标识与隐私说明】",
                "  - 所有数据表以患者_id关联；该值与 SmartCare.patient._id 一致，不做匿名替换",
                "  - 来源记录_id/来源_id保留原始 MongoDB _id，便于回溯数据来源",
                "  - 不含姓名、住院号、身份证、电话、地址；日期整体平移且保持时间间隔",
                "",
                "【与 MIMIC-III 的差异（请知悉）】",
                "  1. 本院 ICD 多为 ICD-10，MIMIC-III 为 ICD-9；编码未转换，",
                "     对照分析时请按 ICD-10 口径或自行映射",
                "  2. labevents.itemid 为本次导出内部编号，非 MIMIC itemid；",
                "     请用 labitems.csv 做项目名映射",
                "  3. prescriptions / antibiotics_detail 为专病库已抽取的抗菌药执行记录",
                "  4. vasopressors 按升压药名称关键词匹配；液体执行按液体名称、药品字典分类及输液途径识别",
                "  5. 没有真实来源的标准字段留空，不以占位值伪造临床信息",
                "  6. labevents 同时汇总专病库与 DataCenter 检验项目备份表，并按患者/项目/时间/结果去重",
                "",
                "【关联规则】",
                "  患者表中的患者_id对应 SmartCare.patient._id；其他业务表患者_id与其完全一致",
                "  MIMIC-III 的 subject_id / hadm_id / icustay_id 不再作为关联键"
        );
    }

    // ---------------- helpers ----------------

    private Map<String, Document> loadSourcePatients(List<CohortPatient> cohort) {
        Map<String, Document> result = new HashMap<>();
        List<Object> keys = new ArrayList<>();
        for (CohortPatient p : cohort) {
            String id = p.getPatientId();
            if (id == null) continue;
            keys.add(id);
            if (ObjectId.isValid(id)) keys.add(new ObjectId(id));
        }
        if (keys.isEmpty()) return result;
        Query q = new Query(Criteria.where("_id").in(keys));
        q.fields().include("dischargedType").include("dischargeType").include("dischargeOutcome")
                .include("outcome").include("status").include("dischargedStatus").include("patientStatus")
                .include("_id");
        for (Document d : smartcare.find(q, Document.class, "patient")) {
            Object id = d.get("_id");
            if (id != null) result.put(String.valueOf(id), d);
        }
        return result;
    }

    private String sourceDischargeType(Document patient) {
        if (patient == null) return "";
        String preferred = "";
        for (String key : Arrays.asList("dischargedType", "dischargeType", "dischargeOutcome", "outcome", "status", "dischargedStatus", "patientStatus")) {
            String value = firstString(patient, key);
            if (value.isBlank()) continue;
            if (isDeathDischarge(value)) return value;
            if (preferred.isBlank() && !Arrays.asList("status", "dischargedStatus", "patientStatus").contains(key)) preferred = value;
        }
        return preferred;
    }

    private boolean sourceIsDeath(Document patient) {
        if (patient == null) return false;
        for (String key : Arrays.asList("dischargedType", "dischargeType", "dischargeOutcome", "outcome", "status", "dischargedStatus", "patientStatus")) {
            String value = firstString(patient, key);
            if (!value.isBlank() && isDeathDischarge(value)) return true;
        }
        return false;
    }

    private String ts(Instant t) {
        if (t == null) return "";
        return LocalDateTime.ofInstant(t, ZoneId.systemDefault()).format(TS);
    }

    private String date(Instant t) {
        if (t == null) return "";
        return LocalDateTime.ofInstant(t, ZoneId.systemDefault()).format(D);
    }

    private String normGender(String g) {
        if (g == null) return "U";
        if (g.contains("男") || g.equalsIgnoreCase("M") || g.equalsIgnoreCase("Male")) return "M";
        if (g.contains("女") || g.equalsIgnoreCase("F") || g.equalsIgnoreCase("Female")) return "F";
        return "U";
    }

    /** 出生日期：有 birthday 则截到年；否则用入科年 - 估计年龄 留空由对方处理 */
    private String dobYearOnly(CohortPatient p) {
        // Birth dates are omitted; age can be derived from approved study variables separately.
        return "";
    }

    private boolean isDead(CohortPatient p, Document sourcePatient, ExportData data) {
        if (sourceIsDeath(sourcePatient)) return true;
        if (p.getDemographics() != null) {
            Object type = p.getDemographics().get("dischargedType");
            if (type == null) type = p.getDemographics().get("dischargeType");
            if (type != null && isDeathDischarge(String.valueOf(type))) return true;
        }
        return outcomesOf(data, p.getPatientId()).stream().anyMatch(this::isDeathOutcome);
    }

    private String cleanDrug(String name) {
        if (name == null) return "";
        String s = name.trim().replaceAll("^[●▲◆■□★☆*\\s]+", "");
        s = s.replaceAll("\\s+(静滴|静注|泵入|口服).*$", "");
        return s.trim();
    }

    private String[] parseRange(String printRange) {
        String[] r = {"", ""};
        if (printRange == null || printRange.isBlank()) return r;
        // 常见：3.1～6.5 / 0.5-1.5 / 4.0-10.0
        String s = printRange.replace("～", "-").replace("~", "-").replace("—", "-");
        String[] parts = s.split("-");
        if (parts.length == 2) {
            r[0] = parts[0].trim();
            r[1] = parts[1].trim();
        }
        return r;
    }

    private String csv(String v) {
        if (v == null) return "";
        if (v.contains(",") || v.contains("\"") || v.contains("\n")) {
            return "\"" + v.replace("\"", "\"\"") + "\"";
        }
        return v;
    }
}
