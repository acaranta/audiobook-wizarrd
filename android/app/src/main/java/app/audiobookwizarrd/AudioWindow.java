package app.audiobookwizarrd;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.Map;

/** Ein Stück einer Hördatei als 16-kHz-Mono-Audio für die Spracherkennung, mit den Decodern des Geräts (ohne ffmpeg). */
final class AudioWindow {
    static final int RATE = 16000;

    interface Cancel { boolean cancelled(); }

    private AudioWindow() {}

    // Die zuletzt gelesene Datei bleibt offen: bei m4b über das Netz käme sonst je Stück der ganze Dateikopf neu.
    // Synchronisiert: beim Buchwechsel räumt der alte Mitlese-Thread auf, während der neue schon liest.
    private static MediaExtractor openExtractor;
    private static String openUri;
    private static MediaFormat openFormat;

    static synchronized void release() {
        if (openExtractor != null) openExtractor.release();
        openExtractor = null;
        openUri = null;
        openFormat = null;
    }

    private static MediaExtractor extractor(String uri, String cookie) throws Exception {
        if (openExtractor != null && uri.equals(openUri)) return openExtractor;
        release();
        MediaExtractor ex = new MediaExtractor();
        try {
            if (uri.startsWith("http://") || uri.startsWith("https://")) {
                Map<String, String> headers = cookie == null || cookie.isEmpty() ? Collections.emptyMap() : Collections.singletonMap("Cookie", cookie);
                ex.setDataSource(uri, headers);
            } else {
                ex.setDataSource(uri.startsWith("file://") ? android.net.Uri.parse(uri).getPath() : uri);
            }
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) { ex.selectTrack(i); openFormat = f; break; }
            }
            if (openFormat == null) throw new IllegalStateException(L.t("Keine Tonspur", "No audio track", "Aucune piste audio"));
        } catch (Exception e) {
            ex.release();
            openFormat = null;
            throw e;
        }
        openExtractor = ex;
        openUri = uri;
        return ex;
    }

    /** [fromMs, toMs) der Datei unter uri (Dateipfad oder Stream-Adresse, dann mit Cookie). */
    static synchronized float[] decode(String uri, String cookie, long fromMs, long toMs, Cancel cancel) throws Exception {
        MediaExtractor ex = extractor(uri, cookie);
        MediaFormat format = openFormat;
        MediaCodec codec = null;
        boolean ok = false;
        try {
            long fromUs = fromMs * 1000, toUs = toMs * 1000;
            ex.seekTo(fromUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            codec.configure(format, null, null, 0);
            codec.start();

            Resampler out = new Resampler((int) ((toMs - fromMs) * RATE / 1000) + RATE);
            int rate = format.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? format.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int channels = format.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? format.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            boolean floats = false;
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            while (true) {
                if (cancel.cancelled()) { ok = true; return null; }
                if (!inputDone) {
                    int in = codec.dequeueInputBuffer(10_000);
                    if (in >= 0) {
                        ByteBuffer buf = codec.getInputBuffer(in);
                        int n = buf == null ? -1 : ex.readSampleData(buf, 0);
                        if (n < 0 || ex.getSampleTime() > toUs) {
                            codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(in, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int o = codec.dequeueOutputBuffer(info, 10_000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat f = codec.getOutputFormat();
                    rate = f.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    floats = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT;
                } else if (o >= 0) {
                    ByteBuffer buf = codec.getOutputBuffer(o);
                    if (buf != null && info.size > 0) {
                        buf.position(info.offset).limit(info.offset + info.size);
                        buf.order(ByteOrder.nativeOrder());
                        int frames = info.size / (channels * (floats ? 4 : 2));
                        long t = info.presentationTimeUs;
                        for (int i = 0; i < frames; i++, t = info.presentationTimeUs + (long) i * 1_000_000 / rate) {
                            float sum = 0;
                            for (int ch = 0; ch < channels; ch++) sum += floats ? buf.getFloat() : buf.getShort() / 32768f;
                            if (t >= fromUs && t < toUs) out.add(sum / channels, rate);
                        }
                    }
                    codec.releaseOutputBuffer(o, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0 || info.presentationTimeUs > toUs) break;
                }
            }
            ok = true;
            return out.samples();
        } finally {
            if (codec != null) { try { codec.stop(); } catch (Exception ignored) { } codec.release(); }
            if (!ok) release();  // nach einem Fehler (z. B. Stream abgebrochen) beim nächsten Mal neu öffnen
        }
    }

    /** Linear auf 16 kHz umrechnen; für die Spracherkennung genügt das. */
    static final class Resampler {
        private float[] data;
        private int size;
        private double pos;  // nächster Ausgabezeitpunkt in Eingabe-Samples
        private long inputs;
        private float last;

        Resampler(int capacity) { data = new float[Math.max(capacity, 16)]; }

        void add(float sample, int rate) {
            double step = (double) rate / RATE;
            while (pos <= inputs) {
                double frac = 1 - (inputs - pos);
                float v = inputs == 0 ? sample : (float) (last + (sample - last) * Math.max(0, Math.min(1, frac)));
                if (size == data.length) data = java.util.Arrays.copyOf(data, data.length * 2);
                data[size++] = v;
                pos += step;
            }
            last = sample;
            inputs++;
        }

        float[] samples() { return java.util.Arrays.copyOf(data, size); }
    }
}
