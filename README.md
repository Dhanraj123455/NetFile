# NetFile — Reliable TCP File Transfer in Java

NetFile is a terminal-based Computer Networks project. It uses real Java TCP sockets to list server files, upload files, and download files. The implementation uses only the Java standard library and runs from Windows Command Prompt (CMD).

## Project structure

```text
NetFile\
|-- src\
|   |-- Server.java
|   |-- Client.java
|   |-- ClientHandler.java
|   |-- FileTransfer.java
|   `-- Protocol.java
|-- server_storage\       (created automatically beside the command's working directory)
|-- client_downloads\     (created automatically beside the client's working directory)
|-- out\                  (compiled classes)
`-- README.md             (this academic report and user guide)
```

## 1. Introduction

### Overview

NetFile demonstrates a practical application-layer protocol carried over TCP. A server listens on a port, accepts clients, and provides file-listing, upload, and download operations. Clients use a text menu in the terminal. File bytes move as a stream, not as packets or Java strings.

### Problem statement

Transferring files between computers requires a communication channel that preserves byte order and detects connection failures. The project implements a simple client-server solution and makes message framing, stream handling, concurrency, error reporting, and integrity checking visible to students.

### Objectives

- Implement actual TCP communication using `ServerSocket` and `Socket`.
- Support `LIST`, `UPLOAD`, `DOWNLOAD`, and `EXIT`.
- Support concurrent clients with a server-side thread pool.
- Stream files using a fixed buffer, including empty and large files.
- Validate names, verify advertised byte counts, and compare SHA-256 digests.
- Demonstrate a reproducible Windows CMD compile/run/test workflow.

### Scope and limitations

The server stores files in one local directory and accepts files only when their name is not already present. The client stores downloads in its `client_downloads` directory and replaces a same-named local download. SHA-256 detects accidental or in-transit corruption; it does not authenticate a peer or encrypt traffic. The protocol is a teaching protocol and is not intended for exposure to the public internet.

### Tools and technologies

Java Development Kit (JDK 8 or later), Windows CMD, TCP/IP, `java.net.ServerSocket`, `java.net.Socket`, Java buffered/data streams, `ExecutorService`, `Files`/`Path`, and `MessageDigest` SHA-256. No frameworks or non-Java project components are required.

## 2. Project description

### System overview and architecture

```text
+-----------------------+          TCP connection          +------------------------+
| NetFile Client A      | <-------------------------------> | NetFile Server         |
| CMD menu              |   command / metadata / file bytes | ServerSocket: port     |
| client_downloads\     |                                    | ExecutorService        |
+-----------------------+                                    | ClientHandler threads  |
                                                             | server_storage\       |
+-----------------------+                                    +------------------------+
| NetFile Client B      | <------------------------------->           |
| Separate CMD window   |            TCP connection                   |
+-----------------------+                                              |
                                                         SHA-256 + exact-size checks
```

### Communication protocol and framing

Each connection is a sequence of requests. Java `writeUTF`/`readUTF` encode each short command or metadata string with a length prefix. Integers and longs use `writeInt`/`readInt` and `writeLong`/`readLong` (big-endian). File bodies are raw bytes, exactly the advertised `long` byte count. Both sides continue using the same buffered data stream; the receiver loops until the specified count has arrived. TCP may split or coalesce writes, so one `read()` is never assumed to equal one message.

| Request | Request fields after command | Server response |
|---|---|---|
| `LIST` | none | `OK`, message, entry count, then filename and byte size for each regular file |
| `UPLOAD` | filename (`UTF`), byte size (`long`), SHA-256 hex (`UTF`) | `READY` and message, then client sends exactly N bytes; final `OK` or `ERROR` and message |
| `DOWNLOAD` | filename (`UTF`) | `OK` and message, byte size (`long`), SHA-256 hex (`UTF`), then exactly N raw bytes; otherwise `ERROR` and message |
| `EXIT` | none | `OK` and message, then connection closes |

`READY` ensures the client does not send an upload body until the server has validated the metadata and reserved a temporary-file transfer. An upload is installed only after exact-length reception and digest verification. A download is written to a temporary file and installed only after its digest matches. A zero-byte file has a length of zero, so it has an empty body and is still verified normally. An unexpected EOF is treated as an incomplete transfer and temporary files are removed.

### Important socket operations

| Operation | Java side and purpose |
|---|---|
| `new ServerSocket(port)` | Server binds a TCP listening socket to the requested local port. |
| `accept()` | Server waits for a connection and returns a distinct connected `Socket`. |
| `new Socket(host, port)` | Client initiates a TCP connection to the server. |
| `getInputStream()` | Gets the byte stream arriving from the peer; wrapped by buffered/data streams. |
| `getOutputStream()` | Gets the byte stream going to the peer; wrapped by buffered/data streams. |
| `readUTF`, `readLong`, `readInt`, `read` | Reads framed metadata or file bytes. File-body reads loop to handle partial reads. |
| `writeUTF`, `writeLong`, `writeInt`, `write` | Writes framed metadata or raw file bytes; flushes at protocol transitions. |
| `close()` / try-with-resources | Releases sockets and streams when a client exits or a failure occurs. |

These are Java APIs, not C/POSIX calls. At a conceptual level the lifecycle is similar to `socket` → `bind` → `listen` → `accept` on a server and `socket` → `connect` on a client, followed by `send`/`recv`-like data transfer and `close`. Java's `ServerSocket` combines the server's create/bind/listen setup in its constructor; Java does not call the C functions `socket()`, `bind()`, `listen()`, `connect()`, `send()`, or `recv()` directly here.

### Client flowchart

```text
 [Start] -> [Read host and port] -> [Connect with Socket]
                                      | failure
                                      v
                               [Show error / stop]
                                      |
                                      v success
                              [Display CMD menu]
                  +-------------------+-------------------+
                  | LIST              | UPLOAD / DOWNLOAD |
                  v                   v                   |
            [Exchange request]  [Validate / transfer]     |
                  +-------------------+-------------------+
                                      |
                              [EXIT requested?] -- no --> menu
                                      | yes
                                      v
                              [Send EXIT / close]
```

### Server flowchart

```text
 [Start] -> [Create storage] -> [new ServerSocket(port)]
                                      |
                               [accept connection]
                                      v
                            [Submit handler thread]
                                      |
                         [Read command until EXIT/EOF]
                       /       |          |          \
                    LIST     UPLOAD     DOWNLOAD      EXIT
                     |          |           |           |
                [Send list] [Validate,   [Validate,  [Reply and
                            receive N,     send N]     close]
                            verify hash]
                       \       |          |          /
                         [Log result / next command]
```

## 3. Implementation

### Server algorithm

1. Parse and validate the port; create the configured storage directory.
2. Bind a `ServerSocket` to the port and repeatedly call `accept()`.
3. Give each accepted socket to a handler from a fixed thread pool.
4. Read a command and its framed metadata from that client's input stream.
5. Dispatch LIST/UPLOAD/DOWNLOAD/EXIT; stream file data by exact byte count.
6. Check filenames, lengths and SHA-256; report status; close resources.

### Client algorithm

1. Parse server host and port; create the local download directory.
2. Connect with `Socket(host, port)` and show the terminal menu.
3. Send one command and its metadata; read the response framing.
4. For a transfer, stream a fixed-size buffer and verify length/digest.
5. On EXIT or end-of-input, send EXIT where possible and close the socket.

### Pseudocode

```text
SERVER:
  listener = ServerSocket(port)
  forever:
    client = listener.accept()
    executor.submit(handle(client))

HANDLE(client):
  repeat:
    command = readUTF()
    if LIST: write status, count, each safe file name and size
    if UPLOAD: validate name/metadata; send READY; read exactly size bytes;
               compare SHA-256; move verified temporary file into storage
    if DOWNLOAD: validate name; write status, size and SHA-256;
                 write exactly size file bytes
    if EXIT: write OK; stop

CLIENT:
  socket = Socket(host, port)
  repeat:
    choice = terminal menu
    send command and metadata
    transfer exactly the advertised number of bytes when requested
    check server status and SHA-256
  until EXIT; close socket
```

### Source files and key implementation details

All implementation is in the five Java files under `src\`. `Protocol.java` specifies commands, framing constants, and filename validation. `FileTransfer.java` provides streaming and digest helpers. `Server.java` binds and accepts connections. `ClientHandler.java` implements one concurrent client session. `Client.java` implements the interactive CMD menu.

No whole file is loaded into memory. SHA-256 is calculated in a streaming pass; transfer itself uses a 64 KiB buffer. Uploads use temporary files and reject server-side filename collisions rather than overwriting existing files. Downloads use temporary files and replace same-named client downloads after verification. Try-with-resources closes sockets and streams.

### JDK setup, compilation, and execution (Windows CMD)

Install a JDK (JDK 8+). If CMD cannot find Java, add the JDK `bin` directory to the Windows `PATH` or invoke it using its full path. Open a new CMD after changing environment variables. Verify:

```bat
java -version
javac -version
```

From the folder containing `NetFile`, compile all sources:

```bat
cd /d "C:\Users\patel\OneDrive\Desktop\socket programming\NetFile"
if not exist out mkdir out
javac -d out src\Protocol.java src\FileTransfer.java src\Server.java src\ClientHandler.java src\Client.java
```

Start the server in CMD window 1:

```bat
cd /d "C:\Users\patel\OneDrive\Desktop\socket programming\NetFile"
java -cp out Server 5000
```

Start a client in CMD window 2, and another client in CMD window 3:

```bat
cd /d "C:\Users\patel\OneDrive\Desktop\socket programming\NetFile"
java -cp out Client 127.0.0.1 5000
```

Use menu option 1 to list, 2 to upload (enter a local path, e.g. `C:\Users\Student\Documents\notes.txt`), 3 to download (enter only the server filename), and 4 or `EXIT` to disconnect. Downloads appear under `client_downloads` relative to the client's current working directory. Server files appear under `server_storage` relative to the server's current working directory. For a different port, use the same port number in the server and each client.

For two computers on the same permitted network, run the server with the firewall allowing inbound TCP on the chosen port, then connect clients to the server computer's reachable IP instead of `127.0.0.1`. Do not expose this teaching server to untrusted networks.

## 4. Results and testing

### Illustrative output

The following is representative output; file names, IPs, and transfer sizes depend on the test machine.

Server:

```text
NetFile server listening on port 5000
Storage directory: C:\...\NetFile\server_storage
Connected: /127.0.0.1:53124
[/127.0.0.1:53124] LIST: completed
[/127.0.0.1:53124] UPLOAD report.txt: completed (128 bytes)
[/127.0.0.1:53124] DOWNLOAD report.txt: completed (128 bytes)
[/127.0.0.1:53124] EXIT: completed
```

Client:

```text
Connected to 127.0.0.1:5000
1. List files
2. Upload file
3. Download file
4. EXIT
Select: 1
Available files:
  report.txt (128 bytes)
Select: 2
Local file path: C:\Users\Student\Documents\report.txt
Upload successful: report.txt (128 bytes)
Select: 3
Server filename: report.txt
Download successful: C:\...\NetFile\client_downloads\report.txt
Size: 128 bytes; SHA-256 verified.
Select: 4
OK: Disconnected.
```

### Test cases

| # | Test | Expected result | Observed result |
|---:|---|---|---|
| # | Test | Expected result | Observed result |
|---:|---|---|---|
| 1 | Start server with `java -cp out Server 5000` | Binds port and prints listening message | Passed locally (JDK 25, TCP localhost). |
| 2 | Connect client to running server | Client shows connected message and menu | Passed; client connected and displayed the menu. |
| 3 | Connect while server is stopped | Clear offline/unreachable message; no crash | Passed; client reported server offline/unreachable. |
| 4 | List empty and populated storage | Empty message or each filename and exact byte size | Passed for both; populated listing showed exact sizes. |
| 5 | Upload a regular file | Server stores it and client reports success | Passed; 2 MiB and 32,000-byte uploads matched source SHA-256. |
| 6 | Download an existing file | Client stores verified matching bytes | Passed; client verified SHA-256. |
| 7 | Transfer a large file (> buffer size) | Complete transfer; exact size and SHA-256 match | Passed with a 2 MiB file; exact size and SHA-256 matched. |
| 8 | Transfer an empty file | Zero-byte file succeeds; SHA-256 is valid | Passed; upload and download completed with 0 bytes. |
| 9 | Request `..\outside.txt` or a missing filename | Request rejected; no file escapes storage | Passed; client rejected `..\escape.test` as invalid. |
| 10 | Verify SHA-256 after transfer | Client reports verified; independent hashes match | Passed; source, server copy, and downloaded copy matched. |
| 11 | Connect two clients simultaneously | Both remain responsive; actions are independent | Passed; two live clients listed files and exited independently. |
| 12 | Exit one client | Client disconnects; server accepts further clients | Passed; subsequent client sessions succeeded. |
| 13 | Upload duplicate server filename | Server rejects it and preserves existing file | Passed; duplicate rejected and original server copy remained unchanged. |
| 14 | Interrupt a transfer | Incomplete temporary file is not installed as final file | Not executed; expected behavior is enforced by exact-length checks and temporary-file cleanup. |

These observations are from local validation in this project workspace; repeat the tests on the demonstration machine. For an independent Windows SHA-256 check:

```bat
certutil -hashfile server_storage\report.txt SHA256
certutil -hashfile client_downloads\report.txt SHA256
```

The two hashes should match.

## 5. Conclusion

### Summary

NetFile demonstrates a complete client-server file transfer workflow over TCP. It uses Java sockets, explicit message framing, concurrent server-side handlers, streamed file I/O, safe single-component filenames, exact byte counts, SHA-256 verification, and orderly connection closure.

### Limitations

Traffic is not encrypted, clients are not authenticated, and the server has no user permissions, quotas, resume support, or durable transfer history. SHA-256 verifies integrity but does not prevent an active attacker from changing both the data and digest. The fixed pool handles up to 32 client tasks concurrently; requests beyond that wait in the executor queue. This is a classroom demonstration, not a production file service.

### Future enhancements

Add TLS and authenticated users, per-user permissions, configurable storage quotas, resumable transfers, bounded request timeouts, stronger protocol versioning, structured logging, and automated integration tests.

## References

1. Oracle, *Java Platform, Standard Edition API Specification*: `java.net.ServerSocket`, `java.net.Socket`, `java.io` streams, `java.nio.file.Files`, and `java.security.MessageDigest`.
2. IETF, RFC 9293, *Transmission Control Protocol (TCP)*, 2022.
3. IETF, RFC 791, *Internet Protocol*, 1981.
4. NIST, FIPS PUB 180-4, *Secure Hash Standard (SHS)*, SHA-256.

## Viva questions and answers

1. **What is TCP?** A connection-oriented transport protocol that provides an ordered, reliable byte stream.
2. **Why use TCP for file transfer?** It retransmits lost data and presents ordered bytes to the application, simplifying transfer correctness.
3. **What is the role of `ServerSocket`?** It listens on a local port and accepts incoming TCP connections.
4. **What does `accept()` return?** A new connected `Socket` for communicating with one client.
5. **How does the client connect?** `new Socket(host, port)` opens a TCP connection to the server.
6. **Does one `read()` always return a complete message?** No. TCP has no application message boundaries; reads may return partial data.
7. **How does NetFile frame file data?** It sends a 64-bit length and then reads/writes exactly that number of raw bytes.
8. **Why use buffered streams?** They reduce costly small I/O operations while preserving the ordered byte stream.
9. **How are multiple clients supported?** The server submits each accepted socket to a fixed-size `ExecutorService` thread pool.
10. **How are large files handled?** They are streamed through a fixed 64 KiB buffer rather than loaded into memory.
11. **How is a zero-length file transferred?** Its length is zero, so there are no body bytes; its SHA-256 is still checked.
12. **What does SHA-256 provide here?** A digest used to detect content changes or corruption during a transfer.
13. **Does SHA-256 encrypt the file?** No. It is a hash function, not encryption.
14. **How is path traversal prevented?** Only a single safe filename component is accepted; separators and invalid characters are rejected, and the normalized path is checked to remain directly under storage.
15. **How does Java socket code relate to C sockets?** It provides analogous networking operations through Java objects; this project does not invoke low-level C socket functions.
16. **What is the purpose of `EXIT`?** It sends a final protocol command and response so the server can end the session cleanly.
