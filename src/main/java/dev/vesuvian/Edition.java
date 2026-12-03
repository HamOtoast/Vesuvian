package dev.vesuvian;

public final class Edition {
	public static final boolean DEBUG = Edition.class.getResource("/vesuvian-debug") != null;

	private Edition() {
	}
}
