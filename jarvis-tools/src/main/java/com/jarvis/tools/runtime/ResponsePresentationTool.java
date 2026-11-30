package com.jarvis.tools.runtime;

import com.jarvis.tools.*;
import com.jarvis.tools.schema.*;
import org.springframework.stereotype.Service;
import java.util.*;

/** Model selects a renderer and a pointer; Core supplies every displayed data value. */
@Service
public class ResponsePresentationTool implements JarvisTool,ToolSchemaProvider {
    private final ResponsePresentationService presentations;
    public ResponsePresentationTool(ResponsePresentationService presentations){this.presentations=presentations;}
    public String getName(){return "presentation";}
    public String getDescription(){return "Optionally attach evidence-backed response components to the final group answer. Never required for task completion. Ordinary answer text streams independently.";}
    public ToolDefinition definition(){return new ToolDefinition(getName(),getDescription(),List.of(new ToolOperationDefinition("COMPOSE",getDescription(),List.of(
        new ToolArgumentDefinition("type","string",true,"Component renderer, e.g. EmailList, CurrencyRate, WeatherForecast, Metric, DataTable or Text; validated against the response component contract"),
        new ToolArgumentDefinition("evidenceRef","string",true,"Actual backend executionEvidenceRef from your successful source read; task-state is only for lifecycle/checklist components"),
        new ToolArgumentDefinition("pointer","string",true,"JSON pointer into confirmed source data; empty selects all. Never supply invented values"),
        new ToolArgumentDefinition("title","string",true,"Natural short label, not a factual claim or code")),false,ToolSafetyLevel.READ)));
    }
    public ToolResult execute(ToolRequest r){try{return new ToolResult(true,getName(),"COMPOSE",r.requestId(),r.conversationId(),false,List.of(),"Optional component stored",presentations.compose(text(r,"type"),text(r,"evidenceRef"),text(r,"pointer"),text(r,"title")),"","",false,"");}
        catch(IllegalArgumentException rejected){return new ToolResult(false,getName(),"COMPOSE",r.requestId(),r.conversationId(),false,List.of(),"Presentation rejected",Map.of(),"INVALID_PRESENTATION",rejected.getMessage(),false,"");}}
    private String text(ToolRequest r,String key){return Objects.toString(r.arguments().get(key),"");}
}
