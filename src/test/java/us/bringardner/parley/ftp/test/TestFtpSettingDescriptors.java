package us.bringardner.parley.ftp.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import us.bringardner.parley.core.setting.SettingDescriptor;
import us.bringardner.parley.core.setting.SettingProblem;
import us.bringardner.parley.ftp.server.FtpServer;
import us.bringardner.parley.ftp.server.FtpServer.SymlinkPolicy;
import us.bringardner.parley.ftp.server.FtpServer.UploadMode;
import us.bringardner.parley.net.server.KnownSettings;

/** An FTP server describes its own settings, as well as those of Server and its base classes. */
public class TestFtpSettingDescriptors {

	private static final String PREFIX = "parley.ftp";

	private static Set<String> keys(FtpServer server) {
		Set<String> ret = new HashSet<>();
		for(SettingDescriptor d : server.getSettingDescriptors()) {
			assertTrue(ret.add(d.getKey()), "listed twice: " + d.getKey());
		}
		return ret;
	}

	@Test
	public void listsItsOwnSettingsAndTheBaseClasses() {
		Set<String> keys = keys(new FtpServer());
		for(String key : new String[] { "port", "maxIdleTime", "virtualThreads", "passiveMinPort", "passiveMaxPort",
				"externalAddress", "dataTimeout", "symlinkPolicy", "allowedLinkTargets", "allowForeignDataAddress",
				"uploadMode", "storeAtOffset", "bufferSize", "connectTimeout", "passivePort", "maxUnfinishedUploads" }) {
			assertTrue(keys.contains(key), key);
		}
	}

	@Test
	public void theDefaultsAreWhatTheServerStartsWith() {
		FtpServer s = new FtpServer();
		for(SettingDescriptor d : s.getSettingDescriptors()) {
			if( d.getKey().equals("port") || d.getKey().equals("passivePort") ) {
				continue;
			}
			String expected = d.getDefaultValue() == null ? "" : d.getDefaultValue();
			String now = d.currentValue() == null ? "" : d.currentValue();
			assertEquals(expected.toLowerCase(), now.toLowerCase(), d.getKey());
		}
	}

	@Test
	public void everyDescribedSettingIsInTheSettingsList() throws Exception {
		KnownSettings known = KnownSettings.load().addPrefix(PREFIX);
		List<String> missing = new ArrayList<>();
		for(SettingDescriptor d : new FtpServer().getSettingDescriptors()) {
			if( !known.isKnown(PREFIX + "." + d.getKey()) ) {
				missing.add(d.getKey());
			}
		}
		assertEquals(new ArrayList<String>(), missing);
	}

	@Test
	public void configuresItselfFromValues() {
		FtpServer s = new FtpServer();
		Map<String, String> values = new HashMap<>();
		values.put(PREFIX + ".passiveMinPort", "20000");
		values.put(PREFIX + ".passiveMaxPort", "20100");
		values.put(PREFIX + ".externalAddress", "203.0.113.7");
		values.put(PREFIX + ".dataTimeout", "5m");
		values.put(PREFIX + ".symlinkPolicy", "allowed_targets");
		values.put(PREFIX + ".allowedLinkTargets", "/srv/a, /srv/b");
		values.put(PREFIX + ".allowForeignDataAddress", "true");
		values.put(PREFIX + ".uploadMode", "in_place");
		values.put(PREFIX + ".storeAtOffset", "true");
		values.put(PREFIX + ".bufferSize", "4096");
		values.put(PREFIX + ".connectTimeout", "20s");
		s.applySettings(values);
		assertEquals(20000, s.getPassiveMinPort());
		assertEquals(20100, s.getPassiveMaxPort());
		assertEquals("203.0.113.7", s.getExternalAddress());
		assertEquals(5 * 60 * 1000, s.getDataTimeout());
		assertEquals(SymlinkPolicy.ALLOWED_TARGETS, s.getSymlinkPolicy());
		assertEquals(java.util.Arrays.asList("/srv/a", "/srv/b"), s.getAllowedLinkTargets());
		assertTrue(s.isAllowForeignDataAddress());
		assertEquals(UploadMode.IN_PLACE, s.getUploadMode());
		assertTrue(s.isStoreAtOffset());
		assertEquals(4096, s.getBufferSize());
		assertEquals(20000, s.getConnectTimeout());
	}

	@Test
	public void thePassiveRangeFollowsWhicheverValueComesFirst() {
		// the first moves the range above the old top, the second below the old bottom
		FtpServer s = new FtpServer();
		s.setPassivePortRange(1000, 2000);
		Map<String, String> values = new HashMap<>();
		values.put(PREFIX + ".passiveMaxPort", "40100");
		values.put(PREFIX + ".passiveMinPort", "40000");
		s.applySettings(values);
		assertEquals(40000, s.getPassiveMinPort());
		assertEquals(40100, s.getPassiveMaxPort());
	}

	@Test
	public void validateNamesWhatCantBeUsed() {
		Map<String, String> values = new HashMap<>();
		values.put(PREFIX + ".symlinkPolicy", "sometimes");
		values.put(PREFIX + ".bufferSize", "0");
		values.put(PREFIX + ".passiveMinPort", "30000");
		values.put(PREFIX + ".passiveMaxPort", "20000");
		Set<String> keys = new HashSet<>();
		for(SettingProblem p : new FtpServer().validateSettings(values)) {
			keys.add(p.getKey());
		}
		assertEquals(new HashSet<>(java.util.Arrays.asList(PREFIX + ".symlinkPolicy", PREFIX + ".bufferSize",
				PREFIX + ".passiveMaxPort")), keys);
	}

	@Test
	public void aBadValueChangesNothing() {
		FtpServer s = new FtpServer();
		Map<String, String> values = new HashMap<>();
		values.put(PREFIX + ".bufferSize", "4096");
		values.put(PREFIX + ".uploadMode", "never");
		try {
			s.applySettings(values);
		} catch (IllegalArgumentException expected) {
			assertEquals(FtpServer.DEFAULT_BUFFER_SIZE, s.getBufferSize());
			assertEquals(UploadMode.ATOMIC, s.getUploadMode());
			return;
		}
		assertFalse(true, "a bad value was accepted");
	}

	@Test
	public void theExternalAddressGoesBackToTheSettingWhenEmpty() {
		FtpServer s = new FtpServer();
		assertNull(s.getExternalAddress());
		s.setExternalAddress(" 198.51.100.1 ");
		assertEquals("198.51.100.1", s.getExternalAddress());
		s.setExternalAddress("");
		assertNull(s.getExternalAddress());
	}

	@Test
	public void dataConnectionsLingerAsTheServersCoreSettingsSay() {
		FtpServer s = new FtpServer();
		us.bringardner.parley.ftp.server.FtpRequestProcessor p = new us.bringardner.parley.ftp.server.FtpRequestProcessor();
		p.setServer(s);
		assertEquals(-1, p.getLinger(), "off by default");
		s.setSoLinger(true);
		s.setLingerTime(5);
		assertEquals(5, p.getLinger());
		p.setLinger(2);
		assertEquals(2, p.getLinger(), "a session's own wins");
	}
}
