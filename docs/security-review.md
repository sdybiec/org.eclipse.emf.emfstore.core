# Security review of EMFStore 2.0

Reviewed in December 2026: the server's network interface, logins, sessions, access checks, files and configuration, and
the client's side of the connection. It was a review of the source code, together with tests. It was not a penetration
test by an independent party, and dependencies were not audited beyond moving to current versions.

## Who we defend against

- somebody on the network without an account
- a user with an account who wants more than the assigned roles allow
- somebody who reads or changes the traffic between client and server
- somebody who gets a copy of the configuration or the password file

An administrator of the server machine, and a super user of EMFStore, are trusted.

## Found and fixed

| Severity | Problem in 1.9.0 | Now |
|---|---|---|
| Critical | Every server and client shipped with the same key, so anybody could read the traffic or pose as the server. Clients accepted any host name. | Each server creates a key. Clients trust only what the user imports and check the host name. |
| Critical | The super user's password was `super` unless changed. | The server asks for a password or creates a random one. It warns about the old one. |
| Critical | The identifier of an attachment was used as a path. Any user with access to a project could read files of the server, such as the configuration, and write or delete them. | Identifiers that leave the attachments folder are refused, on the server and in clients. |
| High | Java deserialization of XML-RPC arguments and of model values could run code. | XML-RPC is gone. Java objects in model values are read only if their class is allowed. |
| High | With the `model` policy and `ignorecase`, the name `SUPER` with an empty password logged in as the super user. | An empty password never logs in. |
| High | Passwords in the property file were plain, or unsalted MD5 or SHA-1 hashes. The model's hashes were fast to guess. | PBKDF2 with SHA-512, 210,000 rounds and a random salt. Old entries are replaced. Only the owner can read the files. |
| High | Clients received the password hashes of other users. | Hashes don't leave the server. |
| High | Users could change their own name to another user's and then log in as that user. | Only administrators change names, and names are unique. |
| Medium | LDAP searches contained the user name as typed, so it could change the search. | The name is escaped. |
| Medium | Session ids came from a clock and a counter. | 256 random bits. |
| Medium | Anybody could make the server read a request of any size into memory. | 64 KB without a login. `emfstore.connection.maxrequestsize` can limit logged in users. |
| Low | Removed users could log in until the server restarted. | The password file is read at each login. |
| Medium | A session stayed open after its user was deleted or got a new password. Fixed after 2.0.0. | Both end the sessions of the user. |
| High | Not checked in the review: the server opened addresses in a request, for example of an unknown package, so it could be made to read files or call other servers in its network, even without an account. Fixed in 2.13.2. | Packages have to be registered. References to anything outside the request stay unresolved. |
| Low | Error answers named the registered interfaces and internal messages. | They don't. |

## Checked, no problem found

- Every call checks the session, then the role, before it does anything. Importing and exporting files on the server and
  registering models need the server administrator's role.
- The list of projects contains only those the user may read.
- XML from the network is parsed without document types and external entities.
- TLS uses the JDK's current protocols and ciphers.

## Risks that remain

- **Guessing passwords:** after five failed logins in a row a user name is blocked, but by default only for one second. Raise
  `emfstore.accesscontrol.authentication.delay` (milliseconds) if the server can be reached from the internet. There is
  no limit per address, so somebody can try one password on many names, or block a user on purpose.
- **Load:** the server has no limit per user for the number or, by default, the size of requests. It handles 200 at a
  time. A few slow or huge requests of a logged in user can keep it busy.
- **Java objects:** those whose classes you allow are still read with Java serialization.
- **Stored data is not encrypted.** Who can read the server's folder can read every model. The same is true of a client's
  workspace, and saved passwords in it are only encrypted with the server's public key.
- **Client versions:** the default configuration accepts all of them.
- **Self-signed certificates** can't be revoked. If a server's key is stolen, every client has to remove the certificate.
  Replacing the key [without interruption](administration.md#the-servers-certificate) relies on the old one, so it doesn't help
  then: clients trust a certificate that the owner of the old key announces.
- **Passwords outside the server's data:** if you change one in the property file or in LDAP, sessions that are already open
  stay open until they time out. End them with the command `session-end`, or restart the server.
- **The interface for web clients** was added after this review, too, and is off by default. Each request goes
  through the same login, rights and audit log as those of desktop clients. Sessions travel in a header, never in a cookie, so
  a foreign page can't use them, and only the configured sites can read answers. What a script on an allowed page does is up
  to that site. Edits are checked against the metamodel before anything is stored, and can't name addresses outside the project.
- **The administration interface** was added after this review. By default only the server's machine reaches it. Whoever can read
  `admin.json` in the server's folder administrates the server, but could also change its data directly. Passwords are checked
  and slowed down like other logins. The session of a client that is logged in as an administrator or operator is accepted
  too, so whoever steals such a session can run the server as long as it lasts. Health checks and monitoring numbers need no
  password, so limit who reaches the port.
- **Backups** contain the server's key, password hashes and all models. Since 2.3.0 they can be
  [encrypted](administration.md#encrypted-backups); by default they are not.
- **The user interface** was not reviewed.

Tests cover each fix: `NewServerTest`, `PasswordStorageTest`, `FileManagerTest`, `HttpTransportTest`,
`WireFormatTest`, `SerializationFilterTest` and `ServerAdministrationTest` in the server tests.
