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
import java.util.concurrent.CopyOnWriteArrayList;

import org.eclipse.emf.common.EMFPlugin;
import org.eclipse.emf.ecore.EPackage;

import com.humanfactor.emf.emodel.EModel;
import com.humanfactor.emf.emodel.EModelEvolution;
import com.humanfactor.emf.emodel.VersionedEPackageDescriptor;
import com.humanfactor.emf.emodel.registry.EModelExtensionReader;
import com.humanfactor.emf.emodel.upgrade.EModelEvolutionModelUpgrader;
import com.humanfactor.emf.upgrade.ContentTypeStatus;
import com.humanfactor.emf.upgrade.IModelUpgrader;
import com.humanfactor.emf.upgrade.ModelValidationException;

/**
 * The Cambium upgraders of an application's metamodels.
 * <p>
 * {@link #getDefault()} has one for each evolution in Cambium's global registry, which Cambium fills from its extension
 * points {@code emodel_evolution} and {@code emodel_migrator}. An application can add others with {@link #register}.
 */
public final class CambiumUpgraders {

	private static CambiumUpgraders instance;

	private final List<IModelUpgrader> upgraders = new CopyOnWriteArrayList<>();
	private boolean registryToRead;

	/** No upgraders yet. */
	public CambiumUpgraders() {
	}

	/** @return the shared upgraders: one for each evolution in Cambium's global registry, plus any registered */
	public static synchronized CambiumUpgraders getDefault() {
		if (instance == null) {
			instance = new CambiumUpgraders();
			instance.registryToRead = true;
		}
		return instance;
	}

	/**
	 * Adds an upgrader, asked after those already registered.
	 *
	 * @param upgrader the upgrader
	 */
	public void register(IModelUpgrader upgrader) {
		upgraders.add(upgrader);
	}

	/**
	 * Takes back {@link #register(IModelUpgrader)}.
	 *
	 * @param upgrader the upgrader
	 */
	public void unregister(IModelUpgrader upgrader) {
		upgraders.remove(upgrader);
	}

	/**
	 * What upgrading models of one version involves.
	 *
	 * @param upgrader the upgrader whose evolution has the version
	 * @param from the nsURI of the version
	 * @param to the nsURI of the newest version
	 */
	record Upgrade(IModelUpgrader upgrader, String from, String to) {
	}

	/** @return whether no upgrader is known, so nothing can need an upgrade */
	boolean isEmpty() {
		return upgraders().isEmpty();
	}

	/**
	 * Registers the packages of every version that an evolution describes, older ones included. Models are stored under
	 * the version they were saved in, so they can't be read without these.
	 */
	void registerVersions(EPackage.Registry registry) {
		for (IModelUpgrader upgrader : upgraders()) {
			if (upgrader instanceof EModelEvolutionModelUpgrader evolutionUpgrader) {
				for (EModel model : evolutionUpgrader.getEvolution().getModels()) {
					for (VersionedEPackageDescriptor descriptor : model.getDependentEPackages()) {
						EPackage ePackage = descriptor.getEPackage();
						if (ePackage != null && ePackage.getNsURI() != null
								&& !registry.containsKey(ePackage.getNsURI())) {
							registry.put(ePackage.getNsURI(), ePackage);
						}
					}
				}
			}
		}
	}

	/** @return the upgrade for {@code nsURI}, or {@code null} if it is current, or no evolution has it */
	// BEGIN SUPRESS CATCH EXCEPTION
	Upgrade find(String nsURI) {
		if (nsURI == null) {
			return null;
		}
		for (IModelUpgrader upgrader : upgraders()) {
			try {
				if (upgrader.classify(nsURI) == ContentTypeStatus.OLDER) {
					return new Upgrade(upgrader, nsURI, upgrader.getMostRecentContentType());
				}
			} catch (RuntimeException e) {
				// An upgrader that fails to classify is no answer; ask the next.
				continue;
			}
		}
		return null;
	}
	// END SUPRESS CATCH EXCEPTION

	/** @return Cambium's reason for a failure, which ends with the step that failed */
	static String failureDetail(Throwable cause) {
		if (cause instanceof ModelValidationException invalid && invalid.getDiagnostic() != null) {
			return "the upgraded model has validation problems, the first of "
					+ Math.max(1, invalid.getDiagnostic().getChildren().size()) + ": " + cause.getMessage();
		}
		String message = cause.getMessage();
		return message == null || message.isBlank() ? cause.getClass().getSimpleName() : message;
	}

	private synchronized List<IModelUpgrader> upgraders() {
		if (registryToRead) {
			registryToRead = false;
			if (EMFPlugin.IS_ECLIPSE_RUNNING) {
				EModelExtensionReader.readAll();
			}
			List<IModelUpgrader> registered = new ArrayList<>();
			for (String nsURI : List.copyOf(EModelEvolution.Registry.INSTANCE.keySet())) {
				EModelEvolution evolution = EModelEvolution.Registry.INSTANCE.getEModelEvolution(nsURI);
				if (evolution != null) {
					registered.add(new EModelEvolutionModelUpgrader(evolution));
				}
			}
			upgraders.addAll(0, registered);
		}
		return upgraders;
	}
}
