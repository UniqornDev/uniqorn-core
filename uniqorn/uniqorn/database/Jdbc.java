package uniqorn.database;

import aeonics.http.HttpResponse;
import aeonics.util.Functions.Predicate;
import aeonics.util.StringUtils;

/**
 * Validation rules for the values that compose a JDBC url.
 * <p>Each value is checked strictly against its own syntax instead of being escaped: a value that
 * is not a plain host, port, database name or file path is refused, so that it can never add or
 * change a parameter of the url.</p>
 */
final class Jdbc
{
	private Jdbc() { /* no instances */ }
	
	private static final String LETTERS_DIGITS = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789";
	
	/**
	 * A host as the http layer checks it ({@link HttpResponse#isHost(String)}): a host name, an IPv4 address or an
	 * IPv6 address between brackets, without a port (the port is a parameter of its own).
	 */
	static final Predicate<String> HOST = (String value) ->
	{
		if( !HttpResponse.isHost(value) ) return false;
		return value.startsWith("[") ? value.endsWith("]") : value.indexOf(':') < 0;
	};
	
	/**
	 * A TCP port number from 1 to 65535.
	 */
	static final Predicate<String> PORT = (String value) ->
	{
		if( value == null || value.isEmpty() || value.length() > 5 || !StringUtils.isDigit(value) ) return false;
		int port = Integer.parseInt(value);
		return port >= 1 && port <= 65535;
	};
	
	/**
	 * A database name: letters, digits, '_', '-' and '$'.
	 */
	static final Predicate<String> DATABASE = (String value) ->
		value != null && !value.isEmpty() && StringUtils.isComposedOf(value, LETTERS_DIGITS + "_-$");
	
	/**
	 * A file path, absolute or relative: not empty, no '?' (which starts the url parameters) and
	 * no control character.
	 */
	static final Predicate<String> PATH = (String value) ->
	{
		if( value == null || value.isEmpty() ) return false;
		for( int i = 0; i < value.length(); i++ )
			if( value.charAt(i) == '?' || Character.isISOControl(value.charAt(i)) ) return false;
		return true;
	};
}
