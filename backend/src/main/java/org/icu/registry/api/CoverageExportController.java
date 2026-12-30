package org.icu.registry.api;

import org.icu.registry.domain.CohortPatient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/export")
public class CoverageExportController {
    @Autowired @Qualifier("registryTemplate") private MongoTemplate registry;
    @Value("${mongodb.registry.database}") private String registryDatabase;
    @Autowired @Qualifier("smartcareTemplate") private MongoTemplate smartcare;
    @Autowired @Qualifier("datacenterTemplate") private MongoTemplate datacenter;
    @Autowired private ExportStorageService storage;

    @GetMapping(value = "/labs.csv", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> labsCsv() throws IOException {
        String key = "labs.csv";
        if (storage.existsFresh(key)) return storage.csvDownloadResponse(key, "labs.csv");
        // 与模板「检验时序长表」列对齐：含 hisPid / flag / sourceId
        StringBuilder csv = new StringBuilder("patient_id,hisPid,itemCode,itemName,result,value,unit,flag,eventTime,sourceCollection,sourceId\n");
        for (org.bson.Document d : registry.find(new Query(), org.bson.Document.class, "lab_series")) {
            csv.append(esc(str(d.get("patientId")))).append(',')
               .append(esc(str(d.get("hisPid")))).append(',')
               .append(esc(str(d.get("itemCode")))).append(',')
               .append(esc(str(d.get("itemName")))).append(',')
               .append(esc(str(d.get("result")))).append(',')
               .append(esc(str(d.get("value")))).append(',')
               .append(esc(str(d.get("unit")))).append(',')
               .append(esc(str(d.get("flag")))).append(',')
               .append(esc(str(d.get("eventTime")))).append(',')
               .append(esc(str(d.get("sourceCollection")))).append(',')
               .append(esc(str(d.get("sourceId")))).append('\n');
        }
        storage.write(key, withBom(csv.toString()));
        return storage.csvDownloadResponse(key, "labs.csv");
    }

    @GetMapping(value = "/abx.csv", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> abxCsv() throws IOException {
        String key = "abx.csv";
        if (storage.existsFresh(key)) return storage.csvDownloadResponse(key, "abx.csv");
        StringBuilder csv = new StringBuilder("patient_id,drugCode,drugName,dose,unit,startTime,endTime,status,grade,matchMethod,hoursFromT0\n");
        for (org.bson.Document d : registry.find(new Query(), org.bson.Document.class, "abx_record")) {
            csv.append(esc(str(d.get("patientId")))).append(',')
               .append(esc(str(d.get("drugCode")))).append(',')
               .append(esc(str(d.get("drugName")))).append(',')
               .append(esc(str(d.get("dose")))).append(',')
               .append(esc(str(d.get("unit")))).append(',')
               .append(esc(str(d.get("startTime")))).append(',')
               .append(esc(str(d.get("endTime")))).append(',')
               .append(esc(str(d.get("status")))).append(',')
               .append(esc(str(d.get("grade")))).append(',')
               .append(esc(str(d.get("matchMethod")))).append(',')
               .append(esc(str(d.get("hoursFromT0")))).append('\n');
        }
        storage.write(key, withBom(csv.toString()));
        return storage.csvDownloadResponse(key, "abx.csv");
    }

    private static String str(Object v) { return v == null ? "" : String.valueOf(v); }

    private static byte[] withBom(String text) {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] bom = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};
        byte[] bytes = new byte[bom.length + body.length];
        System.arraycopy(bom, 0, bytes, 0, bom.length);
        System.arraycopy(body, 0, bytes, bom.length, body.length);
        return bytes;
    }

    @GetMapping(value = "/phenotype-summary.csv", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> phenotypeSummary() throws IOException {
        String key = "phenotype_summary.csv";
        if (storage.existsFresh(key)) return storage.csvDownloadResponse(key, "phenotype_summary.csv");
        org.bson.Document run = registry.findOne(
                new Query().with(org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Direction.DESC, "createdAt")).limit(1),
                org.bson.Document.class, "phenotype_run");
        StringBuilder csv = new StringBuilder("section,key,value\n");
        if (run == null) {
            csv.append("meta,status,no_run\n");
        } else {
            csv.append("meta,runId,").append(run.get("_id")).append('\n');
            for (String k : new String[]{"k", "cohortPatients", "adultPatients", "eligiblePatients",
                    "excludedAdults", "inertia", "modelVersion", "modelHash", "selectedSeed", "clinicalStatus"}) {
                Object v = run.get(k);
                if (v != null) csv.append("meta,").append(k).append(',').append(v.toString().replace(",", "，")).append('\n');
            }
            Object sizes = run.get("clusterSizes");
            if (sizes instanceof List) {
                for (Object item : (List<?>) sizes) {
                    if (!(item instanceof Map)) continue;
                    Map<?, ?> m = (Map<?, ?>) item;
                    csv.append("clusterSizes,").append(String.valueOf(m.get("cluster")))
                            .append(',').append(String.valueOf(m.get("patients"))).append('\n');
                }
            }
            Object kMetrics = run.get("kMetrics");
            if (kMetrics instanceof List) {
                for (Object item : (List<?>) kMetrics) {
                    if (!(item instanceof Map)) continue;
                    Map<?, ?> m = (Map<?, ?>) item;
                    csv.append("kMetrics,k").append(m.get("k"))
                            .append(",inertia=").append(String.valueOf(m.get("inertia"))).append('\n');
                }
            }
            long n = registry.count(new Query(Criteria.where("runId").is(String.valueOf(run.get("_id")))), "phenotype_assignment");
            csv.append("meta,assignment_count,").append(n).append('\n');
        }
        storage.write(key, withBom(csv.toString()));
        return storage.csvDownloadResponse(key, "phenotype_summary.csv");
    }

    @GetMapping(value = "/coverage.csv", produces = "text/csv;charset=UTF-8")
    public ResponseEntity<byte[]> coverage() throws IOException {
        String key = "coverage.csv";
        if (storage.existsFresh(key)) return storage.csvDownloadResponse(key, "research_variable_coverage.csv");
        List<CohortPatient> cohort = registry.findAll(CohortPatient.class);
        List<String> ids = new ArrayList<>(), his = new ArrayList<>();
        for (CohortPatient p : cohort) {
            if (p.getPatientId() != null) ids.add(p.getPatientId());
            if (p.getHisPid() != null) his.add(p.getHisPid());
        }
        int total = cohort.size();
        StringBuilder csv = new StringBuilder("统计时间,数据来源,变量,记录数,患者数,队列人数,患者覆盖率(%)\n");
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        for (String code : Arrays.asList("param_HR", "param_resp", "param_nibp_m", "param_spo2", "param_FiO2", "param_vent_peep"))
            add(csv, now, "SmartCare.bedside", code, total, smartcare, "bedside", "pid", ids, "code", code, true);
        for (String type : Arrays.asList("sofa", "apacheII"))
            add(csv, now, "SmartCare.score", type + "(valid)", total, smartcare, "score", "pid", ids, "scoreType", type, true, "valid", true);
        add(csv, now, registryDatabase, "检验时序", total, registry, "lab_series", "patientId", ids, null, null, false);
        add(csv, now, registryDatabase, "抗菌药执行", total, registry, "abx_record", "patientId", ids, null, null, false);
        for (String c : Arrays.asList("VI_ICU_EXAM_ITEM", "VI_ICU_EXAM_ITEM_20261116"))
            add(csv, now, "DataCenter." + c, "检验项目", total, datacenter, c, "hisPid", his, null, null, false);
        storage.write(key, withBom(csv.toString()));
        return storage.csvDownloadResponse(key, "research_variable_coverage.csv");
    }

    private void add(StringBuilder out, String time, String source, String variable, int cohortSize, MongoTemplate db, String coll, String pidField, List<String> ids, String filter, String value, boolean enabled) {
        add(out, time, source, variable, cohortSize, db, coll, pidField, ids, filter, value, enabled, null, null);
    }

    private void add(StringBuilder out, String time, String source, String variable, int cohortSize, MongoTemplate db, String coll, String pidField, List<String> ids, String filter, String value, boolean enabled, String filter2, Object value2) {
        if (ids == null || ids.isEmpty()) {
            out.append(time).append(',').append(esc(source)).append(',').append(esc(variable)).append(",0,0,").append(cohortSize).append(",0.0\n");
            return;
        }
        List<Object> idKeys = new ArrayList<>(ids);
        if ("pid".equals(pidField)) {
            for (String id : ids) {
                if (org.bson.types.ObjectId.isValid(id)) idKeys.add(new org.bson.types.ObjectId(id));
            }
        }
        Criteria c = Criteria.where(pidField).in(idKeys);
        if (enabled && filter != null) c = c.and(filter).is(value);
        if (filter2 != null) c = c.and(filter2).is(value2);
        List<org.bson.Document> groups = db.getCollection(coll).aggregate(List.of(
                new org.bson.Document("$match", c.getCriteriaObject()),
                new org.bson.Document("$group", new org.bson.Document("_id", "$" + pidField).append("n", new org.bson.Document("$sum", 1))),
                new org.bson.Document("$group", new org.bson.Document("_id", null)
                        .append("patients", new org.bson.Document("$sum", 1))
                        .append("rows", new org.bson.Document("$sum", "$n")))
        )).into(new ArrayList<>());
        long rows = 0, patients = 0;
        if (!groups.isEmpty()) {
            org.bson.Document g = groups.get(0);
            rows = g.get("rows", Number.class).longValue();
            patients = g.get("patients", Number.class).longValue();
        }
        out.append(time).append(',').append(esc(source)).append(',').append(esc(variable)).append(',').append(rows).append(',').append(patients).append(',').append(cohortSize).append(',').append(cohortSize == 0 ? 0 : String.format(Locale.ROOT, "%.1f", 100.0 * patients / cohortSize)).append('\n');
    }

    private String esc(String v) {
        return "\"" + (v == null ? "" : v.replace("\"", "\"\"")) + "\"";
    }
}
