/*******************************************************************************
 * Copyright (c) 2011-2016 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Owner - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server.core.lockmanager;

import java.util.Collection;

import org.apache.commons.transaction.locking.GenericLockManager;
import org.apache.commons.transaction.locking.LockException;
import org.apache.commons.transaction.locking.MultiLevelLock;
import org.apache.commons.transaction.util.LoggerFacade;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;

/**
 * @author Owner
 *
 */
public class ProjectLockManager {

	/**
	 * Default lock timeout value - set to 60000 ms.
	 */
	public final static long DEFAULT_LOCK_TIMEOUT = 60000;

	/**
	 * Default lock wait time in millisecond - set to 1000 ms;
	 */
	public final static long DEFAULT_BLOCK_TIMEOUT = 1000;

	/**
	 * Timeout of the obtained lock.
	 */
	private final long lockTimeout;

	/**
	 * Time to wait when lock call is blocked.
	 */
	private final long blockTimeout;
	private final LoggerFacade logFacade;
	private final GenericLockManager lm;

	public ProjectLockManager() {
		super();
		logFacade = new LoggerFacadeImpl();
		// default lock timeout
		lockTimeout = DEFAULT_LOCK_TIMEOUT;
		// default time to wait for a lock
		blockTimeout = DEFAULT_BLOCK_TIMEOUT;
		lm = new GenericLockManager(1, logFacade, blockTimeout, GenericLockManager.DEFAULT_CHECK_THRESHHOLD);
	}

	public void startGlobalTimeout(Object ownerId, long timeoutMSecs) {
		lm.startGlobalTimeout(ownerId, timeoutMSecs);
	}

	public boolean tryLock(Object ownerId, Object resourceId, int targetLockLevel, boolean reentrant) {
		return lm.tryLock(ownerId, resourceId, targetLockLevel, reentrant);
	}

	public boolean checkLock(Object ownerId, Object resourceId, int targetLockLevel, boolean reentrant) {
		return lm.checkLock(ownerId, resourceId, targetLockLevel, reentrant);
	}

	public boolean hasLock(Object ownerId, Object resourceId, int lockLevel) {
		return lm.hasLock(ownerId, resourceId, lockLevel);
	}

	public void lock(Object ownerId, Object resourceId, int targetLockLevel, boolean reentrant) throws LockException {
		lm.lock(ownerId, resourceId, targetLockLevel, reentrant);
	}

	public void lock(Object ownerId, Object resourceId, int targetLockLevel, boolean reentrant, long timeoutMSecs)
		throws LockException {
		lm.lock(ownerId, resourceId, targetLockLevel, reentrant, timeoutMSecs);
	}

	public void lock(Object ownerId, Object resourceId, int targetLockLevel, int compatibility, boolean preferred,
		long timeoutMSecs) throws LockException {
		lm.lock(ownerId, resourceId, targetLockLevel, compatibility, preferred, timeoutMSecs);
	}

	public boolean release(Object ownerId, Object resourceId) {
		return lm.release(ownerId, resourceId);
	}

	public void releaseAll(Object ownerId) {
		lm.releaseAll(ownerId);
	}

	public MultiLevelLock getLock(Object resourceId) {
		return lm.getLock(resourceId);
	}

	public void removeLock(MultiLevelLock lock) {
		lm.removeLock(lock);
	}

	public Collection getLocks() {
		return lm.getLocks();
	}

	/**
	 * Logging facade for apache's commons-transaction.
	 */
	final class LoggerFacadeImpl implements LoggerFacade {

		public LoggerFacade createLogger(String name) {
			return this;
		}

		public void logInfo(String message) {
			ModelUtil.logInfo(message);
		}

		public void logFine(String message) {
			ModelUtil.logInfo(message);
		}

		public boolean isFineEnabled() {
			return true;
		}

		public void logFiner(String message) {
			ModelUtil.logInfo(message);
		}

		public boolean isFinerEnabled() {
			return false;
		}

		public void logFinest(String message) {
			ModelUtil.logInfo(message);
		}

		public boolean isFinestEnabled() {
			return false;
		}

		public void logWarning(String message) {
			ModelUtil.logWarning(message);
		}

		public void logWarning(String message, Throwable t) {
			ModelUtil.logWarning(message, t);
		}

		public void logSevere(String message) {
			ModelUtil.logError(message);
		}

		public void logSevere(String message, Throwable t) {
			ModelUtil.logError(message);
		}
	}

}
