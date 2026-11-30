package com.jarvis.common.ai;

import java.util.Optional;

/**
 * Lossless recovery of a single JSON object from model text.
 *
 * <p>Some engines/templates (notably GPT-OSS through llama.cpp without a declared structured-output
 * capability) wrap an otherwise valid decision in Markdown fences, a short preface, Harmony channel
 * residue or trailing prose. This helper only <em>locates</em> one balanced top-level object; it never
 * invents, completes or repairs content. Callers must still parse and schema-validate the result, and
 * truncated output (an unbalanced object) yields {@link Optional#empty()}.</p>
 */
public final class StructuredJson {
    private StructuredJson(){}

    /** Returns the first balanced top-level JSON object contained in {@code text}, if any. */
    public static Optional<String> firstObject(String text){
        if(text==null||text.isBlank())return Optional.empty();
        String value=text.strip();
        if(value.startsWith("{")&&balancedEnd(value,0)==value.length()-1)return Optional.of(value);
        for(int start=value.indexOf('{');start>=0;start=value.indexOf('{',start+1)){
            int end=balancedEnd(value,start);
            if(end>start)return Optional.of(value.substring(start,end+1));
        }
        return Optional.empty();
    }

    /** Index of the brace closing the object that starts at {@code start}, or -1 when unbalanced. */
    private static int balancedEnd(String text,int start){
        int depth=0;boolean inString=false,escape=false;
        for(int i=start;i<text.length();i++){
            char c=text.charAt(i);
            if(inString){
                if(escape)escape=false;
                else if(c=='\\')escape=true;
                else if(c=='"')inString=false;
                continue;
            }
            if(c=='"')inString=true;
            else if(c=='{')depth++;
            else if(c=='}'){depth--;if(depth==0)return i;if(depth<0)return -1;}
        }
        return -1;
    }
}
