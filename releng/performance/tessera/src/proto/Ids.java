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
package proto;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;

/** Which part holds which element, in 20 bytes per element: sorted 128-bit ids and a part number. */
final class Ids {
	private static final char[] C = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_".toCharArray();
	private static final int[] V = new int[128];
	static { for (int i = 0; i < 64; i++) { V[C[i]] = i; } }

	static String text(long hi, long lo) {
		final char[] t = new char[23]; t[0] = '_';
		for (int i = 0; i < 22; i++) {
			final int bit = 128 - 6 * (i + 1);
			final long v = bit >= 64 ? hi >>> bit - 64 : bit >= 0 ? (bit > 58 ? hi << 64 - bit : 0) | lo >>> bit : lo << -bit;
			t[i + 1] = C[(int) (v & 63)];
		}
		return new String(t);
	}
	static long[] bits(String id) {
		long hi = 0, lo = 0;
		for (int i = 1; i < 22; i++) { hi = hi << 6 | lo >>> 58; lo = lo << 6 | V[id.charAt(i)]; }
		hi = hi << 2 | lo >>> 62; lo = lo << 2 | V[id.charAt(22)] >>> 4;
		return new long[] { hi, lo };
	}

	long[] hi, lo; int[] part; final List<String> parts = new ArrayList<>(); final Map<String, Integer> number = new HashMap<>();
	final Map<String, Integer> changed = new HashMap<>();

	int numberOf(String p) { return number.computeIfAbsent(p, k -> { parts.add(k); return parts.size() - 1; }); }

	static Ids build(Map<String, List<String>> byPart) {
		final Ids x = new Ids(); final List<long[]> all = new ArrayList<>();
		byPart.forEach((p, ids) -> { final int n = x.numberOf(p); for (final String id : ids) { final long[] b = bits(id); all.add(new long[] { b[0], b[1], n }); } });
		all.sort((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));
		final int n = all.size(); x.hi = new long[n]; x.lo = new long[n]; x.part = new int[n];
		for (int i = 0; i < n; i++) { x.hi[i] = all.get(i)[0]; x.lo[i] = all.get(i)[1]; x.part[i] = (int) all.get(i)[2]; }
		return x;
	}
	/** The part's id, or null. */
	String partOf(String id) {
		final Integer c = changed.get(id);
		if (c != null) { return c < 0 ? null : parts.get(c); }
		if (id.length() != 23) { return null; }
		final long[] b = bits(id); int l = 0, h = hi.length - 1;
		while (l <= h) {
			final int m = l + h >>> 1; final int k = hi[m] != b[0] ? Long.compare(hi[m], b[0]) : Long.compare(lo[m], b[1]);
			if (k == 0) { return parts.get(part[m]); }
			if (k < 0) { l = m + 1; } else { h = m - 1; }
		}
		return null;
	}
	void set(String id, String p) { if (!Objects.equals(partOf(id), p)) { changed.put(id, p == null ? -1 : numberOf(p)); } }

	void save(Path file) throws IOException {
		final ByteBuffer b = ByteBuffer.allocate(8 + parts.size() * 32 + hi.length * 20);
		b.putInt(parts.size()); for (final String p : parts) { b.put(p.getBytes("US-ASCII")); }
		b.putInt(hi.length); for (int i = 0; i < hi.length; i++) { b.putLong(hi[i]).putLong(lo[i]).putInt(part[i]); }
		b.flip(); final byte[] a = new byte[b.remaining()]; b.get(a); Files.write(file, a);
	}
	static Ids load(Path file) throws IOException {
		final ByteBuffer b = ByteBuffer.wrap(Files.readAllBytes(file)); final Ids x = new Ids();
		final int p = b.getInt(); final byte[] t = new byte[23]; for (int i = 0; i < p; i++) { b.get(t); x.numberOf(new String(t, "US-ASCII")); }
		final int n = b.getInt(); x.hi = new long[n]; x.lo = new long[n]; x.part = new int[n];
		for (int i = 0; i < n; i++) { x.hi[i] = b.getLong(); x.lo[i] = b.getLong(); x.part[i] = b.getInt(); }
		return x;
	}
}
