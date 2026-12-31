# Changelog

## parley-ftp 2.0.0 (unreleased)

### Fixed (2026-12-30: a client that hangs up is not an error)

- A connection closed by the client before the server wrote to it, for example before the greeting, was logged as
  an `ERROR` with a stack trace. It is now one `DEBUG` line, "Connection lost".

### Added (2026-12-30: usual ports in the settings)

- A new installation is offered Require TLS, and the Ports setting gives the usual port. The default is unchanged.

### Added (2026-12-28: descriptions for `root` and `virtualHosts`)
- The FTP server describes `root` and `virtualHosts`, so `loadSettings` finds them in a settings file and an
  administration tool can show them. An FTPS server takes the FTP server's unless it has its own.

### Changed (2026-12-26: a user with no folder can't use FTP)

- Starting the server no longer reads its settings again, so values set in code stay. `loadSettings` finds the shared passive port range for FTPS.
- A login is refused when the user's `userRoot` attribute is missing or empty; it used to give the whole FTP root.
  **Before upgrading,** give every user who should keep that `userRoot=/`.

### Added (2026-12-22: Require TLS per port)

- **Require TLS can be set on each port** (Ports, `requireTls`): a login is refused in the clear according to the port the client came in on. Empty is the server's setting.

### Changed (2026-12-22: `parley-net`'s one processor factory)

- The control connection's hub processor is now an `AbstractEventProcessor` and keeps the login itself, as `parley-net` removed `ParleySession`. `HubCommandProcessor.getSession()` returns that `AbstractEventProcessor`. The FTP protocol behaves as before.

### Fixed (2026-12-21: no commands run after too many failed logins)

- A client that sent several commands at once could have some run after `maxLoginAttempts` was reached, before the connection was closed: a further password was checked, and a right one logged in. The session now closes before it reads another command.

### Fixed (2026-12-21: TLS is taken from the port the client used)

- On a server with more than one port, a session counted as TLS from the start when the *server* was secure, whatever port it came in on. A TLS port added to a clear server refused logins under `requireTls`, offered `AUTH TLS` and did not protect data by default; a clear port added to a TLS server counted as protected, so `requireTls` let a login through in the clear. The port now decides.

### Changed (2026-12-17: the FTP server runs on the hub)

- **`FtpServer` extends parley-net's `ParleyServer`** (it was a `BlockingServer`). The control connection is a hub connection; the session reads and writes its streams as it did before, on its own (virtual, where the JVM has them) thread. The 62 commands and `FtpRequestProcessor` are as they were. `FtpClient` still uses sockets.
- **Data connections are hub connections too**, on a hub of their own (`FtpServer.getDataHub()`), so they do not count against the server's connection limits. Passive ports are hub listeners; active connections are made with the hub. A protected data connection (PROT P) starts TLS as it is made and resumes the control connection's session; the transfer waits for the handshake after the `150`.
- **A download is complete when the client has received it all** (the hub accepts writes without waiting): a client that stops reading is cut off after the data timeout with `426`, as before. A reset on an upload is a failed transfer (`426`).
- The server tells its clients `421` when it stops. `FtpServer` is listed as a `ParleyServer` service, so the server admin page can install it.
- **Not carried over:** the `virtualThreads` setting and SO_LINGER on data connections (the hub decides). The RFC 7151 check of the TLS server name against HOST and the `421 Not logged in in time` line work again through `HubConnection.getTlsServerName()` and `HubProcessor.onLoginTimeLimit()`.

### Added (2026-12-12: the refusal line of a banned or busy connection)

- **`421` is the line a refused connection is given** (`DEFAULT_SERVER_BUSY_MESSAGE`; `setServerBusyMessage` still overrides it). It is sent when the address is banned for too many failed logins (parley-net `loginBanFailures`, `loginBanWindow`, `loginBanTime`) and when `maxConnections` or `maxConnectionsPerClient` is reached, which used to close the connection without a word.

### Changed (2026-12-02: the DataStore and sharing come from parley-net)

- **The root and the virtual hosts are made when the server prepares to start, inside its DataStore** (`parley.ftp.dataStore`, parley-net's
  `AbstractNetServer.getDataStore()`): `parley.ftp.root` is a path in it (`/pub` is the folder `pub`), a `filesource:` URL names its own file system,
  and with no root the DataStore itself is the root. With no DataStore the root is a path on the default file system, `/ftp` by default, as before.
  A root that can't be made stops the start. `parley.ftps` servers read `root`, `virtualHosts` and `dataStore` from `parley.ftp` when they have
  none. `setFtpRoot()` still gives the root in code, and nothing replaces it.
- **`parley.ftp.fileSource` is removed**, with no alias: the file system comes from the DataStore's URL.
- **`FtpServer`'s own `setStoreSharing`, `setServerId`, `PROPERTY_SHARED_STORE` and `PROPERTY_SERVER_ID` are gone**: they are
  `AbstractNetServer`'s (the same names), so the settings file and `parley.ftps` fallbacks apply, and `sharedStore`, `serverId` and
  `dataStore` are in `getSettingDescriptors()`. A server's default id is made from its own name (it was always `ftp`).

### Added (2026-12-02: FtpServer describes its settings)

- **`maxUnfinishedUploads`** (`FtpServer.get/setMaxUnfinishedUploads`, `DEFAULT_MAX_UNFINISHED_UPLOADS` 1000, `PROPERTY_MAX_UNFINISHED_UPLOADS`):
  how many unfinished uploads are remembered for `REST` and `STOR` to carry on with, was the fixed package-private `MAX_UNFINISHED_UPLOADS`.
  An advanced setting; 0 remembers none.
- **`FTP.FTP_PORT` and `FtpServer.FTP_PORT` are `DEFAULT_FTP_PORT`** (21, one definition: `FtpServer.DEFAULT_FTP_PORT` is `FTP`'s). **`FTP_SSL_PORT` is
  removed**: nothing used it, and 421 is not an FTP port (implicit TLS is usually 990; give the server the port).
- **`FtpServer.FTP_NAME` is `ParleyFtp`** (was `JFtp`): the name of a server made without one, as logs and session ids show it.
- **`FtpServer.getSettingDescriptors()`** lists the FTP settings after those of `Server`: `passiveMinPort`, `passiveMaxPort`,
  `passivePort`, `externalAddress`, `dataTimeout`, `connectTimeout`, `symlinkPolicy`, `allowedLinkTargets`,
  `allowForeignDataAddress`, `uploadMode`, `storeAtOffset`, `bufferSize` and `linger` (seconds, -1 off), so an admin can list,
  check and apply them (`validateSettings`, `applySettings`). `validateSettings` also refuses a passive range that runs backwards.
  Basic: the passive ports and address, the data timeout, links, foreign data addresses and upload mode; advanced: the rest.
- **FTP's own `linger` setting, `FtpServer.getLinger()`/`setLinger(int)` and `LINGER_PROP` are removed**: data connections use the
  `isSoLinger` and `soLinger` settings every server has (parley-core; off by default, a bare number is seconds, at most 600). A
  session can still set its own with `FtpRequestProcessor.setLinger(int)`.
- **The per-server setting constants are `PROPERTY_<what>` and hold the bare name** (`PROPERTY_BUFFER_SIZE` is `bufferSize`, which
  `propertyName()` puts the server's prefix in front of); every read of one of these settings and every descriptor uses them. They
  replace `EXTERNAL_ADDRESS_PROP`, `PASIVE_CONTROL_PORT_PROP`, `PASIVE_CONTROL_MIN_PROP`, `PASIVE_CONTROL_MAX_PROP`,
  `BUFFER_SIZE_PROP`, `DATA_TIMEOUT_PROP`, `CONNECT_TIMEOUT_PROP`, `ALLOW_FOREIGN_DATA_ADDRESS_PROP`, `SYMLINK_POLICY_PROP`,
  `UPLOAD_MODE_PROP`, `STORE_AT_OFFSET_PROP` and `ALLOWED_LINK_TARGETS_PROP`, which held the full name under `parley.ftp`.
- **The system-property constants follow the same rule**: `PROPERTY_ROOT`, `PROPERTY_FILE_SOURCE`, `PROPERTY_VIRTUAL_HOSTS`,
  `PROPERTY_SHARED_STORE` and `PROPERTY_SERVER_ID` hold the bare name (read under `parley.ftp.`). They replace `ROOT_PROP`,
  `FILE_SOURCE_PROP`, `VIRTUAL_HOSTS_PROP`, `SHARED_STORE_PROPERTY` and `SERVER_ID_PROPERTY`; `CONFIG_PROP` is gone (core's
  `PROPERTY_CONFIG_FILE`). The property names themselves are unchanged.
- **`FtpServer.setExternalAddress(String)`**, so the address passive replies name can be set on the object; empty goes back to the
  `externalAddress` setting.

### Changed (2026-11-27: logging through System.Logger)

- Nothing in the module's code changed except an unused import: it already logged through BaseObject. Its tests no
  longer set a level on a logger (the build's default is ERROR) and read log lines through parley-logging's
  `LogCapture`, with parley-logging (and its test jar) as test dependencies. Tests of error cases carry `@ErrorsExpected`.

### Changed (2026-11-11: session IDs in the log, To-Do 19.7)

- **QUIT says so in the log**: with parley-net's session IDs, the server's disconnect line for a session
  the client ended reads `Disconnected (client quit) after ...`.

### Changed (2026-11-10: logging through System.Logger, To-Do 19.5)

- **Logging through `System.Logger`** (parley-core): `FtpServer` and `FtpRequestProcessor` log under
  their class names (no longer the short names `FtpServer` and `FtpRequestProcessor`), so
  `parley.log.level.ftp` covers them; levels are set per object with `setLogLevel`. `FtpServer` no
  longer sets INFO on itself when made: it follows `parley.log.level` or the installed `System.Logger`
  (java.util.logging shows INFO and up by default).

### Changed (2026-11-07: anonymous FTP is read only)

- **`AnonymousUserRegistry` gives anonymous `read` only** (design doc Q13): anonymous can list, download and change
  directory; `STOR`, `APPE`, `DELE`, `MKD`, `RMD`, `RNFR`, `RNTO` and `SITE CHMOD` get `550`. The new constructor
  `AnonymousUserRegistry(String... permissions)` gives anonymous the permissions named (for uploads, `read` and
  `write`); `admin` is refused even when listed. The no-argument constructor, which the `authenticationProvider`
  setting uses, is `read` only. `getPermissions()` gives the names held.
- Comment fixes: "already" and "read" had been turned into `READ_PERMISSION` in the `ABOR`, `STOR`, `USER`, `SIZE`
  and `MLST` comments.

### Changed (2026-11-06: users, logins and permissions come from parley-iam)

- **parley-ftp uses parley-iam and the new parley-net**: the server's user registry (`authenticationProvider`, a
  parley-iam `UserRegistry`) checks passwords and answers permission checks. `FtpCommand.READ_PERMISSION`,
  `WRITE_PERMISSION` and `ADMIN_PERMISSION` are `ParleyPermission`s (`read`, `write`, `admin`), and every command's
  `getPermission()` returns one.
- **No built-in anonymous access**: a server with no registry refuses every login instead of letting `anonymous` and
  `ftp` in. Anonymous FTP is the new `AnonymousUserRegistry`, configured like any other registry; it behaves as the
  built-in list did (any password, the server's root, everything but `admin`); since 2026-11-07, `read` only (above).
- **`FtpRequestProcessor.authenticate(String)` returns an `AuthenticationResult`** (it returned a boolean and threw
  `AccessControlUnavailableException` when the list couldn't answer; that is now the UNAVAILABLE result).
  `unavailable(String reason)` replaces `unavailable(AccessControlUnavailableException)`. The `userRoot` and
  `defaultDir` attributes are read from the principal as the parameters were.
- **Failed logins are counted by parley-net** (the session's login limits: the delay before the `530` and the close
  after `maxLoginAttempts`). Removed: `FtpRequestProcessor.loginFailed()` and `incLoginAttempts()`.
- **`FtpRequestProcessor.requirePermission(permission, code, text)`**: a command's own permission check (`SITE`,
  `MFF`, `STAT` with a path). A registry that can't answer a permission check gets `421` and the connection is closed,
  never "permission denied".

### Changed (2026-11-07: FEAT and TLS)

- **FEAT lists `AUTH TLS` only while the control connection is clear**: on implicit TLS, or after `AUTH TLS`, `AUTH`
  is refused with `534`, so FEAT no longer offers it. `PBSZ` and `PROT` are still listed.

### Changed (2026-11-03: the mail suite's FTP servers moved to parley-mail)

- **parley-ftp no longer knows the mail suite**: `FtpProviders` (the launcher's `ftp` and `ftps`), `SuiteAcl` and
  `StoreDomains` moved to parley-mail (`us.bringardner.parley.mail.ftp`), the application that runs FTP beside its
  mail servers, with their settings in its settings list. parley-ftp no longer depends on parley-mail and registers no
  `ServerProvider`: an application that runs `FtpServer` in a launcher brings its own provider and access control
  list. The provider ids, settings and behavior of the suite's servers are unchanged.

### Changed (2026-11-02: each server's own settings, To-Do 11.13)

- **Every setting is the server's own, read under its prefix** from its configuration (or from the system properties
  for a server alone in its JVM): `allowForeignDataAddress`, `symlinkPolicy`, `allowedLinkTargets`, `storeAtOffset`,
  `linger` and `uploadMode` were read JVM-wide as `parley.ftp.*` even by the mail suite's servers, which now read
  `parley.mail.ftp.*` and `parley.mail.ftps.*` like their other settings. A server with implicit TLS made in code
  reads `parley.ftps.*`. `externalAddress` no longer falls back to the system property `parley.ftp.externalAddress`.
- **Each server has its own passive port range** (`passiveMinPort`, `passiveMaxPort`, `passivePort`): it was one
  range per JVM, so the suite's ftp and ftps shared whichever was set last. `FtpServer.setPassivePortRange`,
  `getPassiveMinPort` and `getPassiveMaxPort` replace `PassiveSocket`'s static `setMinControlPort`,
  `setMaxControlPort`, `getMinControlPort`, `getMaxControlPort` and `getControlPort`; `FtpServer.getLinger` and
  `setLinger` are new.
- **`FtpServer.main` runs FTP with explicit TLS only**: `parley.ftp.secure` is no longer read (a warning says so if it
  is set). Implicit TLS is the mail suite's `ftps` server, listed in `parley.servers`.

### Changed (2026-11-02: logins when the user list can't answer, To-Do 3.5)

- **A login the access control list can't check gets `421`** ("try again later") and the connection is closed, instead
  of `530 Login incorrect`: `PASS` and `ACCT` log in through parley-net's `checkLogin`, so a database outage isn't a
  wrong password and isn't counted as a failed login. `FtpRequestProcessor.authenticate` throws
  `AccessControlUnavailableException` for it.

### Changed (2026-11-02: parley-net's IPrincipal split, To-Do 3.2)

- **Passwords are checked by the access control list** (`IAccessControlList.verifyPassword`): the anonymous list
  accepts any password for anonymous, and the mail suite's list (`SuiteAcl`) asks the shared user list, keeping the
  user's groups on the principal it roots.

### Changed (2026-11-02: durations, To-Do 2.19)

- **Times are durations** (`15s`, `10m`; a bare number is ms): `dataTimeout`, `connectTimeout` and the framework's
  `loginFailureDelay` and `loginTimeLimit`.

### Changed (2026-11-01: parley.servers says which servers run, To-Do 2.12)

- **The mail suite's `ftps` runs on 990 when `parley.servers` lists it** and it has a TLS key store (skipped with a
  warning while it has none); `parley.mail.ftps.port` is only its port, and port 0 no longer turns a server off.
  `FtpServer.main` (the separate parley-ftp service) still chose implicit TLS with `parley.ftp.secure` (dropped with
  To-Do 11.13, above).

### Added

- **The settings this module reads are listed** in `META-INF/parley/settings.list`, so a Parley server's
  start-up check (parley-net's `KnownSettings`, To-Do 2.16) knows them and warns only about a setting
  nothing reads. A test checks the list has every name the code here reads.
- **FTP in the mail suite**: parley-net's launcher runs `ftp` (explicit TLS, port 21) and `ftps` (implicit TLS, port
  990) beside the mail servers (`FtpProviders`, settings `parley.mail.ftp.*` and `parley.mail.ftps.*`
  from `parley-mail.properties`, then `parley-mail-ftp.properties`). They use the suite's users (`parley.mail.users`:
  log in as `name@domain`, with the users file's READ, WRITE and ADMIN), its local domains (`domains` in the mail
  queue's `queue.properties`, read again every 5 seconds) and its store (`parley.mail.root` and `parley.mail.fileSource`,
  so a database too): each user's files are in `<store>/.ftp/<domain>/<name>` (`root` changes the folder), and the
  store's sharing lets several servers in.
- `requireTls` for FTP: with it set the server refuses USER and PASS until AUTH TLS (or on implicit TLS). Off for a
  server made by `FtpServer.main`, on in the mail suite.
- `FtpServer(port, name, secure, propertyPrefix, root)`: a server with a root it is given and settings under a prefix of
  its own, with `setStoreSharing`, `setServerId` and `getExternalAddress` (`externalAddress`, read with the server's prefix).
- parley-ftp needs parley-mail.

### Changed

- **`FtpServer.main` runs the server as a service** with parley-net's `ServerMain.run`: settings from the command
  line (which wins) and `parley-ftp.properties` in Parley's administrator folder (`/etc/parley`, or the file the server's
  `configFile` property names); it stops on SIGTERM; the settings file is also found in Parley's administrator folder.

### Removed (needs a code change)

- The misspelled names deprecated in 1.0.0: `FtpClient.SEPERATOR` and `SEPERATOR_CHAR` (use `SEPARATOR`,
  `SEPARATOR_CHAR`), `Mlst.SEPERATOR` and `FtpServerStream.getBytesTransfered()` (use `getBytesTransferred()`).

### Changed (needs a configuration change)

- **Property names** (Parley 2.0.0; the old names are no longer read): `JFtp.*` is `parley.ftp.*`
  (`parley.ftp.root`, `.dataTimeout`, `.uploadMode` ...). The passive port settings have meaningful names:
  `JFtp.controlPort`, `JFtp.minControlPort` and `JFtp.maxControlPort` are `parley.ftp.passivePort`,
  `parley.ftp.passiveMinPort` and `parley.ftp.passiveMaxPort`. `JavaFtpServer.linger` is `parley.ftp.linger`
  (`FtpServer.LINGER_PROP`), and `JFtp.properties` is `parley.ftp.configFile`.
- A server's own settings are read with its prefix, `parley.ftp` (was `FtpServer`): key store, limits and access
  control. A server with implicit TLS uses `parley.ftps`.
- `JFtp.loginFailureDelay` is now the server's `loginFailureDelay`: `LOGIN_FAILURE_DELAY_PROP` is gone.
- `FtpClient`'s `VerifyHostname` is `verifyHostname`.

## parley-ftp 1.1.0 (unreleased)

### Deprecated

Misspelled public names get correctly spelled ones. The old names still work (same values) and will be
removed in 2.0.0.

- `FtpClient.SEPERATOR_CHAR` and `FtpClient.SEPERATOR`: use `FtpClient.SEPARATOR_CHAR` and `FtpClient.SEPARATOR`.
- `Mlst.SEPERATOR`: use `Mlst.SEPARATOR`.
- `FtpServerStream.getBytesTransfered()`: use `getBytesTransferred()`.

### Added

- Writers keep out of each other: an upload, a `DELE` or an `RNTO` of a file another session (here, or on
  a server sharing the store) is changing is refused at once with `450`. Downloads take no lock. The
  server claims the store of its root and its virtual hosts at start. System properties
  `parley.ftp.sharedStore` (`off`, `host`, `cluster`; default `off`) and `parley.ftp.serverId`. The lock
  directory `.parley-net-locks` in the root is hidden from clients. See the README, "Writers".
- `FtpServer.setStoreAtOffset(boolean)` / `JFtp.storeAtOffset` (off by default): `REST n` then `STOR` writes
  in place from `n` and leaves the rest of the file as it was, so a client can write a block in the middle
  of a file. See the README, "Writing at an offset".
- `FtpClient.getOutputStream(path, ascii, startingPos, bufferSize)` and a `ClientFtpOutputStream`
  constructor with a starting position: `REST` then `STOR`. If the server refuses the `REST` nothing is
  stored (a `STOR` without it would replace the file).
- `RANG start end` (draft-bryan-ftp-range-08), listed in `FEAT` as `RANG STREAM`: `RETR` sends that octet
  range, and `STOR` writes it in place (it doesn't need `JFtp.storeAtOffset`).
- `STAT`, `REIN` and `ALLO`, the rest of RFC 959's required commands. `STAT` gives the session's status, or a
  transfer's progress, and `STAT path` lists on the control connection; `REIN` logs out and resets the session
  (after AUTH TLS the control connection goes back to clear text, RFC 4217 section 13); `ALLO` replies `202`.
  See the README, "Behaviour notes".
- `STOU` (store under a unique name, `150 FILE: name`), the RFC 775 forms `XCWD`, `XMKD`, `XPWD`, `XRMD` and
  `XCUP`, `SMNT` (`502`), and `LPRT`/`LPSV` (RFC 1639). Client: `FtpClient.storeUnique()`
  (`ClientFtpOutputStream.getStoredName()`), and `LPSV`/`LPRT` when a server refuses `PASV` or `EPRT`.
- `CLNT` (server, shown by `STAT`). Client: `status()`/`status(path)` (STAT), `nameList()` (NLST), `reinitialize()`
  (REIN, then logs in again), `clearCommandChannel()` (CCC); it sends `ABOR` when a download is closed before its end
  (`setAbortOnClose(false)` to not) and `CLNT parley-ftp <version>` to servers that list it (`setSendClientName(false)`
  to not).
- `SPSV`/`SPDT` (draft-rosenau-ftp-single-port) and `MODE Z` with `OPTS MODE Z LEVEL` (draft-preston-ftpext-deflate),
  both in `FEAT`. Client: `FtpClient.setUseSinglePort()` and `setCompression()`, off by default.
- `AVBL`, `DSIZ`, `RMDA`, `THMB` and `CSID` (draft-peterson-streamlined-ftp-command-extensions). Client:
  `FtpClient.getFreeSpace()`, `getDirectorySize()`, `deleteRecursively()`, `getThumbnail()`, `identify()`.
- `MFMT`, `MFCT` and `MFF` (draft-somers-ftp-mfxx): modification and creation times, `UNIX.mode`, and (ADMIN only)
  `UNIX.owner`/`UNIX.group`. Client: `FtpClient.setModificationTime()`, `setCreationTime()`, `setFacts()`;
  `FtpClientFile.setLastModified()` uses `MFMT` when the server has it, else the `SITE` command as before
  (`FtpClient.setUseModifyFacts(false)` to always use `SITE`).
- File hashes: `HASH` (draft-ietf-ftpext2-hash) with `OPTS HASH` and `RANG`, and `XCRC`, `XMD5`, `XSHA1`,
  `XSHA256`, `XSHA512`; SHA-256, SHA-512, SHA-1, MD5 and CRC32. Client: `FtpClient.hash()`.
- `LANG` (RFC 2640), English only, listed in `FEAT` as `LANG EN*`. Client: `FtpClient.setLanguage()` and
  `getLanguages()`.
- Virtual hosts: `HOST` (RFC 7151), listed in `FEAT`. `FtpServer.addVirtualHost(name, root)` /
  `JFtp.virtualHosts` give each host its own root; the name must match TLS's (SNI); `REIN` forgets it. The client
  sends `HOST` before `AUTH` and `USER` (`FtpClient.setVirtualHost(name)`, else the name it connects to;
  `setSendHost(false)` to not), and a virtual host is also the name used for TLS. See the README.
- `FtpClient.getInputStream(path, ascii, startingPos, endingPos, bufferSize)` and
  `getOutputStream(path, ascii, startingPos, endingPos, bufferSize)` (and `ClientFtpInputStream` /
  `ClientFtpOutputStream` constructors with a range): `RANG` then `RETR` or `STOR`. A download from a server
  without `RANG` starts at the position as with `REST` and stops at the end of the range itself; an upload
  stores nothing if the `RANG` is refused. See the README, "Octet ranges (RANG)".

### Changed

- `TYPE`, `MODE` and `STRU` with a value that isn't implemented get `504` (RFC 959), not `501`; `501` is for bad
  syntax. `TYPE A N`, `TYPE L 8` and `TYPE U` are accepted.
- A `STOR` through a temporary file replaces the target in one step where the store can (it moved the old file aside first, so a download could find no file for a moment).
- Dependencies: parley-net and parley-files 1.1.0.
- The 226 and 426 replies that report a byte count say "transferred" (were "transfered").

### Fixed

- `CCC` and `REIN` end TLS on the control connection both ways (RFC 4217 section 12.3): the server sends close_notify
  and reads the client's, which was taken for a command. `CCC` keeps `PBSZ`/`PROT`, so data connections stay protected
  (they were clear after it), and gets `533` when there was no `AUTH TLS`.

- `STRU` sent a second reply (`215` and the server's name, copied from `SYST`) after its own, so a client read
  it as the reply to its next command.

## parley-ftp 1.0.0 (2026-10-16)

BjlNetFtp is now **parley-ftp**, part of the Parley library family. The code is the same as
BjlNetFtp 1.0.0-SNAPSHOT (below, never released under that name); only names changed.

### Changed (needs a code change)

- Maven coordinates: `us.bringardner:bjl_net_ftp` is now `us.bringardner.parley:parley-ftp`.
- Packages: `us.bringardner.net.ftp` (and `.client`, `.server`, `.server.commands`, ...) is now
  `us.bringardner.parley.ftp`.
- Module name (`Automatic-Module-Name`): `us.bringardner.parley.ftp` (none was set before).
- Property names that start with a class name change with the package, for example
  `us.bringardner.net.ftp.server.FtpServer.<name>` is now `us.bringardner.parley.ftp.server.FtpServer.<name>`.
- Dependencies: `bjl_core`, `bjl_io`, `bjl_file_system` and `bjl_net_framework` are now
  `parley-core`, `parley-io`, `parley-files` and `parley-net`.
- `FtpClientFile.splitMlsxEntry` and `FtpClientFile.mlsxName`, deprecated pass-throughs in BjlNetFtp, are
  removed: use `ListEntry.splitMlsxEntry` and `ListEntry.mlsxName`.

### Added

- `ListEntry` reads symbolic links: a `LIST` line `name -> target` gives the name `name` and the target, and
  an `MLST`/`MLSD` type `OS.unix=slink:target` (or `OS.unix=symlink`) is type `ListEntry.TYPE_LINK`
  (it was read as a directory). `ListEntry.getLinkTarget()` and `FtpClientFile.getLinkTarget()` give the
  target as the server wrote it.
- Stream buffer sizes: `FtpClient.getInputStream(path, ascii, startingPos, bufferSize)`,
  `getOutputStream(path, ascii, append, bufferSize)`, and `FtpClientFile` overloads, take the size of the
  stream's buffer (0 for `getTransferBufferSize()`, at least 8 KB). The streams report it with
  `getBufferSize()`.

- **`JFtp.uploadMode`** (`FtpServer.setUploadMode`): `atomic` (default, as before: the upload goes to a
  temporary file and replaces the target when complete) or `inPlace` (the upload goes straight into the
  target, and one that breaks leaves what arrived, which `REST` and `STOR` can carry on). See the README's
  "Uploads and resuming".
### Changed (no code change needed)

- **A link looks and acts like the file or directory it leads to, and a write never changes the
  original.** An administrator makes files visible to users with links, to avoid copies, and the users are
  not to know. `LIST`, `MLSD`, `MLST` and `NLST` show a link as what it leads to (no arrow, no `slink`
  type, the target's size and facts), and reading, `CWD`, `SIZE` and `MDTM` work through it. `DELE`, `RMD`
  and `RNFR`/`RNTO` on a link act on the link only. A write replaces the link with a regular file, so
  what it led to is never changed: `STOR` stores a new file in its place; `APPE`, `SITE CHMOD` and
  `SITE modDate` first make that regular file a copy of what the
  link led to (with its permissions and time) and then apply to the copy. A linked *directory* isn't
  copied, so `SITE CHMOD` and `SITE modDate` on one are refused (`450 Permission denied.`); work inside it
  happens in the directory it leads to. (A store used to replace the link, an append changed the
  original, and chmod and modDate changed the original's mode and time.) Links that lead outside the root
  still need the symlink policy (`allowedTargets`).
- **`REST` then `STOR` carries on only an upload the server knows is unfinished.** It was accepted for
  any file whose length equalled the marker, and then appended to it. A client that resumes by asking
  `SIZE` and sending the rest of its file, after an upload interrupted over an existing file, was given the
  old file's length, so the new data was appended to the old file, which is neither version. It is now
  refused (`450`) and the client stores the file again. In the default `atomic` mode an interrupted upload
  leaves nothing (as before), so there is nothing to resume; resuming works with the new `inPlace` mode.
  `APPE` is unchanged.
- **Permissions are the administrator's control.** `STOR` now honors a file's write permission: a file
  that can't be written is refused (`550 Permission denied.`) like `APPE` always was. An upload used to
  replace a read-only file, because it goes to a temporary file that is renamed over it. A link has the
  permissions of what it leads to, so a link is made read-only by making the file it leads to read-only,
  and a directory that can't be written keeps its entries (links included) from being deleted, renamed or
  replaced, as for any file.
- `SITE CHMOD` takes owning the file, not being able to write it, so a read-only file can be made writable
  again.

## 1.0.0 (unreleased)

The first release. This section covers the changes since the review that started on 2026-09-29.

Requires Java 11, `bjl_core` 1.3.1, `bjl_io` 1.1.1 and `bjl_net_framework` 1.1.0 (snapshots until
those are released). They are published to GitHub Packages and the pom names the repository.

### Security

- **FTPS clients check the server's host name.** `FtpClient` accepted any certificate its trust
  managers accepted, for any host, with both explicit (AUTH TLS) and implicit TLS. It now does the
  HTTPS host name check and sends SNI (`bjl_core`'s `TlsSockets`). `setVerifyHostname(false)` or the
  `VerifyHostname` property turns the check off for a server whose certificate doesn't match the name
  used to reach it. Data connections resume the control connection's TLS session and are unchanged.
- **No clear text login after AUTH TLS fails.** When the server accepted AUTH but TLS couldn't be set
  up, the client tried the next mechanism on the broken connection and, if the server refused it, logged
  in over the plain connection: a server or attacker in the middle could get the user name (and
  password) in clear text. A failed TLS setup after an accepted AUTH now closes the connection and
  `connect()` throws an `IOException`. A server that refuses AUTH still gets a plain login unless
  `setRequireSecure(true)` is set.
- **Passwords are kept out of logs.** The argument of a `PASS` command is replaced before it reaches
  a log or the session dialog.
- **Replies don't reveal the server's real paths.** Every reply goes through `hideRealPaths()`, so a
  message that quotes a path (an exception's message, say) shows the path the client sees, not where
  the user's root really is on the server.
- **Symbolic links and the user's root (BJL-17).** A path is resolved inside the user's root, and
  `FtpServer.SymlinkPolicy` decides where a link may point. With `STRICT`, the default, its real path
  must also be inside the root, so a link can't be used to reach other files.

### Server

- The `150` reply is sent before the transfer thread starts. A small transfer could finish, and send
  its `226`, before the `150`, which confused clients.
- An unexpected close of the control connection works like `ABOR` (RFC 959): a running transfer is
  stopped and passive listeners and data sockets are released, so no ports, threads or files stay open.
- The passive (PASV / EPSV) listener is closed after its one connection; it used to stay open.
- Active mode (PORT / EPRT) connects with a connect timeout. The timeout used to be passed as the local
  port, so the server tried to bind port 10.
- `SITE` sent two replies to one command, and text with line breaks went out as extra lines without a
  reply code. Multi-line text is sent as an RFC 959 multi-line reply, and each command gets one reply (BJL-26).
- Accounts (BJL-4): a login that needs an account gets `530` (it was `332`, which says the password
  was accepted), and the password is kept for one `ACCT`, which retries the login as `user@account`.
- The greeting is `220` (it was `200`, which curl rejects; BJL-30).
- `LIST` dates are written the way `ls` writes them (BJL-45): English month names whatever the server's
  locale, the day padded with a space ("Oct  1"), the time for files changed in the last six months and
  the year for older (and future) ones.
- `MLSx` `modify=` and `MDTM` times are written as `YYYYMMDDHHMMSS.sss` (BJL-36) in UTC, as RFC 3659
  requires; they used to be in the JVM's time zone, so clients saw times shifted by the server's UTC
  offset (BJL-37). `LIST` dates stay in local time, like `ls`.
- `MLST` sends the whole path name (BJL-48), `FEAT` lists `UTF8` (RFC 2640) and `OPTS MLST` is supported
  (BJL-50).
- TLS data connections end with just `close_notify`. Java's close of a TLS 1.3 socket sends a
  `user_canceled` alert first, which GnuTLS clients such as FileZilla and lftp report as a fatal error
  on every listing and download (BJL-2).
- Replies, and the session's transfer threads, use locks instead of `synchronized`, so a session on a
  virtual thread doesn't hold on to its carrier thread while a reply waits for a slow client (Java
  21-23, BJL-52). Transfer threads are started and managed by `bjl_net_framework`'s server (BJL-60).

### Client

- Passive mode connects to the control connection's host and ignores the address in the PASV reply by
  default, like curl's `--ftp-skip-pasv-ip`: servers behind NAT often send a private address.
- Active mode listens before sending `PORT` / `EPRT` (servers may connect as soon as they get it), and
  it used to send `PORT` with no address, which servers reject. `EPRT` is used for IPv6 (RFC 2428).
- Data connections resume the control connection's TLS session (BJL-18), which servers such as vsftpd
  (`require_ssl_reuse`) and FileZilla Server require. In active mode TLS starts after the `1xx` reply, so
  a refused session can be retried (BJL-28), and a `522` reply after the handshake is handled.
- Passive mode connects the data connection before sending the transfer command: servers such as vsftpd
  wait for it before they send the `1xx` reply.
- `TYPE` is sent only when it changes, not before every transfer, one round trip less per file (BJL-34).
- If the client loses track of where the control connection is in the conversation, it drops the
  connection, so the next command reconnects instead of reading the wrong reply.
- Listing parsing: `MLSx` entries are split into facts and path name as RFC 3659 section 7.2 says (a
  path name may contain spaces or `;`, a fact a space), names with non-ASCII owners or groups are no longer
  garbled, and address octets over 127 are no longer negative.
- Commands and data connections use locks instead of `synchronized`, so many clients used from virtual
  threads don't stall on Java 21-23 (BJL-58).
- `ListEntry`: the LIST / MLSx entry parsing, public and shared with `bjl_file_system_ftp`'s `FtpFile`, which
  had its own copy (with the old non-ASCII bug). `FtpClientFile.splitMlsxEntry` and `mlsxName` are
  deprecated pass-throughs to it.
- `getLastActivity()` was always 0 (its field was never updated); it now says when the control
  connection was last used.

### Performance

- Directory listings go out through one 64 KB buffer that is flushed once (BJL-30), and multi-line
  replies such as `FEAT` are sent with one flush (BJL-35), not one TCP segment or TLS record per line.
- Link targets allowed by the server are resolved once per session, not for every file checked, such as
  every entry of an `MLSD` listing (BJL-32).
- Socket buffers are sized by the operating system (TCP auto tuning) unless a size is configured, and are
  set before connecting so window scaling applies (BJL-29).

### Changed (may need a code change)

- An FTPS client connecting to a server whose certificate doesn't match the host name now fails; use
  `setVerifyHostname(false)` for such a server.
- An FTPS client whose server accepts AUTH TLS but whose TLS fails gets an `IOException` from `connect()`
  instead of continuing without TLS.
- `MLSx` and `MDTM` times are UTC, not the server's local time.
