package us.bringardner.parley.ftp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import us.bringardner.parley.core.BaseObject;
import us.bringardner.parley.files.FileSourceFactory;

/** A settings file is read by loadSettings only: the start replaces nothing */
public class TestLoadedSettings {

	private static final String CONFIG = "parley.ftp.configFile";

	@AfterEach
	public void clear() {
		System.clearProperty(CONFIG);
		BaseObject.clearSettings();
	}

	@Test
	public void theRootAndVirtualHostsComeFromTheFile(@TempDir Path dir) throws Exception {
		Files.createDirectory(dir.resolve("pub"));
		Files.createDirectory(dir.resolve("other"));
		Path file = dir.resolve("ftp.properties");
		Files.writeString(file, "parley.ftp.dataStore=" + dir.toString().replace('\\', '/') + "\nparley.ftp.root=/pub\nparley.ftp.virtualHosts=a.example=/other\n");
		System.setProperty(CONFIG, file.toString());
		FtpServer server = new FtpServer(0, "roots", false);
		try {
			server.loadSettings();
			BaseObject.clearSettings();
			server.startAndWait(10000);
			assertEquals("pub", server.getFtpRoot().getName());
			assertEquals("other", server.getVirtualHostRoot("a.example").getName());
		} finally {
			server.stop(5000, false);
		}
	}

	@Test
	public void aValueSetAfterLoadingStaysAndASharedNameIsFound(@TempDir Path dir) throws Exception {
		Path file = dir.resolve("ftps.properties");
		Files.writeString(file, "parley.ftp.passiveMinPort=40000\nparley.ftp.passiveMaxPort=40100\n");
		System.setProperty(CONFIG, file.toString());
		FtpServer server = new FtpServer(0, "loaded", false, FtpServer.FTPS_PREFIX,
				FileSourceFactory.getDefaultFactory().createFileSource(dir.toString()), FtpServer.FTP_PREFIX);
		try {
			server.loadSettings();
			assertEquals(40000, server.getPassiveMinPort());
			assertEquals(40100, server.getPassiveMaxPort());
			server.setBufferSize(1234);
			server.startAndWait(10000);
			assertEquals(1234, server.getBufferSize());
		} finally {
			server.stop(5000, false);
		}
	}
}
