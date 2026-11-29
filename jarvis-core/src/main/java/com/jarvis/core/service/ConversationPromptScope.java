package com.jarvis.core.service;

import java.util.Set;
import java.util.regex.Pattern;

/** Only known execution procedures are scoped out when the runtime offers no executable tools.
 * Unknown/custom sections, full personality and all general safety policies are preserved verbatim.
 */
final class ConversationPromptScope {
    private ConversationPromptScope(){}
    private static final Set<String> PROCEDURES=Set.of(
        "CURRENT-MESSAGE ATTACHMENTS","ATTACHMENT VERIFICATION","KNOWLEDGE RETRIEVAL","KNOWLEDGE WRITES","SPECIALIZED WORKFLOW FILES",
        "STORE AUDIT SCHEDULING — WORKFLOW ROUTING","STORE AUDIT — REQUIRED PIPELINE","STORE AUDIT — INPUT MATERIAL",
        "STORE AUDIT — RECORD EXTRACTION","STORE AUDIT — FIELD RULES","STORE AUDIT — DATASET CREATION","STORE AUDIT — DATASET CREATION EXAMPLE",
        "STORE AUDIT — DATASET ACCEPTANCE CHECK","STORE AUDIT — SECOND PASS AND VERIFY_DATASET","STORE AUDIT — LOAD PLANNING KNOWLEDGE",
        "STORE AUDIT — GEOLOCATION","STORE AUDIT — SCHEDULE PLANNING","STORE AUDIT — FINAL USER OUTPUT","STORE AUDIT — FAILURE AND RECOVERY",
        "STORE AUDIT — NON-NEGOTIABLE INVARIANTS","GRAPHIC DESIGN WORKFLOW","RESPONSE DECISION",
        "MAIN RESPONSE CONTRACT","RUNTIME CONTRACT AUTHORITY","EXTERNAL CAPABILITIES","TOOL RESULT CONTINUATION");
    static String withoutExecutionProcedures(String prompt){
        var headings=Pattern.compile("(?m)^# \\d+[a-z]?\\. ([^\r\n]+)").matcher(prompt);
        var result=new StringBuilder();int start=0;boolean keep=true;
        while(headings.find()){
            if(keep)result.append(prompt,start,headings.start());
            keep=!PROCEDURES.contains(headings.group(1).strip());start=headings.start();
        }
        if(keep)result.append(prompt,start,prompt.length());
        return result.toString().replace("\r\n","\n").replaceAll("(?m)^# =+[ \t]*$", "").replaceAll("\n(?:[ \t]*\n){2,}","\n\n");
    }
}
