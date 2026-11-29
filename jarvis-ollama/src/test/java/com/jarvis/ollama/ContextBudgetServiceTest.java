package com.jarvis.ollama;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContextBudgetServiceTest {

    @Test
    void exposesConfiguredOllamaContextWindow() {
        ContextBudgetService service = new ContextBudgetService(new AiContextProperties(16_384, 2_048, 0));

        assertThat(service.ollamaOptions()).containsEntry("num_ctx", 16_384);
    }

    @Test
    void compactsPromptWhenInputWouldConsumeReservedOutputBudget() {
        ContextBudgetService service = new ContextBudgetService(new AiContextProperties(1_024, 256, 0));
        String prompt = "x".repeat(5_000);

        String compacted = service.fitPrompt("gpt-oss:20b", prompt);

        assertThat(compacted.length()).isLessThan(prompt.length());
        assertThat(compacted).contains("[CONTEXT_BUDGET]");
        assertThat(service.estimateTokens(compacted)).isLessThanOrEqualTo(768);
    }
    @Test void llamaContextBudgetIsPerSlotAndReservesReasoningAndAnswer(){
        var selection=new com.jarvis.common.ai.InferenceControl.Selection("config","llamacpp","vision.gguf",java.util.Map.of("contextSize",24576,"parallelSlots",3,"maxOutputTokens",1024));
        var control=org.mockito.Mockito.mock(com.jarvis.common.ai.InferenceControl.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(control.selection()).thenReturn(selection);
        org.springframework.beans.factory.ObjectProvider<com.jarvis.common.ai.InferenceControl> provider=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.when(provider.getIfAvailable()).thenReturn(control);
        var service=new ContextBudgetService(new AiContextProperties(24576,2048,0));service.engines(provider);
        assertThat(service.inputBudget(new com.jarvis.common.ai.Brain(com.jarvis.common.ai.BrainType.FAST,"llamacpp","vision.gguf",""),com.jarvis.common.ai.AIJobType.CHAT)).isEqualTo(6912);
    }
    @Test void annotationCompactionKeepsArgumentValidationAndToolIdentity(){
        var selection=new com.jarvis.common.ai.InferenceControl.Selection("c","llamacpp","model",java.util.Map.of("contextSize",8192,"parallelSlots",1,"maxOutputTokens",2048));
        var control=org.mockito.Mockito.mock(com.jarvis.common.ai.InferenceControl.class,org.mockito.Mockito.CALLS_REAL_METHODS);org.mockito.Mockito.when(control.selection()).thenReturn(selection);
        org.springframework.beans.factory.ObjectProvider<com.jarvis.common.ai.InferenceControl> engines=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);org.mockito.Mockito.when(engines.getIfAvailable()).thenReturn(control);
        var service=new ContextBudgetService(new AiContextProperties(8192,2048,0));service.engines(engines);
        var schema=java.util.Map.<String,Object>of("type","object","properties",java.util.Map.of("action",java.util.Map.of("type","string","enum",java.util.List.of("read","write"),"description","description ".repeat(1000))),"required",java.util.List.of("action"),"additionalProperties",false);
        var original=new com.jarvis.common.ai.NativeToolDefinition("service__act","Requires explicit authorization for writes",schema);
        var result=service.prepare(new com.jarvis.common.ai.Brain(com.jarvis.common.ai.BrainType.FAST,"llamacpp","model",""),com.jarvis.common.ai.AIJobType.CHAT,java.util.List.of(com.jarvis.common.ai.ModelMessage.user("Act")),java.util.List.of(original));
        assertThat(result.tools()).hasSize(1);assertThat(result.tools().getFirst().name()).isEqualTo(original.name());assertThat(result.tools().getFirst().description()).isEqualTo(original.description());
        assertThat(result.tools().getFirst().parameters()).containsEntry("required",java.util.List.of("action")).containsEntry("additionalProperties",false);
        var properties=(java.util.Map<?,?>)result.tools().getFirst().parameters().get("properties");assertThat(((java.util.Map<?,?>)properties.get("action")).get("enum")).isEqualTo(java.util.List.of("read","write"));
    }
    @Test void absentLegacyOllamaContextDoesNotInvent4096Limit(){
        var env=new org.springframework.mock.env.MockEnvironment().withProperty("jarvis.inference.physical-context-window","8192");
        var profiles=new InferenceProfileRegistry(env);var metadata=org.mockito.Mockito.mock(ModelMetadataResolver.class);org.mockito.Mockito.when(metadata.resolve("model")).thenReturn(new ModelMetadataResolver.Metadata("model","digest",131072,0));
        var control=org.mockito.Mockito.mock(com.jarvis.common.ai.InferenceControl.class,org.mockito.Mockito.CALLS_REAL_METHODS);org.mockito.Mockito.when(control.selection()).thenReturn(new com.jarvis.common.ai.InferenceControl.Selection("legacy","ollama","model",java.util.Map.of()));
        org.springframework.beans.factory.ObjectProvider<com.jarvis.common.ai.InferenceControl> engines=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);org.mockito.Mockito.when(engines.getIfAvailable()).thenReturn(control);
        var service=new ContextBudgetService(new AiContextProperties(8192,2048,0),profiles,metadata);service.engines(engines);
        try(var scope=service.open(new com.jarvis.common.ai.Brain(com.jarvis.common.ai.BrainType.FAST,"ollama","model",""),com.jarvis.common.ai.AIJobType.CHAT)){
            assertThat(service.currentPlan().physical()).isEqualTo(8192);assertThat(service.currentPlan().output()).isEqualTo(2048);assertThat(service.currentPlan().input()).isEqualTo(5735);
        }
    }
    @Test void ollamaAdaptiveReserveChangesNumPredictOnlyWithinRequestScope(){
        var profiles=new InferenceProfileRegistry(new org.springframework.mock.env.MockEnvironment().withProperty("jarvis.inference.physical-context-window","8192"));
        var metadata=org.mockito.Mockito.mock(ModelMetadataResolver.class);org.mockito.Mockito.when(metadata.resolve("model")).thenReturn(new ModelMetadataResolver.Metadata("model","digest",131072,0));
        var service=new ContextBudgetService(new AiContextProperties(8192,2048,0),profiles,metadata);var brain=new com.jarvis.common.ai.Brain(com.jarvis.common.ai.BrainType.FAST,"ollama","model","");
        var messages=java.util.List.of(com.jarvis.common.ai.ModelMessage.system("s".repeat(19000)),com.jarvis.common.ai.ModelMessage.user("yo"));
        try(var scope=service.open(brain,com.jarvis.common.ai.AIJobType.CHAT)){
            var fitted=service.fitMessages(messages,java.util.List.of(),java.util.Map.of("type","object"));assertThat(fitted).isEqualTo(messages);
            int output=(Integer)service.ollamaOptions().get("num_predict");assertThat(output).isBetween(512,2047);assertThat(com.jarvis.common.ai.ModelContextBudget.total(fitted,java.util.List.of())+com.jarvis.common.ai.ModelContextBudget.serialized(java.util.Map.of("type","object"))+output+409).isEqualTo(8192);
        }
        assertThat(service.currentPlan()).isNull();
        try(var scope=service.open(brain,com.jarvis.common.ai.AIJobType.CHAT)){assertThat(service.ollamaOptions()).containsEntry("num_predict",2048);}
    }
}
