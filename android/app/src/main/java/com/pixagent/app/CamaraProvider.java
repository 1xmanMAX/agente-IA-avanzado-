package com.pixagent.app;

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
 * Proveedor mínimo para que la app de cámara guarde la foto a resolución completa en la caché de
 * PixAgent (content://com.pixagent.app.camara/foto_….jpg) sin depender de librerías externas.
 */
public class CamaraProvider extends ContentProvider {
    static File archivo(Context ctx, Uri uri) {
        File dir = new File(ctx.getCacheDir(), "camara");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        String nombre = uri.getLastPathSegment();
        if (nombre == null || nombre.contains("/") || nombre.contains("..")) nombre = "foto.jpg";
        return new File(dir, nombre);
    }

    static boolean existe(Context ctx, Uri uri) {
        File f = archivo(ctx, uri);
        return f.exists() && f.length() > 0;
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String modo) throws FileNotFoundException {
        File f = archivo(getContext(), uri);
        int m = modo.contains("w") ? ParcelFileDescriptor.MODE_READ_WRITE | ParcelFileDescriptor.MODE_CREATE
                | ParcelFileDescriptor.MODE_TRUNCATE : ParcelFileDescriptor.MODE_READ_ONLY;
        return ParcelFileDescriptor.open(f, m);
    }

    @Override
    public Cursor query(Uri uri, String[] p, String s, String[] a, String o) {
        File f = archivo(getContext(), uri);
        MatrixCursor c = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
        c.addRow(new Object[]{f.getName(), f.length()});
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return "image/jpeg";
    }

    @Override
    public Uri insert(Uri uri, ContentValues v) {
        return null;
    }

    @Override
    public int delete(Uri uri, String s, String[] a) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues v, String s, String[] a) {
        return 0;
    }
}
