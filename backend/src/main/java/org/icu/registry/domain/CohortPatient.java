package org.icu.registry.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 队列患者（icu_sepsis_dgx.cohort）。
 * 患者主索引来自 SmartCare.patient；入组依据可来自 ICD / diseaseDiagnosis / 临床标准。
 */
@Document(collection = "cohort")
public class CohortPatient {

    @Id
    private String id;

    /** SmartCare.patient._id */
    private String patientId;
    /** patient.hisPid → DataCenter */
    private String hisPid;
    /** patient.mrn */
    private String mrn;
    private String name;
    private String gender;
    private String bed;
    private String dept;
    private Instant icuAdmissionTime;
    private Instant icuDischargeTime;
    private Instant hospitalAdmissionTime;
    private Instant hospitalDischargeTime;

    /** 入组依据：ICD / diagnosis_label / clinical_sepsis3 */
    private String cohortSource;
    private List<String> entryCriteria;
    private Instant enrolledAt;

    /** ICD 命中的脓毒症相关编码 */
    private List<String> sepsisIcdCodes;
    /** SmartCare.diseaseDiagnosis 标签 */
    private String diagnosisLabel;

    private String status;
    private Map<String, Object> demographics;
    private Instant updatedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getPatientId() { return patientId; }
    public void setPatientId(String patientId) { this.patientId = patientId; }
    public String getHisPid() { return hisPid; }
    public void setHisPid(String hisPid) { this.hisPid = hisPid; }
    public String getMrn() { return mrn; }
    public void setMrn(String mrn) { this.mrn = mrn; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getGender() { return gender; }
    public void setGender(String gender) { this.gender = gender; }
    public String getBed() { return bed; }
    public void setBed(String bed) { this.bed = bed; }
    public String getDept() { return dept; }
    public void setDept(String dept) { this.dept = dept; }
    public Instant getIcuAdmissionTime() { return icuAdmissionTime; }
    public void setIcuAdmissionTime(Instant icuAdmissionTime) { this.icuAdmissionTime = icuAdmissionTime; }
    public Instant getIcuDischargeTime() { return icuDischargeTime; }
    public void setIcuDischargeTime(Instant icuDischargeTime) { this.icuDischargeTime = icuDischargeTime; }
    public Instant getHospitalAdmissionTime() { return hospitalAdmissionTime; }
    public void setHospitalAdmissionTime(Instant hospitalAdmissionTime) { this.hospitalAdmissionTime = hospitalAdmissionTime; }
    public Instant getHospitalDischargeTime() { return hospitalDischargeTime; }
    public void setHospitalDischargeTime(Instant hospitalDischargeTime) { this.hospitalDischargeTime = hospitalDischargeTime; }
    public String getCohortSource() { return cohortSource; }
    public void setCohortSource(String cohortSource) { this.cohortSource = cohortSource; }
    public List<String> getEntryCriteria() { return entryCriteria; }
    public void setEntryCriteria(List<String> entryCriteria) { this.entryCriteria = entryCriteria; }
    public Instant getEnrolledAt() { return enrolledAt; }
    public void setEnrolledAt(Instant enrolledAt) { this.enrolledAt = enrolledAt; }
    public List<String> getSepsisIcdCodes() { return sepsisIcdCodes; }
    public void setSepsisIcdCodes(List<String> sepsisIcdCodes) { this.sepsisIcdCodes = sepsisIcdCodes; }
    public String getDiagnosisLabel() { return diagnosisLabel; }
    public void setDiagnosisLabel(String diagnosisLabel) { this.diagnosisLabel = diagnosisLabel; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Map<String, Object> getDemographics() { return demographics; }
    public void setDemographics(Map<String, Object> demographics) { this.demographics = demographics; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
