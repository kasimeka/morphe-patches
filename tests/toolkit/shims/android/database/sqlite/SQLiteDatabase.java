package android.database.sqlite;

import android.database.Cursor;
import java.io.Closeable;

public class SQLiteDatabase implements Closeable {
    public static final int OPEN_READWRITE = 0x00000000;
    public static final int OPEN_READONLY = 0x00000001;
    public static final int ENABLE_WRITE_AHEAD_LOGGING = 0x20000000;

    public static SQLiteDatabase openDatabase(String path, Object factory, int flags) {
        return new SQLiteDatabase();
    }

    public String getPath() {
        return "";
    }

    public Cursor rawQuery(String sql, String[] selectionArgs) {
        return null;
    }

    @Override
    public void close() {}
}
