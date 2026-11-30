package com.jarvis.tools.runtime;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.common.companion.*;
import com.jarvis.tools.ToolResult;
import org.springframework.stereotype.Service;
import java.time.Instant;
import java.util.*;

/** Optional presentation of backend evidence. No model-authored facts, executable code or URLs. */
@Service
public class ResponsePresentationService {
    public static final String VERSION="1.0.0";
    public static final Set<String> TYPES=Set.of("Text","Heading","Section","Card","Divider","List","Table","Grid","KeyValue","Metric","Badge","Progress","Collapsible","LineChart","BarChart","PieChart","DataTable","Timeline","Comparison","WeatherCard","WeatherForecast","CurrencyRate","EmailList","EmailPreview","AgentGroup","AgentTimeline","TaskProgress","Checklist","SourceList");
    private static final Set<String> PRIVATE=Set.of("authorization","access_token","refresh_token","token","secret","password","credentials","api_key","apikey","headers","cookies","executionevidenceref","accesstoken","refreshtoken","clientsecret","client_secret");
    private final CompanionDocumentStore store;
    private final ObjectMapper json;
    public ResponsePresentationService(CompanionDocumentStore store,ObjectMapper json){this.store=store;this.json=json;}
    public void retain(String owner,String task,ToolResult result){
        if(!ResourcePressure.heapAvailable(0))return;
        String receipt=Objects.toString(result.data().get("executionEvidenceRef"),"");
        if(task==null||!result.success()||result.requiresApproval()||receipt.isBlank())return;
        if(!store.find(owner,"evidence",task+"/"+receipt).map(d->parse(d.body()).path("success").asBoolean()).orElse(false))return;
        if(Set.of("plan","taskplan","output","companion","presentation").contains(result.tool().toLowerCase(Locale.ROOT)))return;
        store.put(document(owner,"presentation-evidence",task+"/"+receipt,Map.of("taskId",task,"tool",result.tool(),"operation",result.operation(),"data",clean(json.valueToTree(result.data())))));
    }
    private JsonNode clean(JsonNode value){
        if(value.isObject()){var out=json.createObjectNode();value.fields().forEachRemaining(e->{if(!PRIVATE.contains(e.getKey().toLowerCase(Locale.ROOT)))out.set(e.getKey(),clean(e.getValue()));});return out;}
        if(value.isArray()){var out=json.createArrayNode();value.forEach(v->out.add(clean(v)));return out;}return value.deepCopy();
    }
    public Map<String,Object> compose(String type,String evidenceRef,String pointer,String title){
        if(!ResourcePressure.heapAvailable(0))throw new IllegalArgumentException("Presentation deferred under resource pressure; retain text fallback");
        String owner=CurrentUserContext.requireAuthenticatedUserId(),task=TaskExecutionContext.current();var scope=AgentScope.current();
        if(task==null||scope==null||!TYPES.contains(type))throw new IllegalArgumentException("Unsupported presentation or missing task scope");
        JsonNode source;String sourceTask=task;
        if(evidenceRef.equals("task-state")){
            var state=json.createObjectNode();state.set("task",read(owner,"task",task));store.find(owner,"plan",task).ifPresent(d->state.set("plan",parse(d.body())));source=state;
        }else{
            var saved=read(owner,"presentation-evidence",task+"/"+evidenceRef);sourceTask=saved.path("taskId").asText();
            // A worker may present its own confirmed data, never sibling or other-owner data.
            if(!sourceTask.equals(task)||!read(owner,"evidence",task+"/"+evidenceRef).path("success").asBoolean())throw new IllegalArgumentException("Evidence is outside this worker");
            source=saved.path("data");
        }
        if(!pointer.isEmpty()&&!pointer.startsWith("/"))throw new IllegalArgumentException("Expected a JSON pointer");
        JsonNode data=source.at(pointer);if(data.isMissingNode()||data.isNull())throw new IllegalArgumentException("No verified data at pointer");
        validateShape(type,data,evidenceRef.equals("task-state"));
        String key=UUID.nameUUIDFromBytes((task+"\n"+type+"\n"+evidenceRef+"\n"+pointer).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        var value=new LinkedHashMap<String,Object>();value.put("id",key);value.put("type",type);value.put("title",title);value.put("data",data);value.put("sourceTaskId",sourceTask);value.put("rootTaskId",scope.rootTaskId());value.put("evidenceRef",evidenceRef);value.put("pointer",pointer);value.put("observedAt",Instant.now().toString());
        var actions=new ArrayList<Map<String,Object>>();actions.add(Map.of("type","COPY_DATA"));actions.add(Map.of("type","OPEN_TASK","taskId",task));sourceActions(owner,data,actions);value.put("actions",actions);
        store.put(document(owner,"response-component",scope.rootTaskId()+"/"+task+"/"+key,value));
        return Map.of("componentId",key,"stored",true,"delivery","WITH_CANONICAL_GROUP_ANSWER");
    }
    private void sourceActions(String owner,JsonNode data,List<Map<String,Object>> actions){
        if(data.isObject())data.fields().forEachRemaining(field->{
            String value=field.getValue().asText("");
            if(Set.of("url","source","geocodingSource").contains(field.getKey())&&publicSource(value)){
                var action=Map.<String,Object>of("type","OPEN_SOURCE","url",value);if(!actions.contains(action))actions.add(action);
            }
            if(field.getKey().equals("outputId")&&store.find(owner,"tool-output",value).isPresent())actions.add(Map.of("type","OPEN_ARTIFACT","artifactId",value));
            sourceActions(owner,field.getValue(),actions);
        });else if(data.isArray())data.forEach(row->sourceActions(owner,row,actions));
    }
    private boolean publicSource(String value){try{
        var url=java.net.URI.create(value);String host=url.getHost();if(host==null||url.getUserInfo()!=null||!Set.of("https","http").contains(url.getScheme()))return false;
        host=host.toLowerCase(Locale.ROOT);return host.contains(".")&&host.matches("[a-z0-9.-]+")&&host.matches(".*[a-z].*")&&!host.endsWith(".local")&&!host.endsWith(".localhost")&&!host.endsWith(".internal");
    }catch(IllegalArgumentException invalid){return false;}}
    private void validateShape(String type,JsonNode data,boolean state){
        boolean valid=switch(type){
            case "WeatherCard","WeatherForecast"->data.isObject()&&data.has("location")&&data.has("values")&&(!type.equals("WeatherForecast")||Set.of("daily","hourly").contains(data.path("mode").asText()));
            case "CurrencyRate"->data.has("base")&&data.has("quote")&&data.path("rate").isNumber()&&data.has("effectiveDate");
            case "EmailList"->emailRows(data.isArray()?data:data.path("messages"));
            case "EmailPreview"->data.has("id")&&(data.has("subject")||data.has("from"));
            case "LineChart","BarChart","PieChart"->chartRows(data);
            case "Metric"->data.isNumber()||data.path("value").isNumber();
            case "Progress"->state&&data.isNumber()&&data.asDouble()>=0&&data.asDouble()<=100;
            case "AgentGroup","AgentTimeline","TaskProgress","Checklist"->state;
            case "List","Table","DataTable","Timeline","Comparison","Grid","SourceList"->data.isArray()||data.isObject();
            default->true;
        };
        if(!valid)throw new IllegalArgumentException("Source data does not match component type; choose text fallback");
    }
    private boolean emailRows(JsonNode data){if(!data.isArray())return false;for(var row:data)if(!row.has("id")||(!row.has("subject")&&!row.has("from")))return false;return true;}
    private boolean chartRows(JsonNode data){if(!data.isArray()||data.isEmpty())return false;for(var row:data)if(!row.path("value").isNumber()||!(row.has("date")||row.has("time")||row.has("label")))return false;return true;}
    public Map<String,Object> prepare(String owner,String root,String conversation,String request,String message,String fallback){
        String id="components/"+message;var existing=store.find(owner,"response-presentation",id);if(existing.isPresent())return json.convertValue(parse(existing.get().body()),new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>(){});
        var nodes=store.documents(owner,"response-component",root+"/").stream().sorted(Comparator.comparing(CompanionDocumentStore.Document::id)).map(d->parse(d.body())).toList();
        if(nodes.isEmpty())return Map.of();
        var body=Map.<String,Object>of("version",VERSION,"messageId",message,"conversationId",conversation,"requestId",request,"taskId",root,"components",nodes,"textFallback",fallback);
        store.put(document(owner,"response-presentation",id,body));return body;
    }
    public Optional<JsonNode> find(String owner,String message){return store.find(owner,"response-presentation","components/"+message).map(d->parse(d.body()));}
    private JsonNode read(String owner,String kind,String id){return store.find(owner,kind,id).map(d->parse(d.body())).orElseThrow(()->new IllegalArgumentException("Verified source not found"));}
    private JsonNode parse(String text){try{return json.readTree(text);}catch(Exception e){throw new IllegalStateException("Corrupt presentation source",e);}}
    private CompanionDocumentStore.Document document(String owner,String kind,String id,Object value){try{return new CompanionDocumentStore.Document(owner,kind,id,json.writeValueAsString(value),Instant.now());}catch(Exception e){throw new IllegalStateException("Cannot persist response presentation",e);}}
}
