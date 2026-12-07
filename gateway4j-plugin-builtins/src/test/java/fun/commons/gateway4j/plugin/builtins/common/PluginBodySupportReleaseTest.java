package fun.commons.gateway4j.plugin.builtins.common;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.core.io.buffer.DefaultDataBuffer;
import org.springframework.core.io.buffer.DefaultDataBufferFactory;
import org.springframework.core.io.buffer.PooledDataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S23-B3（票面追加②）：{@link PluginBodySupport#transformResponseBody} 聚合响应体时
 * 每个<b>源</b> DataBuffer 读完即 {@link DataBufferUtils#release}——响应体改写本批
 * （S23-B2 晚绑定桥）才真正生效，源 buffer 是 Netty 池化内存，不释放等于每请求泄漏。
 * 聚合失败（transformer 抛错）与被取消时同样不得泄漏。
 *
 * <p>用可计数的 DataBuffer 桩（{@link DataBufferUtils#release} 只对
 * {@link PooledDataBuffer} 生效，故桩须同时实现该接口）断言 release 次数。</p>
 */
class PluginBodySupportReleaseTest {

    private static final DefaultDataBufferFactory FACTORY = DefaultDataBufferFactory.sharedInstance;

    private static final Function<String, String> IDENTITY = Function.identity();

    /**
     * 可计数桩：数据面全部委托 {@link DefaultDataBuffer}，release/retain 计数。
     * 桩是 pooled（{@link PooledDataBuffer}），DataBufferUtils.release 才会真正调进来。
     */
    private static final class CountingDataBuffer implements DataBuffer, PooledDataBuffer {

        private final DefaultDataBuffer delegate;
        final AtomicInteger releases = new AtomicInteger();
        final AtomicInteger retains = new AtomicInteger();

        CountingDataBuffer(byte[] bytes) {
            this.delegate = FACTORY.wrap(bytes);
        }

        int releaseCount() {
            return releases.get();
        }

        // ---- DataBuffer：全部委托 ----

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
        public java.nio.ByteBuffer toByteBuffer(int index, int length) {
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

        // ---- PooledDataBuffer：计数 ----

        @Override
        public boolean isAllocated() {
            return true;
        }

        @Override
        public PooledDataBuffer retain() {
            retains.incrementAndGet();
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

    private static HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    /** 快乐路径：N 个源 buffer 聚合写回，每个源 buffer 恰好 release 一次。 */
    @Test
    void everySourceBufferIsReleasedExactlyOnceOnHappyPath() {
        CountingDataBuffer b1 = new CountingDataBuffer("{\"a\":".getBytes(StandardCharsets.UTF_8));
        CountingDataBuffer b2 = new CountingDataBuffer("1,\"b\":\"".getBytes(StandardCharsets.UTF_8));
        CountingDataBuffer b3 = new CountingDataBuffer("x\"}".getBytes(StandardCharsets.UTF_8));

        Mono<DataBuffer> aggregated =
                PluginBodySupport.transformResponseBody(Flux.just(b1, b2, b3), IDENTITY, jsonHeaders());

        String body = aggregated.block().toString(StandardCharsets.UTF_8);
        assertEquals("{\"a\":1,\"b\":\"x\"}", body, "聚合结果不被释放逻辑破坏");
        assertEquals(1, b1.releaseCount(), "源 buffer 1 读完即释放");
        assertEquals(1, b2.releaseCount(), "源 buffer 2 读完即释放");
        assertEquals(1, b3.releaseCount(), "源 buffer 3 读完即释放");
    }

    /** 聚合失败（transformer 抛错）：错误照常传播，源 buffer 也不得泄漏。 */
    @Test
    void transformerFailureStillReleasesEverySourceBuffer() {
        CountingDataBuffer b1 = new CountingDataBuffer("aa".getBytes(StandardCharsets.UTF_8));
        CountingDataBuffer b2 = new CountingDataBuffer("bb".getBytes(StandardCharsets.UTF_8));
        HttpHeaders headers = jsonHeaders();

        assertThrows(RuntimeException.class, () -> PluginBodySupport.transformResponseBody(
                Flux.just(b1, b2), body -> {
                    throw new IllegalStateException("transformer boom");
                }, headers).block());

        assertEquals(1, b1.releaseCount(), "聚合失败时源 buffer 1 必须已释放（release 先于 transformer）");
        assertEquals(1, b2.releaseCount(), "聚合失败时源 buffer 2 必须已释放");
    }

    /** 中途取消：已消费的源 buffer 不得泄漏，且 Mono 永不完成。 */
    @Test
    void cancellationReleasesAlreadyConsumedSourceBuffers() throws Exception {
        CountingDataBuffer b1 = new CountingDataBuffer("first".getBytes(StandardCharsets.UTF_8));
        CountDownLatch consumed = new CountDownLatch(1);

        Flux<DataBuffer> source = Flux.<DataBuffer>just(b1)
                .doOnNext(buf -> consumed.countDown()) // 同步链上：doOnNext 之后 reduce 立即消费
                .concatWith(Flux.never());

        reactor.core.Disposable subscription =
                PluginBodySupport.transformResponseBody(source, IDENTITY, jsonHeaders()).subscribe();
        assertTrue(consumed.await(2, TimeUnit.SECONDS), "第一个 buffer 必须已投递");
        subscription.dispose();

        assertEquals(1, b1.releaseCount(), "取消时已消费的源 buffer 必须已释放");
    }
}
