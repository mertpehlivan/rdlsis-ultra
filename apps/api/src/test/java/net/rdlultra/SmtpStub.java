package net.rdlultra;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Minimal plain SMTP server for tests (no TLS): accepts every message, optionally requires AUTH PLAIN/LOGIN with one
 * password, and records the DATA of each message.
 */
public final class SmtpStub implements AutoCloseable {

    public final List<String> messages = new CopyOnWriteArrayList<>();
    public final List<String> authLines = new CopyOnWriteArrayList<>();
    private final ServerSocket server;
    private volatile boolean rejectAuth;

    public SmtpStub() throws IOException {
        server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Thread t = new Thread(this::serve, "smtp-stub");
        t.setDaemon(true);
        t.start();
    }

    public int port() {
        return server.getLocalPort();
    }

    public void rejectAuth(boolean reject) {
        this.rejectAuth = reject;
    }

    private void serve() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                Thread t = new Thread(() -> session(s), "smtp-stub-session");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void session(Socket s) {
        try (s; BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
             OutputStream out = s.getOutputStream()) {
            write(out, "220 stub ESMTP");
            String line;
            while ((line = in.readLine()) != null) {
                String u = line.toUpperCase(java.util.Locale.ROOT);
                if (u.startsWith("EHLO")) {
                    write(out, "250-stub\r\n250-AUTH PLAIN LOGIN\r\n250 OK");
                } else if (u.startsWith("HELO")) {
                    write(out, "250 stub");
                } else if (u.startsWith("AUTH")) {
                    authLines.add(line);
                    if (u.startsWith("AUTH LOGIN")) {
                        write(out, "334 VXNlcm5hbWU6");
                        authLines.add(in.readLine());
                        write(out, "334 UGFzc3dvcmQ6");
                        authLines.add(in.readLine());
                    } else if (u.trim().equals("AUTH PLAIN")) {
                        write(out, "334 ");
                        authLines.add(in.readLine());
                    }
                    write(out, rejectAuth ? "535 5.7.8 Authentication failed" : "235 2.7.0 Authentication successful");
                } else if (u.startsWith("MAIL FROM") || u.startsWith("RCPT TO") || u.startsWith("RSET") || u.startsWith("NOOP")) {
                    write(out, "250 OK");
                } else if (u.startsWith("DATA")) {
                    write(out, "354 End data with <CR><LF>.<CR><LF>");
                    StringBuilder b = new StringBuilder();
                    String d;
                    while ((d = in.readLine()) != null && !d.equals(".")) {
                        b.append(d).append('\n');
                    }
                    messages.add(b.toString());
                    write(out, "250 OK queued");
                } else if (u.startsWith("QUIT")) {
                    write(out, "221 bye");
                    return;
                } else {
                    write(out, "502 not implemented");
                }
            }
        } catch (IOException e) {
            // client went away
        }
    }

    private static void write(OutputStream out, String reply) throws IOException {
        out.write((reply + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    @Override
    public void close() throws IOException {
        server.close();
    }
}
