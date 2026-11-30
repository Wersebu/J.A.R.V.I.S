package com.jarvis.common.ai;

import java.util.regex.Pattern;
/** A publication guard for admitted receipts, not an intent router or evidence of execution. */
public final class AdmissionResponseGuard {
    private AdmissionResponseGuard(){}
    private static final Pattern CONTRADICTION=Pattern.compile("(?iu)(nie (?:mam|posiadam|mamy) dost\u0119pu|nie mog\u0119 (?:sprawdzi\u0107|pobra\u0107|uzyska\u0107)|(?:do not|don['\u2019]t|cannot|can['\u2019]t) (?:have access|access|retrieve)|no access to|task accepted|agent completed|[a-z][a-z0-9_]*__[a-z0-9_]+)");
    public static boolean consistent(String text){return text!=null&&!text.isBlank()&&!CONTRADICTION.matcher(text).find();}
}
