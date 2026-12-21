/*******************************************************************************
 * Copyright (c) 2026 Contributors to this EMFStore fork.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors: see the git history
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.test.torture;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.ConnectionManager;
import org.eclipse.emf.emfstore.internal.server.exceptions.ConnectionException;

/**
 * Wraps the client's connection to the server and breaks one call on purpose, the way a network
 * would. Armed for a method, it breaks the next call of that method:
 * <ul>
 * <li>{@link Mode#REFUSE}: the call fails before it reaches the server;</li>
 * <li>{@link Mode#LOSE_ANSWER}: the server carries out the call, but the answer is lost, so the
 * client sees a failure for work the server has done.</li>
 * </ul>
 * Both fail with the {@link ConnectionException} the HTTP transport throws when a connection breaks.
 * Only methods that declare checked exceptions are broken, as the HTTP transport can only fail those.
 */
final class FaultyConnection implements InvocationHandler {

	/** How a call is broken. */
	enum Mode {
		/** The call never reaches the server. */
		REFUSE,
		/** The server carries out the call and the answer is lost. */
		LOSE_ANSWER
	}

	private final ConnectionManager delegate;
	private Mode mode;
	private String target;
	private boolean fired;
	private int calls;
	private String afterTarget;
	private Runnable afterHook;

	private FaultyConnection(ConnectionManager delegate) {
		this.delegate = delegate;
	}

	/**
	 * @param delegate the real connection
	 * @return the handler, whose {@link #connection()} is to be installed
	 */
	static FaultyConnection wrap(ConnectionManager delegate) {
		return new FaultyConnection(delegate);
	}

	/** @return a connection manager that goes through this handler */
	ConnectionManager connection() {
		return (ConnectionManager) Proxy.newProxyInstance(ConnectionManager.class.getClassLoader(),
			new Class<?>[] { ConnectionManager.class }, this);
	}

	/** @return the wrapped connection */
	ConnectionManager delegate() {
		return delegate;
	}

	/**
	 * Breaks the next call of a method.
	 *
	 * @param newMode how
	 * @param method the method's name
	 */
	synchronized void arm(Mode newMode, String method) {
		mode = newMode;
		target = method;
		fired = false;
	}

	/**
	 * Runs code once, right after the next successful call of a method returns from the server and before the
	 * caller sees the answer, as another thread of the application could.
	 *
	 * @param method the method's name
	 * @param hook the code
	 */
	synchronized void afterNext(String method, Runnable hook) {
		afterTarget = method;
		afterHook = hook;
	}

	/** @return whether a call was broken since {@link #arm} */
	synchronized boolean disarm() {
		mode = null;
		afterTarget = null;
		afterHook = null;
		return fired;
	}

	/** @return the number of server calls so far */
	synchronized int calls() {
		return calls;
	}

	private synchronized Mode callStarted(Method method) {
		if (method.getDeclaringClass() == Object.class) {
			return null;
		}
		calls++;
		if (mode == null || !method.getName().equals(target) || method.getExceptionTypes().length == 0) {
			return null;
		}
		final Mode result = mode;
		mode = null;
		fired = true;
		return result;
	}

	private synchronized Runnable takeHook(Method method) {
		if (afterHook == null || !method.getName().equals(afterTarget)) {
			return null;
		}
		final Runnable hook = afterHook;
		afterHook = null;
		afterTarget = null;
		fired = true;
		return hook;
	}

	public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
		final Mode broken = callStarted(method);
		if (broken == Mode.REFUSE) {
			throw new ConnectionException("connection refused (injected fault) in " + method.getName()); //$NON-NLS-1$
		}
		final Object result;
		try {
			result = method.invoke(delegate, args);
		} catch (final InvocationTargetException ex) {
			throw ex.getCause();
		}
		final Runnable hook = takeHook(method);
		if (hook != null) {
			hook.run();
		}
		if (broken == Mode.LOSE_ANSWER) {
			throw new ConnectionException("answer lost (injected fault) in " + method.getName()); //$NON-NLS-1$
		}
		return result;
	}
}
