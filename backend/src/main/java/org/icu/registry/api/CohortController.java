package org.icu.registry.api;

import org.icu.registry.domain.CohortPatient;
import org.icu.registry.repository.CohortRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;

@RestController
@RequestMapping("/api/cohort")
@CrossOrigin
public class CohortController {

    @Autowired
    private CohortRepository repo;

    @GetMapping
    public Map<String, Object> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String source,
            @RequestParam(required = false) List<String> departments,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        if (page < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "page 必须 >= 0");
        }
        // Mongo 正则不接受 \0，否则 Pattern/Mongo 抛异常 → 500
        if (keyword != null && keyword.indexOf('\0') >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "keyword 不能包含空字符");
        }
        // PageRequest.of 对 size<=0 抛 IAE → 否则变成 500
        int pageSize = Math.min(Math.max(size, 1), 10000);
        // 过滤空白科室：[""] 会让 in 过滤误伤成 0 条
        List<String> deptFilter = null;
        if (departments != null) {
            deptFilter = departments.stream()
                    .filter(d -> d != null && !d.isBlank())
                    .map(String::trim)
                    .distinct()
                    .collect(java.util.stream.Collectors.toList());
            if (deptFilter.isEmpty()) deptFilter = null;
        }
        // enrolledAt 大量并列（仅 ~2 个取值），必须用 _id 做稳定排序，否则跨页重复/漏项
        Sort sort = Sort.by(Sort.Direction.DESC, "enrolledAt").and(Sort.by(Sort.Direction.ASC, "_id"));
        Page<CohortPatient> p = repo.search(keyword, source, deptFilter,
                PageRequest.of(page, pageSize, sort));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", p.getTotalElements());
        out.put("page", page);
        out.put("size", pageSize);
        out.put("items", p.getContent());
        return out;
    }

    @GetMapping("/departments")
    public List<String> departments() { return repo.findDepartments(); }

    @GetMapping("/{id}")
    public CohortPatient detail(@PathVariable String id) {
        if (!org.bson.types.ObjectId.isValid(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "not found: " + id);
        }
        return repo.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "not found: " + id));
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("total", repo.count());
        out.put("icd", repo.countBySource("icd"));
        out.put("diagnosisLabel", repo.countBySource("diagnosis_label"));
        return out;
    }
}
