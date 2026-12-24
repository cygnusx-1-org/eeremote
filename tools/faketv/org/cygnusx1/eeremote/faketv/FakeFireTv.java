package org.cygnusx1.eeremote.faketv;

import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

/**
 * A stand-in for a Fire TV's remote service, for the tests. Its answers are those of a Fire TV Stick 4K Max with Fire OS 8.
 *
 * <p>Unlike {@link FakeTv} it's of no use to the app itself, which only takes a Fire TV with a certificate of Amazon's.
 */
public class FakeFireTv implements Closeable {
    /** What came in: "wake", "key dpad_up keyDown", "key back", "play", "text hello", "insert h", "voice start", "ring"… */
    public final BlockingQueue<String> received = new LinkedBlockingQueue<>();
    /** The codes it showed. */
    public final BlockingQueue<String> codes = new LinkedBlockingQueue<>();

    public final X509Certificate certificate;
    public final int port;
    public final int wakePort;
    public final int voicePort;

    /** What it tells about itself, as JSON. */
    public volatile String about = "{\"isVolumeControlsSupported\":false,\"powerCapabilityLevelOfSupport\":\"MaybeSupported\","
            + "\"ringableRemoteCount\":0,\"volumeCapabilityLevelOfSupport\":\"MaybeSupported\"}";
    /** One that knows neither the keyboard's state nor the newer way to ask what it can do. */
    public volatile boolean old;
    /** It takes requests and doesn't answer them. */
    public volatile boolean hangs;

    private final SSLContext mContext;
    private final ServerSocket mWakeServer;
    private final ServerSocket mVoiceServer;
    private final Set<String> mTokens = Collections.synchronizedSet(new HashSet<>());
    private final Set<Socket> mPhones = Collections.synchronizedSet(new HashSet<>());
    private volatile ServerSocket mServer;
    private volatile Socket mVoice;
    private volatile String mCode;
    private volatile String mKeyboard = "hidden";
    private volatile String mHint = "";
    private volatile boolean mListens;
    private volatile boolean mClosed;

    /** On free ports. */
    public FakeFireTv() throws Exception {
        KeyStore keys = FakeTv.createKeys();
        certificate = (X509Certificate) keys.getCertificate("tv");
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(keys, "faketv".toCharArray());
        mContext = SSLContext.getInstance("TLS");
        mContext.init(factory.getKeyManagers(), null, null);
        mServer = listen(0, true);
        mWakeServer = listen(0, false);
        mVoiceServer = listen(0, true);
        port = mServer.getLocalPort();
        wakePort = mWakeServer.getLocalPort();
        voicePort = mVoiceServer.getLocalPort();
        accept(mServer, this::serveRemote);
        accept(mWakeServer, this::serveWake);
        accept(mVoiceServer, this::serveVoice);
    }

    @Override
    public void close() throws IOException {
        mClosed = true;
        mWakeServer.close();
        mVoiceServer.close();
        endVoice();
        rest();
    }

    // What happens on the TV

    /** For a field with this hint. A form's next field has the keyboard stay. */
    public void openKeyboard(String hint) {
        mHint = hint;
        mKeyboard = "visible";
    }

    public void closeKeyboard() {
        mKeyboard = "hidden";
    }

    /** Alexa has heard enough. */
    public void endVoice() throws IOException {
        Socket voice = mVoice;
        if (voice != null) {
            voice.close();
        }
    }

    /** Ends the connections, as it does with idle ones. */
    public void drop() throws IOException {
        for (Socket phone : mPhones.toArray(new Socket[0])) {
            phone.close();
        }
    }

    /** Nobody has used the remote service for a while, so it ends. */
    public void rest() throws IOException {
        mServer.close();
        drop();
    }

    /** Forgets every phone. */
    public void forget() {
        mTokens.clear();
    }

    // The remote service

    private void serveRemote(Socket socket) throws Exception {
        mPhones.add(socket);
        try {
            socket.setSoTimeout(5_000);
            InputStream input = new BufferedInputStream(socket.getInputStream());
            while (true) {
                Request request = Request.read(input);
                if (hangs) {
                    continue;
                }
                String body = answer(request);
                int status = Integer.parseInt(body.substring(0, 3));
                byte[] content = body.substring(4).getBytes(StandardCharsets.UTF_8);
                write(socket, "HTTP/1.1 " + status + " Something\r\ncontent-length: " + content.length
                        + "\r\ncontent-type: application/json\r\n\r\n", content);
            }
        } finally {
            mPhones.remove(socket);
        }
    }

    private String answer(Request request) {
        if (!"0987654321".equals(request.headers.get("x-api-key"))) {
            return "403 {\"description\":\"Request unauthorized, missing api key\"}";
        }
        switch (request.line) {
            case "POST /v1/FireTV/pin/display" -> {
                mCode = String.format("%04d", new SecureRandom().nextInt(10_000));
                say("code for " + request.value("friendlyName"));
                codes.add(mCode);
                return OK;
            }
            case "POST /v1/FireTV/pin/verify" -> {
                String typed = request.value("pin");
                if (typed.equals("-1")) {
                    say("code hidden");
                    return OK;
                }
                if (!typed.equals(mCode)) {
                    return "200 {\"description\":\"\"}";
                }
                byte[] token = new byte[16];
                new SecureRandom().nextBytes(token);
                String text = Base64.getUrlEncoder().withoutPadding().encodeToString(token);
                mTokens.add(text);
                return "200 {\"description\":\"" + text + "\"}";
            }
            default -> {
                if (!mTokens.contains(request.headers.getOrDefault("x-client-token", ""))) {
                    return "403 {\"description\":\"Request unauthorized, contains invalid client token\"}";
                }
            }
        }
        switch (request.line) {
            case "GET /v1/FireTV/status" -> {
                return "200 {\"osVersion\":\"0033085688196\",\"platformType\":\"android\",\"turnstileVersion\":\"0.1.147068\"}";
            }
            case "GET /v1/FireTV" -> {
                return "200 " + about;
            }
            case "GET /v1/FireTV2" -> {
                return old ? UNKNOWN : "200 " + about;
            }
            case "GET /v1/FireTV/keyboard" -> {
                return old ? UNKNOWN : "200 {\"mode\":\"keyboard\",\"state\":\"" + mKeyboard + "\",\"text\":\"" + mHint + "\"}";
            }
            case "POST /v1/FireTV/keyboard" -> {
                mKeyboard = "text";
                say("text " + request.value("text"));
            }
            case "POST /v1/FireTV/text" -> say("insert " + request.value("text"));
            case "POST /v1/FireTV/ringRemotes" -> say("ring");
            case "POST /v1/FireTV/voiceCommand?action=start" -> {
                if (mListens) {
                    return "500 {\"description\":\"Failed to handle voice command action\"}";
                }
                mListens = true;
                say("voice start");
            }
            case "POST /v1/FireTV/voiceCommand?action=stop" -> {
                mListens = false;
                say("voice stop");
            }
            default -> {
                Matcher key = Pattern.compile("POST /v1/(FireTV|media)\\?action=(\\w+)").matcher(request.line);
                if (!key.matches()) {
                    return UNKNOWN;
                }
                String type = request.value("keyActionType");
                say((key.group(1).equals("media") ? "" : "key ") + key.group(2) + (type.isEmpty() ? "" : " " + type));
            }
        }
        return OK;
    }

    private static final String OK = "200 {\"description\":\"OK\"}";
    private static final String UNKNOWN = "403 {\"description\":\"Request uri is unauthorized\"}";

    private void serveWake(Socket socket) throws Exception {
        Request request = Request.read(new BufferedInputStream(socket.getInputStream()));
        if (request.line.equals("POST /apps/FireTVRemote")) {
            say("wake");
            if (mServer.isClosed()) {
                start(() -> {
                    // It takes a moment, in which the port is still closed
                    Thread.sleep(300);
                    mServer = listen(port, true);
                    accept(mServer, this::serveRemote);
                });
            }
        }
        // No length: the end of the connection is the end of the answer
        write(socket, "HTTP/1.1 " + (request.line.startsWith("POST") ? "201 Created" : "200 OK") + "\r\nContent-Type: text/xml\r\n\r\n",
                "<service/>".getBytes(StandardCharsets.UTF_8));
    }

    private void serveVoice(Socket socket) throws Exception {
        mVoice = socket;
        InputStream input = new BufferedInputStream(socket.getInputStream());
        Request request = Request.read(input);
        byte[] accept = MessageDigest.getInstance("SHA-1")
                .digest((request.headers.get("sec-websocket-key") + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.UTF_8));
        write(socket, "HTTP/1.1 101 Switching Protocols\r\nconnection: upgrade\r\nupgrade: websocket\r\nsec-websocket-accept: "
                + Base64.getEncoder().encodeToString(accept) + "\r\n\r\n", new byte[0]);
        while (true) {
            int type = next(input) & 0x0F;
            int length = next(input);
            if ((length & 0x80) == 0) {
                throw new IOException("Not masked");
            }
            length &= 0x7F;
            if (length == 126) {
                length = next(input) << 8 | next(input);
            }
            byte[] mask = input.readNBytes(4);
            byte[] content = input.readNBytes(length);
            for (int index = 0; index < content.length; index++) {
                content[index] ^= mask[index % 4];
            }
            if (type == 8) {
                say("voice closed " + ((content[0] & 0xFF) << 8 | content[1] & 0xFF));
                return;
            }
            say("voice " + length + " " + content[1]);
        }
    }

    private static int next(InputStream input) throws IOException {
        int value = input.read();
        if (value < 0) {
            throw new EOFException("Phone left");
        }
        return value;
    }

    // Connections. HTTP on purpose isn't the app's: a mistake there would cancel itself out here

    private record Request(String line, Map<String, String> headers, String body) {
        static Request read(InputStream input) throws IOException {
            String[] words = line(input).split(" ");
            Map<String, String> headers = new HashMap<>();
            for (String header = line(input); !header.isEmpty(); header = line(input)) {
                String[] parts = header.split(": ", 2);
                headers.put(parts[0].toLowerCase(), parts[1]);
            }
            byte[] body = input.readNBytes(Integer.parseInt(headers.getOrDefault("content-length", "0")));
            return new Request(words[0] + " " + words[1], headers, new String(body, StandardCharsets.UTF_8));
        }

        private static String line(InputStream input) throws IOException {
            StringBuilder line = new StringBuilder();
            for (int value = next(input); value != '\n'; value = next(input)) {
                line.append((char) value);
            }
            return line.toString().trim();
        }

        /** Good enough for what the tests send: only quotes and backslashes are escaped. */
        String value(String name) {
            Matcher field = Pattern.compile("\"" + name + "\":\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(body);
            return field.find() ? field.group(1).replaceAll("\\\\(.)", "$1") : "";
        }
    }

    private interface Service {
        void serve(Socket socket) throws Exception;
    }

    private interface Work {
        void run() throws Exception;
    }

    private static void write(Socket socket, String head, byte[] body) throws IOException {
        byte[] start = head.getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[start.length + body.length];
        System.arraycopy(start, 0, all, 0, start.length);
        System.arraycopy(body, 0, all, start.length, body.length);
        socket.getOutputStream().write(all);
        socket.getOutputStream().flush();
    }

    private ServerSocket listen(int port, boolean secure) throws IOException {
        InetAddress here = InetAddress.getByName("127.0.0.1");
        return secure ? mContext.getServerSocketFactory().createServerSocket(port, 10, here) : new ServerSocket(port, 10, here);
    }

    private void accept(ServerSocket server, Service service) {
        start(() -> {
            while (!mClosed) {
                Socket socket = server.accept();
                start(() -> {
                    try (socket) {
                        service.serve(socket);
                    }
                });
            }
        });
    }

    private void start(Work work) {
        Thread thread = new Thread(() -> {
            try {
                work.run();
            } catch (Exception e) {
                // The phone left, or the test is over
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    private void say(String event) {
        received.add(event);
    }
}
