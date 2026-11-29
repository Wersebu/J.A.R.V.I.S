package com.jarvis.common.prompt;

import com.jarvis.common.context.KnowledgeContext;
import com.jarvis.common.dto.ChatRequest;
import com.jarvis.common.memory.CognitiveMemoryContext;

/**
 * Composes prompts sent to AI providers.
 */
public interface PromptBuilder {
    default java.util.List<com.jarvis.common.ai.ModelMessage> buildConversationMessages(ChatRequest request,KnowledgeContext knowledge,CognitiveMemoryContext memory,PromptContext sources){
        return java.util.List.of(com.jarvis.common.ai.ModelMessage.system(buildConversationPrompt(request,knowledge,memory,sources)));
    }
    default String buildConversationPrompt(ChatRequest request,KnowledgeContext knowledge,CognitiveMemoryContext memory,PromptContext sources){return buildRoutingPrompt(request,knowledge,memory,sources);}
    /** Identity, settings and grounded data for native messages; current turn/history travel separately. */
    default String buildRoutingPrompt(ChatRequest request,KnowledgeContext knowledge,CognitiveMemoryContext memory,PromptContext sources){return buildPrompt(request,knowledge,memory,sources);}

    /**
     * Builds a provider prompt from a user chat request.
     *
     * @param request user chat request
     * @return prompt text
     */
    default String buildPrompt(ChatRequest request) {
        return buildPrompt(request, KnowledgeContext.empty());
    }

    /**
     * Builds a provider prompt from a user chat request and knowledge context.
     *
     * @param request user chat request
     * @param knowledgeContext knowledge context
     * @return prompt text
     */
    String buildPrompt(ChatRequest request, KnowledgeContext knowledgeContext);

    /**
     * Builds a provider prompt from a user chat request, memory, and knowledge context.
     *
     * @param request user chat request
     * @param knowledgeContext knowledge context
     * @param memoryContext cognitive memory context
     * @return prompt text
     */
    default String buildPrompt(
            ChatRequest request,
            KnowledgeContext knowledgeContext,
            CognitiveMemoryContext memoryContext
    ) {
        return buildPrompt(request, knowledgeContext);
    }

    /**
     * Builds a provider prompt from user request, memory, knowledge and source manifest.
     *
     * @param request user chat request
     * @param knowledgeContext knowledge context
     * @param memoryContext cognitive memory context
     * @param promptContext source-aware prompt context
     * @return prompt text
     */
    default String buildPrompt(
            ChatRequest request,
            KnowledgeContext knowledgeContext,
            CognitiveMemoryContext memoryContext,
            PromptContext promptContext
    ) {
        return buildPrompt(request, knowledgeContext, memoryContext);
    }

    /**
     * Builds a debug view of the provider prompt.
     *
     * @param request user chat request
     * @param knowledgeContext knowledge context
     * @return prompt debug result
     */
    PromptDebugResult buildDebugPrompt(ChatRequest request, KnowledgeContext knowledgeContext);
}
