package com.tidechat.app;

import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Saving, opening and sharing generated files. */
public final class FileShare {
    private FileShare() {}

    public static File internalDir(Context c, String sub) {
        File dir = new File(c.getFilesDir(), sub);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    public static File externalDir(Context c) {
        File base = c.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
        if (base == null) base = new File(c.getFilesDir(), "exports");
        //noinspection ResultOfMethodCallIgnored
        base.mkdirs();
        return base;
    }

    /** Writes bytes into the app's own directory and returns the file. */
    public static File saveInternal(Context c, String name, byte[] data, String sub) throws IOException {
        File f = new File(internalDir(c, sub), safeName(name));
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(data);
        }
        return f;
    }

    /**
     * Saves into the public Downloads folder when possible (Android 10+),
     * otherwise into the app's external Documents folder.
     * Returns a human readable location ("下载/DeepSeek/xxx.docx") or null on failure.
     */
    public static String saveDownloads(Context c, String name, String mime, byte[] data) {
        String safe = safeName(name);
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                ContentValues v = new ContentValues();
                v.put(MediaStore.MediaColumns.DISPLAY_NAME, safe);
                v.put(MediaStore.MediaColumns.MIME_TYPE, mime);
                v.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/DeepSeek");
                Uri uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
                if (uri != null) {
                    try (OutputStream out = c.getContentResolver().openOutputStream(uri)) {
                        if (out == null) return null;
                        out.write(data);
                    }
                    return "下载/DeepSeek/" + safe;
                }
            } catch (Exception ignored) {
                // fall through to the app folder
            }
        }
        try {
            File f = new File(externalDir(c), safe);
            try (OutputStream out = new FileOutputStream(f)) {
                out.write(data);
            }
            return "Android/data/" + c.getPackageName() + "/files/Documents/" + safe;
        } catch (Exception e) {
            return null;
        }
    }

    public static Uri contentUri(Context c, File f) {
        return LocalFilesProvider.uriFor(c, f);
    }

    public static void shareFile(Context c, File f, String mime, String title) {
        Uri uri = contentUri(c, f);
        if (uri == null) {
            Ui.toast(c, "无法共享这个文件");
            return;
        }
        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(mime == null || mime.isEmpty() ? LocalFilesProvider.mimeOf(f.getName()) : mime);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            c.startActivity(Intent.createChooser(send, title == null ? "分享文件" : title));
        } catch (Exception e) {
            Ui.toast(c, "没有可用的分享应用");
        }
    }

    public static void viewFile(Context c, File f, String mime) {
        Uri uri = contentUri(c, f);
        if (uri == null) return;
        Intent view = new Intent(Intent.ACTION_VIEW);
        view.setDataAndType(uri, mime == null || mime.isEmpty() ? LocalFilesProvider.mimeOf(f.getName()) : mime);
        view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(Intent.createChooser(view, "打开文件"));
        } catch (Exception e) {
            Ui.toast(c, "没有可以打开该文件的应用");
        }
    }

    public static String timestampName(String prefix, String ext) {
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        return prefix + "-" + stamp + "." + ext;
    }

    public static String safeName(String name) {
        if (name == null || name.trim().isEmpty()) name = "文件";
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (cleaned.isEmpty()) cleaned = "文件";
        if (cleaned.length() > 80) {
            int dot = cleaned.lastIndexOf('.');
            String ext = dot > 0 ? cleaned.substring(dot) : "";
            cleaned = cleaned.substring(0, Math.min(70, cleaned.length())) + ext;
        }
        return cleaned;
    }
}