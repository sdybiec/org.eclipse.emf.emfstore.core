# Migrating from EMFStore 1.x

This guide is written for 1.9.0. EMFStore 2.0 reads the server folders and client workspaces of 1.9.0. A
[test](../tests/org.eclipse.emf.emfstore.client.test/src/org/eclipse/emf/emfstore/internal/client/test/migration/Emfstore1DataTest.java)
opens real 1.9.0 data in every build. Data of older versions may work too, but that isn't tested.

## Plan

- **Upgrade the server and all clients together.** 2.0 and 1.x can't talk to each other.
- **There is no way back.** 1.9.0 can't be expected to read data that 2.0 has written. Keep the copies you make below.
- Clients may upgrade with changes they haven't committed. Those are kept. Committing first is still safer, and it is
  necessary for [projects with feature maps](#projects-with-feature-maps).

## Upgrade the server

1. Stop the 1.x server and copy its whole folder, by default `~/.emfstore/server`.
2. Install Java 21 and the 2.0 server. Point it to the same folder.
3. **Replace the key** if you used the one that came with EMFStore. Everybody has it, so it protects nothing. Move
   `emfstoreServer.keystore` out of the server's folder; the server then creates its own. If you leave it, the server
   works and logs a warning at each start.
4. **Replace the password of the super user** if it is still `super`: set
   `emfstore.accesscontrol.authentication.superuser.password` in `conf/es.properties`. The server replaces it with a hash.
5. **Models with Java objects:** if attribute values are instances of your own serializable classes, or if you attach
   such objects, name the classes in `emfstore.serialization.allow`. The server refuses others. Set the same system
   property on the clients.
6. **Models with dates:** if the new server is on a computer or in a container with another time zone than the old one, set
   `emfstore.checksum.timezone` to the old one, such as `America/New_York`. [Why](administration.md#time-zone)
7. Start the server and read its log.

To be sure that all went well, [check the data](administration.md#checking-the-data).

The server changes these things itself:

| What | How it changes |
|---|---|
| `conf/es.properties` | Passwords in plain text become hashes. Comments and your settings stay. |
| `emfstore.connection.xmlrpc.port` | Is still read. The new name is `emfstore.connection.port`. |
| `conf/user.properties` | Each plain password becomes `hashed:...`. To reset one, write the new password in its place. |
| Hashes of the `model` policy | Are replaced by a stronger hash at each user's next login. |
| Projects, versions, users and roles | Are read as they are. |

**Users without a password** could log in with an empty one under the `model` policy. They can't any more; an
administrator has to set a password first.

**If you extended the property file login:** `SimplePropertyFileUserVerifier` no longer supports files with unsalted
MD5 or SHA-1 hashes. These hashes can't be converted. Give those users new passwords.

## Upgrade the clients

1. Copy the client workspace, by default `~/.emfstore/client`.
2. Install the new application and open the workspace with it.
3. If the server has a new key, import its `emfstoreServer.crt`. Then remove the certificate named *emfstore test
   certificate (do not use in production!)* if the workspace has it.
4. Users log in again. Saved passwords were encrypted for the old key.

### Projects with feature maps

1.9.0 didn't save lasting ids for elements inside feature maps. The copy that first shared a project keeps working. **Every copy
that was checked out has ids of its own for these elements, so 2.0 refuses to update it**, with an error about a checksum.
Nothing is lost on the server.

Commit all changes with 1.9.0 before you upgrade, and check these projects out again with 2.0. If you check out an old
version of such a project, you may not be able to update that copy to the latest one; check out the latest version instead.

Projects whose models have no feature maps aren't affected.

### Copies of a workspace

1.9.0 stored where a workspace's pending changes are as an absolute path. If somebody opened a copy of the workspace, it used and changed the
file of the original. 2.0 always uses the file in the workspace it opened, so you can open the copy you made in step 1.

## Change your code

### Platform

Bundles that use EMFStore need Java 21 and a target platform based on Eclipse 2026-09. EMFStore no longer contains or
re-exports Apache Commons Lang 2, Commons IO and Guava. If you relied on that, add the libraries to your own target.

Version ranges such as `bundle-version="[1.9.0,2.0.0)"` exclude 2.0. Change them to `[2.0.0,3.0.0)`.

### Removed

| 1.9.0 | 2.0 |
|---|---|
| `ESXmlRpcWebServerProvider`, extension point `org.eclipse.emf.emfstore.server.webServerProvider` | None. The server always uses its own Jetty. |
| Extension point `org.eclipse.emf.emfstore.common.model.serializationOptions` | None. It only affected XML-RPC. |
| Change recording option `changePackageFragmentationSize` | None. Large commits are streamed. |
| The migrator for Edapt, since 2.13 | [Cambium](features.md#upgrading-models-with-cambium). Upgrade your data [with Edapt first](administration.md#upgrading-stored-models). |
| Shipped `emfstoreServer.keystore` and `emfstoreClient.keystore` | The server creates a key. See above. |
| JVM-wide `javax.net.ssl.*` properties and host name check | EMFStore configures only its own connections. Set the properties yourself if other code relied on them. |

### Behaves differently

- **Conflicts** are found per property. Two users who change different properties of one element no longer have a
  conflict. A conflict can cover fewer changes than before, so don't rely on how changes are grouped;
  `ESConflict.getLinkedElements()` names the elements that are decided together. `-Demfstore.merge=operations` brings
  back the old merge.
- **Listeners that change the model during an update** were ignored and caused a checksum error at some later time. The
  update now fails at once, undoes itself and names the listener. Check `ESLocalProject.isApplyingChanges()` and pass
  such work to `runAfterIncomingChanges`.
- **Reads** of the client API no longer run as commands. With a transactional editing domain this means no write
  transaction and no notification for a read.
- **Commands that can't be recorded** fail with an `ESRecordingFailedException`. Before, their changes were lost without
  a message.
- **`ESWorkspaceProvider.INSTANCE`** returns the workspace of the current thread if you use several workspaces.
- **Certificates:** a server's certificate must name the host you connect to, unless you imported this very certificate.
- **Users** can no longer rename themselves. Administrators can.

### Interfaces you may implement

`ESLocalProject`, `ESConflict` and `ESPasswordHashGenerator` have new methods. The ones in `ESPasswordHashGenerator` and
`ESEditingDomainProvider` have default implementations. `ESMethod` has new values, so a `switch` over it may need a
default case.

### Worth using

The [feature guide](features.md) explains these:

- `ESLocalProject.sync(options, monitor)` in place of an update followed by a commit and a loop for the case that
  somebody else was faster.
- `RunESCommand.runReadOnly` for your own reads.
- `ESAtomicCommand` for commands that must be kept or rejected as a whole.

Packages with `internal` in their name changed a lot and are not covered here.
