package org.icu.registry.api;

import org.icu.registry.domain.*;
import org.icu.registry.repository.CohortRepository;
import org.icu.registry.repository.RegistryRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/patients")
@CrossOrigin
public class PatientController {

    @Autowired private CohortRepository cohortRepo;
    @Autowired private RegistryRepository registryRepo;

    @GetMapping("/{patientId}/labs")
    public List<LabPoint> labs(@PathVariable String patientId,
                               @RequestParam(required = false) String itemCode) {
        return itemCode == null || itemCode.isBlank()
                ? registryRepo.findLabsByPatient(patientId)
                : registryRepo.findLabs(patientId, itemCode);
    }

    @GetMapping("/{patientId}/abx")
    public List<AbxRecord> abx(@PathVariable String patientId) {
        return registryRepo.findAbxByPatient(patientId);
    }

    @GetMapping("/{patientId}/bundle")
    public List<BundleRecord> bundle(@PathVariable String patientId) {
        return registryRepo.findBundlesByPatient(patientId);
    }

    @GetMapping("/{patientId}/episodes")
    public List<SepsisEpisode> episodes(@PathVariable String patientId) {
        return registryRepo.findEpisodesByPatient(patientId);
    }

    @GetMapping("/{patientId}/outcome")
    public List<OutcomeRecord> outcome(@PathVariable String patientId) {
        return registryRepo.findOutcomesByPatient(patientId);
    }

    /** 患者详情聚合：列表接口按需加载，汇总只取计数与轻量字段 */
    @GetMapping("/{patientId}/summary")
    public Map<String, Object> summary(@PathVariable String patientId) {
        Map<String, Object> out = new LinkedHashMap<>();
        CohortPatient p = cohortRepo.findByPatientId(patientId).orElse(null);
        out.put("patient", p);
        out.put("episodes", registryRepo.findEpisodesByPatient(patientId));
        out.put("abxCount", registryRepo.countAbxByPatient(patientId));
        out.put("labCount", registryRepo.countLabsByPatient(patientId));
        out.put("bundles", registryRepo.findBundlesByPatient(patientId));
        out.put("outcomes", registryRepo.findOutcomesByPatient(patientId));
        return out;
    }
}
