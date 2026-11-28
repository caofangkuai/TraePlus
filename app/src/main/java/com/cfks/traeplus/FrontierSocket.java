package com.cfks.traeplus;

import android.util.Base64;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Collections;

import javax.net.ssl.SNIHostName;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 极简 RFC6455 WebSocket 客户端，仅用于连接 Frontier（wss）。
 * 只负责握手、心跳（pong）和保持连接，不解析业务帧。
 */
public class FrontierSocket {

    private static final String TAG = "FrontierWS";

    private final String wsUrl;
    private final String token;
    private SSLSocket socket;
    private InputStream in;
    private OutputStream out;
    private Thread reader;
    private volatile boolean open;
    private volatile boolean closed;

    public FrontierSocket(String wsUrl, String token) {
        this.wsUrl = wsUrl;
        this.token = token;
    }

    public boolean isOpen() {
        return open && !closed;
    }

    public void connect(int timeoutMs) throws Exception {
        URI uri = URI.create(wsUrl);
        String host = uri.getHost();
        int port = uri.getPort() > 0 ? uri.getPort() : 443;
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        if (uri.getRawQuery() != null) {
            path += "?" + uri.getRawQuery();
        }

        SSLSocket raw = (SSLSocket) SSLSocketFactory.getDefault().createSocket();
        raw.connect(new InetSocketAddress(host, port), timeoutMs);
        raw.setSoTimeout(timeoutMs);
        try {
            SSLParameters params = raw.getSSLParameters();
            params.setServerNames(Collections.singletonList(new SNIHostName(host)));
            raw.setSSLParameters(params);
        } catch (Exception ignored) {
        }
        raw.startHandshake();

        socket = raw;
        in = raw.getInputStream();
        out = raw.getOutputStream();

        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        String key = Base64.encodeToString(nonce, Base64.NO_WRAP);

        StringBuilder req = new StringBuilder();
        req.append("GET ").append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(host).append("\r\n");
        req.append("Upgrade: websocket\r\n");
        req.append("Connection: Upgrade\r\n");
        req.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        req.append("Sec-WebSocket-Version: 13\r\n");
        req.append("Sec-WebSocket-Protocol: pbbp\r\n");
        req.append("x-support-ack: 1\r\n");
        req.append("x-icube-productCode: SOLO_Lite\r\n");
        req.append("Authorization: Cloud-IDE-JWT ").append(token).append("\r\n");
        req.append("x-ide-token: ").append(token).append("\r\n");
        req.append("User-Agent: TraeClient/TTNet\r\n\r\n");

        out.write(req.toString().getBytes(StandardCharsets.UTF_8));
        out.flush();

        ByteArrayOutputStream head = new ByteArrayOutputStream();
        int state = 0;
        int b;
        while ((b = in.read()) != -1) {
            head.write(b);
            if (b == '\r') {
                state = 1;
            } else if (b == '\n' && state == 1) {
                state = 2;
            } else if (b == '\r' && state == 2) {
                state = 3;
            } else if (b == '\n' && state == 3) {
                break;
            } else {
                state = 0;
            }
            if (head.size() > 16384) {
                throw new Exception("WebSocket 握手响应过长");
            }
        }
        String headStr = head.toString("ISO-8859-1");
        String firstLine = headStr.split("\r\n", 2)[0];
        if (!firstLine.contains(" 101")) {
            throw new Exception("WebSocket 握手失败：" + firstLine);
        }
        raw.setSoTimeout(60000);
        open = true;
        reader = new Thread(this::readLoop, "frontier-ws-reader");
        reader.setDaemon(true);
        reader.start();
        Log.i(TAG, "Frontier connected");
    }

    private void readLoop() {
        try {
            while (!closed) {
                int b1 = in.read();
                if (b1 < 0) {
                    break;
                }
                int b2 = in.read();
                if (b2 < 0) {
                    break;
                }
                int opcode = b1 & 0x0f;
                boolean masked = (b2 & 0x80) != 0;
                long len = b2 & 0x7f;
                if (len == 126) {
                    len = ((in.read() & 0xff) << 8) | (in.read() & 0xff);
                } else if (len == 127) {
                    len = 0;
                    for (int i = 0; i < 8; i++) {
                        len = (len << 8) | (in.read() & 0xff);
                    }
                }
                byte[] mask = null;
                if (masked) {
                    mask = readN(4);
                }
                if (len > 4 * 1024 * 1024) {
                    break;
                }
                byte[] payload = readN((int) len);
                if (mask != null) {
                    for (int i = 0; i < payload.length; i++) {
                        payload[i] ^= mask[i % 4];
                    }
                }
                if (opcode == 0x9) {
                    sendFrame(0xA, payload);
                } else if (opcode == 0x8) {
                    break;
                }
            }
        } catch (Exception e) {
            if (!closed) {
                Log.w(TAG, "reader stopped: " + e.getMessage());
            }
        } finally {
            open = false;
            close();
        }
    }

    private byte[] readN(int n) throws Exception {
        byte[] buf = new byte[n];
        int off = 0;
        while (off < n) {
            int r = in.read(buf, off, n - off);
            if (r < 0) {
                throw new Exception("连接已关闭");
            }
            off += r;
        }
        return buf;
    }

    private synchronized void sendFrame(int opcode, byte[] payload) throws Exception {
        if (out == null || closed) {
            return;
        }
        ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.write(0x80 | opcode);
        int len = payload.length;
        if (len <= 125) {
            frame.write(0x80 | len);
        } else if (len <= 65535) {
            frame.write(0x80 | 126);
            frame.write((len >> 8) & 0xff);
            frame.write(len & 0xff);
        } else {
            frame.write(0x80 | 127);
            for (int i = 7; i >= 0; i--) {
                frame.write((int) (((long) len >> (8 * i)) & 0xff));
            }
        }
        byte[] mask = new byte[4];
        new SecureRandom().nextBytes(mask);
        frame.write(mask);
        for (int i = 0; i < payload.length; i++) {
            frame.write(payload[i] ^ mask[i % 4]);
        }
        out.write(frame.toByteArray());
        out.flush();
    }

    public synchronized void close() {
        if (closed) {
            return;
        }
        closed = true;
        open = false;
        try {
            if (socket != null) {
                socket.close();
            }
        } catch (Exception ignored) {
        }
        socket = null;
    }
}
