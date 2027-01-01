package org.outrun2.c2c;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal zero-dependency read-only ContentProvider that exposes only app-private
 * outrun2006.log for the in-app Share Log action (no AndroidX FileProvider needed).
 */
public class LogFileProvider extends ContentProvider {
    public static final String AUTHORITY = "org.outrun2.c2c.logprovider";
    public static final String LOG_FILE_NAME = "outrun2006.log";

    public static Uri getLogUri() {
        return Uri.parse("content://" + AUTHORITY + "/" + LOG_FILE_NAME);
    }

    private File resolveLogFile() {
        Context ctx = getContext();
        if (ctx == null) return null;
        File extDir = ctx.getExternalFilesDir(null);
        if (extDir == null) return null;
        File f = new File(extDir, LOG_FILE_NAME);
        return f.isFile() ? f : null;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        return "text/plain";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        File f = resolveLogFile();
        if (f == null) return null;
        String[] cols = (projection != null && projection.length > 0)
                ? projection
                : new String[] { OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE };
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; ++i) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = LOG_FILE_NAME;
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = f.length();
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (uri == null || !LOG_FILE_NAME.equals(uri.getLastPathSegment())) {
            throw new FileNotFoundException("Only " + LOG_FILE_NAME + " is accessible");
        }
        File f = resolveLogFile();
        if (f == null) {
            throw new FileNotFoundException(LOG_FILE_NAME + " not found");
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("Read-only provider");
    }
}
