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
 * ~version~V000.01.49-V000.01.46-V000.01.33-V000.01.11-V000.01.02-V000.00.01-V000.00.00-
 */
package us.bringardner.parley.ftp.server;

import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import us.bringardner.parley.core.hub.HubListener;
import us.bringardner.parley.core.hub.HubListenerSettings;

/**
 * The server side of a passive (PASV / EPSV) data connection.
 * <p>
 * {@link #open(FtpRequestProcessor)} opens a listener of the server's data hub <b>before</b> the 227/229
 * reply is sent, so the advertised port is always valid and there is no startup wait.
 * The client's connection is taken, on the control thread, the first time the data connection
 * is needed (what it sends meanwhile is kept by the hub). A passive socket is used for exactly one
 * data connection: the listener is closed as soon as a connection is taken, when the wait times out,
 * or when {@link #abor()} is called (a new PASV/PORT, ABOR or end of session).
 */
public  class PassiveSocket {

	/** Kept for compatibility, no longer used. */
	public static final int MAX_ERRORS = 4;

	/** The ports for a processor whose server isn't an FtpServer (each FtpServer has its own) */
	private static final PassivePorts OTHER_SERVERS = new PassivePorts();

	private final FtpRequestProcessor processor;
	private final InetAddress advertisedAddress;
	private final int port;
	private final HubListener listener;
	private final DataReceiver receiver;
	/**
	 * Guards dataConnection and closed. A lock, not synchronized: getDataConnection() waits for the client, and on
	 * Java 21-23 a virtual thread blocked inside a monitor pins its carrier thread (BJL-52).
	 */
	private final java.util.concurrent.locks.ReentrantLock lock = new java.util.concurrent.locks.ReentrantLock();
	private DataConnection dataConnection;
	private boolean closed = false;

	/**
	 * Listen on a free port in the server's passive port range.
	 *
	 * @param processor the control connection that owns this data connection
	 * @return a listening PassiveSocket
	 * @throws IOException if no port in the range could be opened
	 */
	public static PassiveSocket open(FtpRequestProcessor processor) throws IOException {
		InetAddress local = processor.getServerAddress();
		PassivePorts ports = processor.ftpServer() != null
				? processor.ftpServer().getPassivePorts() : OTHER_SERVERS;
		int min = ports.getMin();
		int max = ports.getMax();
		int attempts = ports.size();
		IOException last = null;
		for(int i = 0; i < attempts; i++) {
			int port = ports.next();
			DataReceiver receiver = new DataReceiver(processor, true);
			try {
				HubListener l = processor.ftpServer().getDataHub().listen(new HubListenerSettings(port)
						.name("ftp-data")
						.bindAddress(local == null ? null : local.getHostAddress())
						.backlog(1)
						.factory(c -> receiver));
				return new PassiveSocket(processor, l, receiver, advertisedAddress(processor, local));
			} catch (IOException e) {
				// Port in use (or not permitted), try the next one.
				last = e;
			}
		}
		throw new IOException("No free passive port in range "+min+"-"+max, last);
	}

	private static InetAddress advertisedAddress(FtpRequestProcessor processor, InetAddress local) {
		String tmp = processor.ftpServer() != null ? processor.ftpServer().getExternalAddress() : null;
		if( tmp != null ) {
			try {
				return InetAddress.getByName(tmp);
			} catch (UnknownHostException e) {
				processor.logError("Can't find address for external ("+tmp+")");
			}
		}
		return local;
	}

	private PassiveSocket(FtpRequestProcessor processor, HubListener listener, DataReceiver receiver, InetAddress advertised) {
		this.processor = processor;
		this.listener = listener;
		this.receiver = receiver;
		this.port = listener.getPort();
		this.advertisedAddress = advertised;
	}

	/**
	 * Close the listener and any data connection taken from it.
	 */
	public void abor() {
		lock.lock();
		try {
			closed = true;
			listener.close();
			if( dataConnection != null ) {
				dataConnection.abort();
				dataConnection = null;
			}
			receiver.future().cancel(false);
			DataConnection late = receiver.future().isDone() && !receiver.future().isCompletedExceptionally() ? receiver.future().getNow(null) : null;
			if( late != null ) {
				late.abort();
			}
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Take the client's data connection (waits up to the processor's activity timeout).
	 *
	 * @return the data connection, or null if the client did not connect in time
	 * or this passive socket was closed.
	 */
	public DataConnection getDataConnection() {
		lock.lock();
		try {
			if( dataConnection != null || closed ) {
				return dataConnection;
			}
			int timeout = processor.getActivityTimeOut();
			try {
				dataConnection = receiver.future().get(timeout > 0 ? timeout : FtpServer.DEFAULT_DATA_TIMEOUT, TimeUnit.MILLISECONDS);
			} catch (TimeoutException e) {
				processor.logDebug("Timed out waiting for passive data connection on port "+port);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			} catch (ExecutionException | java.util.concurrent.CancellationException e) {
				if( !closed ) {
					processor.logError("Error accepting passive data connection on port "+port, e);
				}
			} finally {
				// One connection per PASV.
				listener.close();
			}
			return dataConnection;
		} finally {
			lock.unlock();
		}
	}

	/**
	 * @return the port this passive socket is listening on
	 */
	public int getPort() {
		return port;
	}

	/**
	 * @return the address told to the client
	 * @since 1.1.0
	 */
	public InetAddress getAdvertisedAddress() {
		return advertisedAddress;
	}

	/**
	 * @return true if the advertised address can be expressed in a PASV (IPv4) reply.
	 */
	public boolean isIpv4() {
		return advertisedAddress instanceof Inet4Address;
	}

	/**
	 * @return the PASV address in h1,h2,h3,h4,p1,p2 form
	 */
	@Override
	public String toString() {
		byte [] b = advertisedAddress.getAddress();
		StringBuilder ret = new StringBuilder();
		if( b.length == 4 ) {
			for(byte v : b) {
				ret.append(v & 0xff).append(',');
			}
		}
		return ret.append(port / 256).append(',').append(port % 256).toString();
	}
}
