package com.medusa.aistudio;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;

import java.io.File;
import java.io.FileNotFoundException;
import java.util.List;

/**
 * Hands the install files of Tailscale or Gboard, and nothing else, to Medusa's copy in the private space.
 * Not open to other apps: a file can only be read through a one-time grant that Medusa gives.
 */
public class ApkProvider extends ContentProvider {
    static final String AUTHORITY = "com.medusa.aistudio.apk";

    static Uri uri(String pkg, int index) {
        return Uri.parse("content://" + AUTHORITY + "/" + pkg + "/" + index);
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (!"r".equals(mode)) throw new FileNotFoundException("read only");
        List<String> parts = uri.getPathSegments();
        if (parts.size() != 2) throw new FileNotFoundException("no such file");
        List<File> files = Space.appFiles(getContext(), parts.get(0));   // empty unless it is an allowed app
        int index;
        try {
            index = Integer.parseInt(parts.get(1));
        } catch (Exception e) {
            throw new FileNotFoundException("no such file");
        }
        if (index < 0 || index >= files.size()) throw new FileNotFoundException("no such file");
        return ParcelFileDescriptor.open(files.get(index), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] args) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) {
        return 0;
    }
}
