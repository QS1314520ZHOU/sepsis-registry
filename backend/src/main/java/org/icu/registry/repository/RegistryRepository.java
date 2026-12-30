package org.icu.registry.repository;

import org.icu.registry.domain.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class RegistryRepository {

    @Autowired
    @Qualifier("registryTemplate")
    private MongoTemplate template;

    // ---- episode ----

    public List<SepsisEpisode> findEpisodesByPatient(String patientId) {
        return template.find(Query.query(Criteria.where("patientId").is(patientId)), SepsisEpisode.class);
    }

    public List<SepsisEpisode> findAllEpisodes() {
        return template.findAll(SepsisEpisode.class);
    }

    public SepsisEpisode saveEpisode(SepsisEpisode e) {
        return template.save(e);
    }

    public long countEpisodes() {
        return template.count(new Query(), SepsisEpisode.class);
    }

    public long countShock() {
        return template.count(Query.query(Criteria.where("septicShock").is(true)), SepsisEpisode.class);
    }

    public void deleteAllEpisodes() {
        template.remove(new Query(), SepsisEpisode.class);
    }

    public void deleteById(Class<?> type, String id) {
        template.remove(Query.query(Criteria.where("_id").is(id)), type);
    }

    // ---- lab ----

    public List<LabPoint> findLabs(String patientId, String itemCode) {
        Criteria c = Criteria.where("patientId").is(patientId);
        if (itemCode != null && !itemCode.isBlank()) {
            c = c.and("itemCode").is(itemCode);
        }
        return template.find(Query.query(c).with(Pageable.unpaged())
                .with(org.springframework.data.domain.Sort.by("eventTime").ascending()), LabPoint.class);
    }

    public List<LabPoint> findLabsByPatient(String patientId) {
        return template.find(Query.query(Criteria.where("patientId").is(patientId))
                .with(org.springframework.data.domain.Sort.by("eventTime").ascending()), LabPoint.class);
    }

    public void saveLabs(List<LabPoint> points) {
        if (!points.isEmpty()) template.insertAll(points);
    }

    public long countLabs() {
        return template.count(new Query(), LabPoint.class);
    }

    public long countLabsByPatient(String patientId) {
        return template.count(Query.query(Criteria.where("patientId").is(patientId)), LabPoint.class);
    }

    public long countAbxByPatient(String patientId) {
        return template.count(Query.query(Criteria.where("patientId").is(patientId)), AbxRecord.class);
    }

    public void deleteLabsByPatient(String patientId) {
        template.remove(Query.query(Criteria.where("patientId").is(patientId)), LabPoint.class);
    }

    // ---- abx ----

    public List<AbxRecord> findAbxByPatient(String patientId) {
        return template.find(Query.query(Criteria.where("patientId").is(patientId))
                .with(org.springframework.data.domain.Sort.by("startTime").ascending()), AbxRecord.class);
    }

    public void saveAbx(List<AbxRecord> records) {
        if (!records.isEmpty()) template.insertAll(records);
    }

    public long countAbx() {
        return template.count(new Query(), AbxRecord.class);
    }

    public void deleteAbxByPatient(String patientId) {
        template.remove(Query.query(Criteria.where("patientId").is(patientId)), AbxRecord.class);
    }

    // ---- bundle ----

    public List<BundleRecord> findBundlesByPatient(String patientId) {
        return template.find(Query.query(Criteria.where("patientId").is(patientId)), BundleRecord.class);
    }

    public List<BundleRecord> findAllBundles() { return template.findAll(BundleRecord.class); }

    public void saveBundles(List<BundleRecord> records) {
        if (!records.isEmpty()) template.insertAll(records);
    }

    public long countBundles() {
        return template.count(new Query(), BundleRecord.class);
    }

    public void deleteBundlesByPatient(String patientId) {
        template.remove(Query.query(Criteria.where("patientId").is(patientId)), BundleRecord.class);
    }

    // ---- outcome ----

    public List<OutcomeRecord> findOutcomesByPatient(String patientId) {
        return template.find(Query.query(Criteria.where("patientId").is(patientId)), OutcomeRecord.class);
    }

    public List<OutcomeRecord> findAllOutcomes() { return template.findAll(OutcomeRecord.class); }

    public void saveOutcomes(List<OutcomeRecord> records) {
        if (!records.isEmpty()) template.insertAll(records);
    }

    public void deleteOutcomesByPatient(String patientId) {
        template.remove(Query.query(Criteria.where("patientId").is(patientId)), OutcomeRecord.class);
    }

    public long countOutcomes() {
        return template.count(new Query(), OutcomeRecord.class);
    }
}
