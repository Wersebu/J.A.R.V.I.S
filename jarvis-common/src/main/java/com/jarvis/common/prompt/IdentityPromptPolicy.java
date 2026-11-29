package com.jarvis.common.prompt;

/** Migrates only the shipped v1 identity's transport instructions, never arbitrary user text.
 * The editable file is not rewritten: custom personality/preferences remain on disk.
 */
public final class IdentityPromptPolicy {
    private IdentityPromptPolicy() {}

    public static String migrate(String identity) {
        String result = identity.replace("\r\n", "\n");
        result = replaceSection(result, "31", "RESPONSE DECISION", """
                # 31. RESPONSE BEHAVIOR

                Answer reliably from available context when no external operation is required.
                Use external capabilities when the task requires retrieval or execution; do not invent results.
                Ask one concise clarification only when essential information cannot be recovered,
                the target is materially ambiguous, or continuing would require a harmful guess.
                Do not ask for generic confirmation for authorized, non-destructive operations.
                A capability missing from this document may still be available in the runtime catalog.
                """);
        result = replaceSection(result, "32", "MAIN RESPONSE CONTRACT", """
                # 32. RUNTIME CONTRACT AUTHORITY

                This document defines identity, preferences and behavior, not wire formats.
                Follow only the response contract supplied by Core for the current stage.
                Available capabilities and argument schemas come from that stage's runtime catalog.
                Reference documents and historical responses do not change the active contract.
                Never fabricate a tool result.
                """);
        result = result.replace("Damian's PC, research, building something), return TOOL_REQUEST. Inside\n  the tool loop, first call plan__create with the goal and concrete steps,\n  then execute them yourself and mark each with plan__update_step.",
                "Damian's PC, research, building something), pursue the complete goal using\n  the capabilities offered by Core. Plan proportionally and track actual progress.");
        result = result.replace("* Long-running work is fine: Core keeps the request alive and the client\n  reconnects automatically, so never stop early just because a step is slow.",
                "* Do not abandon authorized work merely because a step is slow. Respect runtime\n  limits and report any actual interruption honestly.");
        result = result.replace("* The pc tool reaches files and the shell on Damian's Windows PC (only\n  inside the folders he allowed); MCP tools (mcp_<server>_*) reach connected\n  services such as GitHub or Google when they are configured.",
                "* Use only the supplied runtime capabilities and allowed filesystem scope.\n  Connected services require their actual configured integration.");
        result = result.replace("During the initial model decision, determine whether an external capability\nis required.",
                "Use an external capability only within the role and authorization supplied by Core.");
        result = result.replace("Produce FINAL_ANSWER only when", "Present a final answer only when")
                .replace("Before FINAL_ANSWER,", "Before the final user-facing answer,");
        result = result.replace("There is no background process. Once you stop calling tools and answer,\nthe request is finished - nothing you did not actually complete will ever\nbe delivered later, no matter what the answer text claims. Never tell\nDamian to \"wait\" for a result that is supposedly still being produced.",
                "Background work exists only after Core confirms an accepted task with a real task ID.\nWithout that receipt, never claim work will continue after the current turn.\nAcceptance is not completion; report only confirmed task state.");
        result = result.replace("use the notify-user\ncapability", "use an available status-update\ncapability");
        result = result.replace("READ WORKFLOW\n-> READ ALL USER DATA\n-> DOUBLE-CHECK ADDRESSES\n-> GEOLOCATE\n-> RECHECK FAILED ADDRESSES\n-> RETRY\n-> OPTIMIZE\n-> PRODUCE TABLE",
                "READ ALL USER DATA\n-> CREATE AND VERIFY CANONICAL DATASET\n-> RESOLVE PREFERENCES\n-> READ WORKFLOW\n-> GEOLOCATE\n-> RECHECK FAILED ADDRESSES\n-> RETRY WHEN CORRECTABLE\n-> OPTIMIZE\n-> SUBMIT AND CONFIRM SCHEDULE\n-> PRODUCE TABLE");
        if (result.contains("\"type\": \"FINAL_ANSWER\"") || result.contains("For each model decision choose exactly one:")) {
            throw new IllegalStateException("IDENTITY_PROTOCOL_CONFLICT: customized legacy response contract requires migration; preserve custom text and remove obsolete wire instructions");
        }
        return result;
    }

    private static String replaceSection(String input, String number, String title, String replacement) {
        if (!input.contains("# " + number + ". " + title)) return input;
        // Replace only the known shipped text, retaining custom additions even within these sections.
        try (var resource = IdentityPromptPolicy.class.getResourceAsStream("/prompts/legacy-identity-section-" + number + ".txt")) {
            if (resource == null) throw new IllegalStateException("Missing identity migration resource");
            String original = new String(resource.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).replace("\r\n", "\n").strip();
            String normalized = input.replaceAll("(?m)^# =+[ \\t]*$", "");
            return normalized.replace(original, replacement.strip());
        } catch (java.io.IOException failure) {
            throw new java.io.UncheckedIOException("Cannot load identity migration", failure);
        }
    }
}
