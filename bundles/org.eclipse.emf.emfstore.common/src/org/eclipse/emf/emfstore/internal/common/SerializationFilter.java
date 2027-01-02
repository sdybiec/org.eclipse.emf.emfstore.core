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
package org.eclipse.emf.emfstore.internal.common;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InvalidClassException;
import java.io.ObjectInputFilter;
import java.io.ObjectInputStream;
import java.io.ObjectStreamClass;
import java.util.Set;

import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EFactory;

/**
 * Limits which classes Java deserialization may create from model data.
 * <p>
 * Attribute values typed {@code EJavaObject}, such as the old and new values of an attribute operation, are
 * encoded by EMF with Java serialization. Reading such a value from untrusted input can create any
 * serializable class on the class path, which is how deserialization gadgets run code. This filter allows
 * only value types: strings, numbers, booleans, characters, dates and times, {@code UUID}, enums and arrays
 * of these and of {@code Object}, within size limits. Further classes can be allowed with the {@value #ALLOW_PROPERTY} property,
 * which takes {@link ObjectInputFilter.Config#createFilter(String) filter patterns} such as
 * {@code com.example.model.*}.
 * <p>
 * {@link #createFromString(EFactory, EDataType, String)} applies the filter to one value of any data type
 * that EMF would decode with Java serialization; EMFStore's own resources and wire format read every data
 * value through it, on clients and the server alike. {@link #install(String)} also applies it to every
 * deserialization in the JVM that has no filter of its own, which the server does when it starts. Clients do
 * not, because a JVM-wide filter would apply to the whole host application.
 */
public final class SerializationFilter implements ObjectInputFilter {

	/** System property, also read from the server's properties file, with patterns of further allowed classes. */
	public static final String ALLOW_PROPERTY = "emfstore.serialization.allow"; //$NON-NLS-1$

	private static final long MAX_DEPTH = 20;
	private static final long MAX_REFERENCES = 100_000;
	private static final long MAX_BYTES = 64L * 1024 * 1024;
	private static final long MAX_ARRAY_LENGTH = 16L * 1024 * 1024;

	private static final Set<String> VALUE_CLASSES = Set.of(
		"java.lang.String", "java.lang.Number", "java.lang.Integer", "java.lang.Long", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		"java.lang.Short", "java.lang.Byte", "java.lang.Double", "java.lang.Float", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		"java.lang.Boolean", "java.lang.Character", "java.lang.Enum", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		"java.math.BigInteger", "java.math.BigDecimal", //$NON-NLS-1$ //$NON-NLS-2$
		"java.util.Date", "java.util.UUID", //$NON-NLS-1$ //$NON-NLS-2$
		"java.sql.Date", "java.sql.Time", "java.sql.Timestamp"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$

	/** Dates and times of {@code java.time}, which all serialize through {@code java.time.Ser}. */
	private static final String JAVA_TIME = "java.time."; //$NON-NLS-1$

	/** The Java serialization stream header, magic number and version, as EMF writes it in hexadecimal. */
	private static final String STREAM_HEADER = "ACED0005"; //$NON-NLS-1$

	private static final Object INSTALL_LOCK = new Object();
	private static boolean installed;
	/* what install was given, which the server reads from its properties file */
	private static volatile String installedPatterns;

	private final ObjectInputFilter extra;

	private SerializationFilter(ObjectInputFilter extra) {
		this.extra = extra;
	}

	/**
	 * Creates the filter, with the classes allowed by {@code patterns} on top of the built-in value types.
	 *
	 * @param patterns filter patterns of further allowed classes, or {@code null} to use the
	 *            {@value #ALLOW_PROPERTY} system property
	 * @return the filter
	 * @throws IllegalArgumentException if the patterns are malformed
	 */
	public static SerializationFilter create(String patterns) {
		final String effective = patterns != null ? patterns : System.getProperty(ALLOW_PROPERTY);
		final ObjectInputFilter extra = effective == null || effective.isBlank()
			? null : ObjectInputFilter.Config.createFilter(effective);
		return new SerializationFilter(extra);
	}

	/**
	 * Creates a data value from its string form, as {@link EFactory#createFromString(EDataType, String)} does,
	 * except that a value in EMF's Java-serialization form is decoded through this filter. EMF uses that form
	 * for {@code EJavaObject} and for data types whose instance class it cannot convert otherwise; it is a
	 * hexadecimal string starting with the serialization stream header, {@code ACED0005}.
	 *
	 * @param factory the factory of the data type
	 * @param type the data type
	 * @param value the string form, may be {@code null}
	 * @return the value
	 * @throws IllegalArgumentException if the value is serialized and malformed or holds a class that is not
	 *             allowed
	 */
	public static Object createFromString(EFactory factory, EDataType type, String value) {
		if (isSerialized(type, value)) {
			try {
				return decode(value);
			} catch (final IOException e) {
				throw new IllegalArgumentException("Refused a serialized value of " + type.getName() //$NON-NLS-1$
					+ ": " + e.getMessage(), e); //$NON-NLS-1$
			}
		}
		return factory.createFromString(type, value);
	}

	/**
	 * Tells whether EMF would decode a value of a data type with Java serialization.
	 *
	 * @param type the data type
	 * @param value the string form, may be {@code null}
	 * @return whether the value is in EMF's Java-serialization form
	 */
	public static boolean isSerialized(EDataType type, String value) {
		return value != null && type.getInstanceClass() != String.class
			&& value.regionMatches(true, 0, STREAM_HEADER, 0, STREAM_HEADER.length());
	}

	/**
	 * Decodes a value that EMF encoded as a hexadecimal string of Java serialization, applying the filter
	 * built from the patterns given to {@link #install(String)}, or else the {@value #ALLOW_PROPERTY} system property.
	 *
	 * @param hexString the encoded value, may be {@code null}
	 * @return the value
	 * @throws IOException if the data is malformed or holds a class that is not allowed
	 */
	public static Object decode(String hexString) throws IOException {
		if (hexString == null) {
			return null;
		}
		final byte[] bytes = new byte[hexString.length() / 2];
		for (int i = 0; i < bytes.length; i++) {
			final int high = Character.digit(hexString.charAt(2 * i), 16);
			final int low = Character.digit(hexString.charAt(2 * i + 1), 16);
			if (high < 0 || low < 0) {
				throw new IOException("Malformed serialized value"); //$NON-NLS-1$
			}
			bytes[i] = (byte) (high << 4 | low);
		}
		try (ObjectInputStream in = new ModelObjectInputStream(new ByteArrayInputStream(bytes))) {
			in.setObjectInputFilter(create(installedPatterns));
			return in.readObject();
		} catch (final ClassNotFoundException e) {
			throw new InvalidClassException(e.getMessage());
		}
	}

	/**
	 * Makes the filter the JVM-wide filter, used by every deserialization that sets none of its own. Does
	 * nothing if this was already done; if another JVM-wide filter is already in place, it is kept and
	 * {@code false} is returned. Values that EMFStore decodes itself are checked with these patterns in any case.
	 *
	 * @param patterns filter patterns of further allowed classes, or {@code null} to use the
	 *            {@value #ALLOW_PROPERTY} system property
	 * @return whether this filter is in place
	 */
	public static boolean install(String patterns) {
		if (patterns != null) {
			// fails here if they are malformed
			create(patterns);
			installedPatterns = patterns;
		}
		synchronized (INSTALL_LOCK) {
			if (installed) {
				return true;
			}
			if (ObjectInputFilter.Config.getSerialFilter() != null) {
				return false;
			}
			try {
				ObjectInputFilter.Config.setSerialFilter(create(patterns));
			} catch (final IllegalStateException e) {
				return false;
			}
			installed = true;
			return true;
		}
	}

	/**
	 * {@inheritDoc}
	 */
	public Status checkInput(FilterInfo info) {
		if (info.depth() > MAX_DEPTH || info.references() > MAX_REFERENCES || info.streamBytes() > MAX_BYTES
			|| info.arrayLength() > MAX_ARRAY_LENGTH) {
			return Status.REJECTED;
		}
		final Class<?> serialClass = info.serialClass();
		if (serialClass == null) {
			return Status.UNDECIDED;
		}
		if (extra != null) {
			final Status status = extra.checkInput(info);
			if (status != Status.UNDECIDED) {
				return status;
			}
		}
		return isValueClass(serialClass) ? Status.ALLOWED : Status.REJECTED;
	}

	private static boolean isValueClass(Class<?> type) {
		Class<?> component = type;
		while (component.isArray()) {
			component = component.getComponentType();
		}
		if (component.isPrimitive() || VALUE_CLASSES.contains(component.getName())
			|| component.getName().startsWith(JAVA_TIME) && component.getPackageName().equals("java.time")) { //$NON-NLS-1$
			return true;
		}
		if (type.isArray() && component == Object.class) {
			// an array of objects creates nothing itself; each element is checked on its own
			return true;
		}
		// an enum constant with a body has an anonymous subclass of the enum
		return component.isEnum() || component.getSuperclass() != null && component.getSuperclass().isEnum();
	}

	/**
	 * Finds the classes that EMF finds. In OSGi this bundle sees only the classes of the bundles it requires, while
	 * EMF's sees those of every bundle that depends on EMF, such as an application's model and its enums.
	 */
	private static final class ModelObjectInputStream extends ObjectInputStream {

		ModelObjectInputStream(InputStream in) throws IOException {
			super(in);
		}

		@Override
		protected Class<?> resolveClass(ObjectStreamClass description) throws IOException, ClassNotFoundException {
			try {
				return super.resolveClass(description);
			} catch (final ClassNotFoundException e) {
				// not initialized: the filter decides first whether the class is allowed
				return Class.forName(description.getName(), false, EFactory.class.getClassLoader());
			}
		}
	}
}
