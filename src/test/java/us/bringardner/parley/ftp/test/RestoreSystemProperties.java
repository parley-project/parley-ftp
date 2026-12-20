package us.bringardner.parley.ftp.test;

import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.extension.AfterAllCallback;
import org.junit.jupiter.api.extension.BeforeAllCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ExtensionContext.Namespace;

/**
 * Gives every test class the Parley system properties it found: what a class sets (key store, protocol, user registry...) is put back
 * when the class ends, so the next class in the same JVM starts from the defaults.
 * <p>
 * It is found by JUnit's extension auto-detection (the services file and junit-platform.properties in the test resources), so a test
 * class doesn't have to ask for it.
 */
public class RestoreSystemProperties implements BeforeAllCallback, AfterAllCallback {

	private static final Namespace NAMESPACE = Namespace.create(RestoreSystemProperties.class);
	private static final String KEY = "before";

	private static boolean isOurs(String name) {
		return name.startsWith("parley.") || name.startsWith("us.bringardner.");
	}

	@Override
	public void beforeAll(ExtensionContext context) {
		Map<String, String> before = new HashMap<>();
		for (String name : System.getProperties().stringPropertyNames()) {
			if (isOurs(name)) {
				before.put(name, System.getProperty(name));
			}
		}
		context.getStore(NAMESPACE).put(KEY, before);
	}

	@Override
	@SuppressWarnings("unchecked")
	public void afterAll(ExtensionContext context) {
		Map<String, String> before = context.getStore(NAMESPACE).remove(KEY, Map.class);
		if (before == null) {
			return;
		}
		for (String name : System.getProperties().stringPropertyNames()) {
			if (isOurs(name) && !before.containsKey(name)) {
				System.clearProperty(name);
			}
		}
		for (Map.Entry<String, String> e : before.entrySet()) {
			System.setProperty(e.getKey(), e.getValue());
		}
	}
}
