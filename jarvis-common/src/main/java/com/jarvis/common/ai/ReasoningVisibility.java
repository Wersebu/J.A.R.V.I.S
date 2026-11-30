package com.jarvis.common.ai;

/** Only native backend reasoning, explicitly enabled by the selected configuration. */
public final class ReasoningVisibility {
    private ReasoningVisibility(){}
    public static boolean enabled(InferenceControl control){
        var selection=InferenceSelectionContext.current();
        if(selection==null&&control!=null)selection=control.selection();
        if(selection==null)return false;
        return "on".equals(selection.parameters().get("reasoning"))
            && selection.parameters().get("declaredCapabilities") instanceof java.util.List<?> declared
            && declared.contains("REASONING");
    }
}
