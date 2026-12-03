package fun.commons.gateway4j.plugin.builtins.cache;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;

import java.io.Serializable;

public class CachedResponse implements Serializable {

    @java.io.Serial
    private static final long serialVersionUID = 1L;

    private final long createdAt;
    private final int ttlSeconds;
    private final byte[] body;
    private final HttpHeaders headers;
    private final HttpStatus statusCode;

    public CachedResponse(long createdAt, int ttlSeconds, byte[] body,
                          HttpHeaders headers, HttpStatus statusCode) {
        this.createdAt = createdAt;
        this.ttlSeconds = ttlSeconds;
        // S20-B3 防御性拷贝：缓存条目与调用方解耦（存取各拷一次，避免写路径复用
        // buffer 造成缓存内容被后续请求改写）
        this.body = body != null ? body.clone() : null;
        this.headers = headers;
        this.statusCode = statusCode;
    }

    public boolean isExpired() {
        return System.currentTimeMillis() - createdAt > ttlSeconds * 1000L;
    }

    public byte[] getBody() { return body != null ? body.clone() : null; }
    public HttpHeaders getHeaders() { return headers; }
    public HttpStatus getStatusCode() { return statusCode; }
    public long getCreatedAt() { return createdAt; }
    public int getTtlSeconds() { return ttlSeconds; }
}
