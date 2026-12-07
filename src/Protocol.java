import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Wire protocol shared by the NetFile client and server.
 *
 * Each command begins with writeUTF(command). The command-specific metadata
 * follows, and a file payload is exactly the advertised number of raw bytes.
 * The stream is then ready for the next command; TCP packet boundaries are
 * never treated as message boundaries.
 */
public final class Protocol {
    public static final String LIST = "LIST";
    public static final String UPLOAD = "UPLOAD";
    public static final String DOWNLOAD = "DOWNLOAD";
    public static final String EXIT = "EXIT";

    public static final String OK = "OK";
    public static final String READY = "READY";
    public static final String ERROR = "ERROR";

    public static final int BUFFER_SIZE = 64 * 1024;
    public static final int MAX_LIST_ENTRIES = 100_000;

    private Protocol() {
    }

    public static void writeStatus(DataOutputStream output, String status, String message)
            throws IOException {
        output.writeUTF(status);
        output.writeUTF(message);
        output.flush();
    }

    public static String readStatus(DataInputStream input, String expected)
            throws IOException {
        String status = input.readUTF();
        String message = input.readUTF();
        if (!expected.equals(status)) {
            throw new IOException("Server returned " + status + ": " + message);
        }
        return message;
    }

    /**
     * Accept only a single, ordinary filename. This prevents path traversal
     * and also keeps paths independent of the operating system.
     */
    public static boolean isSafeFilename(String filename) {
        if (filename == null || filename.isEmpty() || filename.length() > 255
                || !filename.equals(filename.trim())
                || ".".equals(filename) || "..".equals(filename)) {
            return false;
        }

        for (int i = 0; i < filename.length(); i++) {
            char character = filename.charAt(i);
            if (Character.isISOControl(character) || character == '/'
                    || character == '\\' || character == ':'
                    || character == '<' || character == '>'
                    || character == '"' || character == '|'
                    || character == '?' || character == '*') {
                return false;
            }
        }

        try {
            Path path = Paths.get(filename);
            return !path.isAbsolute() && path.getNameCount() == 1
                    && filename.equals(path.getFileName().toString());
        } catch (InvalidPathException exception) {
            return false;
        }
    }
}
