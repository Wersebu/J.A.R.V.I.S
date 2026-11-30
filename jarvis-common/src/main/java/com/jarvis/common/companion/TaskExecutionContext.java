package com.jarvis.common.companion;
public final class TaskExecutionContext {
    private static final ThreadLocal<java.time.Instant> REFERENCE_TIME=new ThreadLocal<>();
    private static final ThreadLocal<String> TASK=new ThreadLocal<>();
    private static final ThreadLocal<java.util.function.BiConsumer<String,String>> STATUS=new ThreadLocal<>();
    private static final ThreadLocal<String> LANGUAGE=new ThreadLocal<>();
    private TaskExecutionContext(){}
    public static java.util.Optional<java.time.Instant> referenceTime(){return java.util.Optional.ofNullable(REFERENCE_TIME.get());}
    public static java.time.Clock clock(java.time.Clock fallback){var reference=REFERENCE_TIME.get();return reference==null?fallback:java.time.Clock.fixed(reference,fallback.getZone());}
    public static <T>T at(java.time.Instant reference,java.util.function.Supplier<T> action){
        var previous=REFERENCE_TIME.get();REFERENCE_TIME.set(reference);
        try{return action.get();}finally{if(previous==null)REFERENCE_TIME.remove();else REFERENCE_TIME.set(previous);}
    }
    public static String current(){return TASK.get();}
    public static String languageReference(){return LANGUAGE.get();}
    public static void run(String taskId,java.util.function.BiConsumer<String,String> status,String languageReference,Runnable action){var previous=LANGUAGE.get();LANGUAGE.set(languageReference);try{run(taskId,status,action);}finally{if(previous==null)LANGUAGE.remove();else LANGUAGE.set(previous);}}
    public static void report(String state,String detail){var sink=STATUS.get();if(sink!=null)sink.accept(state,detail);}
    public static void run(String taskId,java.util.function.BiConsumer<String,String> status,Runnable action){var previous=STATUS.get();STATUS.set(status);try{run(taskId,action);}finally{if(previous==null)STATUS.remove();else STATUS.set(previous);}}
    public static void run(String taskId,Runnable action){String previous=TASK.get();TASK.set(taskId);try{action.run();}finally{if(previous==null)TASK.remove();else TASK.set(previous);}}
}
