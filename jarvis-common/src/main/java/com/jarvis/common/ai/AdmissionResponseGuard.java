package com.jarvis.common.ai;

import java.util.regex.Pattern;
/** A publication guard for admitted receipts, not an intent router or evidence of execution. */
public final class AdmissionResponseGuard {
    private AdmissionResponseGuard(){}
    private static final Pattern CONTRADICTION=Pattern.compile("(?iu)(nie (?:mam|posiadam|mamy) dost\u0119pu|nie mog\u0119 (?:sprawdzi\u0107|pobra\u0107|uzyska\u0107)|(?:do not|don['\u2019]t|cannot|can['\u2019]t) (?:have access|access|retrieve)|no access to|task accepted|agent completed|[a-z][a-z0-9_]*__[a-z0-9_]+)");
    public static boolean consistent(String text){return text!=null&&!text.isBlank()&&!CONTRADICTION.matcher(text).find();}

    private static final Pattern NUMBER=Pattern.compile("\\d+(?:[.,]\\d+)?");
    private static final Pattern URL=Pattern.compile("(?i)https?://|www\\.");
    private static final int ACK_MAX_CHARS=320;
    private static final int ACK_MAX_SENTENCES=3;

    /**
     * An admission acknowledgment must be a short receipt, not an answer to the delegated question:
     * it may not exceed a few sentences, cite links, or introduce figures that the user did not say.
     * This is structural (subject- and language-independent) and prevents a premature, unsupported
     * factual answer from being delivered alongside the later researched result.
     */
    public static boolean acknowledgment(String text,String request){
        if(!consistent(text))return false;
        String value=text.strip();
        if(value.length()>ACK_MAX_CHARS||URL.matcher(value).find()||value.contains("\n\n")||value.contains("|"))return false;
        long sentences=java.util.Arrays.stream(value.split("(?<=[.!?…])\\s+")).filter(s->!s.isBlank()).count();
        if(sentences>ACK_MAX_SENTENCES)return false;
        String allowed=request==null?"":request.replace(',','.');
        var numbers=NUMBER.matcher(value);
        while(numbers.find())if(!allowed.contains(numbers.group().replace(',','.')))return false;
        return true;
    }
}
