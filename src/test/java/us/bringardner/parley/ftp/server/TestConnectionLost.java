package us.bringardner.parley.ftp.server;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.SocketException;
import java.nio.channels.ClosedChannelException;

import org.junit.jupiter.api.Test;

/** Which I/O errors mean the client went away, which is logged quietly. */
public class TestConnectionLost {

	private final HubCommandProcessor processor = new FtpRequestProcessor();

	@Test
	public void aClosedChannelIsALostConnection() {
		assertTrue(processor.isConnectionLost(new ClosedChannelException()));
		assertTrue(processor.isConnectionLost(new SocketException("Connection reset")));
	}

	@Test
	public void anyOtherErrorIsStillAnError() {
		assertFalse(processor.isConnectionLost(new IOException("disk full")));
	}
}
