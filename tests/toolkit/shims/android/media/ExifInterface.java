package android.media;

public class ExifInterface {
    public static final String TAG_DATETIME_ORIGINAL = "DateTimeOriginal";
    public static final String TAG_DATETIME = "DateTime";
    public static final String TAG_DATETIME_DIGITIZED = "DateTimeDigitized";
    public static final String TAG_OFFSET_TIME_ORIGINAL = "OffsetTimeOriginal";

    public ExifInterface(String filename) {}

    public String getAttribute(String tag) {
        return null;
    }

    public void setAttribute(String tag, String value) {}

    public void saveAttributes() {}
}
