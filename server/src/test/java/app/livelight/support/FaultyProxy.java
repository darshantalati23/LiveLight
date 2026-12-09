package app.livelight.support;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A plain TCP relay between the replicas and PostgreSQL or Redis, which a test can cut.
 * Cutting closes every open connection and refuses new ones, as a crashed or
 * unreachable server would. Freezing keeps every connection open but passes nothing
 * on, as a paused or hung server would. Nothing is changed in the bytes that pass through.
 */
public final class FaultyProxy implements AutoCloseable {

    private final ServerSocket listener;
    private final String targetHost;
    private final int targetPort;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private volatile boolean cut;
    private volatile boolean frozen;

    public FaultyProxy(String targetHost, int targetPort) throws IOException {
        this.targetHost = targetHost;
        this.targetPort = targetPort;
        this.listener = new ServerSocket();
        listener.bind(new InetSocketAddress("127.0.0.1", 0));
        Thread.ofVirtual().name("proxy-" + targetPort).start(this::accept);
    }

    public int port() {
        return listener.getLocalPort();
    }

    /** Drops every connection and refuses new ones until restore(). */
    public synchronized void cut() {
        cut = true;
        for (Socket s : open) closeQuietly(s);
        open.clear();
    }

    /** Holds every byte in both directions until restore(). Connections stay open and new ones are accepted. */
    public void freeze() {
        frozen = true;
    }

    public synchronized void restore() {
        cut = false;
        frozen = false;
    }

    /** Registers a socket, unless a cut came first: then it is closed instead. */
    private synchronized boolean keep(Socket s) {
        if (cut) {
            closeQuietly(s);
            return false;
        }
        open.add(s);
        return true;
    }

    private void accept() {
        while (!listener.isClosed()) {
            try {
                Socket client = listener.accept();
                if (!keep(client)) continue;
                Socket server = new Socket(targetHost, targetPort);
                if (!keep(server)) {
                    closeQuietly(client);
                    continue;
                }
                Thread.ofVirtual().start(() -> pipe(client, server));
                Thread.ofVirtual().start(() -> pipe(server, client));
            } catch (IOException e) {
                // A refused or closed connection; the next accept goes on.
            }
        }
    }

    private void pipe(Socket from, Socket to) {
        byte[] buffer = new byte[16 * 1024];
        try (InputStream in = from.getInputStream(); OutputStream out = to.getOutputStream()) {
            int n;
            while ((n = in.read(buffer)) >= 0) {
                while (frozen && !cut) Thread.sleep(20);
                out.write(buffer, 0, n);
                out.flush();
            }
        } catch (IOException e) {
            // One side went away.
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            closeQuietly(from);
            closeQuietly(to);
            open.remove(from);
            open.remove(to);
        }
    }

    private static void closeQuietly(Socket s) {
        try {
            s.close();
        } catch (IOException e) {
            // Already closed.
        }
    }

    @Override
    public void close() throws IOException {
        cut();
        listener.close();
    }
}
