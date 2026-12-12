package com.suda1088.agent2api;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.text.format.Formatter;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Collections;
import java.util.List;

/** 局域网地址探测：给出「别的设备该填什么地址」。 */
public final class NetInfo {

    private NetInfo() {
    }

    /** 优先取 wlan 网卡的 IPv4；取不到再遍历其它非回环网卡。 */
    public static String lanIp(Context context) {
        String wifi = wifiIp(context);
        if (wifi != null) {
            return wifi;
        }
        try {
            List<NetworkInterface> interfaces = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface ni : interfaces) {
                if (!ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String host = addr.getHostAddress();
                        if (host != null && !host.startsWith("169.254.")) {
                            return host;
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    @SuppressWarnings("deprecation")
    private static String wifiIp(Context context) {
        try {
            WifiManager wm = (WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm == null) {
                return null;
            }
            int ip = wm.getConnectionInfo().getIpAddress();
            if (ip == 0) {
                return null;
            }
            return Formatter.formatIpAddress(ip);
        } catch (Exception e) {
            return null;
        }
    }

    public static String localUrl() {
        return "http://127.0.0.1:" + Config.PORT;
    }

    public static String lanUrl(Context context) {
        String ip = lanIp(context);
        return ip == null ? null : "http://" + ip + ":" + Config.PORT;
    }
}
