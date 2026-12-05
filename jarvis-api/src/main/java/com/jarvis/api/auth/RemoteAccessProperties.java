package com.jarvis.api.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;
import java.net.URI;
import java.util.Set;

@Component
@ConfigurationProperties("jarvis.remote")
public class RemoteAccessProperties {
    private boolean enabled;
    private String publicBaseUrl="";
    private Set<String> trustedProxies=Set.of("127.0.0.1","::1");
    private Set<String> allowedOrigins=Set.of();
    @org.springframework.beans.factory.annotation.Autowired(required=false) private org.springframework.core.env.Environment environment;
    public boolean isEnabled(){return enabled;} public void setEnabled(boolean v){enabled=v;}
    public String getPublicBaseUrl(){return publicBaseUrl;} public void setPublicBaseUrl(String v){publicBaseUrl=v.endsWith("/")?v.substring(0,v.length()-1):v;}
    public Set<String> getTrustedProxies(){return trustedProxies;} public void setTrustedProxies(Set<String> v){trustedProxies=Set.copyOf(v);}
    public Set<String> getAllowedOrigins(){return allowedOrigins;} public void setAllowedOrigins(Set<String> v){allowedOrigins=Set.copyOf(v);}
    public boolean trustsProxy(String peer){
        if(peer==null||!peer.matches("[0-9a-fA-F:.]+"))return false;
        try{var address=java.net.InetAddress.getByName(peer);for(String configured:trustedProxies)if(address.equals(java.net.InetAddress.getByName(configured)))return true;return false;}catch(java.net.UnknownHostException e){return false;}
    }
    @jakarta.annotation.PostConstruct public void validate(){
        if(environment!=null&&!environment.getProperty("server.forward-headers-strategy","none").equalsIgnoreCase("none"))throw new IllegalStateException("Use server.forward-headers-strategy=none; RemoteBoundaryFilter owns forwarding trust");
        if(trustedProxies.stream().anyMatch(p->!p.matches("[0-9a-fA-F:.]+")))throw new IllegalStateException("Trusted proxies must be literal addresses");
        if(enabled){URI u=URI.create(publicBaseUrl);if(!"https".equals(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||!(u.getPath().isEmpty()||u.getPath().equals("/")))throw new IllegalStateException("Remote public-base-url must be an HTTPS origin");}
        for(String origin:allowedOrigins){URI u=URI.create(origin);if(u.getHost()==null||u.getUserInfo()!=null||u.getQuery()!=null||u.getFragment()!=null||!u.getPath().isEmpty()||!(u.getScheme().equals("https")||u.getScheme().equals("http")))throw new IllegalStateException("Invalid allowed origin");}
    }
    public boolean allowsOrigin(String origin,String requestOrigin){
        return origin==null || origin.equals(requestOrigin) || allowedOrigins.contains(origin) || (enabled && origin.equals(publicBaseUrl));
    }
}
