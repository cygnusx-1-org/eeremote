package org.cygnusx1.eeremote.faketv;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;

/**
 * Makes a {@link FakeTv} on the computer show up in an emulator, which doesn't get the network's mDNS. It runs inside the
 * emulator, needs root there, and announces the TV once a second:
 *
 * <pre>
 * javac --release 8 -d /var/tmp/announce MdnsAnnounce.java
 * d8 --min-api 30 --output /var/tmp/announce.jar /var/tmp/announce/org/cygnusx1/eeremote/faketv/*.class
 * adb push /var/tmp/announce.jar /data/local/tmp/
 * adb shell "CLASSPATH=/data/local/tmp/announce.jar app_process /system/bin org.cygnusx1.eeremote.faketv.MdnsAnnounce 'Living Room TV' 10.0.2.2 6466"
 * </pre>
 */
public class MdnsAnnounce {
    private static final String[] SERVICE = {"_androidtvremote2", "_tcp", "local"};
    private static final String[] HOST = {"faketv", "local"};

    public static void main(String[] args) throws Exception {
        String[] instance = {args[0], SERVICE[0], SERVICE[1], SERVICE[2]};
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream packet = new DataOutputStream(bytes);
        for (int value : new int[]{0, 0x8400, 0, 3, 0, 0}) {
            packet.writeShort(value);
        }
        record(packet, SERVICE, 12, name(instance));
        ByteArrayOutputStream service = new ByteArrayOutputStream();
        DataOutputStream content = new DataOutputStream(service);
        content.writeInt(0);
        content.writeShort(Integer.parseInt(args[2]));
        content.write(name(HOST));
        record(packet, instance, 33, service.toByteArray());
        record(packet, HOST, 1, InetAddress.getByName(args[1]).getAddress());

        MulticastSocket socket = new MulticastSocket();
        socket.setNetworkInterface(NetworkInterface.getByName("wlan0"));
        socket.setTimeToLive(1);
        while (true) {
            socket.send(new DatagramPacket(bytes.toByteArray(), bytes.size(), InetAddress.getByName("224.0.0.251"), 5353));
            Thread.sleep(1_000);
        }
    }

    private static void record(DataOutputStream packet, String[] name, int type, byte[] content) throws IOException {
        packet.write(name(name));
        packet.writeShort(type);
        packet.writeShort(1);
        packet.writeInt(120);
        packet.writeShort(content.length);
        packet.write(content);
    }

    private static byte[] name(String[] labels) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (String label : labels) {
            byte[] text = label.getBytes(StandardCharsets.UTF_8);
            out.write(text.length);
            out.write(text);
        }
        out.write(0);
        return out.toByteArray();
    }
}
