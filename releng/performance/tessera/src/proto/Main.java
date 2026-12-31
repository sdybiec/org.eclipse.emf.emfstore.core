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

import com.humanfactor.emf.partitioning.core.*;
import com.humanfactor.emf.partitioning.eviction.*;
import com.humanfactor.emf.partitioning.strategy.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import org.eclipse.emf.common.util.*;
import org.eclipse.emf.ecore.*;
import org.eclipse.emf.ecore.resource.*;
import org.eclipse.emf.ecore.resource.impl.*;
import org.eclipse.emf.ecore.util.*;
import org.eclipse.emf.ecore.xmi.*;
import org.eclipse.emf.ecore.xmi.impl.*;
import org.eclipse.emf.emfstore.internal.common.model.*;
import org.eclipse.emf.emfstore.internal.common.model.impl.ProjectImpl;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.model.versioning.*;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.*;

public final class Main {
	static int docs = Integer.getInteger("docs", 500), items = Integer.getInteger("items", 330), commits = Integer.getInteger("commits", 200), budget = Integer.getInteger("budget", 20);
	static Path dir;
	static final Model M = new Model(docs, items);

	public static void main(String[] a) throws Exception {
		dir = Path.of(a[1]); org.eclipse.emf.emfstore.internal.common.model.ModelPackage.eINSTANCE.getName(); final org.eclipse.core.runtime.IExtensionRegistry reg = org.eclipse.core.runtime.RegistryFactory.createRegistry(null, null, null); org.eclipse.core.runtime.spi.RegistryStrategy.class.getName(); org.eclipse.core.internal.registry.RegistryProviderFactory.setDefault(() -> reg); final long t = System.nanoTime();
		switch (a[0]) { case "gen": gen(); break; case "whole": whole(); break; case "parts": parts(); break; default: throw new IllegalArgumentException(a[0]); }
		if (!a[0].equals("gen")) { System.out.printf("%s total %.1f s%n", a[0], (System.nanoTime() - t) / 1e9); }
	}

	static void gen() throws Exception {
		Files.createDirectories(dir);
		final Map<EObject, String> ids = new HashMap<>(); final Map<String, EObject> byId = new HashMap<>();
		final List<EObject> all = new ArrayList<>(); for (int d = 0; d < docs; d++) { all.add(M.doc(d, ids)); }
		ids.forEach((o, id) -> byId.put(id, o)); M.link((d, i) -> byId.get(Model.id(d, i)));
		final Project p = org.eclipse.emf.emfstore.internal.common.model.ModelFactory.eINSTANCE.createProject(); p.getModelElements().addAll(all);
		final XMIResource r = resource(dir.resolve("project.ups")); r.getContents().add(p); ids.forEach(r::setID);
		save(r);
		System.out.printf("%d elements, project file %.1f MB, whole checksum %x%n", ids.size(), Files.size(dir.resolve("project.ups")) / 1e6, total(p));
		// the same model in parts; the ids have to stay, so the elements go through a file that names them
		final EObject store = EcoreUtil.create(Model.STORE); r.getContents().clear();
		final XMIResource mono = resource(dir.resolve("mono.xmi")); Model.list(store, Model.CONTENTS).addAll(all); mono.getContents().add(store);
		ids.forEach(mono::setID); mono.setID(store, Model.id(-1, -1)); save(mono);
		long t = System.nanoTime();
		final DefaultPartitionManager m = manager(false);
		m.partition(m.resourceSet().getResource(URI.createFileURI(dir.resolve("mono.xmi").toString()), true)); m.save();
		final Map<String, List<String>> byPart = new LinkedHashMap<>(); final Properties sums = new Properties();
		for (final EObject d : Model.list(m.partitionById(Model.id(-1, -1)).root(), Model.CONTENTS)) {
			final String part = PartitionedProject.idOf(d); final List<String> l = new ArrayList<>(); l.add(part);
			d.eAllContents().forEachRemaining(o -> l.add(PartitionedProject.idOf(o))); byPart.put(part, l);
			sums.put(part, Long.toString(PartChecksum.of(d, PartitionedProject::idOf)));
		}
		Ids.build(byPart).save(dir.resolve("ids.bin")); try (OutputStream o = Files.newOutputStream(dir.resolve("sums"))) { sums.store(o, null); }
		System.out.printf("split in %.1f s, %d parts, checksum of all parts %x%n", (System.nanoTime() - t) / 1e9, byPart.size(), sums.values().stream().mapToLong(v -> Long.parseLong((String) v)).sum());
	}

	static XMIResource resource(Path f) { final XMIResourceImpl r = new XMIResourceImpl(URI.createFileURI(f.toString())); new ResourceSetImpl().getResources().add(r); r.setIntrinsicIDToEObjectMap(new HashMap<>()); r.setEncoding("UTF-8"); return r; }
	static void save(XMIResource r) throws IOException { r.save(ModelUtil.getResourceSaveOptions()); }
	static long total(Project p) { return p.getModelElements().stream().mapToLong(d -> PartChecksum.of(d, o -> p.getModelElementId(o).getId())).sum(); }

	static DefaultPartitionManager manager(boolean evict) {
		final DefaultPartitionManager m = new DefaultPartitionManager(URI.createFileURI(dir.resolve("store").toString()));
		m.resourceSet().getPackageRegistry().put(Model.PKG.getNsURI(), Model.PKG);
		m.setStrategy(PartitioningStrategy.newBuilder().fragmentOn(Model.CONTENTS).build());
		if (evict) { final DefaultEvictionManager e = new DefaultEvictionManager(); e.setResidentBudget(budget); e.setLowWaterMark(budget * 3L / 4); e.setDirtyPolicy(DirtyPolicy.SAVE_THEN_EVICT); m.installEviction(e); }
		return m;
	}

	// --- the changes: real EMFStore operations, built from numbers, the same for both sides
	static ModelElementId mid(String id) { final ModelElementId m = org.eclipse.emf.emfstore.internal.common.model.ModelFactory.eINSTANCE.createModelElementId(); m.setId(id); return m; }
	static AttributeOperation attr(String id, String feature, Object v) {
		final AttributeOperation o = OperationsFactory.eINSTANCE.createAttributeOperation(); o.setModelElementId(mid(id)); o.setFeatureName(feature); o.setNewValue(v); return o;
	}
	static MultiReferenceOperation many(String id, String feature, boolean add, int index, String... refs) {
		final MultiReferenceOperation o = OperationsFactory.eINSTANCE.createMultiReferenceOperation(); o.setModelElementId(mid(id)); o.setFeatureName(feature); o.setAdd(add); o.setIndex(index);
		for (final String r : refs) { o.getReferencedModelElements().add(mid(r)); } return o;
	}
	static ChangePackage change(int c) {
		final Random r = new Random(c * 7919L); final int d = r.nextInt(docs);
		final ChangePackage p = VersioningFactory.eINSTANCE.createChangePackage(); final List<AbstractOperation> ops = p.getOperations();
		for (int i = 0; i < 6; i++) { ops.add(attr(Model.id(d, r.nextInt(items)), i % 2 == 0 ? "name" : "text", "Changed by commit " + c + ", number " + i)); }
		// a two-way link to another document
		final SingleReferenceOperation s = OperationsFactory.eINSTANCE.createSingleReferenceOperation();
		s.setModelElementId(mid(Model.id(d, r.nextInt(items)))); s.setFeatureName("partner"); s.setNewValue(mid(Model.id(r.nextInt(docs), r.nextInt(items)))); ops.add(s);
		// a new element, as a client sends it
		final String fresh = Model.id(d, 1000000 + c), parent = Model.id(d, r.nextInt(items / 10) * 10);
		final CreateDeleteOperation n = OperationsFactory.eINSTANCE.createCreateDeleteOperation(); n.setModelElementId(mid(fresh));
		final EObject e = Model.item(d, 1000000 + c); n.setModelElement(e); n.getEObjectToIdMap().put(e, mid(fresh));
		n.getSubOperations().add((ReferenceOperation) many(parent, "children", true, 0, fresh)); ops.add(n);
		// a paragraph in a feature map
		final FeatureMapOperation f = OperationsFactory.eINSTANCE.createFeatureMapOperation(); f.setModelElementId(mid(Model.id(d, r.nextInt(items / 20) * 20 + 5))); f.setFeatureName("parts");
		final FeatureMapValue v = OperationsFactory.eINSTANCE.createFeatureMapValue(); v.setIndex(0); v.setEntryFeature("para"); v.setValue("New paragraph " + c); f.getNewValues().add(v); ops.add(f);
		// every fifth commit moves an element to another document; every tenth deletes what the tenth before created
		if (c % 5 == 4) { ops.add(many(Model.id(r.nextInt(docs), 0), "children", true, 0, Model.id(d, r.nextInt(items / 10) * 10 + 1 + r.nextInt(9)))); }
		if (c % 10 == 9) {
			final int back = c - 9; final Random q = new Random(back * 7919L); final int bd = q.nextInt(docs); for (int i = 0; i < 6; i++) { q.nextInt(items); } q.nextInt(items); q.nextInt(docs); q.nextInt(items);
			final String gone = Model.id(bd, 1000000 + back), from = Model.id(bd, q.nextInt(items / 10) * 10);
			final CreateDeleteOperation x = OperationsFactory.eINSTANCE.createCreateDeleteOperation(); x.setDelete(true); x.setModelElementId(mid(gone));
			final EObject copy = Model.item(bd, 1000000 + back); x.setModelElement(copy); x.getEObjectToIdMap().put(copy, mid(gone));
			x.getSubOperations().add((ReferenceOperation) many(from, "children", false, 0, gone)); ops.add(x);
		}
		return p;
	}

	// --- measuring
	static double used() throws Exception { for (int i = 0; i < 3; i++) { System.gc(); Thread.sleep(100); } final Runtime r = Runtime.getRuntime(); return (r.totalMemory() - r.freeMemory()) / 1e6; }
	static long written() throws IOException { return Files.readAllLines(Path.of("/proc/self/io")).stream().filter(l -> l.startsWith("wchar")).mapToLong(l -> Long.parseLong(l.substring(7).trim())).sum(); }
	static long allocated() { return ((com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean()).getThreadAllocatedBytes(Thread.currentThread().getId()); }
	static void report(String side, List<Double> ms, double[] parts, String[] names, long bytes, long alloc) {
		final List<Double> s = ms.subList(ms.size() / 4, ms.size()).stream().sorted().collect(Collectors.toList());
		final StringBuilder b = new StringBuilder(); for (int i = 0; i < names.length; i++) { b.append(String.format(", %s %.1f", names[i], parts[i] / ms.size())); }
		System.out.printf("%s commit: median %.1f ms, 95%% %.1f ms (mean parts in ms%s), written %.2f MB, allocated %.1f MB%n", side, s.get(s.size() / 2), s.get(s.size() * 95 / 100), b, bytes / 1e6 / ms.size(), alloc / 1e6 / ms.size());
	}
	static final class Null extends OutputStream { long n; @Override public void write(int b) { n++; } @Override public void write(byte[] b, int o, int l) { n += l; } }

	static void whole() throws Exception {
		System.out.printf("whole heap before %.0f MB%n", used());
		long t = System.nanoTime(); XMIResource r = resource(dir.resolve("project.ups")); ModelUtil.loadResource(r, ModelUtil.getResourceLogger());
		Project p = (Project) r.getContents().get(0); p.initMapping();
		System.out.printf("whole open %.0f ms%n", (System.nanoTime() - t) / 1e6); System.out.printf("whole heap after open %.0f MB%n", used());
		final double[] parts = new double[4]; final List<Double> ms = new ArrayList<>(); final long w = written(), al = allocated(); final Path out = dir.resolve("whole-out.ups");
		for (int c = 0; c < commits; c++) {
			final ChangePackage cp = change(c); final long a = System.nanoTime();
			final Project next = ((ProjectImpl) p).copy(); final long b = System.nanoTime();
			cp.apply(next); final long d = System.nanoTime();
			ModelUtil.computeChecksum(next); final long e = System.nanoTime();
			final XMIResource n = resource(out); n.getContents().add(next); for (final EObject o : next.getAllModelElements()) { n.setID(o, next.getModelElementId(o).getId()); } save(n); final long f = System.nanoTime();
			p = next; r = n; ms.add((f - a) / 1e6); parts[0] += (b - a) / 1e6; parts[1] += (d - b) / 1e6; parts[2] += (e - d) / 1e6; parts[3] += (f - e) / 1e6;
		}
		report("whole", ms, parts, new String[] { "copy", "apply", "checksum", "save" }, written() - w, allocated() - al);
		System.out.printf("whole heap after commits %.0f MB%n", used());
		t = System.nanoTime(); final Null o = new Null(); r.save(o, null); System.out.printf("whole send all %.0f ms, %.1f MB%n", (System.nanoTime() - t) / 1e6, o.n / 1e6);
		System.out.printf("RESULT %d elements, %x%n", p.getAllModelElements().size(), total(p));
	}

	static void parts() throws Exception {
		System.out.printf("parts heap before %.0f MB%n", used());
		long t = System.nanoTime(); final DefaultPartitionManager m = manager(true); final Partition root = m.attachModel(Model.id(-1, -1)); root.root();
		final Ids index = Ids.load(dir.resolve("ids.bin")); final Map<String, Long> sums = new HashMap<>();
		final Properties s = new Properties(); try (InputStream in = Files.newInputStream(dir.resolve("sums"))) { s.load(in); } s.forEach((k, v) -> sums.put((String) k, Long.parseLong((String) v)));
		final PartitionedProject p = new PartitionedProject(m, URI.createFileURI(dir.resolve("store").toString()), index);
		System.out.printf("parts open %.0f ms%n", (System.nanoTime() - t) / 1e6); System.out.printf("parts heap after open %.0f MB%n", used());
		final double[] parts = new double[3]; final List<Double> ms = new ArrayList<>(); final long w = written(), al = allocated(); long dirty = 0;
		for (int c = 0; c < commits; c++) {
			final ChangePackage cp = change(c); final long a = System.nanoTime(), b, d;
			try (DefaultEvictionManager.Operation op = m.operation()) {
				cp.apply(p); p.finish(); b = System.nanoTime();
				for (final Partition q : List.copyOf(m.partitions())) {
					if (!q.isLoaded() || !q.isDirty() || q == root) { continue; }
					final EObject e = q.root(); dirty++; sums.put(q.id(), PartChecksum.of(e, PartitionedProject::idOf));
					EcoreUtil.getAllProperContents(e, false).forEachRemaining(x -> index.set(PartitionedProject.idOf((EObject) x), q.id()));
				}
				d = System.nanoTime(); m.save();
			}
			final long f = System.nanoTime(); ms.add((f - a) / 1e6); parts[0] += (b - a) / 1e6; parts[1] += (d - b) / 1e6; parts[2] += (f - d) / 1e6;
		}
		report("parts", ms, parts, new String[] { "load and apply", "checksum and index", "save" }, written() - w, allocated() - al);
		System.out.printf("parts changed per commit %.1f, loaded now %d%n", dirty / (double) commits, m.partitions().stream().filter(Partition::isLoaded).count());
		System.out.printf("parts heap after commits %.0f MB%n", used());
		// everything once, part by part, checked against the sums kept during the commits
		t = System.nanoTime(); final Null o = new Null(); long total = 0; int n = 0, wrong = 0; double peak = 0;
		final List<String> all = new ArrayList<>(sums.keySet());
		for (final String id : all) {
			try (DefaultEvictionManager.Operation op = m.operation()) {
				final EObject e = p.getModelElement(mid(id)); e.eResource().save(o, null);
				final long x = PartChecksum.of(e, PartitionedProject::idOf); total += x; if (x != sums.get(id)) { wrong++; }
				n++; for (final Iterator<?> i = EcoreUtil.getAllProperContents(e, false); i.hasNext(); n++) { i.next(); }
			}
			peak = Math.max(peak, m.partitions().stream().filter(Partition::isLoaded).count());
		}
		System.out.printf("parts send all %.0f ms, %.1f MB, at most %.0f parts loaded, %d wrong sums%n", (System.nanoTime() - t) / 1e6, o.n / 1e6, peak, wrong);
		System.out.printf("RESULT %d elements, %x%n", n, total);
	}
}
