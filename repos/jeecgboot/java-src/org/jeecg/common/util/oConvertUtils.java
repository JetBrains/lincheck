package org.jeecg.common.util;

import org.apache.commons.io.IOUtils;

import java.io.IOException;
import java.io.InputStream;

/**
 * HUNT STUB of jeecg-boot-base-core's org.jeecg.common.util.oConvertUtils (1259 lines, with a dependency chain into
 * MyBatis-Plus and the servlet API). Only the two methods the tested classes call are kept:
 * readStatic (ProvinceCityArea.initAreaList) and isEmpty (DySmsLimit.canSendSmsToPhone, not called by the tests).
 * Both bodies are copied from oConvertUtils.java at 909c8043 (lines 936-946 and 39-53); the Lombok logger is replaced
 * by a plain SLF4J field and CommonConstant.STRING_NULL by its value "null".
 */
public class oConvertUtils {
	private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(oConvertUtils.class);

	public static boolean isEmpty(Object object) {
		if (object == null) {
			return (true);
		}
		if ("".equals(object)) {
			return (true);
		}
		if ("null".equals(object)) {
			return (true);
		}
		if ("null".equals(object)) {
			return (true);
		}
		return (false);
	}

	public static String readStatic(String url) {
		String json = "";
		try {
			//换个写法，解决springboot读取jar包中文件的问题
			InputStream stream = oConvertUtils.class.getClassLoader().getResourceAsStream(url.replace("classpath:", ""));
			json = IOUtils.toString(stream,"UTF-8");
		} catch (IOException e) {
			log.error(e.getMessage(),e);
		}
		return json;
	}
}
