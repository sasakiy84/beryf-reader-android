package com.sasakiy84.beryfreader;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;

/** A temporary upload session bound to a Wi-Fi or Ethernet address. */
final class UploadServer implements AutoCloseable {
    private static final int MAX_HEADERS = 8 * 1024;
    private final ReaderApp app;
    private final ServerSocket server;
    private final String authority;
    private final String session;
    private final String page;
    private Socket client;
    private boolean closed;

    UploadServer(ReaderApp app) throws IOException {
        this.app = app;
        InetAddress address = lanAddress();
        try (InputStream icon = app.getAssets().open("branding/beryf.svg")) {
            page = PAGE.formatted(cssColor(R.color.beryf_paper), cssColor(R.color.beryf_ink),
                    cssColor(R.color.beryf_outline), cssColor(R.color.beryf_button_outline),
                    new String(icon.readAllBytes(), StandardCharsets.UTF_8));
        }
        byte[] token = new byte[16];
        new SecureRandom().nextBytes(token);
        session = "/" + HexFormat.of().formatHex(token) + "/";
        server = new ServerSocket();
        try {
            server.bind(new InetSocketAddress(address, 0), 4);
        } catch (IOException error) {
            server.close();
            throw error;
        }
        authority = address.getHostAddress() + ":" + server.getLocalPort();
        new Thread(this::serve, "beryf-lan-import").start();
    }

    String url() {
        return "http://" + authority + session;
    }

    private String cssColor(int resource) {
        return String.format(Locale.ROOT, "#%06x", app.getColor(resource) & 0xffffff);
    }

    private static InetAddress lanAddress() throws IOException {
        InetAddress ethernet = null;
        for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
            String name = network.getName();
            if ((!name.startsWith("wlan") && !name.startsWith("eth")) || !network.isUp()) continue;
            for (InetAddress address : Collections.list(network.getInetAddresses())) {
                if (!(address instanceof Inet4Address) || address.isLinkLocalAddress()
                        || address.isLoopbackAddress()) continue;
                if (name.startsWith("wlan")) return address;
                ethernet = address;
            }
        }
        if (ethernet != null) return ethernet;
        throw new IOException("端末を Wi-Fi または有線 LAN に接続してください。");
    }

    private void serve() {
        while (!server.isClosed()) {
            try (Socket socket = server.accept()) {
                synchronized (this) {
                    if (closed) return;
                    client = socket;
                }
                socket.setSoTimeout(20_000);
                handle(socket);
            } catch (IOException ignored) {
                // The next connection can proceed after a canceled or incomplete transfer.
            } finally {
                synchronized (this) {
                    client = null;
                }
            }
        }
    }

    private void handle(Socket socket) throws IOException {
        InputStream input = new BufferedInputStream(socket.getInputStream());
        OutputStream output = socket.getOutputStream();
        String[] request = readLine(input, MAX_HEADERS).split(" ");
        if (request.length != 3 || !request[2].startsWith("HTTP/1.")) {
            respond(output, "400 Bad Request", "text/plain", "リクエストを読み取れません。");
            return;
        }
        Map<String, String> headers = new HashMap<>();
        int remaining = MAX_HEADERS - request[1].length();
        for (String line; !(line = readLine(input, remaining)).isEmpty(); ) {
            remaining -= line.length() + 2;
            int colon = line.indexOf(':');
            if (colon < 1) {
                respond(output, "400 Bad Request", "text/plain", "リクエストを読み取れません。");
                return;
            }
            String key = line.substring(0, colon).toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).strip();
            if (headers.putIfAbsent(key, value) != null && key.equals("content-length")) {
                respond(output, "400 Bad Request", "text/plain", "ファイルの長さを確認できません。");
                return;
            }
        }
        String method = request[0];
        String path = request[1];
        String origin = "http://" + authority;
        if (!authority.equals(headers.get("host"))
                || !origin.equals(headers.getOrDefault("origin", origin))) {
            respond(output, "403 Forbidden", "text/plain", "端末に表示された URL を開いてください。");
        } else if (method.equals("GET") && path.equals(session)) {
            respond(output, "200 OK", "text/html", page);
        } else if (method.equals("POST") && path.startsWith(session + "upload?name=")) {
            upload(input, output, path.substring((session + "upload?name=").length()), headers);
        } else {
            respond(output, "404 Not Found", "text/plain", "端末に表示された URL を開いてください。");
        }
    }

    private void upload(InputStream input, OutputStream output, String encoded, Map<String, String> headers)
            throws IOException {
        long size;
        String name;
        try {
            size = Long.parseLong(headers.getOrDefault("content-length", ""));
            name = URLDecoder.decode(encoded, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException error) {
            respond(output, "400 Bad Request", "text/plain", "ファイルの名前かサイズが無効です。");
            return;
        }
        if (size <= 0 || headers.containsKey("transfer-encoding")) {
            respond(output, "400 Bad Request", "text/plain", "ファイルのサイズを確認できません。");
            return;
        }
        try {
            if (size > DocumentStore.Format.fromName(name).maxBytes()) {
                respond(output, "413 Content Too Large", "text/plain", "ファイルのサイズが取り込み上限を超えています。");
                return;
            }
            DocumentStore.Book book = app.books.add(name, new UploadBody(input, size));
            app.imported(book);
            respond(output, "201 Created", "text/plain", "取り込みました");
        } catch (IOException error) {
            respond(output, "422 Unprocessable Content", "text/plain", "ファイルを取り込めませんでした。形式と内容を確認してください。");
        }
    }

    private static String readLine(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        for (int i = 0; i < limit; i++) {
            int value = input.read();
            if (value < 0) throw new EOFException();
            if (value == '\n') return line.toString(StandardCharsets.US_ASCII).stripTrailing();
            line.write(value);
        }
        throw new IOException("HTTP headers exceed the upload limit");
    }

    private static void respond(OutputStream output, String status, String contentType, String text)
            throws IOException {
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        String headers = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + contentType + "; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\n"
                + "X-Content-Type-Options: nosniff\r\n"
                + "Content-Security-Policy: default-src 'none'; style-src 'unsafe-inline'; "
                + "script-src 'unsafe-inline'; connect-src 'self'; frame-ancestors 'none'; form-action 'none'\r\n\r\n";
        output.write(headers.getBytes(StandardCharsets.US_ASCII));
        output.write(body);
        output.flush();
    }

    @Override public synchronized void close() {
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {}
        if (client != null) {
            try {
                client.close();
            } catch (IOException ignored) {}
        }
    }

    private static final class UploadBody extends InputStream {
        private final InputStream source;
        private long remaining;

        UploadBody(InputStream source, long remaining) {
            this.source = source;
            this.remaining = remaining;
        }

        @Override public int read() throws IOException {
            byte[] one = new byte[1];
            int read = read(one, 0, 1);
            return read < 0 ? -1 : one[0] & 0xff;
        }

        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (remaining == 0) return -1;
            int read = source.read(bytes, offset, (int) Math.min(length, remaining));
            if (read < 0) throw new EOFException("Incomplete upload");
            remaining -= read;
            return read;
        }
    }

    private static final String PAGE = """
            <!doctype html><html lang="ja"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Beryf Reader に取り込む</title>
            <style>
              :root{--paper:%s;--ink:%s;--outline:%s;--button-outline:%s;accent-color:var(--ink)}
              *{box-sizing:border-box}body{margin:0;background:var(--paper);color:var(--ink);
                 font:1rem/1.6 system-ui,sans-serif}main{max-width:42rem;margin:8vh auto;padding:1.5rem}
              header{display:flex;align-items:center;gap:.85rem;margin-bottom:1.25rem}
              header svg{display:block;width:3rem;height:3rem}
              h1{font-size:clamp(1.6rem,5vw,2.4rem);line-height:1.2;margin:0}section{
                 display:grid;gap:1rem;border-top:1px solid var(--outline);padding:1.25rem 0}p{margin:0}
              button{font:inherit;color:#fff;background:var(--ink);border:0;
                 padding:.75rem 1rem;min-height:3rem}button:disabled{opacity:.55}
              input{font:inherit;max-width:100%%}ul{margin:0;padding-left:1.4rem;overflow-wrap:anywhere}
              input::file-selector-button{font:inherit;color:var(--ink);background:transparent;
                 border:1px solid var(--button-outline);padding:.4rem .65rem;margin-inline-end:.75rem}
              :focus-visible{outline:2px solid var(--ink);outline-offset:3px}
            </style>
            <main><header><span aria-hidden="true">%s</span><h1>Beryf Reader に取り込む</h1></header><section>
              <p>PDF・EPUB・Markdown</p>
              <input type="file" id="files" accept=".pdf,.epub,.md,.markdown" multiple aria-label="取り込むファイル">
              <button id="send">端末に送信</button>
              <ul id="status" aria-live="polite"></ul>
            </section></main>
            <script>
              const files = document.getElementById('files');
              const send = document.getElementById('send');
              const status = document.getElementById('status');
              send.disabled = true;
              files.onchange = () => { send.disabled = !files.files.length; };
              send.onclick = async () => {
                const selected = Array.from(files.files);
                files.disabled = send.disabled = true;
                status.replaceChildren();
                for (const file of selected) {
                  const row = document.createElement('li');
                  status.append(row);
                  row.textContent = file.name + ' — 送信中';
                  try {
                    const response = await fetch('upload?name=' + encodeURIComponent(file.name), {
                      method: 'POST', body: file
                    });
                    row.textContent = file.name + ' — ' + await response.text();
                  } catch {
                    row.textContent = file.name + ' — 端末に接続できませんでした。';
                  }
                }
                files.disabled = false;
                files.value = '';
              };
            </script></html>
            """;
}
