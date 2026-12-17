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
import java.io.OutputStream;
import java.net.InetAddress;

import us.bringardner.parley.core.hub.HubConnection;
import us.bringardner.parley.core.hub.HubTlsRole;

/**
 * One FTP data connection, a connection of the server's hub (see {@link FtpServer#getDataHub()}): what a transfer reads
 * or writes, whether the client opened it (passive) or the server did (active, or the connection of an SPDT).
 * <p>
 * When the data channel is protected (PROT P) the TLS handshake is not done when the connection is made but when
 * {@link #handshake()} is called, after the 150 reply: a client may wait for the 150 before it starts its side,
 * and the TLS session is the control connection's, resumed (RFC 4217 section 10.2).
 */
public final class DataConnection implements java.io.Closeable {

	private final HubConnection hub;
	private volatile InputStream in;
	private volatile OutputStream out;
	private volatile boolean tlsRequired;
	/** the server closed it */
	private volatile boolean closedHere;
	/** a transfer has its streams */
	private volatile boolean taken;

	private final DataReceiver receiver;

	DataConnection(HubConnection hub, DataReceiver receiver) {
		this.hub = hub;
		this.receiver = receiver;
	}

	/** A data connection that uses the streams a session already holds (SPDT: the connection the client opened to the control port) */
	DataConnection(HubConnection hub, InputStream in, OutputStream out) {
		this.hub = hub;
		this.receiver = null;
		this.in = in;
		this.out = out;
	}

	/**
	 * The data on this connection is protected: {@link #handshake()} makes it TLS, in the TLS session of the control connection.
	 * @param control the control connection, null to start a new TLS session
	 */
	void requireTls(HubConnection control) {
		this.tlsRequired = true;
		// TLS starts now, before the 150 reply: the client's hello may arrive any time after it, and bytes the hub reads
		// before TLS starts are not handshake bytes. The server side says nothing until the hello comes.
		try {
			hub.startTls(HubTlsRole.SERVER, control != null && control.isSecure() ? control : null);
		} catch (IOException e) {
			tlsFailure = e;
		}
	}

	private volatile IOException tlsFailure;

	/** @return true if the data on this connection is TLS, or will be once {@link #handshake()} is called */
	public boolean isTlsRequired() {
		return tlsRequired || hub.isSecure();
	}

	/**
	 * Start TLS if the data channel is protected, and wait for the handshake to finish. A connection that doesn't need it,
	 * or that has done it, is left as it is.
	 * @throws IOException if the handshake fails
	 */
	public void handshake() throws IOException {
		if( !tlsRequired || hub.isSecure() ) {
			return;
		}
		{
			if( tlsFailure != null ) {
				throw new javax.net.ssl.SSLHandshakeException("TLS could not be started on the data connection: "+tlsFailure.getMessage());
			}
			long end = System.currentTimeMillis()+30000;
			while( !hub.isSecure() ) {
				if( !hub.isOpen() ) {
					throw new javax.net.ssl.SSLHandshakeException("The data connection closed during the TLS handshake");
				}
				if( System.currentTimeMillis() > end ) {
					throw new javax.net.ssl.SSLHandshakeException("The TLS handshake of the data connection did not finish");
				}
				try {
					Thread.sleep(2);
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IOException("Interrupted during the TLS handshake", e);
				}
			}
		}
	}

	/**
	 * The stream is not taken from the hub until the first read: a transfer gets its streams before the TLS handshake, and
	 * a connection whose stream is held is not read, so the handshake could not be made.
	 */
	public synchronized InputStream getInputStream() {
		taken = true;
		InputStream ret = in;
		if( ret == null ) {
			ret = new InputStream() {
				private InputStream raw;

				private InputStream raw() {
					if( raw == null ) {
						raw = hub.getInputStream();
						if( hub.isReadingPaused() ) {
							hub.resumeReading();
						}
					}
					return raw;
				}

				@Override
				public int read() throws IOException {
					byte[] one = new byte[1];
					int n = read(one, 0, 1);
					return n < 0 ? -1 : one[0] & 0xff;
				}

				@Override
				public int read(byte[] b, int off, int len) throws IOException {
					int n = len == 0 || receiver == null ? 0 : receiver.drain(b, off, len);
					if( n > 0 ) {
						return n;
					}
					n = raw().read(b, off, len);
					if( n < 0 && receiver != null ) {
						// a reset ends the input like a close does; the error comes as an event just after
						Throwable error = receiver.awaitError(50);
						if( error != null ) {
							throw new IOException("The data connection failed: "+error.getMessage(), error);
						}
					}
					return n;
				}

				@Override
				public int available() throws IOException {
					return raw == null ? 0 : raw.available();
				}

				@Override
				public void close() throws IOException {
					if( raw != null ) {
						raw.close();
					}
				}
			};
			in = ret;
		}
		return ret;
	}

	public synchronized OutputStream getOutputStream() {
		taken = true;
		OutputStream ret = out;
		if( ret == null ) {
			ret = hub.getOutputStream();
			out = ret;
		}
		return ret;
	}

	/** @return the client's address */
	public InetAddress getInetAddress() {
		return HubCommandProcessor.addressOf(hub.getRemoteHost());
	}

	/** @return the server's address this connection is on */
	public InetAddress getLocalAddress() {
		return HubCommandProcessor.addressOf(hub.getLocalHost());
	}

	/**
	 * A client may send everything and close its side before the server has looked at the command (a small upload
	 * in passive mode does that): the hub then reports the connection as not open, but what arrived is kept and can
	 * still be read. Such a connection is usable until a transfer takes it; one that failed, one the server closed
	 * and one a transfer already took is closed.
	 */
	public boolean isClosed() {
		if( hub.isOpen() ) {
			return false;
		}
		return closedHere || taken || receiver == null || receiver.awaitError(0) != null;
	}

	/**
	 * Wait until no more than maxPending bytes are waiting to be sent (the hub accepts writes without waiting for the peer).
	 * @param stallMillis how long the peer may take without receiving anything
	 * @return false if the peer stalled, or the connection closed, before that
	 */
	public boolean drain(long maxPending, long stallMillis) {
		long last = hub.getPendingBytes();
		long since = System.currentTimeMillis();
		while( last > maxPending ) {
			if( !hub.isOpen() ) {
				return false;
			}
			try {
				Thread.sleep(2);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
				return false;
			}
			long p = hub.getPendingBytes();
			long now = System.currentTimeMillis();
			if( p < last ) {
				since = now;
			} else if( now-since > stallMillis ) {
				return false;
			}
			last = p;
		}
		return true;
	}

	/** End the connection once what was written has gone: the end of a download, the client sees the end of the data. */
	public void close() {
		closedHere = true;
		hub.closeAfterFlush();
	}

	/** End the connection now: an abort, a stalled transfer, the end of the session. What was not sent is lost. */
	public void abort() {
		closedHere = true;
		hub.close();
	}

	@Override
	public String toString() {
		return "DataConnection["+hub.getRemoteHost()+":"+hub.getRemotePort()+" to "+hub.getLocalPort()+"]";
	}
}
