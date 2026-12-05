package com.jarvis.tools;

import com.jarvis.common.auth.*;
import java.util.*;

/** Exact grants precede the safe built-ins. Unknown/dynamic tools default to denial. */
public final class ToolAccessGate {
    private ToolAccessGate(){}
    public static void require(UserAccessPolicy policy,ToolRequest request){
        String owner=CurrentUserContext.requireAuthenticatedUserId();
        String tool=request.toolName().toLowerCase(Locale.ROOT),op=request.operation().toUpperCase(Locale.ROOT);
        policy.require(owner,"tool:"+tool+":"+op);
    }
}
