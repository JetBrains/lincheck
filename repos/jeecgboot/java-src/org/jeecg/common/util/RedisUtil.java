package org.jeecg.common.util;

/**
 * HUNT STUB of org.jeecg.common.util.RedisUtil, which is not in the JeecgBoot repository (it ships in a JeecgBoot
 * starter artifact that is not on Maven Central). Only DySmsLimit.canSendSmsToPhone calls it, and no test calls that
 * method: the stub exists so that DySmsLimit.java compiles unmodified.
 */
public class RedisUtil {
	public long incr(String key, long delta) {
		throw new UnsupportedOperationException("hunt stub");
	}

	public boolean expire(String key, long time) {
		throw new UnsupportedOperationException("hunt stub");
	}
}
