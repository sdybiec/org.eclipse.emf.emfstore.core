/*
 * Copyright (c) 2026 Bindery contributors.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.eclipse.emf.emfstore.migration.cambium;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.emf.ecore.EClass;
import org.eclipse.emf.ecore.EPackage;
import org.eclipse.emf.ecore.EStructuralFeature;

import com.humanfactor.emf.emodel.EModel;
import com.humanfactor.emf.emodel.EModelEvolution;
import com.humanfactor.emf.emodel.Migrator;
import com.humanfactor.emf.emodel.impl.MigratorImpl;
import com.humanfactor.emf.emodel.registry.IMigrator;
import com.humanfactor.emf.emodel.upgrade.EModelEvolutionModelUpgrader;
import com.humanfactor.emf.emodel.upgrade.copier.CopierMigrator;
import com.humanfactor.emf.emodel.upgrade.copier.NameMatchingVersionCopier;
import com.humanfactor.emf.upgrade.IModelUpgrader;
import com.humanfactor.emf.upgrade.ModelEvolutionException;

/**
 * Where Cambium's steps take a class or feature of one version in the newest version, as an operation that names a
 * feature needs. Each step maps through its copier when that is a
 * {@link NameMatchingVersionCopier}, which knows the step's renames; any other step keeps a name where the next
 * version has it.
 */
final class NameMapping {

	private final List<Step> steps;

	private NameMapping(List<Step> steps) {
		this.steps = steps;
	}

	/**
	 * @param upgrader the upgrader whose evolution has {@code fromNsURI}
	 * @return the mapping from {@code fromNsURI} to the newest version: by name only if {@code upgrader} isn't over a
	 *         Cambium evolution
	 * @throws ModelEvolutionException if the evolution has no path from {@code fromNsURI} to its newest version
	 */
	static NameMapping of(IModelUpgrader upgrader, String fromNsURI, EPackage newest) throws ModelEvolutionException {
		if (!(upgrader instanceof EModelEvolutionModelUpgrader evolutionUpgrader)) {
			return new NameMapping(List.of(new Step(newest, null)));
		}
		EModelEvolution evolution = evolutionUpgrader.getEvolution();
		String newestNsURI = upgrader.getMostRecentContentType();
		List<Step> steps = new ArrayList<>();
		EModel model = evolution.findEModel(fromNsURI);
		while (model != null && !newestNsURI.equals(model.getRootEPackage().getNsURI())) {
			Migrator migrator = model.getMigrator();
			EModel next = migrator == null ? null : migrator.getNextEModel();
			if (next == null) {
				throw new ModelEvolutionException("No step leads from " + model.getRootEPackage().getNsURI()
						+ " towards " + newestNsURI);
			}
			IMigrator stepMigrator = migrator instanceof MigratorImpl impl ? impl.getStepMigrator()
					: IMigrator.Registry.INSTANCE.getMigrator(model.getRootEPackage().getNsURI());
			NameMatchingVersionCopier copier = stepMigrator instanceof CopierMigrator copierMigrator
					&& copierMigrator.createCopier(next) instanceof NameMatchingVersionCopier nameMatching
							? nameMatching
							: null;
			steps.add(new Step(next.getRootEPackage().getEPackage(), copier));
			model = next;
		}
		if (model == null) {
			throw new ModelEvolutionException(fromNsURI + " is not in the evolution of " + newestNsURI);
		}
		return new NameMapping(List.copyOf(steps));
	}

	/** @return the class {@code source} becomes in the newest version, or {@code null} if a step drops it */
	EClass map(EClass source) {
		EClass mapped = source;
		for (Step step : steps) {
			mapped = step.map(mapped);
			if (mapped == null) {
				return null;
			}
		}
		return mapped;
	}

	/** @return the feature {@code source} becomes in the newest version, or {@code null} if a step drops it */
	EStructuralFeature map(EStructuralFeature source) {
		EStructuralFeature mapped = source;
		for (Step step : steps) {
			mapped = step.map(mapped);
			if (mapped == null) {
				return null;
			}
		}
		return mapped;
	}

	/** One step: its copier's mapping, or by name when it has no name-matching copier. */
	private record Step(EPackage target, NameMatchingVersionCopier copier) {

		EClass map(EClass source) {
			if (copier != null) {
				return copier.resolveTargetEClass(target, source);
			}
			return target.getEClassifier(source.getName()) instanceof EClass same ? same : null;
		}

		EStructuralFeature map(EStructuralFeature source) {
			if (copier != null) {
				return copier.resolveTargetFeature(target, source);
			}
			EClass targetClass = map(source.getEContainingClass());
			return targetClass == null ? null : targetClass.getEStructuralFeature(source.getName());
		}
	}
}
