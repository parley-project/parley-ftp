package us.bringardner.parley.ftp.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static us.bringardner.parley.ftp.test.RawFtp.code;

import java.io.File;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.ftp.server.FtpServer;
import us.bringardner.parley.net.server.BlockingServer;
import us.bringardner.parley.net.server.FileUserRegistry;

/**
 * A client may send everything and close its end of the data connection before the server has looked at the
 * STOR (FileZilla does it with a small file): the upload must still be stored, and the transfer still ends with 226.
 */
public class TestEarlyClose {

	private static final int PORT = 8064;
	private static FtpServer server;
	private static File root;

	@BeforeAll
	public static void start() throws Exception {
		System.setProperty(FtpServer.FTP_PREFIX+"."+BlockingServer.AUTHENTICATION_PROVIDER_PROPERTY, WritableAnonymousUserRegistry.class.getName());
		System.clearProperty(FtpServer.FTP_PREFIX+"."+FileUserRegistry.PROPERTY_FILE);
		root = new File(FtpTestSupport.scratchDir("TestEarlyClose")).getAbsoluteFile();
		root.mkdirs();
		server = RawFtp.startServer(PORT, root);
	}

	@AfterAll
	public static void stop() throws Exception {
		System.clearProperty(FtpServer.FTP_PREFIX+"."+BlockingServer.AUTHENTICATION_PROVIDER_PROPERTY);
		server.stop();
	}

	private static byte[] content(int size) {
		byte[] b = new byte[size];
		for (int i = 0; i < size; i++) {
			b[i] = (byte) (i * 31 + 7);
		}
		return b;
	}

	@Test
	public void passiveUploadClosedBeforeStor() throws Exception {
		byte[] data = content(3066);
		try (RawFtp c = new RawFtp(PORT).login()) {
			assertEquals(200, code(c.send("TYPE I")));
			Socket d = c.pasv();
			d.getOutputStream().write(data);
			d.getOutputStream().flush();
			d.close();
			Thread.sleep(200);
			List<String> r = c.send("STOR early-passive.bin");
			assertEquals(1, code(r) / 100, r.toString());
			assertEquals(226, code(c.read()));
		}
		assertArrayEquals(data, Files.readAllBytes(new File(root, "early-passive.bin").toPath()));
	}

	@Test
	public void activeUploadClosedBeforeStor() throws Exception {
		byte[] data = content(3066);
		try (RawFtp c = new RawFtp(PORT).login(); ServerSocket listen = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
			assertEquals(200, code(c.send("TYPE I")));
			int p = listen.getLocalPort();
			assertEquals(200, code(c.send("PORT 127,0,0,1," + (p / 256) + "," + (p % 256))));
			try (Socket d = listen.accept()) {
				d.getOutputStream().write(data);
				d.getOutputStream().flush();
			}
			Thread.sleep(200);
			List<String> r = c.send("STOR early-active.bin");
			assertEquals(1, code(r) / 100, r.toString());
			assertEquals(226, code(c.read()));
		}
		assertArrayEquals(data, Files.readAllBytes(new File(root, "early-active.bin").toPath()));
	}

	@Test
	public void usedConnectionIsNotReused() throws Exception {
		byte[] data = content(100);
		try (RawFtp c = new RawFtp(PORT).login()) {
			assertEquals(200, code(c.send("TYPE I")));
			c.sendData("STOR first.bin", data);
			// the connection of the first transfer is gone: a second STOR needs a new PASV or PORT
			List<String> r = c.send("STOR second.bin");
			assertEquals(425, code(r), r.toString());
		}
		assertTrue(new File(root, "first.bin").exists());
	}
}
