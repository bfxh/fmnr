package dev.fmnr.hub;

import android.content.Context;
import android.net.wifi.WifiManager;

import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/** 局域网 UDP 广播发现电脑端 zhong-hub（端口 47654）。 */
public final class HubDiscovery {
    public static final int UDP_PORT = 47654;
    public static final int TCP_PORT = 47655;

    public static final class Found {
        public String name;
        public String id;
        public String addr;
        public int port;
    }

    private HubDiscovery() {}

    public static List<Found> discover(Context ctx, int timeoutMs) {
        ArrayList<Found> out = new ArrayList<>();
        DatagramSocket sock = null;
        WifiManager.MulticastLock lock = null;
        try {
            sock = new DatagramSocket();
            sock.setBroadcast(true);
            sock.setSoTimeout(250);
            try {
                WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
                if (wm != null) {
                    lock = wm.createMulticastLock("fmnr-hub");
                    lock.setReferenceCounted(false);
                    lock.acquire();
                }
            } catch (Exception ignored) {
            }
            byte[] magic = "FMH1-DISCOVER".getBytes(StandardCharsets.US_ASCII);
            byte[] msg = new byte[magic.length + 1];
            System.arraycopy(magic, 0, msg, 0, magic.length);
            msg[magic.length] = 1;
            try {
                sock.send(new DatagramPacket(msg, msg.length, InetAddress.getByName("255.255.255.255"), UDP_PORT));
            } catch (Exception ignored) {
            }
            try {
                sock.send(new DatagramPacket(msg, msg.length, InetAddress.getByName("127.0.0.1"), UDP_PORT));
            } catch (Exception ignored) {
            }
            // 有些路由器会拦 255.255.255.255，再对每个网卡的广播地址发一份
            try {
                Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
                while (nis.hasMoreElements()) {
                    NetworkInterface ni = nis.nextElement();
                    if (!ni.isUp() || ni.isLoopback()) continue;
                    for (InterfaceAddress ia : ni.getInterfaceAddresses()) {
                        InetAddress bc = ia.getBroadcast();
                        if (bc != null) {
                            try {
                                sock.send(new DatagramPacket(msg, msg.length, bc, UDP_PORT));
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            } catch (Exception ignored) {
            }
            long end = System.currentTimeMillis() + timeoutMs;
            byte[] buf = new byte[2048];
            while (System.currentTimeMillis() < end) {
                try {
                    DatagramPacket p = new DatagramPacket(buf, buf.length);
                    sock.receive(p);
                    JSONObject v = new JSONObject(new String(p.getData(), 0, p.getLength(), StandardCharsets.UTF_8));
                    if (!"FMH1".equals(v.optString("fmnr"))) continue;
                    Found f = new Found();
                    f.name = v.optString("name", "电脑");
                    f.id = v.optString("device_id", "");
                    f.addr = p.getAddress().getHostAddress();
                    f.port = v.optInt("tcp_port", TCP_PORT);
                    boolean dup = false;
                    for (Found e : out) {
                        if (e.id.equals(f.id)) {
                            dup = true;
                            break;
                        }
                    }
                    if (!dup) out.add(f);
                } catch (SocketTimeoutException ignored) {
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        } finally {
            try {
                if (lock != null) lock.release();
            } catch (Exception ignored) {
            }
            if (sock != null) sock.close();
        }
        return out;
    }
}