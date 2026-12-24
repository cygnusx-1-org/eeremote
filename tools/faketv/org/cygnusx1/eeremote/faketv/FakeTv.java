package org.cygnusx1.eeremote.faketv;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;
import java.util.AbstractMap.SimpleEntry;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Scanner;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedTrustManager;

/**
 * A stand-in for a TV's remote service, for the tests and for trying the app in an emulator, which can't see the TVs in the
 * network. It pairs, takes keys, text and voice, and tells what it got. Its messages were checked against Google's own phone
 * remote.
 *
 * <p>On its own, on this computer: {@code java FakeTv.java [port]}. It prints the pairing code and everything it gets, and
 * takes these lines on its input: {@code field [hint]}, {@code password}, {@code unknown}, {@code nofield}, {@code text ...},
 * {@code voicestop}, {@code drop}, {@code unpair}, {@code screen on|off}, {@code features <bits>}, {@code strict on|off}. An
 * emulator reaches it at 10.0.2.2; {@code MdnsAnnounce} makes it show up there.
 */
public class FakeTv implements Closeable {
    public static final int ALL_FEATURES = 2 | 4 | 8 | 16 | 32 | 64 | 512 | 2048;

    /** What came in, as "key 19 1", "text hello", "action 3", "voice begin", "voice end", "voice 200", "find 1"… */
    public final BlockingQueue<String> received = new LinkedBlockingQueue<>();
    /** The codes it showed, one per pairing. */
    public final BlockingQueue<String> codes = new LinkedBlockingQueue<>();

    public final int port;
    public volatile int features = ALL_FEATURES;
    public volatile boolean pings = true;
    /** Whether it drops what was typed for an older text than it has, as some TVs do: "dropped". */
    public volatile boolean strict;
    private final boolean mPrints;
    private final X509Certificate mCertificate;
    private final SSLServerSocket mRemoteServer;
    private final SSLServerSocket mPairingServer;
    private final Set<X509Certificate> mPaired = Collections.synchronizedSet(new HashSet<>());
    private final StringBuilder mText = new StringBuilder();
    private volatile SSLSocket mRemote;
    private volatile SSLSocket mPairing;
    private int mFieldId;
    private int mTextId;
    private int mVolume = 20;
    private boolean mMuted;
    private boolean mScreenOn = true;
    private volatile boolean mClosed;

    public static void main(String[] args) throws Exception {
        FakeTv tv = new FakeTv(args.length > 0 ? Integer.parseInt(args[0]) : 6466, true);
        System.out.println("TV on 127.0.0.1:" + tv.port);
        Scanner input = new Scanner(System.in);
        while (input.hasNextLine()) {
            String[] words = input.nextLine().trim().split(" ", 2);
            String rest = words.length > 1 ? words[1] : "";
            switch (words[0]) {
                case "field" -> tv.focusField(1, rest.isEmpty() ? "Search movies, TV, and more" : rest, "");
                case "password" -> tv.focusField(129, "Password", "");
                case "unknown" -> tv.focusUnknown("com.example.app");
                case "nofield" -> tv.focusUnknown("com.google.android.apps.tv.launcherx");
                case "text" -> tv.changeText(rest);
                case "voicestop" -> tv.stopVoice();
                case "drop" -> tv.drop();
                case "unpair" -> tv.unpair();
                case "screen" -> tv.setScreenOn(rest.equals("on"));
                case "features" -> tv.features = Integer.parseInt(rest);
                case "strict" -> tv.strict = rest.equals("on");
                default -> System.out.println("Unknown: " + words[0]);
            }
        }
    }

    /** @param port the remote port, the pairing port is the next one. 0 takes two free ones. */
    public FakeTv(int port, boolean prints) throws Exception {
        mPrints = prints;
        KeyStore keys = createKeys();
        mCertificate = (X509Certificate) keys.getCertificate("tv");
        KeyManagerFactory factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        factory.init(keys, "faketv".toCharArray());
        SSLContext remote = SSLContext.getInstance("TLS");
        remote.init(factory.getKeyManagers(), new TrustManager[]{new PhoneTrust(true)}, null);
        SSLContext pairing = SSLContext.getInstance("TLS");
        pairing.init(factory.getKeyManagers(), new TrustManager[]{new PhoneTrust(false)}, null);

        SSLServerSocket remoteServer = null;
        SSLServerSocket pairingServer = null;
        for (int tries = 0; pairingServer == null; tries++) {
            remoteServer = listen(remote, port);
            try {
                pairingServer = listen(pairing, remoteServer.getLocalPort() + 1);
            } catch (IOException e) {
                remoteServer.close();
                if (port != 0 || tries > 20) {
                    throw e;
                }
            }
        }
        mRemoteServer = remoteServer;
        mPairingServer = pairingServer;
        this.port = remoteServer.getLocalPort();
        accept(mRemoteServer, this::serveRemote);
        accept(mPairingServer, this::servePairing);
    }

    @Override
    public void close() throws IOException {
        mClosed = true;
        mRemoteServer.close();
        mPairingServer.close();
        drop();
        endPairing();
    }

    // What happens on the TV

    /** The focus is on a field of this type, as EditorInfo.inputType has it. */
    public synchronized void focusField(int inputType, String hint, String text) throws IOException {
        mFieldId++;
        mText.replace(0, mText.length(), text);
        sendField(inputType, hint, "com.example.app");
    }

    /** The focus is in an app that tells nothing about its fields, or on nothing that takes text. */
    public synchronized void focusUnknown(String packageName) throws IOException {
        mText.setLength(0);
        sendField(0, "", packageName);
    }

    public synchronized void changeText(String text) throws IOException {
        mText.replace(0, mText.length(), text);
        sendText();
    }

    public synchronized String getText() {
        return mText.toString();
    }

    public void stopVoice() throws IOException {
        send(message(31, number(1, 7)));
    }

    public void setScreenOn(boolean on) throws IOException {
        mScreenOn = on;
        send(message(40, number(1, on ? 1 : 0)));
    }

    /** Ends the connection, as a TV that restarts does. */
    public void drop() throws IOException {
        SSLSocket remote = mRemote;
        if (remote != null) {
            remote.close();
        }
    }

    /** Someone pressed Back on the code. */
    public void endPairing() throws IOException {
        SSLSocket pairing = mPairing;
        if (pairing != null) {
            pairing.close();
        }
    }

    /** Forgets every phone. */
    public void unpair() {
        mPaired.clear();
    }

    // Remote

    private void serveRemote(SSLSocket socket) throws Exception {
        mRemote = socket;
        InputStream input = socket.getInputStream();
        say("connected");
        send(message(1, number(1, features), message(2, text(1, "Fake TV"), text(2, "Electric Eel"), number(3, 1), text(4, "14"))));
        while (true) {
            List<Map.Entry<Integer, Object>> wrapper = parse(readFrame(input));
            int type = wrapper.get(0).getKey();
            Object content = wrapper.get(0).getValue();
            List<Map.Entry<Integer, Object>> body = type == 31 ? List.of() : parse((byte[]) content);
            switch (type) {
                case 1 -> {
                    say("configure " + get(body, 1));
                    send(message(2));
                }
                case 2 -> {
                    setScreenOn(mScreenOn);
                    sendVolume();
                    focusUnknown("com.google.android.apps.tv.launcherx");
                    startPings(socket);
                    // Last, so what a test does on the TV from here on comes after the above
                    say("active " + get(body, 1));
                }
                case 9 -> {
                    // Pong
                }
                case 10 -> onKey((int) get(body, 1), (int) get(body, 2));
                case 20 -> {
                    say("delete");
                    synchronized (this) {
                        mText.setLength(Math.max(0, mText.length() - 1));
                    }
                }
                case 21 -> onEdit(body);
                case 30 -> say("voice begin");
                case 31 -> say("voice " + ((byte[]) content).length);
                case 32 -> say("voice end");
                case 70 -> say("find " + get(body, 1));
                default -> say("message " + type);
            }
        }
    }

    private void onKey(int code, int action) throws IOException {
        say("key " + code + " " + action);
        if (action == 2) {
            return;
        }
        switch (code) {
            case 24, 25 -> {
                mVolume += code == 24 ? 1 : -1;
                sendVolume();
            }
            case 164 -> {
                mMuted = !mMuted;
                sendVolume();
            }
            case 26 -> setScreenOn(!mScreenOn);
            case 84 -> send(message(30, number(1, 7), text(2, "com.google.android.katniss")));
            default -> {
                // Moves the focus, on a real TV
            }
        }
    }

    private synchronized void onEdit(List<Map.Entry<Integer, Object>> batch) throws IOException {
        // Without a field's number it's for an app that told nothing, which has no text to number either
        if (strict && get(batch, 1) != 0 && get(batch, 2) < mTextId) {
            say("dropped");
            return;
        }
        for (Map.Entry<Integer, Object> field : batch) {
            if (field.getKey() != 3) {
                continue;
            }
            Map.Entry<Integer, Object> edit = parse((byte[]) field.getValue()).get(0);
            List<Map.Entry<Integer, Object>> body = parse((byte[]) edit.getValue());
            if (edit.getKey() == 5) {
                say("action " + get(body, 1));
            } else if (edit.getKey() == 2) {
                boolean replaces = body.size() == 3;
                int start = replaces ? (int) get(body, 1) : mText.length();
                int end = replaces ? (int) get(body, 2) : mText.length();
                mText.replace(start, end, new String((byte[]) body.get(body.size() - 1).getValue(), StandardCharsets.UTF_8));
                say("text " + mText);
                if (replaces) {
                    sendText();
                }
            }
        }
    }

    private void sendField(int inputType, String hint, String packageName) throws IOException {
        send(message(20,
                message(1, number(1, mFieldId), number(2, inputType), number(3, 3), text(10, hint), text(12, packageName)),
                message(2, textStatus())));
    }

    private void sendText() throws IOException {
        send(message(22, number(1, 0), message(2, textStatus())));
    }

    private byte[] textStatus() {
        return join(number(1, ++mTextId), text(2, mText.toString()), number(3, mText.length()), number(4, mText.length()));
    }

    private void sendVolume() throws IOException {
        send(message(50, number(1, 1), number(4, 2), number(5, 0), number(6, 100), number(7, mVolume), number(8, mMuted ? 1 : 0)));
    }

    private void startPings(SSLSocket socket) {
        start(() -> {
            for (int count = 1; pings && !socket.isClosed(); count++) {
                send(message(8, number(1, count)));
                Thread.sleep(5_000);
            }
        });
    }

    private void send(byte[] message) throws IOException {
        SSLSocket remote = mRemote;
        if (remote != null && !remote.isClosed()) {
            synchronized (remote) {
                remote.getOutputStream().write(frame(message));
            }
        }
    }

    // Pairing

    private void servePairing(SSLSocket socket) throws Exception {
        mPairing = socket;
        InputStream input = socket.getInputStream();
        X509Certificate phone = (X509Certificate) socket.getSession().getPeerCertificates()[0];
        byte[] nonce = new byte[2];
        new SecureRandom().nextBytes(nonce);
        byte[] secret = secret(phone, mCertificate, nonce);
        while (true) {
            List<Map.Entry<Integer, Object>> message = parse(readFrame(input));
            if (get(message, 2) != 200) {
                say("pairing refused " + get(message, 2));
                return;
            }
            Map.Entry<Integer, Object> content = message.get(message.size() - 1);
            byte[] hexadecimal = message(2, number(1, 3), number(2, 6));
            switch (content.getKey()) {
                case 10 -> sendPairing(socket, message(11, text(1, "Fake TV")));
                case 20 -> sendPairing(socket, message(20, hexadecimal, number(3, 2)));
                case 30 -> {
                    sendPairing(socket, message(31));
                    String code = String.format("%02X%02X%02X", secret[0], nonce[0], nonce[1]);
                    codes.add(code);
                    if (mPrints) {
                        System.out.println("CODE " + code);
                    }
                }
                case 40 -> {
                    if (!Arrays.equals((byte[]) parse((byte[]) content.getValue()).get(0).getValue(), secret)) {
                        socket.getOutputStream().write(frame(join(number(1, 2), number(2, 402))));
                        return;
                    }
                    mPaired.add(phone);
                    sendPairing(socket, message(41, bytes(1, secret)));
                    say("paired");
                }
                default -> throw new IOException("Unexpected pairing message " + content.getKey());
            }
        }
    }

    private static void sendPairing(SSLSocket socket, byte[] content) throws IOException {
        socket.getOutputStream().write(frame(join(number(1, 2), number(2, 200), content)));
    }

    private static byte[] secret(X509Certificate phone, X509Certificate tv, byte[] nonce) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (X509Certificate certificate : List.of(phone, tv)) {
            RSAPublicKey key = (RSAPublicKey) certificate.getPublicKey();
            for (BigInteger number : List.of(key.getModulus(), key.getPublicExponent())) {
                byte[] bytes = number.toByteArray();
                digest.update(bytes, bytes[0] == 0 ? 1 : 0, bytes[0] == 0 ? bytes.length - 1 : bytes.length);
            }
        }
        return digest.digest(nonce);
    }

    // Connections

    private interface Service {
        void serve(SSLSocket socket) throws Exception;
    }

    private interface Work {
        void run() throws Exception;
    }

    private static SSLServerSocket listen(SSLContext context, int port) throws IOException {
        SSLServerSocket server = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(port, 10, InetAddress.getByName("127.0.0.1"));
        server.setNeedClientAuth(true);
        return server;
    }

    private void accept(SSLServerSocket server, Service service) {
        start(() -> {
            while (!mClosed) {
                SSLSocket socket = (SSLSocket) server.accept();
                start(() -> {
                    try (socket) {
                        socket.startHandshake();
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
                if (mPrints && !mClosed) {
                    System.out.println("ended: " + e);
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
    }

    private void say(String event) {
        received.add(event);
        if (mPrints && !event.equals("voice 200")) {
            System.out.println(event);
        }
    }

    static KeyStore createKeys() throws Exception {
        File folder = Files.createTempDirectory("faketv").toFile();
        File file = new File(folder, "tv.p12");
        try {
            Process keytool = new ProcessBuilder(new File(System.getProperty("java.home"), "bin/keytool").getPath(),
                    "-genkeypair", "-alias", "tv", "-keyalg", "RSA", "-keysize", "2048", "-validity", "3650",
                    "-storetype", "PKCS12", "-keystore", file.getPath(), "-storepass", "faketv",
                    "-dname", "CN=atvremote/faketv/faketv/Fake TV").redirectErrorStream(true).start();
            keytool.getInputStream().readAllBytes();
            keytool.waitFor();
            KeyStore keys = KeyStore.getInstance("PKCS12");
            try (InputStream input = new FileInputStream(file)) {
                keys.load(input, "faketv".toCharArray());
            }
            return keys;
        } finally {
            file.delete();
            folder.delete();
        }
    }

    /** Takes any certificate for pairing, and only the paired ones for the remote. */
    private class PhoneTrust extends X509ExtendedTrustManager {
        private final boolean mOnlyPaired;

        PhoneTrust(boolean onlyPaired) {
            mOnlyPaired = onlyPaired;
        }

        private void check(X509Certificate[] chain) throws CertificateException {
            if (mOnlyPaired && !mPaired.contains(chain[0])) {
                throw new CertificateException("Not paired");
            }
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
            check(chain);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type, Socket socket) throws CertificateException {
            check(chain);
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String type, SSLEngine engine) throws CertificateException {
            check(chain);
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type, Socket socket) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String type, SSLEngine engine) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    // Protobuf, on purpose not the app's: a mistake there would cancel itself out here

    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    private static byte[] varint(long value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while ((value & ~0x7FL) != 0) {
            out.write((int) (value & 0x7F | 0x80));
            value >>>= 7;
        }
        out.write((int) value);
        return out.toByteArray();
    }

    private static byte[] number(int field, long value) {
        return join(varint((long) field << 3), varint(value));
    }

    private static byte[] bytes(int field, byte[] value) {
        return join(varint((long) field << 3 | 2), varint(value.length), value);
    }

    private static byte[] text(int field, String value) {
        return bytes(field, value.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] message(int field, byte[]... parts) {
        return bytes(field, join(parts));
    }

    private static byte[] frame(byte[] message) {
        return join(varint(message.length), message);
    }

    private static byte[] readFrame(InputStream input) throws IOException {
        long length = 0;
        for (int shift = 0; ; shift += 7) {
            int value = input.read();
            if (value < 0) {
                throw new IOException("Phone left");
            }
            length |= (long) (value & 0x7F) << shift;
            if (value < 0x80) {
                break;
            }
        }
        byte[] message = input.readNBytes((int) length);
        if (message.length < length) {
            throw new IOException("Phone left");
        }
        return message;
    }

    private static List<Map.Entry<Integer, Object>> parse(byte[] data) {
        List<Map.Entry<Integer, Object>> fields = new ArrayList<>();
        int[] position = {0};
        while (position[0] < data.length) {
            long tag = readVarint(data, position);
            Object value;
            if ((tag & 7) == 0) {
                value = readVarint(data, position);
            } else if ((tag & 7) == 2) {
                int length = (int) readVarint(data, position);
                value = Arrays.copyOfRange(data, position[0], position[0] + length);
                position[0] += length;
            } else {
                throw new IllegalArgumentException("Wire type " + (tag & 7));
            }
            fields.add(new SimpleEntry<>((int) (tag >>> 3), value));
        }
        return fields;
    }

    private static long readVarint(byte[] data, int[] position) {
        long value = 0;
        for (int shift = 0; ; shift += 7) {
            byte next = data[position[0]++];
            value |= (long) (next & 0x7F) << shift;
            if (next >= 0) {
                return value;
            }
        }
    }

    private static long get(List<Map.Entry<Integer, Object>> fields, int field) {
        for (Map.Entry<Integer, Object> entry : fields) {
            if (entry.getKey() == field) {
                return (Long) entry.getValue();
            }
        }
        return 0;
    }
}
