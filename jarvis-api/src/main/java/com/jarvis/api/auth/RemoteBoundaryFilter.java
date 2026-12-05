package com.jarvis.api.auth;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.IOException;
import java.net.*;

/** Forwarding is handled here; Boot/container forwarding must remain NONE. */
@Component
@Order(-200)
public class RemoteBoundaryFilter extends OncePerRequestFilter {
    private final RemoteAccessProperties settings;
    public RemoteBoundaryFilter(RemoteAccessProperties settings){this.settings=settings;}
    public static boolean localAddress(String address){
        try {if(!address.matches("[0-9a-fA-F:.]+"))return false;var ip=InetAddress.getByName(address);return ip.isLoopbackAddress()||ip.isSiteLocalAddress()||ip.isLinkLocalAddress();}catch(Exception e){return false;}
    }
    @Override protected void doFilterInternal(HttpServletRequest req,HttpServletResponse res,FilterChain chain)throws ServletException,IOException {
        res.setHeader("X-Content-Type-Options","nosniff");res.setHeader("Referrer-Policy","no-referrer");
        res.setHeader("Content-Security-Policy","default-src 'self'; connect-src 'self'; img-src 'self' data:; style-src 'self'; script-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'; form-action 'self'");
        res.setHeader("Cache-Control","no-store");
        String proto=req.getHeader("X-Forwarded-Proto"),host=req.getHeader("X-Forwarded-Host");
        boolean forwarded=proto!=null||host!=null||req.getHeader("Forwarded")!=null||req.getHeader("X-Forwarded-For")!=null;
        boolean trusted=settings.trustsProxy(req.getRemoteAddr());
        if(forwarded&&!trusted){res.sendError(400,"Untrusted forwarding headers");return;}
        if(!settings.isEnabled() && (forwarded||!localAddress(req.getRemoteAddr()))){res.sendError(403,"Remote access disabled");return;}
        if(settings.isEnabled()&&forwarded){
            URI publicUri=URI.create(settings.getPublicBaseUrl());
            if(!"https".equals(proto)||host==null||!host.equals(publicUri.getRawAuthority())){res.sendError(400,"Invalid proxy origin");return;}
            req.setAttribute("jarvis.external",true);
            String forwardedFor=req.getHeader("X-Forwarded-For");
            if(forwardedFor!=null){String[] hops=forwardedFor.split(",");String client=hops[hops.length-1].strip();if(!client.matches("[0-9a-fA-F:.]{2,64}")){res.sendError(400,"Invalid proxy client address");return;}req.setAttribute("jarvis.clientIp",client);}
        }else if(!localAddress(req.getRemoteAddr())&&!req.isSecure()){res.sendError(403,"TLS required");return;}
        String origin=req.getHeader("Origin");
        String own=Boolean.TRUE.equals(req.getAttribute("jarvis.external"))?settings.getPublicBaseUrl():req.getScheme()+"://"+req.getServerName()+((req.getServerPort()==80||req.getServerPort()==443)?"":":"+req.getServerPort());
        if(!settings.allowsOrigin(origin,own)){res.sendError(403,"Origin denied");return;}
        if(req.getRequestURI().equals("/api/v1/auth/bootstrap") && (forwarded||!localAddress(req.getRemoteAddr()))){res.sendError(403,"Bootstrap requires direct LAN access");return;}
        if(req.getRequestURI().equals("/api/v1/auth/bootstrap") && !localAddress(req.getServerName())&&!req.getServerName().equals("localhost")&&!settings.getAllowedOrigins().contains(own)){res.sendError(403,"Bootstrap requires an explicit local origin");return;}
        chain.doFilter(req,res);
    }
}
