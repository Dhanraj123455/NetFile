import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Serves one client connection. Each instance has its own socket and streams.
 */
public final class ClientHandler implements Runnable {
    private final Socket socket;
    private final Path storage;

    public ClientHandler(Socket socket, Path storage) {
        this.socket = socket;
        this.storage = storage;
    }

    @Override
    public void run() {
        String remoteAddress = socket.getRemoteSocketAddress().toString();
        try (Socket client = socket;
             DataInputStream input = new DataInputStream(
                     new BufferedInputStream(client.getInputStream()));
             DataOutputStream output = new DataOutputStream(
                     new BufferedOutputStream(client.getOutputStream()))) {
            boolean connected = true;
            while (connected) {
                String command;
                try {
                    command = input.readUTF();
                } catch (IOException exception) {
                    break;
                }

                try {
                    switch (command) {
                        case Protocol.LIST:
                            listFiles(output);
                            log(remoteAddress, "LIST", "completed");
                            break;
                        case Protocol.UPLOAD:
                            receiveFile(input, output, remoteAddress);
                            break;
                        case Protocol.DOWNLOAD:
                            sendFile(input, output, remoteAddress);
                            break;
                        case Protocol.EXIT:
                            Protocol.writeStatus(output, Protocol.OK, "Disconnected.");
                            log(remoteAddress, "EXIT", "completed");
                            connected = false;
                            break;
                        default:
                            Protocol.writeStatus(output, Protocol.ERROR, "Unknown command.");
                            log(remoteAddress, command, "rejected: unknown command");
                    }
                } catch (IOException exception) {
                    log(remoteAddress, command, "failed: " + exception.getMessage());
                    try {
                        Protocol.writeStatus(output, Protocol.ERROR, "Request failed.");
                    } catch (IOException ignored) {
                        connected = false;
                    }
                    if (exception instanceof java.net.SocketException) {
                        connected = false;
                    }
                }
            }
        } catch (IOException exception) {
            log(remoteAddress, "CONNECTION", "closed: " + exception.getMessage());
        } finally {
            log(remoteAddress, "CONNECTION", "closed");
        }
    }

    private void listFiles(DataOutputStream output) throws IOException {
        try (Stream<Path> paths = Files.list(storage)) {
            Path[] files = paths.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toArray(Path[]::new);
            output.writeUTF(Protocol.OK);
            output.writeUTF("File list follows.");
            output.writeInt(files.length);
            for (Path file : files) {
                output.writeUTF(file.getFileName().toString());
                output.writeLong(Files.size(file));
            }
            output.flush();
        }
    }

    private void receiveFile(DataInputStream input, DataOutputStream output, String remote)
            throws IOException {
        String filename = input.readUTF();
        long fileSize = input.readLong();
        String expectedHash = input.readUTF();
        if (!Protocol.isSafeFilename(filename) || fileSize < 0 || !isSha256(expectedHash)) {
            Protocol.writeStatus(output, Protocol.ERROR, "Invalid filename or file metadata.");
            log(remote, "UPLOAD " + filename, "rejected: invalid metadata");
            return;
        }
        Path destination = storage.resolve(filename).normalize();
        if (!destination.getParent().equals(storage)) {
            Protocol.writeStatus(output, Protocol.ERROR, "Invalid filename or file metadata.");
            log(remote, "UPLOAD " + filename, "rejected: invalid destination");
            return;
        }
        if (Files.exists(destination)) {
            Protocol.writeStatus(output, Protocol.ERROR, "A file with that name already exists.");
            log(remote, "UPLOAD " + filename, "rejected: destination exists");
            return;
        }

        Path temporary = storage.resolve(".netfile-" + UUID.randomUUID() + ".part");
        Protocol.writeStatus(output, Protocol.READY, "Ready to receive file.");
        boolean installed = false;
        try {
            MessageDigest digest = FileTransfer.newSha256();
            try (DataOutputStream fileOutput = new DataOutputStream(
                    new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                FileTransfer.copyExactly(input, fileOutput, fileSize, digest);
            }
            String actualHash = FileTransfer.toHex(digest.digest());
            if (!actualHash.equalsIgnoreCase(expectedHash)) {
                Protocol.writeStatus(output, Protocol.ERROR, "SHA-256 verification failed.");
                log(remote, "UPLOAD " + filename, "failed: checksum mismatch");
                return;
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, destination);
            }
            installed = true;
            Protocol.writeStatus(output, Protocol.OK, "Upload verified and saved.");
            log(remote, "UPLOAD " + filename, "completed (" + fileSize + " bytes)");
        } finally {
            if (!installed) {
                Files.deleteIfExists(temporary);
            }
        }
    }

    private void sendFile(DataInputStream input, DataOutputStream output, String remote)
            throws IOException {
        String filename = input.readUTF();
        if (!Protocol.isSafeFilename(filename)) {
            Protocol.writeStatus(output, Protocol.ERROR, "File not found or invalid filename.");
            log(remote, "DOWNLOAD " + filename, "rejected: invalid filename");
            return;
        }
        Path file = storage.resolve(filename).normalize();
        if (!file.getParent().equals(storage) || !Files.isRegularFile(file)) {
            Protocol.writeStatus(output, Protocol.ERROR, "File not found or invalid filename.");
            log(remote, "DOWNLOAD " + filename, "rejected: not found or invalid");
            return;
        }

        long fileSize = Files.size(file);
        String hash = FileTransfer.sha256(file);
        output.writeUTF(Protocol.OK);
        output.writeUTF("File is ready.");
        output.writeLong(fileSize);
        output.writeUTF(hash);
        output.flush();

        MessageDigest digest = FileTransfer.newSha256();
        try (DataInputStream fileInput = new DataInputStream(
                new BufferedInputStream(Files.newInputStream(file)))) {
            FileTransfer.copyExactly(fileInput, output, fileSize, digest);
        }
        String sentHash = FileTransfer.toHex(digest.digest());
        if (!sentHash.equals(hash)) {
            log(remote, "DOWNLOAD " + filename, "failed: file changed during transfer");
            return;
        }
        output.flush();
        log(remote, "DOWNLOAD " + filename, "completed (" + fileSize + " bytes)");
    }

    private static boolean isSha256(String value) {
        if (value == null || value.length() != 64) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char character = value.charAt(i);
            if (!((character >= '0' && character <= '9')
                    || (character >= 'a' && character <= 'f')
                    || (character >= 'A' && character <= 'F'))) {
                return false;
            }
        }
        return true;
    }

    private static void log(String remote, String operation, String result) {
        System.out.println("[" + remote + "] " + operation + ": " + result);
    }
}
