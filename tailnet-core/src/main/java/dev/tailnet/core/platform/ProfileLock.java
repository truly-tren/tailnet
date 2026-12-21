// SPDX-License-Identifier: AGPL-3.0-only
package dev.tailnet.core.platform;

import java.io.Closeable;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Optional;

/**
 * Prevents two Minecraft windows from launching tsnet against the exact same
 * profile state directory simultaneously.
 */
public final class ProfileLock implements Closeable {
    private final FileChannel channel;
    private final FileLock lock;

    private ProfileLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    public static Optional<ProfileLock> tryAcquire(Path lockFile) {
        FileChannel ch = null;
        try {
            Path parent = lockFile.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            ch = FileChannel.open(lockFile,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE);
            FileLock fl = ch.tryLock();
            if (fl == null) {
                ch.close();
                return Optional.empty();
            }
            return Optional.of(new ProfileLock(ch, fl));
        } catch (OverlappingFileLockException | IOException e) {
            if (ch != null) {
                try {
                    ch.close();
                } catch (IOException ignored) {
                }
            }
            return Optional.empty();
        }
    }

    @Override
    public void close() {
        try {
            if (lock.isValid()) {
                lock.release();
            }
        } catch (IOException ignored) {
        }
        try {
            channel.close();
        } catch (IOException ignored) {
        }
    }
}
