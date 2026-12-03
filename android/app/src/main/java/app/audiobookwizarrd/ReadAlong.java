package app.audiobookwizarrd;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

/** Mitlesen: der Text des E-Books, hervorgehoben im Takt des Hörbuchs. Während die Ansicht offen ist, erkennt die App
 *  die nächsten Minuten im Voraus (Spracherkennung im Gerät, Stück für Stück) und sucht das Gehörte im Buchtext.
 *  Was einmal zugeordnet ist, bleibt je Buch gespeichert und muss nicht neu erkannt werden. */
final class ReadAlong {
    static final long WINDOW = 30_000;     // so lang ist ein erkanntes Stück
    static final long AHEAD = 150_000;     // so weit voraus wird erkannt
    static final long PAD = 1_000;         // Rand vor und nach dem Stück, damit kein Wort abgeschnitten wird
    static final int KEEP_BOOKS = 20;      // so viele Bücher bleiben gespeichert
    static final double WORDS_PER_MS = 2.6 / 1000;

    /** Was die Wiedergabe gerade spielt; kommt vom Hauptthread. */
    static final class Playback {
        final int bookId;
        final boolean playing;
        final long positionMs, durationMs;
        final String[] uris;
        final long[] offsets, durations;
        final String cookie;
        Playback(int bookId, boolean playing, long positionMs, long durationMs, String[] uris, long[] offsets, long[] durations, String cookie) {
            this.bookId = bookId; this.playing = playing; this.positionMs = positionMs; this.durationMs = durationMs;
            this.uris = uris; this.offsets = offsets; this.durations = durations; this.cookie = cookie;
        }
    }

    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Object lock = new Object();
    private static Context app;
    private static String origin, cookie;
    private static int bookId;
    private static volatile BookText text;
    private static volatile Store store;
    private static volatile boolean open;
    private static volatile int generation;
    private static volatile String status = "idle", message = "";
    private static volatile long working = -1;  // Beginn des Stücks, das gerade erkannt wird
    private static volatile String downloading;
    private static volatile int downloadPercent;

    private ReadAlong() {}

    static File dir(Context c, int book) { return new File(new File(c.getFilesDir(), "readalong"), String.valueOf(book)); }

    // ---------- Ansicht öffnen und schliessen ----------

    static void open(Context c, String server, String auth, int book) {
        synchronized (lock) {
            app = c.getApplicationContext();
            origin = server;
            cookie = auth;
            if (open && bookId == book) return;
            if (open) Whisper.abort();  // anderes Buch: die laufende Erkennung gehört zum alten
            bookId = book;
            open = true;
            text = null;
            store = null;
            final int gen = ++generation;
            status = "text";
            message = "";
            Thread worker = new Thread(() -> run(gen), "abw-readalong");
            worker.setPriority(Thread.MIN_PRIORITY);
            worker.start();
        }
    }

    static void close() {
        synchronized (lock) {
            open = false;
            ++generation;
            status = "idle";
        }
        Whisper.abort();
    }

    private static boolean current(int gen) { return open && gen == generation; }

    // ---------- Ablauf im Hintergrund ----------

    private static void run(int gen) {
        final int book = bookId;
        try {
            BookText t = loadText(app, origin, cookie, book);
            if (!current(gen)) return;
            text = t;
            Store s = new Store(new File(dir(app, book), "timeline.txt"), t.version, t.size());
            store = s;
            touch(app, book);
            while (current(gen)) {
                if (!Whisper.supported()) { status = "unsupported"; return; }
                Whisper.Model m = Whisper.model(Whisper.chosen(app));
                if (m == null || !Whisper.installed(app, m)) { status = "model"; pause(1000); continue; }
                Playback p = playback();
                if (p == null || p.bookId != book || p.uris.length == 0) { status = "notPlaying"; pause(1000); continue; }
                long next = s.nextMissing(p.positionMs, Math.min(p.durationMs > 0 ? p.durationMs : Long.MAX_VALUE, p.positionMs + AHEAD));
                if (next < 0) { status = "ready"; pause(1000); continue; }
                status = "working";
                working = next;
                try {
                    transcribe(gen, t, s, p, next);
                    message = "";
                } catch (Exception e) {
                    // z. B. Stream kurz weg: Meldung zeigen und es nach einer Pause wieder versuchen
                    if (!current(gen)) return;
                    status = "error";
                    message = e.getMessage() == null ? e.toString() : e.getMessage();
                    pause(5000);
                } finally { working = -1; }
            }
        } catch (Exception e) {
            if (!current(gen)) return;
            status = "error";
            message = e.getMessage() == null ? e.toString() : e.getMessage();
        } finally {
            AudioWindow.release();
        }
    }

    private static void transcribe(int gen, BookText t, Store s, Playback p, long start) throws Exception {
        long from = Math.max(0, start - PAD), to = start + WINDOW + PAD;
        if (p.durationMs > 0) to = Math.min(to, p.durationMs);
        float[] pcm = decode(gen, p, from, to);
        if (pcm == null || !current(gen)) return;
        if (pcm.length < AudioWindow.RATE) { s.add(start, false, new ArrayList<>()); return; }
        List<Whisper.Word> words = Whisper.transcribe(app, pcm, t.lang);
        if (words == null || !current(gen)) return;  // abgebrochen: anderer Ort im Buch
        List<String> heard = new ArrayList<>();
        List<Long> times = new ArrayList<>();
        for (Whisper.Word w : words) {
            long at = from + w.start;
            if (at < start || at >= start + WINDOW) continue;
            List<String> parts = BookText.split(w.text);
            for (int i = 0; i < parts.size(); i++) {
                heard.add(parts.get(i));
                times.add(at + (from + w.end - at) * i / parts.size());
            }
        }
        long[] tm = new long[times.size()];
        for (int i = 0; i < tm.length; i++) tm[i] = times.get(i);
        List<Aligner.Anchor> anchors = Aligner.match(t, heard, tm, s.expected(start));
        s.add(start, !anchors.isEmpty(), anchors);
    }

    /** Ausschnitt [from, to) des ganzen Buchs; über die Grenze zweier Dateien hinweg zusammengesetzt. */
    private static float[] decode(int gen, Playback p, long from, long to) throws Exception {
        List<float[]> parts = new ArrayList<>();
        for (int i = 0; i < p.uris.length; i++) {
            long a = p.offsets[i], b = a + (p.durations[i] > 0 ? p.durations[i] : Long.MAX_VALUE / 4);
            if (b <= from || a >= to) continue;
            float[] part = AudioWindow.decode(p.uris[i], p.cookie, Math.max(0, from - a), Math.min(b, to) - a, () -> !current(gen));
            if (part == null) return null;
            parts.add(part);
        }
        if (parts.isEmpty()) return new float[0];
        if (parts.size() == 1) return parts.get(0);
        int n = 0;
        for (float[] x : parts) n += x.length;
        float[] out = new float[n];
        int k = 0;
        for (float[] x : parts) { System.arraycopy(x, 0, out, k, x.length); k += x.length; }
        return out;
    }

    private static void pause(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
    }

    /** Stand der Wiedergabe vom Hauptthread holen. */
    private static Playback playback() throws InterruptedException {
        AtomicReference<Playback> out = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        main.post(() -> {
            try {
                PlaybackService service = PlaybackService.instance;
                if (service != null) out.set(service.readAlongPlayback());
            } finally { done.countDown(); }
        });
        done.await();
        return out.get();
    }

    // ---------- Buchtext ----------

    /** Text aus dem Speicher des Geräts, sonst vom Server (und dann gespeichert). */
    static BookText loadText(Context c, String server, String auth, int book) throws Exception {
        File f = new File(dir(c, book), "text.json");
        Exception failed = null;
        if (!f.isFile() && server != null) {
            try { fetch(c, server, auth, book); }
            catch (Exception e) { failed = e; }
        }
        if (!f.isFile()) throw failed != null ? failed : new IllegalStateException(L.t("Kein E-Book-Text auf dem Gerät", "No e-book text on the device", "Aucun texte d’e-book sur l’appareil"));
        return new BookText(new JSONObject(readFile(f)));
    }

    /** Für offline geladene Bücher den Text gleich mitnehmen. Ohne E-Book wird eine Woche lang nicht wieder gefragt.
     *  Läuft im Hintergrund-Thread. */
    static void prefetch(Context c, String server, String auth, int book) {
        File d = dir(c, book), none = new File(d, "none");
        if (new File(d, "text.json").isFile()) return;
        if (none.isFile() && System.currentTimeMillis() - none.lastModified() < 7L * 24 * 3600 * 1000) return;
        try { fetch(c, server, auth, book); none.delete(); touch(c, book); }
        catch (NoEbook e) {
            try { if (d.isDirectory() || d.mkdirs()) new FileOutputStream(none).close(); } catch (Exception ignored) { /* nächstes Mal */ }
        } catch (Exception ignored) { /* nächster Abgleich versucht es wieder */ }
    }

    static final class NoEbook extends IllegalStateException {
        NoEbook() { super(L.t("Zu diesem Hörbuch gibt es kein E-Book", "There is no e-book for this audiobook", "Ce livre audio n’a pas d’e-book")); }
    }

    private static void fetch(Context c, String server, String auth, int book) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(server + "/api/player/book/" + book + "/ebook-text").openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(60000);
        conn.setInstanceFollowRedirects(false);
        if (auth != null && !auth.isEmpty()) conn.setRequestProperty("Cookie", auth);
        try {
            int code = conn.getResponseCode();
            if (code == 404) throw new NoEbook();
            if (code != 200) {
                String detail = "";
                try (InputStream err = conn.getErrorStream()) {
                    if (err != null) detail = new JSONObject(new String(readAll(err, 65536), StandardCharsets.UTF_8)).optString("detail", "");
                } catch (Exception ignored) { /* keine Meldung */ }
                throw new IllegalStateException(detail.isEmpty() ? L.t("E-Book-Text nicht verfügbar (HTTP ", "E-book text not available (HTTP ", "Texte de l’e-book indisponible (HTTP ") + code + ")" : detail);
            }
            byte[] body;
            try (InputStream in = conn.getInputStream()) { body = readAll(in, 60_000_000); }
            new BookText(new JSONObject(new String(body, StandardCharsets.UTF_8)));  // nur Gültiges speichern
            File d = dir(c, book);
            if (!d.isDirectory() && !d.mkdirs()) throw new IllegalStateException(L.t("Kein Speicherplatz", "No storage space", "Espace de stockage insuffisant"));
            File part = new File(d, "text.json.part");
            try (OutputStream out = new FileOutputStream(part)) { out.write(body); }
            if (!part.renameTo(new File(d, "text.json"))) throw new IllegalStateException(L.t("Text konnte nicht gespeichert werden", "The text could not be saved", "Le texte n’a pas pu être enregistré"));
        } finally { conn.disconnect(); }
    }

    private static byte[] readAll(InputStream in, int limit) throws Exception {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        byte[] chunk = new byte[65536];
        int n;
        while ((n = in.read(chunk)) > 0) {
            buf.write(chunk, 0, n);
            if (buf.size() > limit) throw new IllegalStateException(L.t("E-Book zu gross", "E-book too large", "E-book trop volumineux"));
        }
        return buf.toByteArray();
    }

    private static String readFile(File f) throws Exception {
        try (InputStream in = new FileInputStream(f)) { return new String(readAll(in, 80_000_000), StandardCharsets.UTF_8); }
    }

    /** Zuletzt benutzt merken; die ältesten Bücher über KEEP_BOOKS fallen weg. */
    private static void touch(Context c, int book) {
        File d = dir(c, book);
        d.setLastModified(System.currentTimeMillis());
        File[] all = d.getParentFile() == null ? null : d.getParentFile().listFiles(f -> new File(f, "text.json").isFile());
        if (all == null || all.length <= KEEP_BOOKS) return;
        Arrays.sort(all, (x, y) -> Long.compare(y.lastModified(), x.lastModified()));
        for (int i = KEEP_BOOKS; i < all.length; i++) {
            if (all[i].getName().equals(String.valueOf(bookId)) && open) continue;
            File[] files = all[i].listFiles();
            if (files != null) for (File f : files) f.delete();
            all[i].delete();
        }
    }

    // ---------- Für die Oberfläche (Hauptthread) ----------

    /** Stand für die Oberfläche: Status, Modell und die Wörter rund um die Hörposition mit ihren Zeiten. */
    static JSONObject state(Context c) {
        JSONObject o = new JSONObject();
        try {
            o.put("supported", Whisper.supported());
            o.put("open", open);
            o.put("bookId", open ? bookId : 0);
            o.put("model", Whisper.chosen(c));
            o.put("installed", new JSONArray(Whisper.installedNames(c)));
            o.put("downloading", downloading == null ? JSONObject.NULL : downloading);
            o.put("downloadPercent", downloadPercent);
            if (!open) { o.put("status", "idle"); return o; }
            BookText t = text;
            Store s = store;
            o.put("sections", t == null ? 0 : t.titles.length);
            PlaybackService service = PlaybackService.instance;
            Playback p = service == null ? null : service.readAlongPlayback();
            String st = status;
            if (t != null && s != null && p != null && p.bookId == bookId) {
                long pos = p.positionMs;
                // Weit weg gesprungen: laufende Erkennung abbrechen, damit die neue Stelle zuerst drankommt
                long w = working;
                if (w >= 0 && (pos < w - WINDOW || pos > w + AHEAD + WINDOW)) Whisper.abort();
                Boolean found = s.window(pos);
                if (Boolean.FALSE.equals(found)) st = "missing";
                else if (found == null && ("ready".equals(st) || "working".equals(st))) st = "waiting";
                JSONArray words = new JSONArray();
                for (Map.Entry<Long, Integer> e : s.around(pos - 2000, pos + 8000)) {
                    int word = e.getValue();
                    words.put(new JSONArray().put(e.getKey()).put(t.section[word]).put(t.start[word]).put(t.end[word]));
                }
                o.put("words", words);
                o.put("ahead", Math.max(0, s.coveredUntil(pos) - pos));
            }
            o.put("status", st);
            o.put("message", message);
        } catch (Exception ignored) { /* einfache Werte */ }
        return o;
    }

    /** Ein Abschnitt des Buchtexts zum Anzeigen. */
    static JSONObject section(int index) {
        JSONObject o = new JSONObject();
        BookText t = text;
        try {
            o.put("type", "readAlongText");
            o.put("bookId", bookId);
            if (t == null || index < 0 || index >= t.titles.length) { o.put("section", -1); return o; }
            o.put("section", index);
            o.put("count", t.titles.length);
            o.put("title", t.titles[index]);
            o.put("text", t.texts[index]);
        } catch (Exception ignored) { /* einfache Werte */ }
        return o;
    }

    /** Hörzeit des angetippten Worts (oder des nächsten zugeordneten danach), -1 wenn noch unbekannt. */
    static long timeAt(int sectionIndex, int offset) {
        BookText t = text;
        Store s = store;
        if (t == null || s == null || sectionIndex < 0 || sectionIndex >= t.titles.length) return -1;
        int lo = t.sectionFirst[sectionIndex], hi = t.sectionFirst[sectionIndex + 1];
        int word = lo;
        while (word < hi && t.end[word] <= offset) word++;
        if (word >= hi) word = hi - 1;
        return word < lo ? -1 : s.timeOf(word, 40);
    }

    // ---------- Modelle ----------

    static void useModel(Context c, String name) {
        Whisper.Model m = Whisper.model(name);
        if (m == null) return;
        Whisper.choose(c, name);
        Whisper.abort();
    }

    static void downloadModel(Context c, String name, Runnable done) {
        Whisper.Model m = Whisper.model(name);
        if (m == null || downloading != null) return;
        downloading = name;
        downloadPercent = 0;
        Context ctx = c.getApplicationContext();
        new Thread(() -> {
            String error = null;
            try {
                Whisper.download(ctx, m, p -> downloadPercent = p);
                Whisper.choose(ctx, name);
            } catch (Exception e) { error = e.getMessage(); }
            downloading = null;
            final String failed = error;
            main.post(() -> { if (failed != null) message = failed; done.run(); });
        }, "abw-whisper-model").start();
    }

    static void deleteModel(Context c, String name) {
        Whisper.Model m = Whisper.model(name);
        if (m != null) new Thread(() -> Whisper.delete(c.getApplicationContext(), m)).start();
    }

    // ---------- Gespeicherte Zuordnung je Buch ----------

    /** Welche Stücke erkannt sind und welche Zeit zu welchem Buchwort gehört; als Textdatei, Zeile für Zeile ergänzt. */
    static final class Store {
        private final TreeMap<Long, Integer> byTime = new TreeMap<>();
        private final TreeMap<Integer, Long> byWord = new TreeMap<>();
        private final TreeMap<Long, Boolean> windows = new TreeMap<>();
        private final File file;

        Store(File file, long version, int words) throws Exception {
            this.file = file;
            String head = "v " + version + " " + words;
            boolean fresh = true;
            if (file.isFile()) {
                try (BufferedReader in = new BufferedReader(new FileReader(file))) {
                    String line = in.readLine();
                    if (head.equals(line)) {
                        fresh = false;
                        while ((line = in.readLine()) != null) {
                            String[] f = line.split(" ");
                            try {
                                if (f.length == 3 && "w".equals(f[0])) windows.put(Long.parseLong(f[1]), "1".equals(f[2]));
                                else if (f.length == 3 && "a".equals(f[0])) put(Long.parseLong(f[1]), Integer.parseInt(f[2]), words);
                            } catch (NumberFormatException ignored) { /* abgeschnittene letzte Zeile */ }
                        }
                    }
                }
            }
            if (fresh) {
                File d = file.getParentFile();
                if (d != null && !d.isDirectory() && !d.mkdirs()) throw new IllegalStateException(L.t("Kein Speicherplatz", "No storage space", "Espace de stockage insuffisant"));
                try (Writer out = new FileWriter(file, false)) { out.write(head + "\n"); }
            }
        }

        private void put(long time, int word, int words) {
            if (word < 0 || word >= words) return;
            byTime.put(time, word);
            byWord.putIfAbsent(word, time);
        }

        synchronized void add(long start, boolean found, List<Aligner.Anchor> anchors) throws Exception {
            StringBuilder b = new StringBuilder();
            for (Aligner.Anchor a : anchors) {
                if (byWord.containsKey(a.word)) continue;
                byTime.put(a.time, a.word);
                byWord.put(a.word, a.time);
                b.append("a ").append(a.time).append(' ').append(a.word).append('\n');
            }
            windows.put(start, found);
            b.append("w ").append(start).append(' ').append(found ? 1 : 0).append('\n');
            try (Writer out = new FileWriter(file, true)) { out.write(b.toString()); }
        }

        static long windowStart(long pos) { return Math.max(0, pos) / WINDOW * WINDOW; }

        /** Erkannt und gefunden (true), erkannt und nicht im Buch (false), noch nicht erkannt (null). */
        synchronized Boolean window(long pos) { return windows.get(windowStart(pos)); }

        /** Beginn des ersten noch nicht erkannten Stücks in [pos, until), sonst -1. */
        synchronized long nextMissing(long pos, long until) {
            for (long w = windowStart(pos); w < until; w += WINDOW) if (!windows.containsKey(w)) return w;
            return -1;
        }

        synchronized long coveredUntil(long pos) {
            long w = windowStart(pos);
            while (windows.containsKey(w)) w += WINDOW;
            return w;
        }

        /** Wo das Stück ab start im Buch ungefähr liegen sollte: nach der letzten bekannten Stelle davor. */
        synchronized int expected(long start) {
            Map.Entry<Long, Integer> before = byTime.floorEntry(start);
            if (before != null && start - before.getKey() < 20 * 60_000) return before.getValue() + (int) ((start - before.getKey()) * WORDS_PER_MS);
            Map.Entry<Long, Integer> after = byTime.ceilingEntry(start);
            if (after != null && after.getKey() - start < 20 * 60_000) return Math.max(0, after.getValue() - (int) ((after.getKey() - start) * WORDS_PER_MS));
            return -1;
        }

        synchronized List<Map.Entry<Long, Integer>> around(long from, long to) {
            List<Map.Entry<Long, Integer>> out = new ArrayList<>();
            Map.Entry<Long, Integer> first = byTime.floorEntry(from);
            if (first != null) out.add(first);
            for (Map.Entry<Long, Integer> e : byTime.subMap(from, false, to, true).entrySet()) {
                out.add(e);
                if (out.size() >= 80) break;
            }
            return out;
        }

        /** Zeit des Worts oder des nächsten zugeordneten innerhalb von within Wörtern, sonst -1. */
        synchronized long timeOf(int word, int within) {
            Map.Entry<Integer, Long> e = byWord.ceilingEntry(word);
            return e != null && e.getKey() - word <= within ? e.getValue() : -1;
        }
    }
}
