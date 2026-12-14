package org.dynamisengine.barista.server;

import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

final class Exchange extends HttpExchange {
    private final URI uri;
    private final String method;
    private final Headers request = new Headers(), response = new Headers();
    final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    InputStream input;
    OutputStream output = bytes;
    int code = -1;
    Exchange(String method, String path, String body, String token) {
        this.method=method; this.uri=URI.create(path);
        input=new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
        request.set("Host","127.0.0.1:8080");
        if (token != null) request.set("Authorization","Bearer "+token);
    }
    String body() { return bytes.toString(StandardCharsets.UTF_8); }
    public Headers getRequestHeaders(){return request;}
    public Headers getResponseHeaders(){return response;}
    public URI getRequestURI(){return uri;}
    public String getRequestMethod(){return method;}
    public HttpContext getHttpContext(){return null;}
    public void close(){}
    public InputStream getRequestBody(){return input;}
    public OutputStream getResponseBody(){return output;}
    public void sendResponseHeaders(int status,long length){code=status;}
    public InetSocketAddress getRemoteAddress(){return getLocalAddress();}
    public int getResponseCode(){return code;}
    public InetSocketAddress getLocalAddress(){return new InetSocketAddress("127.0.0.1",8080);}
    public String getProtocol(){return "HTTP/1.1";}
    public Object getAttribute(String k){return null;}
    public void setAttribute(String k,Object v){}
    public void setStreams(InputStream i,OutputStream o){input=i;output=o;}
    public HttpPrincipal getPrincipal(){return null;}
}
