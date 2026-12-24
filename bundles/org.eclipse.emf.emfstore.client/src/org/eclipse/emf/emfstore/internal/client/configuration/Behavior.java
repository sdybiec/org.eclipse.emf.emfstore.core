/*******************************************************************************
 * Copyright (c) 2012-2013 EclipseSource Muenchen GmbH and others.
 *
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Edgar Mueller, Maximilian Koegel - initial API and implementation
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.client.configuration;

import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.emf.common.command.Command;
import org.eclipse.emf.ecore.EObject;
import org.eclipse.emf.emfstore.client.ESServer;
import org.eclipse.emf.emfstore.client.handler.ESChecksumErrorHandler;
import org.eclipse.emf.emfstore.client.handler.ESOperationModifier;
import org.eclipse.emf.emfstore.client.provider.ESClientConfigurationProvider;
import org.eclipse.emf.emfstore.client.util.ESCopier;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionElement;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPoint;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPointException;
import org.eclipse.emf.emfstore.internal.client.model.ModelFactory;
import org.eclipse.emf.emfstore.internal.client.model.ServerInfo;
import org.eclipse.emf.emfstore.internal.client.model.Usersession;
import org.eclipse.emf.emfstore.internal.client.model.connectionmanager.KeyStoreManager;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.DefaultCopier;
import org.eclipse.emf.emfstore.internal.client.model.impl.api.ESServerImpl;
import org.eclipse.emf.emfstore.internal.client.model.util.ChecksumErrorHandler;
import org.eclipse.emf.emfstore.internal.client.model.util.WorkspaceUtil;
import org.eclipse.emf.emfstore.internal.server.merge.SlotMerge;
import org.eclipse.emf.emfstore.internal.server.model.versioning.operations.AbstractOperation;


/**
 * Configuration options that influence the behavior of the client.
 *
 * @author emueller
 * @author ovonwesen
 * @author mkoegel
 */
public class Behavior {

	/**
	 * The checksum value that is used in case no checksum should be computed.
	 */
	public static final long NO_CHECKSUM = -1;

	/**
	 * Base identifier for all change recording related options.
	 */
	public static final String RESOURCE_OPTIONS_EXTENSION_POINT_NAME = "org.eclipse.emf.emfstore.client.changeRecordingOptions"; //$NON-NLS-1$

	/**
	 * Auto save option identifier.
	 */
	public static final String AUTO_SAVE_EXTENSION_POINT_ATTRIBUTE_NAME = "autoSave"; //$NON-NLS-1$

	/**
	 * Re-record option identifier.
	 */
	public static final String RERECORD_LOCAL_CHANGES_EXTENSION_POINT_ATTRIBUTE_NAME = "rerecordLocalChanges"; //$NON-NLS-1$

	/**
	 * 'Cut off incoming references' option identifier.
	 */
	public static final String CUT_OFF_INCOMING_CROSS_REFS_EXTENSION_POINT_ATTRIBUTE_NAME = "cutOffIncomingCrossReferences"; //$NON-NLS-1$

	/**
	 * 'Force commands' option identifier.
	 */
	public static final String FORCE_COMMANDS_EXTENSION_POINT_ATTRIBUTE_NAME = "forceCommands"; //$NON-NLS-1$

	/**
	 * 'Deny add cut elements to model elements feature' option identifier.
	 */
	public static final String DENY_ADD_CUT_ELEMENTS_TO_MODELELEMENTS_FEATURE_EXTENSION_POINT_ATTRIBUTE_NAME = "denyAddCutElementsToModelElements"; //$NON-NLS-1$

	/**
	 * Use in-memory change packages option identifier.
	 */
	public static final String USE_IN_MEMORY_CHANGE_PACKAGE = "useInMemoryChangePackage"; //$NON-NLS-1$

	/**
	 * Operation modifier option identifier.
	 */
	public static final String OPERATION_MODIFIER = "operationModifier"; //$NON-NLS-1$

	/**
	 * Copier option identifier.
	 */
	public static final String COPIER = "copier"; //$NON-NLS-1$

	/**
	 * Name of the attribute that sets what an update does about model changes it did not make.
	 */
	public static final String FOREIGN_CHANGES = "foreignChanges"; //$NON-NLS-1$

	/**
	 * System property consulted when no extension sets {@link #FOREIGN_CHANGES}.
	 */
	public static final String FOREIGN_CHANGES_PROPERTY = "emfstore.foreignChanges"; //$NON-NLS-1$

	/**
	 * Name of the attribute that keeps the undo history across sync.
	 */
	public static final String KEEP_UNDO_ACROSS_SYNC = "keepUndoAcrossSync"; //$NON-NLS-1$

	/**
	 * System property consulted when no extension sets {@link #KEEP_UNDO_ACROSS_SYNC}.
	 */
	public static final String KEEP_UNDO_ACROSS_SYNC_PROPERTY = "emfstore.keepUndoAcrossSync"; //$NON-NLS-1$

	/**
	 * System property that sets how an update merges local with incoming changes: {@code slots}, which is
	 * the default, or {@code operations}.
	 */
	public static final String MERGE_PROPERTY = "emfstore.merge"; //$NON-NLS-1$

	/**
	 * System property that sets what {@link MergeMode#SLOTS} does when both sides changed the order of the same list:
	 * {@code theirs-first}, {@code mine-first} or {@code report}.
	 */
	public static final String MERGE_ORDER_PROPERTY = "emfstore.merge.order"; //$NON-NLS-1$

	/**
	 * System property that sets what happens when elements of one list have the same key: {@code report}, which is
	 * the default, or {@code off}.
	 */
	public static final String DUPLICATE_KEYS_PROPERTY = "emfstore.duplicateKeys"; //$NON-NLS-1$

	/**
	 * What happens when elements of one list have the same key, see
	 * {@link org.eclipse.emf.emfstore.client.ESDuplicateKey}.
	 */
	public enum DuplicateKeyMode {
		/** Log them and tell the observers after an update and before a commit. */
		REPORT,
		/** Do not look for them. */
		OFF
	}

	/**
	 * How an update merges local with incoming changes.
	 */
	public enum MergeMode {
		/** Accept or reject whole operations, as EMFStore 1.9.0 does. */
		OPERATIONS,
		/** Merge each property of each element on its own, and report a conflict only where two changes really clash. */
		SLOTS
	}

	/**
	 * What an update does when code other than EMFStore changes the model while incoming or reverted
	 * operations are applied, for example a listener that reacts to a notification by changing the model.
	 * Such a change is neither recorded nor on the server, so it would otherwise surface later as a
	 * checksum error.
	 */
	public enum ForeignChangeMode {
		/** Fail the update right after the operation whose notification led to the change. */
		STRICT,
		/** Finish applying the incoming operations, then fail the update before the checksum. */
		REPORT,
		/** Do not look for such changes. */
		OFF
	}
	private static Boolean isAutoSaveActive;
	private static Boolean isRerecordingActive;
	private static Boolean isCutOffIncomingCrossReferencesActive;
	private static Boolean isForceCommandsActive;
	private static Boolean isDenyAddCutElementsToModelElementsFeatureActive;
	private static Boolean isUseMemoryChangePackageActive;
	private static ESOperationModifier operationModifier;
	private static List<ESCopier> copierList;
	private static ForeignChangeMode foreignChangeMode;
	private static Boolean keepUndoAcrossSync;
	private static MergeMode mergeMode;
	private static DuplicateKeyMode duplicateKeyMode;
	private static SlotMerge.OrderMode mergeOrder;
	private ESChecksumErrorHandler checksumErrorHandler;

	/**
	 * Whether to enable the automatic saving of the workspace.
	 * If disabled, performance improves vastly, but clients have to
	 * perform the saving of the workspace manually.
	 *
	 * @param enabled whether to enable auto save
	 */
	public void setAutoSave(boolean enabled) {
		isAutoSaveActive = Boolean.valueOf(enabled);
	}

	/**
	 * Whether auto-save is enabled.
	 *
	 * @return true, if auto-save is enabled, false otherwise
	 */
	public boolean isAutoSaveEnabled() {
		if (isAutoSaveActive == null) {
			isAutoSaveActive = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
				.getBoolean(
					AUTO_SAVE_EXTENSION_POINT_ATTRIBUTE_NAME, false);
		}
		return isAutoSaveActive;
	}

	/**
	 * Whether re-recording is enabled.
	 *
	 * @return <code>true</code>, if re-recording is enabled, <code>false</code> otherwise
	 */
	public Boolean isRerecordingActivated() {

		if (isRerecordingActive == null) {
			isRerecordingActive = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
				.getBoolean(RERECORD_LOCAL_CHANGES_EXTENSION_POINT_ATTRIBUTE_NAME, Boolean.TRUE);
		}

		return isRerecordingActive;
	}

	/**
	 * Whether incoming cross references should be cut off.
	 *
	 * @return {@link Boolean#TRUE}, if incoming cross references are cut off, {@link Boolean#FALSE} otherwise
	 */
	public Boolean isCutOffIncomingCrossReferencesActivated() {

		if (isCutOffIncomingCrossReferencesActive == null) {
			isCutOffIncomingCrossReferencesActive = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
				.getBoolean(CUT_OFF_INCOMING_CROSS_REFS_EXTENSION_POINT_ATTRIBUTE_NAME, Boolean.TRUE);
		}

		return isCutOffIncomingCrossReferencesActive;
	}

	/**
	 * Whether the usage of commands is enforced. Default is {@link Boolean#FALSE}.
	 *
	 * @return {@link Boolean#TRUE}, if usage of commands is enforced, {@link Boolean#FALSE} otherwise
	 */
	public Boolean isForceCommandsActived() {

		if (isForceCommandsActive == null) {
			isForceCommandsActive = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
				.getBoolean(FORCE_COMMANDS_EXTENSION_POINT_ATTRIBUTE_NAME, Boolean.FALSE);
		}

		return isForceCommandsActive;
	}

	/**
	 * Whether cut elements are added automatically as regular model elements by default.
	 *
	 * @return {@link Boolean#TRUE}, if cut elements are added automatically as regular elements, {@link Boolean#FALSE}
	 *         otherwise
	 */
	public Boolean isDenyAddCutElementsToModelElementsFeatureActived() {

		if (isDenyAddCutElementsToModelElementsFeatureActive == null) {
			isDenyAddCutElementsToModelElementsFeatureActive = new ESExtensionPoint(
				RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
					.getBoolean(DENY_ADD_CUT_ELEMENTS_TO_MODELELEMENTS_FEATURE_EXTENSION_POINT_ATTRIBUTE_NAME,
						Boolean.FALSE);
		}

		return isDenyAddCutElementsToModelElementsFeatureActive;
	}

	/**
	 * Whether the checksum check is active. If true, and checksum comparison fails, an {@link ESChecksumErrorHandler}
	 * will be active.
	 *
	 * @return true, if the checksum comparison is activated, false otherwise
	 */
	public boolean isChecksumCheckActive() {
		final ESExtensionPoint extensionPoint = new ESExtensionPoint(
			"org.eclipse.emf.emfstore.client.checksumErrorHandler"); //$NON-NLS-1$
		return extensionPoint.getBoolean("isActive", true); //$NON-NLS-1$
	}

	/**
	 * Returns the active {@link ESChecksumErrorHandler}. The default is {@link ChecksumErrorHandler#AUTOCORRECT}.
	 *
	 * @return the active checksum error handler
	 */
	public ESChecksumErrorHandler getChecksumErrorHandler() {

		if (checksumErrorHandler == null) {

			final ESExtensionPoint extensionPoint = new ESExtensionPoint(
				"org.eclipse.emf.emfstore.client.checksumErrorHandler"); //$NON-NLS-1$

			final ESExtensionElement elementWithHighestPriority = extensionPoint.getElementWithHighestPriority();

			if (elementWithHighestPriority != null) {
				final ESChecksumErrorHandler errorHandler = elementWithHighestPriority
					.getClass("errorHandler", //$NON-NLS-1$
						ESChecksumErrorHandler.class);

				if (errorHandler != null) {
					checksumErrorHandler = errorHandler;
				}
			}

			if (checksumErrorHandler == null) {
				checksumErrorHandler = ChecksumErrorHandler.CANCEL;
			}
		}

		return checksumErrorHandler;
	}

	/**
	 * Set the active {@link ESChecksumErrorHandler}.
	 *
	 * @param errorHandler
	 *            the error handler to be set
	 */
	public void setChecksumErrorHandler(ESChecksumErrorHandler errorHandler) {
		checksumErrorHandler = errorHandler;
	}

	/**
	 * What an update does about model changes made by other code while it applies operations.
	 * Set by the {@value #FOREIGN_CHANGES} attribute ({@code strict}, {@code report} or {@code off}),
	 * else by the {@value #FOREIGN_CHANGES_PROPERTY} system property; {@link ForeignChangeMode#REPORT}
	 * if neither is set.
	 *
	 * @return the mode
	 */
	public ForeignChangeMode getForeignChangeMode() {
		if (foreignChangeMode == null) {
			String configured = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
				.getAttribute(FOREIGN_CHANGES);
			if (configured == null) {
				configured = System.getProperty(FOREIGN_CHANGES_PROPERTY);
			}
			foreignChangeMode = parseForeignChangeMode(configured);
		}
		return foreignChangeMode;
	}

	/**
	 * Sets what an update does about model changes made by other code while it applies operations.
	 *
	 * @param mode the mode, or {@code null} to go back to the configured one
	 */
	public void setForeignChangeMode(ForeignChangeMode mode) {
		foreignChangeMode = mode;
	}

	/**
	 * Whether the editing domain's undo history survives update, commit and sync. Set by the
	 * {@value #KEEP_UNDO_ACROSS_SYNC} attribute, else by the {@value #KEEP_UNDO_ACROSS_SYNC_PROPERTY} system
	 * property; {@code false} if neither is set, which clears the history after each update and commit as upstream
	 * EMFStore does.
	 *
	 * @return whether the undo history is kept
	 */
	public boolean isKeepUndoAcrossSync() {
		if (keepUndoAcrossSync == null) {
			String configured = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
				.getAttribute(KEEP_UNDO_ACROSS_SYNC);
			if (configured == null) {
				configured = System.getProperty(KEEP_UNDO_ACROSS_SYNC_PROPERTY);
			}
			keepUndoAcrossSync = Boolean.valueOf(configured != null && Boolean.parseBoolean(configured.trim()));
		}
		return keepUndoAcrossSync.booleanValue();
	}

	/**
	 * Sets whether the editing domain's undo history survives update, commit and sync.
	 *
	 * @param keep whether to keep it, or {@code null} to go back to the configured setting
	 */
	public void setKeepUndoAcrossSync(Boolean keep) {
		keepUndoAcrossSync = keep;
	}

	/**
	 * How an update merges local with incoming changes. Set by the {@value #MERGE_PROPERTY} system property;
	 * {@link MergeMode#SLOTS} if it is not set.
	 *
	 * @return the mode
	 */
	public MergeMode getMergeMode() {
		if (mergeMode == null) {
			mergeMode = parse(MergeMode.class, MERGE_PROPERTY, MergeMode.SLOTS);
		}
		return mergeMode;
	}

	/**
	 * Sets how an update merges local with incoming changes.
	 *
	 * @param mode the mode, or {@code null} to go back to the configured one
	 */
	public void setMergeMode(MergeMode mode) {
		mergeMode = mode;
	}

	/**
	 * What happens when elements of one list have the same key. Set by the {@value #DUPLICATE_KEYS_PROPERTY} system
	 * property; {@link DuplicateKeyMode#REPORT} if it is not set.
	 *
	 * @return the mode
	 */
	public DuplicateKeyMode getDuplicateKeyMode() {
		if (duplicateKeyMode == null) {
			duplicateKeyMode = parse(DuplicateKeyMode.class, DUPLICATE_KEYS_PROPERTY, DuplicateKeyMode.REPORT);
		}
		return duplicateKeyMode;
	}

	/**
	 * Sets what happens when elements of one list have the same key.
	 *
	 * @param mode the mode, or {@code null} to go back to the configured one
	 */
	public void setDuplicateKeyMode(DuplicateKeyMode mode) {
		duplicateKeyMode = mode;
	}

	/**
	 * What {@link MergeMode#SLOTS} does when both sides changed the order of the same list. Set by the
	 * {@value #MERGE_ORDER_PROPERTY} system property; their order comes first if it is not set.
	 *
	 * @return the mode
	 */
	public SlotMerge.OrderMode getMergeOrder() {
		if (mergeOrder == null) {
			mergeOrder = parse(SlotMerge.OrderMode.class, MERGE_ORDER_PROPERTY, SlotMerge.OrderMode.THEIRS_FIRST);
		}
		return mergeOrder;
	}

	/**
	 * Sets what {@link MergeMode#SLOTS} does when both sides changed the order of the same list.
	 *
	 * @param mode the mode, or {@code null} to go back to the configured one
	 */
	public void setMergeOrder(SlotMerge.OrderMode mode) {
		mergeOrder = mode;
	}

	private static <T extends Enum<T>> T parse(Class<T> type, String property, T defaultValue) {
		final String value = System.getProperty(property);
		if (value == null || value.trim().length() == 0) {
			return defaultValue;
		}
		try {
			return Enum.valueOf(type, value.trim().replace('-', '_').toUpperCase(Locale.ROOT));
		} catch (final IllegalArgumentException e) {
			WorkspaceUtil.logWarning(MessageFormat.format("Unknown value ''{0}'' for {1}; using {2}", value, property, //$NON-NLS-1$
				defaultValue), e);
			return defaultValue;
		}
	}

	private static ForeignChangeMode parseForeignChangeMode(String value) {
		if (value == null || value.trim().length() == 0) {
			return ForeignChangeMode.REPORT;
		}
		try {
			return ForeignChangeMode.valueOf(value.trim().toUpperCase(Locale.ROOT));
		} catch (final IllegalArgumentException e) {
			return ForeignChangeMode.REPORT;
		}
	}

	/**
	 * Whether the in-memory change package should be used.
	 *
	 * @return {@code true}, if the in-memory change package should be used, {@code false} otherwise
	 */
	public boolean useInMemoryChangePackage() {
		if (isUseMemoryChangePackageActive == null) {
			final ESExtensionPoint extensionPoint = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
				.setThrowException(true);
			try {
				isUseMemoryChangePackageActive = extensionPoint.getBoolean(USE_IN_MEMORY_CHANGE_PACKAGE, false);
			} catch (final ESExtensionPointException e) {
				isUseMemoryChangePackageActive = Boolean.getBoolean("emfstore.inMemoryChangePackage"); //$NON-NLS-1$
			}
		}
		return isUseMemoryChangePackageActive;
	}

	/**
	 * Returns the operation modifier.
	 *
	 * @return the operation modifier in use
	 */
	public ESOperationModifier getOperationModifier() {
		if (operationModifier == null) {
			final ESOperationModifier modifier = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME)
				.getClass(OPERATION_MODIFIER, ESOperationModifier.class);
			if (modifier == null) {
				operationModifier = new ESOperationModifier() {
					// return operations unaltered
					public List<AbstractOperation> modify(List<AbstractOperation> operations, Command command) {
						return operations;
					}
				};
			} else {
				operationModifier = modifier;
			}
		}

		return operationModifier;
	}

	/**
	 * Returns the copier that is used to copy {@link EObject}s.
	 *
	 * @param eObject the {@link EObject} to be copied
	 *
	 * @return the copier
	 */
	public ESCopier getESCopierFor(EObject eObject) {
		if (copierList == null) {
			copierList = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT_NAME).getClasses(COPIER, ESCopier.class);
		}

		ESCopier selectedCopier = new DefaultCopier();
		final int maxPriority = -1;
		for (final ESCopier copier : copierList) {
			if (copier.shouldHandle(eObject) > maxPriority) {
				selectedCopier = copier;
			}
		}

		return selectedCopier;
	}

	/**
	 * Get the default server info.
	 *
	 * @return server info
	 */
	public List<ServerInfo> getDefaultServerInfos() {
		final ESClientConfigurationProvider provider = new ESExtensionPoint(
			"org.eclipse.emf.emfstore.client.defaultConfigurationProvider") //$NON-NLS-1$
				.getClass("providerClass", //$NON-NLS-1$
					ESClientConfigurationProvider.class);
		final ArrayList<ServerInfo> result = new ArrayList<ServerInfo>();
		if (provider != null) {
			final List<ESServer> defaultServerInfos = provider.getDefaultServerInfos();

			for (final ESServer server : defaultServerInfos) {
				result.add(((ESServerImpl) server).toInternalAPI());
			}

			return result;
		}
		result.add(getLocalhostServerInfo());
		return result;
	}

	private ServerInfo getLocalhostServerInfo() {
		final ServerInfo serverInfo = ModelFactory.eINSTANCE.createServerInfo();
		serverInfo.setName("Localhost Server"); //$NON-NLS-1$
		serverInfo.setPort(8080);
		serverInfo.setUrl("localhost"); //$NON-NLS-1$
		serverInfo.setCertificateAlias(KeyStoreManager.DEFAULT_CERTIFICATE);

		final Usersession superUsersession = ModelFactory.eINSTANCE.createUsersession();
		superUsersession.setServerInfo(serverInfo);
		superUsersession.setPassword("super"); //$NON-NLS-1$
		superUsersession.setSavePassword(true);
		superUsersession.setUsername("super"); //$NON-NLS-1$
		serverInfo.setLastUsersession(superUsersession);

		return serverInfo;
	}

}
