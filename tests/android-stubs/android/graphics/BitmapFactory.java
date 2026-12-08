package android.graphics;
public final class BitmapFactory {
    public static final class Options {
        public boolean inJustDecodeBounds;
        public int outWidth, outHeight, inSampleSize;
        public Bitmap.Config inPreferredConfig;
    }
    public static Bitmap decodeByteArray(byte[] data, int offset, int length, Options opts) {
        throw new UnsupportedOperationException();
    }
}
