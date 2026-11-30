package com.jarvis.tools.runtime;

import com.jarvis.common.ai.*;
import java.util.Set;
import java.util.function.Consumer;

/** Publishes only content from the existing native generation, never tool argument deltas. */
final class NativeAnswerDeltas {
    private final StringBuilder pending=new StringBuilder(),text=new StringBuilder();
    private final Consumer<String> visible;
    private final JsonAnswerStream json;
    private boolean decided,structured,toolCall;
    NativeAnswerDeltas(Consumer<String> visible){
        this.visible=visible;
        json=new JsonAnswerStream(this::emit,"type",Set.of("FINAL_ANSWER","CLARIFICATION"));
    }
    String text(){return text.toString();}
    private void emit(String chunk){text.append(chunk);visible.accept(chunk);}
    void accept(ModelStreamEvent event){
        if(event.type()==ModelStreamEvent.Type.TOOL_ARGUMENTS_DELTA||event.type()==ModelStreamEvent.Type.TOOL_CALL_COMPLETE){
            if(!text.isEmpty())throw new com.jarvis.common.companion.IncompleteTaskException("MIXED_NATIVE_FINAL_AND_TOOL_CALL",text.toString());
            toolCall=true;return;
        }
        if(event.type()!=ModelStreamEvent.Type.CONTENT||toolCall)return;
        if(!decided){
            pending.append(event.text());String start=pending.toString().stripLeading();if(start.isEmpty())return;
            // Fenced/protocol JSON stays withheld unless an explicit final envelope is decoded.
            if(start.startsWith("`"))return;
            decided=true;structured=start.startsWith("{")||start.startsWith("[");
            String first=pending.toString();pending.setLength(0);
            if(structured)json.accept(first);else emit(first);
        }else if(structured)json.accept(event.text());else emit(event.text());
    }
}
