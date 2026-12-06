/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.server.utils;

import com.erudika.para.server.utils.imports.FileBackedRequestWrapper;
import java.util.concurrent.CountDownLatch;
import org.springframework.mock.web.MockHttpServletRequest;

/** Child process used to test recovery after an abrupt process termination. */
public final class StageCrashProcess {

	private StageCrashProcess() { }

	public static void main(String[] args) throws Exception {
		System.setProperty("para.import_staging_dir", args[0]);
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setContent(new byte[]{1, 2, 3});
		try (FileBackedRequestWrapper wrapper = new FileBackedRequestWrapper(request, 3)) {
			System.out.println("PARA_STAGE_READY");
			System.out.flush();
			new CountDownLatch(1).await();
		}
	}
}
