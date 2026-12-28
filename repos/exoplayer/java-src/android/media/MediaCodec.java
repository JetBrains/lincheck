package android.media;

/**
 * Test stub: only the nested CryptoInfo, a plain holder of DRM parameters. ExoPlayer's decoder.CryptoInfo creates one in
 * its constructor (CryptoInfo.java:88-91), so every DecoderInputBuffer needs it; the tested samples are not encrypted
 * and never touch its fields. Shadows the classes of the Android API stub jar, whose CryptoInfo constructor throws
 * "Stub!".
 */
public final class MediaCodec {
    private MediaCodec() {}

    public static final class CryptoInfo {
        public int numSubSamples;
        public int[] numBytesOfClearData;
        public int[] numBytesOfEncryptedData;
        public byte[] key;
        public byte[] iv;
        public int mode;

        public CryptoInfo() {}

        public void set(int newNumSubSamples, int[] newNumBytesOfClearData, int[] newNumBytesOfEncryptedData,
                byte[] newKey, byte[] newIV, int newMode) {
            numSubSamples = newNumSubSamples;
            numBytesOfClearData = newNumBytesOfClearData;
            numBytesOfEncryptedData = newNumBytesOfEncryptedData;
            key = newKey;
            iv = newIV;
            mode = newMode;
        }
    }
}
