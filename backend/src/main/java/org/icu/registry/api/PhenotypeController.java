package org.icu.registry.api;

import org.icu.registry.etl.KMeansPhenotypeService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

@RestController
@RequestMapping("/api/phenotypes")
@CrossOrigin
public class PhenotypeController {
    private static final Logger log = LoggerFactory.getLogger(PhenotypeController.class);

    @Autowired private KMeansPhenotypeService phenotypes;
    @Autowired private ExportStorageService exportStorage;

    @GetMapping("/latest")
    public Map<String, Object> latest(@RequestParam(defaultValue = "false") boolean withFeatures) {
        return phenotypes.latest(withFeatures);
    }

    @PostMapping("/run")
    public Map<String, Object> run(@RequestParam(defaultValue = "2") int k) {
        if (k < 2 || k > 6) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "K 必须在 2 到 6 之间");
        }
        try {
            Map<String, Object> result = phenotypes.run(k);
            try {
                exportStorage.invalidate(ExportStorageService.KEY_PHENOTYPE);
            } catch (Exception e) {
                log.warn("invalidate phenotype csv failed: {}", e.getMessage());
            }
            return result;
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    @PostMapping("/score")
    public Map<String, Object> score(@RequestBody Map<String, String> request) {
        return phenotypes.score(request.get("patientId"), request.get("runId"));
    }
}
