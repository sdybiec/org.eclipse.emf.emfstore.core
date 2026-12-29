# EMFStore 2.0

EMFStore is a model repository for the [Eclipse Modeling Framework](https://eclipse.dev/modeling/emf/) (EMF). Clients
keep a full copy of a model, work on it offline, and exchange changes with a server that keeps every version. EMFStore
records changes as operations on the model, so it merges elements and properties, not lines of text.

This repository is a fork of
[eclipse-emfstore/org.eclipse.emf.emfstore.core](https://github.com/eclipse-emfstore/org.eclipse.emf.emfstore.core),
which reached end of life on December 31, 2022. The fork is maintained independently. It is not an Eclipse Foundation
project and is not endorsed by one.

## What is new since 1.9.0

- **Platform:** Java 21, Tycho 5 and a current Eclipse release, with every change built and tested by GitHub Actions.
- **Transport:** HTTPS on Jetty 12 with compressed, streamed requests replaces XML-RPC.
- **Sync:** `ESLocalProject.sync()` updates and commits as one step. The server lets one client at a time through.
- **Merge:** conflicts are found per property, so two users can change different properties of one element.
- **Reliability:** an update that fails leaves the project as it was, files are saved atomically, and randomized tests
  look for corruption.
- **Security:** each server makes its own key, passwords are stored as salted hashes, and data from the network is
  checked before it is used. See the [security review](docs/security-review.md).
- **Models:** feature maps are recorded and merged. An optional bundle adds a directory tree to a project.
  Another upgrades stored projects to a new version of the metamodel.
- **Speed:** see the [measurements against 1.9.0](releng/performance/README.md).

[Running a server](docs/administration.md) covers backup, maintenance and monitoring. The [documentation](docs/README.md)
explains the new features, all settings and the architecture. The [change log](CHANGELOG.md) lists every change.
**EMFStore 2.0 clients and servers cannot talk to 1.x ones.** Read the [migration guide](docs/migrating-from-1.x.md) before you
upgrade.

## Install

Releases are on the [releases page](../../releases). Each has:

- a zipped p2 repository for a target platform or for *Help > Install New Software*
- the server as a product for Linux, Windows and macOS

You need Java 21.

## Start a server

Unpack the server product and start it with `./eclipse` (`eclipse.exe` on Windows). On its first start the server
creates the folder `.emfstore/server/profiles/default` in your home directory, or below the path you give with
`-EMFStoreHome=<path>`. It contains

- `conf/es.properties`, the configuration, which describes every option
- `emfstoreServer.keystore`, a new key, and `emfstoreServer.crt`, its certificate
- `conf/initial-super-user-password.txt`, the password of the user `super`, unless you typed one on the console

Each client has to trust the certificate. In the EMFStore browser, choose `emfstoreServer.crt` in the certificate dialog
of the server's settings. In code, contribute an `ESClientConfigurationProvider` to the extension point
`org.eclipse.emf.emfstore.client.defaultConfigurationProvider`:

```java
public void initDefaultCertificates(ESKeyStoreManager keyStoreManager) {
	try (InputStream certificate = getClass().getResourceAsStream("emfstoreServer.crt")) {
		keyStoreManager.addCertificate("my server", certificate);
		keyStoreManager.setDefaultCertificate("my server");
	} catch (IOException | ESCertificateException ex) {
		throw new IllegalStateException(ex);
	}
}
```

## Use the client

```java
ESWorkspace workspace = ESWorkspaceProvider.INSTANCE.getWorkspace();
ESLocalProject project = workspace.createLocalProject("Library");
project.getModelElements().add(library);

ESServer server = ESServer.FACTORY.createServer("My server", "emfstore.example.com", 8080, "my server");
ESUsersession session = server.login("alice", password);
project.shareProject(session, new NullProgressMonitor());

// later: get everybody's changes and send your own, as one step
project.sync(new ESSyncOptions(), new NullProgressMonitor());
```

The bundle `org.eclipse.emf.emfstore.example.helloworld` is a complete example. The bundle
[`org.eclipse.emf.emfstore.example.website`](bundles/org.eclipse.emf.emfstore.example.website/README.md) shows a web site that
follows a project.

## Build

```bash
./mvnw -f releng/emfstore-parent/pom.xml clean install -DskipTests -Dskip-scenarios=true
```

The p2 repository is then in `releng/org.eclipse.emf.emfstore.p2repository/target`. [CONTRIBUTING.md](CONTRIBUTING.md)
explains how to run the tests and set up a workspace, and [docs/releasing.md](docs/releasing.md) how a release is made.

## License

[Eclipse Public License 1.0](LICENSE), as the original. The optional Cambium migration is under the
[Eclipse Public License 2.0](https://www.eclipse.org/legal/epl-2.0/).
