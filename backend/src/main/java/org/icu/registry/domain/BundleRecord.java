package org.icu.registry.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Bundle 判定结果（icu_sepsis_dgx.bundle）。
 * 1h / 3h / 6h 三窗独立；判定项 true/false/null（null 不参与完成计算）。
 */
@Document(collection = "bundle")
public class BundleRecord {

    @Id
    private String id;

    private String patientId;
    private String episodeId;
    private String window;
    private Instant deadline;

    /** met / not_met / in_progress / unknown */
    private String state;

    /** 判定项：A1 A2 B1 B2 B3 C1 C2 C3 */
    private Map<String, BundleItem> items;

    private List<String> failReasons;
    private String ruleVersion;
    private Instant calculatedAt;

    public static class BundleItem {
        private String code;
        private String name;
        private Boolean result;
        private Instant time;
        private String detail;
        private String reason;

        public String getCode() { return code; }
        public void setCode(String code) { this.code = code; }
        public String getName() { return name; }
        public void setName(String name) { this.name = name; }
        public Boolean getResult() { return result; }
        public void setResult(Boolean result) { this.result = result; }
        public Instant getTime() { return time; }
        public void setTime(Instant time) { this.time = time; }
        public String getDetail() { return detail; }
        public void setDetail(String detail) { this.detail = detail; }
        public String getReason() { return reason; }
        public void setReason(String reason) { this.reason = reason; }
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getPatientId() { return patientId; }
    public void setPatientId(String patientId) { this.patientId = patientId; }
    public String getEpisodeId() { return episodeId; }
    public void setEpisodeId(String episodeId) { this.episodeId = episodeId; }
    public String getWindow() { return window; }
    public void setWindow(String window) { this.window = window; }
    public Instant getDeadline() { return deadline; }
    public void setDeadline(Instant deadline) { this.deadline = deadline; }
    public String getState() { return state; }
    public void setState(String state) { this.state = state; }
    public Map<String, BundleItem> getItems() { return items; }
    public void setItems(Map<String, BundleItem> items) { this.items = items; }
    public List<String> getFailReasons() { return failReasons; }
    public void setFailReasons(List<String> failReasons) { this.failReasons = failReasons; }
    public String getRuleVersion() { return ruleVersion; }
    public void setRuleVersion(String ruleVersion) { this.ruleVersion = ruleVersion; }
    public Instant getCalculatedAt() { return calculatedAt; }
    public void setCalculatedAt(Instant calculatedAt) { this.calculatedAt = calculatedAt; }
}
