package com.music.aria.acquisition.offline;

import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.provider.DocumentsProvider;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runs in the standalone instrumentation APK process, which cannot assume the
 * target app's Kotlin runtime is on its classpath. All state is fixture-private.
 */
public final class A2FixtureDocumentsProviderHost extends DocumentsProvider {
    static final String AUTHORITY = "com.music.aria.fixture.saf";
    private static final String ROOT = "root";
    private static final Object LOCK = new Object();
    private static final Map<String, Doc> DOCS = new LinkedHashMap<>();
    private static boolean rejectDeletes;
    private static boolean renameChangesId = true;
    private static boolean corruptOnRename;
    private static int creates;
    private static int renames;

    private static final class Doc {
        final String id, parent, name, mime;
        final File file;
        Doc(String id, String parent, String name, String mime, File file) {
            this.id = id; this.parent = parent; this.name = name; this.mime = mime; this.file = file;
        }
    }

    @Override public boolean onCreate() { return true; }

    private static File directory(Context context) {
        return new File(context.getFilesDir(), "aria-saf-fixture");
    }

    static Bundle reset(Context context, boolean reject, boolean changeId, boolean corrupt) {
        synchronized (LOCK) {
            File dir = directory(context);
            if (dir.exists()) {
                File[] files = dir.listFiles();
                if (files == null) throw new IllegalStateException("fixture directory unavailable");
                for (File file : files) {
                    if (!file.delete()) throw new IllegalStateException("fixture cleanup failed");
                }
            }
            DOCS.clear();
            rejectDeletes = reject; renameChangesId = changeId; corruptOnRename = corrupt;
            creates = 0; renames = 0;
            Bundle result = new Bundle();
            result.putBoolean("ok", true);
            return result;
        }
    }

    static Bundle stats() {
        synchronized (LOCK) {
            Bundle result = new Bundle();
            result.putInt("creates", creates);
            result.putInt("renames", renames);
            ArrayList<String> names = new ArrayList<>();
            for (Doc doc : DOCS.values()) names.add(doc.name);
            result.putStringArrayList("names", names);
            result.putStringArrayList("ids", new ArrayList<>(DOCS.keySet()));
            return result;
        }
    }

    private static String[] documentColumns(String[] projection) {
        return projection != null ? projection : new String[] {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_FLAGS
        };
    }

    private static void row(MatrixCursor cursor, String[] columns, Map<String, Object> values) {
        Object[] row = new Object[columns.length];
        for (int i = 0; i < columns.length; i++) {
            row[i] = values.containsKey(columns[i]) ? values.get(columns[i]) : 0;
        }
        cursor.addRow(row);
    }

    private static Map<String, Object> docValues(Doc doc) {
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(DocumentsContract.Document.COLUMN_DOCUMENT_ID, doc.id);
        values.put(DocumentsContract.Document.COLUMN_DISPLAY_NAME, doc.name);
        values.put(DocumentsContract.Document.COLUMN_MIME_TYPE, doc.mime);
        values.put(DocumentsContract.Document.COLUMN_FLAGS,
            DocumentsContract.Document.FLAG_SUPPORTS_WRITE |
            DocumentsContract.Document.FLAG_SUPPORTS_DELETE |
            DocumentsContract.Document.FLAG_SUPPORTS_RENAME |
            (DocumentsContract.Document.MIME_TYPE_DIR.equals(doc.mime) ? DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE : 0));
        values.put(DocumentsContract.Document.COLUMN_SIZE, doc.file.length());
        return values;
    }

    @Override public Cursor queryRoots(String[] projection) {
        String[] columns = projection != null ? projection : new String[] {
            DocumentsContract.Root.COLUMN_ROOT_ID, DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_TITLE, DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_MIME_TYPES
        };
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(DocumentsContract.Root.COLUMN_ROOT_ID, ROOT);
        values.put(DocumentsContract.Root.COLUMN_FLAGS, DocumentsContract.Root.FLAG_SUPPORTS_CREATE);
        values.put(DocumentsContract.Root.COLUMN_TITLE, "Aria SAF fixture");
        values.put(DocumentsContract.Root.COLUMN_DOCUMENT_ID, ROOT);
        values.put(DocumentsContract.Root.COLUMN_MIME_TYPES, "*/*");
        MatrixCursor cursor = new MatrixCursor(columns);
        row(cursor, columns, values);
        return cursor;
    }

    @Override public Cursor queryDocument(String id, String[] projection) throws FileNotFoundException {
        synchronized (LOCK) {
            String[] columns = documentColumns(projection);
            MatrixCursor cursor = new MatrixCursor(columns);
            if (ROOT.equals(id)) {
                Map<String, Object> values = new LinkedHashMap<>();
                values.put(DocumentsContract.Document.COLUMN_DOCUMENT_ID, ROOT);
                values.put(DocumentsContract.Document.COLUMN_DISPLAY_NAME, "Aria SAF fixture");
                values.put(DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.MIME_TYPE_DIR);
                values.put(DocumentsContract.Document.COLUMN_FLAGS, DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE);
                row(cursor, columns, values);
            } else {
                Doc doc = requireDoc(id);
                row(cursor, columns, docValues(doc));
            }
            return cursor;
        }
    }

    @Override public Cursor queryChildDocuments(String parent, String[] projection, String sortOrder)
            throws FileNotFoundException {
        synchronized (LOCK) {
            requireDirectory(parent);
            String[] columns = documentColumns(projection);
            MatrixCursor cursor = new MatrixCursor(columns);
            for (Doc doc : DOCS.values()) if (parent.equals(doc.parent)) row(cursor, columns, docValues(doc));
            return cursor;
        }
    }

    @Override public String createDocument(String parent, String mime, String name)
            throws FileNotFoundException {
        synchronized (LOCK) {
            requireDirectory(parent);
            String id = "temp-" + (creates + 1);
            File dir = directory(getContext());
            if (!dir.isDirectory() && !dir.mkdirs()) throw new FileNotFoundException("fixture directory unavailable");
            File file = new File(dir, "aria-saf-" + id + ".bin");
            try {
                if (!file.createNewFile()) throw new FileNotFoundException("fixture file collision");
            } catch (IOException e) {
                throw fileError(e);
            }
            creates++;
            DOCS.put(id, new Doc(id, parent, name, mime, file));
            return id;
        }
    }

    @Override public String renameDocument(String id, String name) throws FileNotFoundException {
        synchronized (LOCK) {
            Doc old = requireDoc(id);
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(old.mime)) throw new FileNotFoundException("fixture directory rename unsupported");
            String replacement = renameChangesId ? "renamed-" + (renames + 1) : id;
            if (corruptOnRename) {
                try (FileOutputStream out = new FileOutputStream(old.file, true)) {
                    out.write(0x5a);
                } catch (IOException e) { throw fileError(e); }
            }
            renames++;
            DOCS.remove(id);
            DOCS.put(replacement, new Doc(replacement, old.parent, name, old.mime, old.file));
            return replacement;
        }
    }

    @Override public void deleteDocument(String id) throws FileNotFoundException {
        synchronized (LOCK) {
            if (rejectDeletes) throw new FileNotFoundException("fixture deliberately refuses delete");
            Doc doc = requireDoc(id);
            for (Doc child : DOCS.values()) if (id.equals(child.parent)) throw new FileNotFoundException("nonempty directory");
            if (!doc.file.delete()) throw new FileNotFoundException("fixture file removal failed");
            DOCS.remove(id);
        }
    }

    @Override public boolean isChildDocument(String parent, String id) {
        synchronized (LOCK) {
            String current = id;
            for (int i = 0; i < 32; i++) {
                Doc doc = DOCS.get(current);
                if (doc == null) return false;
                if (parent.equals(doc.parent)) return true;
                current = doc.parent;
            }
            return false;
        }
    }

    @Override public ParcelFileDescriptor openDocument(String id, String mode, CancellationSignal signal)
            throws FileNotFoundException {
        synchronized (LOCK) {
            if (signal != null) signal.throwIfCanceled();
            Doc doc = requireDoc(id);
            if (DocumentsContract.Document.MIME_TYPE_DIR.equals(doc.mime)) throw new FileNotFoundException("directory");
            int flags = mode.contains("w")
                ? ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_TRUNCATE
                : ParcelFileDescriptor.MODE_READ_ONLY;
            return ParcelFileDescriptor.open(doc.file, flags);
        }
    }

    private static void requireDirectory(String id) throws FileNotFoundException {
        if (!ROOT.equals(id) && !DocumentsContract.Document.MIME_TYPE_DIR.equals(requireDoc(id).mime))
            throw new FileNotFoundException("not a directory");
    }

    private static Doc requireDoc(String id) throws FileNotFoundException {
        Doc doc = DOCS.get(id);
        if (doc == null) throw new FileNotFoundException(id);
        return doc;
    }

    private static FileNotFoundException fileError(IOException cause) {
        FileNotFoundException error = new FileNotFoundException("fixture IO failed");
        error.initCause(cause);
        return error;
    }
}
