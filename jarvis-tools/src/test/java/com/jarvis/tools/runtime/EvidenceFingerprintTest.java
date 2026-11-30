package com.jarvis.tools.runtime;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class EvidenceFingerprintTest {
    @Test void executionReceiptsAndFetchTimesDoNotCreateEvidenceProgress(){
        org.junit.jupiter.api.Assertions.assertEquals(EvidenceFingerprint.of(java.util.Map.of("value",42,"executionEvidenceRef","a","retrievedAt","2026-11-30T12:00:00Z")),EvidenceFingerprint.of(java.util.Map.of("value",42,"executionEvidenceRef","b","retrievedAt","2026-11-30T12:01:00Z")));
    }
 @Test void changingQueryAndFetchMetadataCannotInventProgress(){
  assertEquals(EvidenceFingerprint.of(Map.of("query","a","requestId","1","timestamp",100,"results",List.of("same fact"))),
      EvidenceFingerprint.of(Map.of("query","b","requestId","2","timestamp",200,"results",List.of("same fact"))));
 }
 @Test void differentDocumentsAndMeasurementsAreRealEvidence(){
  assertNotEquals(EvidenceFingerprint.of(Map.of("content","first")),EvidenceFingerprint.of(Map.of("content","second")));
  assertNotEquals(EvidenceFingerprint.of(Map.of("value",12)),EvidenceFingerprint.of(Map.of("value",13)));
 }
}
