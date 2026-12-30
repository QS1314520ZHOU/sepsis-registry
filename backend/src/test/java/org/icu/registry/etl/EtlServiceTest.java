package org.icu.registry.etl;

import org.bson.Document;
import org.icu.registry.domain.AbxRecord;
import org.icu.registry.domain.CohortPatient;
import org.icu.registry.domain.LabPoint;
import org.icu.registry.repository.CohortRepository;
import org.icu.registry.repository.RegistryRepository;
import org.icu.registry.service.AntibioticMatcher;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class EtlServiceTest {

    private static final String PATIENT_ID = "65a100000000000000000001";
    private static final String HIS_PID = "HIS-10001";

    @Mock private MongoTemplate smartcare;
    @Mock private MongoTemplate datacenter;
    @Mock private MongoTemplate registry;
    @Mock private CohortRepository cohortRepo;
    @Mock private RegistryRepository registryRepo;
    @Mock private AntibioticMatcher abxMatcher;

    @InjectMocks private EtlService etlService;

    @Test
    void extractDetailsPersistsMatchingLabAndAntibioticRecords() {
        Instant admission = Instant.parse("2024-01-10T08:00:00Z");
        CohortPatient patient = new CohortPatient();
        patient.setPatientId(PATIENT_ID);
        patient.setHisPid(HIS_PID);
        patient.setMrn("TEST-MRN");
        patient.setIcuAdmissionTime(admission);
        patient.setCohortSource("icd");
        when(cohortRepo.findAll()).thenReturn(List.of(patient));
        when(registryRepo.findEpisodesByPatient(PATIENT_ID)).thenReturn(Collections.emptyList());
        when(smartcare.count(any(Query.class), eq("diseaseDiagnosis"))).thenReturn(0L);

        Document lactate = new Document("_id", "lab-1")
                .append("hisPid", HIS_PID)
                .append("itemCode", "LAC")
                .append("itemName", "乳酸")
                .append("result", "2.5")
                .append("unit", "mmol/L")
                .append("authTime", Date.from(admission.plusSeconds(3600)));
        when(datacenter.findOne(any(Query.class), eq(Document.class), eq("VI_ICU_ZYYZ")))
                .thenReturn(null);
        when(datacenter.find(any(Query.class), eq(Document.class), anyString())).thenAnswer(invocation ->
                "VI_ICU_EXAM_ITEM_20261116".equals(invocation.getArgument(2))
                        ? List.of(lactate) : Collections.emptyList());

        Document drug = new Document("_id", "drug-1")
                .append("pid", PATIENT_ID)
                .append("startTime", Date.from(admission.plusSeconds(7200)))
                .append("status", "finished")
                .append("drugList", List.of(new Document("name", "美罗培南")
                        .append("code", "ABX-1").append("dose", 1.0).append("unit", "g")));
        when(smartcare.find(any(Query.class), eq(Document.class), anyString())).thenAnswer(invocation -> {
            String collection = invocation.getArgument(2);
            if ("configDrug".equals(collection)) {
                return List.of(new Document("classification", "抗生素").append("code", "ABX-1"));
            }
            if ("drugExe".equals(collection)) return List.of(drug);
            return Collections.emptyList();
        });
        when(abxMatcher.matchMethod(eq("美罗培南"), eq("ABX-1"), anySet())).thenReturn("dictionary");
        when(abxMatcher.isSpecialGrade("美罗培南")).thenReturn(true);

        Map<String, Object> result = etlService.extractDetails();

        assertEquals(1, result.get("patients"));
        assertEquals(1, result.get("episodes"));
        assertEquals(1, result.get("labPatients"));
        assertEquals(1, result.get("abxPatients"));
        assertEquals(1, result.get("outcomes"));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<LabPoint>> labCaptor = ArgumentCaptor.forClass(List.class);
        verify(registryRepo).saveLabs(labCaptor.capture());
        assertEquals(1, labCaptor.getValue().size());
        assertEquals(PATIENT_ID, labCaptor.getValue().get(0).getPatientId());
        assertEquals("LAC", labCaptor.getValue().get(0).getItemCode());
        assertEquals(2.5, labCaptor.getValue().get(0).getValue());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<AbxRecord>> abxCaptor = ArgumentCaptor.forClass(List.class);
        verify(registryRepo).saveAbx(abxCaptor.capture());
        assertEquals(1, abxCaptor.getValue().size());
        assertEquals(PATIENT_ID, abxCaptor.getValue().get(0).getPatientId());
        assertEquals("美罗培南", abxCaptor.getValue().get(0).getDrugName());
        assertNotNull(abxCaptor.getValue().get(0).getStartTime());
    }
}
