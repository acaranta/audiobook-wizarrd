package app.audiobookwizarrd;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/** Benachrichtigungen der App. Die WebView kann kein Web Push, darum meldet sich die App mit einem eigenen Geräteschlüssel
 *  beim Server an und holt ihre Meldungen etwa alle 15 Minuten ab (JobScheduler, ohne Google-Dienste). */
final class Notifier {
    static final String ACTION_OPEN = "app.audiobookwizarrd.OPEN";
    static final String EXTRA_PATH = "path";
    private static final String CHANNEL = "meldungen";
    private static final int JOB = 41;
    private static final long PERIOD_MS = 15 * 60 * 1000L;
    static volatile boolean busy;
    static volatile String error = "";

    private Notifier() {}

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("abw-notify", Context.MODE_PRIVATE);
    }

    /** Name des Geräts auf dem Server: Hash des Schlüssels, wie ihn der Server speichert. */
    static String endpointFor(String token) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder("app:");
            for (byte b : hash) out.append(String.format("%02x", b));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** Nur Pfade auf dem eigenen Server öffnen («/serie/12»), keine fremden Adressen. */
    static boolean safePath(String path) {
        return path != null && path.length() <= 512 && path.matches("/(?!/)[A-Za-z0-9/_.~%?=&+-]*");
    }

    /** Autorenseiten können Umlaute enthalten: die werden kodiert, alles andere Unsichere führt zu den Benachrichtigungen. */
    private static String openPath(String path) {
        if (safePath(path)) return path;
        String encoded = path == null ? null : android.net.Uri.encode(path, "/?=&");
        return safePath(encoded) ? encoded : "/benachrichtigungen";
    }

    static JSONObject status(Context c) {
        SharedPreferences p = prefs(c);
        JSONObject s = new JSONObject();
        String token = p.getString("token", null);
        try {
            s.put("on", p.getBoolean("on", false));
            s.put("allowed", NotificationManagerCompat.from(c).areNotificationsEnabled());
            s.put("asked", p.getBoolean("asked", false));
            s.put("busy", busy);
            s.put("error", error);
            s.put("endpoint", token == null ? "" : endpointFor(token));
        } catch (org.json.JSONException ignored) { /* Primitive values cannot fail serialization. */ }
        return s;
    }

    static boolean enabled(Context c) {
        return prefs(c).getBoolean("on", false);
    }

    static void markAsked(Context c) {
        prefs(c).edit().putBoolean("asked", true).apply();
    }

    /** Beim Server anmelden (mit der Sitzung der Weboberfläche) und das Abholen planen. */
    static void enable(Context context, String origin, String cookie) {
        Context c = context.getApplicationContext();
        markAsked(c);
        busy = true;
        error = "";
        new Thread(() -> {
            SharedPreferences p = prefs(c);
            String token = p.getString("token", null);
            if (token == null) {
                byte[] raw = new byte[32];
                new SecureRandom().nextBytes(raw);
                token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
            }
            try {
                int code = register(origin, cookie, token, true);
                if (code == 200) {
                    p.edit().putString("token", token).putString("origin", origin).putBoolean("on", true).apply();
                    schedule(c);
                } else error = code == 401 ? L.t("Bitte zuerst anmelden.", "Please sign in first.", "Veuillez d’abord vous connecter.") : L.t("Server nicht erreichbar. Benachrichtigungen bleiben aus.", "Server not reachable. Notifications stay off.", "Serveur injoignable. Les notifications restent désactivées.");
            } catch (Exception e) { error = L.t("Server nicht erreichbar. Benachrichtigungen bleiben aus.", "Server not reachable. Notifications stay off.", "Serveur injoignable. Les notifications restent désactivées."); }
            busy = false;
        }).start();
    }

    static void disable(Context context, String origin, String cookie) {
        Context c = context.getApplicationContext();
        SharedPreferences p = prefs(c);
        String token = p.getString("token", null);
        forget(c);
        if (token == null) return;
        // Abmelden beim Server ist nett, aber nicht nötig: ein Gerät, das nichts mehr abholt, entfernt der Server selbst
        new Thread(() -> { try { register(origin, cookie, token, false); } catch (Exception ignored) { /* Server räumt später auf. */ } }).start();
    }

    /** Lokal ausschalten (abgemeldet, anderer Server). */
    static void forget(Context c) {
        ((JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE)).cancel(JOB);
        prefs(c).edit().remove("token").remove("origin").putBoolean("on", false).putBoolean("asked", true).apply();
        error = "";
    }

    static String origin(Context c) {
        return prefs(c).getString("origin", null);
    }

    private static int register(String origin, String cookie, String token, boolean on) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(origin + "/api/push/app").openConnection();
        try {
            conn.setConnectTimeout(8000); conn.setReadTimeout(8000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            if (cookie != null && !cookie.isEmpty()) conn.setRequestProperty("Cookie", cookie);
            conn.setRequestProperty("X-ABW-Lang", L.code());  // Meldungen kommen in dieser Sprache und mit diesem Datumsformat
            conn.setRequestProperty("X-ABW-Date", L.dateOrder());
            byte[] body = new JSONObject().put("token", token).put("on", on).toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = conn.getOutputStream()) { out.write(body); }
            return conn.getResponseCode();
        } finally { conn.disconnect(); }
    }

    /** Nach «Beenden erzwingen» löscht Android geplante Jobs: beim Öffnen der App wieder planen. */
    static void ensureScheduled(Context c) {
        if (!prefs(c).getBoolean("on", false)) return;
        if (((JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE)).getPendingJob(JOB) == null) schedule(c);
    }

    static void schedule(Context c) {
        JobInfo job = new JobInfo.Builder(JOB, new ComponentName(c, NotifyJob.class))
            .setPeriodic(PERIOD_MS)
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPersisted(true)
            .build();
        ((JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE)).schedule(job);
    }

    private static volatile long lastPoll;

    /** Beim Öffnen der App gleich abholen: Android verschiebt den geplanten Job nachts oft um Stunden. */
    static void pollSoon(Context context) {
        long now = System.currentTimeMillis();
        if (now - lastPoll < 60_000 || !prefs(context).getBoolean("on", false)) return;
        lastPoll = now;
        Context c = context.getApplicationContext();
        new Thread(() -> poll(c)).start();
    }

    /** Neue Meldungen holen und anzeigen. Läuft im Hintergrund-Thread. */
    static void poll(Context context) {
        Context c = context.getApplicationContext();
        SharedPreferences p = prefs(c);
        String token = p.getString("token", null), origin = p.getString("origin", null);
        if (!p.getBoolean("on", false) || token == null || origin == null) return;
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(origin + "/api/push/app/inbox").openConnection();
            conn.setConnectTimeout(10000); conn.setReadTimeout(10000);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestProperty("X-ABW-Device", token);
            int code = conn.getResponseCode();
            if (code == 404) { forget(c); return; }  // Gerät auf dem Server entfernt
            if (code != 200) return;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (InputStream in = conn.getInputStream()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) > 0) { buf.write(chunk, 0, n); if (buf.size() > 512 * 1024) return; }
            }
            JSONArray messages = new JSONObject(buf.toString("UTF-8")).optJSONArray("messages");
            if (messages == null) return;
            for (int i = 0; i < messages.length(); i++) show(c, messages.getJSONObject(i));
        } catch (Exception ignored) { /* Kein Netz: beim nächsten Mal. */ }
        finally { if (conn != null) conn.disconnect(); }
    }

    private static void show(Context c, JSONObject m) {
        NotificationManager manager = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, L.t("Meldungen", "Notifications", "Notifications"), NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription(L.t("Neue Bände, neue Bücher im Bestand, Empfehlungen", "New volumes, new books in the library, recommendations", "Nouveaux tomes, nouveaux livres dans la bibliothèque, recommandations"));
            manager.createNotificationChannel(channel);
        }
        String path = m.optString("url", "/benachrichtigungen");
        Intent open = new Intent(c, MainActivity.class).setAction(ACTION_OPEN)
            .putExtra(EXTRA_PATH, openPath(path))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        int id = m.optString("tag", String.valueOf(m.optLong("id"))).hashCode();
        PendingIntent pi = PendingIntent.getActivity(c, id, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        String body = m.optString("body", "");
        NotificationCompat.Builder n = new NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(Color.rgb(124, 92, 255))
            .setContentTitle(m.optString("title", "AudioBook Wizarrd"))
            .setContentText(body)
            .setStyle(new NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi);
        try { NotificationManagerCompat.from(c).notify(id, n.build()); }
        catch (SecurityException ignored) { /* Benachrichtigungen nicht erlaubt: die Einstellungen zeigen das an. */ }
    }
}
