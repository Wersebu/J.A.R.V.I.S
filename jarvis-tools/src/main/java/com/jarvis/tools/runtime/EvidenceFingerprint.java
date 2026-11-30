package com.jarvis.tools.runtime;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Progress follows evidence, not a changing request ID, query wording or fetch timestamp. */
final class EvidenceFingerprint {
    private static final Set<String> VOLATILE=Set.of("requestid","conversationid","timestamp","durationms","elapsedms",
        "query","offset","limit","startline","endline","outputid","observedat","fetchedat","requestedat","retrievedat","executionevidenceref");
    private EvidenceFingerprint(){}
    static String of(Object data) {
        try {var digest=MessageDigest.getInstance("SHA-256");append(digest,data);return HexFormat.of().formatHex(digest.digest());}
        catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    private static void append(MessageDigest digest,Object data) {
        if(data instanceof Map<?,?> map){
            digest.update((byte)'{');
            var ordered=new TreeMap<String,Object>();map.forEach((k,v)->{String key=String.valueOf(k);if(!VOLATILE.contains(key.toLowerCase(Locale.ROOT)))ordered.put(key,v);});
            ordered.forEach((k,v)->{append(digest,k);append(digest,v);});digest.update((byte)'}');
        }else if(data instanceof Collection<?> list){digest.update((byte)'[');for(Object item:list)append(digest,item);digest.update((byte)']');}
        else {byte[] bytes=String.valueOf(data).getBytes(StandardCharsets.UTF_8);digest.update(Integer.toString(bytes.length).getBytes(StandardCharsets.US_ASCII));digest.update((byte)':');digest.update(bytes);}
    }
}
