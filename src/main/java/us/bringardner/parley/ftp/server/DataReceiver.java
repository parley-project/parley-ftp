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
import java.net.InetAddress;
import java.util.concurrent.CompletableFuture;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubProcessor;

/**
 * Hands a data connection of the hub (one the client made to a passive port, or one the server made to the client) to the
 * session waiting for it. What the client sends meanwhile is kept, not read, so the TLS handshake of a protected data
 * connection can still be made when the transfer starts.
 */
final class DataReceiver implements HubProcessor {

	private static final String REJECTED = "ftp.rejectedDataConnection";

	private final FtpRequestProcessor processor;
	private final CompletableFuture<DataConnection> future = new CompletableFuture<DataConnection>();
	private final boolean checkPeer;

	/**
	 * @param processor the session the connection is for
	 * @param checkPeer true for a connection the client made: only the client's own address may take the data connection
	 * (RFC 2577) unless the server allows foreign addresses
	 */
	DataReceiver(FtpRequestProcessor processor, boolean checkPeer) {
		this.processor = processor;
		this.checkPeer = checkPeer;
	}

	CompletableFuture<DataConnection> future() {
		return future;
	}

	@Override
	public void onConnect(HubConnection connection) {
		if( checkPeer ) {
			InetAddress peer = HubCommandProcessor.addressOf(connection.getRemoteHost());
			if( !processor.isAllowedPassivePeer(peer) ) {
				// RFC 2577: don't let a third party steal the data connection
				processor.logInfo("Rejected passive data connection from "+connection.getRemoteHost()
						+" (control connection is from "+processor.getClientAddress().getHostAddress()+")");
				connection.setAttribute(REJECTED, Boolean.TRUE);
				connection.close();
				return;
			}
		}
		connection.pauseReading();
		DataConnection ret = new DataConnection(connection, this);
		if( !future.complete(ret) ) {
			// nobody is waiting any more
			connection.close();
		}
	}

	private java.io.ByteArrayOutputStream pending = new java.io.ByteArrayOutputStream();
	private byte[] pendingBytes = new byte[0];
	private int pendingAt;

	/** What the client sent while the connection was read for the TLS handshake and nobody held its stream yet: kept for the transfer */
	@Override
	public void onMessage(HubConnection connection, Object message) {
		if( message instanceof byte[] ) {
			synchronized (this) {
				pending.write((byte[])message, 0, ((byte[])message).length);
			}
		}
	}

	/** Copy kept bytes into b, 0 if there are none */
	synchronized int drain(byte[] b, int off, int len) {
		if( pendingAt >= pendingBytes.length && pending.size() > 0 ) {
			pendingBytes = pending.toByteArray();
			pending.reset();
			pendingAt = 0;
		}
		int n = Math.min(len, pendingBytes.length-pendingAt);
		if( n > 0 ) {
			System.arraycopy(pendingBytes, pendingAt, b, off, n);
			pendingAt += n;
		}
		return n;
	}

	private volatile Throwable error;

	/** @return the error the connection failed with, waiting a little for it to be reported; null if it ended normally */
	Throwable awaitError(long millis) {
		long end = System.currentTimeMillis()+millis;
		while( error == null && System.currentTimeMillis() < end ) {
			try {
				Thread.sleep(2);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				break;
			}
		}
		return error;
	}

	@Override
	public void onError(HubConnection connection, Throwable error) {
		if( connection.getAttribute(REJECTED) != null ) {
			return;
		}
		this.error = error;
		future.completeExceptionally(error);
	}

	@Override
	public void onClose(HubConnection connection) {
		if( connection.getAttribute(REJECTED) != null ) {
			// a connection from the wrong address: the one the session waits for may still come
			return;
		}
		if( future.isDone() && !future.isCompletedExceptionally() ) {
			// the session may still be waiting to use it: say why it is gone
			processor.logInfo("The data connection "+connection.getLocalHost()+":"+connection.getLocalPort()+" to "
					+connection.getRemoteHost()+":"+connection.getRemotePort()+" closed"
					+(error == null ? " (by the client or by the server, no error)" : " after the error: "+error));
		}
		future.completeExceptionally(new IOException("The data connection closed before it was used"));
	}
}
