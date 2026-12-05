package com.jarvis.api.auth;

import com.jarvis.common.auth.CurrentUserContext;
import com.jarvis.api.companion.CompanionTasks;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
public class TesterDiagnosticsController {
    private final CompanionTasks tasks;
    public TesterDiagnosticsController(CompanionTasks tasks){this.tasks=tasks;}
    @GetMapping("/api/v1/diagnostics/self") public Map<String,Object> self(){
        String owner=CurrentUserContext.requireAuthenticatedUserId();
        return Map.of("userId",owner,"tasks",tasks.list(owner).stream().map(t->tasks.wire(owner,t)).toList(),"scope","own-tests","reportVersion",1);
    }
}
