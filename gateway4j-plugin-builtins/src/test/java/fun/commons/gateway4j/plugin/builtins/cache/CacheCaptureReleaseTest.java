package fun.commons.gateway4j.plugin.builtins.cache;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.core.io.buffer.PooledDataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * S23-B3 F 步（与 {@code PluginBodySupportReleaseTest} 同款钉，覆盖缓存捕获装饰器）：
 * {@code CacheCaptureDecorator} 聚合写回体时每个<b>源</b> DataBuffer 读完即
 * {@link DataBufferUtils#release}——SCG 写回链（{@code connection.inbound()
 * .receive().retain()}）把 Netty 池化 buffer 交给消费方，聚合路径交给写回的是
 * 新包的 buffer，源 buffer 不释放等于每个缓存未命中请求泄漏一份响应体。聚合被
 * 取消时已消费的源 buffer 同样不得泄漏。
 *
 * <p>用可计数的 DataBuffer 桩（{@link DataBufferUtils#release} 只对
 * {@link PooledDataBuffer} 生效）断言 release 次数。</p>
 */
class CacheCaptureReleaseTest {

    private static final DefaultDataBufferFactory FACTORY = DefaultDataBufferFactory.sharedInstance;
    private static final String DECO_KEY =
            fun.commons.gateway4j.common.constant.GatewayConstants.RESPONSE_DECORATOR_FACTORY_KEY;

    private CachePlugin plugin;

    @BeforeEach
    void setUp() {
        plugin = new CachePlugin();
        plugin.onConfigChange(new fun.commons.gateway4j.plugin.api.PluginConfig("cache", "{\"ttlSeconds\":300}", 1));
    }

    @AfterEach
    void tearDown() {
        plugin.onDestroy();
    }

    /** 未命中路径 → 桥工厂解析 → 装饰器写回（状态码先于写回就位，模拟真转发）。 */
    private Mono<Void> writeThroughBridge(MockServerWebExchange exchange, Flux<DataBuffer> body) {
        return plugin.execute(exchange, ex -> {
            ex.getResponse().setStatusCode(HttpStatus.OK);
            @SuppressWarnings("unchecked")
            Function<ServerHttpResponse, ServerHttpResponse> factory =
                    (Function<ServerHttpResponse, ServerHttpResponse>) ex.getAttributes().get(DECO_KEY);
            assertNotNull(factory, "未命中必须注册捕获工厂");
            return factory.apply(ex.getResponse()).writeWith(body);
        });
    }

    /** 快乐路径：两个源 buffer 聚合写回，每个恰好 release 一次；写回体不坏。 */
    @Test
    void captureAggregationReleasesEverySourceBufferExactlyOnce() {
        CountingDataBuffer b1 = new CountingDataBuffer("{\"hit\":".getBytes(StandardCharsets.UTF_8));
        CountingDataBuffer b2 = new CountingDataBuffer("1}".getBytes(StandardCharsets.UTF_8));
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/release/happy").build()).build();

        writeThroughBridge(exchange, Flux.just((DataBuffer) b1, b2)).block();

        assertEquals(1, b1.releaseCount(), "源 buffer 1 读完即释放");
        assertEquals(1, b2.releaseCount(), "源 buffer 2 读完即释放");
        assertEquals("{\"hit\":1}", exchange.getResponse().getBodyAsString().block(),
                "聚合写回体不被释放逻辑破坏");
    }

    /** 中途取消：已消费的源 buffer 不得泄漏。 */
    @Test
    void captureCancellationReleasesAlreadyConsumedSourceBuffers() throws Exception {
        CountingDataBuffer b1 = new CountingDataBuffer("first".getBytes(StandardCharsets.UTF_8));
        CountDownLatch consumed = new CountDownLatch(1);
        MockServerWebExchange exchange = MockServerWebExchange.builder(
                MockServerHttpRequest.get("/release/cancel").build()).build();

        Flux<DataBuffer> source = Flux.<DataBuffer>just(b1)
                .doOnNext(buf -> consumed.countDown())
                .concatWith(Flux.never());

        reactor.core.Disposable subscription = writeThroughBridge(exchange, source).subscribe();
        assertTrue(consumed.await(2, TimeUnit.SECONDS), "第一个源 buffer 必须已投递");
        subscription.dispose();

        assertEquals(1, b1.releaseCount(), "取消时已消费的源 buffer 必须已释放");
    }

    /**
     * 可计数桩：数据面全部委托 {@link DefaultDataBuffer}，release/retain 计数。
     * 桩是 pooled（{@link PooledDataBuffer}），DataBufferUtils.release 才会真正调进来。
     */
    private static final class CountingDataBuffer implements DataBuffer, PooledDataBuffer {

        private final DefaultDataBuffer delegate;
        final AtomicInteger releases = new AtomicInteger();

        CountingDataBuffer(byte[] bytes) {
            this.delegate = FACTORY.wrap(bytes);
        }

        int releaseCount() {
            return releases.get();
        }

        @Override
        public DataBufferFactory factory() {
            return delegate.factory();
        }

        @Override
        public int indexOf(java.util.function.IntPredicate predicate, int fromIndex) {
            return delegate.indexOf(predicate, fromIndex);
        }

        @Override
        public int lastIndexOf(java.util.function.IntPredicate predicate, int fromIndex) {
            return delegate.lastIndexOf(predicate, fromIndex);
        }

        @Override
        public int readableByteCount() {
            return delegate.readableByteCount();
        }

        @Override
        public int writableByteCount() {
            return delegate.writableByteCount();
        }

        @Override
        public int capacity() {
            return delegate.capacity();
        }

        @Override
        public DataBuffer capacity(int capacity) {
            delegate.capacity(capacity);
            return this;
        }

        @Override
        public DataBuffer ensureWritable(int capacity) {
            delegate.ensureWritable(capacity);
            return this;
        }

        @Override
        public int readPosition() {
            return delegate.readPosition();
        }

        @Override
        public DataBuffer readPosition(int position) {
            delegate.readPosition(position);
            return this;
        }

        @Override
        public int writePosition() {
            return delegate.writePosition();
        }

        @Override
        public DataBuffer writePosition(int position) {
            delegate.writePosition(position);
            return this;
        }

        @Override
        public byte getByte(int index) {
            return delegate.getByte(index);
        }

        @Override
        public byte read() {
            return delegate.read();
        }

        @Override
        public DataBuffer read(byte[] target) {
            delegate.read(target);
            return this;
        }

        @Override
        public DataBuffer read(byte[] target, int offset, int length) {
            delegate.read(target, offset, length);
            return this;
        }

        @Override
        public DataBuffer write(byte b) {
            delegate.write(b);
            return this;
        }

        @Override
        public DataBuffer write(byte[] bytes) {
            delegate.write(bytes);
            return this;
        }

        @Override
        public DataBuffer write(byte[] bytes, int offset, int length) {
            delegate.write(bytes, offset, length);
            return this;
        }

        @Override
        public DataBuffer write(DataBuffer... buffers) {
            for (DataBuffer buffer : buffers) {
                delegate.write(buffer.toString(StandardCharsets.ISO_8859_1).getBytes(StandardCharsets.ISO_8859_1));
            }
            return this;
        }

        @Override
        public DataBuffer write(java.nio.ByteBuffer... buffers) {
            delegate.write(buffers);
            return this;
        }

        @Override
        public DataBuffer slice(int index, int length) {
            return delegate.slice(index, length);
        }

        @Override
        public DataBuffer split(int index) {
            return delegate.split(index);
        }

        @Override
        public java.nio.ByteBuffer asByteBuffer() {
            return delegate.asByteBuffer();
        }

        @Override
        public java.nio.ByteBuffer asByteBuffer(int index, int length) {
            return delegate.asByteBuffer(index, length);
        }

        @Override
        public ByteBuffer toByteBuffer(int index, int length) {
            return delegate.toByteBuffer(index, length);
        }

        @Override
        public void toByteBuffer(int index, java.nio.ByteBuffer dest, int destIndex, int length) {
            delegate.toByteBuffer(index, dest, destIndex, length);
        }

        @Override
        public ByteBufferIterator readableByteBuffers() {
            return new SingleIterator(delegate.toByteBuffer(delegate.readPosition(), delegate.readableByteCount()));
        }

        @Override
        public ByteBufferIterator writableByteBuffers() {
            return new SingleIterator(delegate.toByteBuffer(delegate.writePosition(),
                    delegate.writableByteCount()));
        }

        @Override
        public String toString(int index, int length, java.nio.charset.Charset charset) {
            return delegate.toString(index, length, charset);
        }

        @Override
        public boolean isAllocated() {
            return true;
        }

        @Override
        public PooledDataBuffer retain() {
            return this;
        }

        @Override
        public PooledDataBuffer touch(Object hint) {
            return this;
        }

        @Override
        public boolean release() {
            releases.incrementAndGet();
            return true;
        }
    }

    /** 单元素 ByteBuffer 迭代器（{@link DataBuffer.ByteBufferIterator} 最小实现）。 */
    private static final class SingleIterator implements DataBuffer.ByteBufferIterator {

        private final ByteBuffer buffer;
        private boolean moved;

        SingleIterator(ByteBuffer buffer) {
            this.buffer = buffer;
        }

        @Override
        public boolean hasNext() {
            return !moved;
        }

        @Override
        public ByteBuffer next() {
            if (moved) {
                throw new NoSuchElementException();
            }
            moved = true;
            return buffer;
        }

        @Override
        public void close() {
            // no-op（无外部资源）
        }
    }
}
