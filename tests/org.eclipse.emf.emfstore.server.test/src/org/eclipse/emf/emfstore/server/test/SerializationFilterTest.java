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
package org.eclipse.emf.emfstore.server.test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InvalidClassException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.eclipse.emf.common.util.URI;
import org.eclipse.emf.ecore.EDataType;
import org.eclipse.emf.ecore.EFactory;
import org.eclipse.emf.ecore.EcoreFactory;
import org.eclipse.emf.ecore.EcorePackage;
import org.eclipse.emf.emfstore.internal.common.EMFStoreResource;
import org.eclipse.emf.emfstore.internal.common.SerializationFilter;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AttributeOperation;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.OperationsFactory;
import org.junit.Test;

/**
 * Tests that Java deserialization of model values creates value types only.
 */
public class SerializationFilterTest {

	private static String encode(Object value) {
		return EcoreFactory.eINSTANCE.convertToString(EcorePackage.Literals.EJAVA_OBJECT, value);
	}

	@Test
	public void valueTypesAreDecoded() throws IOException {
		final Object[] values = { "text", 42, 42L, 1.5d, 'x', true, new BigDecimal("1.25"), //$NON-NLS-1$ //$NON-NLS-2$
			new Timestamp(987654321L), new Date(5L), UUID.randomUUID(), LocalDate.of(2026, 12, 20), TimeUnit.SECONDS,
			new String[] { "a", null }, new int[][] { { 1 }, { 2, 3 } } }; //$NON-NLS-1$
		for (final Object value : values) {
			final Object decoded = SerializationFilter.decode(encode(value));
			if (value instanceof Object[]) {
				assertArrayEquals((Object[]) value, (Object[]) decoded);
			} else {
				assertEquals(value, decoded);
			}
		}
		assertNull(SerializationFilter.decode(null));
	}

	/** An enum of an application's model is in a bundle that EMFStore's bundles do not depend on. */
	@Test
	public void enumsOfOtherBundlesAreDecoded() throws IOException {
		assertEquals(ModelEnum.SECOND, SerializationFilter.decode(encode(ModelEnum.SECOND)));
	}

	@Test
	public void otherClassesAreRefused() {
		final HashMap<String, String> map = new HashMap<String, String>();
		map.put("key", "value"); //$NON-NLS-1$ //$NON-NLS-2$
		for (final Object value : new Object[] { map, new ArrayList<Object>(), new Object[] { new ArrayList<Object>() } }) {
			try {
				SerializationFilter.decode(encode(value));
				fail("Decoded " + value.getClass().getName()); //$NON-NLS-1$
			} catch (final InvalidClassException expected) {
				// refused by the filter
			} catch (final IOException e) {
				fail("Expected a refusal, got " + e); //$NON-NLS-1$
			}
		}
	}

	@Test
	public void patternsAllowFurtherClasses() throws Exception {
		final ArrayList<Object> list = new ArrayList<Object>();
		list.add("item"); //$NON-NLS-1$
		assertEquals(list, read(list, "java.util.ArrayList")); //$NON-NLS-1$
		try {
			read(new HashMap<Object, Object>(), "java.util.ArrayList"); //$NON-NLS-1$
			fail("Decoded a HashMap"); //$NON-NLS-1$
		} catch (final InvalidClassException expected) {
			// not in the pattern
		}
		try {
			read(list, "!java.util.ArrayList"); //$NON-NLS-1$
			fail("Decoded a refused class"); //$NON-NLS-1$
		} catch (final InvalidClassException expected) {
			// refused by the pattern
		}
	}

	@Test
	public void deepNestingIsRefused() throws Exception {
		Object[] value = new Object[0];
		for (int i = 0; i < 50; i++) {
			value = new Object[] { value };
		}
		try {
			read(value, null);
			fail("Decoded 50 nested arrays"); //$NON-NLS-1$
		} catch (final InvalidClassException expected) {
			// over the depth limit
		}
	}

	@Test
	public void valuesOfAnyDataTypeAreChecked() {
		final EDataType mapType = EcoreFactory.eINSTANCE.createEDataType();
		mapType.setName("Map"); //$NON-NLS-1$
		mapType.setInstanceClass(HashMap.class);
		final EFactory factory = EcoreFactory.eINSTANCE.createEFactory();
		final String serializedMap = encode(new HashMap<Object, Object>());
		for (final EDataType type : new EDataType[] { EcorePackage.Literals.EJAVA_OBJECT, mapType }) {
			assertTrue(SerializationFilter.isSerialized(type, serializedMap));
			assertTrue(SerializationFilter.isSerialized(type, serializedMap.toLowerCase()));
			try {
				SerializationFilter.createFromString(factory, type, serializedMap);
				fail("Decoded a HashMap as " + type.getName()); //$NON-NLS-1$
			} catch (final IllegalArgumentException expected) {
				assertRefusedByFilter(expected);
			}
		}
		assertEquals(new BigDecimal("2.5"), SerializationFilter.createFromString(EcoreFactory.eINSTANCE, //$NON-NLS-1$
			EcorePackage.Literals.EJAVA_OBJECT, encode(new BigDecimal("2.5")))); //$NON-NLS-1$
		// a string that only looks serialized is left to the factory
		assertFalse(SerializationFilter.isSerialized(EcorePackage.Literals.ESTRING, serializedMap));
		assertEquals(serializedMap, SerializationFilter.createFromString(EcoreFactory.eINSTANCE,
			EcorePackage.Literals.ESTRING, serializedMap));
		assertEquals(42, SerializationFilter.createFromString(EcoreFactory.eINSTANCE, EcorePackage.Literals.EINT, "42")); //$NON-NLS-1$
		assertFalse(SerializationFilter.isSerialized(EcorePackage.Literals.EJAVA_OBJECT, null));
	}

	@Test
	public void emfstoreResourcesRefuseOtherClasses() throws IOException {
		assertEquals(new BigDecimal("2.5"), loadAttributeValue(new BigDecimal("2.5"))); //$NON-NLS-1$ //$NON-NLS-2$
		try {
			loadAttributeValue(new HashMap<Object, Object>());
			fail("Loaded a HashMap"); //$NON-NLS-1$
		} catch (final IOException expected) {
			assertRefusedByFilter(expected);
		}
	}

	private static Object loadAttributeValue(Object value) throws IOException {
		final AttributeOperation operation = OperationsFactory.eINSTANCE.createAttributeOperation();
		operation.setFeatureName("name"); //$NON-NLS-1$
		operation.setNewValue(value);
		final EMFStoreResource out = new EMFStoreResource(URI.createURI("out.xmi")); //$NON-NLS-1$
		out.getContents().add(operation);
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		out.save(bytes, null);
		final EMFStoreResource in = new EMFStoreResource(URI.createURI("in.xmi")); //$NON-NLS-1$
		in.load(new ByteArrayInputStream(bytes.toByteArray()), null);
		return ((AttributeOperation) in.getContents().get(0)).getNewValue();
	}

	/** A class that an application lets the server accept. */
	private static final class Course implements Serializable {
		private static final long serialVersionUID = 1L;
		private final int length = 2000;
	}

	@Test
	public void installedPatternsApplyToStoredValues() throws IOException {
		final String course = encode(new Course());
		try {
			SerializationFilter.decode(course);
			fail("Decoded an application's class that isn't allowed"); //$NON-NLS-1$
		} catch (final InvalidClassException expected) {
			// not installed yet
		}
		// what a server does with the patterns in its properties file
		SerializationFilter.install(Course.class.getName());
		assertEquals(2000, ((Course) SerializationFilter.decode(course)).length);
		assertEquals(2000, ((Course) loadAttributeValue(new Course())).length);
		try {
			SerializationFilter.decode(encode(new HashMap<Object, Object>()));
			fail("Decoded another class"); //$NON-NLS-1$
		} catch (final InvalidClassException expected) {
			// still refused
		}
	}

	@Test(expected = IOException.class)
	public void malformedTextIsRefused() throws IOException {
		SerializationFilter.decode("zz"); //$NON-NLS-1$
	}

	private static Object read(Object value, String patterns) throws IOException, ClassNotFoundException {
		final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ObjectOutputStream out = new ObjectOutputStream(bytes)) {
			out.writeObject(value);
		}
		try (ObjectInputStream in = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
			in.setObjectInputFilter(SerializationFilter.create(patterns == null ? "" : patterns)); //$NON-NLS-1$
			return in.readObject();
		}
	}

	/**
	 * Asserts that EMFStore's own check refused the value, not a JVM-wide filter that may also be installed.
	 */
	static void assertRefusedByFilter(Throwable thrown) {
		for (Throwable cause = thrown; cause != null; cause = cause.getCause()) {
			if (cause.getMessage() != null && cause.getMessage().contains("Refused a serialized value")) { //$NON-NLS-1$
				return;
			}
		}
		throw new AssertionError("Not refused by EMFStore's check", thrown); //$NON-NLS-1$
	}

	private enum ModelEnum {
		FIRST, SECOND
	}
}
