package top.niunaijun.blackbox.installer;

import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Parallel chunked downloader: up to 32 worker threads across all active
 * files, range chunks with a persisted bitmap for resume, sha256 check.
 */
public final class DownloadEngine {
    private static final String TAG = "InstallerDl";
    private static final int THREADS = 32;
    private static final long CHUNK = 2L * 1024 * 1024;
    private final ExecutorService pool = Executors.newFixedThreadPool(THREADS);

    public interface Listener {
        void onProgress(long done, long total);
        void onDone(File file);
        void onError(String error);
    }

    public void download(String url, File dest, String sha256, Listener listener) {
        pool.execute(() -> {
            try {
                File file = downloadBlocking(url, dest, sha256, listener);
                listener.onDone(file);
            } catch (Exception e) {
                Log.w(TAG, "dbg download failed err=" + e.getClass().getSimpleName()
                        + " msg=" + e.getMessage());
                listener.onError(String.valueOf(e.getMessage()));
            }
        });
    }

    private File downloadBlocking(String url, File dest, String sha256, Listener listener)
            throws Exception {
        dest.getParentFile().mkdirs();
        if (dest.exists() && sha256 != null && sha256.equals(sha256(dest))) {
            listener.onProgress(dest.length(), dest.length());
            return dest;
        }
        long total = probeSize(url);
        File part = new File(dest.getParentFile(), dest.getName() + ".part");
        File bitmapFile = new File(dest.getParentFile(), dest.getName() + ".chunks");
        if (total <= 0) {
            downloadSingle(url, part, listener);
        } else {
            downloadChunked(url, part, bitmapFile, total, listener);
        }
        if (sha256 != null && !sha256.isEmpty()) {
            String actual = sha256(part);
            if (!sha256.equalsIgnoreCase(actual)) {
                throw new IllegalStateException("sha256 mismatch");
            }
        }
        if (dest.exists()) dest.delete();
        if (!part.renameTo(dest)) throw new IllegalStateException("rename failed");
        bitmapFile.delete();
        Log.d(TAG, "dbg download done file=" + dest.getName() + " bytes=" + dest.length());
        return dest;
    }

    private long probeSize(String url) {
        HttpURLConnection conn = null;
        try {
            conn = open(url);
            conn.setRequestProperty("Range", "bytes=0-0");
            int code = conn.getResponseCode();
            if (code == 206) {
                String range = conn.getHeaderField("Content-Range");
                if (range != null && range.contains("/")) {
                    return Long.parseLong(range.substring(range.lastIndexOf('/') + 1).trim());
                }
            }
            return conn.getContentLengthLong();
        } catch (Exception e) {
            return -1;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private void downloadChunked(String url, File part, File bitmapFile, long total,
                                 Listener listener) throws Exception {
        int chunks = (int) ((total + CHUNK - 1) / CHUNK);
        boolean[] done = new boolean[chunks];
        if (part.exists() && part.length() == total && bitmapFile.exists()) {
            try (FileInputStream in = new FileInputStream(bitmapFile)) {
                byte[] raw = in.readAllBytes();
                for (int i = 0; i < Math.min(chunks, raw.length); i++) done[i] = raw[i] == 1;
            }
        } else {
            try (RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
                raf.setLength(total);
            }
        }
        AtomicLong finished = new AtomicLong();
        for (int i = 0; i < chunks; i++) if (done[i]) finished.addAndGet(chunkSize(i, total));
        listener.onProgress(finished.get(), total);
        List<Future<?>> futures = new ArrayList<>();
        Object bitmapLock = new Object();
        for (int i = 0; i < chunks; i++) {
            if (done[i]) continue;
            final int index = i;
            futures.add(pool.submit(() -> {
                long start = index * CHUNK;
                long end = Math.min(total, start + CHUNK) - 1;
                downloadRange(url, part, start, end);
                synchronized (bitmapLock) {
                    done[index] = true;
                    saveBitmap(bitmapFile, done);
                }
                listener.onProgress(finished.addAndGet(end - start + 1), total);
                return null;
            }));
        }
        for (Future<?> f : futures) f.get();
        Log.d(TAG, "dbg download chunked complete chunks=" + chunks + " total=" + total);
    }

    private long chunkSize(int index, long total) {
        long start = index * CHUNK;
        return Math.min(total, start + CHUNK) - start;
    }

    private void saveBitmap(File bitmapFile, boolean[] done) {
        try (FileOutputStream out = new FileOutputStream(bitmapFile)) {
            byte[] raw = new byte[done.length];
            for (int i = 0; i < done.length; i++) raw[i] = (byte) (done[i] ? 1 : 0);
            out.write(raw);
        } catch (Exception ignored) {
        }
    }

    private void downloadRange(String url, File part, long start, long end) throws Exception {
        Exception last = null;
        for (int attempt = 1; attempt <= 3; attempt++) {
            HttpURLConnection conn = null;
            try {
                conn = open(url);
                conn.setRequestProperty("Range", "bytes=" + start + "-" + end);
                int code = conn.getResponseCode();
                if (code != 206 && code != 200) throw new IllegalStateException("http " + code);
                try (InputStream in = conn.getInputStream();
                     RandomAccessFile raf = new RandomAccessFile(part, "rw")) {
                    raf.seek(start);
                    byte[] buffer = new byte[64 * 1024];
                    long remaining = end - start + 1;
                    int len;
                    while (remaining > 0 && (len = in.read(buffer, 0,
                            (int) Math.min(buffer.length, remaining))) != -1) {
                        raf.write(buffer, 0, len);
                        remaining -= len;
                    }
                    if (remaining > 0) throw new IllegalStateException("short read");
                }
                return;
            } catch (Exception e) {
                last = e;
                Thread.sleep(500L * attempt);
            } finally {
                if (conn != null) conn.disconnect();
            }
        }
        throw last;
    }

    private void downloadSingle(String url, File part, Listener listener) throws Exception {
        HttpURLConnection conn = open(url);
        long total = conn.getContentLengthLong();
        long done = 0;
        try (InputStream in = conn.getInputStream();
             FileOutputStream out = new FileOutputStream(part)) {
            byte[] buffer = new byte[64 * 1024];
            int len;
            while ((len = in.read(buffer)) != -1) {
                out.write(buffer, 0, len);
                done += len;
                listener.onProgress(done, total);
            }
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection open(String url) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "VGB-Installer/1.0");
        return conn;
    }

    public static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int len;
            while ((len = in.read(buffer)) != -1) digest.update(buffer, 0, len);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : digest.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }
}
