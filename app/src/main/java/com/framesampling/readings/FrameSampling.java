package com.framesampling.readings;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.util.Log;

import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class FrameSampling {
    static final long INTERVAL_MS = 5_000L;
    private static final int MAX_FRAME_EDGE = 2560;
    private static final int JPEG_QUALITY = 94;

    interface Progress {
        void update(long completed, long total);
    }

    static final class Video {
        final Uri uri;
        final String name;
        final long durationMs;
        final int width;
        final int height;

        Video(Uri uri, String name, long durationMs, int width, int height) {
            this.uri = uri;
            this.name = name;
            this.durationMs = durationMs;
            this.width = width;
            this.height = height;
        }
    }

    static final class Range {
        final long startMs;
        final long count;

        private Range(long startMs, long lastMs) {
            this.startMs = startMs;
            this.count = (lastMs - startMs) / INTERVAL_MS + 1;
        }

        static Range from(String start, String end, long durationMs) {
            long startMs = parseSeconds(start, 0);
            long lastMs = Math.min(parseSeconds(end, durationMs), durationMs - 1);
            if (startMs >= durationMs) {
                throw new IllegalArgumentException("起始秒数必须小于视频时长。");
            }
            if (lastMs < startMs) {
                throw new IllegalArgumentException("结束秒数不能早于起始秒数。");
            }
            return new Range(startMs, lastMs);
        }

        long videoTimeMs(long index) {
            return startMs + index * INTERVAL_MS;
        }

        private static long parseSeconds(String value, long fallbackMs) {
            String text = value.trim().replace(',', '.');
            if (text.isEmpty()) return fallbackMs;
            try {
                long milliseconds = new BigDecimal(text).movePointRight(3)
                        .setScale(0, RoundingMode.HALF_UP).longValueExact();
                if (milliseconds >= 0) return milliseconds;
            } catch (ArithmeticException | NumberFormatException ignored) {
                // The input hint below applies to invalid values and values outside a long.
            }
            throw new IllegalArgumentException("请输入有效的秒数，例如 0 或 12.5。");
        }
    }

    static final class Export {
        final File file;
        final long count;
        final Bitmap preview;

        Export(File file, long count, Bitmap preview) {
            this.file = file;
            this.count = count;
            this.preview = preview;
        }
    }

    private FrameSampling() {}

    static File directory(Context context) {
        return new File(context.getCacheDir(), "frame-archives");
    }

    static Video inspect(Context context, Uri uri) throws IOException {
        try (MediaMetadataRetriever video = new MediaMetadataRetriever()) {
            video.setDataSource(context, uri);
            if (!"yes".equals(video.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))) {
                throw new IOException("Source has no video track");
            }
            long duration = metadataNumber(video, MediaMetadataRetriever.METADATA_KEY_DURATION);
            long width = metadataNumber(video, MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH);
            long height = metadataNumber(video, MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT);
            if (duration <= 0 || duration > Long.MAX_VALUE / 1000 || width <= 0 || height <= 0
                    || width > Integer.MAX_VALUE || height > Integer.MAX_VALUE) {
                throw new IOException("Video length or dimensions are invalid");
            }
            return new Video(uri, displayName(context, uri), duration, (int) width, (int) height);
        }
    }

    static Export extract(Context context, Video source, Range range, AtomicBoolean cancelled,
                          Progress progress) throws IOException {
        File directory = directory(context);
        if (!directory.isDirectory() && !directory.mkdirs()) {
            throw new IOException("Unable to create archive directory");
        }
        String date = new SimpleDateFormat("yyyyMMdd_HHmmss_", Locale.US).format(new Date());
        File pending = File.createTempFile("frames_" + date, ".part", directory);
        File complete = new File(directory, pending.getName().replace(".part", ".zip"));
        Bitmap preview = null;
        boolean succeeded = false;
        try {
            try (MediaMetadataRetriever decoder = new MediaMetadataRetriever();
                 ZipOutputStream zip = new ZipOutputStream(new BufferedOutputStream(
                         new FileOutputStream(pending)))) {
                decoder.setDataSource(context, source.uri);
                zip.setLevel(Deflater.NO_COMPRESSION);
                writeIndex(zip, range, cancelled);

                float scale = Math.min(1f, MAX_FRAME_EDGE / (float) Math.max(source.width, source.height));
                int width = Math.max(1, Math.round(source.width * scale));
                int height = Math.max(1, Math.round(source.height * scale));
                for (long index = 0; index < range.count; index++) {
                    checkCancelled(cancelled);
                    long videoTime = range.videoTimeMs(index);
                    Bitmap frame = decoder.getScaledFrameAtTime(videoTime * 1000,
                            MediaMetadataRetriever.OPTION_CLOSEST, width, height);
                    if (frame == null) {
                        throw new FrameException(videoTime);
                    }
                    Bitmap labeled = null;
                    try {
                        labeled = label(frame, videoTime, index * INTERVAL_MS, range.startMs != 0);
                        zip.putNextEntry(new ZipEntry(frameName(index, videoTime)));
                        if (!labeled.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, zip)) {
                            throw new IOException("JPEG encoding failed");
                        }
                        zip.closeEntry();
                        if (index == 0) preview = previewOf(labeled);
                    } finally {
                        if (labeled != null) labeled.recycle();
                        frame.recycle();
                    }
                    progress.update(index + 1, range.count);
                }
            }
            checkCancelled(cancelled);
            if (!pending.renameTo(complete)) throw new IOException("Could not finalize ZIP archive");
            succeeded = true;
            return new Export(complete, range.count, preview);
        } finally {
            if (!succeeded) {
                pending.delete();
                if (preview != null) preview.recycle();
            }
        }
    }

    static final class FrameException extends IOException {
        final long videoTimeMs;

        FrameException(long videoTimeMs) {
            super("Cannot decode frame at " + timecode(videoTimeMs));
            this.videoTimeMs = videoTimeMs;
        }
    }

    static void saveZip(ContentResolver resolver, File archive, Uri target) throws IOException {
        try (InputStream input = new FileInputStream(archive);
             OutputStream output = resolver.openOutputStream(target, "wt")) {
            if (output == null) throw new IOException("No output stream for ZIP");
            copy(input, output);
        }
    }

    static void savePhotos(ContentResolver resolver, Export export, Progress progress) throws IOException {
        List<Uri> images = new ArrayList<>();
        boolean succeeded = false;
        Uri collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY);
        String folder = export.file.getName().replace(".zip", "");
        try (ZipFile zip = new ZipFile(export.file)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!entry.getName().endsWith(".jpg")) continue;
                checkInterrupted();
                ContentValues image = new ContentValues();
                image.put(MediaStore.Images.Media.DISPLAY_NAME, entry.getName());
                image.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
                image.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/示数取帧/" + folder);
                image.put(MediaStore.Images.Media.IS_PENDING, 1);
                Uri uri = resolver.insert(collection, image);
                if (uri == null) throw new IOException("Photo library could not create an image");
                images.add(uri);
                try (InputStream input = zip.getInputStream(entry);
                     OutputStream output = resolver.openOutputStream(uri, "w")) {
                    if (output == null) throw new IOException("No output stream for JPEG");
                    copy(input, output);
                }
                progress.update(images.size(), export.count);
            }
            if (images.size() != export.count) throw new IOException("Incomplete ZIP archive");
            ContentValues ready = new ContentValues();
            ready.put(MediaStore.Images.Media.IS_PENDING, 0);
            for (Uri image : images) {
                checkInterrupted();
                if (resolver.update(image, ready, null, null) != 1) {
                    throw new IOException("Photo library could not publish an image");
                }
            }
            succeeded = true;
        } finally {
            if (!succeeded) {
                for (Uri image : images) {
                    try {
                        resolver.delete(image, null, null);
                    } catch (RuntimeException cleanupError) {
                        Log.w("FrameSampling", "Could not remove partial photo", cleanupError);
                    }
                }
            }
        }
    }

    static String timecode(long milliseconds) {
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", milliseconds / 3_600_000,
                milliseconds / 60_000 % 60, milliseconds / 1000 % 60, milliseconds % 1000);
    }

    private static long metadataNumber(MediaMetadataRetriever video, int key) {
        String value = video.extractMetadata(key);
        return value == null ? 0 : Long.parseLong(value);
    }

    private static String displayName(Context context, Uri uri) {
        if (ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())) {
            try (Cursor row = context.getContentResolver().query(
                    uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (row != null && row.moveToFirst() && row.getString(0) != null) return row.getString(0);
            } catch (RuntimeException ignored) {
                // Some providers expose the stream without display metadata.
            }
        }
        String name = uri.getLastPathSegment();
        return name == null ? "视频" : name;
    }

    private static void writeIndex(ZipOutputStream zip, Range range, AtomicBoolean cancelled)
            throws IOException {
        zip.putNextEntry(new ZipEntry("timestamps.csv"));
        BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(zip, StandardCharsets.UTF_8));
        writer.write("image,elapsed_seconds,video_seconds,video_timecode\r\n");
        for (long index = 0; index < range.count; index++) {
            checkCancelled(cancelled);
            long videoTime = range.videoTimeMs(index);
            writer.write(frameName(index, videoTime) + "," + seconds(index * INTERVAL_MS)
                    + "," + seconds(videoTime) + "," + timecode(videoTime) + "\r\n");
        }
        writer.flush();
        zip.closeEntry();
    }

    private static String seconds(long milliseconds) {
        return BigDecimal.valueOf(milliseconds, 3).toPlainString();
    }

    private static String frameName(long index, long videoTime) {
        return String.format(Locale.US, "frame_%06d_%s.jpg", index + 1, timecode(videoTime).replace(':', '-'));
    }

    private static Bitmap label(Bitmap frame, long videoTime, long elapsed, boolean showElapsed) {
        int width = frame.getWidth();
        int height = frame.getHeight();
        float padding = Math.max(1, width / 55f);
        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        text.setColor(Color.WHITE);
        text.setTextSize(Math.max(2, Math.min(72, width / 28f)));
        String caption = "视频 " + timecode(videoTime);
        if (showElapsed) caption = "取样 " + timecode(elapsed) + "   ·   " + caption;
        float available = Math.max(1, width - 2 * padding);
        float measured = text.measureText(caption);
        if (measured > available) text.setTextSize(text.getTextSize() * available / measured);
        Paint.FontMetrics metrics = text.getFontMetrics();
        int strip = (int) Math.ceil(metrics.descent - metrics.ascent + 2 * padding);
        Bitmap labeled = Bitmap.createBitmap(width, height + strip, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(labeled);
        canvas.drawColor(0xFF142925);
        canvas.drawBitmap(frame, 0f, 0f, null);
        canvas.drawText(caption, padding, height + padding - metrics.ascent, text);
        return labeled;
    }

    private static Bitmap previewOf(Bitmap frame) {
        float scale = Math.min(1f, 760f / Math.max(frame.getWidth(), frame.getHeight()));
        if (scale == 1f) return frame.copy(Bitmap.Config.ARGB_8888, false);
        return Bitmap.createScaledBitmap(frame, Math.max(1, Math.round(frame.getWidth() * scale)),
                Math.max(1, Math.round(frame.getHeight() * scale)), true);
    }

    private static void checkCancelled(AtomicBoolean cancelled) {
        if (cancelled.get()) throw new CancellationException();
        checkInterrupted();
    }

    private static void checkInterrupted() {
        if (Thread.currentThread().isInterrupted()) throw new CancellationException();
    }

    private static void copy(InputStream input, OutputStream output) throws IOException {
        byte[] buffer = new byte[128 * 1024];
        int read;
        while ((read = input.read(buffer)) != -1) {
            checkInterrupted();
            output.write(buffer, 0, read);
        }
    }
}
