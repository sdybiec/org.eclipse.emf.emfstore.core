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
package org.eclipse.emf.emfstore.internal.server.connection.http;


import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.eclipse.emf.emfstore.internal.server.model.SessionId;
import org.eclipse.emf.emfstore.server.exceptions.ESException;

/**
 * Calls the methods of one server interface by name and argument count.
 * <p>
 * A method whose first parameter is a {@link SessionId} takes it from the request's {@code Authorization} header, not
 * from its arguments, so its argument count on the wire is one less. The session can then be checked before the
 * arguments are read.
 */
public final class HttpEndpoint {

	/** Enough for a login, the only call that needs no session. */
	public static final int LOGIN_BODY_LIMIT = 64 * 1024;

	/**
	 * Checks a session before a call's arguments are read.
	 */
	public interface SessionValidator {

		/**
		 * @param sessionId the session sent with the call
		 * @throws ESException if the session is unknown or expired
		 */
		void validate(SessionId sessionId) throws ESException;
	}

	private final String name;
	private final Object target;
	private final SessionValidator validator;
	private int maxBodyWithoutSession;
	private final Map<String, Method> methods = new HashMap<String, Method>();
	private final Map<String, Boolean> sessionByName = new HashMap<String, Boolean>();

	/**
	 * Creates an endpoint whose calls are not checked for a session before their arguments are read.
	 *
	 * @param name the name of the interface in the request path
	 * @param serverInterface the interface whose methods are offered
	 * @param target the object that implements them
	 */
	public HttpEndpoint(String name, Class<?> serverInterface, Object target) {
		this(name, serverInterface, target, null);
	}

	/**
	 * Creates an endpoint.
	 *
	 * @param name the name of the interface in the request path
	 * @param serverInterface the interface whose methods are offered
	 * @param target the object that implements them
	 * @param validator checks the session of calls that take one before their arguments are read, or {@code null}
	 */
	public HttpEndpoint(String name, Class<?> serverInterface, Object target, SessionValidator validator) {
		this.name = name;
		this.target = target;
		this.validator = validator;
		final List<Method> candidates = new ArrayList<Method>();
		for (final Method method : serverInterface.getMethods()) {
			candidates.add(method);
		}
		// the endpoint classes add methods the interface lacks, such as logIn and logout
		for (final Method method : target.getClass().getMethods()) {
			if (method.getDeclaringClass() != Object.class) {
				candidates.add(method);
			}
		}
		for (final Method method : candidates) {
			final String key = key(method.getName(), wireArgumentCount(method));
			if (methods.containsKey(key)) {
				continue;
			}
			methods.put(key, method);
			final boolean takesSession = takesSession(method);
			if (!sessionByName.containsKey(method.getName())) {
				sessionByName.put(method.getName(), takesSession);
			} else if (!Boolean.valueOf(takesSession).equals(sessionByName.get(method.getName()))) {
				// overloads disagree: decided once the arguments are read
				sessionByName.put(method.getName(), null);
			}
		}
	}

	private static boolean takesSession(Method method) {
		final Class<?>[] types = method.getParameterTypes();
		return types.length > 0 && types[0] == SessionId.class;
	}

	private static int wireArgumentCount(Method method) {
		return method.getParameterTypes().length - (takesSession(method) ? 1 : 0);
	}

	private static String key(String methodName, int argumentCount) {
		return methodName + '/' + argumentCount;
	}

	/**
	 * Limits what a caller without a session can send. It takes effect before the arguments are created, so somebody
	 * who isn't logged in can't make the server fill its memory.
	 *
	 * @param maxBytes
	 *            the size of the arguments in bytes, after decompression
	 * @return this endpoint
	 */
	public HttpEndpoint limitBodyWithoutSession(int maxBytes) {
		maxBodyWithoutSession = maxBytes;
		return this;
	}

	/**
	 * The most a caller without a session can send.
	 *
	 * @return the number of bytes, 0 for no limit
	 */
	int getMaxBodyWithoutSession() {
		return maxBodyWithoutSession;
	}

	/**
	 * @return the name of the interface in the request path
	 */
	public String getName() {
		return name;
	}

	/**
	 * @param methodName the method name
	 * @param argumentCount the number of arguments sent, without the session
	 * @return whether the endpoint offers the method
	 */
	public boolean hasMethod(String methodName, int argumentCount) {
		return methods.containsKey(key(methodName, argumentCount));
	}

	/**
	 * Tells whether the first argument sent stands for a session the caller left {@code null}: the method has no
	 * overload for that many arguments, but one with a session for one fewer.
	 *
	 * @param methodName the method name
	 * @param arguments the arguments sent
	 * @return whether to drop the first argument and call with a {@code null} session
	 */
	public boolean isNullSessionArgument(String methodName, List<Object> arguments) {
		if (arguments.isEmpty() || arguments.get(0) != null || hasMethod(methodName, arguments.size())) {
			return false;
		}
		final Method method = methods.get(key(methodName, arguments.size() - 1));
		return method != null && takesSession(method);
	}

	/**
	 * Tells whether a method takes a session, before its arguments are read.
	 *
	 * @param methodName the method name
	 * @return {@code TRUE} or {@code FALSE}, or {@code null} if it depends on the number of arguments
	 */
	public Boolean requiresSession(String methodName) {
		if (!sessionByName.containsKey(methodName)) {
			return Boolean.FALSE;
		}
		return sessionByName.get(methodName);
	}

	/**
	 * Checks a session with the endpoint's validator, if it has one.
	 *
	 * @param sessionId the session
	 * @throws ESException if the session is unknown or expired
	 */
	public void validateSession(SessionId sessionId) throws ESException {
		if (validator != null) {
			validator.validate(sessionId);
		}
	}

	/**
	 * Calls a method.
	 *
	 * @param methodName the method name
	 * @param sessionId the session from the request header, or {@code null}
	 * @param arguments the arguments sent, without the session
	 * @return the result
	 * @throws InvocationTargetException if the method throws
	 */
	public Object invoke(String methodName, SessionId sessionId, List<Object> arguments)
		throws InvocationTargetException {
		final Method method = methods.get(key(methodName, arguments.size()));
		if (method == null) {
			throw new IllegalArgumentException("Unknown method " + name + '.' + methodName); //$NON-NLS-1$
		}
		final Class<?>[] types = method.getParameterTypes();
		final Object[] values = new Object[types.length];
		int first = 0;
		if (takesSession(method)) {
			values[0] = sessionId;
			first = 1;
		}
		for (int i = first; i < types.length; i++) {
			values[i] = coerce(arguments.get(i - first), types[i], methodName, i);
		}
		try {
			return method.invoke(target, values);
		} catch (final IllegalAccessException ex) {
			throw new IllegalStateException(ex);
		}
	}
	private static Object coerce(Object value, Class<?> type, String methodName, int index) {
		if (value == null) {
			if (type.isPrimitive()) {
				throw new IllegalArgumentException("Argument " + index + " of " + methodName //$NON-NLS-1$ //$NON-NLS-2$
					+ " must not be null"); //$NON-NLS-1$
			}
			return null;
		}
		final Class<?> boxed = box(type);
		if (!boxed.isInstance(value)) {
			throw new IllegalArgumentException("Argument " + index + " of " + methodName //$NON-NLS-1$ //$NON-NLS-2$
				+ " has the wrong type " + value.getClass().getName()); //$NON-NLS-1$
		}
		return value;
	}

	private static Class<?> box(Class<?> type) {
		if (type == int.class) {
			return Integer.class;
		} else if (type == long.class) {
			return Long.class;
		} else if (type == boolean.class) {
			return Boolean.class;
		}
		return type;
	}
}
