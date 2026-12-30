package org.icu.registry.domain;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

/**
 * 检验时序点（icu_sepsis_dgx.lab_series）。
 * 从 DataCenter.VI_ICU_EXAM_ITEM 按 hisPid + itemCode 抽取。
 */
@Document(collection = "lab_series")
public class LabPoint {

    @Id
    private String id;

    private String patientId;
    private String hisPid;
    private String episodeId;

    private String itemCode;
    private String itemName;
    private String result;
    private Double value;
    private String unit;
    private String printRange;
    /** H / L / */
    private String flag;
    private Instant eventTime;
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
    public String getItemCode() { return itemCode; }
    public void setItemCode(String itemCode) { this.itemCode = itemCode; }
    public String getItemName() { return itemName; }
    public void setItemName(String itemName) { this.itemName = itemName; }
    public String getResult() { return result; }
    public void setResult(String result) { this.result = result; }
    public Double getValue() { return value; }
    public void setValue(Double value) { this.value = value; }
    public String getUnit() { return unit; }
    public void setUnit(String unit) { this.unit = unit; }
    public String getPrintRange() { return printRange; }
    public void setPrintRange(String printRange) { this.printRange = printRange; }
    public String getFlag() { return flag; }
    public void setFlag(String flag) { this.flag = flag; }
    public Instant getEventTime() { return eventTime; }
    public void setEventTime(Instant eventTime) { this.eventTime = eventTime; }
    public String getSourceCollection() { return sourceCollection; }
    public void setSourceCollection(String sourceCollection) { this.sourceCollection = sourceCollection; }
    public String getSourceId() { return sourceId; }
    public void setSourceId(String sourceId) { this.sourceId = sourceId; }
}
