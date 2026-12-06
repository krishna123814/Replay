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
 * restart tak chalta rehta hai (debugging band karne par bhi). Sirf 127.0.0.1 par sunta hai
 * aur token chahiye.
 *
 * ############################################################################
 * #  FROZEN FILE - ISE MAT BADLO  (AI / developer ke liye zaroori note)       #
 * ############################################################################
 * Ye server ek alag process hai jo purane APK ke code se chalta rehta hai. Is file me
 * KUCH BHI badloge (ya PONG ka version badhaoge) to har user ko Wi-Fi + Wireless debugging
 * se dobara connect karna padega. Isliye:
 *   - Ye server ab "dumb pipe" hai: token sahi ho to command chalata hai, bas.
 *   - Kaun si command allowed hai, ye check APP side me hota hai:
 *     ShellCore.cmdAllowed()  (ShellCore.kt). Naya command chahiye to wahan badlo.
 *   - Naye feature / naye shell command ke liye sirf app-side code (ShellCore.kt,
 *     RamActivity.kt, ...) badlo. ShellServer.java aur ShellCore.SERVER_PONG ko mat chhuo.
 *   - Sirf tab badlo jab server ka apna logic (socket/protocol) sach me kharab ho, aur tab
 *     user ko pehle batao ki ek baar dobara connect karna padega.
 *
 * Protocol: line1 = token, line2 = command. Jawab = output, phir connection band.
 */
public class ShellServer {

    /** FROZEN: ShellCore.SERVER_PONG se match hona chahiye. Mat badlo. */
    private static final String PONG = "pong8";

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
            } else if (cmd.equals("ping")) {
                reply = PONG;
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
