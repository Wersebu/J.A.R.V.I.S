package com.jarvis.common.ai;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class AdmissionResponseGuardTest {
    @Test void anAdmittedAcknowledgmentCannotDenyTheAcceptedCapabilitiesOrExposeToolLabels(){
        assertFalse(AdmissionResponseGuard.consistent("Nie mam dostępu do Gmaila, kursów ani pogody."));
        assertFalse(AdmissionResponseGuard.consistent("I cannot access your mail."));
        assertFalse(AdmissionResponseGuard.consistent("Task accepted: gmail__search"));
        assertTrue(AdmissionResponseGuard.consistent("Jasne, sprawdzam to dla Ciebie. Wrócę z wynikami."));
    }
}
