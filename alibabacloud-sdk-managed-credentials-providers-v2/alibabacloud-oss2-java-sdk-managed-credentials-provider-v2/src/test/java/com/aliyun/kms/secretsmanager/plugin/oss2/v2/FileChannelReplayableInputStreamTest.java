package com.aliyun.kms.secretsmanager.plugin.oss2.v2;

import com.aliyun.kms.secretsmanager.plugin.oss2.v2.internal.FileChannelReplayableInputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

import static org.junit.Assert.*;

/**
 * {@link FileChannelReplayableInputStream} 的单元测试：mark/reset 重放与生命周期。
 */
public class FileChannelReplayableInputStreamTest {

    private static final byte[] CONTENT = "0123456789abcdef".getBytes();

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private FileInputStream fileIn;
    private FileChannelReplayableInputStream replayable;

    @Before
    public void setUp() throws IOException {
        File file = tmp.newFile("content.bin");
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(CONTENT);
        } finally {
            out.close();
        }
        fileIn = new FileInputStream(file);
        replayable = new FileChannelReplayableInputStream(fileIn);
    }

    @After
    public void tearDown() throws IOException {
        replayable.closeUnderlying();
    }

    @Test
    public void markSupportedTrue() {
        assertTrue(replayable.markSupported());
    }

    @Test
    public void readSingleByte() throws IOException {
        assertEquals(CONTENT[0] & 0xFF, replayable.read());
    }

    @Test
    public void readByteArrayRegion() throws IOException {
        byte[] buffer = new byte[8];
        assertEquals(4, replayable.read(buffer, 2, 4));
        assertEquals(CONTENT[0], buffer[2]);
        assertEquals(CONTENT[3], buffer[5]);
    }

    @Test
    public void skipAndAvailable() throws IOException {
        assertEquals(3, replayable.skip(3));
        assertEquals(CONTENT.length - 3, replayable.available());
    }

    @Test
    public void markAndResetReplaysFromMark() throws IOException {
        byte[] first = new byte[4];
        assertEquals(4, replayable.read(first));
        replayable.mark(0);
        byte[] consumed = new byte[4];
        assertEquals(4, replayable.read(consumed));

        replayable.reset();

        byte[] replay = new byte[4];
        assertEquals(4, replayable.read(replay));
        assertArrayEquals(consumed, replay);
    }

    @Test
    public void markRecordsNonZeroPosition() throws IOException {
        assertEquals(2, replayable.skip(2));
        replayable.mark(0);
        assertEquals(CONTENT[2] & 0xFF, replayable.read());
        replayable.reset();
        assertEquals(CONTENT[2] & 0xFF, replayable.read());
    }

    @Test
    public void markIgnoresReadLimit() throws IOException {
        replayable.mark(1);
        byte[] all = new byte[CONTENT.length];
        assertEquals(CONTENT.length, replayable.read(all));
        replayable.reset();
        assertEquals(CONTENT[0] & 0xFF, replayable.read());
    }

    @Test
    public void resetWithoutMarkThrows() {
        try {
            replayable.reset();
            fail("expected IOException");
        } catch (IOException e) {
            assertEquals("mark has not been called", e.getMessage());
        }
    }

    @Test
    public void markOnClosedChannelDoesNotRecordMark() throws IOException {
        replayable.closeUnderlying();
        replayable.mark(0);
        try {
            replayable.reset();
            fail("expected IOException");
        } catch (IOException e) {
            assertEquals("mark has not been called", e.getMessage());
        }
    }

    @Test
    public void closeIsNoOp() throws IOException {
        replayable.close();
        assertEquals(CONTENT[0] & 0xFF, replayable.read());
    }

    @Test
    public void closeUnderlyingClosesStream() throws IOException {
        replayable.closeUnderlying();
        try {
            replayable.read();
            fail("expected IOException");
        } catch (IOException expected) {
        }
    }

    @Test
    public void closeUnderlyingTwiceIsIdempotent() throws IOException {
        replayable.closeUnderlying();
        replayable.closeUnderlying();
    }

    @Test
    public void closeUnderlyingKeepsFileHandlePrivate() throws IOException {
        replayable.closeUnderlying();
        assertNotNull(fileIn);
        replayable.close();
    }
}