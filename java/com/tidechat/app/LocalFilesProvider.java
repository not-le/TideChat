package com.tidechat.app;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/**
 * Minimal file provider so the app can hand app-private files to the camera,
 * the system share sheet and document viewers without any external dependency.
 *
 * URI shape: content://com.tidechat.app.files/files/&lt;relative path&gt;
 *            content://com.tidechat.app.files/cache/&lt;relative path&gt;
 */
public class LocalFilesProvider extends ContentProvider {
    public static final String AUTHORITY = "com.tidechat.app.files";

    public static Uri uriFor(Context c, File f) {
        if (c == null || f == null) return null;
        try {
            String abs = f.getCanonicalPath();
            String filesRoot = c.getFilesDir().getCanonicalPath() + "/";
            String cacheRoot = c.getCacheDir().getCanonicalPath() + "/";
            String rel;
            if (abs.startsWith(filesRoot)) {
                rel = "files/" + abs.substring(filesRoot.length());
            } else if (abs.startsWith(cacheRoot)) {
                rel = "cache/" + abs.substring(cacheRoot.length());
            } else {
                return null;
            }
            return new Uri.Builder()
                    .scheme("content")
                    .authority(AUTHORITY)
                    .appendEncodedPath(rel)
                    .build();
        } catch (IOException e) {
            return null;
        }
    }

    private static File resolve(Context c, Uri uri) {
        if (c == null || uri == null) return null;
        String path = uri.getPath();
        if (path == null) return null;
        while (path.startsWith("/")) path = path.substring(1);
        if (path.isEmpty() || path.contains("..")) return null;
        try {
            File root;
            String rel;
            if (path.startsWith("files/")) {
                root = c.getFilesDir();
                rel = path.substring("files/".length());
            } else if (path.startsWith("cache/")) {
                root = c.getCacheDir();
                rel = path.substring("cache/".length());
            } else {
                return null;
            }
            File target = new File(root, rel);
            String base = root.getCanonicalPath() + "/";
            if (!target.getCanonicalPath().startsWith(base)) return null;
            return target;
        } catch (IOException e) {
            return null;
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolve(getContext(), uri);
        if (f == null) throw new FileNotFoundException(String.valueOf(uri));
        boolean write = mode != null && mode.contains("w");
        if (write) {
            // The camera app has to write its output; only allow that inside the cache dir.
            try {
                String cacheRoot = getContext().getCacheDir().getCanonicalPath() + "/";
                if (!f.getCanonicalPath().startsWith(cacheRoot)) {
                    throw new FileNotFoundException("write not allowed here");
                }
            } catch (IOException e) {
                throw new FileNotFoundException(String.valueOf(uri));
            }
            return ParcelFileDescriptor.open(f,
                    ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_READ_WRITE
                            | ParcelFileDescriptor.MODE_TRUNCATE);
        }
        if (!f.isFile()) throw new FileNotFoundException(String.valueOf(uri));
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f = resolve(getContext(), uri);
        if (f == null) return null;
        String[] cols = projection != null ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
            else row[i] = null;
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public String getType(Uri uri) {
        File f = resolve(getContext(), uri);
        if (f == null) return null;
        return mimeOf(f.getName());
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }

    public static String mimeOf(String name) {
        if (name == null) return "application/octet-stream";
        String n = name.toLowerCase();
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".webp")) return "image/webp";
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (n.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (n.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (n.endsWith(".csv")) return "text/csv";
        if (n.endsWith(".md")) return "text/markdown";
        if (n.endsWith(".txt")) return "text/plain";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".zip")) return "application/zip";
        int dot = name.lastIndexOf('.');
        if (dot > 0 && dot < name.length() - 1) {
            String ext = name.substring(dot + 1).toLowerCase();
            String mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext);
            if (mime != null) return mime;
        }
        return "application/octet-stream";
    }
}