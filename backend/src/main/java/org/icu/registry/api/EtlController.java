package org.icu.registry.api;

import org.icu.registry.etl.EtlService;
import org.icu.registry.repository.CohortRepository;
import org.icu.registry.repository.RegistryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/etl")
@CrossOrigin
public class EtlController {

    private static final Logger log = LoggerFactory.getLogger(EtlController.class);

    @Autowired private EtlService etl;
    @Autowired private CohortRepository cohortRepo;
    @Autowired private RegistryRepository registryRepo;
    @Autowired private ExportStorageService exportStorage;

    @PostMapping("/cohort")
    public Map<String, Object> buildCohort() {
        Map<String, Object> out = etl.buildCohort();
        invalidateDerivedExports();
        return out;
    }

    @PostMapping("/details")
    public Map<String, Object> extractDetails() {
        Map<String, Object> out = etl.extractDetails();
        invalidateDerivedExports();
        return out;
    }

    @PostMapping("/run")
    public Map<String, Object> runAll() {
        long startedAt = System.currentTimeMillis();
        log.info("ETL run request accepted");
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            out.put("cohort", etl.buildCohort());
            out.put("details", etl.extractDetails());
            invalidateDerivedExports();
            log.info("ETL run request completed in {}s", (System.currentTimeMillis() - startedAt) / 1000);
            return out;
        } catch (RuntimeException e) {
            log.error("ETL run request failed after {}s", (System.currentTimeMillis() - startedAt) / 1000, e);
            throw e;
        }
    }

    /** ETL 后派生 CSV/ZIP 必须失效，否则 stats 与导出不一致 */
    private void invalidateDerivedExports() {
        try {
            exportStorage.invalidate(ExportStorageService.KEY_LABITEMS);
            exportStorage.invalidate("labs.csv");
            exportStorage.invalidate("abx.csv");
            exportStorage.invalidate(ExportStorageService.KEY_COVERAGE);
            exportStorage.invalidate(ExportStorageService.KEY_MIMIC_ZIP);
            // table_* 与 README 快照
            exportStorage.invalidatePrefixed("table_");
            exportStorage.invalidate("table_README.txt");
        } catch (Exception e) {
            log.warn("invalidate exports after etl failed: {}", e.getMessage());
        }
    }

    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("cohort", cohortRepo.count());
        out.put("episodes", registryRepo.countEpisodes());
        out.put("shock", registryRepo.countShock());
        out.put("labs", registryRepo.countLabs());
        out.put("abx", registryRepo.countAbx());
        out.put("bundles", registryRepo.countBundles());
        out.put("outcomes", registryRepo.countOutcomes());
        return out;
    }
}
