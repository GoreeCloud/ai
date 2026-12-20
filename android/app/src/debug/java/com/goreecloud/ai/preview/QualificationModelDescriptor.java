package com.goreecloud.ai.preview;

import android.os.Build;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import java.io.File;
import java.io.FileDescriptor;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Debug qualification intake only. No model is admitted or loaded here. */
final class QualificationModelDescriptor {
    static final String FILE_NAME = "model.gguf";
    private static final long MAX_BYTES = 768L * 1024 * 1024;

    private QualificationModelDescriptor() {}

    /**
     * Runs off the UI thread. The caller must supply a dedicated app-private
     * directory under its own control, a trusted pin, and exclude writers for
     * the entire lease. Not an importer for arbitrary paths or content URIs.
     * The caller owns the returned still-open descriptor.
     */
    static ParcelFileDescriptor openPinned(File privateDirectory, long bytes, byte[] sha256)
            throws IOException {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            throw new IllegalStateException("Model verification must run off the UI thread");
        }
        if (bytes < 24 || bytes > MAX_BYTES || sha256 == null || sha256.length != 32) {
            throw new IOException("Invalid model pin");
        }
        // Keep the app's API 26 minimum; this unshipped qualifier needs atomic CLOEXEC.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw new IOException("Private model qualification requires Android API 30 or later");
        }
        byte[] expected = sha256.clone();
        checkInterrupted();
        try {
            FileDescriptor fd = Os.open(new File(privateDirectory, FILE_NAME).getPath(),
                    OsConstants.O_RDONLY | OsConstants.O_CLOEXEC | OsConstants.O_NOFOLLOW
                            | OsConstants.O_NONBLOCK, 0);
            try {
                StructStat before = Os.fstat(fd);
                if (!OsConstants.S_ISREG(before.st_mode) || before.st_size != bytes
                        || (before.st_mode & 0222) != 0) {
                    throw new IOException("Expected a nonwritable regular model file of the pinned size");
                }
                byte[] marker = new byte[4];
                if (Os.pread(fd, marker, 0, marker.length, 0) != marker.length
                        || marker[0] != 'G' || marker[1] != 'G'
                        || marker[2] != 'U' || marker[3] != 'F') {
                    throw new IOException("Unexpected model file header");
                }
                MessageDigest digest = MessageDigest.getInstance("SHA-256");
                byte[] buffer = new byte[64 * 1024];
                for (long offset = 0; offset < bytes;) {
                    checkInterrupted();
                    int count = Os.pread(fd, buffer, 0,
                            (int) Math.min(buffer.length, bytes - offset), offset);
                    if (count <= 0) throw new IOException("Incomplete model verification");
                    digest.update(buffer, 0, count);
                    offset += count;
                }
                StructStat after = Os.fstat(fd);
                if (before.st_size != after.st_size || before.st_mode != after.st_mode
                        || before.st_ctime != after.st_ctime || before.st_mtime != after.st_mtime
                        || !MessageDigest.isEqual(expected, digest.digest())) {
                    throw new IOException("Model file does not match its pin");
                }
                checkInterrupted();
                // Positional reads leave the shared offset at zero. Never reopen by path.
                return ParcelFileDescriptor.adoptFd(
                        Os.fcntlInt(fd, OsConstants.F_DUPFD_CLOEXEC, 0));
            } finally {
                try {
                    Os.close(fd);
                } catch (ErrnoException ignored) {
                    // Do not retry close: the descriptor number may have been reused.
                }
            }
        } catch (ErrnoException e) {
            throw new IOException("Could not verify the private model file", e);
        } catch (NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }

    private static void checkInterrupted() throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted()) {
            throw new InterruptedIOException("Model verification interrupted");
        }
    }
}
