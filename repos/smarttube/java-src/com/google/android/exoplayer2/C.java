package com.google.android.exoplayer2;

import androidx.annotation.IntDef;
import java.lang.annotation.Documented;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * HUNT STUB of exoplayer-amzn-2.10.6/library/core/src/main/java/com/google/android/exoplayer2/C.java: only the members the
 * copied classes use, with the values of the real file (lines 55, 70, 79, 513-539, 618). The real file pulls in Util,
 * PlayerMessage and android.media; its constants are inlined by javac, so the stub changes no behaviour.
 */
public final class C {
  private C() {}

  public static final long TIME_UNSET = Long.MIN_VALUE + 1;
  public static final int LENGTH_UNSET = -1;
  public static final long MICROS_PER_SECOND = 1000000L;

  @Documented
  @Retention(RetentionPolicy.SOURCE)
  @IntDef(
      flag = true,
      value = {
        BUFFER_FLAG_KEY_FRAME,
        BUFFER_FLAG_END_OF_STREAM,
        BUFFER_FLAG_LAST_SAMPLE,
        BUFFER_FLAG_ENCRYPTED,
        BUFFER_FLAG_DECODE_ONLY
      })
  public @interface BufferFlags {}
  /** android.media.MediaCodec.BUFFER_FLAG_KEY_FRAME */
  public static final int BUFFER_FLAG_KEY_FRAME = 1;
  /** android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM */
  public static final int BUFFER_FLAG_END_OF_STREAM = 4;
  public static final int BUFFER_FLAG_LAST_SAMPLE = 1 << 29; // 0x20000000
  public static final int BUFFER_FLAG_ENCRYPTED = 1 << 30; // 0x40000000
  public static final int BUFFER_FLAG_DECODE_ONLY = 1 << 31; // 0x80000000

  public static final int RESULT_END_OF_INPUT = -1;
}
