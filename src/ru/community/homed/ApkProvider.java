package ru.community.homed;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;

/**
 * Мини-провайдер для раздачи скачанного APK установщику Android (без androidx FileProvider).
 * authority: ru.community.homed.apk, uri: content://ru.community.homed.apk/<имя>.apk
 * Файлы лежат в filesDir/updates.
 */
public class ApkProvider extends ContentProvider {
    public static final String AUTHORITY = "ru.community.homed.apk";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws java.io.FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || name.contains("/") || name.contains("..")) throw new java.io.FileNotFoundException("bad name");
        if (getContext() == null) throw new java.io.FileNotFoundException("no context");
        File f = new File(new File(getContext().getFilesDir(), "updates"), name);
        if (!f.exists()) throw new java.io.FileNotFoundException("not found");
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) { return null; }
    @Override public String getType(Uri uri) { return "application/vnd.android.package-archive"; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) { return 0; }
}
