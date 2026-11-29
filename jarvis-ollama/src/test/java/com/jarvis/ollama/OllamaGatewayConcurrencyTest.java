package com.jarvis.ollama;
import com.jarvis.common.ai.AIJobType;
import com.jarvis.common.event.CognitiveEventBus;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class OllamaGatewayConcurrencyTest {
    @Test void conversationOutranksQueuedBackgroundEvenWithLowerProfilePriority() throws Exception {
        var gateway=new OllamaRequestCoordinator(true,mock(CognitiveEventBus.class),1,0,8,0,2000);
        var occupied=gateway.acquire(AIJobType.CHAT,"occupied");var order=new java.util.concurrent.CopyOnWriteArrayList<String>();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var background=pool.submit(()->{try(var settings=com.jarvis.common.ai.InferenceSettingsContext.open(new com.jarvis.common.ai.InferenceSettingsContext.Settings("worker",0,true,Long.MAX_VALUE));var permit=gateway.acquire(AIJobType.BACKGROUND,"worker")){order.add("worker");}});
            var foreground=pool.submit(()->{try(var settings=com.jarvis.common.ai.InferenceSettingsContext.open(new com.jarvis.common.ai.InferenceSettingsContext.Settings("conversation",100,false,Long.MAX_VALUE));var permit=gateway.acquire(AIJobType.CHAT,"conversation")){order.add("conversation");}});
            long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(1);while((Integer)gateway.snapshot().get("waitingRequests")<2&&System.nanoTime()<end)Thread.sleep(2);
            occupied.close();foreground.get(2,java.util.concurrent.TimeUnit.SECONDS);background.get(2,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(java.util.List.of("conversation","worker"),order);
        }finally{occupied.close();}
    }

    @Test void twoRequestsHoldPermitsConcurrentlyAndReservationProtectsConversation() throws Exception {
        var gateway=new OllamaRequestCoordinator(true,mock(CognitiveEventBus.class),2,1,8,0,100);
        try(var background=gateway.acquire(AIJobType.BACKGROUND,"one")) {
            try(var voice=gateway.acquire(AIJobType.CHAT,"two")) {assertEquals(2,gateway.snapshot().get("activeInferenceRequests"));}
            assertThrows(OllamaException.class,()->gateway.acquire(AIJobType.BACKGROUND,"reserved"));
        }
        assertEquals(0,gateway.snapshot().get("activeInferenceRequests"));
    }
    @Test void threeAndDoubleCloseAreSafe() {
        var gateway=new OllamaRequestCoordinator(true,mock(CognitiveEventBus.class),3,0,8,0,100);
        var a=gateway.acquire(AIJobType.BACKGROUND,"a");var b=gateway.acquire(AIJobType.BACKGROUND,"b");var c=gateway.acquire(AIJobType.BACKGROUND,"c");
        assertEquals(3,gateway.snapshot().get("activeInferenceRequests"));a.close();a.close();assertEquals(2,gateway.snapshot().get("activeInferenceRequests"));b.close();c.close();
    }
    @Test void heapPressureAndInvalidConfigurationFailClosed(){
        assertThrows(IllegalArgumentException.class,()->new OllamaRequestCoordinator(true,mock(CognitiveEventBus.class),2,2,8,0,100));
        var gateway=new OllamaRequestCoordinator(true,mock(CognitiveEventBus.class),2,1,8,Long.MAX_VALUE,25);
        assertThrows(OllamaException.class,()->gateway.acquire(AIJobType.BACKGROUND,"pressure"));
        assertEquals(0,gateway.snapshot().get("waitingRequests"));
    }
    @Test void measuredMemoryPressureQueuesAndRecoveryAdmitsWithoutTaskDeadline() throws Exception {
        var gateway=new OllamaRequestCoordinator(true,mock(CognitiveEventBus.class),1,0,0,0,0);
        var sample=new java.util.concurrent.atomic.AtomicReference<java.util.Map<String,Object>>(
            java.util.Map.of("status","AVAILABLE","availableHostRamBytes",99));
        org.springframework.test.util.ReflectionTestUtils.setField(gateway,"resourceTelemetry",
            (com.jarvis.common.companion.ResourceTelemetry)sample::get);
        org.springframework.test.util.ReflectionTestUtils.setField(gateway,"minimumFreeRamBytes",100L);
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var pending=pool.submit(()->{try(var permit=gateway.acquire(AIJobType.CHAT,"queued")){return true;}});
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(2);
            while(((Integer)gateway.snapshot().get("waitingRequests"))!=1 && System.nanoTime()<deadline)Thread.sleep(2);
            assertFalse(pending.isDone());
            assertEquals(0,gateway.snapshot().get("activeInferenceRequests"));
            sample.set(java.util.Map.of("status","AVAILABLE","availableHostRamBytes",100));
            assertTrue(pending.get(2,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0,gateway.snapshot().get("activeInferenceRequests"));
        }finally{pool.shutdownNow();}
    }

    @Test void fullBackgroundWaitQueueCannotBlockFreeReservedInteractiveSlot() throws Exception {
        var gateway=new OllamaRequestCoordinator(true,mock(CognitiveEventBus.class),2,1,1,0,2000);
        var active=gateway.acquire(AIJobType.BACKGROUND,"active");
        var pool=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var queued=pool.submit(()->{try(var ignored=gateway.acquire(AIJobType.BACKGROUND,"waiting")){return true;}});
            long deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(1);
            while(((Integer)gateway.snapshot().get("waitingRequests"))!=1 && System.nanoTime()<deadline)Thread.sleep(2);
            assertEquals(1,gateway.snapshot().get("waitingRequests"));
            try(var voice=gateway.acquire(AIJobType.CHAT,"reserved")){assertEquals(2,gateway.snapshot().get("activeInferenceRequests"));}
            active.close();assertTrue(queued.get(1,java.util.concurrent.TimeUnit.SECONDS));
        }finally{active.close();pool.shutdownNow();}
    }

}
