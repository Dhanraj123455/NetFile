import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * NetFile TCP server. Usage: java -cp out Server [port] [storage-directory]
 */
public final class Server {
    private static final int DEFAULT_PORT = 5000;
    private static final int CLIENT_THREAD_COUNT = 32;

    private Server() {
    }

    public static void main(String[] arguments) {
        try {
            int port = arguments.length > 0
                    ? Integer.parseInt(arguments[0]) : DEFAULT_PORT;
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("Port must be between 1 and 65535.");
            }

            Path storage = arguments.length > 1
                    ? Paths.get(arguments[1]).toAbsolutePath().normalize()
                    : Paths.get("server_storage").toAbsolutePath().normalize();
            Files.createDirectories(storage);
            start(port, storage);
        } catch (NumberFormatException exception) {
            System.err.println("Invalid port. Usage: java -cp out Server [port] [storage-directory]");
        } catch (IllegalArgumentException | IOException exception) {
            System.err.println("Server could not start: " + exception.getMessage());
        }
    }

    private static void start(int port, Path storage) throws IOException {
        ExecutorService clients = Executors.newFixedThreadPool(CLIENT_THREAD_COUNT);
        try (ServerSocket serverSocket = new ServerSocket(port)) {
            System.out.println("NetFile server creates listening on port " + port);
            System.out.println("Storage directory: " + storage);
            while (!serverSocket.isClosed()) {
                try {
                    // accept() blocks until a TCP client connects.
                    Socket clientSocket = serverSocket.accept();
                    System.out.println("Connected: " + clientSocket.getRemoteSocketAddress());
                    clients.execute(new ClientHandler(clientSocket, storage));
                } catch (SocketException exception) {
                    if (!serverSocket.isClosed()) {
                        throw exception;
                    }
                }
            }
        } finally {
            clients.shutdown();
        }
    }
}
