/*******************************************************************************
 * Copyright (c) 2008-2011 Chair for Applied Software Engineering,
 * Technische Universitaet Muenchen.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License v1.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-v10.html
 *
 * Contributors:
 * Otto von Wesendonk, Maximilian Koegel - initial API and implementation
 * Johannes Faltermeier - adaptions for independent storage
 ******************************************************************************/
package org.eclipse.emf.emfstore.internal.server;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.TimeZone;

import org.eclipse.core.runtime.Platform;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPoint;
import org.eclipse.emf.emfstore.common.extensionpoint.ESExtensionPointException;
import org.eclipse.emf.emfstore.internal.common.ChecksumTimeZone;
import org.eclipse.emf.emfstore.internal.common.model.util.ModelUtil;
import org.eclipse.emf.emfstore.internal.server.connection.http.WireFormat;
import org.eclipse.emf.emfstore.internal.server.startup.PostStartupListener;
import org.eclipse.emf.emfstore.internal.server.startup.StartupListener;
import org.eclipse.emf.emfstore.server.ESLocationProvider;
import org.eclipse.emf.emfstore.server.auth.ESAuthenticationControlType;
import org.eclipse.emf.emfstore.server.auth.ESPasswordHashGenerator.ESHashAndSalt;
import org.eclipse.emf.emfstore.server.auth.ESProjectAdminPrivileges;
import org.osgi.framework.Bundle;


/**
 * Represents the current server configuration.
 *
 * @author koegel
 * @author wesendon
 * @author jfaltermeier
 */
public final class ServerConfiguration {

	/**
	 * Name of EMFStore properties file.
	 */
	public static final String ES_PROPERTIES = "es.properties"; //$NON-NLS-1$

	private static final String RESOURCE_OPTIONS_EXTENSION_POINT = "org.eclipse.emf.emfstore.server.resourceOptions"; //$NON-NLS-1$
	private static final String SERVER_USE_FILEBASED_CHANGEPACKAGE = "useFileBasedChangePackage"; //$NON-NLS-1$
	private static final String SAVE_PROJECT_STATE_ON_TAG = "saveProjectStateOnTag"; //$NON-NLS-1$

	private static final String CHECKSUM_KEY = "org.eclipse.emf.emfstore.server.computeChecksum"; //$NON-NLS-1$

	private static final String SERVER_BUNDLE_KEY = "org.eclipse.emf.emfstore.server"; //$NON-NLS-1$

	private static final String LOCATION_PROVIDER_KEY = "org.eclipse.emf.emfstore.server.locationProvider"; //$NON-NLS-1$

	/**
	 * Constant for the name of the Resource Storage Property.
	 */
	public static final String RESOURCE_STORAGE = "emfstore.persistence.resourceStorage"; //$NON-NLS-1$

	/**
	 * RMI encryption property, possible values are true and false.
	 */
	public static final String RMI_ENCRYPTION = "emfstore.connection.rmi.encryption"; //$NON-NLS-1$

	/**
	 * Default RMI encryption property value.
	 */
	public static final String RMI_ENCRYPTION_DEFAULT = "true"; //$NON-NLS-1$

	/**
	 * Port the server listens on. A system property of the same name takes precedence over the server configuration.
	 */
	public static final String PORT = "emfstore.connection.port"; //$NON-NLS-1$

	/**
	 * Port key of servers configured before the fork removed XML-RPC. Read when {@link #PORT} is not set.
	 */
	public static final String LEGACY_PORT = "emfstore.connection.xmlrpc.port"; //$NON-NLS-1$

	/**
	 * Default value for {@link #PORT}.
	 */
	public static final String PORT_DEFAULT = "8080"; //$NON-NLS-1$

	/**
	 * Returns the port the server listens on, from {@link #PORT}, else {@link #LEGACY_PORT}, else
	 * {@link #PORT_DEFAULT}.
	 *
	 * @return the port
	 */
	public static int getPort() {
		String value = System.getProperty(PORT);
		if (value == null) {
			value = getProperties().getProperty(PORT);
		}
		if (value == null) {
			value = getProperties().getProperty(LEGACY_PORT, PORT_DEFAULT);
		}
		try {
			return Integer.parseInt(value.trim());
		} catch (final NumberFormatException ex) {
			return Integer.parseInt(PORT_DEFAULT);
		}
	}

	/**
	 * Server property with the gzip level, 0 to 9, for answers to clients that do not ask for a level. 0 sends
	 * answers uncompressed.
	 */
	public static final String COMPRESSION = "emfstore.connection.http.compression"; //$NON-NLS-1$

	/**
	 * Returns the gzip level from {@link #COMPRESSION} as a system property or in the server's properties, else 6.
	 * An invalid value is logged and ignored.
	 *
	 * @return the level, 0 to 9
	 */
	public static int getCompressionLevel() {
		String value = System.getProperty(COMPRESSION);
		if (value == null) {
			value = getProperties().getProperty(COMPRESSION);
		}
		if (value == null) {
			return WireFormat.DEFAULT_COMPRESSION;
		}
		final Integer level = WireFormat.parseCompression(value, 0);
		if (level == null) {
			ModelUtil.logWarning("Ignoring invalid " + COMPRESSION + ": " + value); //$NON-NLS-1$ //$NON-NLS-2$
			return WireFormat.DEFAULT_COMPRESSION;
		}
		return level.intValue();
	}

	/**
	 * Server property with the gzip level, 0 to 9, for stored changes and project states. 0 stores them uncompressed.
	 */
	public static final String STORAGE_COMPRESSION = "emfstore.persistence.compression"; //$NON-NLS-1$

	/**
	 * Returns the gzip level from {@link #STORAGE_COMPRESSION} as a system property or in the server's properties. It
	 * applies to what is written. What is stored can be read either way.
	 * <p>
	 * Without the setting it is 0, because servers up to 2.16.3 can't read compressed files: whoever installs this version
	 * on existing data can go back until they decide otherwise.
	 *
	 * @return the level, 0 to 9
	 */
	public static int getStorageCompression() {
		final String value = getAdminSetting(STORAGE_COMPRESSION, "0"); //$NON-NLS-1$
		final Integer level = WireFormat.parseCompression(value, 0);
		if (level == null) {
			ModelUtil.logWarning("Ignoring invalid " + STORAGE_COMPRESSION + ": " + value); //$NON-NLS-1$ //$NON-NLS-2$
			return 0;
		}
		return level.intValue();
	}

	/**
	 * Property for the time zone in which dates are written to compute checksums, such as {@code America/New_York}.
	 */
	public static final String CHECKSUM_TIME_ZONE = "emfstore.checksum.timezone"; //$NON-NLS-1$

	/**
	 * Returns the time zone from {@link #CHECKSUM_TIME_ZONE} as a system property or in the server's properties, else
	 * that of the computer. Stored checksums are only right in the time zone they were computed in.
	 *
	 * @return the time zone
	 * @throws IllegalArgumentException if the value isn't a time zone
	 */
	public static TimeZone getChecksumTimeZone() {
		String id = System.getProperty(CHECKSUM_TIME_ZONE);
		if (id == null) {
			id = getProperties().getProperty(CHECKSUM_TIME_ZONE);
		}
		if (id == null || id.isBlank()) {
			return TimeZone.getDefault();
		}
		final TimeZone zone = ChecksumTimeZone.find(id.trim());
		if (zone == null) {
			throw new IllegalArgumentException(
				"Unknown time zone in " + CHECKSUM_TIME_ZONE + ": " + id + ". Use a name such as America/New_York."); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		}
		return zone;
	}

	/**
	 * Property for the largest request, in bytes after decompression, that a logged in user may send. A commit or a
	 * shared project is one request.
	 */
	public static final String MAX_REQUEST_SIZE = "emfstore.connection.maxrequestsize"; //$NON-NLS-1$

	/**
	 * Returns the largest request a logged in user may send.
	 *
	 * @return the number of bytes after decompression; 0 for no limit, which is the default
	 */
	public static long getMaxRequestSize() {
		final String value = getProperties().getProperty(MAX_REQUEST_SIZE);
		if (value == null || value.trim().isEmpty()) {
			return 0;
		}
		try {
			return Math.max(0, Long.parseLong(value.trim()));
		} catch (final NumberFormatException ex) {
			ModelUtil.logWarning("Ignoring the unknown value of " + MAX_REQUEST_SIZE + ": " + value, ex); //$NON-NLS-1$ //$NON-NLS-2$
			return 0;
		}
	}

	/**
	 * Default name of server keystore file.
	 */
	public static final String SERVER_KEYSTORE_FILE = "emfstoreServer.keystore"; //$NON-NLS-1$

	/**
	 * Password of keystore, in which the certificate for rmi encryption and
	 * password decryption is saved.
	 *
	 * @see #KEYSTORE_ALIAS
	 */
	public static final String KEYSTORE_PASSWORD = "emfstore.keystore.password"; //$NON-NLS-1$

	/**
	 * Default keystore password.
	 */
	public static final String KEYSTORE_PASSWORD_DEFAULT = "123456"; // av374tb$VBGGtrgwa7tosdfa"; //$NON-NLS-1$

	/**
	 * Alias for certificate in keystore.
	 *
	 * @see #KEYSTORE_PASSWORD
	 */
	public static final String KEYSTORE_ALIAS = "emfstore.keystore.alias"; //$NON-NLS-1$

	/**
	 * Alias of the key that the server uses next. The server tells clients about its certificate.
	 */
	public static final String KEYSTORE_NEXT_ALIAS = "emfstore.keystore.alias.next"; //$NON-NLS-1$

	/**
	 * Default alias, intentioned for developers.
	 */
	public static final String KEYSTORE_ALIAS_DEFAULT = "testkeygeneratedbyotto"; //$NON-NLS-1$

	/**
	 * Type of server certificate used for encryption.
	 */
	public static final String KEYSTORE_CERTIFICATE_TYPE = "emfstore.keystore.certificate.type"; //$NON-NLS-1$

	/**
	 * Default certificate.
	 */
	public static final String KEYSTORE_CERTIFICATE_TYPE_DEFAULT = "SunX509"; //$NON-NLS-1$

	/**
	 * Type of cipher algorithm used for encryption.
	 */
	public static final String KEYSTORE_CIPHER_ALGORITHM = "emfstore.keystore.cipher.algorithm"; //$NON-NLS-1$

	/**
	 * Default cipher algorithm.
	 */
	public static final String KEYSTORE_CIPHER_ALGORITHM_DEFAULT = "RSA"; //$NON-NLS-1$

	/**
	 * Property for projectstate persistence policy in versions. Possible values
	 * are <b>lastVersionOnly</b> and <b>everyVersion</b>. If you don't have
	 * every project state the server has to recalulate certain revisions if
	 * requested. On the other side saving every project state is quite
	 * redundant.
	 */
	public static final String PROJECTSTATE_VERSION_PERSISTENCE = "emfstore.persistence.version.projectstate"; //$NON-NLS-1$

	/**
	 * Only the project state from the first and last version is stored, the
	 * other states are calculated by the changes.
	 */
	public static final String PROJECTSTATE_VERSION_PERSISTENCE_FIRSTANDLASTVERSIONONLY = "firstAndLastVersionOnly"; //$NON-NLS-1$

	/**
	 * The projectstate of every x versions will be stored. This is used to save
	 * memory. Use x=1 to save every version.
	 */
	public static final String PROJECTSTATE_VERSION_PERSISTENCE_EVERYXVERSIONS = "everyXVersion"; //$NON-NLS-1$

	/**
	 * Property for the count of versions, needed by the everyXVersion policy.
	 */
	public static final String PROJECTSTATE_VERSION_PERSISTENCE_EVERYXVERSIONS_X = "emfstore.persistence.version.projectstate.everyxversions"; //$NON-NLS-1$

	/**
	 * Default value for the everyXVersion policy.
	 */
	public static final String PROJECTSTATE_VERSION_PERSISTENCE_EVERYXVERSIONS_X_DEFAULT = "1"; //$NON-NLS-1$

	/**
	 * Default value for projectstate persistence policy in versions.
	 */
	public static final String PROJECTSPACE_VERSION_PERSISTENCE_DEFAULT = PROJECTSTATE_VERSION_PERSISTENCE_EVERYXVERSIONS;

	/**
	 * Property for timeout time of a user session.
	 */
	public static final String SESSION_TIMEOUT = "emfstore.accesscontrol.session.timeout"; //$NON-NLS-1$

	/**
	 * Default timeout (= 30 minutes).
	 */
	public static final String SESSION_TIMEOUT_DEFAULT = "1800000"; //$NON-NLS-1$

	/**
	 * Property for how long a project lease lasts unless renewed, in milliseconds.
	 *
	 * @since 2.0
	 */
	public static final String LEASE_DURATION = "emfstore.lease.duration"; //$NON-NLS-1$

	/**
	 * Default lease duration (= 30 seconds).
	 *
	 * @since 2.0
	 */
	public static final String LEASE_DURATION_DEFAULT = "30000"; //$NON-NLS-1$

	/** How many versions that had to be assembled from a saved project and later changes are kept in memory. */
	public static final String ASSEMBLED_VERSIONS_MAX = "emfstore.persistence.version.cache"; //$NON-NLS-1$
	/** Default of {@link #ASSEMBLED_VERSIONS_MAX}. */
	public static final String ASSEMBLED_VERSIONS_MAX_DEFAULT = "8"; //$NON-NLS-1$

	/** How many clients at once can wait for news about projects. */
	public static final String EVENTS_MAX = "emfstore.events.maxStreams"; //$NON-NLS-1$
	/** Default of {@link #EVENTS_MAX}. */
	public static final String EVENTS_MAX_DEFAULT = "256"; //$NON-NLS-1$

	/** After how many milliseconds a waiting client hears from the server, and its access is checked again. */
	public static final String EVENTS_HEARTBEAT = "emfstore.events.heartbeat"; //$NON-NLS-1$
	/** Default of {@link #EVENTS_HEARTBEAT}. A client gives up after three times as long. */
	public static final String EVENTS_HEARTBEAT_DEFAULT = "20000"; //$NON-NLS-1$

	/** The port of the interface for web clients. There is none if it is not set. */
	public static final String WEB_PORT = "emfstore.web.port"; //$NON-NLS-1$

	/** The address the interface for web clients listens on. */
	public static final String WEB_ADDRESS = "emfstore.web.address"; //$NON-NLS-1$

	/** By default only this machine reaches the interface for web clients. */
	public static final String WEB_ADDRESS_DEFAULT = "127.0.0.1"; //$NON-NLS-1$

	/** The sites whose pages may use the interface for web clients, separated by commas. */
	public static final String WEB_ORIGINS = "emfstore.web.origins"; //$NON-NLS-1$

	/**
	 * Which order a list gets when a web client and somebody else both changed it: THEIRS_FIRST (the default),
	 * MINE_FIRST or REPORT, as in the client's setting <code>emfstore.merge.order</code>.
	 */
	public static final String WEB_MERGE_ORDER = "emfstore.web.merge.order"; //$NON-NLS-1$

	/** The port of the administration interface. There is none if it is not set. */
	public static final String ADMIN_PORT = "emfstore.admin.port"; //$NON-NLS-1$

	/** The address the administration interface listens on. */
	public static final String ADMIN_ADDRESS = "emfstore.admin.address"; //$NON-NLS-1$

	/** By default only this machine reaches the administration interface. */
	public static final String ADMIN_ADDRESS_DEFAULT = "127.0.0.1"; //$NON-NLS-1$

	/** The names of users, separated by commas, who may operate the server without being its administrators. */
	public static final String ADMIN_OPERATORS = "emfstore.admin.operators"; //$NON-NLS-1$

	/** The folder for backups; <code>backups</code> in the server's folder if it is not set. */
	public static final String ADMIN_BACKUP_FOLDER = "emfstore.admin.backup.folder"; //$NON-NLS-1$

	/** When the server backs itself up every day, such as <code>02:15</code>, or several times separated by commas. */
	public static final String ADMIN_BACKUP_TIME = "emfstore.admin.backup.time"; //$NON-NLS-1$

	/** How many backups the server keeps when it makes one by itself. */
	public static final String ADMIN_BACKUP_KEEP = "emfstore.admin.backup.keep"; //$NON-NLS-1$

	/** The password that new backups are encrypted with. */
	public static final String ADMIN_BACKUP_PASSWORD = "emfstore.admin.backup.password"; //$NON-NLS-1$

	/** How many days a deleted project stays in the trash; 0 if it is deleted at once. */
	public static final String TRASH_KEEP_DAYS = "emfstore.trash.keepDays"; //$NON-NLS-1$

	/** By default a deleted project can be restored for a month. */
	public static final String TRASH_KEEP_DAYS_DEFAULT = "30"; //$NON-NLS-1$

	/** How many megabytes have to be free for the server to accept changes; 0 if it always does. */
	public static final String DISK_MIN_FREE = "emfstore.disk.minFree"; //$NON-NLS-1$

	/** The default for {@link #DISK_MIN_FREE}. */
	public static final String DISK_MIN_FREE_DEFAULT = "100"; //$NON-NLS-1$

	/** How long a server that is told to stop waits for running changes, in milliseconds. */
	public static final String SHUTDOWN_WAIT = "emfstore.shutdown.wait"; //$NON-NLS-1$

	/** The default for {@link #SHUTDOWN_WAIT}. */
	public static final String SHUTDOWN_WAIT_DEFAULT = "5000"; //$NON-NLS-1$

	/**
	 * Returns a setting for administration. A system property of the same name wins over the configuration file.
	 *
	 * @param name the setting
	 * @param defaultValue the value if it is not set or blank
	 * @return the value
	 */
	public static String getAdminSetting(String name, String defaultValue) {
		final String value = System.getProperty(name, getProperties().getProperty(name));
		return value == null || value.isBlank() ? defaultValue : value.trim();
	}

	/**
	 * Property for how long a commit made without a lease waits in line for the project, in milliseconds.
	 *
	 * @since 2.0
	 */
	public static final String LEASE_COMMIT_WAIT = "emfstore.lease.commitWait"; //$NON-NLS-1$

	/**
	 * Default wait of a commit made without a lease (= 2 minutes).
	 *
	 * @since 2.0
	 */
	public static final String LEASE_COMMIT_WAIT_DEFAULT = "120000"; //$NON-NLS-1$
	/**
	 * Property for the super user.
	 */
	public static final String SUPER_USER = "emfstore.accesscontrol.authentication.superuser"; //$NON-NLS-1$

	/**
	 * Default super user name.
	 */
	public static final String SUPER_USER_DEFAULT = "super"; //$NON-NLS-1$

	/**
	 * Property for the super user's password.
	 */
	public static final String SUPER_USER_PASSWORD = "emfstore.accesscontrol.authentication.superuser.password"; //$NON-NLS-1$

	/**
	 * Property for the super user's password hash.
	 */
	public static final String SUPER_USER_PASSWORD_HASH = "emfstore.accesscontrol.authentication.superuser.password.hash"; //$NON-NLS-1$

	/**
	 * Property for the super user's password salt.
	 */
	public static final String SUPER_USER_PASSWORD_SALT = "emfstore.accesscontrol.authentication.superuser.password.salt"; //$NON-NLS-1$


	/**
	 * Property for authentication policy used by server. E.g. ldap or property
	 * file.
	 */
	public static final String AUTHENTICATION_POLICY = "emfstore.accesscontrol.authentication.policy"; //$NON-NLS-1$

	/**
	 * Beginning tag of every LDAP property.
	 */
	public static final String AUTHENTICATION_LDAP_PREFIX = "emfstore.accesscontrol.authentication.ldap"; //$NON-NLS-1$

	/**
	 * Ldap url.
	 */
	public static final String AUTHENTICATION_LDAP_URL = "url"; //$NON-NLS-1$

	/**
	 * LDAP user authentication key.
	 */
	public static final String AUTHENTICATION_LDAP_AUTHUSER = "authuser"; //$NON-NLS-1$

	/**
	 * LDAP password authentication key.
	 */
	public static final String AUTHENTICATION_LDAP_AUTHPASS = "authpass"; //$NON-NLS-1$

	/**
	 * Ldap base.
	 */
	public static final String AUTHENTICATION_LDAP_BASE = "base"; //$NON-NLS-1$

	/**
	 * Searchdn for ldap.
	 */
	public static final String AUTHENTICATION_LDAP_SEARCHDN = "searchdn"; //$NON-NLS-1$

	/**
	 * Default authentication policy is simple property file aut.
	 */
	public static final ESAuthenticationControlType AUTHENTICATION_POLICY_DEFAULT = ESAuthenticationControlType.spfv;

	/**
	 * Path to property file for SPFV authentication.
	 */
	public static final String AUTHENTICATION_SPFV_FILEPATH = "emfstore.accesscontrol.authentication.spfv"; //$NON-NLS-1$

	/**
	 * Key for valid ciphers to be used with SSL.
	 */
	public static final String SSL_CIPHERS = "emfstore.ssl.ciphers"; //$NON-NLS-1$

	/**
	 * Property for loading startup listeners from extension point.
	 */
	public static final String LOAD_STARTUP_LISTENER = "emfstore.startup.loadlistener"; //$NON-NLS-1$

	/**
	 * Property for loading post startup listeners from extension point.
	 */
	public static final String LOAD_POST_STARTUP_LISTENER = "emfstore.startup.post.loadlistener"; //$NON-NLS-1$

	/**
	 * Default value for {@link #LOAD_STARTUP_LISTENER}.
	 */
	public static final String LOAD_STARTUP_LISTENER_DEFAULT = Boolean.TRUE.toString();

	/**
	 * Property name of accepted client versions. Enter the version's names or
	 * any, seperate multiple entries with {@link #MULTI_PROPERTY_SEPERATOR}.
	 */
	public static final String ACCEPTED_VERSIONS = "emfstore.acceptedversions"; //$NON-NLS-1$

	/**
	 * Allow any client version.
	 */
	public static final String ACCEPTED_VERSIONS_ANY = "any"; //$NON-NLS-1$

	/**
	 * Seperator for multiple properties. E.g. acceptedversions = 0.1,0.2
	 */
	public static final String MULTI_PROPERTY_SEPERATOR = ","; //$NON-NLS-1$

	/**
	 * Prefix for EMFStore Home Startup Argument.
	 */
	public static final String EMFSTORE_HOME = "-EMFStoreHome"; //$NON-NLS-1$

	/**
	 * Whether user names should be matched case insensitively.
	 */
	public static final String AUTHENTICATION_MATCH_USERS_IGNORE_CASE = "emfstore.accesscontrol.authentication.matchusers.ignorecase"; //$NON-NLS-1$

	/**
	 * Whether authenticated users (eg. by LDAP) should be created in the server workspace on-the-fly on login.
	 */
	public static final String AUTHENTICATION_CREATE_AUTHENTICATED_USERS = "emfstore.accesscontrol.authentication.createusers"; //$NON-NLS-1$

	private static final List<PostStartupListener> POST_STARTUP_LISTENERS = new ArrayList<PostStartupListener>();
	private static final List<StartupListener> STARTUP_LISTENERS = new ArrayList<StartupListener>();

	/**
	 * Project admin privilege property key.
	 */
	public static final String PROJECT_ADMIN_PRIVILEGES_KEY = "emfstore.accesscontrol.projectadmin"; //$NON-NLS-1$

	/**
	 * Property key for enabling the immediate rejection of further verify user attempts for a given user, if there have
	 * been multiple failed attempts in shorter periods than the given delay time. The delay is specified in ms.
	 */
	public static final String AUTHENTICATION_LOGIN_DELAY_FAILED_REQUESTS = "emfstore.accesscontrol.authentication.delay"; //$NON-NLS-1$

	/**
	 * Default value for {@link #AUTHENTICATION_LOGIN_DELAY_FAILED_REQUESTS_DEFAULT} of 1s.
	 */
	public static final String AUTHENTICATION_LOGIN_DELAY_FAILED_REQUESTS_DEFAULT = "1000"; //$NON-NLS-1$

	private static boolean testing;

	private static Properties properties;

	private ServerConfiguration() {
		// nothing to do
	}

	/**
	 * Return the configuration directory location.
	 *
	 * @return the dir path string
	 */
	public static String getConfDirectory() {
		final StringBuffer sb = new StringBuffer(getServerHome());
		sb.append("."); //$NON-NLS-1$
		sb.append(File.separatorChar);
		sb.append("conf"); //$NON-NLS-1$
		sb.append(File.separatorChar);
		return sb.toString();
	}

	@SuppressWarnings("serial")
	private static Map<ESProjectAdminPrivileges, Boolean> defaultPAPrivilegs = new LinkedHashMap<ESProjectAdminPrivileges, Boolean>() {
		{
			put(ESProjectAdminPrivileges.AssignRoleToOrgUnit, Boolean.TRUE);
			put(ESProjectAdminPrivileges.ChangeAssignmentsOfOrgUnits, Boolean.FALSE);
			put(ESProjectAdminPrivileges.ChangeUserPassword, Boolean.FALSE);
			put(ESProjectAdminPrivileges.CreateGroup, Boolean.FALSE);
			put(ESProjectAdminPrivileges.ShareProject, Boolean.FALSE);
			put(ESProjectAdminPrivileges.CreateUser, Boolean.FALSE);
			put(ESProjectAdminPrivileges.DeleteOrgUnit, Boolean.FALSE);
		}
	};

	/**
	 * Whether the {@link org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.ProjectAdminRole
	 * ProjectAdminRole} has the requested privilege.
	 *
	 * @param requestedPrivileg
	 *            the privilege that is requested
	 * @return {@code true}, if the
	 *         {@link org.eclipse.emf.emfstore.internal.server.model.accesscontrol.roles.ProjectAdminRole
	 *         ProjectAdminRole} has the right to perform
	 *         the requested privilege, {@code false} otherwise
	 */
	public static boolean isProjectAdminPrivileg(ESProjectAdminPrivileges requestedPrivileg) {
		final String[] definedPrivileges = ServerConfiguration.getSplittedProperty(PROJECT_ADMIN_PRIVILEGES_KEY);

		// key not present in config
		if (definedPrivileges == null) {
			return defaultPAPrivilegs.get(requestedPrivileg);
		}

		for (final String definedPrivileg : definedPrivileges) {
			final ESProjectAdminPrivileges privilege = ESProjectAdminPrivileges.valueOf(definedPrivileg);
			if (privilege.equals(requestedPrivileg)) {
				return true;
			}
		}

		return false;
	}

	/**
	 * Return the configuration file location.
	 *
	 * @return the file path string
	 */
	public static String getConfFile() {
		return getConfDirectory() + ES_PROPERTIES;
	}

	private static ESLocationProvider locationProvider;
	private static Boolean isChecksumComputationOnCommitActive;
	private static Boolean useFileBasedChangePackageOnServer;
	private static Boolean saveProjectStateOnTag;

	private static boolean migrateUserPasswords;

	/**
	 * Return the server home directory location.
	 *
	 * @return the dir path string
	 */
	public static String getServerHome() {
		final String workspaceDirectory = getLocationProvider().getWorkspaceDirectory();
		final File workspace = new File(workspaceDirectory);
		if (!workspace.exists()) {
			workspace.mkdirs();
		}
		if (!workspaceDirectory.endsWith(File.separator)) {
			return workspaceDirectory + File.separatorChar;
		}

		return workspaceDirectory;
	}

	/**
	 * Returns the registered {@link ESLocationProvider} or if not existent, the
	 * {@link org.eclipse.emf.emfstore.internal.server.DefaultServerWorkspaceLocationProvider}.
	 *
	 * @return workspace location provider
	 */
	public static synchronized ESLocationProvider getLocationProvider() {
		if (locationProvider == null) {
			// TODO EXPT PRIO
			try {
				locationProvider = new ESExtensionPoint(LOCATION_PROVIDER_KEY, true)
					.getClass("providerClass", ESLocationProvider.class); //$NON-NLS-1$
			} catch (final ESExtensionPointException e) {
				final String message = Messages.ServerConfiguration_No_Location_Provider;
				ModelUtil.logWarning(message);
			}

			if (locationProvider == null) {
				locationProvider = new DefaultServerWorkspaceLocationProvider();
			}
		}

		return locationProvider;
	}

	/**
	 * Gets startup parameter from {@link Platform#getApplicationArgs()} which
	 * are in the form of -[parameterkey]=[parametervalue].
	 *
	 * @param parameter
	 *            name of parameter key
	 * @return parameter as string or null
	 */
	public static String getStartArgument(String parameter) {
		for (final String arg : Platform.getApplicationArgs()) {
			if (arg.startsWith(parameter) && arg.length() > parameter.length()
				&& arg.charAt(parameter.length()) == '=') {
				return arg.substring(parameter.length() + 1, arg.length());
			}
		}
		return null;
	}

	/**
	 * Checks whether a parameter is set.
	 *
	 * @param parameter
	 *            checks existence of parameter
	 * @return boolean
	 */
	public static boolean isStartArgSet(String parameter) {
		for (final String arg : Platform.getApplicationArgs()) {
			if (arg.equals(parameter)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Default filepath for spfv authentication.
	 *
	 * @return path as string
	 */
	public static String getDefaultSPFVFilePath() {
		return getConfDirectory() + "user.properties"; //$NON-NLS-1$
	}

	/**
	 * Gets the server's properties.
	 *
	 * @return properties
	 */
	public static synchronized Properties getProperties() {
		if (properties == null) {
			properties = new Properties();
		}
		return properties;
	}

	/**
	 * This method calls {@link Properties#getProperty(String)} and splits the
	 * resulting string, using {@link #MULTI_PROPERTY_SEPERATOR}.
	 *
	 * @param property
	 *            property key
	 * @return String array or null
	 */
	public static String[] getSplittedProperty(String property) {
		final String result = getProperties().getProperty(property);
		return result == null ? null : splitProperty(result);
	}

	/**
	 * This method calls {@link Properties#getProperty(String, String)} and
	 * splits the resulting string, using {@link #MULTI_PROPERTY_SEPERATOR}.
	 *
	 * @param property
	 *            property key
	 * @param defaultValue
	 *            default value
	 * @return String array or null
	 */
	public static String[] getSplittedProperty(String property, String defaultValue) {
		final String result = getProperties().getProperty(property, defaultValue);
		return result == null ? null : splitProperty(result);
	}

	private static String[] splitProperty(String property) {
		final ArrayList<String> result = new ArrayList<String>();
		for (final String str : property.split(ServerConfiguration.MULTI_PROPERTY_SEPERATOR)) {
			result.add(str.trim());
		}
		return result.toArray(new String[result.size()]);
	}

	/**
	 * Sets the server's properties. All already contained properties will be set to the values before.
	 *
	 * @param prop
	 *            properties
	 */
	public static void setProperties(Properties prop) {
		setProperties(prop, true);
	}

	/**
	 * Sets the servers properties.
	 *
	 * @param prop The properties to set.
	 * @param keepExisting Keep already contained properties?
	 */
	public static void setProperties(Properties prop, boolean keepExisting) {
		final Properties beforeProperties = properties;
		properties = prop;
		if (keepExisting && beforeProperties != null) {
			properties.putAll(beforeProperties);
		}
	}

	/**
	 * Returns the path to the server's keystore.
	 *
	 * @return path to keystore
	 */
	public static String getServerKeyStorePath() {
		return getServerHome() + SERVER_KEYSTORE_FILE;
	}

	/**
	 * Get the server version as in the org.eclipse.emf.emfstore.internal.server manifest
	 * file.
	 *
	 * @return the server version number
	 */
	@SuppressWarnings("cast")
	public static String getServerVersion() {
		final Bundle emfStoreBundle = Platform.getBundle(SERVER_BUNDLE_KEY);
		final String emfStoreVersionString = (String) emfStoreBundle.getHeaders().get(
			org.osgi.framework.Constants.BUNDLE_VERSION);
		return emfStoreVersionString;
	}

	/**
	 * Determine if this is a release version or not.
	 *
	 * @return true if it is a release version
	 */
	public static boolean isReleaseVersion() {
		return !getServerVersion().endsWith("qualifier") && !isInternalReleaseVersion(); //$NON-NLS-1$
	}

	/**
	 * Determines if this is an internal release or not.
	 *
	 * @return true if it an internal release
	 */
	public static boolean isInternalReleaseVersion() {
		return getServerVersion().endsWith("internal"); //$NON-NLS-1$
	}

	/**
	 * @param testing
	 *            if server is running for testing
	 */
	public static void setTesting(boolean testing) {
		ServerConfiguration.testing = testing;
	}

	/**
	 * @return if server is running for testing
	 */
	public static boolean isTesting() {
		return testing;
	}

	/**
	 * Whether the server should compute a checksum for the project state when a
	 * commit has happened. If the server does compute a checksum it will be
	 * sent back to the client who then can check whether there are any
	 * differences between his and the server's project state.
	 *
	 * @return true, if the server does compute a checksum in case a commit has
	 *         happened, false otherwise
	 */
	public static boolean isComputeChecksumOnCommitActive() {
		if (isChecksumComputationOnCommitActive == null) {
			try {
				isChecksumComputationOnCommitActive = new ESExtensionPoint(
					CHECKSUM_KEY, true)
						.getBoolean("shouldComputeChecksumOnCommit"); //$NON-NLS-1$
			} catch (final ESExtensionPointException e) {
				final String message = Messages.ServerConfiguration_Default_Checksum_Behavior;
				ModelUtil.logWarning(message);
				isChecksumComputationOnCommitActive = true;
			}
		}

		return isChecksumComputationOnCommitActive;
	}

	/**
	 * @return <code>true</code> if change-packages may be persisted in a fragmented file-based format,
	 *         <code>false</code> otherwise
	 */
	public static boolean useFileBasedChangePackageOnServer() {
		if (useFileBasedChangePackageOnServer == null) {
			try {
				useFileBasedChangePackageOnServer = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT, true)
					.getBoolean(SERVER_USE_FILEBASED_CHANGEPACKAGE, false);
			} catch (final ESExtensionPointException e) {
				// if no resource option for the filebased changepackge could be found at the extension point
				// check for the "emfstore.server.fileBasedChangePackage" system property
				// if the property is absent as well, use false as the default
				useFileBasedChangePackageOnServer = Boolean.getBoolean("emfstore.server.fileBasedChangePackage"); //$NON-NLS-1$
			}
		}
		return useFileBasedChangePackageOnServer;
	}

	/**
	 * Returns the list of all {@link StartupListener}s.
	 *
	 * @return the List of all registered {@link StartupListener}.
	 */
	public static List<StartupListener> getStartupListeners() {
		return STARTUP_LISTENERS;
	}

	/**
	 * Adds a {@link StartupListener} to the list of {@link StartupListener} which gets notified on start of the
	 * EMFStore.
	 *
	 * @param listener
	 *            the {@link StartupListener} to add
	 */
	public static void addStartupListener(StartupListener listener) {
		STARTUP_LISTENERS.add(listener);
	}

	/**
	 * Returns the list of all {@link PostStartupListener}s.
	 *
	 * @return the List of all registered {@link PostStartupListener}.
	 */
	public static List<PostStartupListener> getPostStartupListeners() {
		return POST_STARTUP_LISTENERS;
	}

	/**
	 * Adds a {@link PostStartupListener} to the list of {@link PostStartupListener} which gets notified on start of the
	 * EMFStore.
	 *
	 * @param listener
	 *            the {@link PostStartupListener} to add
	 */

	public static void addPostStartupListener(PostStartupListener listener) {
		POST_STARTUP_LISTENERS.add(listener);
	}

	/**
	 * Whether the project state of a tagged version should be kept as a file.
	 *
	 * @return <code>true</code> if project state should be kept, <code>false</code> otherwise
	 */
	public static boolean createProjectStateOnTag() {
		if (saveProjectStateOnTag == null) {
			try {
				saveProjectStateOnTag = new ESExtensionPoint(RESOURCE_OPTIONS_EXTENSION_POINT, true)
					.getBoolean(SAVE_PROJECT_STATE_ON_TAG, false);
			} catch (final ESExtensionPointException e) {
				saveProjectStateOnTag = false;
			}
		}
		return saveProjectStateOnTag;
	}

	/**
	 * Sets {@link #isUserPasswordMigrationRequired()} to <code>true</code>.
	 */
	static void initUserVerifierMigration() {
		ServerConfiguration.migrateUserPasswords = true;
	}

	/**
	 *
	 * @return <code>true</code> if the super user password was migrated from clear text to hashed property. In this
	 *         case user verifiers should hash their user password as well. <code>false</code> if no migration is
	 *         needed.
	 */
	public static boolean isUserPasswordMigrationRequired() {
		return ServerConfiguration.migrateUserPasswords;
	}

	/**
	 * Stores the hash of a new super user password in the configuration file and removes a password in plain text.
	 *
	 * @param hashAndSalt
	 *            the hash
	 * @throws IOException if the file could not be written
	 */
	public static void storeSuperUserPassword(ESHashAndSalt hashAndSalt) throws IOException {
		final Map<String, String> changes = new LinkedHashMap<String, String>();
		changes.put(SUPER_USER_PASSWORD, null);
		changes.put(SUPER_USER_PASSWORD_HASH, hashAndSalt.getHash());
		changes.put(SUPER_USER_PASSWORD_SALT, hashAndSalt.getSalt());
		store(changes);
	}

	/**
	 * Changes values of the running configuration and of the configuration file, which afterwards only its owner can
	 * read.
	 *
	 * @param changes
	 *            the new values; <code>null</code> removes a value
	 * @throws IOException if the file could not be written; the running configuration has the new values all the same
	 */
	public static void store(Map<String, String> changes) throws IOException {
		for (final Map.Entry<String, String> change : changes.entrySet()) {
			if (change.getValue() == null) {
				getProperties().remove(change.getKey());
			} else {
				getProperties().setProperty(change.getKey(), change.getValue());
			}
		}
		PropertiesFile.update(new File(getConfFile()), changes);
	}

	/**
	 * @return how many versions that had to be assembled are kept in memory, 0 if none is
	 */
	public static int getMaxAssembledVersions() {
		return (int) getNumber(ASSEMBLED_VERSIONS_MAX, ASSEMBLED_VERSIONS_MAX_DEFAULT, 0, Integer.MAX_VALUE);
	}

	/**
	 * @return how many clients at once can wait for news about projects, 0 if none can
	 */
	public static int getMaxEventStreams() {
		return (int) getNumber(EVENTS_MAX, EVENTS_MAX_DEFAULT, 0, Integer.MAX_VALUE);
	}

	/**
	 * @return the time between two signs of life for clients that wait for news, in milliseconds
	 */
	public static long getEventHeartbeat() {
		return getNumber(EVENTS_HEARTBEAT, EVENTS_HEARTBEAT_DEFAULT, 10, Long.parseLong(EVENTS_HEARTBEAT_DEFAULT));
	}

	private static long getNumber(String name, String defaultValue, long minimum, long maximum) {
		final String value = getAdminSetting(name, defaultValue);
		try {
			return Math.min(maximum, Math.max(minimum, Long.parseLong(value)));
		} catch (final NumberFormatException ex) {
			ModelUtil.logWarning(name + " is not a number: " + value); //$NON-NLS-1$
			return Long.parseLong(defaultValue);
		}
	}
}
