package com.tidechat.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.provider.MediaStore;
import android.util.Base64;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;

/** Camera capture, gallery import and JPEG downscaling for vision requests. */
public final class ImagePicker {
    /** Longest edge sent to the model. */
    public static final int MAX_EDGE = 1568;
    public static final int JPEG_QUALITY = 82;
    public static final long MAX_BYTES = 2L * 1024 * 1024;

    private ImagePicker() {}

    public static File newCaptureFile(Context c) {
        File dir = new File(c.getCacheDir(), "camera");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return new File(dir, "cap_" + UUID.randomUUID().toString().substring(0, 8) + ".jpg");
    }

    public static Intent cameraIntent(Context c, File out) {
        Uri uri = LocalFilesProvider.uriFor(c, out);
        Intent intent = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        if (uri != null) {
            intent.putExtra(MediaStore.EXTRA_OUTPUT, uri);
            intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION | Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        return intent;
    }

    public static Intent galleryIntent() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{"image/*"});
        return intent;
    }

    /** Copies an image into app storage, rotated upright and downscaled for the API. */
    public static File importImage(Context c, Uri uri) throws IOException {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new IOException("无法读取图片");

        BitmapFactory.Options opts = new BitmapFactory.Options();
        int sample = 1;
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        while (longest / sample > MAX_EDGE * 2) sample *= 2;
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;

        Bitmap bitmap;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            bitmap = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bitmap == null) throw new IOException("无法读取图片");

        int rotation = 0;
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in != null) rotation = rotationOf(new ExifInterface(in));
        } catch (Exception ignored) {}

        int w = bitmap.getWidth();
        int h = bitmap.getHeight();
        float scale = Math.min(1f, (float) MAX_EDGE / Math.max(w, h));
        if (scale < 1f || rotation != 0) {
            Matrix m = new Matrix();
            if (scale < 1f) m.postScale(scale, scale);
            if (rotation != 0) m.postRotate(rotation);
            Bitmap transformed = Bitmap.createBitmap(bitmap, 0, 0, w, h, m, true);
            if (transformed != bitmap) bitmap.recycle();
            bitmap = transformed;
        }
        return writeJpeg(c, bitmap);
    }

    public static File writeJpeg(Context c, Bitmap bitmap) throws IOException {
        File dir = FileShare.internalDir(c, "images");
        File out = new File(dir, "img_" + UUID.randomUUID().toString().substring(0, 8) + ".jpg");
        int quality = JPEG_QUALITY;
        byte[] bytes = compress(bitmap, quality);
        while (bytes.length > MAX_BYTES && quality > 45) {
            quality -= 12;
            bytes = compress(bitmap, quality);
        }
        try (OutputStream stream = new FileOutputStream(out)) {
            stream.write(bytes);
        }
        return out;
    }

    private static byte[] compress(Bitmap bitmap, int quality) {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, buffer);
        return buffer.toByteArray();
    }

    private static int rotationOf(ExifInterface exif) {
        int orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90: return 90;
            case ExifInterface.ORIENTATION_ROTATE_180: return 180;
            case ExifInterface.ORIENTATION_ROTATE_270: return 270;
            default: return 0;
        }
    }

    public static Bitmap loadThumbnail(File file, int maxPx) {
        if (file == null || !file.isFile()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / sample > maxPx * 2) sample *= 2;
        opts.inSampleSize = sample;
        Bitmap full = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        if (full == null) return null;
        int w = full.getWidth();
        int h = full.getHeight();
        float scale = Math.min(1f, (float) maxPx / Math.max(w, h));
        if (scale >= 1f) return full;
        Bitmap scaled = Bitmap.createScaledBitmap(full, Math.max(1, Math.round(w * scale)),
                Math.max(1, Math.round(h * scale)), true);
        if (scaled != full) full.recycle();
        return scaled;
    }

    public static String base64Of(File file) throws IOException {
        byte[] bytes = new byte[(int) file.length()];
        try (InputStream in = new java.io.FileInputStream(file)) {
            int read = 0;
            while (read < bytes.length) {
                int n = in.read(bytes, read, bytes.length - read);
                if (n < 0) break;
                read += n;
            }
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP);
    }

    public static String mediaTypeOf(File file) {
        String name = file == null ? "" : file.getName().toLowerCase();
        if (name.endsWith(".png")) return "image/png";
        if (name.endsWith(".webp")) return "image/webp";
        return "image/jpeg";
    }

    public static String sizeLabel(Context c, File file) {
        if (file == null || !file.isFile()) return "";
        long kb = Math.max(1, file.length() / 1024);
        if (kb < 1024) return kb + " KB";
        return String.format(java.util.Locale.US, "%.1f MB", kb / 1024f);
    }
}