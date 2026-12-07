/**
 * <PRE>
 * 
 * Copyright Tony Bringarder 1998, 2025 <A href="http://bringardner.com/tony">Tony Bringardner</A>
 * 
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       <A href="http://www.apache.org/licenses/LICENSE-2.0">http://www.apache.org/licenses/LICENSE-2.0</A>
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *  </PRE>
 *   
 *   
 *	@author Tony Bringardner   
 *
 *
 * ~version~V000.01.55-V000.01.53-V000.01.48-V000.01.47-V000.01.46-V000.01.42-V000.01.41-V000.01.37-V000.01.35-V000.01.33-V000.01.30-V000.01.25-V000.01.18-V000.01.12-V000.01.09-V000.01.07-V000.01.05-V000.00.02-V000.00.01-V000.00.00-
 */
/*
 * Created on Dec 14, 2004
 *
 */
package us.bringardner.parley.ftp.server;


import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;

import javax.net.ServerSocketFactory;
import javax.net.SocketFactory;
import javax.net.ssl.SSLSocket;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.ftp.FTP;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.credential.PasswordCredential;
import us.bringardner.parley.io.IoUtils;
import us.bringardner.parley.net.server.AbstractCommandProcessor;
import us.bringardner.parley.net.server.IRequestContext;
import us.bringardner.parley.net.server.BlockingServer;

/**
 * @author Tony Bringardner
 *
 */
public class FtpRequestProcessor extends AbstractCommandProcessor implements FTP {

	private static final long serialVersionUID = 1L;

	public static final int TYPE_ASCII	 = 0;
	public static final int TYPE_IMAGE	 = 1;


	public static final String PARAMETER_ROOT = "userRoot";
	public static final String PARAMETER_DEFAULT_DIRECTORY = "defaultDir";

	public class StreamController {
		/** A lock, not synchronized: start() sends a reply, which can block (BJL-52). */
		private final java.util.concurrent.locks.ReentrantLock controlLock = new java.util.concurrent.locks.ReentrantLock();
		private FtpServerStream stream = new FtpServerStream();

		// Abort the transfer (ABOR)
		public void abort() throws IOException {
			controlLock.lock();
			try {
				FtpServerStream current = stream;
				current.lock.lock();
				try {
					if( !current.isActive()) {
						reply(us.bringardner.parley.ftp.FTP.REPLY_226_CLOSING_DATA_CON,"No transfer in progress. ABOR command successful");
					} else {
						// The transfer thread sends 426 followed by 226
						current.abort();
					}
				} finally {
					current.lock.unlock();
				}
			} finally {
				controlLock.unlock();
			}
		}

		/**
		 * @return the bytes the current transfer has moved so far, or -1 when none is in progress
		 * @since 1.1.0
		 */
		public long getBytesTransferred() {
			controlLock.lock();
			try {
				return stream.isActive() ? stream.getBytesTransferred() : -1;
			} finally {
				controlLock.unlock();
			}
		}

		/**
		 * @return true if a data transfer has been started and has not sent its final reply.
		 */
		public boolean isTransferInProgress() {
			controlLock.lock();
			try {
				return stream.isActive();
			} finally {
				controlLock.unlock();
			}
		}

		/**
		 * Send the preliminary reply and start the transfer.
		 * <p>
		 * The 150 reply MUST be sent before the transfer thread is started. Otherwise a small
		 * transfer can complete, and send its 226, before the 150 is written, and the client
		 * sees the replies out of order.
		 * 
		 * @return true if the transfer was started, false if it was refused (a 425 has been sent).
		 */
		public boolean start(FtpServerStream next, String message) throws IOException {
			controlLock.lock();
			try {
				if(stream.isActive()) {
					next.discard();
					reply(REPLY_425_CANT_OPEN_DATA_CON, "Data transfer already in process");
					return false;
				}
				reply(REPLY_150_FILE_STATUS_OK, message);
				stream = next;
				try {
					/*
					 * The server runs and manages the transfer thread (BJL-60): the same kind
					 * of thread as the session (virtualThreads), stopped when the session ends
					 * or the server stops.
					 */
					getServer().startTask(FtpRequestProcessor.this, next);
				} catch (IllegalStateException e) {
					// The session is ending or the server is stopping
					next.discard();
					reply(REPLY_426_CON_CLOSED, "Transfer not started: "+e.getMessage());
					return false;
				}
				return true;
			} finally {
				controlLock.unlock();
			}
		}

		public boolean start(FtpServerStream next) throws IOException {
			return start(next, "Opening "+(next.processor.isAsciiMode() ? "ASCII":"BINARY")+" mode data connection");
		}
	}
	/* 
	 * This is used to temporarily store vales that are provided in
	 * one command and the needed by another commnad (USER & PASS for instance).
	 */ 
	private Map<String, Object> tempStorage = new HashMap<String, Object>();  

	private String rootName ;
	/** The root's absolute path with "." and ".." resolved lexically (symbolic links NOT resolved) */
	private String rootAbsolute;
	/** normalize(rootName), computed once per root (BJL-32) */
	private String rootCanonical;
	/** The server's allowed link targets and their canonical forms, cached per session (BJL-32) */
	private java.util.List<String> allowedTargetsFor;
	private java.util.List<String> allowedTargetsCanonical;
	private volatile int rootNameLen = 0;
	private FileSource ftpRoot ;
	private FileSource currentDir ;
	private FileSourceFactory factory;
	private volatile int representationType = TYPE_ASCII;
	/** The host chosen with HOST (RFC 7151), lower case; null until one is */
	private volatile String virtualHost;


	private FileSource tmp;
	private transient PassiveSocket pasvSocket; 	
	private volatile boolean passive = false;
	private transient Socket dataSocket;

	//  Time out if inactive
	private volatile int activityTimeOut = 10 * (60*1000);

	private volatile boolean channelSecure = false;
	private volatile int pbsz=-1;
	/** Data channel protection level set by PROT, null until PROT is sent (see isDataChannelSecure) */
	private String protLevel = null;
	private volatile int linger = -2;
	public transient StreamController transferInProcess = new StreamController();



	public FileSource getFtpRoot() {
		return ftpRoot;
	}

	/** This session's own reference to a lock domain, for a root no server registered (see lockFile), or null. */
	private transient us.bringardner.parley.net.lock.LockDomain sessionDomain;

	/**
	 * The file's lock, for an upload, a delete or a rename: taken at once, or the client is told the
	 * file is busy (450) and null is returned. It reaches the other sessions here and the servers
	 * that share the store (see {@link FtpServer#PROPERTY_SHARED_STORE}); downloads don't take it.
	 *
	 * @return the lock (close it when the change is done, from any thread), or null if busy
	 * @since 1.1.0
	 */
	public FtpFileLock lockFile(FileSource f) throws IOException {
		us.bringardner.parley.net.lock.StoreLocks locks = us.bringardner.parley.net.lock.StoreLocks.get();
		us.bringardner.parley.net.lock.LockDomain d = locks.acquireFor(f);
		if( d == null && sessionDomain == null ) {
			// a root outside every server's (a virtual host added while running, say): this session's own
			sessionDomain = locks.acquire(getFtpRoot(), us.bringardner.parley.net.lock.StoreLocks.sharing(FtpServer.FTP_PREFIX+"."+FtpServer.PROPERTY_SHARED_STORE));
			d = locks.acquireFor(f);
		}
		if( d == null ) {
			return FtpFileLock.NONE; // outside every store: nothing to keep out
		}
		us.bringardner.parley.net.lock.NamedLock l = null;
		try {
			// not reentrant: an upload of this session still running holds it
			l = d.request(us.bringardner.parley.net.lock.StoreLocks.fileLockName(d, f)).exclusive().reentrant(false).tryAcquire();
		} catch (IllegalStateException heldHere) {
			l = null;
		} catch (IOException | RuntimeException e) {
			locks.release(d);
			throw e;
		}
		if( l == null ) {
			locks.release(d);
			reply(REPLY_450_FILE_ACTION_FAILED, getDisplayFileName(f.getName())+": the file is busy (another upload or change is under way); try again later");
			return null;
		}
		return new FtpFileLock(d, l);
	}

	/**
	 * A directory's entries as clients may see them: without the store's lock directory.
	 * @return the entries; none if the directory can't be listed
	 * @since 1.1.0
	 */
	public FileSource[] listVisible(FileSource dir) throws IOException {
		FileSource[] list = dir.listFiles();
		if( list == null ) {
			return new FileSource[0];
		}
		java.util.List<FileSource> ret = new java.util.ArrayList<FileSource>(list.length);
		for(FileSource f : list) {
			if( !us.bringardner.parley.net.lock.StoreLocks.get().isLockFile(f) ) {
				ret.add(f);
			}
		}
		return ret.toArray(new FileSource[0]);
	}

	public void setFtpRoot(FileSource ftpRoot) throws IOException {

		logDebug("Set ftpRoot = "+ftpRoot.getAbsolutePath());
		if( !ftpRoot.exists() ){
			if(!ftpRoot.mkdirs()) {
				throw new IOException("Cannot create ftp root at "+ftpRoot);
			}
		} else if( !ftpRoot.isDirectory() ) {
			throw new IllegalArgumentException("The FTP root is not a directory: "+ftpRoot);
		}
		this.ftpRoot = ftpRoot;

		//  This is just to improve performance determining the display file name.
		try {
			rootName = ftpRoot.getCanonicalPath();
			logDebug("rootName="+rootName);
		} catch (IOException e) {
			e.printStackTrace();
			rootName = "Undefined";
		}
		rootNameLen = rootName.length();
		rootAbsolute = normalize(ftpRoot.getAbsolutePath());
		rootCanonical = normalize(rootName);

		setCurrentDir(ftpRoot);
	}


	/**
	 * Answer a login the user registry couldn't check (a database outage, say): 421, try
	 * again later, and close the connection (RFC 959: 421 closes it). Not counted as a failed login.
	 *
	 * @param reason why, for the log
	 */
	public void unavailable(String reason) throws IOException {
		logError("Can't check the login of "+getTempValue(USER)+": "+reason);
		reply(REPLY_421_SERVICE_NOT_AVAILIBLE,"Can't check logins now, try again later");
		stop();
	}

	/**
	 * Log in as the user given with USER (as user@account after ACCT) with this password. The
	 * server's user registry checks it; a refused login is counted, and answered late, by the
	 * session (parley-net's login limits). When it is good, the user's root ({@value #PARAMETER_ROOT})
	 * and starting directory ({@value #PARAMETER_DEFAULT_DIRECTORY}) attributes, when the
	 * registry gives them, are made if missing and used.
	 *
	 * @return AUTHENTICATED when the user is logged in; REFUSED for a wrong password, an
	 * unknown user, no USER yet, or a connection that must use TLS and doesn't; UNAVAILABLE when
	 * the registry can't answer now (not a wrong password)
	 * @throws IllegalStateException when the server has no user registry
	 */
	public AuthenticationResult authenticate(String password) throws IOException{

		String user = (String)getTempValue(USER);

		if( isTlsRequiredButMissing() ) {
			// the password never reaches the registry on a connection that isn't protected
			return AuthenticationResult.refused("TLS is required");
		}

		if( user == null || password == null ) {
			return AuthenticationResult.refused("no USER");
		}
		String acct = (String)getTempValue(ACCT);
		if( acct != null ) {
			user = user+"@"+acct;
		}

		PasswordCredential credential = new PasswordCredential(user, password.toCharArray(), getRequester());
		AuthenticationResult result;
		try {
			result = authenticate(credential);
		} finally {
			credential.clear();
		}

		ParleyPrincipal principal = result.getPrincipal();
		if( result.getStatus() == AuthenticationResult.Status.AUTHENTICATED && principal != null ){
			Object path = principal.getAttribute(PARAMETER_ROOT);

			if( path != null) {
				FileSource dir = createNewFile(path.toString());
				if( dir.isFile() ) {
					//  It MUST exists.
					// unique situation where we want to crate the directory in not exists
					throw new IOException("cannot set user root to a file ="+dir);
				}
				if( !dir.exists()) {
					if( !dir.mkdirs()) {
						throw new IOException("cannot create user root ="+dir);
					}
				}

				setFtpRoot(dir);
			}

			path = principal.getAttribute(PARAMETER_DEFAULT_DIRECTORY);

			if( path != null ) {
				FileSource dir = createNewFile(path.toString());
				if( dir.isFile() ) {
					//  It MUST exists.
					// unique situation where we want to crate the directory in not exists
					throw new IOException("cannot set user directory to a file ="+dir);
				}
				if( !dir.exists()) {
					if( !dir.mkdirs()) {
						throw new IOException("cannot create user directory ="+dir);
					}
				}
				setCurrentDir(dir);
			}
		}

		return result;
	}

	/**
	 * A command's own permission check (one that depends on its arguments, so the command
	 * processor's check before the command can't do it). A refusal is answered and logged the same
	 * way as the dispatcher's ({@link #refuse(String, String)}). When the registry can't answer now,
	 * the session is answered 421 and closed ({@link #replyPermissionUnavailable}).
	 *
	 * @param command the command, for the reply and the log (e.g. "SITE CHMOD")
	 * @param needed the permission needed, on the server as a whole
	 * @return true when allowed; false when a reply has been sent
	 */
	public boolean requirePermission(String command, ParleyPermission needed) throws IOException {
		AuthorizationResult result = checkPermission(needed, null);
		switch (result.getStatus()) {
			case ALLOWED:
				return true;
			case UNAVAILABLE:
				permissionUnavailable(needed.getName(), result.getReason());
				return false;
			default:
				refuse(command, reportMissingPermission(command, needed));
				return false;
		}
	}

	/**
	 * The dispatcher's refusal of a command the session may not run: 530 when nobody is logged in,
	 * 550 when the user lacks the permission. RFC 959 has no "forbidden" reply; 550 is "requested
	 * action not taken ... no access", and clients handle it after any command.
	 */
	@Override
	protected void replyNotAuthorized(us.bringardner.parley.net.server.ICommand command, String reason) throws IOException {
		refuse(command.getName(), reason);
	}

	/**
	 * Refuse a command: "530 COMMAND refused: nobody is logged in", or "550 COMMAND refused:
	 * tony doesn't have the write permission".
	 *
	 * @param command the command refused
	 * @param reason from {@link #reportMissingPermission(String, ParleyPermission)}
	 */
	public void refuse(String command, String reason) throws IOException {
		int code = getPrincipal() == null ? REPLY_530_USER_NOT_LOGGED_IN : REPLY_550_ACTION_NOT_TAKEN;
		reply(code, command+" refused: "+reason);
	}

	/**
	 * Refuse a command that needs a login when nobody is logged in (530), logged like the
	 * dispatcher's refusals.
	 * @param command the command refused
	 */
	public void refuseNotLoggedIn(String command) throws IOException {
		// nobody is logged in, so the permission isn't named
		refuse(command, reportMissingPermission(command, null));
	}

	/** RFC 959: 421 closes the control connection. */
	@Override
	protected void replyTooManyLoginFailures() throws IOException {
		reply(REPLY_421_SERVICE_NOT_AVAILIBLE, "Too many failed logins, closing");
	}

	/**
	 * The user registry can't answer a permission check now: 421 and close (RFC 959: 421 can
	 * answer any command, and closes the connection). Not "not authorized" (parley-iam rule 6).
	 */
	@Override
	protected void replyPermissionUnavailable(us.bringardner.parley.net.server.ICommand command) throws IOException {
		// the command processor has logged why
		reply(REPLY_421_SERVICE_NOT_AVAILIBLE,"Can't check permissions now, try again later");
		stop();
	}

	/**
	 * A command failed with an unexpected error (logged by the command loop): RFC 959's 451,
	 * "Requested action aborted: local error in processing". The session goes on.
	 */
	@Override
	protected void replyCommandFailed(IRequestContext request) throws IOException {
		String command = request.getFirstToken();
		reply(REPLY_451_ACTION_ABORTED_LOCAL_ERROR, (command == null ? "The command" : command)+" failed: local error in processing");
	}

	/**
	 * The server is closing this session on its own: RFC 959's 421, "Service not available,
	 * closing control connection", which may answer any command.
	 */
	@Override
	public void replyClosing(us.bringardner.parley.net.server.CloseReason reason) throws IOException {
		String why;
		switch (reason) {
			case IDLE:
				why = "Idle for too long, closing";
				break;
			case LOGIN_TIME_LIMIT:
				why = "Not logged in in time, closing";
				break;
			default:
				why = "The server is shutting down";
				break;
		}
		reply(REPLY_421_SERVICE_NOT_AVAILIBLE, why);
	}

	private void permissionUnavailable(String what, String reason) throws IOException {
		logError(what+" not checked: "+reason);
		reply(REPLY_421_SERVICE_NOT_AVAILIBLE,"Can't check permissions now, try again later");
		stop();
	}


	/**
	 * Resolve a client supplied path to a file inside the user's FTP root.
	 * <p>
	 * The path is treated as a virtual path: absolute paths start at the user's root,
	 * relative paths start at the current directory, and "." / ".." are resolved lexically
	 * with ".." at the root staying at the root (chroot semantics). The result is then
	 * checked with canonical paths, which also rejects symbolic links that point outside
	 * the root.
	 * 
	 * @return the file, or null if the path is invalid or outside the user's root.
	 */
	public FileSource createNewFile(String path){
		if( path == null ) {
			return null;
		}
		try {
			FileSource root = getFtpRoot();
			path = path.trim();
			if( path.indexOf('\0') >= 0 ) {
				return null;
			}
			// Windows drive letters (C:...) are never valid virtual paths
			if( path.length() > 1 && path.charAt(1) == ':' ) {
				return null;
			}

			boolean isAbsolute = path.startsWith("/") || path.startsWith("\\");
			Deque<String> segments = new ArrayDeque<String>();
			if( !isAbsolute ) {
				// The client's view of the current directory (not its canonical path,
				// which is outside the root when the directory was reached through a link)
				String cwd = getVirtualPath(getCurrentDir());
				addSegments(segments, cwd);
			}
			addSegments(segments, path);

			if( segments.isEmpty() ) {
				return root;
			}
			StringBuilder rel = new StringBuilder();
			for(String seg : segments) {
				if( rel.length() > 0 ) {
					rel.append('/');
				}
				rel.append(seg);
			}
			FileSource ret = root.getChild(rel.toString());
			if( !isInsideRoot(ret) ) {
				logInfo("Rejected path outside of root: "+path);
				return null;
			}
			if( us.bringardner.parley.net.lock.StoreLocks.get().isLockFile(ret) ) {
				// the store's locks: no client may see or change them
				logInfo("Rejected path in the lock directory: "+path);
				return null;
			}
			return ret;
		} catch (IOException e) {
			logError("Error resolving path "+path, e);
			return null;
		}
	}

	private static void addSegments(Deque<String> segments, String path) {
		for(String seg : path.split("[/\\\\]+")) {
			if( seg.isEmpty() || seg.equals(".")) {
				continue;
			}
			if( seg.equals("..")) {
				// ".." at the root stays at the root
				segments.pollLast();
			} else {
				segments.addLast(seg);
			}
		}
	}

	/**
	 * @return true if the client may use this file: it must be inside the user's root on
	 * the virtual (lexical) path, and, depending on {@link FtpServer.SymlinkPolicy}, where it
	 * really is (its canonical path, with symbolic links resolved) must be allowed too:
	 * <ul>
	 * <li>STRICT (default): the canonical path must be inside the root, so a link cannot
	 *     lead outside it.</li>
	 * <li>ALLOWED_TARGETS: the canonical path must be inside the root or inside one of
	 *     the server's allowedLinkTargets.</li>
	 * <li>FOLLOW: any link inside the root is followed.</li>
	 * </ul>
	 * In every mode ".." cannot leave the root, and the root itself may be a link.
	 */
	/**
	 * True if this path is a symbolic link. An administrator makes files visible to users with
	 * links, to avoid copies, and a client is not to know: it sees an ordinary file or directory,
	 * which it can delete or rename (that acts on the link, never on what it leads to).
	 */
	public boolean isLink(FileSource file) {
		try {
			return file != null && file.getLinkedTo() != null;
		} catch (IOException | RuntimeException e) {
			return false;
		}
	}

	/**
	 * A write to a link replaces the link with a regular file, so what it led to is never changed.
	 * When what is written is the file's current content (an append, or a change to its mode or
	 * time) the regular file starts as a copy of it, with the same permissions and modified time.
	 *
	 * @return the file to write to: the copy that now has the link's name, or the argument if
	 * it isn't a link to a file
	 */
	public FileSource replaceLinkWithCopy(FileSource link) throws IOException {
		if( !isLink(link) || !link.isFile() ) {
			return link;
		}
		FileSource dir = link.getParentFile();
		if( dir == null ) {
			throw new IOException("No directory for "+link.getName());
		}
		FileSource copy = dir.getChild("."+link.getName()+"."+Long.toHexString(java.util.concurrent.ThreadLocalRandom.current().nextLong() & Long.MAX_VALUE)+".ftp-copy");
		try {
			us.bringardner.parley.files.FileSourceCopy.copy(link, copy);
			// it is what the client saw: the same permissions and time
			copy.setOwnerReadable(link.canOwnerRead());
			copy.setOwnerWritable(link.canOwnerWrite());
			copy.setOwnerExecutable(link.canOwnerExecute());
			copy.setGroupReadable(link.canGroupRead());
			copy.setGroupWritable(link.canGroupWrite());
			copy.setGroupExecutable(link.canGroupExecute());
			copy.setOtherReadable(link.canOtherRead());
			copy.setOtherWritable(link.canOtherWrite());
			copy.setOtherExecutable(link.canOtherExecute());
			copy.setLastModifiedTime(link.lastModified());
			// deleting a link removes the link and not what it leads to
			if( !link.delete() ) {
				throw new IOException("Can't replace "+link.getName());
			}
			if( !copy.renameTo(link) ) {
				throw new IOException("Can't replace "+link.getName());
			}
		} catch (IOException | RuntimeException e) {
			copy.delete();
			throw e;
		}
		return link;
	}

	public boolean isInsideRoot(FileSource file) {
		if( file == null || rootName == null ) {
			return false;
		}
		try {
			// 1. Lexically inside the root (".." resolved, links not followed)
			String lexical = normalize(file.getAbsolutePath());
			if( relativeTo(lexical, rootAbsolute) == null && relativeTo(lexical, rootCanonical) == null ) {
				return false;
			}
			FtpServer.SymlinkPolicy policy = getSymlinkPolicy();
			if( policy == FtpServer.SymlinkPolicy.FOLLOW ) {
				return true;
			}
			// 2. Where it really is
			String canonical = normalize(file.getCanonicalPath());
			if( relativeTo(canonical, rootCanonical) != null ) {
				return true;
			}
			if( policy == FtpServer.SymlinkPolicy.ALLOWED_TARGETS ) {
				for(String target : allowedTargetsCanonical()) {
					if( relativeTo(canonical, target) != null ) {
						return true;
					}
				}
			}
			return false;
		} catch (IOException e) {
			logError("Can't resolve "+file, e);
			return false;
		}
	}

	/** @return the FtpServer this session belongs to, null if it was started by some other kind of server */
	public FtpServer ftpServer() {
		BlockingServer server = getServer();
		return server instanceof FtpServer ? (FtpServer) server : null;
	}

	/** @return the FtpServer this session belongs to @throws IllegalStateException if some other kind of server started it */
	public FtpServer requireFtpServer() {
		FtpServer ret = ftpServer();
		if( ret == null ) {
			throw new IllegalStateException("Not started by an FtpServer: "+getServer());
		}
		return ret;
	}

	/** @return how STOR puts an upload in place on this server */
	public FtpServer.UploadMode getUploadMode() {
		FtpServer server = ftpServer();
		return server != null ? server.getUploadMode() : FtpServer.UploadMode.ATOMIC;
	}

	/** @return true if REST n then STOR writes in place from n (see FtpServer.setStoreAtOffset) */
	public boolean isStoreAtOffset() {
		FtpServer server = ftpServer();
		return server != null && server.isStoreAtOffset();
	}

	/** @return true if an earlier upload of this file stopped when it was this long (so REST can carry on) */
	public boolean isUnfinishedUpload(FileSource target, long length) {
		FtpServer server = ftpServer();
		return server != null && server.isUnfinished(target.getAbsolutePath(), length);
	}

	private void markUnfinishedUpload(FileSource target, long length) {
		FtpServer server = ftpServer();
		if( server != null ) {
			server.markUnfinished(target.getAbsolutePath(), length);
		}
	}

	private void clearUnfinishedUpload(FileSource target) {
		FtpServer server = ftpServer();
		if( server != null ) {
			server.clearUnfinished(target.getAbsolutePath());
		}
	}

	private FtpServer.SymlinkPolicy getSymlinkPolicy() {
		FtpServer server = ftpServer();
		return server != null ? server.getSymlinkPolicy() : FtpServer.SymlinkPolicy.STRICT;
	}

	/**
	 * The allowed link targets, canonical. Built once and rebuilt only when the server's list
	 * changes: it used to create a FileSource and resolve every target for every file checked,
	 * e.g. for each entry of an MLSD listing (BJL-32).
	 */
	private synchronized java.util.List<String> allowedTargetsCanonical() throws IOException {
		FtpServer server = ftpServer();
		if( server == null ) {
			return java.util.Collections.emptyList();
		}
		java.util.List<String> targets = server.getAllowedLinkTargets();
		if( allowedTargetsCanonical == null || !targets.equals(allowedTargetsFor) ) {
			java.util.List<String> ret = new java.util.ArrayList<String>();
			for(String t : targets) {
				FileSource dir = getFactory().createFileSource(t);
				ret.add(normalize(dir.getCanonicalPath()));
			}
			allowedTargetsFor = new java.util.ArrayList<String>(targets);
			allowedTargetsCanonical = java.util.Collections.unmodifiableList(ret);
		}
		return allowedTargetsCanonical;
	}

	/**
	 * A path with "/" separators and "." and ".." resolved, without touching the file system.
	 * @param path a file system path
	 * @return the normalized path
	 */
	public static String normalizePath(String path) {
		return normalize(path);
	}

	/**
	 * @param path a normalized path
	 * @param dir a normalized path
	 * @return true if path is dir or below it (lexically)
	 */
	public static boolean isSameOrBelow(String path, String dir) {
		return relativeTo(path, dir) != null;
	}

	/**
	 * @return the path the client sees for this file ("/" is the user's root), built from
	 * its lexical path so a directory reached through a symbolic link shows as the link's
	 * name, never as the server's real path.
	 */
	public String getVirtualPath(FileSource file) {
		if( file == null ) {
			return "/";
		}
		String rel = relativeTo(normalize(file.getAbsolutePath()), rootAbsolute);
		if( rel == null && rootName != null ) {
			rel = relativeTo(normalize(file.getAbsolutePath()), normalize(rootName));
			if( rel == null ) {
				try {
					rel = relativeTo(normalize(file.getCanonicalPath()), normalize(rootName));
				} catch (IOException e) {
					rel = null;
				}
			}
		}
		if( rel == null ) {
			// Never show a path outside the root
			logInfo("No virtual path for "+file);
			return "/";
		}
		return "/"+rel;
	}

	/**
	 * Resolve "." and ".." lexically and use "/" separators. Keeps a leading "/" or drive.
	 */
	static String normalize(String path) {
		if( path == null ) {
			return null;
		}
		String p = path.replace('\\', '/');
		String prefix = "";
		if( p.startsWith("//") ) {
			prefix = "//"; // UNC
			p = p.substring(2);
		} else if( p.startsWith("/") ) {
			prefix = "/";
			p = p.substring(1);
		} else if( p.length() > 1 && p.charAt(1) == ':' ) {
			prefix = p.substring(0, 2)+"/";
			p = p.length() > 3 ? p.substring(3) : "";
		}
		Deque<String> segs = new ArrayDeque<String>();
		addSegments(segs, p);
		return prefix + String.join("/", segs);
	}

	/**
	 * @return path relative to root (without a leading "/", "" for the root itself),
	 * or null if path is not root or below it. Compares whole path elements.
	 */
	static String relativeTo(String path, String root) {
		if( path == null || root == null ) {
			return null;
		}
		if( path.equals(root) ) {
			return "";
		}
		String prefix = root.endsWith("/") ? root : root+"/";
		return path.startsWith(prefix) ? path.substring(prefix.length()) : null;
	}

	public FileSource getCurrentDir() {
		return currentDir;
	}

	public void setCurrentDir(FileSource newDir) throws IOException {
		if( !isInsideRoot(newDir)) {
			throw new SecurityException("Invalid directory "+newDir);
		}
		if( !newDir.isDirectory() ) {
			throw new IllegalArgumentException("Illegal or non exesting directory "+newDir);
		}

		currentDir = newDir;

	}

	/*
	 * Generate a name that can be displayed without reveling the actual root Directory.
	 */
	public String getDisplayFileName(String name){
		String ret = name == null ? "/":name;

		if( ret.startsWith(rootName)){
			ret = ret.substring(rootNameLen);
			if( ret.length()==0 ) {
				ret = "/";
			} 
		}

		ret =  ret.replace('\\','/');
		if( ret.charAt(0)!= '/'){
			ret = "/"+ret;
		}

		return ret;
	}

	public Socket getDataSocket() {
		Socket ret = null;

		SinglePort sp = singlePort;
		if( sp != null ) {
			// SPSV: wait for the client's SPDT connection to the control port
			singlePort = null;
			try {
				dataSocket = sp.socket.get(activityTimeOut > 0 ? activityTimeOut : FtpServer.DEFAULT_DATA_TIMEOUT, java.util.concurrent.TimeUnit.MILLISECONDS);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				dataSocket = null;
			} catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException | RuntimeException e) {
				logDebug("No SPDT connection for "+sp.id, e);
				dataSocket = null;
			} finally {
				requireFtpServer().removeSinglePort(sp.id);
				if( dataSocket == null ) {
					// gave up waiting: an SPDT connection that comes now (or just came) is closed
					sp.cancel();
				} else {
					sp.closeIfUnused();
				}
			}
		}

		if( pasvSocket != null ){
			ret = pasvSocket.getDataSocket();
		} else {
			ret = dataSocket;
		}

		if( ret != null && ret.isClosed() ) {
			// A data connection is used for one transfer only. If the previous transfer
			// closed it, the client must send a new PASV/PORT first.
			logDebug("Data socket is already closed");
			ret = null;
		}

		if( ret != null ){
			try {

				logDebug("Setting tmout for data Socket tmOut = "+activityTimeOut);
				ret.setSoTimeout(activityTimeOut);
			} catch (SocketException e) {
				e.printStackTrace();
			}
		}
		return ret;
	}

	/**
	 * Set the Data Socket.
	 * Primarily called from the PORT command.
	 * 
	 * @param dataSocket
	 */
	public void setDataSocket(Socket dataSocket) {	
		resetDataConnection();
		this.dataSocket = dataSocket;
	}

	public void setTempValue(String key, Object value){
		tempStorage.put(key,value);
	}

	public Object removeTempValue(String key){
		return tempStorage.remove(key);
	}

	@Override
	public void reply(String text) throws IOException {
		java.util.concurrent.locks.ReentrantLock outputLock = getOutputLock();
		outputLock.lock();
		try {
			super.reply(hideRealPaths(text));
		} finally {
			outputLock.unlock();
		}
	}

	/**
	 * Several reply lines (a multi-line reply) sent with one flush, so they go out together
	 * instead of one TCP segment / TLS record per line (BJL-35). Each line goes through
	 * {@link #hideRealPaths(String)} like any other reply.
	 */
	@Override
	public void reply(java.util.List<String> lines) throws IOException {
		java.util.concurrent.locks.ReentrantLock outputLock = getOutputLock();
		outputLock.lock();
		try {
			java.util.List<String> safe = new java.util.ArrayList<String>(lines.size());
			for (String line : lines) {
				safe.add(hideRealPaths(line));
			}
			super.reply(safe);
		} finally {
			outputLock.unlock();
		}
	}

	/**
	 * A one-line reply sent as is, without {@link #hideRealPaths(String)}. Only for text the
	 * client supplied itself, such as the path an administrator gave to SITE root.
	 */
	public void replyAsIs(int responseCode, String text) throws IOException {
		java.util.concurrent.locks.ReentrantLock outputLock = getOutputLock();
		outputLock.lock();
		try {
			super.reply(translateResponseCode(responseCode)+" "+text);
		} finally {
			outputLock.unlock();
		}
	}

	/**
	 * A path as RFC 959 Appendix II quotes it in a 257 reply: in double quotes, with each double
	 * quote in it doubled ("/a""b" for /a"b).
	 * @param path the path the client sees
	 * @return the quoted path
	 */
	public static String quotePath(String path) {
		return "\""+path.replace("\"", "\"\"")+"\"";
	}

	/**
	 * Replace the server's real path of the user's root in reply text with the path the client
	 * sees ("/srv/ftp/tony/a.txt" becomes "/a.txt"). Every reply goes through here, so error
	 * messages that quote a path (an exception's message, for example) don't reveal where the
	 * files really are (BJL-48; PWD and CWD show only virtual paths since BJL-17).
	 * @param text a reply
	 * @return the text with the real root path removed
	 */
	public String hideRealPaths(String text) {
		if( text == null ) {
			return null;
		}
		String ret = text;
		for (String root : realRootForms()) {
			ret = removeRoot(ret, root);
		}
		return ret;
	}

	/** The ways the root's real path can appear: canonical and absolute, / and native separators. */
	private java.util.Set<String> realRootForms() {
		java.util.Set<String> ret = new java.util.LinkedHashSet<String>();
		for (String p : new String[] { rootName, rootAbsolute, rootCanonical, ftpRoot == null ? null : ftpRoot.getAbsolutePath() }) {
			if( p != null && !p.equals("Undefined") ) {
				String slash = p.replace('\\', '/');
				while( slash.length() > 1 && slash.endsWith("/") ) {
					slash = slash.substring(0, slash.length()-1);
				}
				// a root of "/" (or "C:/") has nothing to hide
				if( slash.length() > 1 && !slash.matches("[A-Za-z]:/?") ) {
					ret.add(slash);
					ret.add(slash.replace('/', '\\'));
				}
			}
		}
		return ret;
	}

	/** Remove root where it is a whole path prefix: followed by a separator or the end of the path. */
	private static String removeRoot(String text, String root) {
		StringBuilder ret = null;
		int from = 0;
		int idx;
		while( (idx = text.indexOf(root, from)) >= 0 ) {
			int end = idx + root.length();
			char next = end < text.length() ? text.charAt(end) : ' ';
			boolean separator = next == '/' || next == '\\';
			boolean pathEnd = !separator && !Character.isLetterOrDigit(next) && next != '.' && next != '_' && next != '-';
			if( separator || pathEnd ) {
				if( ret == null ) {
					ret = new StringBuilder(text.length());
				}
				ret.append(text, from, idx);
				if( pathEnd ) {
					// the root itself
					ret.append('/');
				}
				from = end;
			} else {
				if( ret == null ) {
					ret = new StringBuilder(text.length());
				}
				ret.append(text, from, end);
				from = end;
			}
		}
		if( ret == null ) {
			return text;
		}
		ret.append(text, from, text.length());
		return ret.toString();
	}

	/**
	 * Sends a reply. Text with line breaks is sent as an RFC 959 multi-line reply
	 * ("501-first line", ..., "501 last line"); it used to go out as extra lines with
	 * no code, which a client can't parse (BJL-26).
	 */
	@Override
	public void reply(int responseCode, String text) throws IOException {
		java.util.concurrent.locks.ReentrantLock outputLock = getOutputLock();
		outputLock.lock();
		try {
			String t = text == null ? "" : text;
			if( t.indexOf('\n') < 0 && t.indexOf('\r') < 0 ) {
				super.reply(responseCode, t);
				return;
			}
			String[] lines = t.split("\r\n|\r|\n", -1);
			int last = lines.length-1;
			while( last > 0 && lines[last].trim().isEmpty()) {
				last--;
			}
			if( last == 0 ) {
				super.reply(responseCode, lines[0]);
				return;
			}
			String code = translateResponseCode(responseCode);
			java.util.List<String> out = new java.util.ArrayList<String>(last+1);
			out.add(code+"-"+lines[0]);
			for (int idx = 1; idx < last; idx++) {
				String line = lines[idx];
				// a line in the middle must not look like a reply of its own (RFC 959 4.2)
				if( line.length() >= 3 && Character.isDigit(line.charAt(0)) && Character.isDigit(line.charAt(1)) && Character.isDigit(line.charAt(2))) {
					line = " "+line;
				}
				out.add(line);
			}
			out.add(code+" "+lines[last]);
			// one flush for the whole reply (BJL-35)
			reply(out);
		} finally {
			outputLock.unlock();
		}
	}

	public Object getTempValue(String key){
		return tempStorage.get(key);
	}

	/**
	 *  
	 * 
	 */
	public FtpRequestProcessor() {
		super();
		setCommandFactory(new FtpCommandFactory());
		setName("FtpRequestProcessor");
		setPropertyPrefix("parley.ftp.session");

	}


	@Override
	public void logDebug(String msg) {
		if( isSecure()) {
			msg = "(S) "+msg;
		}
		if( isChannelSecure()) {
			msg = "(CS) "+msg;
		}
		super.logDebug(msg);
	}

	@Override
	public void logDebug(String msg, Throwable error) {
		if( isSecure()) {
			msg = "(S) "+msg;
		}
		if( isChannelSecure()) {
			msg = "(CS) "+msg;
		}
		
		super.logDebug(msg, error);
	}

	/**
	 * Set the session's file system and FTP root from the server (a login may change the root),
	 * then greet: RFC 959's 220 "Service ready for new user" (was 200, which curl rejects).
	 */
	@Override
	protected void sendGreeting() throws IOException {
		setFactory(requireFtpServer().getFileSourceFactory());
		setFtpRoot(requireFtpServer().getFtpRoot());
		reply(us.bringardner.parley.ftp.FTP.REPLY_220_READY_NEW_USER,getServer().getName()+" Ready");
	}

	/**
	 * RFC 959: an unexpected close on the control connection has the effect of an ABOR.
	 * The server stops a running transfer when the session ends (BJL-60); release any
	 * passive listener / data socket here so no ports or files are left open, and the store lock.
	 * The control connection is closed first, so a transfer stopped here doesn't answer on it.
	 */
	@Override
	protected void sessionEnded() {
		try {
			getConnection().close();
		} catch (IOException | RuntimeException e) {
			logDebug("Closing the control connection: " + e);
		}
		resetDataConnection();
		if( sessionDomain != null ) {
			us.bringardner.parley.net.lock.StoreLocks.get().release(sessionDomain);
			sessionDomain = null;
		}
	}





	public PassiveSocket getPasvSocket() {
		return pasvSocket;
	}

	/**
	 * @return the host chosen with HOST (RFC 7151), in lower case, or null if none was
	 * @since 1.1.0
	 */
	public String getVirtualHost() {
		return virtualHost;
	}

	/**
	 * HOST (RFC 7151): this session is now that host, with that root (in the root's file system), and
	 * anything USER, PASS or ACCT left for login is forgotten.
	 * @since 1.1.0
	 */
	public void selectVirtualHost(String name, FileSource root) throws IOException {
		removeTempValue(USER);
		removeTempValue(PASS);
		removeTempValue(ACCT);
		this.factory = root.getFileSourceFactory();
		setFtpRoot(root);
		virtualHost = name;
	}

	/**
	 * @return the host names the client asked for in TLS (SNI, RFC 6066) on the control connection, in
	 * lower case; empty if it isn't TLS or the client sent none
	 * @since 1.1.0
	 */
	public java.util.List<String> getTlsServerNames() {
		java.util.List<String> ret = new java.util.ArrayList<String>();
		us.bringardner.parley.net.IConnection con = getConnection();
		Socket sock = con == null ? null : con.getSocket();
		if( sock instanceof SSLSocket ) {
			javax.net.ssl.SSLSession session = ((SSLSocket) sock).getSession();
			if( session instanceof javax.net.ssl.ExtendedSSLSession ) {
				for(javax.net.ssl.SNIServerName n : ((javax.net.ssl.ExtendedSSLSession) session).getRequestedServerNames()) {
					if( n instanceof javax.net.ssl.SNIHostName ) {
						ret.add(((javax.net.ssl.SNIHostName) n).getAsciiName().toLowerCase(java.util.Locale.ROOT));
					}
				}
			}
		}
		return ret;
	}

	/**
	 * @return true if the address is the one this session's control connection is connected to
	 * @since 1.1.0
	 */
	public boolean isServerAddress(InetAddress addr) {
		us.bringardner.parley.net.IConnection con = getConnection();
		Socket sock = con == null ? null : con.getSocket();
		return sock != null && isSameHost(addr, sock.getLocalAddress());
	}

	/** @return true if an active mode (PORT/EPRT) data connection is open and not yet used */
	public boolean hasDataSocket() {
		return dataSocket != null;
	}

	/**
	 * REIN (RFC 959): ends the login and puts the session back as it was when the control connection
	 * was opened; a USER command may follow. A transfer in progress is allowed to complete first. The
	 * login is forgotten (and anything USER, PASS, ACCT, REST, RANG, RNFR or OPTS MLST left for a later
	 * command), the data connection is closed, TYPE is ASCII again, and the root and file system are
	 * the server's again (a login or SITE may have changed them). Failed logins still count.
	 * <p>
	 * The 220 reply is sent, and then a control connection protected with AUTH goes back to clear text
	 * and PBSZ and PROT are forgotten (RFC 4217 section 13: the reply is sent protected). A connection
	 * that was TLS from the start (implicit TLS) stays TLS.
	 * @since 1.1.0
	 */
	/** True after EPSV ALL: only EPSV may set up a data connection (RFC 2428 section 3). */
	private volatile boolean epsvAll;

	/** @return true after EPSV ALL, until REIN */
	public boolean isEpsvAll() {
		return epsvAll;
	}

	/** EPSV ALL: from now on only EPSV may set up a data connection. */
	public void setEpsvAll(boolean epsvAll) {
		this.epsvAll = epsvAll;
	}

	public void reinitialize() throws IOException {
		while( transferInProcess.isTransferInProgress() ) {
			// the transfer sends its own final reply, before this one
			try {
				Thread.sleep(20);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new java.io.InterruptedIOException("REIN interrupted waiting for a transfer to complete");
			}
		}
		resetDataConnection();
		passive = false;
		epsvAll = false;
		tempStorage.clear();
		logout();
		// RFC 7151 section 3.2.1: a new HOST is needed
		virtualHost = null;
		representationType = TYPE_ASCII;
		modeZ = false;
		deflateLevel = java.util.zip.Deflater.DEFAULT_COMPRESSION;
		FtpServer server = requireFtpServer();
		// not setFactory(): that would look for the current root in the server's file system
		this.factory = server.getFileSourceFactory();
		setFtpRoot(server.getFtpRoot());

		reply(REPLY_220_READY_NEW_USER, "Service ready for new user");

		setPbsz(-1);
		setProtLevel(null);
		tlsNegotiated = false;
		if( channelSecure ) {
			endControlTls();
		}
	}

	/**
	 * SPSV (draft-rosenau-ftp-single-port): the data connection is a second connection to the control
	 * port, which sends {@code SPDT id} and is handed to this session.
	 * @since 1.1.0
	 */
	public static final class SinglePort {
		public final String id;
		final java.util.concurrent.CompletableFuture<Socket> socket = new java.util.concurrent.CompletableFuture<Socket>();
		private final FtpRequestProcessor owner;

		SinglePort(String id, FtpRequestProcessor owner) {
			this.id = id;
			this.owner = owner;
		}

		/**
		 * @return true if a data connection from this address may be this session's: the same checks as
		 * for PASV (the client's own address, unless foreign data addresses are allowed)
		 */
		public boolean isAllowedPeer(java.net.InetAddress addr) {
			return owner.isAllowedPassivePeer(addr);
		}

		/** The SPDT session's socket arrives: false if this session no longer wants it */
		public boolean deliver(Socket s) {
			return socket.complete(s);
		}

		/** No longer wanted: an SPDT connection that comes later is refused (one that came is the taker's) */
		void closeIfUnused() {
			socket.complete(null);
		}

		/** No longer wanted: an SPDT connection that came is closed, one that comes later is refused */
		public void cancel() {
			if( !socket.complete(null) ) {
				Socket s = socket.join();
				if( s != null ) {
					IoUtils.closeQuietly(s);
				}
			}
		}
	}

	private transient volatile SinglePort singlePort;

	/**
	 * SPSV: a new identifier for the next data connection, registered with the server. Closes any other
	 * data connection set up.
	 * @return the identifier the client sends with SPDT
	 * @since 1.1.0
	 */
	public String openSinglePort() {
		setPasvSocket(null);
		byte[] b = new byte[12];
		RANDOM.nextBytes(b);
		String id = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(b);
		SinglePort sp = new SinglePort(id, this);
		requireFtpServer().addSinglePort(sp);
		singlePort = sp;
		return id;
	}

	private static final java.security.SecureRandom RANDOM = new java.security.SecureRandom();

	/** MODE Z (draft-preston-ftpext-deflate): data connections are deflated (zlib, RFC 1950) */
	private volatile boolean modeZ = false;
	private volatile int deflateLevel = java.util.zip.Deflater.DEFAULT_COMPRESSION;

	/** @return true after MODE Z, until MODE S or REIN */
	public boolean isModeZ() {
		return modeZ;
	}

	public void setModeZ(boolean modeZ) {
		this.modeZ = modeZ;
	}

	/** @param level 0 to 9 (OPTS MODE Z LEVEL n), or -1 for the default */
	public void setDeflateLevel(int level) {
		this.deflateLevel = level;
	}

	public int getDeflateLevel() {
		return deflateLevel;
	}

	/** Deflates, and ends its Deflater when closed */
	private static final class ZOutputStream extends java.util.zip.DeflaterOutputStream {
		ZOutputStream(OutputStream out, int level) {
			super(out, new java.util.zip.Deflater(level), 64*1024, false);
		}

		@Override
		public void close() throws IOException {
			try {
				super.close();
			} finally {
				def.end();
			}
		}
	}

	/**
	 * @return what data sent on this data connection is written to: deflated in MODE Z
	 * @since 1.1.0
	 */
	public OutputStream dataOutput(Socket sock) throws IOException {
		OutputStream out = sock.getOutputStream();
		return modeZ ? new ZOutputStream(out, deflateLevel) : out;
	}

	/**
	 * @return what data received on this data connection is read from: inflated in MODE Z
	 * @since 1.1.0
	 */
	public InputStream dataInput(Socket sock) throws IOException {
		InputStream in = sock.getInputStream();
		return modeZ ? new ZInputStream(in) : in;
	}

	/** Inflates, and ends its Inflater when closed */
	private static final class ZInputStream extends java.util.zip.InflaterInputStream {
		ZInputStream(InputStream in) {
			super(in, new java.util.zip.Inflater(), 64*1024);
		}

		@Override
		public void close() throws IOException {
			try {
				super.close();
			} finally {
				inf.end();
			}
		}
	}

	/** Ends a deflated stream (MODE Z) so what was written is all sent; nothing for a plain one */
	public static void finishData(OutputStream out) throws IOException {
		if( out instanceof java.util.zip.DeflaterOutputStream ) {
			((java.util.zip.DeflaterOutputStream) out).finish();
		}
	}

	private void resetDataConnection() {
		SinglePort sp = singlePort;
		if( sp != null ) {
			singlePort = null;
			FtpServer server = ftpServer();
			if( server != null ) {
				server.removeSinglePort(sp.id);
			}
			sp.cancel();
		}
		if( pasvSocket != null ) {
			pasvSocket.abor();
			pasvSocket = null;
		}

		if(dataSocket != null ) {
			IoUtils.closeQuietly(dataSocket);
			dataSocket = null;
		}

	}
	/**
	 * Set the PassiveSocket (called by PASV command)
	 * @param passiveSocket
	 */
	public void setPasvSocket(PassiveSocket passiveSocket) {
		resetDataConnection();	
		pasvSocket = passiveSocket;
		if( pasvSocket == null ){
			passive = false;
		} else {
			passive = true;
		}
	}



	public FileSource getTmpFile() {
		return tmp;
	}

	public void setTmpFile(FileSource tmp) {
		this.tmp = tmp;
	}


	public int getBufferSize() {
		return requireFtpServer().getBufferSize();
	}



	public void transferStream(InputStream in, OutputStream out, Socket sock) throws IOException{
		transferStream(in, out, sock, false, null);
	}

	/**
	 * Start the transfer process then the go back and listen for commands.
	 * The transfer thread sends the final reply.
	 * This give the client a chance to send ABOR command.
	 * 
	 * @param upload true if data flows from the socket to local storage (STOR/APPE)
	 * @param handler optional callback run after the copy completes (may be null)
	 */
	public void transferStream(InputStream in, OutputStream out, Socket sock, boolean upload, FtpServerStream.CompletionHandler handler) throws IOException{
		transferStream(in, out, sock, upload, handler, null);
	}

	/**
	 * @param openMessage the text of the 150 reply, or null for the usual one
	 * @since 1.1.0
	 */
	public void transferStream(InputStream in, OutputStream out, Socket sock, boolean upload, FtpServerStream.CompletionHandler handler, String openMessage) throws IOException{
		FtpServerStream s = new FtpServerStream(this, in, out, sock, upload, handler);
		if( openMessage == null ) {
			transferInProcess.start(s);
		} else {
			transferInProcess.start(s, openMessage);
		}
	}

	void setLinger(Socket sock) throws SocketException {
		int linger = getLinger();
		if( linger > 0 ) {
			logDebug("Set linger = "+linger);
			sock.setSoLinger(true, linger);
			sock.setSoTimeout((linger*1000)+1000);
		}


	}

	public void deliverStream(FileSource local, String ftpFileName) throws IOException{
		InputStream in = null;

		// RFC 959: RETR answers 550 for a file it can't have (450 is for one that is busy)
		if( !local.exists() ) {
			reply(REPLY_550_ACTION_NOT_TAKEN,"No such file: "+ftpFileName.trim());
			return;
		}
		if( local.isDirectory() ) {
			reply(REPLY_550_ACTION_NOT_TAKEN,getVirtualPath(local)+" is not a file");
			return;
		}
		if( !local.canRead() ) {
			reply(REPLY_550_ACTION_NOT_TAKEN,"Permission denied: "+ftpFileName.trim());
			return;
		}

		/*
		 * Restart (REST): open the file at that position. FileSources can do this without
		 * reading the skipped part (an SFTP or database read from an offset); skipping through
		 * the stream read and threw away every byte before it on such file systems (BJL-33).
		 */
		Long rest = (Long)removeTempValue(REST);
		long startAt = rest == null ? 0 : rest.longValue();
		/*
		 * RANG (draft-bryan-ftp-range): from start to end, inclusive. An end past the end of the
		 * file sends to the end of the file, and a start at or past it sends nothing.
		 */
		us.bringardner.parley.ftp.server.commands.Rang.Range range =
				(us.bringardner.parley.ftp.server.commands.Rang.Range)removeTempValue(RANG);
		boolean nothing = false;
		if( range != null ) {
			startAt = range.getStart();
			nothing = startAt >= local.contentLength();
		} else if( startAt > 0 ) {
			long size = local.contentLength();
			if( startAt > size ) {
				// RFC 3659 section 5.5
				reply(REPLY_554_INVALID_REST,"Invalid REST "+startAt+": "+ftpFileName+" is "+size+" bytes");
				return;
			}
		}

		try {
			if( nothing ) {
				in = new java.io.ByteArrayInputStream(new byte[0]);
			} else {
				in = startAt > 0 ? local.getInputStream(startAt) : local.getInputStream();
				if( range != null ) {
					in = new LimitedInputStream(in, range.getLength());
				}
			}
		} catch(Exception ex) {
			// the details are logged, not sent
			logError("Error creating stream",ex);
			reply(REPLY_451_ACTION_ABORTED_LOCAL_ERROR,"Local error; can't read "+ftpFileName.trim());
			return;
		}

		boolean started = false;
		try {
			Socket sock = getDataSocket();

			if( sock == null ){
				reply(REPLY_425_CANT_OPEN_DATA_CON,"Can't open data socket");
				return;
			} 

			OutputStream out;
			try {
				out = dataOutput(sock);
			} catch (IOException e) {
				reply(REPLY_425_CANT_OPEN_DATA_CON,"Can't open data connection: "+e.getMessage());
				return;
			}

			transferStream(in, out, sock, false, null);
			// From here on the transfer (or StreamController on refusal) owns the stream
			started = true;
		} finally {
			if( !started ) {
				IoUtils.closeQuietly(in);
			}
		}
	}

	/**
	 * Ends our side of a TLS data connection with just a close_notify (RFC 8446 section 6.1),
	 * before the socket is closed. Java's close() of a TLS 1.3 socket sends a user_canceled
	 * alert first, which GnuTLS clients (FileZilla, lftp) report as "A TLS fatal alert has
	 * been received" on every listing and download (BJL-2). Does nothing for plain sockets.
	 * @param socket a data connection
	 */
	public static void shutdownTlsOutput(Socket socket) {
		if( socket instanceof javax.net.ssl.SSLSocket && !socket.isClosed() && !socket.isOutputShutdown() ) {
			try {
				socket.shutdownOutput();
			} catch (IOException | UnsupportedOperationException e) {
				// the close that follows ends the connection anyway
			}
		}
	}

	/**
	 * InputStream.skip() may legitimately skip fewer bytes than requested,
	 * so keep skipping until done or end of stream.
	 * @return number of bytes actually skipped
	 */
	public static long skipFully(InputStream in, long n) throws IOException {
		long total = 0;
		while( total < n ) {
			long s = in.skip(n - total);
			if( s > 0 ) {
				total += s;
			} else {
				// skip() returned 0: check for end of stream
				if( in.read() < 0 ) {
					break;
				}
				total++;
			}
		}
		return total;
	}

	/**
	 * @return SO_LINGER (seconds) for this session's data connections, -1 for off: the server's
	 * soLinger and isSoLinger settings (parley-core) unless {@link #setLinger(int)} set one. SO_LINGER is off by default: with it on,
	 * close() blocks the transfer thread until the peer acknowledges all data, up to the linger time.
	 * A normal close still delivers all queued data in the background.
	 */
	public int getLinger() {
		if( this.linger  ==  -2) {
			FtpServer server = ftpServer();
			return server != null && server.isSoLinger() ? server.getLingerTime() : -1;
		}
		return this.linger;
	}

	public void setLinger(int linger) {
		this.linger = linger;
	}

	public void receiveStream(OutputStream out ) throws IOException{
		Socket sock = getDataSocket();

		if( sock == null ){
			IoUtils.closeQuietly(out);
			reply(REPLY_425_CANT_OPEN_DATA_CON,"Can't open data socket");
		} else {
			InputStream in;
			try {
				in = dataInput(sock);
			} catch (IOException e) {
				IoUtils.closeQuietly(out);
				reply(REPLY_425_CANT_OPEN_DATA_CON,"Can't open data connection: "+e.getMessage());
				return;
			}
			transferStream(in, out, sock, true, null);
		}
	}

	/** Suffix used for the temporary file that receives a STOR upload. */
	public static final String UPLOAD_TEMP_SUFFIX = ".ftp-part";
	/** Suffix used for the previous version of a file while an upload is moved into place. */
	public static final String UPLOAD_BACKUP_SUFFIX = ".ftp-old";

	/**
	 * Receive a file (STOR/APPE) without putting the existing file at risk.
	 * <ol>
	 * <li>The data connection is obtained <b>before</b> anything is opened, so a STOR with no
	 * data connection gets a 425 and leaves the file untouched.</li>
	 * <li>When {@code append} is false the data is written to a hidden temporary file in the
	 * same directory and renamed over the target only after the whole upload has arrived.
	 * An aborted, timed out or failed upload leaves the original untouched and the temporary
	 * file is deleted.</li>
	 * <li>When {@code append} is true (APPE, or STOR after REST) data is appended in place,
	 * which is what a resumed upload needs.</li>
	 * </ol>
	 * @param target file to create or replace
	 * @param append true to append to the target in place
	 */
	public void receiveFile(final FileSource target, boolean append) throws IOException {
		receiveFile(target, append, false);
	}

	/**
	 * As {@link #receiveFile(FileSource, boolean)}, and when inPlace is true the data goes straight
	 * into the target (emptied first unless append is true) and the server remembers where an upload
	 * that doesn't complete stopped, so that REST and STOR can carry on with it.
	 *
	 * @param inPlace true to write into the target, with resuming
	 */
	public void receiveFile(final FileSource target, boolean append, final boolean inPlace) throws IOException {
		receiveFile(target, append, inPlace, null, null);
	}

	/**
	 * As {@link #receiveFile(FileSource, boolean, boolean)}, with the text of the 150 reply (null for the
	 * usual one) and something to do when the transfer is over (null for nothing), after the upload is
	 * in place or thrown away.
	 * @since 1.1.0
	 */
	public void receiveFile(final FileSource target, boolean append, final boolean inPlace, String openMessage, final FtpServerStream.CompletionHandler after) throws IOException {
		// the file's lock first: a busy file is refused before the data connection is opened
		final FtpFileLock lock = lockFile(target);
		if( lock == null ) {
			return;
		}
		boolean started = false;
		try {
			started = receiveFileLocked(target, append, inPlace, openMessage, after, lock);
		} finally {
			if( !started ) {
				lock.close();
			}
		}
	}

	/** @return true if the transfer was started (it lets go of the lock when it ends) */
	private boolean receiveFileLocked(final FileSource target, boolean append, final boolean inPlace, String openMessage, final FtpServerStream.CompletionHandler after, final FtpFileLock lock) throws IOException {
		Socket sock = getDataSocket();
		if( sock == null ){
			reply(REPLY_425_CANT_OPEN_DATA_CON,"Can't open data socket");
			return false;
		}

		InputStream in;
		try {
			in = dataInput(sock);
		} catch (IOException e) {
			reply(REPLY_425_CANT_OPEN_DATA_CON,"Can't open data connection: "+e.getMessage());
			return false;
		}

		OutputStream out = null;
		FtpServerStream.CompletionHandler handler = null;
		try {
			if( inPlace ) {
				out = target.getOutputStream(append);
				handler = new FtpServerStream.CompletionHandler() {
					@Override
					public void transferComplete(boolean success) throws IOException {
						if( success ) {
							clearUnfinishedUpload(target);
						} else {
							// what arrived is there, and REST can carry on from its length
							markUnfinishedUpload(target, target.contentLength());
						}
					}
				};
			} else if( append ) {
				out = target.getOutputStream(true);
			} else {
				final FileSource temp = siblingOf(target, UPLOAD_TEMP_SUFFIX);
				out = temp.getOutputStream(false);
				handler = new FtpServerStream.CompletionHandler() {
					@Override
					public void transferComplete(boolean success) throws IOException {
						if( success ) {
							try {
								// a server that lost the lock (paused past its lease) replaces nothing
								lock.checkValid();
							} catch (IOException lost) {
								temp.delete();
								throw lost;
							}
							commitUpload(temp, target);
						} else if( temp.exists() && !temp.delete() ) {
							logError("Can't delete incomplete upload "+temp);
						}
					}
				};
			}
		} catch (Exception e) {
			logError("Can't open "+target+" for writing", e);
			IoUtils.closeQuietly(sock);
			reply(REPLY_553_FILE_NAME_NOT_ALLOWED,"Can't write "+getDisplayFileName(target.getName())+": "+e.getMessage());
			return false;
		}

		FtpServerStream.CompletionHandler both = after == null ? handler : new BothHandlers(handler, after);
		transferStream(in, out, sock, true, releasing(both, lock), openMessage);
		return true;
	}

	/**
	 * A transfer's completion handler that lets go of the file's lock once the handler has run,
	 * before the final reply (so a client that goes on at once finds the file free). The transfer
	 * runs it once, also when it isn't started.
	 */
	private static FtpServerStream.CompletionHandler releasing(final FtpServerStream.CompletionHandler handler, final FtpFileLock lock) {
		return new FtpServerStream.CompletionHandler() {
			@Override
			public void transferComplete(boolean success) throws IOException {
				try {
					if( handler != null ) {
						handler.transferComplete(success);
					}
				} finally {
					lock.close();
				}
			}
		};
	}

	/** Reads at most limit bytes of a stream (a RANG retrieve); closing it closes the stream. */
	private static final class LimitedInputStream extends java.io.FilterInputStream {
		private long remaining;

		LimitedInputStream(InputStream in, long limit) {
			super(in);
			this.remaining = limit;
		}

		@Override
		public int read() throws IOException {
			if( remaining <= 0 ) {
				return -1;
			}
			int b = super.read();
			if( b >= 0 ) {
				remaining--;
			}
			return b;
		}

		@Override
		public int read(byte[] b, int off, int len) throws IOException {
			if( remaining <= 0 ) {
				return -1;
			}
			int n = super.read(b, off, (int)Math.min(len, remaining));
			if( n > 0 ) {
				remaining -= n;
			}
			return n;
		}

		@Override
		public long skip(long n) throws IOException {
			long s = super.skip(Math.min(n, remaining));
			if( s > 0 ) {
				remaining -= s;
			}
			return s;
		}

		@Override
		public int available() throws IOException {
			return (int)Math.min(super.available(), remaining);
		}

		@Override
		public boolean markSupported() {
			return false;
		}
	}

	/**
	 * Writes at most limit bytes (a RANG store): more than that fails the write, after the bytes that
	 * fit are written, so nothing outside the range changes.
	 */
	private static final class LimitedOutputStream extends java.io.FilterOutputStream {
		private final long limit;
		private long remaining;

		LimitedOutputStream(OutputStream out, long limit) {
			super(out);
			this.limit = limit;
			this.remaining = limit;
		}

		private IOException tooMuch() {
			return new IOException("More data than the RANG range ("+limit+" bytes) holds");
		}

		@Override
		public void write(int b) throws IOException {
			if( remaining <= 0 ) {
				throw tooMuch();
			}
			out.write(b);
			remaining--;
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			int fits = (int)Math.min(len, remaining);
			if( fits > 0 ) {
				out.write(b, off, fits);
				remaining -= fits;
			}
			if( fits < len ) {
				throw tooMuch();
			}
		}
	}

	/** One completion handler, then another (even if the first throws) */
	private static final class BothHandlers implements FtpServerStream.CompletionHandler {
		private final FtpServerStream.CompletionHandler first;
		private final FtpServerStream.CompletionHandler then;

		BothHandlers(FtpServerStream.CompletionHandler first, FtpServerStream.CompletionHandler then) {
			this.first = first;
			this.then = then;
		}

		@Override
		public void transferComplete(boolean success) throws IOException {
			try {
				if( first != null ) {
					first.transferComplete(success);
				}
			} finally {
				then.transferComplete(success);
			}
		}
	}

	/** Writes into a random access stream from where it is; closing it closes the stream. */
	private static final class RandomAccessOutputStream extends OutputStream {
		private final us.bringardner.parley.files.IRandomAccessStream ras;

		RandomAccessOutputStream(us.bringardner.parley.files.IRandomAccessStream ras) {
			this.ras = ras;
		}

		@Override
		public void write(int b) throws IOException {
			ras.write(b);
		}

		@Override
		public void write(byte[] b, int off, int len) throws IOException {
			ras.write(b, off, len);
		}

		@Override
		public void close() throws IOException {
			ras.close();
		}
	}

	/**
	 * REST n then STOR with {@link FtpServer#setStoreAtOffset(boolean)} on: the data is written into
	 * the target from position, in place, through the file's random access stream, and the rest of
	 * the file is left as it was. A transfer that breaks leaves what arrived.
	 *
	 * @param position where the data goes, 0 &lt; position &le; the target's length
	 * @since 1.1.0
	 */
	public void receiveFileAt(final FileSource target, final long position) throws IOException {
		receiveFileAt(target, position, -1);
	}

	/**
	 * As {@link #receiveFileAt(FileSource, long)}, writing at most maxLength bytes (RANG then STOR):
	 * more than that fails the transfer once the bytes that fit are written.
	 *
	 * @param position where the data goes, 0 &le; position &le; the target's length
	 * @param maxLength the most bytes written, or -1 for no limit
	 * @since 1.1.0
	 */
	public void receiveFileAt(final FileSource target, final long position, final long maxLength) throws IOException {
		final FtpFileLock lock = lockFile(target);
		if( lock == null ) {
			return;
		}
		boolean started = false;
		try {
			started = receiveFileAtLocked(target, position, maxLength, lock);
		} finally {
			if( !started ) {
				lock.close();
			}
		}
	}

	private boolean receiveFileAtLocked(final FileSource target, final long position, final long maxLength, final FtpFileLock lock) throws IOException {
		Socket sock = getDataSocket();
		if( sock == null ){
			reply(REPLY_425_CANT_OPEN_DATA_CON,"Can't open data socket");
			return false;
		}

		InputStream in;
		try {
			in = dataInput(sock);
		} catch (IOException e) {
			reply(REPLY_425_CANT_OPEN_DATA_CON,"Can't open data connection: "+e.getMessage());
			return false;
		}

		OutputStream out;
		try {
			final us.bringardner.parley.files.IRandomAccessStream ras = target.getRandomAccessStream("rw");
			try {
				ras.seek(position);
			} catch (IOException | RuntimeException e) {
				ras.close();
				throw e;
			}
			out = new RandomAccessOutputStream(ras);
			if( maxLength >= 0 ) {
				out = new LimitedOutputStream(out, maxLength);
			}
		} catch (Exception e) {
			logError("Can't open "+target+" for writing at "+position, e);
			IoUtils.closeQuietly(sock);
			reply(REPLY_553_FILE_NAME_NOT_ALLOWED,"Can't write "+getDisplayFileName(target.getName())+" at "+position+": "+e.getMessage());
			return false;
		}
		// an upload this server knew was cut off is now whatever this made of it
		clearUnfinishedUpload(target);
		transferStream(in, out, sock, true, releasing(null, lock));
		return true;
	}

	/**
	 * Move a completed upload into place, replacing target.
	 */
	void commitUpload(FileSource temp, FileSource target) throws IOException {
		// one step where the store can (a download sees the old file or the new one, never neither)
		if( temp.renameTo(target, true) ) {
			return;
		}
		// Some file systems (Windows, some FileSource implementations) won't rename over an
		// existing file. Move the old one aside first so it can be restored on failure.
		FileSource backup = null;
		if( target.exists() ) {
			backup = siblingOf(target, UPLOAD_BACKUP_SUFFIX);
			if( !target.renameTo(backup) ) {
				temp.delete();
				throw new IOException("Can't replace "+target.getName());
			}
		}
		if( !temp.renameTo(target) ) {
			if( backup != null ) {
				backup.renameTo(target);
			}
			temp.delete();
			throw new IOException("Can't move upload into place for "+target.getName());
		}
		if( backup != null && !backup.delete() ) {
			logError("Can't delete backup "+backup);
		}
	}

	private static FileSource siblingOf(FileSource target, String suffix) throws IOException {
		FileSource dir = target.getParentFile();
		String name = "."+target.getName()+"."+Long.toHexString(System.nanoTime())+suffix;
		return dir.getChild(name);
	}

	public boolean isImageMode() {
		return getRepresentationType() == TYPE_IMAGE;
	}

	public boolean isAsciiMode() {
		return getRepresentationType() == TYPE_ASCII;
	}

	public boolean isPassive() {
		return passive;
	}
	public void setPassive(boolean passive) {
		this.passive = passive;
	}

	@Override
	public boolean isSecure() {		
		return getServer().isSecure();
	}

	public int getRepresentationType() {
		return representationType;
	}
	public void setRepresentationType(int representationType) {
		this.representationType = representationType;
	}

	public int getActivityTimeOut() {
		return activityTimeOut;
	}
	public void setActivityTimeOut(int activityTimeOut) {
		this.activityTimeOut = activityTimeOut;
	}
	public FileSourceFactory getFactory() {
		return factory;
	}
	public void setFactory(FileSourceFactory factory) throws IOException {
		this.factory = factory;
		if( rootName != null ){
			setFtpRoot(factory.createFileSource(rootName));
		}
	}

	/**
	 * @return a new ServerSocketFactory
	 */
	public ServerSocketFactory getServerSocketFactory() {
		return getServer().getServerSocketFactory(isDataChannelSecure());
	}

	/**
	 * RFC 4217 data channel protection:
	 * <ul>
	 * <li>PROT P: data connections use TLS.</li>
	 * <li>PROT C: data connections are clear.</li>
	 * <li>No PROT: clear after AUTH TLS (the RFC default), TLS for implicit TLS
	 *     (the control connection was TLS from the start).</li>
	 * </ul>
	 * Previously this followed only "AUTH was done", so PROT C was ignored and implicit
	 * TLS used clear data connections that no TLS client could talk to.
	 */
	public boolean isDataChannelSecure() {
		String level = protLevel;
		if( level == null ) {
			return isSecure();
		}
		// after CCC the control connection is clear, but data connections are still protected as PROT says
		return DATA_CHANNEL_PROTECTION_LEVEL_PRIVATE.equals(level) && (isSecure() || isChannelSecure() || tlsNegotiated);
	}

	/** AUTH TLS was done on this session (CCC doesn't undo it; REIN does) */
	private volatile boolean tlsNegotiated = false;

	/**
	 * Ends TLS on the control connection as RFC 4217 section 12.3 shows it, both ways: this side's
	 * close_notify, then the client's, read so it isn't taken for a command (for 2 seconds; a client
	 * that sends none should wait that long before its next command). Then the connection is clear.
	 */
	private void endControlTls() {
		us.bringardner.parley.net.IConnection con = getConnection();
		Socket s = con == null ? null : con.getSocket();
		if( s instanceof SSLSocket && channelSecure ) {
			SSLSocket ssl = (SSLSocket) s;
			try {
				ssl.shutdownOutput();
			} catch (IOException | UnsupportedOperationException e) {
				logDebug("Can't send close_notify", e);
			}
			int timeout = 0;
			try {
				timeout = ssl.getSoTimeout();
				ssl.setSoTimeout(2000);
				InputStream in = ssl.getInputStream();
				while( in.read() >= 0 ) {
					// nothing should come but the close_notify
				}
			} catch (IOException e) {
				logDebug("No close_notify from the client", e);
			}
			try {
				// no timeout while TLS is closed: with one, closing reads what comes next (the client's
				// next command, in clear text) looking for the close_notify, and throws it away
				ssl.setSoTimeout(0);
			} catch (IOException e) {
				// the socket is closed
			}
			try {
				makeChannelSecure(null);
			} catch (Exception ex) {
				logError("Can't end TLS on the control connection", ex);
			}
			try {
				getConnection().getSocket().setSoTimeout(timeout);
			} catch (IOException e) {
				// the socket is closed
			}
			return;
		}
		try {
			makeChannelSecure(null);
		} catch (Exception ex) {
			logError("Can't end TLS on the control connection", ex);
		}
	}

	/**
	 * CCC (RFC 2228, RFC 4217): the control connection goes back to clear text after the reply was sent;
	 * PBSZ and PROT stay, so data connections are protected as before.
	 * @since 1.1.0
	 */
	public void clearControlChannel() {
		endControlTls();
	}

	/**
	 * @return true if the control connection is protected (implicit TLS or AUTH).
	 */
	public boolean isControlChannelSecure() {
		return isSecure() || isChannelSecure();
	}

	public boolean isChannelSecure() {
		return channelSecure;
	}

	/**
	 * @return true if the server refuses logins without TLS (its requireTls setting) and this
	 * control connection isn't protected (no implicit TLS, no AUTH TLS yet)
	 * @since 2.0.0
	 */
	public boolean isTlsRequiredButMissing() {
		BlockingServer server = getServer();
		return server != null && server.isRequireTls() && !isControlChannelSecure();
	}
	
	/** @return true when this server can do TLS (it has a key and certificate) */
	public boolean isTlsAvailable() {
		BlockingServer server = getServer();
		return server != null && server.isTlsAvailable();
	}

	/**
	 * AUTH's TLS handshake failed after the 234: the control connection is in an unknown state, so
	 * it is closed with no reply (RFC 4217 section 10.1), and logged as one line like any client's
	 * failed handshake.
	 * @param e why the handshake failed
	 */
	public void closeAfterTlsFailure(Exception e) {
		logTlsHandshakeFailure(e);
		stop();
	}

	public void makeChannelSecure(String sslOrTsl) throws IOException {
		getConnection().negotiateSecureSocket(sslOrTsl);

		if( sslOrTsl == null ) {
			this.channelSecure = false;
		} else {
			this.channelSecure = true;
			this.tlsNegotiated = true;
			// RFC 7151 section 4: a HOST sent before AUTH must match the name the client asked for in TLS
			String host = virtualHost;
			java.util.List<String> names = host == null ? java.util.Collections.<String>emptyList() : getTlsServerNames();
			if( !names.isEmpty() && !names.contains(host) ) {
				reply(REPLY_421_SERVICE_NOT_AVAILIBLE,"The TLS server name "+names.get(0)+" doesn't match HOST "+host+"; closing");
				stop();
			}
		}
	}

	/**
	 * Open an active mode (PORT/EPRT) data connection to the client.
	 * 
	 * @param addr client address
	 * @param port client port
	 * @param mine local address to bind (the control connection's local address), may be null
	 * @param timeout connect timeout in milliseconds
	 */
	public Socket createSocket(InetAddress addr, int port, InetAddress mine, int timeout) throws IOException{

		SocketFactory factory = getSocketFactory(); 
		// Create unconnected so we can apply a connect timeout.
		// (Previously the timeout was passed as the LOCAL PORT argument of
		// createSocket(addr, port, localAddr, localPort), which tried to bind port 10.)
		Socket ret = factory.createSocket();
		try {
			if (ret instanceof SSLSocket	) {
				SSLSocket ssl = (SSLSocket) ret;
				//In FTP a socket connecting to a remote system is still a server for SSL/TLS
				ssl.setUseClientMode(false);
				String[] forced = us.bringardner.parley.core.SecureBaseObject.getForcedTlsProtocols();
				if( forced != null ) {
					ssl.setEnabledProtocols(forced);
				}
			}
			if( mine != null ) {
				ret.bind(new InetSocketAddress(mine, 0));
			}
			ret.connect(new InetSocketAddress(addr,port), timeout);
			ret.setSoTimeout(getActivityTimeOut());
			return ret;
		} catch (IOException e) {
			IoUtils.closeQuietly(ret);
			throw e;
		}
	}

	/**
	 * RFC 2577 checks for an active mode (PORT/EPRT) target.
	 * 
	 * @return null if the target is allowed, otherwise the reason it is not.
	 */
	public String checkActiveTarget(InetAddress addr, int port) {
		if( requireFtpServer().isAllowForeignDataAddress() ) {
			return null;
		}
		InetAddress peer = getConnection().getSocket().getInetAddress();
		if( !isSameHost(addr, peer) ) {
			return "Data connection address must match the client address";
		}
		if( port < 1024 ) {
			return "Data connection port must be 1024 or higher";
		}
		return null;
	}

	/**
	 * @return true if a passive data connection from this address should be accepted.
	 */
	public boolean isAllowedPassivePeer(InetAddress addr) {
		if( requireFtpServer().isAllowForeignDataAddress() ) {
			return true;
		}
		return isSameHost(addr, getConnection().getSocket().getInetAddress());
	}

	static boolean isSameHost(InetAddress a, InetAddress b) {
		if( a == null || b == null ) {
			return false;
		}
		return java.util.Arrays.equals(normalize(a), normalize(b));
	}

	// IPv4-mapped IPv6 (::ffff:a.b.c.d) compares equal to the IPv4 address
	private static byte[] normalize(InetAddress a) {
		byte [] b = a.getAddress();
		if( b.length == 16 ) {
			boolean mapped = true;
			for(int i=0; i < 10 && mapped; i++ ) {
				mapped = b[i] == 0;
			}
			if( mapped && (b[10]&0xff) == 0xff && (b[11]&0xff) == 0xff ) {
				return new byte[] {b[12],b[13],b[14],b[15]};
			}
		}
		return b;
	}

	/**
	 * @return the timeout (ms) for opening an active mode data connection.
	 */
	public int getConnectTimeout() {
		return requireFtpServer().getConnectTimeout();
	}


	/**
	 * @return the SocketFactory as configured for this Object.
	 */
	public SocketFactory getSocketFactory() {

		SocketFactory ret = getServer().getSocketFactory(isDataChannelSecure());

		return ret;
	}

	public int getPbsz() {
		return pbsz;
	}
	public void setPbsz(int pbsz) {
		this.pbsz = pbsz;
	}
	/**
	 * @return the PROT level in effect: the one sent by the client, or the default
	 * (P for implicit TLS, C otherwise).
	 */
	public String getProtLevel() {
		String level = protLevel;
		if( level == null ) {
			return isSecure() ? DATA_CHANNEL_PROTECTION_LEVEL_PRIVATE : DATA_CHANNEL_PROTECTION_LEVEL_CLEAR;
		}
		return level;
	}
	public void setProtLevel(String protLevel) {
		this.protLevel = protLevel;
	}

	public void reset() {
		setPbsz(-1);
		setProtLevel(null);
		tlsNegotiated = false;
		try {
			makeChannelSecure(null);
		} catch (Exception ex) {
			logError("Error in reset",ex);
		}
	}

	/**
	 * @return when the client last sent or was sent something on the control connection
	 * (ms since the epoch), 0 if not connected. This used to be a field that was never
	 * updated, so it was always 0.
	 */
	public long getLastActivity() {
		us.bringardner.parley.net.IConnection con = getConnection();
		if( con == null ) {
			return 0;
		}
		return Math.max(con.getLastReadTime(), con.getLastWriteTime());
	}


	/* (non-Javadoc)
	 * @see us.bringardner.parley.net.server.ICommandProcessor#translateResponseCode(int)
	 */
	public String translateResponseCode(int code) {
		//  Do we need to translate ???
		String ret = ""+code;
		return ret;
	}
	
}
