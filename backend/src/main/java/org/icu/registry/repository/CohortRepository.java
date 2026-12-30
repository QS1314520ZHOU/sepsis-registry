package org.icu.registry.repository;

import org.icu.registry.domain.CohortPatient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.ArrayList;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Repository
public class CohortRepository {

    @Autowired
    @Qualifier("registryTemplate")
    private MongoTemplate template;

    public List<CohortPatient> findAll() {
        return template.findAll(CohortPatient.class);
    }

    public Page<CohortPatient> search(String keyword, String cohortSource, List<String> departments, Pageable pageable) {
        List<Criteria> filters = new ArrayList<>();
        if (keyword != null && !keyword.isBlank()) {
            // Mongo 正则拒绝 \0；控制器已拦，这里再兜底
            String safe = keyword.replace("\0", "");
            if (!safe.isBlank()) {
                Pattern p = Pattern.compile(Pattern.quote(safe), Pattern.CASE_INSENSITIVE);
                filters.add(new Criteria().orOperator(
                        Criteria.where("name").regex(p),
                        Criteria.where("mrn").regex(p),
                        Criteria.where("hisPid").regex(p),
                        Criteria.where("bed").regex(p)));
            }
        }
        if (cohortSource != null && !cohortSource.isBlank()) {
            filters.add(Criteria.where("cohortSource").is(cohortSource));
        }
        if (departments != null && !departments.isEmpty()) {
            List<String> depts = departments.stream()
                    .filter(d -> d != null && !d.isBlank())
                    .map(String::trim)
                    .distinct()
                    .collect(Collectors.toList());
            if (!depts.isEmpty()) filters.add(Criteria.where("dept").in(depts));
        }
        Criteria c = filters.isEmpty() ? new Criteria() : new Criteria().andOperator(filters.toArray(new Criteria[0]));
        Query q = new Query(c);
        long total = template.count(q, CohortPatient.class);
        q.with(pageable);
        List<CohortPatient> list = template.find(q, CohortPatient.class);
        return new org.springframework.data.domain.PageImpl<>(list, pageable, total);
    }

    public List<String> findDepartments() {
        return template.query(CohortPatient.class).distinct("dept").as(String.class)
                .all().stream().filter(d -> d != null && !d.isBlank()).sorted().collect(Collectors.toList());
    }

    public Optional<CohortPatient> findById(String id) {
        return Optional.ofNullable(template.findById(id, CohortPatient.class));
    }

    public Optional<CohortPatient> findByPatientId(String patientId) {
        return Optional.ofNullable(template.findOne(
                Query.query(Criteria.where("patientId").is(patientId)), CohortPatient.class));
    }

    public CohortPatient save(CohortPatient p) {
        return template.save(p);
    }

    public long count() {
        return template.count(new Query(), CohortPatient.class);
    }

    public long countBySource(String source) {
        return template.count(Query.query(Criteria.where("cohortSource").is(source)), CohortPatient.class);
    }

    public void upsertByPatientId(CohortPatient p) {
        CohortPatient existing = template.findOne(
                Query.query(Criteria.where("patientId").is(p.getPatientId())), CohortPatient.class);
        if (existing != null) {
            p.setId(existing.getId());
        }
        template.save(p);
    }

    public void deleteAll() {
        template.remove(new Query(), CohortPatient.class);
    }
}
