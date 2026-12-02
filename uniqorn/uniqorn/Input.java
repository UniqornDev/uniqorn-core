package uniqorn;

import aeonics.data.Data;
import aeonics.util.Functions.Predicate;
import aeonics.util.StringUtils;

public class Input 
{
	public static final Predicate<Data> isNotEmpty = (data) ->
	{
		return data != null && !data.isEmpty();
	};
	
	public static final Predicate<Data> isEmpty = (data) ->
	{
		return data == null || data.isEmpty();
	};
	
	public static final Predicate<Data> isAlphaNumeric = (data) ->
	{
		return data != null && StringUtils.isAlphaNum(data.asString());
	};
	
	public static final Predicate<Data> isBoolean = (data) ->
	{
		return data != null && StringUtils.isBoolean(data.asString());
	};
	
	public static final Predicate<Data> isEmail = (data) ->
	{
		return data != null && StringUtils.isEmailSimple(data.asString());
	};
	
	public static final Predicate<Data> isInteger = (data) ->
	{
		return data != null && StringUtils.isInteger(data.asString());
	};
	
	public static final Predicate<Data> isFloatingPoint = (data) ->
	{
		return data != null && StringUtils.isFloatingPoint(data.asString());
	};
	
	public static final Predicate<Data> isPositive = (data) ->
	{
		return data != null && StringUtils.isFloatingPoint(data.asString()) && !data.asString().startsWith("-");
	};
	
	public static final Predicate<Data> isNegative = (data) ->
	{
		return data != null && StringUtils.isFloatingPoint(data.asString()) && data.asString().startsWith("-");
	};
	
	public static final Predicate<Data> isFile = (data) ->
	{
		return data != null && data.isMap() && data.containsKey("name") && data.containsKey("mime") && data.containsKey("content");
	};
	
	public static final Predicate<Data> hasFileExtension(final String value)
	{
		return (data) -> isFile.test(data) && data.asString("name").endsWith(value);
	}
	
	public static final Predicate<Data> hasMimeType(final String value)
	{
		return (data) -> isFile.test(data) && data.asString("mime").equals(value);
	}
	
	public static final Predicate<Data> minSize(final int value)
	{
		return (data) -> size(data) >= value;
	}
	
	public static final Predicate<Data> maxSize(final int value)
	{
		return (data) -> size(data) <= value;
	}
	
	/**
	 * Returns the size of a value: 0 for null, the content length in bytes of a file (its content holds one char
	 * per byte), otherwise the size {@link Data#size()} gives (the length of a text, the number of elements of a list
	 * or an object)
	 * @param data the value
	 * @return the size
	 */
	private static int size(Data data)
	{
		if( data == null ) return 0;
		// a file: same test as isFile
		if( data.isMap() && data.containsKey("name") && data.containsKey("mime") && data.containsKey("content") )
			return data.asString("content").length();
		return data.size();
	}
}
