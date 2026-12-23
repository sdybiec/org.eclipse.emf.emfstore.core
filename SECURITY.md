# Security

## Report a problem

Use *Security > Report a vulnerability* on this repository's GitHub page. The report stays private until there is a
fix. Please don't open an issue.

Only the latest 2.x release gets fixes. **EMFStore 1.x is not maintained.** It ships a server key that everybody has,
stores passwords in plain text or as unsalted hashes, and lets every user read files outside the attachments folder.

## Run a server safely

- Start with an empty server folder, or follow the [migration guide](docs/migrating-from-1.x.md), so that the server
  has a key and a super user password of its own.
- Give clients the file `emfstoreServer.crt` over a channel you trust, and compare the fingerprint in the server's log.
- Run the server under its own account. Its folder holds the models of all projects and the configuration.
- Limit who can reach the port. The server is meant for a company network or a VPN, not for the open internet.
- For the property file and model logins, choose good passwords: the server slows down guessing per user name only.
- Use `ldaps://` addresses for LDAP. With `ldap://`, passwords travel unencrypted to the directory server.
- Set `emfstore.serialization.allow` only for classes your model needs.
- Set `emfstore.acceptedversions` to the client versions you support.

The [security review](docs/security-review.md) lists what was checked and the risks that remain.
