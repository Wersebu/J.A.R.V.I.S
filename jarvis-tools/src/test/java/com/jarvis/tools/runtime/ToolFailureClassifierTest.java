package com.jarvis.tools.runtime;

import com.jarvis.tools.ToolResult;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Map;
import static org.assertj.core.api.Assertions.assertThat;

class ToolFailureClassifierTest {
    private ToolResult failed(String tool,String operation,String code,String message){
        return new ToolResult(false,tool,operation,"r","c",false,List.of(),message,Map.of(),code,message,false,"");
    }
    @Test void authorizationCannotBeMisclassifiedFromTransientWords(){
        var hint=new ToolFailureClassifier().classify(new ToolAction("TOOL_CALL","gmail","SEARCH",Map.of(),"",""),
                failed("gmail","SEARCH","AUTHORIZATION_REQUIRED","Permission denied; try again after reconnecting"));
        assertThat(hint.recoverable()).isFalse();assertThat(hint.category()).isEqualTo(ToolErrorCategory.REQUIRES_USER);
    }
    @Test void structuredGoogleTransientCodeRecoversWithoutEnglishErrorText(){
        var hint=new ToolFailureClassifier().classify(new ToolAction("TOOL_CALL","gmail","SEARCH",Map.of(),"",""),failed("gmail","SEARCH","TEMPORARILY_UNAVAILABLE","Usługa Google jest chwilowo niedostępna"));
        assertThat(hint.reason()).isEqualTo(ToolRecoveryReason.RETRYABLE_TRANSIENT);
    }
    @Test void transientReadCanRecoverButUnknownWriteOutcomeCannotBeReplayed(){
        var classifier=new ToolFailureClassifier();
        assertThat(classifier.classify(new ToolAction("TOOL_CALL","pc","FILE_READ",Map.of(),"",""),
                failed("pc","FILE_READ","TIMEOUT","temporarily unavailable")).reason()).isEqualTo(ToolRecoveryReason.RETRYABLE_TRANSIENT);
        assertThat(classifier.classify(new ToolAction("TOOL_CALL","pc","FILE_WRITE",Map.of(),"",""),
                failed("pc","FILE_WRITE","TIMEOUT","temporarily unavailable")).recoverable()).isFalse();
    }
}
