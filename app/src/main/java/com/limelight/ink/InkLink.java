package com.limelight.ink;

import android.os.SystemClock;

import com.limelight.LimeLog;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Connection to the laptop's ink helper (mirror-ink.ps1).
 *
 * The helper dials out to us, so the laptop needs no open port. It learns where to dial, and a
 * one-session secret, from an "invitation" typed as F-keys through the already paired and encrypted
 * Sunshine connection: F21 = start, F13..F20 = octal digits 0..7, F22 = end.
 * The 15 invitation bytes are IPv4 (4), port (2), token (8), checksum (1).
 */
final class InkLink {
    interface Listener {
        void onLinkUp();
        void onLinkDown();
        void onLinkFailed();
        void onLaptopScreen(int width, int height, int dpi);
        void onScreenshot(boolean ok, String detail);
    }

    interface Keys {
        /** Presses and releases a Windows virtual key on the laptop. */
        void press(int virtualKey);
    }

    private static final int VK_F13 = 0x7C, VK_F21 = 0x84, VK_F22 = 0x85;
    private static final int ATTEMPTS = 3;

    private final String laptop;
    private final Keys keys;
    private final Listener listener;
    private final byte[] token = new byte[8];

    private ServerSocket server;
    private InetAddress self;
    private volatile boolean closed;
    private boolean inviting;               // guarded by this
    private volatile Connection current;
    private volatile int rttMs = 20;

    InkLink(String laptop, Keys keys, Listener listener) {
        this.laptop = laptop;
        this.keys = keys;
        this.listener = listener;
        new SecureRandom().nextBytes(token);
    }

    boolean isUp() {
        return current != null;
    }

    int rttMs() {
        return rttMs;
    }

    void send(CharSequence lines) {
        Connection c = current;
        if (c != null) {
            c.out.add(lines.toString());
        }
    }

    /** Invites the helper unless it is already connected. Reports onLinkUp or onLinkFailed. */
    synchronized void connect() {
        if (closed || inviting || isUp()) {
            return;
        }
        inviting = true;
        new Thread(this::invite, "InkInvite").start();
    }

    synchronized void close() {
        closed = true;
        Connection c = current;
        current = null;
        // Closing sockets can touch the network, which Android forbids on the UI thread
        new Thread(() -> {
            if (c != null) {
                c.close();
            }
            try {
                ServerSocket s = server;
                if (s != null) {
                    s.close();
                }
            } catch (IOException ignored) {
            }
        }, "InkClose").start();
    }

    private void invite() {
        boolean up = false;
        try {
            if (server == null) {
                try (DatagramSocket probe = new DatagramSocket()) {
                    probe.connect(new InetSocketAddress(InetAddress.getByName(laptop), 9));
                    self = probe.getLocalAddress();
                }
                ServerSocket s = new ServerSocket();
                s.bind(new InetSocketAddress(self, 0), 2);
                server = s;
                new Thread(() -> accept(s), "InkAccept").start();
            }
            for (int i = 0; i < ATTEMPTS && !closed && !isUp(); i++) {
                typeInvitation();
                long until = SystemClock.uptimeMillis() + 1800;
                while (!closed && !isUp() && SystemClock.uptimeMillis() < until) {
                    Thread.sleep(25);
                }
            }
            up = isUp();
        } catch (IOException | InterruptedException e) {
            LimeLog.warning("Ink link: " + e);
        } finally {
            synchronized (this) {
                inviting = false;
            }
        }
        if (!up && !closed) {
            listener.onLinkFailed();
        }
    }

    private void typeInvitation() throws InterruptedException {
        byte[] ip = self.getAddress();
        if (ip.length != 4) {
            return; // the helper only accepts Tailscale IPv4 addresses
        }
        byte[] msg = new byte[15];
        System.arraycopy(ip, 0, msg, 0, 4);
        int port = server.getLocalPort();
        msg[4] = (byte) (port >> 8);
        msg[5] = (byte) port;
        System.arraycopy(token, 0, msg, 6, 8);
        int sum = 7;
        for (int i = 0; i < 14; i++) {
            sum = (sum * 31 + (msg[i] & 0xFF)) & 0xFF;
        }
        msg[14] = (byte) sum;

        press(VK_F21);
        for (int d = 0; d < 40; d++) {
            int v = 0;
            for (int b = d * 3; b < d * 3 + 3; b++) {
                v = (v << 1) | ((msg[b >> 3] >> (7 - (b & 7))) & 1);
            }
            press(VK_F13 + v);
        }
        press(VK_F22);
    }

    private void press(int vk) throws InterruptedException {
        if (!closed) {
            keys.press(vk);
            Thread.sleep(8); // stays well inside Moonlight's input queue
        }
    }

    private void accept(ServerSocket s) {
        while (!closed) {
            try {
                Socket sock = s.accept();
                new Thread(() -> serve(sock), "InkRead").start();
            } catch (IOException e) {
                return;
            }
        }
    }

    private void serve(Socket sock) {
        Connection c = null;
        try {
            sock.setTcpNoDelay(true);
            sock.setSoTimeout(3000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8), 1024);
            StringBuilder hex = new StringBuilder("T ");
            for (byte b : token) {
                hex.append(String.format("%02x", b & 0xFF));
            }
            String hello = readShortLine(in);
            if (hello == null || !MessageDigest.isEqual(hello.getBytes(StandardCharsets.UTF_8),
                    hex.toString().getBytes(StandardCharsets.UTF_8))) {
                sock.close();
                return;
            }
            sock.setSoTimeout(6000);
            c = new Connection(sock);
            synchronized (this) {
                if (closed) {
                    c.close();
                    return;
                }
                if (current != null) {
                    current.close();
                }
                current = c;
            }
            new Thread(c::pump, "InkWrite").start();
            listener.onLinkUp();
            for (String line; (line = readShortLine(in)) != null; ) {
                handle(line);
            }
        } catch (IOException | RuntimeException e) {
            LimeLog.info("Ink link closed: " + e);
        } finally {
            boolean wasCurrent = false;
            synchronized (this) {
                if (c != null && current == c) {
                    current = null;
                    wasCurrent = true;
                }
            }
            if (c != null) {
                c.close();
            } else {
                try {
                    sock.close();
                } catch (IOException ignored) {
                }
            }
            if (wasCurrent && !closed) {
                listener.onLinkDown();
            }
        }
    }

    // A line of at most 512 characters, so a stranger can't make us buffer without end
    private static String readShortLine(BufferedReader in) throws IOException {
        StringBuilder sb = new StringBuilder();
        for (int ch; (ch = in.read()) >= 0; ) {
            if (ch == '\n') {
                return sb.toString();
            }
            if (ch != '\r') {
                sb.append((char) ch);
            }
            if (sb.length() > 512) {
                throw new IOException("line too long");
            }
        }
        return null;
    }

    private void handle(String line) {
        String[] f = line.split(" ", 2);
        String arg = f.length > 1 ? f[1] : "";
        switch (f[0]) {
            case "K":
                int rtt = (int) (SystemClock.uptimeMillis() - Long.parseLong(arg));
                rttMs = Math.max(0, Math.min(1000, (rttMs * 3 + rtt) / 4));
                break;
            case "H":
                String[] n = arg.split(" ");
                listener.onLaptopScreen(Integer.parseInt(n[0]), Integer.parseInt(n[1]), Integer.parseInt(n[2]));
                break;
            case "SOK":
                listener.onScreenshot(true, arg);
                break;
            case "SERR":
                listener.onScreenshot(false, arg);
                break;
            case "LOG":
                LimeLog.warning("Laptop ink helper: " + arg);
                break;
        }
    }

    private static final class Connection {
        final Socket socket;
        final LinkedBlockingQueue<String> out = new LinkedBlockingQueue<>();
        volatile boolean open = true;

        Connection(Socket socket) {
            this.socket = socket;
        }

        // Sends everything waiting in one write, and a ping every second
        void pump() {
            try {
                OutputStream os = socket.getOutputStream();
                long nextPing = 0;
                StringBuilder sb = new StringBuilder();
                while (open) {
                    long now = SystemClock.uptimeMillis();
                    if (now >= nextPing) {
                        sb.append("K ").append(now).append('\n');
                        nextPing = now + 1000;
                    } else {
                        String first = out.poll(nextPing - now, TimeUnit.MILLISECONDS);
                        if (first == null) {
                            continue;
                        }
                        sb.append(first);
                        for (String s; (s = out.poll()) != null; ) {
                            sb.append(s);
                        }
                    }
                    os.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                    sb.setLength(0);
                }
            } catch (IOException | InterruptedException e) {
                close();
            }
        }

        void close() {
            open = false;
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
