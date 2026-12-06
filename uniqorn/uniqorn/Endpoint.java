package uniqorn;

import java.io.Closeable;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import aeonics.data.Data;
import aeonics.entity.Entity;
import aeonics.entity.Registry;
import aeonics.entity.security.User;
import aeonics.manager.Config;
import aeonics.manager.Logger;
import aeonics.manager.Manager;
import aeonics.template.Item;
import aeonics.template.Parameter;
import aeonics.template.Template;
import aeonics.util.Internal;
import aeonics.git.Bare;
import aeonics.git.GitRepo;
import aeonics.util.StringUtils;

public class Endpoint extends Item<Endpoint.Type>
{
	public static class Type extends Entity implements Closeable
	{
		/**
		 * Hardcoded category to the {@link Endpoint} class
		 */
		@Override
		public final String category() { return StringUtils.toLowerCase(Endpoint.class); }

		public SnapshotMode snapshotMode() { return SnapshotMode.NONE; }
		public boolean internal() { return false; }

		/**
		 * Checks if the specified method and path route to this endpoint
		 * @param method the http method
		 * @param path the url
		 * @return true if this endpoint matches
		 */
		@Internal
		public boolean matches(String method, String path)
		{
			if( !valueOf("enabled").asBool() ) return false;
			if( api == null ) return false;
			aeonics.http.Endpoint.Rest.Type e = api.api();
			if( e == null ) return false;
			return e.matchesMethod(method) && e.matchesPath(path);
		}

		private AtomicLong counter = new AtomicLong(0);
		/**
		 * Returns the internal call counter
		 * @return the call counter
		 */
		@Internal
		public AtomicLong counter() { return counter; }

		// read by the request threads: the compiled api is seen whole once it is set
		private volatile Api api = null;
		public Api api() { return api; }
		public void api(Api api) { this.api = api; }

		private static GitRepo.Type repo()
		{
			return Registry.of(GitRepo.class).get("uniqorn");
		}

		/**
		 * Delete cascade
		 */
		public void close()
		{
			if( api != null )
			{
				Registry.of(StringUtils.toLowerCase(Api.class)).remove(api.internal(false).id());
				api = null;
			}
		}

		@Override
		public Data export()
		{
			return super.export().put("api", api == null ? null : api.api().export());
		}

		/**
		 * Returns the source code for this endpoint
		 * @return the source code for this endpoint
		 */
		public String code()
		{
			GitRepo.Type r = repo();
			return new String(Bare.object(r.store(), r.root(), valueOf("sha").asString()).b, StandardCharsets.ISO_8859_1);
		}

		/**
		 * Recompile the current version of the file if the SHA differs
		 */
		public synchronized void updateHead() throws Exception
		{
			GitRepo.Type r = repo();
			String sha = Bare.findFile(r.store(), r.root(), valueOf("path").asString(), null);
			if( sha == null )
			{
				// the file does not exist anymore
				// this endpoint should not exist
				Registry.of(Endpoint.class).remove(this);
				Manager.of(Logger.class).config(Endpoint.class, "Cannot recompile endpoint {} for {} with missing file. Endpoint removed.", id(), valueOf("path").asString());
				return;
			}

			if( sha.equals(valueOf("sha").asString()) && api != null && api.api() != null )
			{
				Manager.of(Logger.class).config(Endpoint.class, "Skip recompile endpoint {} for {} already up to date", id(), valueOf("path").asString());
				return; // not updated
			}

			// update current sha
			parameter("sha", sha);

			Manager.of(Logger.class).config(Endpoint.class, "Recompile endpoint {} for {}", id(), valueOf("path").asString());
			updateHead(new String(Bare.object(r.store(), r.root(), sha).b, StandardCharsets.ISO_8859_1));
		}

		/**
		 * Update the code and attempt a compile.
		 * The head is only updated if compilation succeeds.
		 * @param code the code
		 */
		public synchronized void updateHead(String code) throws Exception
		{
			// ======================
			// FIRST COMPILE
			Data result = null;
			try
			{
				aeonics.http.Endpoint.Type jit = Registry.of(aeonics.http.Endpoint.class).get((e) -> e != null && e.url() != null && e.url().equals("/api/admin/jit/entity"));
				if( jit == null )
					throw new IllegalStateException("Publishing is not possible at this time");

				Data request = Data.map().put("code", sanitize(code));
				// apply the compilation policy configured for this instance, if any
				String policy = Manager.of(Config.class).get(Api.class, "policy").asString();
				if( policy != null && !policy.isBlank() ) request.put("policy", policy);
				// compiled on behalf of the platform: a request that triggers a deploy logs its own user
				result = jit.<aeonics.http.Endpoint.Rest.Type>cast().process(request, User.SYSTEM, null);
			}
			catch(Exception e)
			{
				String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getName();
				Manager.of(Logger.class).config(Api.class, "Deploy failure for {} because of {}", valueOf("path").asString(), reason);
				throw e;
			}
			String id = result.asString("entity_id");

			// ======================
			// THEN SUBSTITUTE API
			// carry the previous compiled endpoint id onto the freshly recompiled one
			String previousApiId = ( api != null && api.api() != null ) ? api.api().id() : null;
			if( api != null )
				Registry.of(StringUtils.toLowerCase(Api.class)).remove(api.internal(false).id());
			// renamed before it is published: the request threads see it whole
			Api next = Registry.of(StringUtils.toLowerCase(Api.class)).get(id);
			if( previousApiId != null && next != null && next.api() != null )
				next.api().id(previousApiId);
			// its configuration is fixed before it serves requests
			if( next != null ) next.seal();
			api = next;

			// ======================
			// THEN CLEANUP THE DYNAMIC
			Registry.of("aeonics.jit.dynamic").remove(result.asString("id"));

			Manager.of(Logger.class).config(Api.class, "Deploy success for {} deployed as {}", valueOf("path").asString(), fullPath());
		}

		/**
		 * Attempts to fetch the containing workspace for this endpoint
		 * @return the workspace or null if not found
		 */
		public Workspace.Type workspace()
		{
			for( Workspace.Type w : Registry.of(Workspace.class) )
				if( w.hasRelation("endpoints", this) )
					return w;
			return null;
		}

		/**
		 * Attempts to return the full path of this endpoint
		 * @return the full path of this endpoint or an empty string if the endpoint is not compiled
		 */
		public String fullPath()
		{
			Api api = api();
			if( api == null ) return "";
			aeonics.http.Endpoint.Type endpoint = api.api();
			if( endpoint == null ) return "";
			Workspace.Type workspace = workspace();

			return endpoint.method() + " " +
				Manager.of(Config.class).get(Api.class, "prefix").asString() +
				(workspace == null ? "" : workspace.valueOf("prefix").asString()) +
				endpoint.url();
		}

		public static final String IMPORTS = "import uniqorn.*; import aeonics.data.*; import aeonics.util.*; import java.util.*; import aeonics.entity.*; "
			+ "import aeonics.template.*; import aeonics.util.Functions.*; import java.util.concurrent.atomic.*; "
			+ "import aeonics.entity.security.*; ";

		/**
		 * Returns the source handed to the compiler for the code of an endpoint: the imports are prepended on the same
		 * line, and the package declaration is removed. Every line of the code keeps its number, so that compile errors
		 * point to the user's own lines.
		 * @param code the code of the endpoint
		 * @return the source to compile
		 */
		public static String sanitize(String code)
		{
			return IMPORTS + withoutPackage(code);
		}
		
		/**
		 * Removes the package declaration: the case-sensitive keyword {@code package} as the first token of the code,
		 * after whitespace and comments only, up to its semicolon, comments inside it included. An identifier that
		 * contains the word, a string literal or a comment is never touched. The declaration is replaced by spaces and
		 * keeps its line breaks.
		 * @param code the code
		 * @return the code without its package declaration
		 */
		private static String withoutPackage(String code)
		{
			int n = code.length();
			int start = skip(code, 0);
			if( start < 0 ) return code;
			
			int name = start + "package".length();
			if( !code.startsWith("package", start) || (name < n && Character.isJavaIdentifierPart(code.charAt(name))) ) return code;
			int semicolon = name;
			while( true )
			{
				semicolon = skip(code, semicolon);
				if( semicolon < 0 ) return code;
				if( semicolon < n && (Character.isJavaIdentifierPart(code.charAt(semicolon)) || code.charAt(semicolon) == '.') ) semicolon++;
				else break;
			}
			if( semicolon >= n || code.charAt(semicolon) != ';' ) return code;
			
			StringBuilder out = new StringBuilder(n).append(code, 0, start);
			for( int i = start; i <= semicolon; i++ )
			{
				char c = code.charAt(i);
				out.append(c == '\n' || c == '\r' ? c : ' ');
			}
			return out.append(code, semicolon + 1, n).toString();
		}
		
		/**
		 * Skips whitespace and comments
		 * @param code the code
		 * @param from the position to start from
		 * @return the position of the next token or the end of the code, or -1 if a comment is not closed
		 */
		private static int skip(String code, int from)
		{
			int n = code.length();
			int i = from;
			while( i < n )
			{
				if( Character.isWhitespace(code.charAt(i)) ) i++;
				else if( code.startsWith("//", i) ) { int end = code.indexOf('\n', i); i = end < 0 ? n : end; }
				else if( code.startsWith("/*", i) ) { int end = code.indexOf("*/", i + 2); if( end < 0 ) return -1; i = end + 2; }
				else break;
			}
			return i;
		}
	}

	protected Class<? extends Endpoint.Type> defaultTarget() { return Endpoint.Type.class; }
	protected Supplier<? extends Endpoint.Type> defaultCreator() { return Endpoint.Type::new; }
	protected Class<? extends Endpoint> category() { return Endpoint.class; }

	@Override
	public Template<? extends Endpoint.Type> template()
	{
		return super.template()
			.summary("Endpoint")
			.description("An endpoint is backed by the internal GIT repository.")
			.add(new Parameter("enabled")
				.summary("Enabled")
				.description("Whether or not this endpoint is actively processing requests.")
				.format(Parameter.Format.BOOLEAN)
				.rule(Parameter.Rule.BOOLEAN)
				.optional(true)
				.defaultValue(true))
			.add(new Parameter("path")
				.summary("Path")
				.description("The path to the source file.")
				.format(Parameter.Format.TEXT)
				.optional(false))
			.add(new Parameter("sha")
				.summary("SHA")
				.description("The SHA identifier of the source file version.")
				.format(Parameter.Format.TEXT)
				.rule(Parameter.Rule.ALPHANUM)
				.optional(false))
			;
	}
}
