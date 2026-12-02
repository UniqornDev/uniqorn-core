package uniqorn.storage;

import aeonics.data.Data;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import aeonics.entity.Storage;
import aeonics.template.Parameter;
import aeonics.template.Template;
import aeonics.util.Http;
import aeonics.util.StringUtils;

public class AWS extends Storage
{
	/**
	 * AWS S3 (v4) protocol combines REST-like semantics with XML-based responses.
	 * It relies on canonical request signing, which imposes strict ordering and encoding rules
	 * that deviate from conventional HTTP behavior.
	 *
	 * This implementation uses minimal manual request construction and XML parsing
	 * to avoid the complexity and overhead of full AWS SDKs.
	 *
	 * Security considerations:
	 * - Assumes AWS is a trusted endpoint; returned XML is considered well-formed and benign.
	 * - Object keys (paths) are normalized as every storage path is ({@link Storage#normalize(String)}): dot segments
	 *   are resolved, backslashes are separators, and a character that is not printable text is refused. A trailing '/' names
	 *   a folder prefix and is kept. Markup-like keys stay valid and must be handled with care when rendered.
	 */
	public static class Type extends Storage.Type
	{
		/**
		 * Returns the object key of a storage path: normalized, with the trailing '/' of a folder prefix kept
		 * @param path the storage path
		 * @return the object key
		 * @throws IllegalArgumentException if the path holds a character that is not printable text
		 */
		private static String key(String path)
		{
			boolean folder = path.endsWith("/") || path.endsWith("\\");
			String key = Storage.normalize(path);
			return folder && !key.isEmpty() ? key + "/" : key;
		}
		
		private static String escapeXml(String s)
		{
			return s.replace("&", "&amp;")
				.replace("<", "&lt;")
				.replace(">", "&gt;")
				.replace("\"", "&quot;")
				.replace("'", "&apos;");
		}
		
		/**
		 * Decodes the XML entities of a text exactly once: the five predefined entities and the numeric
		 * character references, decimal ({@code &#13;}) and hexadecimal ({@code &#x0D;}). Anything else is kept as is.
		 */
		private static String unescapeXml(String s)
		{
			StringBuilder decoded = new StringBuilder(s.length());
			int i = 0;
			while( i < s.length() )
			{
				// an entity name is short: the ';' is looked for within a few characters only
				int end = s.charAt(i) == '&' ? s.indexOf(';', i) : -1;
				String value = end > i && end - i <= 12 ? entity(s.substring(i + 1, end)) : null;
				if( value == null )
				{
					decoded.append(s.charAt(i));
					i++;
				}
				else
				{
					decoded.append(value);
					i = end + 1;
				}
			}
			return decoded.toString();
		}
		
		/**
		 * Returns the text of an XML entity given by its name (without {@code &} and {@code ;})
		 * @param name the entity name
		 * @return the text, or null if the name is not a predefined entity nor a valid character reference
		 */
		private static String entity(String name)
		{
			switch( name )
			{
				case "amp": return "&";
				case "lt": return "<";
				case "gt": return ">";
				case "quot": return "\"";
				case "apos": return "'";
			}
			
			boolean hex = name.startsWith("#x");
			String digits = hex ? name.substring(2) : name.startsWith("#") ? name.substring(1) : "";
			if( digits.isEmpty() ) return null;
			
			// ASCII digits only, the value computed with a bound so that it never overflows
			long codePoint = 0;
			for( char c : digits.toCharArray() )
			{
				int digit = c >= '0' && c <= '9' ? c - '0'
					: hex && c >= 'a' && c <= 'f' ? c - 'a' + 10
					: hex && c >= 'A' && c <= 'F' ? c - 'A' + 10
					: -1;
				if( digit < 0 ) return null;
				codePoint = codePoint * (hex ? 16 : 10) + digit;
				if( codePoint > Character.MAX_CODE_POINT ) return null;
			}
			return new String(Character.toChars((int) codePoint));
		}
		
		private static List<String> parseKeys(String xml)
		{
			List<String> keys = new ArrayList<>();
			int index = 0;
			while ((index = xml.indexOf("<Key>", index)) != -1)
			{
				int start = index + 5;
				int end = xml.indexOf("</Key>", start);
				if (end == -1) break;
				String escaped = xml.substring(start, end);
				keys.add(unescapeXml(escaped));
				index = end + 6;
			}
			return keys;
		}
		
		/**
		 * Returns the keys a multi-object delete failed to delete: the key of each {@code <Error>} element
		 * @param xml the delete answer
		 * @return the keys, decoded
		 */
		private static List<String> parseErrorKeys(String xml)
		{
			List<String> result = new ArrayList<>();
			int index = 0;
			while ((index = xml.indexOf("<Error>", index)) != -1)
			{
				int close = xml.indexOf("</Error>", index);
				if (close == -1) break;
				int start = xml.indexOf("<Key>", index);
				int end = start == -1 ? -1 : xml.indexOf("</Key>", start);
				if (start != -1 && end != -1 && end < close)
					result.add(unescapeXml(xml.substring(start + 5, end))); // 5 = length of "<Key>"
				index = close + 8; // move past "</Error>"
			}
			return result;
		}
		
		private static List<String> parseCommonPrefixes(String xml)
		{
			List<String> result = new ArrayList<>();
			int index = 0;
			while ((index = xml.indexOf("<CommonPrefixes>", index)) != -1)
			{
				int close = xml.indexOf("</CommonPrefixes>", index);
				int start = xml.indexOf("<Prefix>", index);
				if (close == -1) break;
				index = close + 17; // move past "</CommonPrefixes>"
				if (start == -1 || start > close) continue;
				int end = xml.indexOf("</Prefix>", start);
				if (end == -1 || end > close) continue;
				result.add(unescapeXml(xml.substring(start + 8, end))); // 8 = length of "<Prefix>"
			}
			return result;
		}
		
		private static String buildQueryString(Data query)
		{
			List<String[]> pairs = new ArrayList<>();
			for (Map.Entry<String, Data> e : query.entrySet())
			{
				String value = e.getValue().asString();
				pairs.add(new String[] { urlEncode(e.getKey()), value == null ? "" : urlEncode(value) });
			}
			// sorted by encoded name, then value: the encoded text is ASCII so the String order is the code point order
			pairs.sort((a, b) -> a[0].equals(b[0]) ? a[1].compareTo(b[1]) : a[0].compareTo(b[0]));
			
			List<String> joined = new ArrayList<>();
			for (String[] pair : pairs)
				joined.add(pair[0] + "=" + pair[1]);
			return String.join("&", joined);
		}
		
		private static String extractContinuationToken(String xml)
		{
			int startTag = xml.indexOf("<NextContinuationToken>");
			if (startTag == -1) return null;
			int start = startTag + "<NextContinuationToken>".length();
			int end = xml.indexOf("</NextContinuationToken>", start);
			if (end == -1) return null;
			return unescapeXml(xml.substring(start, end));
		}
		
		private static String getAmzDate()
		{
			ZonedDateTime now = ZonedDateTime.now(ZoneOffset.UTC);
			DateTimeFormatter amzFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");
			return now.format(amzFormatter);
		}
		
		/**
		 * SigV4 UriEncode: the unreserved characters are kept, every other one is encoded as the UTF-8 bytes
		 * of its code point, each byte as %XY in uppercase hex
		 */
		private static String urlEncode(String value)
		{
			StringBuilder encoded = new StringBuilder();
			for (byte b : value.getBytes(StandardCharsets.UTF_8))
			{
				int c = b & 0xFF;
				if ((c >= 'A' && c <= 'Z') ||
					(c >= 'a' && c <= 'z') ||
					(c >= '0' && c <= '9') ||
					c == '-' || c == '_' || c == '.' || c == '~')
				{
					encoded.append((char) c);
				}
				else
				{
					encoded.append('%');
					encoded.append(Character.toUpperCase(Character.forDigit(c >>> 4, 16)));
					encoded.append(Character.toUpperCase(Character.forDigit(c & 0x0F, 16)));
				}
			}
			return encoded.toString();
		}
		
		private static String encodePath(String path)
		{
			// AWS requires each path segment to be URI-encoded individually, every slash kept (empty segments included)
			String[] segments = path.split("/", -1);
			StringBuilder encoded = new StringBuilder();
			for (int i = 0; i < segments.length; i++)
			{
				if (i > 0) encoded.append("/");
				encoded.append(urlEncode(segments[i]));
			}
			return encoded.toString();
		}
		
		private static String canonicalHeadersString(Data headers, String signedHeaders)
		{
			String[] keys = signedHeaders.split(";");
			Arrays.sort(keys);

			StringBuilder sb = new StringBuilder();
			for( String key : keys )
			{
				String value = headers.get(key).asString().trim().replaceAll("\\s+", " ");
				sb.append(key.toLowerCase()).append(":").append(value).append("\n");
			}
			return sb.toString();
		}
		
		private static String hash(String input)
		{
			return hash(input.getBytes(StandardCharsets.UTF_8));
		}
		
		private static String hash(byte[] input)
		{
			try
			{
				MessageDigest digest = MessageDigest.getInstance("SHA-256");
				byte[] hashed = digest.digest(input);
				return StringUtils.toHexLower(hashed);
			}
			catch (Exception e)
			{
				throw new RuntimeException("Unable to compute SHA-256 hash", e);
			}
		}

		private static byte[] getSignatureKey(String key, String dateStamp, String regionName, String serviceName)
		{
			byte[] kSecret = ("AWS4" + key).getBytes(StandardCharsets.UTF_8);
			byte[] kDate = hmac(kSecret, dateStamp);
			byte[] kRegion = hmac(kDate, regionName);
			byte[] kService = hmac(kRegion, serviceName);
			return hmac(kService, "aws4_request");
		}

		private static byte[] hmac(byte[] key, String data)
		{
			try
			{
				Mac mac = Mac.getInstance("HmacSHA256");
				mac.init(new SecretKeySpec(key, "HmacSHA256"));
				return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
			} catch (Exception e)
			{
				throw new RuntimeException("HMAC error", e);
			}
		}

		private String host()
		{
			return valueOf("bucket").asString() + ".s3." + valueOf("region").asString() + ".amazonaws.com";
		}
		
		private Data signedHeaders(String method, String canonicalUri, String canonicalQueryString, String payloadHash)
		{
			String service = "s3";
			String host = host();
			// the clock is read once: the scope date is the date of x-amz-date
			String amzDate = getAmzDate();
			String dateStamp = amzDate.substring(0, 8);

			Data headers = Data.map()
				.put("host", host)
				.put("x-amz-content-sha256", payloadHash)
				.put("x-amz-date", amzDate);
			
			String signedHeaders = "host;x-amz-content-sha256;x-amz-date";
			String canonicalHeaders = canonicalHeadersString(headers, signedHeaders);
			String canonicalRequest = method + "\n" +
									canonicalUri + "\n" +
									canonicalQueryString + "\n" +
									canonicalHeaders + "\n" +
									signedHeaders + "\n" +
									payloadHash;

			String credentialScope = dateStamp + "/" + valueOf("region").asString() + "/" + service + "/aws4_request";
			String stringToSign = "AWS4-HMAC-SHA256\n" +
								amzDate + "\n" +
								credentialScope + "\n" +
								hash(canonicalRequest);

			byte[] signingKey = getSignatureKey(valueOf("secret").asString(), dateStamp, valueOf("region").asString(), service);
			String signature = StringUtils.toHexLower(hmac(signingKey, stringToSign));

			String authorization = "AWS4-HMAC-SHA256 Credential=" + valueOf("key").asString() + "/" + credentialScope +
								", SignedHeaders=" + signedHeaders +
								", Signature=" + signature;
			headers.put("Authorization", authorization);
			
			return headers;
		}
		
		/**
		 * Signs and sends a request: the URI and the query sent are the ones signed
		 * @param method the http method
		 * @param uri the canonical URI, already encoded
		 * @param query the canonical query string, already encoded and sorted
		 * @param body the request body, or null for none (the payload is then unsigned)
		 * @param extra additional unsigned headers, or null
		 * @param timeout the read timeout in milliseconds
		 * @return the response
		 */
		private Data request(String method, String uri, String query, byte[] body, Data extra, int timeout)
		{
			Data headers = signedHeaders(method, uri, query, body == null ? "UNSIGNED-PAYLOAD" : hash(body));
			if( extra != null )
				for( Map.Entry<String, Data> h : extra.entrySet() )
					headers.put(h.getKey(), h.getValue());
			
			String url = "https://" + host() + uri;
			if( body == null )
				return Http.get(url, Data.of(query), headers, method, timeout);
			
			if( !query.isEmpty() ) url += "?" + query;
			return Http.post(url, Data.of(new String(body, StandardCharsets.ISO_8859_1)), headers, method, timeout);
		}
		
		@Override
		public void put(String path, byte[] content)
		{
			if( path == null ) return;
			path = key(path);
			if( path.isEmpty() || path.endsWith("/") ) throw new IllegalArgumentException("Invalid path");
			if( content == null ) content = new byte[0];
			
			request("PUT", "/" + encodePath(path), "", content, Data.map().put("Content-Type", "application/octet-stream"), 20000);
		}

		@Override
		public byte[] get(String path)
		{
			if( path == null ) return null;
			path = key(path);
			// only a final entry is read, never a folder prefix
			if( path.isEmpty() || path.endsWith("/") ) return null;
			
			try
			{
				// S3 is asked to serve the object as raw bytes, so that the client never decodes it whatever its stored type
				String query = buildQueryString(Data.map().put("response-content-type", "application/octet-stream"));
				Data response = request("GET", "/" + encodePath(path), query, null, null, 10000);
				return response.asString().getBytes(StandardCharsets.ISO_8859_1);
			}
			catch(Http.Error he)
			{
				// S3 is ambiguous about 404 vs 403 so treat both as not found
				if( he.code == 404 || he.code == 403) return null;
				else throw he;
			}
		}

		@Override
		public boolean containsEntry(String path)
		{
			if( path == null ) return false;
			path = key(path);
			if( path.isEmpty() || path.endsWith("/") ) return false;
				
			try
			{
				request("HEAD", "/" + encodePath(path), "", null, null, 5000);
				return true;
			}
			catch(Http.Error he)
			{
				// S3 is ambiguous about 404 vs 403 so treat both as not found
				if( he.code == 404 || he.code == 403) return false;
				else throw he;
			}
		}

		@Override
		public boolean containsPath(String path)
		{
			if( path == null ) return false;
			path = key(path);
			if( path.isBlank() ) return true;
			
			String prefix = path.endsWith("/") ? path : path + "/";
			String queryString = buildQueryString(Data.map().put("list-type", "2").put("prefix", prefix).put("max-keys", "1"));
			
			try
			{
				String xml = request("GET", "/", queryString, null, null, 5000).asString();
				// keys are compared decoded: a key holding '&' or '<' is escaped in the listing
				return parseKeys(xml).stream().anyMatch(k -> k.startsWith(prefix));
			}
			catch(Http.Error he)
			{
				// S3 is ambiguous about 404 vs 403 so treat both as not found
				if( he.code == 404 || he.code == 403) return false;
				else throw he;
			}
		}

		@Override
		public void remove(String path)
		{
			if( path == null ) return;
			path = key(path);
			
			// one object, or else a folder prefix, the root included: never a request on the bucket itself
			if( !path.isEmpty() && !path.endsWith("/") )
			{
				request("DELETE", "/" + encodePath(path), "", null, null, 5000);
				return;
			}
			
			// every batch is attempted: a key that cannot be deleted does not stop the others, the failure is
			// reported once all were tried and a new remove retries what is left
			List<String> failed = new ArrayList<>(); // the first few keys, enough to name them
			int failures = 0;
			String continuationToken = null;

			do {
				// Build query
				Data query = Data.map()
					.put("list-type", "2")
					.put("prefix", path);
				if (continuationToken != null)
					query.put("continuation-token", continuationToken);

				String xml = request("GET", "/", buildQueryString(query), null, null, 10000).asString();

				List<String> keys = parseKeys(xml);
				if (keys.isEmpty()) break;

				for( String key : deleteBatch(keys) )
				{
					if( failed.size() < 5 ) failed.add(key);
					failures++;
				}

				continuationToken = extractContinuationToken(xml);
			} while (continuationToken != null);
			
			if( failures > 0 )
				throw new IllegalStateException("Could not delete " + failures + " object(s), among which: " + String.join(", ", failed));
		}
		
		/**
		 * Deletes objects in one request
		 * @param keys the object keys
		 * @return the keys S3 failed to delete
		 */
		private List<String> deleteBatch(List<String> keys)
		{
			StringBuilder xml = new StringBuilder();
			xml.append("<Delete><Quiet>true</Quiet>");
			boolean any = false;
			for (String key : keys)
			{
				if( key != null && !key.isBlank() )
				{
					xml.append("<Object><Key>").append(escapeXml(key)).append("</Key></Object>");
					any = true;
				}
			}
			xml.append("</Delete>");
			// S3 refuses a delete request that names no object
			if( !any ) return Collections.emptyList();

			byte[] body = xml.toString().getBytes(StandardCharsets.UTF_8);
			String md5;
			try { md5 = Base64.getEncoder().encodeToString(MessageDigest.getInstance("MD5").digest(body)); }
			catch (Exception e) { throw new RuntimeException("Unable to compute MD5 hash", e); }
			
			// the delete subresource is the query "delete=" on the bucket root, and S3 requires the body MD5
			// in quiet mode the answer lists only the keys that were not deleted
			Data response = request("POST", "/", "delete=", body, Data.map()
				.put("Content-Type", "application/xml")
				.put("Content-MD5", md5), 10000);
			return parseErrorKeys(response.asString());
		}

		@Override
		public Collection<String> list(String path)
		{
			if( path == null ) return Collections.emptyList();
			path = key(path);
			
			List<String> results = new ArrayList<>();

			if( containsEntry(path) )
			{
				results.add(path);
				return results;
			}
			
			String prefix = path.isBlank() || path.endsWith("/") ? path : path + "/";
			String continuationToken = null;
			
			do {
				Data query = Data.map()
					.put("list-type", "2")
					.put("prefix", prefix);
				if (continuationToken != null) {
					query.put("continuation-token", continuationToken);
				}
				
				String xml = request("GET", "/", buildQueryString(query), null, null, 10000).asString();

				List<String> keys = parseKeys(xml);
				for (String key : keys)
				{
					if( !key.endsWith("/") )
						results.add(key);
				}

				continuationToken = extractContinuationToken(xml);
			} while (continuationToken != null);

			return results;
		}

		@Override
		public Collection<String> tree(String path)
		{
			if( path == null ) return Collections.emptyList();
			path = key(path);
			
			List<String> results = new ArrayList<>();

			if( containsEntry(path) ) return results;
			
			String prefix = path.isBlank() || path.endsWith("/") ? path : path + "/";
			String continuationToken = null;

			do {
				Data query = Data.map()
					.put("list-type", "2")
					.put("prefix", prefix)
					.put("delimiter", "/");
				if (continuationToken != null) {
					query.put("continuation-token", continuationToken);
				}
				
				String xml = request("GET", "/", buildQueryString(query), null, null, 10000).asString();

				// <CommonPrefixes><Prefix>path/dir1/</Prefix></CommonPrefixes>
				List<String> dirs = parseCommonPrefixes(xml);
				for (String dir : dirs)
				{
					String relative = dir.substring(prefix.length());
					results.add(relative);
				}

				// <Contents><Key>path/file.txt</Key></Contents>
				List<String> keys = parseKeys(xml);
				for (String key : keys)
				{
					if( !key.endsWith("/") )
					{
						String relative = key.substring(prefix.length());
						if( !relative.contains("/") )
							results.add(relative);
					}
				}

				continuationToken = extractContinuationToken(xml);
			} while (continuationToken != null);

			return results;
		}

		@Override
		public void clear()
		{
			remove("/");
		} 
	}
	
	protected Class<? extends Type> defaultTarget() { return Type.class; }
	protected Supplier<? extends Type> defaultCreator() { return Type::new; }
	
	@Override
	public Template<? extends Storage.Type> template()
	{
		return super.template()
			.summary("AWS S3 Object Storage")
			.description("This object storage provides an abstraction layer on top of AWS S3.")
			.add(new Parameter("region")
				.summary("Region")
				.description("The AWS S3 region.")
				.format(Parameter.Format.TEXT)
				.optional(false)
				.min(3))
			.add(new Parameter("key")
				.summary("Access Key ID")
				.description("The AWS S3 access key ID.")
				.format(Parameter.Format.TEXT)
				.optional(false)
				.min(3))
			.add(new Parameter("secret")
				.summary("Secret Access Key")
				.description("The AWS S3 secret access key.")
				.format(Parameter.Format.TEXT)
				.optional(false)
				.min(3))
			.add(new Parameter("bucket")
				.summary("Bucket")
				.description("The AWS S3 bucket name.")
				.format(Parameter.Format.TEXT)
				.optional(false)
				.min(3))
			;
	}
}
