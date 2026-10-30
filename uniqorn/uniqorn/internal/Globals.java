package uniqorn.internal;

/**
 * Shared constants for the Uniqorn platform.
 */
public class Globals
{
	public static final String ROLE_MANAGER = "22200000-2100000000000000";
	public static final String ROLE_CONTRIBUTOR = "22200000-2200000000000000";
	public static final String ROLE_CONSUMER = "22200000-2300000000000000";

	public static final String MONITOR_CATEGORY = "uniqorn";
	public static final String MONITOR_TYPE_ENDPOINT = "endpoint";
	public static final String MONITOR_TYPE_USER = "user";
	public static final String MONITOR_TYPE_CUSTOM = "custom";
	public static final String MONITOR_TYPE_ASSET = "asset";
	/**
	 * Single key under which every unresolved request is counted, so probed paths cannot grow the metrics without bound
	 */
	public static final String MONITOR_NOT_FOUND = "<not found>";
}
