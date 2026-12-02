package us.bringardner.parley.ftp.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** How many unfinished uploads the server remembers is a setting (maxUnfinishedUploads). */
public class TestMaxUnfinishedUploads {

	@Test
	public void startsAtTheDefault() {
		assertEquals(FtpServer.DEFAULT_MAX_UNFINISHED_UPLOADS, new FtpServer().getMaxUnfinishedUploads());
	}

	@Test
	public void theOldestAreForgottenFirst() {
		FtpServer s = new FtpServer();
		s.setMaxUnfinishedUploads(2);
		s.markUnfinished("/a", 10);
		s.markUnfinished("/b", 20);
		s.markUnfinished("/c", 30);
		assertFalse(s.isUnfinished("/a", 10));
		assertTrue(s.isUnfinished("/b", 20));
		assertTrue(s.isUnfinished("/c", 30));
	}

	@Test
	public void loweringItForgetsTheOldestNow() {
		FtpServer s = new FtpServer();
		s.markUnfinished("/a", 10);
		s.markUnfinished("/b", 20);
		s.markUnfinished("/c", 30);
		s.setMaxUnfinishedUploads(1);
		assertFalse(s.isUnfinished("/a", 10));
		assertFalse(s.isUnfinished("/b", 20));
		assertTrue(s.isUnfinished("/c", 30));
	}

	@Test
	public void zeroRemembersNone() {
		FtpServer s = new FtpServer();
		s.setMaxUnfinishedUploads(0);
		s.markUnfinished("/a", 10);
		assertFalse(s.isUnfinished("/a", 10));
	}

	@Test
	public void negativeIsRefused() {
		assertThrows(IllegalArgumentException.class, () -> new FtpServer().setMaxUnfinishedUploads(-1));
	}

	@Test
	public void canBeSetThroughItsDescriptorSettings() {
		FtpServer s = new FtpServer();
		Map<String, String> values = new HashMap<>();
		values.put("parley.ftp.maxUnfinishedUploads", "5");
		s.applySettings(values);
		assertEquals(5, s.getMaxUnfinishedUploads());
	}

	@Test
	public void isReadFromItsProperty() {
		String key = "parley.ftp." + FtpServer.PROPERTY_MAX_UNFINISHED_UPLOADS;
		String before = System.getProperty(key);
		System.setProperty(key, "7");
		try {
			assertEquals(7, new FtpServer().getMaxUnfinishedUploads());
		} finally {
			if( before == null ) {
				System.clearProperty(key);
			} else {
				System.setProperty(key, before);
			}
		}
	}
}
