package com.jarvis.memory.pipeline;

import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.memory.ConversationMessage;
import com.jarvis.common.memory.MessageRole;
import com.jarvis.knowledge.vault.read.WorkflowCandidate;
import com.jarvis.knowledge.vault.read.WorkflowRouter;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Without a workflow router (LEGACY mode) Core retrieves nothing automatically; with one it preloads only the
 * single workflow the message is about.
 */
class KnowledgeRetrievalStageTest {

    @Test
    void neverRetrievesEvenWhenMessageContainsKnowledgeKeywords() {
        KnowledgeRetrievalStage stage = new KnowledgeRetrievalStage();
        ChatRequest request = new ChatRequest(
                "conversation",
                "Jakie ustalenia mamy zapisane w dokumentacji projektu Nova? Sprawdz plik wiedzy.",
                Instant.now()
        );
        PipelineContext context = PipelineContext.initial("conversation", "request", request, event -> { }, event -> { });

        PipelineContext result = stage.execute(context);

        assertThat(result.retrievalResult()).isNotNull();
        assertThat(result.retrievalResult().documents()).isEmpty();
    }

    @Test
    void preloadsTheRoutedWorkflowAndReadsShortFollowUpsWithThePreviousTurn() {
        List<String> queries = new ArrayList<>();
        WorkflowRouter router = new WorkflowRouter(null) {
            @Override
            public Optional<WorkflowCandidate> route(String query) {
                queries.add(query);
                return query.contains("spotify") ? Optional.of(new WorkflowCandidate("not-a-uuid", "workflows/Spotify.md",
                        "Spotify", "active", "1", "", 900, 1, 0.03, List.of())) : Optional.empty();
            }
        };
        KnowledgeRetrievalStage stage = new KnowledgeRetrievalStage(router);
        PipelineContext context = PipelineContext.initial("conversation", "request",
                        new ChatRequest("conversation", "next", Instant.now()), event -> { }, event -> { })
                .withConversation(List.of(new ConversationMessage(MessageRole.USER, "odpal coś na spotify", Instant.now()),
                        new ConversationMessage(MessageRole.ASSISTANT, "Gra Tygrys.", Instant.now())));

        PipelineContext result = stage.execute(context);

        // The message alone first; the previous turns only give the conversation's topic, never a direct match.
        assertThat(queries).containsExactly("next", "odpal coś na spotify next");
        assertThat(result.metadata()).containsEntry("workflowRouting", "topic");
        assertThat(result.retrievalResult().documents()).singleElement()
                .satisfies(document -> assertThat(document.relativePath()).isEqualTo("workflows/Spotify.md"));
    }

    @Test
    void onlyReferentialFollowUpsKeepTheRecentWorkflow() {
        WorkflowRouter router = new WorkflowRouter(null) {
            @Override
            public Optional<WorkflowCandidate> route(String query) {
                return query.contains("spotify") ? Optional.of(new WorkflowCandidate("id", "workflows/Spotify.md",
                        "Spotify", "active", "1", "", 900, 1, 0.03, List.of())) : Optional.empty();
            }
        };
        KnowledgeRetrievalStage stage = new KnowledgeRetrievalStage(router);

        assertThat(paths(stage.execute(context("odpal coś na spotify")))).containsExactly("workflows/Spotify.md");
        assertThat(paths(stage.execute(context("wznów")))).containsExactly("workflows/Spotify.md");
        assertThat(paths(stage.execute(context("halo?")))).isEmpty();
        assertThat(paths(stage.execute(context("nie no chciałem kici kici wrona")))).isEmpty();
        assertThat(stage.execute(context("nie no chciałem kici kici wrona")).metadata()).containsEntry("workflowRouting", "none");
        assertThat(paths(stage.execute(context("napisz mi proszę maila do szefa o urlopie w przyszłym tygodniu od poniedziałku"))))
                .isEmpty();
    }

    @Test void greetingsAndIdentityQuestionsDoNotInheritARealPreviousWorkflow() {
        WorkflowRouter router=new WorkflowRouter(null) {
            @Override public Optional<WorkflowCandidate> route(String query) {
                return query.contains("folderze")?Optional.of(new WorkflowCandidate("files","workflows/Pliki.md","Pliki","active","1","",1600,1,1,List.of())):Optional.empty();
            }
        };
        var stage=new KnowledgeRetrievalStage(router);
        assertThat(paths(stage.execute(context("co jest w folderze?")))).containsExactly("workflows/Pliki.md");
        for(String text:List.of("yo","kim jesteś?","halo?","otwórz terminal")) {
            var input=context(text).withConversation(List.of(new ConversationMessage(MessageRole.USER,"co jest w folderze?",Instant.now())));
            var result=stage.execute(input);
            assertThat(result.metadata()).as(text).containsEntry("workflowRouting","none");
            assertThat(paths(result)).isEmpty();
        }
    }

    private static PipelineContext context(String message) {
        return PipelineContext.initial("conversation", "request", new ChatRequest("conversation", message, Instant.now()),
                event -> { }, event -> { });
    }

    private static List<String> paths(PipelineContext context) {
        return context.retrievalResult().documents().stream().map(document -> document.relativePath()).toList();
    }

    @Test
    void neverRetrievesForSimpleConversation() {
        KnowledgeRetrievalStage stage = new KnowledgeRetrievalStage();
        ChatRequest request = new ChatRequest("conversation", "Opowiedz krotka bajke o smoku.", Instant.now());
        PipelineContext context = PipelineContext.initial("conversation", "request", request, event -> { }, event -> { });

        PipelineContext result = stage.execute(context);

        assertThat(result.retrievalResult().documents()).isEmpty();
    }
}
