import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Streaming file-transfer helpers. File contents are never accumulated in
 * memory; transfers use a fixed-size buffer and an exact byte count.
 */
public final class FileTransfer {
    private FileTransfer() {
    }

    public static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("This Java runtime does not provide SHA-256", exception);
        }
    }

    public static String sha256(Path file) throws IOException {
        MessageDigest digest = newSha256();
        byte[] buffer = new byte[Protocol.BUFFER_SIZE];
        try (InputStream input = new BufferedInputStream(Files.newInputStream(file))) {
            int bytesRead;
            while ((bytesRead = input.read(buffer)) != -1) {
                digest.update(buffer, 0, bytesRead);
            }
        }
        return toHex(digest.digest());
    }

    /**
     * Copies exactly byteCount bytes, tolerating partial reads and updating
     * the digest for each block. EOF before byteCount is an incomplete transfer.
     */
    public static void copyExactly(InputStream input, OutputStream output, long byteCount,
                                   MessageDigest digest) throws IOException {
        byte[] buffer = new byte[Protocol.BUFFER_SIZE];
        long remaining = byteCount;
        while (remaining > 0) {
            int requested = (int) Math.min(buffer.length, remaining);
            int bytesRead = input.read(buffer, 0, requested);
            if (bytesRead == -1) {
                throw new IOException("Connection ended before all file bytes arrived");
            }
            if (bytesRead == 0) {
                continue;
            }
            output.write(buffer, 0, bytesRead);
            digest.update(buffer, 0, bytesRead);
            remaining -= bytesRead;
        }
        output.flush();
    }

    public static String toHex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(String.format("%02x", value & 0xff));
        }
        return result.toString();
    }
}
