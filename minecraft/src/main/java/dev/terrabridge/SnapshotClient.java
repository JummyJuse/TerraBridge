package dev.terrabridge;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

public final class SnapshotClient {
    private SnapshotClient() {}
    public static String read() throws IOException { return read(false, null); }
    static String readWide() throws IOException { return read(true, null); }
    static String readLinked(double[] peer) throws IOException { return read(true, peer); }
    static String requestBreak(int x, int y, int z, int expected) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 37651), 1500);
            socket.setSoTimeout(1500);
            DataOutputStream out = new DataOutputStream(socket.getOutputStream());
            out.writeByte('B');
            out.writeInt(x); out.writeInt(y); out.writeInt(z); out.writeByte(expected);
            out.flush();
            InputStream in = new BufferedInputStream(socket.getInputStream());
            ByteArrayOutputStream data = new ByteArrayOutputStream();
            while (data.size() < 1024) {
                int value = in.read();
                if (value == -1) throw new EOFException("Incomplete edit reply");
                if (value == 10) return data.toString(StandardCharsets.UTF_8);
                data.write(value);
            }
            throw new IOException("Edit reply too large");
        }
    }
    private static String read(boolean wide, double[] peer) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", 37651), 1500);
            socket.setSoTimeout(1500);
            if (wide) {
                DataOutputStream out = new DataOutputStream(socket.getOutputStream());
                out.writeByte(peer == null ? 'W' : 'P');
                if (peer != null) for (double value : peer) out.writeDouble(value);
                out.flush();
            }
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
