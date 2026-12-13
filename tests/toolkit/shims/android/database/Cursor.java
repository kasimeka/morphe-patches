package android.database;

import java.io.Closeable;

public interface Cursor extends Closeable {
    boolean moveToFirst();
    boolean moveToNext();
    long getLong(int columnIndex);
    int getInt(int columnIndex);
    String getString(int columnIndex);
    @Override
    void close();
}
