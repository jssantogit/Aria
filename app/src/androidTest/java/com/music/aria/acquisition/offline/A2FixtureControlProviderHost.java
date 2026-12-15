package com.music.aria.acquisition.offline;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;

/** Test-only Binder endpoint; uses no Kotlin runtime in the test APK process. */
public final class A2FixtureControlProviderHost extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        Context app = getContext();
        if (app == null) throw new IllegalStateException("fixture context unavailable");
        switch (method) {
            case "reset":
                return A2FixtureDocumentsProviderHost.reset(app,
                    extras != null && extras.getBoolean("rejectDeletes"),
                    extras == null || extras.getBoolean("renameChangesId", true),
                    extras != null && extras.getBoolean("corruptOnRename"));
            case "stats":
                return A2FixtureDocumentsProviderHost.stats();
            case "grantTree":
                String target = extras == null ? null : extras.getString("targetPackage");
                if (target == null) throw new IllegalArgumentException("targetPackage is required");
                Uri tree = DocumentsContract.buildTreeDocumentUri(A2FixtureDocumentsProviderHost.AUTHORITY, "root");
                Uri root = DocumentsContract.buildDocumentUriUsingTree(tree, "root");
                Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, "root");
                int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION |
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION | Intent.FLAG_GRANT_PREFIX_URI_PERMISSION;
                for (Uri uri : new Uri[] {tree, root, children}) app.grantUriPermission(target, uri, flags);
                Bundle result = new Bundle();
                result.putBoolean("ok", true);
                result.putString("tree", tree.toString());
                result.putString("rootDocument", root.toString());
                result.putString("children", children.toString());
                return result;
            default: return super.call(method, arg, extras);
        }
    }

    @Override public Cursor query(Uri uri, String[] projection, String selection,
                                  String[] selectionArgs, String sortOrder) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String selection, String[] selectionArgs) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String selection,
                                String[] selectionArgs) { return 0; }
}
