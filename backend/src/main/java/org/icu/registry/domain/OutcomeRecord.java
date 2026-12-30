package org.icu.registry.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * 结局（icu_sepsis_dgx.outcome）。
 * ICU/住院转归、LOS、死亡、28 天生存。
 */
@Document(collection = "outcome")
public class OutcomeRecord {

    @Id
    private String id;

    private String patientId;
    private String episodeId;

    private String dischargeType;
    private Instant icuDischargeTime;
    private Instant hospitalDischargeTime;
    private Integer icuLosHours;
    private Integer hospitalLosHours;

    private Boolean icuDeath;
    private Boolean hospitalDeath;
    private Boolean death28d;

    private String dataSource;
    private Instant updatedAt;

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getPatientId() { return patientId; }
    public void setPatientId(String patientId) { this.patientId = patientId; }
    public String getEpisodeId() { return episodeId; }
    public void setEpisodeId(String episodeId) { this.episodeId = episodeId; }
    public String getDischargeType() { return dischargeType; }
    public void setDischargeType(String dischargeType) { this.dischargeType = dischargeType; }
    public Instant getIcuDischargeTime() { return icuDischargeTime; }
    public void setIcuDischargeTime(Instant icuDischargeTime) { this.icuDischargeTime = icuDischargeTime; }
    public Instant getHospitalDischargeTime() { return hospitalDischargeTime; }
    public void setHospitalDischargeTime(Instant hospitalDischargeTime) { this.hospitalDischargeTime = hospitalDischargeTime; }
    public Integer getIcuLosHours() { return icuLosHours; }
    public void setIcuLosHours(Integer icuLosHours) { this.icuLosHours = icuLosHours; }
    public Integer getHospitalLosHours() { return hospitalLosHours; }
    public void setHospitalLosHours(Integer hospitalLosHours) { this.hospitalLosHours = hospitalLosHours; }
    public Boolean getIcuDeath() { return icuDeath; }
    public void setIcuDeath(Boolean icuDeath) { this.icuDeath = icuDeath; }
    public Boolean getHospitalDeath() { return hospitalDeath; }
    public void setHospitalDeath(Boolean hospitalDeath) { this.hospitalDeath = hospitalDeath; }
    public Boolean getDeath28d() { return death28d; }
    public void setDeath28d(Boolean death28d) { this.death28d = death28d; }
    public String getDataSource() { return dataSource; }
    public void setDataSource(String dataSource) { this.dataSource = dataSource; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
