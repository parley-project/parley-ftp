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
import us.bringardner.parley.net.server.Server;

/**
 * Whether a session started with TLS comes from the port the client used, not from the server's own
 * secure setting: a clear server with a TLS port added, and a TLS server with a clear port added.
 */
public class TestTlsPerPort {

	private static final int CLEAR_MAIN = 8081;
	private static final int ADDED_TLS = 8082;
	private static final int TLS_MAIN = 8083;
	private static final int ADDED_CLEAR = 8084;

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

		clearServer = startServer(CLEAR_MAIN, false, "tls", ADDED_TLS, true);
		tlsServer = startServer(TLS_MAIN, true, "clear", ADDED_CLEAR, false);

		trustAll = SSLContext.getInstance("TLS");
		trustAll.init(null, new TrustManager[] { new TestFtpBaseTestClass.TrustAll() }, null);
	}

	private static FtpServer startServer(int port, boolean secure, String name, int added, boolean addedSecure) throws Exception {
		FtpServer s = new FtpServer();
		s.setStoreSharing(Sharing.HOST);
		s.setSecure(secure);
		s.setRequireTls(true);
		s.setFtpRoot(FileSourceFactory.getDefaultFactory().createFileSource(root.getAbsolutePath()));
		s.setPort(port);
		s.addListener(name, added, null, addedSecure);
		s.start();
		long t = System.currentTimeMillis();
		while (!s.isRunning() && System.currentTimeMillis() - t < 5000) {
			Thread.sleep(20);
		}
		assertTrue(s.isRunning());
		return s;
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
		checkProtected(ADDED_TLS);
	}

	@Test
	public void reinOnAnAddedTlsPortStaysTls() throws Exception {
		try (RawFtp c = implicit(ADDED_TLS)) {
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
		checkClear(CLEAR_MAIN);
	}

	@Test
	public void addedClearPortOfATlsServerIsClear() throws Exception {
		checkClear(ADDED_CLEAR);
	}

	@Test
	public void tlsMainPortStaysTls() throws Exception {
		checkProtected(TLS_MAIN);
	}
}
