package com.jarvis.api.companion;
import com.fasterxml.jackson.databind.*;
import com.jarvis.api.service.ChatService;
import com.jarvis.common.dto.ChatResponse;
import com.jarvis.common.auth.CurrentUserContext;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class CompanionSocketTest {
    @Test void handshakeSnapshotReplayRestartAndMalformedCommands() throws Exception {
        ChatService chat=mock(ChatService.class);when(chat.chat(any())).thenReturn(new ChatResponse("done"));
        ObjectMapper mapper=new ObjectMapper().findAndRegisterModules();
        try(var tasks=new CompanionTasks(chat,1)){
            CompanionSocket socket=new CompanionSocket(tasks,mapper);
            try{
                WebSocketSession session=mock(WebSocketSession.class);when(session.getId()).thenReturn("s");when(session.isOpen()).thenReturn(true);when(session.getAttributes()).thenReturn(Map.of("jarvis.userId","alice"));
                var frames=new java.util.concurrent.CopyOnWriteArrayList<JsonNode>();doAnswer(i->{frames.add(mapper.readTree(((TextMessage)i.getArgument(0)).getPayload()));return null;}).when(session).sendMessage(any());
                socket.afterConnectionEstablished(session);assertEquals("system.connected",frames.getFirst().path("type").asText());assertEquals(CompanionTasks.version(),frames.getFirst().path("protocolVersion").asText());assertEquals(tasks.serverInstanceId(),frames.getFirst().path("payload").path("serverInstanceId").asText());
                socket.handleTextMessage(session,new TextMessage("{\"type\":\"state.sync\"}"));assertEquals("system.snapshot",frames.getLast().path("type").asText());
                socket.handleTextMessage(session,new TextMessage("{\"type\":\"events.resume\",\"afterSequence\":0,\"serverInstanceId\":\"old-server\"}"));assertEquals("system.reset_required",frames.getLast().path("type").asText());
                socket.handleTextMessage(session,new TextMessage("null"));assertEquals("system.error",frames.getLast().path("type").asText());
                socket.handleTextMessage(session,new TextMessage("{"));assertEquals("system.error",frames.getLast().path("type").asText());
                var task=tasks.submit("alice",new CompanionTasks.Request("hi","TASK",50,5,1));
                socket.handleTextMessage(session,new TextMessage("{\"type\":\"events.resume\",\"afterSequence\":0}"));
                assertTrue(frames.stream().anyMatch(f->f.path("type").asText().equals("task.created")&&f.path("taskId").asText().equals(task.taskId())));
                assertEquals("system.resumed",frames.getLast().path("type").asText());
            }finally{socket.close();}
        }
    }
    @Test void reconnectDuringGroupWorkReplaysOneFinalAnswerAfterOneWorkerCancellation()throws Exception{
        var chat=mock(ChatService.class);var entered=new java.util.concurrent.CountDownLatch(2);var release=new java.util.concurrent.CountDownLatch(1);
        when(chat.chat(any())).thenAnswer(i->{entered.countDown();release.await();return new ChatResponse("Verified available outcome");});
        var mapper=new ObjectMapper().findAndRegisterModules();var store=new com.jarvis.common.companion.InMemoryCompanionStore();
        try(var tasks=new CompanionTasks(chat,2)){
            tasks.configureHistory(store,mapper,new com.jarvis.tools.taskplan.DynamicPlanService(store,mapper),30);
            var delivery=mock(TaskResultDelivery.class);when(delivery.deliver(anyString(),anyString(),anyString(),anyString(),any())).thenReturn(TaskResultDelivery.Status.DELIVERED);
            when(delivery.synthesize(anyString(),anyString(),anyString(),any())).thenReturn("Available result; other part cancelled.");org.springframework.test.util.ReflectionTestUtils.setField(tasks,"resultDelivery",delivery);
            var root=tasks.submitOrchestration("alice","conversation","original-request","Two goals",List.of(new com.jarvis.common.companion.AutonomousOrchestration.Agent("a","One","first",List.of(),List.of()),new com.jarvis.common.companion.AutonomousOrchestration.Agent("b","Two","second",List.of(),List.of())),Set.of());
            assertTrue(entered.await(2,java.util.concurrent.TimeUnit.SECONDS));
            var socket=new CompanionSocket(tasks,mapper);try{
                var before=new java.util.concurrent.CopyOnWriteArrayList<JsonNode>();var first=session("first",mapper,before);socket.afterConnectionEstablished(first);socket.handleTextMessage(first,new TextMessage("{\"type\":\"state.sync\"}"));
                long cursor=before.getLast().path("payload").path("latestSequence").asLong();socket.afterConnectionClosed(first,CloseStatus.NORMAL);
                var after=new java.util.concurrent.CopyOnWriteArrayList<JsonNode>();var second=session("second",mapper,after);socket.afterConnectionEstablished(second);
                socket.handleTextMessage(second,new TextMessage(mapper.writeValueAsString(Map.of("type","events.resume","afterSequence",cursor,"serverInstanceId",tasks.serverInstanceId()))));
                String child=tasks.list("alice").stream().filter(t->!t.taskId().equals(root.taskId())).findFirst().orElseThrow().taskId();tasks.cancel("alice",child);release.countDown();
                long end=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(5);while(tasks.get("alice",root.taskId()).state().equals("RUNNING")&&System.nanoTime()<end)Thread.sleep(10);
                assertEquals("PARTIALLY_COMPLETED",tasks.get("alice",root.taskId()).state());
                socket.handleTextMessage(second,new TextMessage(mapper.writeValueAsString(Map.of("type","events.resume","afterSequence",cursor))));
                var finals=after.stream().filter(f->f.path("type").asText().equals("assistant.message.created")).toList();assertFalse(finals.isEmpty());
                assertEquals(1,finals.stream().map(f->f.path("payload").path("messageId").asText()).distinct().count());
                assertTrue(finals.stream().allMatch(f->f.path("payload").path("conversationId").asText().equals("conversation")));
                verify(delivery,times(1)).synthesize(anyString(),anyString(),contains("CANCELLED"),any());
            }finally{socket.close();}
        }finally{release.countDown();}
    }
    private WebSocketSession session(String id,ObjectMapper mapper,List<JsonNode> frames)throws Exception{
        var session=mock(WebSocketSession.class);when(session.getId()).thenReturn(id);when(session.isOpen()).thenReturn(true);when(session.getAttributes()).thenReturn(Map.of("jarvis.userId","alice"));
        doAnswer(i->{frames.add(mapper.readTree(((TextMessage)i.getArgument(0)).getPayload()));return null;}).when(session).sendMessage(any());return session;
    }
    @Test void rejectsUnauthenticatedSocketAndControllerContext() throws Exception {
        try(var tasks=new CompanionTasks(mock(ChatService.class),1)){
            var socket=new CompanionSocket(tasks,new ObjectMapper());
            try{WebSocketSession session=mock(WebSocketSession.class);when(session.getAttributes()).thenReturn(Map.of());socket.afterConnectionEstablished(session);verify(session).close(CloseStatus.POLICY_VIOLATION);}finally{socket.close();}
            CurrentUserContext.clear();assertThrows(IllegalStateException.class,()->new CompanionController(tasks).list());
        }
    }
}
