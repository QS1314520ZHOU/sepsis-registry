package org.icu.registry.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * 抗菌药物执行记录（icu_sepsis_dgx.abx_record）。
 * 从 SmartCare.drugExe 抽取，按 configDrug 字典 + 关键词识别。
 */
@Document(collection = "abx_record")
public class AbxRecord {

    @Id
    private String id;

    private String patientId;
    private String hisPid;
    private String episodeId;

    private String drugCode;
    private String drugName;
    private Double dose;
    private String unit;
    private Instant startTime;
    private Instant endTime;
    private String status;

    /** special / ordinary */
    private String grade;
    /** 字典命中 / 关键词命中 */
    private String matchMethod;
    /** T0 相对小时，可空 */
    private Double hoursFromT0;

    private String sourceCollection;
    private String sourceId;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getPatientId() { return patientId; }
    public void setPatientId(String patientId) { this.patientId = patientId; }
    public String getHisPid() { return hisPid; }
    public void setHisPid(String hisPid) { this.hisPid = hisPid; }
    public String getEpisodeId() { return episodeId; }
    public void setEpisodeId(String episodeId) { this.episodeId = episodeId; }
    public String getDrugCode() { return drugCode; }
    public void setDrugCode(String drugCode) { this.drugCode = drugCode; }
    public String getDrugName() { return drugName; }
    public void setDrugName(String drugName) { this.drugName = drugName; }
    public Double getDose() { return dose; }
    public void setDose(Double dose) { this.dose = dose; }
    public String getUnit() { return unit; }
    public void setUnit(String unit) { this.unit = unit; }
    public Instant getStartTime() { return startTime; }
    public void setStartTime(Instant startTime) { this.startTime = startTime; }
    public Instant getEndTime() { return endTime; }
    public void setEndTime(Instant endTime) { this.endTime = endTime; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getGrade() { return grade; }
    public void setGrade(String grade) { this.grade = grade; }
    public String getMatchMethod() { return matchMethod; }
    public void setMatchMethod(String matchMethod) { this.matchMethod = matchMethod; }
    public Double getHoursFromT0() { return hoursFromT0; }
    public void setHoursFromT0(Double hoursFromT0) { this.hoursFromT0 = hoursFromT0; }
    public String getSourceCollection() { return sourceCollection; }
    public void setSourceCollection(String sourceCollection) { this.sourceCollection = sourceCollection; }
    public String getSourceId() { return sourceId; }
    public void setSourceId(String sourceId) { this.sourceId = sourceId; }
}
