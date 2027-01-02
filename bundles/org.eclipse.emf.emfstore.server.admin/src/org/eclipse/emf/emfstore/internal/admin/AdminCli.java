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
package org.eclipse.emf.emfstore.internal.admin;

import java.io.BufferedReader;
import java.io.Console;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The command line for administrators of an EMFStore server. It needs only a Java runtime.
 */
public final class AdminCli {

	/** The exit code of a successful command. */
	public static final int OK = 0;
	/** The exit code if the command failed. */
	public static final int FAILED = 1;
	/** The exit code if the command was not understood. */
	public static final int USAGE = 2;

	private static final String HOME_VARIABLE = "EMFSTORE_SERVER_HOME"; //$NON-NLS-1$
	private static final String PASSWORD_VARIABLE = "EMFSTORE_ADMIN_PASSWORD"; //$NON-NLS-1$
	private static final String NEW_PASSWORD_VARIABLE = "EMFSTORE_NEW_PASSWORD"; //$NON-NLS-1$

	private static final String BACKUP_PASSWORD_VARIABLE = "EMFSTORE_ADMIN_BACKUP_PASSWORD"; //$NON-NLS-1$
	private static final String HELP = """
		Usage: java -jar org.eclipse.emf.emfstore.server.admin_VERSION.jar [OPTIONS] COMMAND

		Look
		  status                          what the server is doing
		  ready                           exit code 0 if the server accepts changes
		  projects                        projects with their latest version
		  users                           users with their roles
		  sessions                        who is logged in
		  leases                          which clients are syncing
		  storage                         what takes up space
		  trash                           deleted projects that can still be restored
		  check [PROJECT-ID|all] [--backup NAME|latest]
		                                  read every version of the projects on the server, or in a
		                                  backup; exit code 1 if something is damaged
		  audit [COUNT]                   the latest administrative actions

		Operate
		  maintenance on [--message TEXT] [--wait SECONDS]
		                                  refuse changes, after the running ones have finished
		  maintenance off                 accept changes again
		  backup [--keep COUNT]           back up the server, and delete all but the latest COUNT backups
		  backups                         list the backups
		  history-trim PROJECT-ID|all [--keep-days DAYS] [--keep-versions COUNT] [--force] [--yes]
		                                  tell what deleting the content of old versions frees, and
		                                  delete it with --yes; keeps 90 days if not said otherwise;
		                                  --force ignores users and branches that still need it
		  storage-convert PROJECT-ID|all  compress the stored files, or uncompress them, as the setting
		                                  emfstore.persistence.compression says; the server goes on
		                                  working meanwhile
		  trash-restore ENTRY             bring a deleted project back
		  trash-purge ENTRY|all           delete it for good; otherwise the server does that after 30 days,
		                                  or what emfstore.trash.keepDays says
		  project-restore NAME|latest PROJECT-ID [--copy] [--name TEXT] [--force]
		                                  bring one project back from a backup in the backup folder;
		                                  what is on the server goes to the trash; --copy adds another
		                                  project instead; --force restores it even if it is damaged
		  session-end ID                  end a session
		  lease-release PROJECT-ID        take a lease from a client that is stuck
		  certificate                     the server's certificate, and the next one if it is prepared
		  certificate-prepare [--hosts NAMES]
		                                  create the next certificate, for the host names and addresses
		                                  NAMES, separated by commas; clients learn of it when they log in
		  certificate-switch [--delete-old-keys]
		                                  use it from now on; --delete-old-keys makes the old key useless,
		                                  and users with a saved password have to enter it again
		  diagnose [FILE]                 collect logs, settings without secrets, and what the server is
		                                  doing in a zip file, for whoever helps you; - writes it to the
		                                  standard output; collects less if the server doesn't answer
		  shutdown [--wait SECONDS]       stop the server, after running changes have finished

		Users (for server administrators)
		  user-create NAME                create a user; asks for the password if
		                                  the server keeps the passwords
		  user-password NAME              set a password
		  user-delete NAME                delete a user
		  user-disable NAME               refuse the user's logins, and end the running sessions
		  user-enable NAME                accept them again
		  user-role NAME ROLE [PROJECT-ID]
		                                  ROLE is reader, writer, project-admin or none for a project,
		                                  or server-admin or none without a project
		  passwords-import                keep the passwords from the password file in the server's data
		                                  from now on
		  groups                          groups with their roles and members
		  group-create NAME, group-delete NAME
		  group-add GROUP USER, group-remove GROUP USER
		                                  change the members; with --group USER is the name of a group
		  group-role NAME ROLE [PROJECT-ID]
		                                  what all members may do, as for user-role

		Without a server
		  verify FILE                     check that a backup is complete and not damaged
		  restore FILE --home FOLDER      restore a backup into an empty folder; stop the server first

		Options
		  --home FOLDER                   the server's folder (or the variable EMFSTORE_SERVER_HOME);
		                                  ~/.emfstore/server/profiles/default if not given
		  --url URL --user NAME --certificate FINGERPRINT
		                                  a server on another machine; asks for the password, or reads
		                                  the variable EMFSTORE_ADMIN_PASSWORD
		  --json                          print the server's answer as JSON
		  Encrypted backups ask for the password, or read the variable EMFSTORE_ADMIN_BACKUP_PASSWORD.
		"""; //$NON-NLS-1$

	private final Deque<String> words = new ArrayDeque<String>();
	private final Map<String, String> options = new HashMap<String, String>();
	private final PrintStream out;
	private final Map<String, String> environment;
	private BufferedReader input;

	private AdminCli(PrintStream out, Map<String, String> environment) {
		this.out = out;
		this.environment = environment;
	}

	/**
	 * Runs a command and exits.
	 *
	 * @param arguments the command
	 */
	public static void main(String[] arguments) {
		System.exit(run(System.out, System.err, System.getenv(), arguments));
	}

	/**
	 * Runs a command.
	 *
	 * @param out where to print the result
	 * @param err where to print errors
	 * @param environment the environment variables
	 * @param arguments the command
	 * @return the exit code
	 */
	public static int run(PrintStream out, PrintStream err, Map<String, String> environment, String... arguments) {
		final AdminCli cli = new AdminCli(out, environment);
		try {
			cli.parse(arguments);
			return cli.execute();
		} catch (final IllegalArgumentException ex) {
			err.println(ex.getMessage());
			err.println("Run it with the command help to see all commands."); //$NON-NLS-1$
			return USAGE;
		} catch (final IOException ex) {
			err.println(ex.getMessage() == null ? ex.toString() : ex.getMessage());
			return FAILED;
		}
	}

	private void parse(String... arguments) {
		final List<String> withValue = Arrays.asList("--home", "--url", "--user", "--certificate", "--message", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
			"--wait", "--keep", "--keep-days", "--keep-versions", "--backup", "--name", "--hosts"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$ //$NON-NLS-6$
		final List<String> flags = Arrays.asList("--json", "--force", "--yes", "--copy", "--group", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
			"--delete-old-keys"); //$NON-NLS-1$
		for (int i = 0; i < arguments.length; i++) {
			final String argument = arguments[i];
			if (withValue.contains(argument)) {
				if (i + 1 == arguments.length) {
					throw new IllegalArgumentException(argument + " needs a value."); //$NON-NLS-1$
				}
				options.put(argument, arguments[++i]);
			} else if (flags.contains(argument)) {
				options.put(argument, argument);
			} else if ("--help".equals(argument) || "-h".equals(argument)) { //$NON-NLS-1$ //$NON-NLS-2$
				words.addFirst("help"); //$NON-NLS-1$
			} else if (argument.startsWith("--")) { //$NON-NLS-1$
				throw new IllegalArgumentException("Unknown option " + argument + '.'); //$NON-NLS-1$
			} else {
				words.addLast(argument);
			}
		}
	}

	// BEGIN COMPLEX CODE
	private int execute() throws IOException {
		final String command = words.isEmpty() ? "help" : words.removeFirst(); //$NON-NLS-1$
		switch (command) {
		case "help": //$NON-NLS-1$
			out.print(HELP);
			return OK;
		case "status": //$NON-NLS-1$
			return show("/admin/status"); //$NON-NLS-1$
		case "ready": //$NON-NLS-1$
			return ready();
		case "projects": //$NON-NLS-1$
			return show("/admin/projects"); //$NON-NLS-1$
		case "users": //$NON-NLS-1$
			return show("/admin/users"); //$NON-NLS-1$
		case "sessions": //$NON-NLS-1$
			return show("/admin/sessions"); //$NON-NLS-1$
		case "leases": //$NON-NLS-1$
			return show("/admin/leases"); //$NON-NLS-1$
		case "backups": //$NON-NLS-1$
			return show("/admin/backups"); //$NON-NLS-1$
		case "storage": //$NON-NLS-1$
			noMoreWords();
			return printProjects((Map<?, ?>) connect().get("/admin/storage")); //$NON-NLS-1$
		case "trash": //$NON-NLS-1$
			return show("/admin/trash"); //$NON-NLS-1$
		case "trash-restore": //$NON-NLS-1$
			return change("/admin/trash/restore", Json.object("entry", word("ENTRY"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "trash-purge": //$NON-NLS-1$
			final String entry = word("ENTRY or all"); //$NON-NLS-1$
			return change("/admin/trash/purge", //$NON-NLS-1$
				"all".equals(entry) ? Json.object("all", true) : Json.object("entry", entry)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "check": //$NON-NLS-1$
			return check();
		case "project-restore": //$NON-NLS-1$
			return change("/admin/projects/restore", Json.object("backup", word("NAME or latest"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				"project", word("PROJECT-ID"), "copy", options.containsKey("--copy"), //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
				"name", options.get("--name"), "force", options.containsKey("--force"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		case "history-trim": //$NON-NLS-1$
			return trimHistory();
		case "storage-convert": //$NON-NLS-1$
			return convertStorage();
		case "audit": //$NON-NLS-1$
			return show("/admin/audit?limit=" + (words.isEmpty() ? 20 : number("COUNT", words.removeFirst()))); //$NON-NLS-1$ //$NON-NLS-2$
		case "maintenance": //$NON-NLS-1$
			return maintenance();
		case "backup": //$NON-NLS-1$
			return change("/admin/backups", with(Json.object(), "--keep", "keep")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "diagnose": //$NON-NLS-1$
			return diagnose();
		case "session-end": //$NON-NLS-1$
			return change("/admin/sessions/end", Json.object("session", word("ID"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "lease-release": //$NON-NLS-1$
			return change("/admin/leases/release", Json.object("project", word("PROJECT-ID"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "shutdown": //$NON-NLS-1$
			return change("/admin/shutdown", with(Json.object(), "--wait", "wait")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "user-create": //$NON-NLS-1$
			return user("/admin/users/create", true); //$NON-NLS-1$
		case "user-password": //$NON-NLS-1$
			return user("/admin/users/password", false); //$NON-NLS-1$
		case "user-delete": //$NON-NLS-1$
			return change("/admin/users/delete", Json.object("name", word("NAME"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "user-disable": //$NON-NLS-1$
			return change("/admin/users/disable", Json.object("name", word("NAME"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "user-enable": //$NON-NLS-1$
			return change("/admin/users/enable", Json.object("name", word("NAME"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "passwords-import": //$NON-NLS-1$
			return change("/admin/users/import-passwords", Json.object()); //$NON-NLS-1$
		case "groups": //$NON-NLS-1$
			return show("/admin/groups"); //$NON-NLS-1$
		case "group-create": //$NON-NLS-1$
			return change("/admin/groups/create", Json.object("name", word("NAME"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "group-delete": //$NON-NLS-1$
			return change("/admin/groups/delete", Json.object("name", word("NAME"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "group-add": //$NON-NLS-1$
			return change("/admin/groups/add", member()); //$NON-NLS-1$
		case "group-remove": //$NON-NLS-1$
			return change("/admin/groups/remove", member()); //$NON-NLS-1$
		case "certificate": //$NON-NLS-1$
			return show("/admin/certificate"); //$NON-NLS-1$
		case "certificate-prepare": //$NON-NLS-1$
			return change("/admin/certificate/prepare", Json.object("hosts", options.get("--hosts"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		case "certificate-switch": //$NON-NLS-1$
			return change("/admin/certificate/switch", //$NON-NLS-1$
				Json.object("deleteOldKeys", options.containsKey("--delete-old-keys"))); //$NON-NLS-1$ //$NON-NLS-2$
		case "group-role": //$NON-NLS-1$
			return change("/admin/groups/role", role()); //$NON-NLS-1$
		case "user-role": //$NON-NLS-1$
			return change("/admin/users/role", role()); //$NON-NLS-1$
		case "verify": //$NON-NLS-1$
			return archive(false);
		case "restore": //$NON-NLS-1$
			return archive(true);
		default:
			throw new IllegalArgumentException("Unknown command " + command + '.'); //$NON-NLS-1$
		}
	}
	// END COMPLEX CODE

	private Map<String, Object> role() {
		return Json.object("name", word("NAME"), "role", word("ROLE"), "project", words.pollFirst()); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
	}

	private Map<String, Object> member() {
		return Json.object("group", word("GROUP"), "member", word("USER"), "memberIsGroup", //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$ //$NON-NLS-5$
			options.containsKey("--group")); //$NON-NLS-1$
	}

	private String word(String name) {
		if (words.isEmpty()) {
			throw new IllegalArgumentException(name + " is missing."); //$NON-NLS-1$
		}
		return words.removeFirst();
	}

	private void noMoreWords() {
		if (!words.isEmpty()) {
			throw new IllegalArgumentException("Unexpected argument " + words.getFirst() + '.'); //$NON-NLS-1$
		}
	}

	private static long number(String name, String value) {
		try {
			final long number = Long.parseLong(value);
			if (number >= 0) {
				return number;
			}
		} catch (final NumberFormatException ex) {
			// reported below
		}
		throw new IllegalArgumentException(name + " has to be a number, not " + value + '.'); //$NON-NLS-1$
	}

	private Map<String, Object> with(Map<String, Object> body, String option, String name) {
		if (options.containsKey(option)) {
			body.put(name, number(option, options.get(option)));
		}
		return body;
	}

	private int maintenance() throws IOException {
		final String state = word("on or off"); //$NON-NLS-1$
		if (!"on".equals(state) && !"off".equals(state)) { //$NON-NLS-1$ //$NON-NLS-2$
			throw new IllegalArgumentException("Say maintenance on or maintenance off."); //$NON-NLS-1$
		}
		final Map<String, Object> body = Json.object("on", "on".equals(state)); //$NON-NLS-1$ //$NON-NLS-2$
		if (options.containsKey("--message")) { //$NON-NLS-1$
			body.put("message", options.get("--message")); //$NON-NLS-1$ //$NON-NLS-2$
		}
		return change("/admin/maintenance", with(body, "--wait", "wait")); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
	}

	private int check() throws IOException {
		final String project = words.isEmpty() ? "all" : words.removeFirst(); //$NON-NLS-1$
		noMoreWords();
		final Map<?, ?> answer = (Map<?, ?>) connect().post("/admin/check", //$NON-NLS-1$
			Json.object("project", "all".equals(project) ? null : project, "backup", options.get("--backup"))); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
		printProjects(answer);
		return Boolean.TRUE.equals(answer.get("ok")) ? OK : FAILED; //$NON-NLS-1$
	}

	private int trimHistory() throws IOException {
		final String project = word("PROJECT-ID or all"); //$NON-NLS-1$
		noMoreWords();
		final boolean run = options.containsKey("--yes"); //$NON-NLS-1$
		final Map<String, Object> body = "all".equals(project) ? Json.object("all", true) //$NON-NLS-1$ //$NON-NLS-2$
			: Json.object("project", project); //$NON-NLS-1$
		body.put("run", run); //$NON-NLS-1$
		body.put("force", options.containsKey("--force")); //$NON-NLS-1$ //$NON-NLS-2$
		with(body, "--keep-days", "keepDays"); //$NON-NLS-1$ //$NON-NLS-2$
		with(body, "--keep-versions", "keepVersions"); //$NON-NLS-1$ //$NON-NLS-2$
		final int result = printProjects((Map<?, ?>) connect().post("/admin/history/trim", body)); //$NON-NLS-1$
		if (!run && !options.containsKey("--json")) { //$NON-NLS-1$
			out.println("Nothing was deleted. Repeat the command with --yes to delete it."); //$NON-NLS-1$
		}
		return result;
	}

	private int convertStorage() throws IOException {
		final String project = word("PROJECT-ID or all"); //$NON-NLS-1$
		noMoreWords();
		final Map<?, ?> answer = (Map<?, ?>) connect().post("/admin/storage/convert", //$NON-NLS-1$
			"all".equals(project) ? Json.object("all", true) : Json.object("project", project)); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		printProjects(answer);
		final boolean ok = ((List<?>) answer.get("projects")).stream() //$NON-NLS-1$
			.allMatch(row -> ((List<?>) ((Map<?, ?>) row).get("failed")).isEmpty()); //$NON-NLS-1$
		return ok ? OK : FAILED;
	}

	/* a table, and then what applies to all */
	private int printProjects(Map<?, ?> answer) {
		if (options.containsKey("--json")) { //$NON-NLS-1$
			print(answer);
			return OK;
		}
		printTable((List<?>) answer.get("projects")); //$NON-NLS-1$
		final Map<Object, Object> rest = new LinkedHashMap<Object, Object>(answer);
		rest.remove("projects"); //$NON-NLS-1$
		print(rest);
		return OK;
	}

	private int user(String path, boolean create) throws IOException {
		final Map<String, Object> body = Json.object("name", word("NAME")); //$NON-NLS-1$ //$NON-NLS-2$
		noMoreWords();
		final AdminClient client = connect();
		// a server that reads passwords from a file or a directory needs none for a new user
		if (!create || "model".equals(((Map<?, ?>) client.get("/admin/status")).get("passwords"))) { //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			body.put("password", new String(readPassword("New password: ", NEW_PASSWORD_VARIABLE))); //$NON-NLS-1$ //$NON-NLS-2$
		}
		print(client.post(path, body));
		return OK;
	}

	private int show(String path) throws IOException {
		noMoreWords();
		print(connect().get(path));
		return OK;
	}

	private int change(String path, Map<String, Object> body) throws IOException {
		noMoreWords();
		print(connect().post(path, body));
		return OK;
	}

	private int ready() throws IOException {
		noMoreWords();
		try {
			print(connect().get("/readyz")); //$NON-NLS-1$
			return OK;
		} catch (final AdminClient.Refused ex) {
			out.println(ex.getMessage());
			return FAILED;
		}
	}

	private int archive(boolean restore) throws IOException {
		final Path file = Path.of(word("FILE")); //$NON-NLS-1$
		noMoreWords();
		final String home = options.get("--home"); //$NON-NLS-1$
		if (restore && home == null) {
			throw new IllegalArgumentException("Name the empty folder to restore into with --home."); //$NON-NLS-1$
		}
		final char[] password = BackupArchive.isEncrypted(file)
			? readPassword("Password of the backup: ", BACKUP_PASSWORD_VARIABLE) : null; //$NON-NLS-1$
		final Map<String, Object> manifest;
		if (restore) {
			manifest = BackupArchive.restore(file, Path.of(home), password);
		} else {
			manifest = BackupArchive.verify(file, password);
		}
		final int count = ((List<?>) manifest.remove("files")).size(); //$NON-NLS-1$
		manifest.put("files", count); //$NON-NLS-1$
		manifest.put("result", restore ? "restored" : "complete and not damaged"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
		print(manifest);
		return OK;
	}

	private int diagnose() throws IOException {
		final String name = words.isEmpty() ? "emfstore-diagnosis-" //$NON-NLS-1$
			+ DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").format(LocalDateTime.now()) + ".zip" : words.removeFirst(); //$NON-NLS-1$ //$NON-NLS-2$
		noMoreWords();
		Map<?, ?> content;
		String problem = null;
		try {
			content = (Map<?, ?>) connect().get("/admin/diagnosis"); //$NON-NLS-1$
		} catch (final AdminClient.Refused ex) {
			throw ex;
		} catch (final IOException ex) {
			if (options.containsKey("--url") || !Files.isDirectory(home())) { //$NON-NLS-1$
				throw ex;
			}
			problem = ex.getMessage();
			content = readFolder(home(), problem);
		}
		if ("-".equals(name)) { //$NON-NLS-1$
			writeZip(content, out);
			out.flush();
			return OK;
		}
		final Path file = Path.of(name).toAbsolutePath();
		Files.createFile(file);
		BackupArchive.restrict(file, false);
		try (OutputStream stream = Files.newOutputStream(file)) {
			writeZip(content, stream);
		}
		final Map<String, Object> answer = Json.object("file", file, "contains", new ArrayList<Object>(content.keySet()), //$NON-NLS-1$ //$NON-NLS-2$
			"note", "It has no passwords or models, but names of users and projects, and whatever is in the logs."); //$NON-NLS-1$ //$NON-NLS-2$
		if (problem != null) {
			answer.put("warning", problem + " Add the server's log yourself: the file .metadata/.log in the folder given" //$NON-NLS-1$ //$NON-NLS-2$
				+ " as -data, or what the service printed."); //$NON-NLS-1$
		}
		print(answer);
		return OK;
	}

	/* a server that doesn't start can't tell anything itself */
	private static Map<String, Object> readFolder(Path home, String problem) throws IOException {
		final Map<String, Object> result = Json.object("problem.txt", problem + '\n'); //$NON-NLS-1$
		final Path settings = home.resolve("conf").resolve("es.properties"); //$NON-NLS-1$ //$NON-NLS-2$
		if (Files.exists(settings)) {
			final Properties properties = new Properties();
			try (InputStream in = Files.newInputStream(settings)) {
				properties.load(in);
			}
			result.put("settings.txt", Secrets.describe(properties)); //$NON-NLS-1$
		}
		final StringBuilder files = new StringBuilder();
		Files.walkFileTree(home, new SimpleFileVisitor<Path>() {
			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
				files.append(attributes.lastModifiedTime()).append(' ').append(attributes.size()).append(' ')
					.append(home.relativize(file)).append('\n');
				return FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFileFailed(Path file, IOException ex) {
				files.append(home.relativize(file)).append(" can't be read: ").append(ex).append('\n'); //$NON-NLS-1$
				return FileVisitResult.CONTINUE;
			}
		});
		result.put("files.txt", files.toString()); //$NON-NLS-1$
		result.put("system.txt", "java.version = " + System.getProperty("java.version") + "\nos.name = " //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$ //$NON-NLS-4$
			+ System.getProperty("os.name") + "\nfree space = " + Files.getFileStore(home).getUsableSpace() + '\n'); //$NON-NLS-1$ //$NON-NLS-2$
		return result;
	}

	private static void writeZip(Map<?, ?> content, OutputStream stream) throws IOException {
		final ZipOutputStream zip = new ZipOutputStream(stream);
		for (final Map.Entry<?, ?> entry : content.entrySet()) {
			// the names come from the server
			zip.putNextEntry(new ZipEntry(entry.getKey().toString().replace("..", "_"))); //$NON-NLS-1$ //$NON-NLS-2$
			zip.write(entry.getValue().toString().getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		zip.finish();
	}

	private AdminClient connect() throws IOException {
		final String url = options.get("--url"); //$NON-NLS-1$
		if (url == null) {
			return AdminClient.local(home());
		}
		final String user = options.get("--user"); //$NON-NLS-1$
		final String certificate = options.get("--certificate"); //$NON-NLS-1$
		if (user == null || certificate == null) {
			throw new IllegalArgumentException("--url needs --user and --certificate."); //$NON-NLS-1$
		}
		return AdminClient.remote(url, certificate, user, readPassword("Password: ", PASSWORD_VARIABLE)); //$NON-NLS-1$
	}

	private Path home() {
		String home = options.get("--home"); //$NON-NLS-1$
		if (home == null) {
			home = environment.get(HOME_VARIABLE);
		}
		final Path folder = home == null
			? Path.of(System.getProperty("user.home"), ".emfstore", "server") //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
			: Path.of(home);
		// what the server calls -EMFStoreHome is the folder above the profiles
		final Path profile = folder.resolve("profiles").resolve("default"); //$NON-NLS-1$ //$NON-NLS-2$
		return Files.isDirectory(profile) || home == null ? profile : folder;
	}

	private char[] readPassword(String prompt, String variable) throws IOException {
		final String value = environment.get(variable);
		if (value != null) {
			return value.toCharArray();
		}
		final Console console = System.console();
		if (console != null) {
			final char[] password = console.readPassword(prompt);
			if (password != null) {
				return password;
			}
		} else {
			if (input == null) {
				input = new BufferedReader(new InputStreamReader(System.in, Charset.defaultCharset()));
			}
			final String line = input.readLine();
			if (line != null) {
				return line.toCharArray();
			}
		}
		throw new IOException("No password. Type it, pipe it in or set the variable " + variable + '.'); //$NON-NLS-1$
	}

	// ---- output

	private void print(Object answer) {
		if (options.containsKey("--json")) { //$NON-NLS-1$
			out.println(Json.write(answer));
		} else if (answer instanceof List) {
			printTable((List<?>) answer);
		} else {
			for (final Map.Entry<?, ?> entry : ((Map<?, ?>) answer).entrySet()) {
				out.println(entry.getKey() + ": " + text(entry.getValue())); //$NON-NLS-1$
			}
		}
	}

	private void printTable(List<?> rows) {
		if (rows.isEmpty()) {
			out.println("none"); //$NON-NLS-1$
			return;
		}
		final Object[] names = ((Map<?, ?>) rows.get(0)).keySet().toArray();
		final int[] widths = new int[names.length];
		for (int i = 0; i < names.length; i++) {
			widths[i] = names[i].toString().length();
			for (final Object row : rows) {
				widths[i] = Math.max(widths[i], text(((Map<?, ?>) row).get(names[i])).length());
			}
		}
		printRow(names, widths);
		for (final Object row : rows) {
			final Object[] values = new Object[names.length];
			for (int i = 0; i < names.length; i++) {
				values[i] = text(((Map<?, ?>) row).get(names[i]));
			}
			printRow(values, widths);
		}
	}

	private void printRow(Object[] values, int[] widths) {
		final StringBuilder line = new StringBuilder();
		for (int i = 0; i < values.length; i++) {
			line.append(values[i]);
			if (i + 1 < values.length) {
				line.append(" ".repeat(widths[i] - values[i].toString().length() + 2)); //$NON-NLS-1$
			}
		}
		out.println(line);
	}

	/* names come from users, so they must not be able to send control characters to the terminal */
	private static String text(Object value) {
		final String text;
		if (value == null) {
			text = "-"; //$NON-NLS-1$
		} else if (value instanceof List) {
			final StringBuilder joined = new StringBuilder();
			for (final Object item : (List<?>) value) {
				joined.append(joined.length() == 0 ? "" : ", ").append(text(item)); //$NON-NLS-1$ //$NON-NLS-2$
			}
			text = joined.length() == 0 ? "-" : joined.toString(); //$NON-NLS-1$
		} else if (value instanceof Map) {
			text = Json.write(value);
		} else {
			text = value.toString();
		}
		return text.replaceAll("\\p{Cntrl}", "?"); //$NON-NLS-1$ //$NON-NLS-2$
	}
}
