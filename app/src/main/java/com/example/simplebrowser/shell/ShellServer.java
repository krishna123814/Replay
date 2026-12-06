package com.example.simplebrowser.shell;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.TimeUnit;

/**
 * Mini-Shizuku server. adb se `app_process` ke zariye shell UID (2000) me start hota hai aur
 * restart tak chalta rehta hai (debugging band karne par bhi). Sirf 127.0.0.1 par sunta hai,
 * token chahiye, aur sirf allow-list ke commands chalata hai.
 *
 * Protocol: line1 = token, line2 = command. Jawab = output, phir connection band.
 */
public class ShellServer {

    private static final String[] ALLOW = {
            "cmd location set-location-enabled ",
            "cmd connectivity airplane-mode ",
            "svc data ",
            "svc wifi ",
            "settings put global enable_freeform_support ",
            "settings put global force_resizable_activities ",
            "settings put global freeform_window_management ",
            "settings put global enable_non_resizable_multi_window ",
            "settings put global adb_wifi_enabled ",
            "settings put global development_settings_enabled ",
            "settings put secure location_mode ",
            "pm grant com.example.simplebrowser ",
            "cmd appops set com.example.simplebrowser ",
            "input keyevent 26",
            "dumpsys meminfo",
            "am kill ",
            "settings put global force_fsg_nav_bar ",
            "cmd overlay enable com.android.internal.systemui.navbar.gestural",
            "input keyevent 4",
            "dumpsys activity activities",
            "am task resize ",
            "am force-stop ",
            "input keyevent 223",
            "am start ",
            "settings put global adb_allowed_connection_time ",
            "settings put global settings_enable_monitor_phantom_procs ",
            "device_config put activity_manager max_phantom_processes ",
            "device_config set_sync_disabled_for_tests ",
            "dumpsys deviceidle whitelist +com.example.simplebrowser",
    };

    public static void main(String[] a) throws Exception {
        final int port = Integer.parseInt(a[0]);
        final String token = a[1];
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 8);
        while (true) {
            final Socket s = ss.accept();
            new Thread(new Runnable() {
                @Override public void run() { handle(s, token); }
            }).start();
        }
    }

    private static boolean allowed(String cmd) {
        if (cmd.equals("ping")) return true;
        for (int i = 0; i < cmd.length(); i++) {
            char c = cmd.charAt(i);
            if (c == ';' || c == '&' || c == '|' || c == '`' || c == '$' || c == '>' || c == '<'
                    || c == '\n' || c == '\r' || c == '\\') return false;
        }
        for (String p : ALLOW) if (cmd.startsWith(p)) return true;
        return false;
    }

    private static void handle(Socket s, String token) {
        try {
            s.setSoTimeout(5000);
            BufferedReader in = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            String t = in.readLine();
            String cmd = in.readLine();
            OutputStream out = s.getOutputStream();
            String reply;
            if (t == null || cmd == null || !MessageDigest.isEqual(
                    t.getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
                reply = "DENIED: token";
            } else if (!allowed(cmd)) {
                reply = "DENIED: command allow-list me nahi";
            } else if (cmd.equals("ping")) {
                reply = "pong7";
            } else {
                reply = run(cmd);
            }
            out.write(reply.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable ignored) {
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    private static String run(String cmd) {
        try {
            Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).start();
            try { p.getOutputStream().close(); } catch (Throwable ignored) { }
            InputStream is = p.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) > 0 && bo.size() < 3000000) bo.write(buf, 0, n);
            if (!p.waitFor(15, TimeUnit.SECONDS)) p.destroy();
            return bo.toString("UTF-8").trim();
        } catch (Throwable e) {
            return "ERR: " + e.getMessage();
        }
    }
}
