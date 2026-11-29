package com.jarvis.common.companion;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class ResourcePressureTest {
 @Test void unknownMeasurementsCannotSatisfyConfiguredReserves(){
  assertFalse(ResourcePressure.allows(Map.of("status","STALE","availableHostRamBytes",Long.MAX_VALUE),1,0));
  assertFalse(ResourcePressure.allows(null,0,1));
  assertTrue(ResourcePressure.allows(null,0,0));
 }
 @Test void hostReserveTracksMeasuredPhysicalMemory(){
  assertFalse(ResourcePressure.allows(Map.of("status","AVAILABLE","totalHostRamBytes",1000,"availableHostRamBytes",49),0,0));
  assertTrue(ResourcePressure.allows(Map.of("status","AVAILABLE","totalHostRamBytes",1000,"availableHostRamBytes",50),0,0));
 }
 @Test void pressureDefersAdmissionUntilResourcesRecover(){
  assertFalse(ResourcePressure.allows(Map.of("status","AVAILABLE","availableHostRamBytes",99),100,0));
  assertTrue(ResourcePressure.allows(Map.of("status","AVAILABLE","availableHostRamBytes",100,"gpus",List.of(Map.of("freeBytes",20))),100,20));
  assertFalse(ResourcePressure.allows(Map.of("status","AVAILABLE","availableHostRamBytes",100,"gpus",List.of(Map.of("freeBytes",19))),100,20));
 }
}
