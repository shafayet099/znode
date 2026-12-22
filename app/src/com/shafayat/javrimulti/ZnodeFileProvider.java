package com.shafayat.javrimulti;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Environment;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.Locale;

/**
 * Minimal FileProvider replacement (no AndroidX in this pure-Java
 * build): serves files under the app's external Downloads/znode dir
 * (API 28 download fallback) to viewers/installer/share targets via
 * content:// URIs with per-intent grants. Exported=false.
 */
public class ZnodeFileProvider extends ContentProvider {
    public static final String AUTHORITY = "com.shafayat.javrimulti.files";

    public static Uri uriFor(Context ctx, File file) {
        return new Uri.Builder()
            .scheme("content")
            .authority(AUTHORITY)
            .appendPath(file.getName())
            .build();
    }

    private File fileFor(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null || getContext() == null) return null;
        name = Downloads.sanitizeName(name);
        File base = getContext().getExternalFilesDir(
            Environment.DIRECTORY_DOWNLOADS);
        if (base == null) return null;
        File dir = new File(base, "znode");
        File f = new File(dir, name);
        try {
            // Path traversal guard: must stay inside the downloads dir.
            if (!f.getCanonicalPath()
                    .startsWith(dir.getCanonicalPath() + File.separator)) {
                return null;
            }
        } catch (Exception e) {
            return null;
        }
        return f;
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        File f = fileFor(uri);
        if (f == null || !f.exists()) throw new FileNotFoundException();
        // v30: read-only provider. A granted viewer/installer must
        // never truncate the downloaded file through this URI.
        if (mode != null && (mode.contains("w") || mode.contains("+"))) {
            throw new FileNotFoundException("read-only");
        }
        return ParcelFileDescriptor.open(
            f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) return "application/octet-stream";
        int dot = name.lastIndexOf('.');
        if (dot > 0) {
            String ext = name.substring(dot + 1).toLowerCase(Locale.ROOT);
            if ("apk".equals(ext)) {
                return "application/vnd.android.package-archive";
            }
            String mime = MimeTypeMap.getSingleton()
                .getMimeTypeFromExtension(ext);
            if (mime != null) return mime;
        }
        return "application/octet-stream";
    }

    @Override public Cursor query(Uri uri, String[] projection,
                                  String selection, String[] selectionArgs,
                                  String sortOrder) {
        File f = fileFor(uri);
        MatrixCursor c = new MatrixCursor(new String[]{
            OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        if (f != null && f.exists()) {
            c.addRow(new Object[]{f.getName(), f.length()});
        }
        return c;
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException();
    }

    @Override public int delete(Uri uri, String selection,
                                String[] selectionArgs) {
        File f = fileFor(uri);
        return f != null && f.delete() ? 1 : 0;
    }

    @Override public int update(Uri uri, ContentValues values,
                                String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException();
    }
}
