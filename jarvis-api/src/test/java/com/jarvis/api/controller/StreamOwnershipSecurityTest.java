package com.jarvis.api.controller;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.dto.ChatRequest;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class StreamOwnershipSecurityTest {
    @Test void anotherUserCannotStealOrConsumeAStreamHandoff(){
        var store=new PendingChatStreamStore();
        try{CurrentUserContext.set("alice");String token=store.store(new ChatRequest("c","private"));CurrentUserContext.set("bob");assertThat(store.consume(token)).isEmpty();CurrentUserContext.set("alice");assertThat(store.consume(token)).get().extracting(PendingChatStreamStore.PendingChatRequest::userId).isEqualTo("alice");assertThat(store.consume(token)).isEmpty();}finally{CurrentUserContext.clear();}
    }
}
