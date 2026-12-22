package us.bringardner.parley.ftp.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Files;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import us.bringardner.parley.files.FileSourceFactory;
import us.bringardner.parley.ftp.server.FtpServer;
import us.bringardner.parley.net.lock.Sharing;
import us.bringardner.parley.net.server.FileUserRegistry;
import us.bringardner.parley.net.server.ParleyListener;
import us.bringardner.parley.net.server.Server;

/**
 * Whether a session started with TLS comes from the port the client used, not from the server's own
 * secure setting: a clear server with a TLS port added, and a TLS server with a clear port added.
 */
public class TestTlsPerPort {

	// free ports the system picks: a fixed one may already be taken on the machine running the test (a tunnel on
	// 127.0.0.1 gets the connections meant for a server listening on all addresses)
	private static int clearMain, addedTls, tlsMain, addedClear;

	private static FtpServer clearServer, tlsServer;
	private static File root;
	private static SSLContext trustAll;

	@BeforeAll
	public static void start() throws Exception {
		File keystore = new File(TestFtpBaseTestClass.TEST_KEYSTORE);
		TestFtpBaseTestClass.makeTestKeystore(keystore);
		System.setProperty("parley.ftp.keyStoreName", keystore.getPath());
		System.setProperty("parley.ftp.keyStorePassword", "peekab00");
		System.setProperty("parley.ftp.keyStoreType", "PKCS12");
		System.setProperty("parley.ftp.algorithm", "SunX509");
		System.setProperty(FtpServer.FTP_PREFIX+"."+Server.AUTHENTICATION_PROVIDER_PROPERTY, WritableAnonymousUserRegistry.class.getName());
		System.clearProperty(FtpServer.FTP_PREFIX+"."+FileUserRegistry.PROPERTY_FILE);

		root = new File(FtpTestSupport.scratchDir("FtpTlsPerPort")).getAbsoluteFile();
		assertTrue(root.mkdirs());
		Files.write(new File(root, "file.txt").toPath(), new byte[] { 1, 2, 3 });

		clearServer = startServer(false, "tls", true);
		clearMain = port(clearServer, ParleyListener.MAIN);
		addedTls = port(clearServer, "tls");
		tlsServer = startServer(true, "clear", false);
		tlsMain = port(tlsServer, ParleyListener.MAIN);
		addedClear = port(tlsServer, "clear");

		trustAll = SSLContext.getInstance("TLS");
		trustAll.init(null, new TrustManager[] { new TestFtpBaseTestClass.TrustAll() }, null);
	}

	private static FtpServer startServer(boolean secure, String name, boolean addedSecure) throws Exception {
		FtpServer s = new FtpServer();
		s.setStoreSharing(Sharing.HOST);
		s.setSecure(secure);
		s.setRequireTls(true);
		s.setFtpRoot(FileSourceFactory.getDefaultFactory().createFileSource(root.getAbsolutePath()));
		// both serve the same folder, and ports of 0 would give them the same default id
		s.setServerId("per-port-" + name);
		s.setPort(0);
		s.addListener(name, 0, null, addedSecure);
		s.start();
		long t = System.currentTimeMillis();
		while (!s.isRunning() && System.currentTimeMillis() - t < 5000) {
			Thread.sleep(20);
		}
		assertTrue(s.isRunning());
		return s;
	}

	/** @return the port the server's listener of that name is really on */
	private static int port(FtpServer server, String listener) {
		for (ParleyListener l : server.getListeners()) {
			if (l.getName().equals(listener)) {
				return l.getLocalPort();
			}
		}
		throw new AssertionError("no listener " + listener);
	}

	@AfterAll
	public static void stop() throws Exception {
		for (FtpServer s : new FtpServer[] { clearServer, tlsServer }) {
			if (s != null) {
				s.stop();
			}
		}
		if (root != null) {
			new File(root, "file.txt").delete();
			root.delete();
		}
	}

	/** A connection that is TLS from the first byte */
	private static RawFtp implicit(int port) throws IOException {
		SSLSocket tls = (SSLSocket) trustAll.getSocketFactory().createSocket();
		try {
			tls.connect(new InetSocketAddress("127.0.0.1", port), 5000);
			tls.setSoTimeout(10000);
			tls.startHandshake();
			// closing the RawFtp closes this socket
			return new RawFtp(tls);
		} catch (IOException | RuntimeException | AssertionError e) {
			tls.close();
			throw e;
		}
	}

	private static void checkProtected(int port) throws IOException {
		try (RawFtp c = implicit(port)) {
			// requireTls is on: the login is taken because the port is TLS
			c.login();
			String feat = String.join("\n", c.send("FEAT"));
			assertFalse(feat.contains("AUTH"), "FEAT on a TLS port: " + feat);
			assertEquals(200, RawFtp.code(c.send("PBSZ 0")));
			assertEquals(200, RawFtp.code(c.send("PROT P")));
			assertTrue(String.join("\n", c.send("STAT")).contains("Control connection: TLS"));
		}
	}

	private static void checkClear(int port) throws IOException {
		try (RawFtp c = new RawFtp(port)) {
			assertTrue(String.join("\n", c.send("FEAT")).contains("AUTH TLS"), "a clear port offers AUTH TLS");
			assertEquals(530, RawFtp.code(c.send("USER anonymous")), "requireTls refuses a login in the clear");
		}
	}

	@Test
	public void addedTlsPortOfAClearServerIsTls() throws Exception {
		checkProtected(addedTls);
	}

	@Test
	public void reinOnAnAddedTlsPortStaysTls() throws Exception {
		try (RawFtp c = implicit(addedTls)) {
			c.login();
			assertEquals(220, RawFtp.code(c.send("REIN")));
			// still TLS both ways: these go over the same TLS socket
			c.login();
			assertTrue(String.join("\n", c.send("STAT")).contains("Control connection: TLS"));
			assertEquals(534, RawFtp.code(c.send("AUTH TLS")), "already protected");
			assertTrue(String.join("\n", c.send("STAT")).contains("Control connection: TLS"));
		}
	}

	@Test
	public void clearMainPortStaysClear() throws Exception {
		checkClear(clearMain);
	}

	@Test
	public void addedClearPortOfATlsServerIsClear() throws Exception {
		checkClear(addedClear);
	}

	/** Whether a login needs TLS is the port's setting, over the server's; empty is the server's. */
	@Test
	public void requireTlsIsSetPerPort() throws Exception {
		FtpServer s = new FtpServer();
		s.setStoreSharing(Sharing.HOST);
		s.setRequireTls(false);
		s.setFtpRoot(FileSourceFactory.getDefaultFactory().createFileSource(root.getAbsolutePath()));
		s.setServerId("per-port-require");
		s.setPort(0);
		s.addListener("strict", 0, null, false).setRequireTls(true);
		s.start();
		try {
			long t = System.currentTimeMillis();
			while (!s.isRunning() && System.currentTimeMillis() - t < 5000) {
				Thread.sleep(20);
			}
			assertTrue(s.isRunning());
			checkClear(port(s, "strict"));
			try (RawFtp c = new RawFtp(port(s, ParleyListener.MAIN))) {
				c.login();
			}
		} finally {
			s.stop();
		}
	}

	@Test
	public void tlsMainPortStaysTls() throws Exception {
		checkProtected(tlsMain);
	}
}
