/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.server.utils.imports;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

/**
 * Cooperative elapsed-time budget shared by the stages of an import.
 */
public final class ImportDeadline {

	/** Request attribute holding the import budget. */
	public static final String ATTRIBUTE = ImportDeadline.class.getName();
	private final long start = System.nanoTime();
	private final long budgetNanos;

	/**
	 * Creates an elapsed-time budget.
	 * @param seconds the maximum elapsed time in seconds
	 */
	public ImportDeadline(long seconds) {
		if (seconds <= 0 || seconds > 86400) {
			throw new IllegalArgumentException("Invalid import duration.");
		}
		budgetNanos = TimeUnit.SECONDS.toNanos(seconds);
	}

	/**
	 * Rejects further processing when the budget is exhausted.
	 * @throws ExpiredException if the time budget is exhausted
	 */
	public void check() throws ExpiredException {
		if (System.nanoTime() - start >= budgetNanos) {
			throw new ExpiredException();
		}
	}

	/** The import exceeded its elapsed-time budget. */
	public static final class ExpiredException extends IOException {
		private static final long serialVersionUID = 1L;

		/** Creates an exception indicating that the import ran out of time. */
		public ExpiredException() { }
	}
}
