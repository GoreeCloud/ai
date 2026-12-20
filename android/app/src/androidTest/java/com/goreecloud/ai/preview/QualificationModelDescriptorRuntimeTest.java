package com.goreecloud.ai.preview;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.system.Os;
import android.system.OsConstants;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.security.MessageDigest;
import org.junit.Test;

/** Instrumented descriptor checks with synthetic bytes that never reach an engine. */
public final class QualificationModelDescriptorRuntimeTest {
    private static native int readSyntheticTail(int fd);

    @Test public void verifiesTheSameReadOnlyFileItReturns() throws Exception {
        boolean nativeFixture = "true".equals(
                InstrumentationRegistry.getArguments().getString("gcNativeDescriptor"));
        File dir = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getCacheDir().toPath(), "gcai-model-fixture-").toFile();
        File model = new File(dir, QualificationModelDescriptor.FILE_NAME);
        File renamed = new File(dir, "previous");
        byte[] original = new byte[65537];
        original[0] = 'G';
        original[1] = 'G';
        original[2] = 'U';
        original[3] = 'F';
        original[65536] = 7;
        byte[] pin = MessageDigest.getInstance("SHA-256").digest(original);
        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                if (nativeFixture) throw new AssertionError("Native fixture requires API 30+");
                IOException unsupported = assertThrows(IOException.class, () ->
                        QualificationModelDescriptor.openPinned(dir, original.length, pin));
                assertEquals("Private model qualification requires Android API 30 or later",
                        unsupported.getMessage());
                return;
            }
            assertThrows(IOException.class, () ->
                    QualificationModelDescriptor.openPinned(dir, original.length, pin));
            Files.write(model.toPath(), original);
            Os.chmod(model.getPath(), 0600);
            assertThrows(IOException.class, () ->
                    QualificationModelDescriptor.openPinned(dir, original.length, pin));
            Os.chmod(model.getPath(), 0400);
            assertThrows(IOException.class, () ->
                    QualificationModelDescriptor.openPinned(dir, original.length - 1, pin));
            assertThrows(IOException.class, () ->
                    QualificationModelDescriptor.openPinned(dir, original.length, new byte[32]));
            Thread.currentThread().interrupt();
            try {
                assertThrows(InterruptedIOException.class, () ->
                        QualificationModelDescriptor.openPinned(dir, original.length, pin));
            } finally {
                Thread.interrupted();
            }
            try (ParcelFileDescriptor held =
                         QualificationModelDescriptor.openPinned(dir, original.length, pin)) {
                Os.rename(model.getPath(), renamed.getPath());
                byte[] wrong = original.clone();
                wrong[65536] = 8;
                Files.write(model.toPath(), wrong);
                Os.chmod(model.getPath(), 0400);
                assertThrows(IOException.class, () ->
                        QualificationModelDescriptor.openPinned(dir, original.length, pin));
                byte[] first = new byte[4];
                assertEquals(OsConstants.O_RDONLY,
                        Os.fcntlInt(held.getFileDescriptor(), OsConstants.F_GETFL, 0)
                                & OsConstants.O_ACCMODE);
                assertEquals(OsConstants.FD_CLOEXEC,
                        Os.fcntlInt(held.getFileDescriptor(), OsConstants.F_GETFD, 0)
                                & OsConstants.FD_CLOEXEC);
                if (nativeFixture) {
                    System.loadLibrary("gc_descriptor_fixture");
                    // File path now points elsewhere. JNI calls the same native gate as the probe.
                    assertEquals(7, readSyntheticTail(held.getFd()));
                }
                assertEquals(4, Os.read(held.getFileDescriptor(), first, 0, first.length));
                assertArrayEquals(new byte[]{'G', 'G', 'U', 'F'}, first);
                if (nativeFixture) {
                    assertEquals(-1, readSyntheticTail(held.getFd()));
                    assertEquals(-1, readSyntheticTail(-1));
                    Bundle evidence = new Bundle();
                    evidence.putString("gcNativeDescriptor", "GC_DESCRIPTOR_JNI_PASSED");
                    InstrumentationRegistry.getInstrumentation().sendStatus(2, evidence);
                }
                byte[] last = new byte[1];
                assertEquals(1, Os.pread(held.getFileDescriptor(), last, 0, 1, original.length - 1));
                assertEquals(7, last[0]);
            }
            Files.delete(model.toPath());
            Os.symlink(renamed.getPath(), model.getPath());
            assertThrows(IOException.class, () ->
                    QualificationModelDescriptor.openPinned(dir, original.length, pin));
        } finally {
            Files.deleteIfExists(model.toPath());
            Files.deleteIfExists(renamed.toPath());
            Files.delete(dir.toPath());
        }
    }
}
