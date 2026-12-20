package universe.constellation.orion.viewer.bookmarks;

import android.database.Cursor;
import android.os.Build;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;
import android.util.Xml;
import org.xmlpull.v1.XmlSerializer;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.Date;

public class BookmarkExporter {

    private final BookmarkAccessor dataBase;

    private final String outputName;

    public BookmarkExporter(BookmarkAccessor dataBase, String outputName) {
        this.dataBase = dataBase;
        this.outputName = outputName;
    }


    public boolean export(long bookId) throws IOException {
        final File requested = new File(outputName).getAbsoluteFile();
        File staged = null;
        try {
            final File destination;
            final ExportTarget initialTarget;
            final ExportTarget stagedTarget;
            final Cursor cursor = dataBase.getExportedBookCursor(bookId);
            if (cursor == null) return false;
            try {
                // Preserve both the empty-result behavior and any previous export.
                if (!cursor.moveToFirst()) return false;

                destination = requested.getCanonicalFile();
                requireWritableDestination(destination);
                initialTarget = Build.VERSION.SDK_INT >= 21 ? Api21.readTarget(destination) : null;
                final File parent = destination.getParentFile();
                if (parent == null) throw new IOException("Invalid bookmark export destination");
                staged = File.createTempFile(".orion-bookmarks-", ".tmp", parent);
                if (Build.VERSION.SDK_INT >= 21 && initialTarget != null) {
                    Api21.preserveAccess(staged, initialTarget);
                }
                stagedTarget = Build.VERSION.SDK_INT >= 21 ? Api21.readTarget(staged) : null;
                if (Build.VERSION.SDK_INT >= 21 && stagedTarget == null) {
                    throw new IOException("Bookmark export staging file is unavailable");
                }
                try (FileWriter writer = new FileWriter(staged)) {
                    writeBookmarks(cursor, writer);
                }
            } finally {
                cursor.close();
            }

            if (!requested.getCanonicalFile().equals(destination)) {
                throw new IOException("Bookmark export destination changed");
            }
            requireWritableDestination(destination);
            if (Build.VERSION.SDK_INT >= 21) {
                final ExportTarget now = Api21.readTarget(destination);
                if (initialTarget == null ? now != null : !initialTarget.sameFileAndAccess(now)) {
                    throw new IOException("Bookmark export destination changed");
                }
                if (!stagedTarget.sameFileAndAccess(Api21.readTarget(staged))) {
                    throw new IOException("Bookmark export staging file changed");
                }
            }
            // Android uses a same-directory rename, not a copy or delete-then-rename fallback.
            if (!staged.renameTo(destination)) {
                throw new IOException("Couldn't replace bookmark export");
            }
            staged = null;
            return true;
        } finally {
            if (staged != null) staged.delete();
        }
    }

    private static void requireWritableDestination(File file) throws IOException {
        if (file.exists() && (!file.isFile() || !file.canWrite())) {
            throw new IOException("Bookmark export destination isn't a writable file");
        }
    }

    private static final class ExportTarget {
        final long device;
        final long inode;
        final int uid;
        final int gid;
        final int mode;

        ExportTarget(long device, long inode, int uid, int gid, int mode) {
            this.device = device;
            this.inode = inode;
            this.uid = uid;
            this.gid = gid;
            this.mode = mode;
        }

        boolean sameFileAndAccess(ExportTarget other) {
            return other != null && device == other.device && inode == other.inode &&
                    uid == other.uid && gid == other.gid && mode == other.mode;
        }
    }

    @androidx.annotation.RequiresApi(21)
    private static final class Api21 {
        static ExportTarget readTarget(File file) throws IOException {
            try {
                final StructStat state = Os.lstat(file.getPath());
                if (!OsConstants.S_ISREG(state.st_mode)) {
                    throw new IOException("Bookmark export destination isn't a regular file");
                }
                return new ExportTarget(state.st_dev, state.st_ino, state.st_uid, state.st_gid,
                        state.st_mode & 07777);
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.ENOENT) return null;
                throw new IOException("Couldn't inspect bookmark export destination", e);
            }
        }

        static void preserveAccess(File stage, ExportTarget previous) throws IOException {
            final ExportTarget fresh = readTarget(stage);
            if (fresh == null || fresh.uid != previous.uid || fresh.gid != previous.gid ||
                    (previous.mode & 07000) != 0) {
                throw new IOException("Couldn't preserve bookmark export permissions");
            }
            if (fresh.mode != previous.mode) {
                try {
                    Os.chmod(stage.getPath(), previous.mode);
                } catch (ErrnoException e) {
                    throw new IOException("Couldn't preserve bookmark export permissions", e);
                }
                final ExportTarget updated = readTarget(stage);
                if (!new ExportTarget(fresh.device, fresh.inode, fresh.uid, fresh.gid, previous.mode)
                        .sameFileAndAccess(updated)) {
                    throw new IOException("Couldn't preserve bookmark export permissions");
                }
            }
        }
    }

    private static void writeBookmarks(Cursor c, Writer writer) throws IOException {
        XmlSerializer serializer = Xml.newSerializer();
        serializer.setOutput(writer);
        serializer.setFeature("http://xmlpull.org/v1/doc/features.html#indent-output", true);

        serializer.startDocument("UTF-8", true);
        String nameSpace = "";
        serializer.startTag(nameSpace, "bookmarks");
        serializer.attribute(nameSpace, "version", "1");
        serializer.attribute(nameSpace, "date", SimpleDateFormat.getDateTimeInstance().format(new Date()));

        int bookIdColumn = c.getColumnIndex(BookmarkAccessor.BOOK_ID);
        //hack
        if (bookIdColumn == -1) {
            String [] names = c.getColumnNames();
            for (int i = 0; i < names.length; i++) {
                String name = names[i];
                if (name.endsWith("." + BookmarkAccessor.BOOK_ID)) {
                    bookIdColumn = i;
                    break;
                }
            }
        }
        int bookName = c.getColumnIndex(BookmarkAccessor.BOOK_NAME);
        int bookSize = c.getColumnIndex(BookmarkAccessor.BOOK_FILE_SIZE);
        int bookmarkPage = c.getColumnIndex(BookmarkAccessor.BOOKMARK_PAGE);
        int bookmarkText = c.getColumnIndex(BookmarkAccessor.BOOKMARK_TEXT);

        long lastBookId = -1;
        do {
            long newBookId = c.getLong(bookIdColumn);

            if (newBookId != lastBookId) {
                if (lastBookId != -1) {
                    serializer.endTag(nameSpace, "book");
                }
                lastBookId = newBookId;
                serializer.startTag(nameSpace, "book");
                serializer.attribute(nameSpace, "fileName", c.getString(bookName));
                serializer.attribute(nameSpace, "fileSize", Long.toString(c.getLong(bookSize)));
            }

            serializer.startTag(nameSpace, "bookmark");
            serializer.attribute(nameSpace, "page", Integer.toString(c.getInt(bookmarkPage) + 1));
            serializer.text(c.getString(bookmarkText));
            serializer.endTag(nameSpace, "bookmark");


        } while (c.moveToNext());

        if (lastBookId != -1) {
            serializer.endTag(nameSpace, "book");
        }

        serializer.endTag(nameSpace, "bookmarks");
        serializer.endDocument();
        serializer.flush();
    }

}
