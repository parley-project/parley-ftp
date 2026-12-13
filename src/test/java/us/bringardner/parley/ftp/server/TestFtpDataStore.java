package us.bringardner.parley.ftp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.files.FileSource;
import us.bringardner.parley.ftp.test.TestFtpBaseTestClass;
import us.bringardner.parley.net.lock.Sharing;

/**
 * An FTP server's root is a path inside its DataStore, and how its store is shared comes from the
 * framework. No socket is opened: only prepareToStart runs, and every server is stopped.
 */
public class TestFtpDataStore {

	private static final String[] KEYS = { "parley.ftp.dataStore", "parley.ftp.root", "parley.ftp.virtualHosts",
			"parley.ftps.root", "parley.ftp.sharedStore", "parley.ftp.serverId", "parley.ftps.keyStoreName",
			"parley.ftps.keyStorePassword", "parley.ftps.keyStoreType" };

	@TempDir
	Path tempDir;

	@AfterEach
	public void clearProperties() {
		for(String k : KEYS) {
			System.clearProperty(k);
		}
	}

	private static class Prepared extends FtpServer {
		Prepared(boolean secure) {
			super(0, "tfd", secure);
		}

		Throwable prepare() {
			return prepareToStart();
		}
	}

	@Test
	public void testRootIsAPathInsideTheDataStore() throws IOException {
		System.setProperty("parley.ftp.dataStore", tempDir.toString());
		System.setProperty("parley.ftp.root", "/pub/ftp");
		Prepared s = new Prepared(false);
		try {
			assertNull(s.prepare());
			assertEquals(tempDir.resolve("pub/ftp").toString(), s.getFtpRoot().getAbsolutePath());
			assertTrue(Files.isDirectory(tempDir.resolve("pub/ftp")));
		} finally {
			s.stop();
		}
	}

	@Test
	public void testWithNoRootTheDataStoreIsTheRoot() throws IOException {
		System.setProperty("parley.ftp.dataStore", tempDir.toString());
		Prepared s = new Prepared(false);
		try {
			assertNull(s.prepare());
			assertEquals(tempDir.toString(), s.getFtpRoot().getAbsolutePath());
		} finally {
			s.stop();
		}
	}

	@Test
	public void testARootGivenByCodeIsNotReplaced() throws IOException {
		System.setProperty("parley.ftp.dataStore", tempDir.toString());
		System.setProperty("parley.ftp.root", "other");
		FileSource mine = FileSource.of(tempDir.resolve("mine").toString());
		Prepared s = new Prepared(false);
		try {
			s.setFtpRoot(mine);
			assertNull(s.prepare());
			assertSame(mine, s.getFtpRoot());
		} finally {
			s.stop();
		}
	}

	@Test
	public void testVirtualHostsAreInsideTheDataStoreToo() throws IOException {
		System.setProperty("parley.ftp.dataStore", tempDir.toString());
		System.setProperty("parley.ftp.root", "main");
		System.setProperty("parley.ftp.virtualHosts", "a.example.com=/hosts/a");
		Prepared s = new Prepared(false);
		try {
			assertNull(s.prepare());
			assertEquals(tempDir.resolve("hosts/a").toString(), s.getVirtualHostRoot("a.example.com").getAbsolutePath());
		} finally {
			s.stop();
		}
	}

	@Test
	public void testARootThatIsAFileStopsTheStart() throws IOException {
		Files.writeString(tempDir.resolve("afile"), "x");
		System.setProperty("parley.ftp.dataStore", tempDir.toString());
		System.setProperty("parley.ftp.root", "afile");
		Prepared s = new Prepared(false);
		try {
			Throwable problem = s.prepare();
			assertNotNull(problem);
			assertTrue(problem.getMessage().contains("parley.ftp.root"), problem.getMessage());
		} finally {
			s.stop();
		}
	}

	@Test
	public void testAnFtpsServerReadsTheFtpServersRootAndDataStore() throws IOException {
		System.setProperty("parley.ftp.dataStore", tempDir.toString());
		System.setProperty("parley.ftp.root", "shared");
		// a secure server won't start without a key store; this test is about the root and data store, so any usable one will do
		File keystore = tempDir.resolve("test.p12").toFile();
		TestFtpBaseTestClass.makeTestKeystore(keystore);
		System.setProperty("parley.ftps.keyStoreName", keystore.getPath());
		System.setProperty("parley.ftps.keyStorePassword", TestFtpBaseTestClass.TEST_KEYSTORE_PASSWORD);
		System.setProperty("parley.ftps.keyStoreType", "PKCS12");
		Prepared s = new Prepared(true);
		try {
			assertNull(s.prepare());
			assertEquals(tempDir.resolve("shared").toString(), s.getFtpRoot().getAbsolutePath());
		} finally {
			s.stop();
		}
	}

	@Test
	public void testSharingIsToldTheFrameworkWay() throws IOException {
		System.setProperty("parley.ftp.dataStore", tempDir.toString());
		System.setProperty("parley.ftp.sharedStore", "host");
		System.setProperty("parley.ftp.serverId", "ftp-one");
		Prepared s = new Prepared(false);
		try {
			assertEquals(Sharing.HOST, s.getStoreSharing());
			assertEquals("ftp-one", s.getServerId());
			assertNull(s.prepare());
		} finally {
			s.stop();
		}
	}

	@Test
	public void testNoMoreFileSourceSetting() {
		assertTrue(java.util.Arrays.stream(FtpServer.class.getFields()).noneMatch(f -> f.getName().equals("PROPERTY_FILE_SOURCE")));
	}
}
