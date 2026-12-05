package com.jarvis.memory.pipeline;

import com.jarvis.common.memory.ConversationMessage;
import com.jarvis.common.memory.MessageRole;
import com.jarvis.knowledge.retrieval.RetrievalDocument;
import com.jarvis.knowledge.retrieval.RetrievalResult;
import com.jarvis.knowledge.vault.read.WorkflowCandidate;
import com.jarvis.knowledge.vault.read.WorkflowRouter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Preloads the one workflow the message is about (e.g. workflows/Spotify.md for "odpal coś na spotify") into the
 * knowledge context, so the model knows its tools and procedure from the first turn instead of spending turns
 * searching for files. Everything else in the Knowledge Workspace stays model-driven through the knowledge tool.
 */
@Service
@Order(60)
public class KnowledgeRetrievalStage implements PipelineStage {
    @Autowired(required=false) private com.jarvis.common.auth.UserAccessPolicy access;

    private static final Logger LOGGER = LoggerFactory.getLogger(KnowledgeRetrievalStage.class);
    /** Follow-ups this short ("next", "co to za piosenka?") are read together with the previous user turns. */
    private static final int SHORT_FOLLOW_UP_WORDS = 4;
    private static final int PREVIOUS_TURNS = 2;
    /** A short follow-up that names nothing itself ("wznów", "zatrzymaj") stays on the workflow routed this recently. */
    private static final java.time.Duration TOPIC_MEMORY = java.time.Duration.ofMinutes(10);

    private record Routed(WorkflowCandidate workflow, java.time.Instant at) {
    }

    private final java.util.Map<String, Routed> lastRouted = new java.util.concurrent.ConcurrentHashMap<>();

    private final WorkflowRouter router;

    public KnowledgeRetrievalStage() {
        this((WorkflowRouter) null);
    }

    @Autowired
    public KnowledgeRetrievalStage(ObjectProvider<WorkflowRouter> router) {
        this(router.getIfAvailable());
    }

    KnowledgeRetrievalStage(WorkflowRouter router) {
        this.router = router;
    }

    @Override
    public String name() {
        return "KnowledgeRetrievalStage";
    }

    @Override
    public PipelineContext execute(PipelineContext context) {
        String message = context.request().message() == null ? "" : context.request().message().trim();
        if(access!=null&&!access.permits(com.jarvis.common.auth.CurrentUserContext.requiredUserId(),"knowledge.shared"))return context.withRetrievalResult(new RetrievalResult(message,0,0,List.of()));
        if (router == null || message.isBlank()) {
            return context.withRetrievalResult(new RetrievalResult(message, 0, 0, List.of()));
        }
        long started = System.nanoTime();
        boolean continuation = isContinuation(message);
        String query = continuation ? routingQuery(message, context.conversation()) : message;
        // Only the message itself makes a direct match. A match that needed the previous turns is the conversation's
        // topic: "teraz git :D" after music talk is chat, and the model must stay free to just answer it.
        Optional<WorkflowCandidate> workflow = router.route(message);
        String reason = workflow.isPresent() ? "matched" : "none";
        if (workflow.isEmpty() && !query.equals(message)) {
            workflow = router.route(query);
            if (workflow.isPresent()) reason = "topic";
        }
        String conversation = com.jarvis.common.auth.CurrentUserContext.requiredUserId()+"/"+(context.conversationId() == null ? "" : context.conversationId());
        if (workflow.isPresent()) {
            lastRouted.put(conversation, new Routed(workflow.get(), java.time.Instant.now()));
        } else if (continuation && lastRouted.get(conversation) instanceof Routed last
                && last.at().isAfter(java.time.Instant.now().minus(TOPIC_MEMORY))) {
            workflow = Optional.of(last.workflow());
            reason = "topic";
            lastRouted.put(conversation, new Routed(last.workflow(), java.time.Instant.now()));
        }
        if (workflow.isEmpty()) lastRouted.remove(conversation);
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        LOGGER.info("[KNOWLEDGE_PRELOAD] requestId={} query=\"{}\" workflow={} reason={} elapsedMs={}", context.requestId(), query,
                workflow.map(WorkflowCandidate::path).orElse("-"), reason, elapsedMs);
        List<RetrievalDocument> documents = workflow.map(candidate -> List.of(new RetrievalDocument(
                documentId(candidate), candidate.title(), "workflow", candidate.path(), 1, ""))).orElse(List.of());
        // "topic" means the message itself named nothing: later stages keep the model's own routing decision.
        return context.withRetrievalResult(new RetrievalResult(query, elapsedMs, documents.size(), documents))
                .withMetadata("workflowRouting", reason);
    }

    private static boolean isContinuation(String message) {
        String text=java.text.Normalizer.normalize(message.toLowerCase(java.util.Locale.ROOT),java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}","").replace('ł','l').replaceAll("[^a-z0-9 ]"," ").strip().replaceAll("\\s+"," ");
        return text.matches("(?:dalej|kontynuuj|kontynuuj prosze|next|wznow|zatrzymaj|pauza|ponow|jeszcze raz|tak|nie)")
                || text.matches("(?:otworz|pokaz|sprawdz|przeczytaj|rozpakuj|wypakuj|zapisz|usun|przenies) (?:to|go|je|ten|tego|ta|te)(?: .*)?" );
    }

    private static String routingQuery(String message, List<ConversationMessage> conversation) {
        if (message.split("\\s+").length > SHORT_FOLLOW_UP_WORDS || conversation == null) return message;
        List<String> previous = new ArrayList<>();
        for (int i = conversation.size() - 1; i >= 0 && previous.size() < PREVIOUS_TURNS; i--) {
            ConversationMessage turn = conversation.get(i);
            if (turn.role() == MessageRole.USER && turn.content() != null && !turn.content().isBlank()
                    && !turn.content().strip().equals(message)) previous.add(0, turn.content().strip());
        }
        previous.add(message);
        return String.join(" ", previous);
    }

    private static UUID documentId(WorkflowCandidate candidate) {
        try {
            return UUID.fromString(candidate.documentId());
        } catch (IllegalArgumentException notUuid) {
            return UUID.nameUUIDFromBytes(candidate.path().getBytes(StandardCharsets.UTF_8));
        }
    }
}
