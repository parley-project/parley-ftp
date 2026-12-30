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
 * ~version~V000.01.48-V000.01.39-V000.01.37-V000.01.35-V000.01.28-V000.01.26-V000.01.25-V000.01.24-V000.01.19-V000.01.14-V000.01.13-V000.01.07-V000.01.05-V000.01.03-V000.00.03-V000.00.01-V000.00.00-
 */
/*
 * Created on Dec 14, 2004
 *
 */
package us.bringardner.parley.ftp.server;


import java.io.IOException;
import java.util.List;

import us.bringardner.parley.ftp.FTP;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingSections;
import us.bringardner.parley.core.setting.SettingType;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.core.util.Durations;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.core.hub.Hub;
import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubOwner;
import us.bringardner.parley.core.hub.HubTlsProfile;
import us.bringardner.parley.core.hub.Hubs;
import us.bringardner.parley.net.server.ParleyServer;
import us.bringardner.parley.net.server.ServerMain;


/**
 * @author Tony Bringardner
 *
 */
public class FtpServer extends ParleyServer {

	/** The port a server made without one listens on (see {@link FTP#DEFAULT_FTP_PORT}). */
	public static final int DEFAULT_FTP_PORT = FTP.DEFAULT_FTP_PORT;
	public static final String FTP_NAME = "ParleyFtp";
	
	
	/** The prefix of the properties of an FTP server. */
	public static final String FTP_PREFIX = "parley.ftp";
	/** The prefix of the properties of an FTP server with implicit TLS. */
	public static final String FTPS_PREFIX = "parley.ftps";
	/** A properties file main loads into the system properties. */
		public static final String PROPERTY_ROOT = "root";
    
	public static final String DEFAULT_ROOT_WINDOWS = "C:/ftp";
	public static final String DEFAULT_ROOT = "/ftp";
	public static final String PROPERTY_EXTERNAL_ADDRESS = "externalAddress";
	/** One port for every passive (PASV/EPSV) data connection. */
	public static final String PROPERTY_PASSIVE_PORT = "passivePort";
	/** The range of ports for passive (PASV/EPSV) data connections. */
	public static final String PROPERTY_PASSIVE_MIN_PORT = "passiveMinPort";
	public static final String PROPERTY_PASSIVE_MAX_PORT = "passiveMaxPort";
	
	/** Default size (bytes) of the buffer used to copy data-channel transfers. */
	public static final int DEFAULT_BUFFER_SIZE = 64 * 1024;
	public static final String PROPERTY_BUFFER_SIZE = "bufferSize";
	/** Default data-connection inactivity timeout (ms); the setting is a duration (10m) */
	public static final int DEFAULT_DATA_TIMEOUT = 10 * 60 * 1000;
	public static final String PROPERTY_DATA_TIMEOUT = "dataTimeout";
	/** Default timeout (ms) for connecting to the client in active mode (PORT/EPRT); the setting is a duration (15s) */
	public static final int DEFAULT_CONNECT_TIMEOUT = 15 * 1000;
	public static final String PROPERTY_CONNECT_TIMEOUT = "connectTimeout";
	/**
	 * If "true", PORT/EPRT may name any address/port and PASV accepts a data connection from any
	 * address (needed for FXP / server-to-server transfers). Default false (RFC 2577 protections).
	 */
	public static final String PROPERTY_ALLOW_FOREIGN_DATA_ADDRESS = "allowForeignDataAddress";
	/**
	 * How symbolic links inside a user's root are treated. {@code ..} can never leave the
	 * root in any mode (it is resolved on the virtual path first).
	 */
	public enum SymlinkPolicy {
		/** Links that lead outside the root are refused (default). */
		STRICT,
		/** Links may lead outside the root only into the directories listed in allowedLinkTargets. */
		ALLOWED_TARGETS,
		/** Every link inside the root is followed, wherever it points (only when users can't create links). */
		FOLLOW;

		/** Parse "strict", "allowedTargets" / "allowed_targets" or "follow" (case-insensitive). */
		public static SymlinkPolicy parse(String value) {
			String v = value.trim().replace("_", "").replace("-", "").toLowerCase(java.util.Locale.ROOT);
			switch (v) {
			case "strict": return STRICT;
			case "allowedtargets": return ALLOWED_TARGETS;
			case "follow": return FOLLOW;
			default: throw new IllegalArgumentException("Invalid symlink policy '"+value+"' (use strict, allowedTargets or follow)");
			}
		}
	}
	public static final String PROPERTY_SYMLINK_POLICY = "symlinkPolicy";

	/**
	 * How STOR puts an upload in place.
	 */
	public enum UploadMode {
		/**
		 * The data goes to a hidden temporary file that replaces the target only when the whole
		 * upload has arrived (default). The original is never half replaced, and an interrupted
		 * upload leaves nothing behind, so there is nothing to resume: the client starts again.
		 */
		ATOMIC,
		/**
		 * The data goes straight into the target, which STOR empties first. An interrupted upload
		 * leaves what arrived, and the client can carry on with REST and STOR. The original is gone
		 * as soon as the upload starts, and a half written file is visible meanwhile.
		 */
		IN_PLACE;

		/** Parse "atomic" or "inPlace" / "in_place" / "in-place" (case-insensitive). */
		public static UploadMode parse(String value) {
			String v = value.trim().replace("_", "").replace("-", "").toLowerCase(java.util.Locale.ROOT);
			switch (v) {
			case "atomic": return ATOMIC;
			case "inplace": return IN_PLACE;
			default: throw new IllegalArgumentException("Invalid upload mode '"+value+"' (use atomic or inPlace)");
			}
		}
	}
	public static final String PROPERTY_UPLOAD_MODE = "uploadMode";
	/**
	 * true: REST n then STOR writes the upload into the file from n, in place, leaving the rest of the
	 * file as it was (what ProFTPD calls AllowStoreRestart). Off by default. See {@link #setStoreAtOffset(boolean)}.
	 */
	public static final String PROPERTY_STORE_AT_OFFSET = "storeAtOffset";
	/** Directories that links may lead into with SymlinkPolicy.ALLOWED_TARGETS, separated by commas. */
	public static final String PROPERTY_ALLOWED_LINK_TARGETS = "allowedLinkTargets";

	/** Delay (ms) before replying to a failed login, to slow down password guessing. */
	public static final int DEFAULT_LOGIN_FAILURE_DELAY = 1000;
	/**
	 * Virtual hosts for HOST (RFC 7151): {@code name=root;name=root}, each root a path in the server's
	 * file system. See {@link #addVirtualHost(String, FileSource)}.
	 */
	public static final String PROPERTY_VIRTUAL_HOSTS = "virtualHosts";

	//  Defaults: readSettings() reads each one under the server's prefix when it is made
	private volatile int bufferSize = DEFAULT_BUFFER_SIZE;
	private volatile int dataTimeout = DEFAULT_DATA_TIMEOUT;
	private volatile int connectTimeout = DEFAULT_CONNECT_TIMEOUT;
	private volatile boolean allowForeignDataAddress = false;
	private volatile SymlinkPolicy symlinkPolicy = SymlinkPolicy.STRICT;
	private volatile UploadMode uploadMode = UploadMode.ATOMIC;
	private volatile boolean storeAtOffset = false;
	/** The ports this server's passive data connections are opened on */
	private final PassivePorts passivePorts = new PassivePorts();

	/** The default of {@link #PROPERTY_MAX_UNFINISHED_UPLOADS}: how many unfinished uploads are remembered. */
	public static final int DEFAULT_MAX_UNFINISHED_UPLOADS = 1000;
	/** Property: how many unfinished uploads are remembered (the oldest are forgotten first; 0 remembers none). */
	public static final String PROPERTY_MAX_UNFINISHED_UPLOADS = "maxUnfinishedUploads";
	private volatile int maxUnfinishedUploads = DEFAULT_MAX_UNFINISHED_UPLOADS;
	/**
	 * Files an upload left unfinished (path to the length it stopped at), so that REST and STOR can
	 * carry on with them. A file that isn't here is complete as far as the server knows, and REST
	 * can't make STOR add to it: that is how an upload resumed with the length of the OLD file
	 * (which SIZE gives) used to be appended to it. Kept in memory, so after a restart a client
	 * starts again.
	 */
	private final java.util.LinkedHashMap<String,Long> unfinishedUploads = new java.util.LinkedHashMap<String,Long>();

	/** Forgets the oldest entries until there are no more than {@link #getMaxUnfinishedUploads()}; the caller holds the lock on the map */
	private void trimUnfinished() {
		java.util.Iterator<String> it = unfinishedUploads.keySet().iterator();
		while( unfinishedUploads.size() > maxUnfinishedUploads && it.hasNext() ) {
			it.next();
			it.remove();
		}
	}

	/** @return how many unfinished uploads are remembered, so REST and STOR can carry on with them (default {@link #DEFAULT_MAX_UNFINISHED_UPLOADS}). */
	public int getMaxUnfinishedUploads() {
		return maxUnfinishedUploads;
	}

	/**
	 * @param max how many unfinished uploads to remember; the oldest are forgotten first, now too if there
	 * are more than this; 0 remembers none, so no upload can be carried on.
	 * @throws IllegalArgumentException if max is negative
	 */
	public void setMaxUnfinishedUploads(int max) {
		if( max < 0 ) {
			throw new IllegalArgumentException(PROPERTY_MAX_UNFINISHED_UPLOADS+" must be >= 0");
		}
		this.maxUnfinishedUploads = max;
		synchronized (unfinishedUploads) {
			trimUnfinished();
		}
	}

	/** @return how STOR puts an upload in place (default ATOMIC). */
	public UploadMode getUploadMode() {
		return uploadMode;
	}

	/**
	 * @param mode ATOMIC (default): the upload goes to a temporary file and replaces the target when it
	 * is complete, so a broken upload can't be resumed; IN_PLACE: the upload goes into the target, so
	 * a broken one can be resumed with REST. Takes effect on the next upload.
	 */
	public void setUploadMode(UploadMode mode) {
		if( mode == null ) {
			throw new IllegalArgumentException("mode must not be null");
		}
		this.uploadMode = mode;
	}

	/** @return true if REST n then STOR writes in place from n (default false) */
	public boolean isStoreAtOffset() {
		return storeAtOffset;
	}

	/**
	 * @param storeAtOffset false (default): REST before STOR only resumes an upload this server knows
	 * was cut off, at the length it stopped at; true: REST n (0 &lt; n &le; the file's length) then STOR
	 * writes the upload into the file from n, in place, and leaves the rest of it as it was, so a
	 * client can write a block in the middle of a file (random access). Such a write isn't atomic: a
	 * transfer that breaks leaves what arrived. With n equal to the length it adds to the file, even
	 * one that wasn't cut off. Takes effect on the next STOR.
	 * @since 1.1.0
	 */
	public void setStoreAtOffset(boolean storeAtOffset) {
		this.storeAtOffset = storeAtOffset;
	}

	void markUnfinished(String path, long length) {
		synchronized (unfinishedUploads) {
			if( length > 0 ) {
				unfinishedUploads.put(path, length);
				trimUnfinished();
			} else {
				unfinishedUploads.remove(path);
			}
		}
	}

	void clearUnfinished(String path) {
		synchronized (unfinishedUploads) {
			unfinishedUploads.remove(path);
		}
	}

	/** @return true if an upload of this file stopped when the file was this long */
	boolean isUnfinished(String path, long length) {
		Long at;
		synchronized (unfinishedUploads) {
			at = unfinishedUploads.get(path);
		}
		return at != null && at.longValue() == length;
	}
	private volatile java.util.List<String> allowedLinkTargets = java.util.Collections.emptyList();
	private FileSource ftpRoot;
	/** True when code gave the root (setFtpRoot): the settings don't replace it */
	private volatile boolean ftpRootGiven;
	/** the root and virtual hosts settings given through their descriptions, else null */
	private volatile String rootSetting;
	private volatile String virtualHostsSetting;
	/** True for a server that makes its root and virtual hosts from its settings when it starts */
	private volatile boolean readRootFromSettings;
	/** SPSV identifiers waiting for their SPDT connection */
	private final java.util.Map<String, FtpRequestProcessor.SinglePort> singlePorts = new java.util.concurrent.ConcurrentHashMap<String, FtpRequestProcessor.SinglePort>();

	void addSinglePort(FtpRequestProcessor.SinglePort sp) {
		singlePorts.put(sp.id, sp);
	}

	void removeSinglePort(String id) {
		singlePorts.remove(id);
	}

	/**
	 * @return the SPSV session waiting for this identifier, which is used up; null if none is
	 * @since 1.1.0
	 */
	public FtpRequestProcessor.SinglePort takeSinglePort(String id) {
		return id == null ? null : singlePorts.remove(id);
	}

	/** Virtual host name (lower case) to its root */
	private final java.util.Map<String, FileSource> virtualHosts = new java.util.concurrent.ConcurrentHashMap<String, FileSource>();
	//private boolean useJdbc = false;
	private FileSourceFactory factory = FileSourceFactory.getDefaultFactory();
	
	
	/**
	 * @param port
	 * @param name
	 * @param secure
	 * @throws IOException 
	 */
	public FtpServer(int port, String name,  boolean secure) {
		super(port, name);
		// An FTPS server shares the passive settings and the external address with the FTP server unless it has its own.
		if( secure ) {
			setPropertyPrefixes(FTPS_PREFIX, FTP_PREFIX);
		} else {
			setPropertyPrefix(FTP_PREFIX);
		}
		readSettings();
		setSecure(secure);
		setDaemon(false);
		initMe(true);
	}
	
	@Override
	protected String getSettingsFileName() {
		return "parley-ftp.properties";
	}

	@Override
	protected String getSettingsFileProperty() {
		return FTP_PREFIX+"."+PROPERTY_CONFIG_FILE;
	}

	/** An FTPS server shares the passive port range and the roots with the FTP server unless it has its own */
	@Override
	protected List<String> settingNames(String key) {
		if( PROPERTY_PASSIVE_MIN_PORT.equals(key) || PROPERTY_PASSIVE_MAX_PORT.equals(key)
				|| PROPERTY_ROOT.equals(key) || PROPERTY_VIRTUAL_HOSTS.equals(key) ) {
			return inheritedPropertyNames(key);
		}
		return super.settingNames(key);
	}

	public FtpServer() {
		this(DEFAULT_FTP_PORT,FTP_NAME,false);
	}
	
	public FtpServer(boolean secure) {
		this(DEFAULT_FTP_PORT,FTP_NAME,secure);
	}

	/**
	 * A server that serves a root it is given and reads its settings under a prefix of its own
	 * (an application's, say), for a launcher that runs it with other servers: it makes no default
	 * root, and reads no file system or virtual hosts (the caller gives it a user registry, or names
	 * one in its settings).
	 *
	 * @param propertyPrefix the prefix of this server's settings
	 * @param root the folder every user's root is under; made if it doesn't exist
	 * @throws java.io.UncheckedIOException if the root can't be made
	 * @since 2.0.0
	 */
	public FtpServer(int port, String name, boolean secure, String propertyPrefix, FileSource root) {
		this(port, name, secure, propertyPrefix, root, new String[0]);
	}

	/**
	 * Like {@link #FtpServer(int, String, boolean, String, FileSource)}, for a server that shares some
	 * settings with others: the passive ports ({@code passiveMinPort}, {@code passiveMaxPort}) and the
	 * {@code externalAddress} are read from <code>propertyPrefix.name</code>, then from each of the fallback
	 * prefixes in order. A setting under the server's own prefix always wins; every other setting is read
	 * under that prefix only.
	 *
	 * @param fallbackPrefixes prefixes to read the shared settings from when the server's own has none
	 * @since 2.0.0
	 */
	public FtpServer(int port, String name, boolean secure, String propertyPrefix, FileSource root, String... fallbackPrefixes) {
		super(port, name);
		String[] all = new String[1+fallbackPrefixes.length];
		all[0] = propertyPrefix;
		System.arraycopy(fallbackPrefixes, 0, all, 1, fallbackPrefixes.length);
		setPropertyPrefixes(all);
		readSettings();
		setSecure(secure);
		setDaemon(false);
		initMe(false);
		try {
			setFtpRoot(root);
		} catch (IOException e) {
			throw new java.io.UncheckedIOException("Invalid FTP root "+root, e);
		}
	}
	
	public FtpServer(FileSource root, boolean secure) {
		this(DEFAULT_FTP_PORT,FTP_NAME,secure);
		// root was previously ignored
		try {
			setFtpRoot(root);
		} catch (IOException e) {
			throw new java.io.UncheckedIOException("Invalid FTP root "+root, e);
		}
	}

	/**
	 * Runs one FTP server (prefix parley.ftp, port parley.ftp.port, default 21) with explicit TLS
	 * (AUTH TLS). A server with implicit TLS is made in code (secure true), with a prefix of its own.
	 */
	public static void main(String[] args) throws InterruptedException {
		ServerMain.run("FtpServer", args, () -> {
			if( System.getProperty(FTP_PREFIX+".secure") != null ) {
				System.err.println(FTP_PREFIX+".secure is no longer read: FtpServer.main runs FTP with explicit TLS (AUTH TLS); "
						+"a server with implicit TLS is made in code (secure true)");
			}
			return java.util.Collections.singletonList(ServerMain.service(new FtpServer(DEFAULT_FTP_PORT, FTP_NAME, false), "FtpServer"));
		});
	}

	/**
	 * Reads this server's settings under its prefix (parley.ftp.bufferSize, parley.ftps.uploadMode,
	 * ...): from its configuration when it was made with one (BaseObject.makeWith), otherwise from the
	 * system properties, as for a server alone in its JVM. Called once its prefix is set.
	 */
	private void readSettings() {
		int size = getIntProperty(propertyName(PROPERTY_BUFFER_SIZE), DEFAULT_BUFFER_SIZE);
		bufferSize = size > 0 ? size : DEFAULT_BUFFER_SIZE;
		long timeout = getDuration(propertyName(PROPERTY_DATA_TIMEOUT), DEFAULT_DATA_TIMEOUT);
		dataTimeout = timeout > 0 && timeout <= Integer.MAX_VALUE ? (int) timeout : DEFAULT_DATA_TIMEOUT;
		timeout = getDuration(propertyName(PROPERTY_CONNECT_TIMEOUT), DEFAULT_CONNECT_TIMEOUT);
		connectTimeout = timeout > 0 && timeout <= Integer.MAX_VALUE ? (int) timeout : DEFAULT_CONNECT_TIMEOUT;
		allowForeignDataAddress = getBooleanProperty(propertyName(PROPERTY_ALLOW_FOREIGN_DATA_ADDRESS), false);
		String tmp = getProperty(propertyName(PROPERTY_SYMLINK_POLICY));
		symlinkPolicy = tmp == null || tmp.trim().isEmpty() ? SymlinkPolicy.STRICT : SymlinkPolicy.parse(tmp);
		tmp = getProperty(propertyName(PROPERTY_ALLOWED_LINK_TARGETS));
		allowedLinkTargets = parseTargets(tmp == null ? "" : tmp);
		tmp = getProperty(propertyName(PROPERTY_UPLOAD_MODE));
		uploadMode = tmp == null || tmp.trim().isEmpty() ? UploadMode.ATOMIC : UploadMode.parse(tmp);
		storeAtOffset = getBooleanProperty(propertyName(PROPERTY_STORE_AT_OFFSET), false);
		maxUnfinishedUploads = Math.max(0, getIntProperty(propertyName(PROPERTY_MAX_UNFINISHED_UPLOADS), DEFAULT_MAX_UNFINISHED_UPLOADS));
		int min = getIntProperty(sharedName(PROPERTY_PASSIVE_MIN_PORT), PassivePorts.DEFAULT_MIN);
		int max = getIntProperty(sharedName(PROPERTY_PASSIVE_MAX_PORT), PassivePorts.DEFAULT_MAX);
		try {
			passivePorts.setRange(min, max);
		} catch (IllegalArgumentException e) {
			throw new IllegalArgumentException("Invalid "+sharedName(PROPERTY_PASSIVE_MIN_PORT)+" / "+sharedName(PROPERTY_PASSIVE_MAX_PORT)+": "+e.getMessage(), e);
		}
		int first = getIntProperty(propertyName(PROPERTY_PASSIVE_PORT), 0);
		if( first > 0 ) {
			passivePorts.startAt(first);
		}
	}

	/** @param systemSettings true: the server gets the default root and virtual hosts of its settings when it starts */
	private void initMe(boolean systemSettings)  {
		
		setName("FtpServer");
		
		setProcessorFactory(() -> new FtpHubProcessor(this));

		readRootFromSettings = systemSettings;
	}
	
	
	/** The roots this server has claimed while it runs: their domains and claims. */
	private final java.util.List<us.bringardner.parley.net.lock.LockDomain> lockDomains = new java.util.ArrayList<>();
	private final java.util.List<us.bringardner.parley.net.lock.StoreClaim> storeClaims = new java.util.ArrayList<>();

	/**
	 * Claims the store of the root and of every virtual host (see {@link #PROPERTY_SHARED_STORE})
	 * before accepting connections: with sharing off a second server on one is refused, shared
	 * the servers that share it are let in. Fails to start if a claim fails. The claim is made when
	 * the server prepares to start, after its settings are read, so the roots are the ones the settings give.
	 */
	@Override
	public synchronized void start() {
		boolean started = false;
		try {
			super.start(); // prepares (the settings, then the store claims) and starts
			Throwable err = getStartupError();
			if( err != null ) {
				throw err instanceof IOException ? new java.io.UncheckedIOException((IOException) err)
						: new java.io.UncheckedIOException(new IOException(err.getMessage() != null ? err.getMessage() : err.toString(), err));
			}
			started = true;
		} catch (java.io.UncheckedIOException e) {
			logError("Can't start "+getName()+": "+e.getCause().getMessage(), e.getCause());
			throw e;
		} finally {
			if( !started ) {
				releaseStores();
			}
		}
	}

	/**
	 * The root of a server that wasn't given one, and its virtual hosts, from the settings. A root is a path inside the
	 * DataStore ({@link #getDataStore()}): {@code /ftp} is the folder {@code ftp} in it, and with no root setting the
	 * root is the DataStore itself. A {@code filesource:} URL names its own file system and is used as it is. With no
	 * DataStore a path is on the default file system, as it was, and with no root setting the root is {@value #DEFAULT_ROOT}
	 * ({@value #DEFAULT_ROOT_WINDOWS} on Windows).
	 */
	private void openRoots() throws IOException {
		if( ftpRootGiven || !readRootFromSettings ) {
			return;
		}
		String text = rootSetting != null ? rootSetting : getInheritedProperty(PROPERTY_ROOT);
		FileSource root;
		if( text == null || text.trim().isEmpty() ) {
			if( getDataStore() != null ) {
				root = getDataStore();
			} else {
				root = factory.createFileSource(System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).indexOf("win") >= 0
						? DEFAULT_ROOT_WINDOWS : DEFAULT_ROOT);
			}
		} else {
			root = resolveInDataStore(text);
		}
		try {
			applyFtpRoot(root);
		} catch (IOException | RuntimeException e) {
			throw new IOException("Can't use "+FTP_PREFIX+"."+PROPERTY_ROOT+" "+FileSourceFactory.safe(text == null ? root.getAbsolutePath() : text.trim())
					+": "+e.getMessage(), e);
		}
		String tmp = virtualHostsSetting != null ? virtualHostsSetting : getInheritedProperty(PROPERTY_VIRTUAL_HOSTS);
		if( tmp != null ) {
			for(String entry : tmp.split(";")) {
				entry = entry.trim();
				if( entry.isEmpty() ) {
					continue;
				}
				int eq = entry.indexOf('=');
				if( eq <= 0 ) {
					logError(FTP_PREFIX+"."+PROPERTY_VIRTUAL_HOSTS+": expected name=root, not "+entry);
					continue;
				}
				String name = entry.substring(0, eq).trim();
				String path = entry.substring(eq+1).trim();
				try {
					addVirtualHost(name, resolveInDataStore(path));
				} catch (IOException | RuntimeException e) {
					logError(FTP_PREFIX+"."+PROPERTY_VIRTUAL_HOSTS+": can't add "+name+" at "+FileSourceFactory.safe(path), e);
				}
			}
		}
	}

	/** After the settings are read: the roots are made, and their stores claimed (a problem is the server's startup error) */
	@Override
	protected Throwable prepareToStart() {
		Throwable ret = super.prepareToStart();
		if( ret != null ) {
			return ret;
		}
		try {
			openRoots();
		} catch (IOException | RuntimeException e) {
			return e;
		}
		if( lockDomains.isEmpty() ) {
			try {
				claimStores();
			} catch (IOException | RuntimeException e) {
				releaseStores();
				return e;
			}
		}
		return null;
	}

	private final java.util.Set<FtpHubProcessor> sessionProcessors = java.util.concurrent.ConcurrentHashMap.newKeySet();

	void sessionOpened(FtpHubProcessor p) {
		sessionProcessors.add(p);
	}

	void sessionClosed(FtpHubProcessor p) {
		sessionProcessors.remove(p);
	}

	@Override
	public void stop() {
		// the hub closes the connections as the server stops: the clients are told first
		for(FtpHubProcessor p : sessionProcessors.toArray(new FtpHubProcessor[0])) {
			p.sayServerIsStopping(p.connection());
		}
		super.stop();
		releaseStores();
		Hub h;
		java.util.concurrent.ScheduledExecutorService t;
		synchronized (dataHubLock) {
			h = dataHub;
			dataHub = null;
			t = scheduler;
			scheduler = null;
		}
		if( h != null ) {
			h.close();
		}
		// the transfers end as their sessions and data connections close
		long end = System.currentTimeMillis()+5000;
		while( getTaskCount() > 0 && System.currentTimeMillis() < end ) {
			try {
				Thread.sleep(2);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		if( t != null ) {
			t.shutdownNow();
		}
	}

	private final java.util.concurrent.atomic.AtomicInteger tasks = new java.util.concurrent.atomic.AtomicInteger();

	void taskStarted() {
		tasks.incrementAndGet();
	}

	void taskEnded() {
		tasks.decrementAndGet();
	}

	/** @return how many transfers are running now, over every session */
	public int getTaskCount() {
		return tasks.get();
	}

	private final Object dataHubLock = new Object();
	private Hub dataHub;
	private java.util.concurrent.ScheduledExecutorService scheduler;

	/**
	 * The hub of this server's data connections (passive listeners and active connections), apart from the one of its control
	 * connections: a data connection is not a client connecting, so it doesn't count against the server's limits on
	 * connections or banned addresses. Its TLS is the server's. Made when first needed, closed when the server stops.
	 */
	public Hub getDataHub() {
		synchronized (dataHubLock) {
			Hub h = dataHub;
			if( h == null ) {
				h = Hubs.create(new HubOwner() {
					@Override
					public HubTlsProfile getTlsProfile(HubListener listener) {
						return FtpServer.this.getTlsProfile(null);
					}
				});
				dataHub = h;
			}
			return h;
		}
	}

	/**
	 * Runs a task of a transfer (its idle watchdog) every period.
	 * @throws IllegalStateException if the server is stopping
	 */
	public java.util.concurrent.ScheduledFuture<?> scheduleAtFixedRate(Runnable task, long initialDelay, long period, java.util.concurrent.TimeUnit unit) {
		synchronized (dataHubLock) {
			if( isStopping() ) {
				throw new IllegalStateException("The server is stopping");
			}
			if( scheduler == null ) {
				scheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
					Thread t = new Thread(r, getName()+"-scheduler");
					t.setDaemon(true);
					return t;
				});
			}
			return scheduler.scheduleAtFixedRate(task, initialDelay, period, unit);
		}
	}

	private volatile String externalAddress;

	/**
	 * @return the address passive replies name when it isn't the one the client connected to (the
	 * {@code externalAddress} setting: for a server behind address translation), or null
	 * @since 2.0.0
	 */
	public String getExternalAddress() {
		String ret = externalAddress != null ? externalAddress : getInheritedProperty(PROPERTY_EXTERNAL_ADDRESS);
		return ret == null || ret.trim().isEmpty() ? null : ret.trim();
	}

	/**
	 * @param address the address passive replies name, in place of the {@code externalAddress}
	 * setting; null or empty goes back to the setting
	 * @since 2.0.0
	 */
	public void setExternalAddress(String address) {
		this.externalAddress = address == null || address.trim().isEmpty() ? null : address.trim();
	}

	/** The full name of a setting the servers share: the one that has a value, else the server's own. */
	private String sharedName(String name) {
		String ret = getInheritedPropertyName(name);
		return ret == null ? propertyName(name) : ret;
	}

	private void claimStores() throws IOException {
		java.util.List<FileSource> roots = new java.util.ArrayList<FileSource>();
		roots.add(getFtpRoot());
		roots.addAll(virtualHosts.values());
		us.bringardner.parley.net.lock.Sharing sharing = getStoreSharing();
		String id = getServerId();
		for(FileSource root : roots) {
			us.bringardner.parley.net.lock.LockDomain d = us.bringardner.parley.net.lock.StoreLocks.get().acquire(root, sharing);
			lockDomains.add(d);
			storeClaims.add(d.claimStore(id));
		}
	}

	private synchronized void releaseStores() {
		for(us.bringardner.parley.net.lock.StoreClaim c : storeClaims) {
			c.close();
		}
		storeClaims.clear();
		for(us.bringardner.parley.net.lock.LockDomain d : lockDomains) {
			us.bringardner.parley.net.lock.StoreLocks.get().release(d);
		}
		lockDomains.clear();
	}

	public FileSource getFtpRoot() throws IOException {
		if( ftpRoot == null ) {
			// e.g. the configured root could not be created
			throw new IOException("The FTP root is not configured (see "+FTP_PREFIX+"."+PROPERTY_ROOT+")");
		}
		if( !ftpRoot.exists()){
			ftpRoot.mkdirs();
		}
		return ftpRoot;
	}
	
	/**
	 * Adds a virtual host (RFC 7151): a client that sends {@code HOST name} before logging in gets this
	 * root, in the root's file system. With no virtual hosts, HOST accepts any name and the client gets
	 * the server's root; with some, a name that isn't one of them is refused (504) and the client stays on
	 * the host it had (the server's root unless an earlier HOST chose one). A client that sends no HOST
	 * gets the server's root. Users and their permissions are the server's, whatever the host.
	 *
	 * @param name a host name (letters, digits and '-', in labels separated by '.'; IDNs as A-labels),
	 * matched without regard to case
	 * @param root the host's root directory; made if it doesn't exist
	 * @throws IllegalArgumentException if the name isn't a host name
	 * @since 1.1.0
	 */
	public void addVirtualHost(String name, FileSource root) throws IOException {
		String key = us.bringardner.parley.ftp.server.commands.Host.normalize(name);
		if( key == null || key.startsWith("[") ) {
			throw new IllegalArgumentException("Not a host name: "+name);
		}
		if( !root.exists() ){
			root.mkdirs();
		} else if( !root.isDirectory() ) {
			throw new IllegalArgumentException("Not a directory: "+root);
		}
		virtualHosts.put(key, root);
	}

	/**
	 * @return the root it had, or null if it wasn't a virtual host
	 * @since 1.1.0
	 */
	public FileSource removeVirtualHost(String name) {
		String key = us.bringardner.parley.ftp.server.commands.Host.normalize(name);
		return key == null ? null : virtualHosts.remove(key);
	}

	/**
	 * @return the virtual hosts (name in lower case to root)
	 * @since 1.1.0
	 */
	public java.util.Map<String, FileSource> getVirtualHosts() {
		return java.util.Collections.unmodifiableMap(new java.util.TreeMap<String, FileSource>(virtualHosts));
	}

	/**
	 * @return the root of the virtual host with this name, or null
	 * @since 1.1.0
	 */
	public FileSource getVirtualHostRoot(String name) {
		String key = us.bringardner.parley.ftp.server.commands.Host.normalize(name);
		return key == null ? null : virtualHosts.get(key);
	}

	public void setFtpRoot(FileSource ftpRoot) throws IOException {
		applyFtpRoot(ftpRoot);
		this.ftpRootGiven = true;
	}

	private void applyFtpRoot(FileSource ftpRoot) throws IOException {
		if( !ftpRoot.exists() ){
			ftpRoot.mkdirs();
		} else if( !ftpRoot.isDirectory() ) {
			throw new IllegalArgumentException("The FTP root is not a directory: "+ftpRoot);
		}
		this.ftpRoot = ftpRoot;
		setFileSourceFactory(ftpRoot.getFileSourceFactory());
	}
	
	/**
	 * @return size (bytes) of the buffer used for data-channel transfers.
	 */
	public int getBufferSize() {
		return bufferSize;
	}

	public void setBufferSize(int bufferSize) {
		if( bufferSize <= 0 ) {
			throw new IllegalArgumentException("bufferSize must be > 0");
		}
		this.bufferSize = bufferSize;
	}

	/**
	 * @return the data-connection inactivity timeout in milliseconds. A transfer
	 * that moves no data for this long is aborted with a 426 reply.
	 */
	public int getDataTimeout() {
		return dataTimeout;
	}

	/**
	 * Applies to processors (connections) created after this call.
	 * @param dataTimeout inactivity timeout in milliseconds (must be > 0)
	 */
	public void setDataTimeout(int dataTimeout) {
		if( dataTimeout <= 0 ) {
			throw new IllegalArgumentException("dataTimeout must be > 0");
		}
		this.dataTimeout = dataTimeout;
	}

	/**
	 * @return timeout (ms) used when connecting to the client for an active (PORT/EPRT) data connection.
	 */
	public int getConnectTimeout() {
		return connectTimeout;
	}

	public void setConnectTimeout(int connectTimeout) {
		if( connectTimeout <= 0 ) {
			throw new IllegalArgumentException("connectTimeout must be > 0");
		}
		this.connectTimeout = connectTimeout;
	}

	/**
	 * @return true if data connections may use an address other than the client's
	 * control connection address (FXP). Default false.
	 */
	public boolean isAllowForeignDataAddress() {
		return allowForeignDataAddress;
	}

	/**
	 * RFC 2577: by default PORT/EPRT must name the client's own address and a port >= 1024,
	 * and a passive data connection must come from the client's address. This prevents
	 * "FTP bounce" attacks and data connection theft. Set true only for FXP.
	 */
	public void setAllowForeignDataAddress(boolean allow) {
		this.allowForeignDataAddress = allow;
	}

	/**
	 * @return how symbolic links inside a user's root are treated (default STRICT).
	 */
	public SymlinkPolicy getSymlinkPolicy() {
		return symlinkPolicy;
	}

	/**
	 * @param policy STRICT (default): links out of the root are refused;
	 * ALLOWED_TARGETS: links may lead into {@link #setAllowedLinkTargets(java.util.List)};
	 * FOLLOW: every link in the root is followed. Takes effect on the next command.
	 */
	public void setSymlinkPolicy(SymlinkPolicy policy) {
		if( policy == null ) {
			throw new IllegalArgumentException("policy must not be null");
		}
		this.symlinkPolicy = policy;
	}

	/**
	 * @return the directories links may lead into with SymlinkPolicy.ALLOWED_TARGETS.
	 */
	public java.util.List<String> getAllowedLinkTargets() {
		return allowedLinkTargets;
	}

	/**
	 * @param targets directories (paths in the server's file system) that symbolic links
	 * inside a user's root may lead into when the policy is ALLOWED_TARGETS.
	 */
	public void setAllowedLinkTargets(java.util.List<String> targets) {
		java.util.List<String> copy = new java.util.ArrayList<String>();
		if( targets != null ) {
			for(String t : targets) {
				if( t != null && !t.trim().isEmpty() ) {
					copy.add(t.trim());
				}
			}
		}
		this.allowedLinkTargets = java.util.Collections.unmodifiableList(copy);
	}

	/**
	 * @return the lowest port of this server's passive (PASV/EPSV) data connections (the
	 * passiveMinPort setting, default 10333)
	 * @since 2.0.0
	 */
	public int getPassiveMinPort() {
		return passivePorts.getMin();
	}

	/**
	 * @return the highest port of this server's passive (PASV/EPSV) data connections (the
	 * passiveMaxPort setting, default 65333)
	 * @since 2.0.0
	 */
	public int getPassiveMaxPort() {
		return passivePorts.getMax();
	}

	/**
	 * The ports this server's passive (PASV/EPSV) data connections are opened on; busy ports are
	 * skipped. Each server has its own range. Takes effect on the next PASV or EPSV.
	 *
	 * @param min the lowest port
	 * @param max the highest port
	 * @throws IllegalArgumentException for a range that is empty or not within 1-65535
	 * @since 2.0.0
	 */
	public void setPassivePortRange(int min, int max) {
		passivePorts.setRange(min, max);
	}

	PassivePorts getPassivePorts() {
		return passivePorts;
	}

	private static java.util.List<String> parseTargets(String value) {
		java.util.List<String> ret = new java.util.ArrayList<String>();
		for(String t : value.split(",")) {
			if( !t.trim().isEmpty() ) {
				ret.add(t.trim());
			}
		}
		return java.util.Collections.unmodifiableList(ret);
	}

	public FileSourceFactory getFileSourceFactory() {
		return factory;
	}
	
	public void setFileSourceFactory(FileSourceFactory factory) {
		this.factory = factory;
	}
	
	@Override
	public void logDebug(String msg) {
		if( isSecure()) {
			msg = "(S) "+msg;
		}
		super.logDebug(msg);
	}

	@Override
	public void logDebug(String msg, Throwable error) {
		if( isSecure()) {
			msg = "(S) "+msg;
		}
		
		super.logDebug(msg, error);
	}


	/** The settings of Server and, added here, the ones only an FTP server has. */
	@Override
	public List<SettingDescriptor> getSettingDescriptors() {
		List<SettingDescriptor> ret = super.getSettingDescriptors();
		ret.addAll(storeSharingDescriptors());
		ret.replaceAll(d -> {
			switch (d.getKey()) {
			case PROPERTY_REQUIRE_TLS:
				return d.withSuggestedValue("true");
			case PROPERTY_LISTENERS:
				return d.withDescription("The ports listened on besides the server's own. The usual port is " + DEFAULT_FTP_PORT
						+ " (the server's own port), with TLS off and Require TLS on, so a client starts TLS before it logs in. "
						+ "Require TLS needs a key store.");
			default:
				return d;
			}
		});
		ret.add(SettingDescriptor.builder(PROPERTY_ROOT, SettingType.TEXT)
				.section(SettingSections.STORAGE)
				.label("FTP root")
				.description("The folder clients see as /: a path inside the server's data store, or a filesource: URL. "
						+"Empty: the data store itself.")
				.setter(value -> rootSetting = value)
				.getter(() -> rootSetting == null ? "" : rootSetting)
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_VIRTUAL_HOSTS, SettingType.TEXT)
				.section(SettingSections.STORAGE)
				.label("Virtual hosts")
				.description("The host names that have a root of their own: name=root entries separated by semicolons.")
				.advanced(true)
				.setter(value -> virtualHostsSetting = value)
				.getter(() -> virtualHostsSetting == null ? "" : virtualHostsSetting)
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_PASSIVE_MIN_PORT, SettingType.WHOLE_NUMBER)
				.section("Passive data connections")
				.label("Lowest passive port")
				.description("The lowest port a passive (PASV, EPSV) data connection is opened on. Open this range in the firewall.")
				.defaultValue(String.valueOf(PassivePorts.DEFAULT_MIN))
				.min(1).max(65535)
				.setter(value -> setPassivePortRange(Integer.parseInt(value), Math.max(Integer.parseInt(value), getPassiveMaxPort())))
				.getter(() -> String.valueOf(getPassiveMinPort()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_PASSIVE_MAX_PORT, SettingType.WHOLE_NUMBER)
				.section("Passive data connections")
				.label("Highest passive port")
				.description("The highest port a passive (PASV, EPSV) data connection is opened on.")
				.defaultValue(String.valueOf(PassivePorts.DEFAULT_MAX))
				.min(1).max(65535)
				.setter(value -> setPassivePortRange(Math.min(Integer.parseInt(value), getPassiveMinPort()), Integer.parseInt(value)))
				.getter(() -> String.valueOf(getPassiveMaxPort()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_EXTERNAL_ADDRESS, SettingType.TEXT)
				.section("Passive data connections")
				.label("Address in passive replies")
				.description("The address passive replies tell the client to connect to, for a server behind address translation (NAT). Empty uses the address the client connected to.")
				.defaultValue("")
				.setter(value -> setExternalAddress(value))
				.getter(() -> getExternalAddress() == null ? "" : getExternalAddress())
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_DATA_TIMEOUT, SettingType.TIME_SPAN)
				.section("Passive data connections")
				.label("Data timeout")
				.description("A transfer that moves no data for this long is stopped with a 426 reply.")
				.defaultValue(Durations.format(DEFAULT_DATA_TIMEOUT))
				.min(1).max(Integer.MAX_VALUE)
				.setter(value -> setDataTimeout(Durations.toInt(Durations.parse(value))))
				.getter(() -> Durations.format(getDataTimeout()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_SYMLINK_POLICY, SettingType.CHOICE)
				.section("Symbolic links")
				.label("Symbolic links")
				.description("STRICT refuses links that lead out of a user's root. ALLOWED_TARGETS also allows links into the directories listed below. FOLLOW follows every link.")
				.defaultValue(SymlinkPolicy.STRICT.name())
				.allowed("STRICT", "ALLOWED_TARGETS", "FOLLOW")
				.setter(value -> setSymlinkPolicy(SymlinkPolicy.parse(value)))
				.getter(() -> getSymlinkPolicy().name())
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_ALLOWED_LINK_TARGETS, SettingType.LIST)
				.section("Symbolic links")
				.label("Allowed link targets")
				.description("Directories, separated by commas, that links may lead into when the symbolic link setting is ALLOWED_TARGETS.")
				.defaultValue("")
				.setter(value -> setAllowedLinkTargets(parseTargets(value == null ? "" : value)))
				.getter(() -> String.join(",", getAllowedLinkTargets()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_ALLOW_FOREIGN_DATA_ADDRESS, SettingType.TRUE_FALSE)
				.section("Passive data connections")
				.label("Allow data to other addresses")
				.description("Let a data connection go to or come from an address other than the client's own (FXP, server to server transfers). Leaving it off prevents FTP bounce attacks, RFC 2577.")
				.defaultValue("false")
				.setter(value -> setAllowForeignDataAddress(Boolean.parseBoolean(value)))
				.getter(() -> String.valueOf(isAllowForeignDataAddress()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_UPLOAD_MODE, SettingType.CHOICE)
				.section("Uploads")
				.label("How uploads are stored")
				.description("ATOMIC writes an upload to a temporary file and replaces the target when it is complete, so a broken upload can't be resumed. IN_PLACE writes into the target, so a broken one can be resumed.")
				.defaultValue(UploadMode.ATOMIC.name())
				.allowed("ATOMIC", "IN_PLACE")
				.setter(value -> setUploadMode(UploadMode.parse(value)))
				.getter(() -> getUploadMode().name())
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_STORE_AT_OFFSET, SettingType.TRUE_FALSE)
				.section("Uploads")
				.label("Write at an offset")
				.description("REST n then STOR writes the upload into the file from n, in place (random access). Such a write is not atomic.")
				.defaultValue("false")
				.advanced(true)
				.setter(value -> setStoreAtOffset(Boolean.parseBoolean(value)))
				.getter(() -> String.valueOf(isStoreAtOffset()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_MAX_UNFINISHED_UPLOADS, SettingType.WHOLE_NUMBER)
				.section("Uploads")
				.label("Unfinished uploads remembered")
				.description("How many unfinished uploads the server remembers so REST and STOR can carry on with them; the oldest are forgotten first. 0 remembers none.")
				.defaultValue(String.valueOf(DEFAULT_MAX_UNFINISHED_UPLOADS))
				.min(0).max(Integer.MAX_VALUE)
				.advanced(true)
				.setter(value -> setMaxUnfinishedUploads(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getMaxUnfinishedUploads()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_BUFFER_SIZE, SettingType.WHOLE_NUMBER)
				.section("Passive data connections")
				.label("Transfer buffer size")
				.description("The size in bytes of the buffer used for data transfers.")
				.defaultValue(String.valueOf(DEFAULT_BUFFER_SIZE))
				.min(1).max(Integer.MAX_VALUE)
				.advanced(true)
				.setter(value -> setBufferSize(Integer.parseInt(value)))
				.getter(() -> String.valueOf(getBufferSize()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_CONNECT_TIMEOUT, SettingType.TIME_SPAN)
				.section("Passive data connections")
				.label("Active connection timeout")
				.description("How long to wait when connecting to the client for an active (PORT, EPRT) data connection.")
				.defaultValue(Durations.format(DEFAULT_CONNECT_TIMEOUT))
				.min(1).max(Integer.MAX_VALUE)
				.advanced(true)
				.setter(value -> setConnectTimeout(Durations.toInt(Durations.parse(value))))
				.getter(() -> Durations.format(getConnectTimeout()))
				.build());
		ret.add(SettingDescriptor.builder(PROPERTY_PASSIVE_PORT, SettingType.WHOLE_NUMBER)
				.section("Passive data connections")
				.label("First passive port")
				.description("The port the first passive data connection tries; 0 starts at the lowest passive port.")
				.defaultValue("0")
				.min(0).max(65535)
				.advanced(true)
				.getter(() -> "0")
				.setter(value -> {
					int first = Integer.parseInt(value);
					if( first > 0 ) {
						passivePorts.startAt(first);
					}
				})
				.build());
		return ret;
	}

	/** What the settings together can't say: the passive range must not be backwards. */
	@Override
	public List<SettingProblem> validateSettings(java.util.Map<String, String> values) {
		List<SettingProblem> ret = super.validateSettings(values);
		String min = values.get(propertyName(PROPERTY_PASSIVE_MIN_PORT));
		String max = values.get(propertyName(PROPERTY_PASSIVE_MAX_PORT));
		if( min != null && max != null && !min.trim().isEmpty() && !max.trim().isEmpty() ) {
			try {
				if( Integer.parseInt(min.trim()) > Integer.parseInt(max.trim()) ) {
					ret.add(new SettingProblem(propertyName(PROPERTY_PASSIVE_MAX_PORT), "is below the lowest passive port, "+min.trim()));
				}
			} catch (NumberFormatException e) {
				// already reported by the settings' own check
			}
		}
		return ret;
	}

	/** The line a client is given when the server refuses its connection: {@value}. */
	public static final String DEFAULT_SERVER_BUSY_MESSAGE = "421 Too busy or too many failed logins from your address, try again later";

	/**
	 * The line for a refused connection (too many connections, or an address banned for failed logins):
	 * the one set, else {@link #DEFAULT_SERVER_BUSY_MESSAGE}, a 421 reply (RFC 959).
	 */
	@Override
	public String getServerBusyMessage() {
		String ret = super.getServerBusyMessage();
		return ret == null ? DEFAULT_SERVER_BUSY_MESSAGE : ret;
	}

	/** @return {@value #SHORT_NAME}: an administration tool starts the data store of this kind of server with it */
	@Override
	public String getShortName() {
		return SHORT_NAME;
	}

	/** The short name of this kind of server */
	public static final String SHORT_NAME = "ftp";
	/**
	 * As {@link ParleyServer}, and then the user must have a folder: one whose
	 * {@value FtpRequestProcessor#PARAMETER_ROOT} attribute is missing or empty can't use FTP.
	 * The folder is relative to the FTP root; {@code /} is all of it.
	 */
	@Override
	public AuthenticationResult authenticate(Credential credential) {
		AuthenticationResult result = super.authenticate(credential);
		ParleyPrincipal principal = result.getPrincipal();
		if( result.getStatus() == AuthenticationResult.Status.AUTHENTICATED && principal != null ) {
			Object folder = principal.getAttribute(FtpRequestProcessor.PARAMETER_ROOT);
			if( folder == null || folder.toString().trim().isEmpty() ) {
				return AuthenticationResult.refused(principal.getName()+" has no FTP folder");
			}
		}
		return result;
	}

}
