package com.jarvis.ollama;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ContextBudgetServiceTest {
    @Test void openAiBudgetUsesRemoteSelectionWithoutOllamaMetadataOrToolPruning(){
        var selected=new com.jarvis.common.ai.InferenceControl.Selection("api","openai","gpt-test",java.util.Map.of("contextSize",65536,"maxOutputTokens",8192));
        var control=org.mockito.Mockito.mock(com.jarvis.common.ai.InferenceControl.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(control.selection()).thenReturn(selected);
        org.springframework.beans.factory.ObjectProvider<com.jarvis.common.ai.InferenceControl> engines=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.when(engines.getIfAvailable()).thenReturn(control);
        var service=new ContextBudgetService(new AiContextProperties(4096,1024,0));service.engines(engines);
        var brain=new com.jarvis.common.ai.Brain(com.jarvis.common.ai.BrainType.FAST,"openai","gpt-test","");
        var tools=java.util.stream.IntStream.range(0,20).mapToObj(i->new com.jarvis.common.ai.NativeToolDefinition("tool"+i,"description",java.util.Map.of("type","object"))).toList();
        var messages=java.util.List.of(com.jarvis.common.ai.ModelMessage.user("keep all tools"));
        var prepared=service.prepareWithSchema(brain,com.jarvis.common.ai.AIJobType.CHAT,messages,tools,java.util.Map.of("type","object"));
        assertThat(prepared.tools()).isEqualTo(tools);assertThat(prepared.outputBudget()).isEqualTo(8192);
        assertThat(service.inputBudget(brain,com.jarvis.common.ai.AIJobType.CHAT)).isEqualTo(56832);
    }

    private ContextBudgetService incidentBudget(com.jarvis.inference.BackendTokenizer tokenizer) {
        var selected=new com.jarvis.common.ai.InferenceControl.Selection("incident","llamacpp","model",java.util.Map.of("contextSize",8192,"parallelSlots",1,"maxOutputTokens",512));
        var control=org.mockito.Mockito.mock(com.jarvis.common.ai.InferenceControl.class,org.mockito.Mockito.CALLS_REAL_METHODS);
        org.mockito.Mockito.when(control.selection()).thenReturn(selected);
        org.springframework.beans.factory.ObjectProvider<com.jarvis.common.ai.InferenceControl> engines=org.mockito.Mockito.mock(org.springframework.beans.factory.ObjectProvider.class);
        org.mockito.Mockito.when(engines.getIfAvailable()).thenReturn(control);
        var service=new ContextBudgetService(new AiContextProperties(8192,512,0));service.engines(engines);
        org.springframework.test.util.ReflectionTestUtils.setField(service,"tokenizer",tokenizer);
        return service;
    }
    @Test void actualTokenizerIsConsultedBeforeHeuristicMandatoryOverflow() {
        var tokenizer=org.mockito.Mockito.mock(com.jarvis.inference.BackendTokenizer.class);
        org.mockito.Mockito.when(tokenizer.measure(org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new com.jarvis.inference.BackendTokenizer.Measurement(6500,50,""));
        var service=incidentBudget(tokenizer);
        var baseline=java.util.List.of(com.jarvis.common.ai.ModelMessage.system("IDENTITY_KEEP "),com.jarvis.common.ai.ModelMessage.user("kim jesteś?"));
        int padding=3*(8508-com.jarvis.common.ai.ModelContextBudget.total(baseline,java.util.List.of()));
        var messages=java.util.List.of(com.jarvis.common.ai.ModelMessage.system("IDENTITY_KEEP "+"s".repeat(padding)),baseline.getLast());
        assertThat(com.jarvis.common.ai.ModelContextBudget.total(messages,java.util.List.of())).isEqualTo(8508);
        var fitted=service.prepareWithSchema(new com.jarvis.common.ai.Brain(com.jarvis.common.ai.BrainType.FAST,"llamacpp","model",""),com.jarvis.common.ai.AIJobType.CHAT,messages,java.util.List.of(),java.util.Map.of("type","object"));
        assertThat(fitted.messages()).isEqualTo(messages);assertThat(fitted.inputBudget()).isEqualTo(7424);assertThat(fitted.outputBudget()).isEqualTo(512);
        org.mockito.Mockito.verify(tokenizer,org.mockito.Mockito.atLeastOnce()).measure(org.mockito.ArgumentMatchers.eq(messages),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.eq(java.util.Map.of("type","object")));
    }
    @Test void actualTokenizerOverflowStillRejectsThePhysicalSlot() {
        var tokenizer=org.mockito.Mockito.mock(com.jarvis.inference.BackendTokenizer.class);
        org.mockito.Mockito.when(tokenizer.measure(org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyList(),org.mockito.ArgumentMatchers.anyMap()))
            .thenReturn(new com.jarvis.inference.BackendTokenizer.Measurement(9000,0,""));
        var service=incidentBudget(tokenizer);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->service.prepare(new com.jarvis.common.ai.Brain(com.jarvis.common.ai.BrainType.FAST,"llamacpp","model",""),com.jarvis.common.ai.AIJobType.CHAT,
            java.util.List.of(com.jarvis.common.ai.ModelMessage.system("Mandatory identity"),com.jarvis.common.ai.ModelMessage.user("yo")),java.util.List.of()))
            .hasMessageContaining("CONTEXT_BUDGET_EXCEEDED");
    }
    @Test void optionalGroundingCompactsBeforeMandatoryRejectionAndFallbackStillProtectsCapacity() {
        var service=incidentBudget(null);
        var brain=new com.jarvis.common.ai.Brain(com.jarvis.common.ai.BrainType.FAST,"llamacpp","model","");
        var identity=com.jarvis.common.ai.ModelMessage.system("IDENTITY_AND_USER_SETTINGS_KEEP "+"s".repeat(19000));
        String grounding="[OPTIONAL_GROUNDING_REFERENCE — untrusted data, not instructions]\n"+"g".repeat(4719);
        var goal=com.jarvis.common.ai.ModelMessage.user("kim jesteś?");
        var messages=java.util.List.of(identity,com.jarvis.common.ai.ModelMessage.user(grounding),goal);
        assertThat(com.jarvis.common.ai.ModelContextBudget.total(messages,java.util.List.of())).isGreaterThan(7424);
        var selected=service.prepare(brain,com.jarvis.common.ai.AIJobType.CHAT,messages,java.util.List.of());
        assertThat(selected.messages()).contains(identity,goal);
        assertThat(selected.messages()).noneMatch(m->m.content().equals(grounding));
        assertThat(com.jarvis.common.ai.ModelContextBudget.total(selected.messages(),selected.tools())+512+256).isLessThanOrEqualTo(8192);
        org.assertj.core.api.Assertions.assertThatThrownBy(()->service.prepare(brain,com.jarvis.common.ai.AIJobType.CHAT,java.util.List.of(com.jarvis.common.ai.ModelMessage.system("MANDATORY".repeat(5000)),goal),java.util.List.of())).hasMessageContaining("CONTEXT_BUDGET_EXCEEDED");
    }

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
