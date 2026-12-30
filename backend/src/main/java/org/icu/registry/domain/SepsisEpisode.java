package org.icu.registry.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 脓毒症发作事件（icu_sepsis_dgx.episode）。
 * 一次住院可有多条；qSOFA/SOFA 与 Bundle 锚定到 episode。
 */
@Document(collection = "episode")
public class SepsisEpisode {

    @Id
    private String id;

    private String patientId;
    private String hisPid;
    private String mrn;

    /** T0：入科后首条医嘱时间（ICU-05 口径） */
    private Instant t0;
    private String t0OrderName;
    private String t0SourceId;

    private Instant onsetAt;
    private Instant resolvedAt;

    private String severity;
    /** confirmed / suspected / pending_review */
    private String confirmationStatus;
    private String source;

    private Integer qsofa;
    private Integer sofa;
    private Map<String, Integer> sofaComponents;

    private Boolean septicShock;
    private Boolean vasopressorUsed;
    private Double peakLactate;

    private List<String> infectionEvidence;
    private List<String> organFailureEvidence;

    private String outcome;
    private Instant createdAt;
    private Instant updatedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getPatientId() { return patientId; }
    public void setPatientId(String patientId) { this.patientId = patientId; }
    public String getHisPid() { return hisPid; }
    public void setHisPid(String hisPid) { this.hisPid = hisPid; }
    public String getMrn() { return mrn; }
    public void setMrn(String mrn) { this.mrn = mrn; }
    public Instant getT0() { return t0; }
    public void setT0(Instant t0) { this.t0 = t0; }
    public String getT0OrderName() { return t0OrderName; }
    public void setT0OrderName(String t0OrderName) { this.t0OrderName = t0OrderName; }
    public String getT0SourceId() { return t0SourceId; }
    public void setT0SourceId(String t0SourceId) { this.t0SourceId = t0SourceId; }
    public Instant getOnsetAt() { return onsetAt; }
    public void setOnsetAt(Instant onsetAt) { this.onsetAt = onsetAt; }
    public Instant getResolvedAt() { return resolvedAt; }
    public void setResolvedAt(Instant resolvedAt) { this.resolvedAt = resolvedAt; }
    public String getSeverity() { return severity; }
    public void setSeverity(String severity) { this.severity = severity; }
    public String getConfirmationStatus() { return confirmationStatus; }
    public void setConfirmationStatus(String confirmationStatus) { this.confirmationStatus = confirmationStatus; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public Integer getQsofa() { return qsofa; }
    public void setQsofa(Integer qsofa) { this.qsofa = qsofa; }
    public Integer getSofa() { return sofa; }
    public void setSofa(Integer sofa) { this.sofa = sofa; }
    public Map<String, Integer> getSofaComponents() { return sofaComponents; }
    public void setSofaComponents(Map<String, Integer> sofaComponents) { this.sofaComponents = sofaComponents; }
    public Boolean getSepticShock() { return septicShock; }
    public void setSepticShock(Boolean septicShock) { this.septicShock = septicShock; }
    public Boolean getVasopressorUsed() { return vasopressorUsed; }
    public void setVasopressorUsed(Boolean vasopressorUsed) { this.vasopressorUsed = vasopressorUsed; }
    public Double getPeakLactate() { return peakLactate; }
    public void setPeakLactate(Double peakLactate) { this.peakLactate = peakLactate; }
    public List<String> getInfectionEvidence() { return infectionEvidence; }
    public void setInfectionEvidence(List<String> infectionEvidence) { this.infectionEvidence = infectionEvidence; }
    public List<String> getOrganFailureEvidence() { return organFailureEvidence; }
    public void setOrganFailureEvidence(List<String> organFailureEvidence) { this.organFailureEvidence = organFailureEvidence; }
    public String getOutcome() { return outcome; }
    public void setOutcome(String outcome) { this.outcome = outcome; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
