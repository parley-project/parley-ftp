/**
 * Copyright 1998-2026 Tony Bringardner
 *
 *   Licensed under the Apache License, Version 2.0 (the "License");
 *   you may not use this file except in compliance with the License.
 *   You may obtain a copy of the License at
 *
 *       http://www.apache.org/licenses/LICENSE-2.0
 *
 *   Unless required by applicable law or agreed to in writing, software
 *   distributed under the License is distributed on an "AS IS" BASIS,
 *   WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *   See the License for the specific language governing permissions and
 *   limitations under the License.
 *
 *	@author Tony Bringardner
 */
package us.bringardner.parley.ftp.server;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.locks.ReentrantLock;

import us.bringardner.parley.core.BaseThread;
import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.iam.AuthenticationResult;
import us.bringardner.parley.iam.AuthorizationResult;
import us.bringardner.parley.iam.Credential;
import us.bringardner.parley.iam.ParleyPermission;
import us.bringardner.parley.iam.ParleyPrincipal;
import us.bringardner.parley.iam.ProtectedResource;
import us.bringardner.parley.iam.Requester;
import us.bringardner.parley.io.CRLFLineReader;
import us.bringardner.parley.io.CRLFLineWriter;
import us.bringardner.parley.io.ILineReader;
import us.bringardner.parley.io.ILineWriter;
import us.bringardner.parley.io.LineTooLongException;
import us.bringardner.parley.net.IGenericResponseCode;
import us.bringardner.parley.net.server.DefaultRequestContextFactory;
import us.bringardner.parley.net.server.ICommand;
import us.bringardner.parley.net.server.ICommandFactory;
import us.bringardner.parley.net.server.IRequestContext;
import us.bringardner.parley.net.server.IRequestContextFactory;
import us.bringardner.parley.net.server.LoginSession;
import us.bringardner.parley.net.server.AbstractEventProcessor;
import us.bringardner.parley.net.server.SessionLog;

/**
 * A command session of a {@link FtpServer} on the hub: reads the control connection's input stream a line at a time,
 * runs each line as a command, and writes the replies to its output stream, on a thread of its own. It is the
 * command loop that parley-net's AbstractCommandProcessor is on a socket, with the connection, the login and the
 * close reasons coming from the hub's connection and the server's {@link AbstractEventProcessor} of the connection instead.
 * <p>
 * The thread of its own is what lets the hub's events (the idle time, the login time limit, a close) arrive while a
 * command, or a login's wait after a wrong password, is running.
 */
public abstract class HubCommandProcessor extends BaseThread implements LoginSession, IGenericResponseCode {

	private static final long serialVersionUID = 1L;

	private volatile FtpServer server;
	private volatile AbstractEventProcessor session;
	private volatile HubConnection hub;
	private volatile java.io.InputStream rawIn;
	private volatile java.io.OutputStream rawOut;
	private volatile ILineReader reader;
	private volatile ILineWriter writer;
	private IRequestContextFactory requestContextFactory = new DefaultRequestContextFactory();
	private ICommandFactory commandFactory;
	private volatile boolean debug;
	private final Map<String,String> cmdUsed = new TreeMap<String, String>();
	private final Map<String, Object> sessionValues = new HashMap<String, Object>();
	private final ReentrantLock outputLock = new ReentrantLock();
	// held while a command runs, so the hub's too-many-failed-logins event waits for the reply of the command that caused it
	private final ReentrantLock commandLock = new ReentrantLock();
	private volatile boolean goodbyeSent;

	public HubCommandProcessor() {
	}

	/** Tie the session to its server, the session the server made for the connection and the hub's connection. */
	final void attach(FtpServer server, AbstractEventProcessor session, HubConnection hub) {
		this.server = server;
		this.session = session;
		this.hub = hub;
		// TLS from the first byte is the port's setting, not the server's: a server can have ports of both sorts
		setSecure(hub.getListener() != null && hub.getListener().isSecure());
		// whether a login needs TLS is the port's setting too
		setRequireTls(session.isRequireTls());
		setName(session.getId());
	}

	public FtpServer getServer() {
		return server;
	}

	public AbstractEventProcessor getSession() {
		return session;
	}

	/**
	 * For a session that has no connection (a test of the replies): write them to this stream.
	 * @param out where the replies go
	 */
	public void useOutput(java.io.OutputStream out) throws IOException {
		rawOut = out;
		writer = new CRLFLineWriter(out, 8192);
		writer.setAutoFlush(false);
	}

	/** @return the hub's connection of this session */
	public HubConnection getHubConnection() {
		return hub;
	}

	public IRequestContextFactory getRequestContextFactory() {
		return requestContextFactory;
	}

	public void setRequestContextFactory(IRequestContextFactory requestContextFactory) {
		this.requestContextFactory = requestContextFactory;
	}

	public ICommandFactory getCommandFactory() {
		return commandFactory;
	}

	public void setCommandFactory(ICommandFactory commandFactory) {
		this.commandFactory = commandFactory;
	}

	public void setDebug(boolean b) {
		this.debug = b;
	}

	public boolean isDebug() {
		return debug;
	}

	public final ReentrantLock getOutputLock() {
		return outputLock;
	}

	// ------------------------------------------------------------------ the login, kept by the server's session

	@Override
	public Requester getRequester() {
		return session.getRequester();
	}

	@Override
	public ParleyPrincipal getPrincipal() {
		return session.getPrincipal();
	}

	@Override
	public AuthenticationResult authenticate(Credential credential) {
		return session.authenticate(credential);
	}

	@Override
	public AuthenticationResult refuseLogin(String reason) {
		return session.refuseLogin(reason);
	}

	@Override
	public boolean isTooManyLoginFailures() {
		return session.isTooManyLoginFailures();
	}

	@Override
	public void logout() {
		session.logout();
	}

	@Override
	public AuthorizationResult checkPermission(ParleyPermission needed, ProtectedResource resource) {
		return session.checkPermission(needed, resource);
	}

	public void setCloseReason(String reason) {
		session.setCloseReason(reason);
	}

	public String getCloseReason() {
		return session.getCloseReason();
	}

	// ------------------------------------------------------------------ session values

	public Map<String, Object> getSessionValues() {
		return sessionValues;
	}

	public void setSessionValue(String name, Object value) {
		sessionValues.put(name, value);
	}

	public Object getSessionValue(String name) {
		return sessionValues.get(name);
	}

	public Object removeSessionValue(String name) {
		return sessionValues.remove(name);
	}

	// ------------------------------------------------------------------ the connection

	/** @return the client's address, null if it has none */
	public InetAddress getClientAddress() {
		return session == null ? null : session.getClientAddress();
	}

	/** @return the address of this server the client connected to */
	public InetAddress getServerAddress() {
		return addressOf(hub == null ? null : hub.getLocalHost());
	}

	static InetAddress addressOf(String host) {
		if( host == null ) {
			return null;
		}
		try {
			return InetAddress.getByName(host);
		} catch (IOException e) {
			return null;
		}
	}

	/** @return when the client last sent or was sent something on the control connection, in ms since 1970; 0 if not connected */
	public long getLastActivity() {
		HubConnection h = hub;
		return h == null ? 0 : h.getLastActivity();
	}

	public boolean isTls() {
		HubConnection h = hub;
		return h != null && h.isSecure();
	}

	/** Open the line reader and writer on the connection's streams. */
	private void openStreams() {
		rawIn = hub.getInputStream();
		rawOut = hub.getOutputStream();
		CRLFLineReader r = new CRLFLineReader(rawIn);
		r.setMaxLineLength(server.getMaxLineLength());
		reader = r;
		try {
			writer = new CRLFLineWriter(rawOut, 8192);
			writer.setAutoFlush(false);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	/**
	 * The control connection as a data connection (SPDT: the client opened it to take the data of another session). The session
	 * reads nothing more from it.
	 */
	public DataConnection openDataConnection() {
		return new DataConnection(hub, rawIn, rawOut);
	}

	/** Send what was written, and close the connection once it has gone. */
	protected void closeConnectionAfterFlush() {
		HubConnection h = hub;
		if( h != null ) {
			h.closeAfterFlush();
		}
	}

	/** Say the session is over: the loop ends after the command that is running, and the connection closes once what was written is sent. */
	@Override
	public void stop() {
		super.stop();
		closeConnectionAfterFlush();
	}

	// ------------------------------------------------------------------ the loop

	@Override
	public void run() {
		running = true;
		try {
			openStreams();
			if( startSession() ) {
				loop();
			}
		} finally {
			if( !stopping ) {
				stop();
			}
			running = false;
			// a write that failed half way may have left the output lock held: a goodbye must not wait for it
			while( outputLock.isHeldByCurrentThread() ) {
				outputLock.unlock();
			}
			closeSession();
		}
	}

	private boolean startSession() {
		try {
			sendGreeting();
			return true;
		} catch(IOException e) {
			connectionFailed(e, "sending the greeting");
		} catch(RuntimeException e) {
			logError("Error starting the session", e);
		} catch(Error e) {
			logError("Fatal error starting the session", e);
		}
		return false;
	}

	private void loop() {
		while( running && !stopping && !isSessionEnding() ) {
			IRequestContext request;
			try {
				request = readRequest();
			} catch(IOException e) {
				connectionFailed(e, "reading a request");
				return;
			} catch(RuntimeException e) {
				logError("Error reading a request", e);
				setCloseReason(SessionLog.REASON_ERROR);
				return;
			}
			if( request == null ) {
				// the client closed the connection, or the protocol ended the session while reading
				return;
			}
			commandLock.lock();
			try {
				try {
					runRequest(request);
				} catch(RuntimeException e) {
					// a failed command should not end the session
					logError("Error processing command "+commandName(request), e);
					replyCommandFailed(request);
				}
				afterRequest();
				// the hub's close can come after the next request is read: nothing more runs once the limit is reached
				if( isTooManyLoginFailures() ) {
					tooManyLoginFailures();
					return;
				}
			} catch(IOException e) {
				connectionFailed(e, "processing a request");
				return;
			} catch(RuntimeException e) {
				logError("Error after command "+commandName(request), e);
				setCloseReason(SessionLog.REASON_ERROR);
				return;
			} catch(Error e) {
				logError("Fatal error in processor", e);
				setCloseReason(SessionLog.REASON_ERROR);
				return;
			} finally {
				commandLock.unlock();
			}
		}
	}

	private void connectionFailed(IOException e, String doing) {
		if( stopping || !hub.isOpen() ) {
			logDebug("Connection ended "+doing+": "+e);
			return;
		}
		if( isTlsHandshakeFailure(e) ) {
			logTlsHandshakeFailure(e);
			setCloseReason(SessionLog.REASON_TLS_HANDSHAKE_FAILED);
		} else if( isConnectionLost(e) ) {
			logDebug("Connection lost "+doing+": "+e);
			setCloseReason(SessionLog.REASON_CONNECTION_LOST);
		} else {
			logError("I/O error "+doing, e);
			setCloseReason(SessionLog.REASON_ERROR);
		}
	}

	private void closeSession() {
		try {
			sessionEnded();
		} catch(Throwable e) {
			logError("Error ending the session", e);
		}
		HubConnection h = hub;
		if( h != null ) {
			h.closeAfterFlush();
		}
		// the hub delivers the close only once the stream is let go
		try {
			InputStream in = rawIn;
			if( in != null ) {
				in.close();
			}
		} catch (IOException e) {
			// closing anyway
		}
		if( isDebug() ) {
			logInfo(""+cmdUsed.size()+" Server commands used "+cmdUsed.keySet());
		}
	}

	/** The greeting, sent when the session starts. */
	protected abstract void sendGreeting() throws IOException;

	/** @return the next request, null when the session is over (the client closed the connection, or too long a line) */
	public IRequestContext readRequest() throws IOException {
		String line;
		try {
			line = reader.readLine();
		} catch(LineTooLongException e) {
			// the rest of the line can't be trusted: the session ends, after telling the client
			try {
				replyLineTooLong(e.getMaxLineLength());
			} catch(IOException ignore) {
				// the client is gone
			}
			logDebug("Line longer than "+e.getMaxLineLength()+" bytes, closing");
			setCloseReason(SessionLog.REASON_LINE_TOO_LONG);
			return null;
		}
		if( line == null ) {
			logDebug("End of input: the client closed the connection");
			setCloseReason(SessionLog.REASON_CLIENT_CLOSED);
			return null;
		}
		return getRequestContextFactory().getRequestContext(line);
	}

	protected void runRequest(IRequestContext context) throws IOException {
		// Only log the command name, the rest of the line may contain credentials (e.g. PASS)
		if( isDebugEnabled() ) {
			logDebug("Received command="+firstWord(context.getCommandLine()));
		}
		ICommand command = getCommandFactory().getCommand(context);
		if( command == null ) {
			reply(REPLY_500_GENERIC_ERROR, "Not a valid command ("+context.getCommandLine()+").");
			return;
		}
		recordCommandUsed(command.getName());
		if( !(command instanceof FtpCommand) ) {
			reply(REPLY_500_GENERIC_ERROR, "Not a valid command ("+context.getCommandLine()+").");
			return;
		}
		FtpRequestProcessor ftp = (FtpRequestProcessor) this;
		if( command instanceof us.bringardner.parley.ftp.server.commands.LoginOnlyCommand && getPrincipal() == null ) {
			// needs a login, and checks read or write itself
			ftp.refuseNotLoggedIn(command.getName());
		} else if( !command.requiresAuthorization() ) {
			((FtpCommand) command).execute(ftp, context);
		} else {
			AuthorizationResult allowed = checkPermission(command.getPermission(), null);
			if( allowed.getStatus() == AuthorizationResult.Status.ALLOWED ) {
				((FtpCommand) command).execute(ftp, context);
			} else if( allowed.getStatus() == AuthorizationResult.Status.UNAVAILABLE ) {
				logError(command.getName()+" not checked: "+allowed.getReason());
				replyPermissionUnavailable(command);
			} else {
				replyNotAuthorized(command, reportMissingPermission(command.getName(), command.getPermission()));
			}
		}
	}

	/** After each request, before the next is read. */
	protected void afterRequest() throws IOException {
	}

	/** @return true when the protocol has ended the session: the loop stops */
	protected boolean isSessionEnding() {
		return false;
	}

	/** Called once when the session is over, whatever ended it. */
	protected void sessionEnded() {
	}

	/**
	 * The hub says the connection has had too many failed logins. The reply to the command that failed is sent first
	 * (the event waits for the command), then the goodbye, then the hub closes the connection.
	 */
	void tooManyLoginFailures() {
		commandLock.lock();
		try {
			if( !goodbyeSent && hub.isOpen() ) {
				goodbyeSent = true;
				logInfo("Too many failed logins, closing the connection from "+clientAddressText());
				setCloseReason(SessionLog.REASON_TOO_MANY_LOGIN_FAILURES);
				replyTooManyLoginFailures();
			}
		} catch(IOException e) {
			logDebug("Can't say goodbye: "+e);
		} finally {
			commandLock.unlock();
		}
		super.stop();
	}

	/** The goodbye of a connection with too many failed logins. */
	protected void replyTooManyLoginFailures() throws IOException {
	}

	/** The server is closing this session on its own (idle, login time limit, stopping): the protocol's goodbye. */
	public void replyClosing(us.bringardner.parley.net.server.CloseReason reason) throws IOException {
	}

	protected boolean isConnectionLost(IOException e) {
		// ClosedChannelException: the client hung up and the hub closed the channel before this wrote to it, as when a
		// port scanner connects and leaves before the greeting
		return e instanceof java.net.SocketException || e instanceof java.nio.channels.ClosedChannelException
				|| e instanceof us.bringardner.parley.net.server.ConnectionLostException;
	}

	protected void recordCommandUsed(String name) {
		if( isDebug() && name != null ) {
			cmdUsed.put(name, name);
		}
	}

	private static String firstWord(String line) {
		if( line == null ) {
			return null;
		}
		String tmp = line.trim();
		int idx = tmp.indexOf(' ');
		return idx > 0 ? tmp.substring(0, idx) : tmp;
	}

	private static String commandName(IRequestContext request) {
		try {
			return request.getFirstToken();
		} catch(RuntimeException e) {
			return null;
		}
	}

	public String reportMissingPermission(String command, ParleyPermission permission) {
		ParleyPrincipal principal = getPrincipal();
		String text;
		if( principal == null ) {
			text = "nobody is logged in";
		} else {
			text = principal.getName()+" doesn't have the "+permission.getName()+" permission";
		}
		InetAddress from = getRequester().getClientAddress();
		logWarn(command+" refused: "+text+"; client "+(from == null ? "unknown" : from.getHostAddress()));
		return text;
	}

	protected void replyCommandFailed(IRequestContext request) throws IOException {
		reply(REPLY_500_GENERIC_ERROR, "An error occured processing the request.");
	}

	protected void replyNotAuthorized(ICommand command, String reason) throws IOException {
		reply(REPLY_500_GENERIC_ERROR, command.getName()+" refused: "+reason);
	}

	protected void replyPermissionUnavailable(ICommand command) throws IOException {
		reply(REPLY_400_GENERIC_TEMPORARY_ERROR, command.getName()+" can't be checked now, try again later");
	}

	protected void replyLineTooLong(int maxLineLength) throws IOException {
		reply(REPLY_500_GENERIC_ERROR, "Line too long (max "+maxLineLength+" bytes)");
	}

	// ------------------------------------------------------------------ replies

	public String translateResponseCode(int code) {
		return ""+code;
	}

	public void reply(int responseCode, String text) throws IOException {
		reply(translateResponseCode(responseCode)+" "+text);
	}

	public void reply(String text) throws IOException {
		ReentrantLock lock = getOutputLock();
		lock.lock();
		try {
			writer.writeLine(text);
			writer.flush();
		} finally {
			lock.unlock();
		}
	}

	public void reply(List<String> lines) throws IOException {
		ReentrantLock lock = getOutputLock();
		lock.lock();
		try {
			for (String line : lines) {
				writer.writeLine(line);
			}
			writer.flush();
		} finally {
			lock.unlock();
		}
	}

	// ------------------------------------------------------------------ TLS

	public static boolean isTlsHandshakeFailure(Throwable e) {
		return handshakeFailure(e) != null;
	}

	private static javax.net.ssl.SSLHandshakeException handshakeFailure(Throwable e) {
		for (int depth = 0; e != null && depth < 20; depth++, e = e.getCause()) {
			if (e instanceof javax.net.ssl.SSLHandshakeException) {
				return (javax.net.ssl.SSLHandshakeException) e;
			}
		}
		return null;
	}

	protected void logTlsHandshakeFailure(Throwable e) {
		javax.net.ssl.SSLHandshakeException h = handshakeFailure(e);
		String why = h == null ? String.valueOf(e) : h.getMessage();
		logInfo("TLS handshake with " + clientAddressText() + " failed: " + why);
	}

	/**
	 * Start TLS on the control connection (AUTH TLS), after the reply that agrees to it, and wait for the handshake.
	 * @throws IOException if the handshake fails or doesn't finish
	 */
	protected void startControlTls() throws IOException {
		writer.flush();
		hub.startTls();
		long end = System.currentTimeMillis()+30000;
		while( !hub.isSecure() ) {
			if( !hub.isOpen() ) {
				throw new javax.net.ssl.SSLHandshakeException("The connection closed during the TLS handshake");
			}
			if( System.currentTimeMillis() > end ) {
				throw new javax.net.ssl.SSLHandshakeException("The TLS handshake did not finish");
			}
			try {
				Thread.sleep(5);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				throw new IOException("Interrupted during the TLS handshake", e);
			}
		}
	}

	/** Turn TLS off on the control connection (CCC), after the reply was sent. */
	protected void stopControlTls() throws IOException {
		writer.flush();
		hub.stopTls();
	}

	protected String clientAddressText() {
		InetAddress a = getClientAddress();
		return a == null ? "the client" : a.getHostAddress();
	}
}
