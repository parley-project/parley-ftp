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

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.net.server.CloseReason;
import us.bringardner.parley.net.server.AbstractEventProcessor;

/**
 * What the hub gives a {@link FtpServer} for one control connection: it starts the {@link FtpRequestProcessor}, which reads
 * and writes the connection's streams on a thread of its own, and passes on the events that end or limit the session.
 */
final class FtpHubProcessor extends AbstractEventProcessor {

	private static final long serialVersionUID = 1L;

	private final FtpRequestProcessor processor;
	private final FtpServer server;

	FtpHubProcessor(FtpServer server) {
		this.server = server;
		this.processor = new FtpRequestProcessor();
		processor.setActivityTimeOut(server.getDataTimeout());
		// a session blocks on its streams, which costs nothing on a virtual thread
		processor.setVirtual(Boolean.TRUE);
	}

	/** The server has given the connection and the session's ID: the command session gets both */
	@Override
	public void start() {
		server.sessionOpened(this);
		processor.attach(server, this, getHubConnection());
	}

	@Override
	public void stop() {
		processor.stop();
		super.stop();
	}

	@Override
	public void onConnect(HubConnection connection) {
		processor.start();
	}

	/** The server's rule is that an idle connection ends; the client is told first (the server closes it once this returns). */
	@Override
	public void onIdle(HubConnection connection) {
		try {
			processor.replyClosing(CloseReason.IDLE);
		} catch (IOException e) {
			server.logDebug("Can't say goodbye to an idle connection: "+e);
		}
	}

	/** The server is stopping: tell the client (RFC 959, 421) and give the reply a moment to go out */
	void sayServerIsStopping(HubConnection connection) {
		try {
			processor.replyClosing(CloseReason.SERVER_STOPPING);
		} catch (IOException e) {
			server.logDebug("Can't say goodbye, the server is stopping: "+e);
			return;
		}
		long end = System.currentTimeMillis()+1000;
		while( connection.getPendingBytes() > 0 && connection.isOpen() && System.currentTimeMillis() < end ) {
			try {
				Thread.sleep(2);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return;
			}
		}
	}

	HubConnection connection() {
		return processor.getHubConnection();
	}

	/** Nobody logged in in time: the client is told first (the server closes the connection once this returns). */
	@Override
	public void onLoginTimeLimit(HubConnection connection) {
		try {
			processor.replyClosing(CloseReason.LOGIN_TIME_LIMIT);
		} catch (IOException e) {
			server.logDebug("Can't say goodbye at the login time limit: "+e);
		}
	}

	@Override
	public void onTooManyLoginFailures(HubConnection connection) {
		processor.tooManyLoginFailures();
	}

	@Override
	public void onError(HubConnection connection, Throwable error) {
		server.logDebug("Control connection error: "+error);
	}

	@Override
	public void onClose(HubConnection connection) {
		server.sessionClosed(this);
		processor.stop();
	}
}
