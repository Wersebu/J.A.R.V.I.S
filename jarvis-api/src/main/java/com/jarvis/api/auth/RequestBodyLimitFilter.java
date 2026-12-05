package com.jarvis.api.auth;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.stereotype.Component;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import java.io.*;

/** Bound one request, including chunked bodies; this is not a conversation or usage quota. */
@Component @Order(-180)
public class RequestBodyLimitFilter extends OncePerRequestFilter {
    private static final long JSON_LIMIT=4L*1024*1024,MULTIPART_LIMIT=20L*1024*1024;
    private static final class TooLarge extends IOException {}
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
        long limit=request.getContentType()!=null&&request.getContentType().startsWith("multipart/")?MULTIPART_LIMIT:JSON_LIMIT;
        if(request.getContentLengthLong()>limit){response.sendError(413,"Request body too large");return;}
        var wrapped=new HttpServletRequestWrapper(request){
            private ServletInputStream bounded;
            @Override public ServletInputStream getInputStream()throws IOException {
                if(bounded==null){var source=super.getInputStream();bounded=new ServletInputStream(){
                    long read;
                    private void count(int n)throws TooLarge{if(n>0&&((read+=n)>limit))throw new TooLarge();}
                    @Override public int read()throws IOException{int b=source.read();count(b<0?0:1);return b;}
                    @Override public int read(byte[] b,int off,int len)throws IOException{int n=source.read(b,off,(int)Math.min(len,limit-read+1));count(n);return n;}
                    @Override public boolean isFinished(){return source.isFinished();}
                    @Override public boolean isReady(){return source.isReady();}
                    @Override public void setReadListener(ReadListener listener){source.setReadListener(listener);}
                };}return bounded;
            }
            @Override public BufferedReader getReader()throws IOException{return new BufferedReader(new InputStreamReader(getInputStream(),getCharacterEncoding()==null?"UTF-8":getCharacterEncoding()));}
        };
        try{chain.doFilter(wrapped,response);}catch(TooLarge e){if(!response.isCommitted())response.sendError(413,"Request body too large");}
    }
}
