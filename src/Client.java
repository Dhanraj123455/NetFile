import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.ConnectException;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Scanner;

/**
 * NetFile terminal client. Usage: java -cp out Client <host> <port>
 */
public final class Client {
    private Client() {
    }

    public static void main(String[] arguments) {
        if (arguments.length != 2) {
            System.out.println("Usage: java -cp out Client <server-ip-or-hostname> <port>");
            return;
        }

        try {
            int port = Integer.parseInt(arguments[1]);
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("Port must be between 1 and 65535.");
            }
            Path downloads = Paths.get("client_downloads").toAbsolutePath().normalize();
            Files.createDirectories(downloads);
            run(arguments[0], port, downloads);
        } catch (NumberFormatException exception) {
            System.err.println("Invalid port number.");
        } catch (IllegalArgumentException | IOException exception) {
            System.err.println("Client could not start: " + exception.getMessage());
        }
    }

    private static void run(String host, int port, Path downloads) throws IOException {
        // Socket(host, port) establishes a real TCP connection to the server.
        try (Socket socket = new Socket(host, port);
             DataInputStream input = new DataInputStream(
                     new BufferedInputStream(socket.getInputStream()));
             DataOutputStream output = new DataOutputStream(
                     new BufferedOutputStream(socket.getOutputStream()));
             Scanner scanner = new Scanner(System.in)) {
            System.out.println("Connected to " + host + ":" + port);
            boolean connected = true;
            while (connected) {
                System.out.println();
                System.out.println("1. List files");
                System.out.println("2. Upload file");
                System.out.println("3. Download file");
                System.out.println("4. EXIT");
                System.out.print("Select: ");
                if (!scanner.hasNextLine()) {
                    sendExit(output, input);
                    break;
                }

                String choice = scanner.nextLine().trim();
                try {
                    switch (choice) {
                        case "1":
                            listFiles(input, output);
                            break;
                        case "2":
                            System.out.print("Local file path: ");
                            upload(scanner.nextLine().trim(), input, output);
                            break;
                        case "3":
                            System.out.print("Server filename: ");
                            download(scanner.nextLine().trim(), input, output, downloads);
                            break;
                        case "4":
                        case "EXIT":
                            sendExit(output, input);
                            connected = false;
                            break;
                        default:
                            System.out.println("Invalid selection.");
                    }
                } catch (IOException exception) {
                    System.out.println("Operation failed: " + exception.getMessage());
                    if (socket.isClosed() || socket.isInputShutdown()) {
                        connected = false;
                    }
                }
            }
        } catch (ConnectException exception) {
            throw new IOException("Could not connect: server is offline or unreachable.", exception);
        }
    }

    private static void listFiles(DataInputStream input, DataOutputStream output) throws IOException {
        output.writeUTF(Protocol.LIST);
        output.flush();
        String status = input.readUTF();
        String message = input.readUTF();
        if (!Protocol.OK.equals(status)) {
            throw new IOException(message);
        }
        int count = input.readInt();
        if (count < 0 || count > Protocol.MAX_LIST_ENTRIES) {
            throw new IOException("Server returned an invalid file count.");
        }
        System.out.println("Available files:");
        if (count == 0) {
            System.out.println("  (no files)");
        }
        for (int i = 0; i < count; i++) {
            System.out.println("  " + input.readUTF() + " (" + input.readLong() + " bytes)");
        }
    }

    private static void upload(String localName, DataInputStream input, DataOutputStream output)
            throws IOException {
        if (localName.isEmpty()) {
            throw new IOException("Local path cannot be empty.");
        }
        Path source = Paths.get(localName).toAbsolutePath().normalize();
        if (!Files.isRegularFile(source)) {
            throw new IOException("Local file does not exist or is not a regular file.");
        }
        String filename = source.getFileName().toString();
        if (!Protocol.isSafeFilename(filename)) {
            throw new IOException("Invalid filename.");
        }

        long fileSize = Files.size(source);
        String hash = FileTransfer.sha256(source);
        output.writeUTF(Protocol.UPLOAD);
        output.writeUTF(filename);
        output.writeLong(fileSize);
        output.writeUTF(hash);
        output.flush();
        String status = input.readUTF();
        String message = input.readUTF();
        if (!Protocol.READY.equals(status)) {
            throw new IOException(message);
        }

        java.security.MessageDigest digest = FileTransfer.newSha256();
        try (DataInputStream fileInput = new DataInputStream(
                new BufferedInputStream(Files.newInputStream(source)))) {
            FileTransfer.copyExactly(fileInput, output, fileSize, digest);
        }
        String transferredHash = FileTransfer.toHex(digest.digest());
        status = input.readUTF();
        message = input.readUTF();
        if (!hash.equals(transferredHash)) {
            throw new IOException("Local file changed during upload; server rejected the transfer.");
        }
        if (!Protocol.OK.equals(status)) {
            throw new IOException(message);
        }
        System.out.println("Upload successful: " + filename + " (" + fileSize + " bytes)");
    }

    private static void download(String filename, DataInputStream input, DataOutputStream output,
                                 Path downloads) throws IOException {
        if (!Protocol.isSafeFilename(filename)) {
            throw new IOException("Invalid filename.");
        }
        output.writeUTF(Protocol.DOWNLOAD);
        output.writeUTF(filename);
        output.flush();
        String status = input.readUTF();
        String message = input.readUTF();
        if (!Protocol.OK.equals(status)) {
            throw new IOException(message);
        }

        long fileSize = input.readLong();
        String expectedHash = input.readUTF();
        if (fileSize < 0 || expectedHash.length() != 64) {
            throw new IOException("Server returned invalid file metadata.");
        }
        Path destination = downloads.resolve(filename).normalize();
        if (!destination.getParent().equals(downloads)) {
            throw new IOException("Invalid download destination.");
        }
        Path temporary = Files.createTempFile(downloads, ".netfile-", ".part");
        boolean installed = false;
        try {
            java.security.MessageDigest digest = FileTransfer.newSha256();
            try (DataOutputStream fileOutput = new DataOutputStream(
                    new BufferedOutputStream(Files.newOutputStream(temporary)))) {
                FileTransfer.copyExactly(input, fileOutput, fileSize, digest);
            }
            String actualHash = FileTransfer.toHex(digest.digest());
            if (!actualHash.equalsIgnoreCase(expectedHash)) {
                throw new IOException("SHA-256 verification failed; downloaded file was discarded.");
            }
            Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            installed = true;
            System.out.println("Download successful: " + destination);
            System.out.println("Size: " + fileSize + " bytes; SHA-256 verified.");
        } finally {
            if (!installed) {
                Files.deleteIfExists(temporary);
            }
        }
    }

    private static void sendExit(DataOutputStream output, DataInputStream input) throws IOException {
        output.writeUTF(Protocol.EXIT);
        output.flush();
        System.out.println(input.readUTF() + ": " + input.readUTF());
    }
}
