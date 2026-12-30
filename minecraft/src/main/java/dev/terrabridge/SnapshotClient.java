package dev.terrabridge;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

public final class SnapshotClient {
    private SnapshotClient() {}
    public static String read() throws IOException { return read(false); }
    static String readWide() throws IOException { return read(true); }
    private static String read(boolean wide) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 37651), 1500);
            socket.setSoTimeout(1500);
            if (wide) { socket.getOutputStream().write('W'); socket.getOutputStream().flush(); }
            InputStream in = new BufferedInputStream(socket.getInputStream());
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            while (data.size() < (wide ? 16384 : 4096)) {
                int value = in.read();
                if (value == -1) throw new EOFException("Incomplete snapshot");
                if (value == 10) return data.toString(StandardCharsets.UTF_8);
                data.write(value);
            }
            throw new IOException("Snapshot exceeds size limit");
        }
    }
}
