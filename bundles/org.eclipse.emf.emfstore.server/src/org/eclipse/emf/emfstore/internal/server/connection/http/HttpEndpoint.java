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
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Calls the methods of one server interface by name and argument count.
 */
public final class HttpEndpoint {

	private final String name;
	private final Object target;
	private final Map<String, Method> methods = new HashMap<String, Method>();

	/**
	 * Creates an endpoint.
	 *
	 * @param name the name of the interface in request paths, for example {@code EmfStore}
	 * @param serverInterface the interface whose methods can be called
	 * @param target the object that implements it; its other public methods can be called too
	 */
	public HttpEndpoint(String name, Class<?> serverInterface, Object target) {
		this.name = name;
		this.target = target;
		for (final Method method : serverInterface.getMethods()) {
			methods.put(key(method.getName(), method.getParameterTypes().length), method);
		}
		// the endpoint classes add methods the interface lacks, such as logIn and logout
		for (final Method method : target.getClass().getMethods()) {
			if (method.getDeclaringClass() != Object.class
				&& !methods.containsKey(key(method.getName(), method.getParameterTypes().length))) {
				methods.put(key(method.getName(), method.getParameterTypes().length), method);
			}
		}
	}

	private static String key(String methodName, int argumentCount) {
		return methodName + '/' + argumentCount;
	}

	/**
	 * @return the name of the interface in request paths
	 */
	public String getName() {
		return name;
	}

	/**
	 * Tells whether a method exists.
	 *
	 * @param methodName the method name
	 * @param argumentCount the number of arguments
	 * @return whether the interface has such a method
	 */
	public boolean hasMethod(String methodName, int argumentCount) {
		return methods.containsKey(key(methodName, argumentCount));
	}

	/**
	 * Calls a method.
	 *
	 * @param methodName the method name
	 * @param arguments the decoded arguments
	 * @return the result
	 * @throws InvocationTargetException if the method throws
	 * @throws IllegalArgumentException if no method fits the arguments
	 */
	public Object invoke(String methodName, List<Object> arguments) throws InvocationTargetException {
		final Method method = methods.get(key(methodName, arguments.size()));
		if (method == null) {
			throw new IllegalArgumentException("Unknown method " + name + '.' + methodName); //$NON-NLS-1$
		}
		final Class<?>[] types = method.getParameterTypes();
		final Object[] values = new Object[types.length];
		for (int i = 0; i < types.length; i++) {
			values[i] = coerce(arguments.get(i), types[i], methodName, i);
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
