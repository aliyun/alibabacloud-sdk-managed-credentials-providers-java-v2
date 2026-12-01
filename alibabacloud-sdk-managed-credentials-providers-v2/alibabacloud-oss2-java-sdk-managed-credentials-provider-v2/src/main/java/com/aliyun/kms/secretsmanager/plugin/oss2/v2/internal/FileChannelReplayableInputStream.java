package com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.channels.FileChannel;

/**
 * 基于共享 {@link FileChannel} 位置的 {@link FileInputStream} 可重放视图。
 *
 * <p>三处有意为之的设计：{@code mark()} 忽略 readlimit（SDK 对无界流调用 {@code mark(0)}）；
 * {@code close()} 是空操作，因为传输层每次尝试后都会关闭请求体；{@code mark()} 记录当前位置，
 * 分片偏移流因此可以从该偏移重放。</p>
 *
 * <p><b>内部实现，不属于对外 API</b>：仅为插件构建流程与同仓测试使用，随时可能调整。</p>
 */
public class FileChannelReplayableInputStream extends InputStream {

    private static final long NO_MARK = -1L;

    private final FileInputStream in;
    private final FileChannel channel;
    private long markPos = NO_MARK;

    public FileChannelReplayableInputStream(FileInputStream in) throws IOException {
        this.in = in;
        this.channel = in.getChannel();
    }

    @Override
    public boolean markSupported() {
        return true;
    }

    @Override
    public synchronized void mark(int readlimit) {
        try {
            markPos = channel.position();
        } catch (IOException e) {
            // 通道位置不可读时退化为未标记，reset() 会按未调用 mark 失败。
            markPos = NO_MARK;
        }
    }

    @Override
    public synchronized void reset() throws IOException {
        if (markPos == NO_MARK) {
            throw new IOException("mark has not been called");
        }
        channel.position(markPos);
    }

    @Override
    public int read() throws IOException {
        return in.read();
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        return in.read(b, off, len);
    }

    @Override
    public long skip(long n) throws IOException {
        return in.skip(n);
    }

    @Override
    public int available() throws IOException {
        return in.available();
    }

    /** 空操作，避免传输层每次尝试的关闭动作破坏重放。 */
    @Override
    public void close() {
    }

    /** 整个操作结束后关闭底层流。 */
    public void closeUnderlying() throws IOException {
        in.close();
    }
}