package uniqorn;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import aeonics.data.*;
import aeonics.entity.security.User;
import aeonics.http.*;
import aeonics.manager.Config;
import aeonics.manager.Executor;
import aeonics.manager.Logger;
import aeonics.manager.Manager;
import aeonics.manager.Monitor;
import aeonics.template.Factory;
import aeonics.template.Parameter;
import aeonics.entity.*;
import aeonics.util.Functions.BiFunction;
import aeonics.util.Functions.Function;
import aeonics.util.Functions.Predicate;
import aeonics.util.Functions.Runnable;
import aeonics.util.Functions.Supplier;
import aeonics.util.Tuples.Tuple;
import aeonics.util.StringUtils;

/**
 * This class is the main API endpoint builder.
 * <p>
 * It is configured while the endpoint code is compiled. Once the endpoint serves requests with it, its configuration
 * is fixed: every method that configures it is refused with an {@link IllegalStateException}.
 */
public class Api extends Entity
{
	private final aeonics.http.Endpoint.Rest.Type api;
	private final aeonics.http.Endpoint.Template template;
	
	/** whether the configuration is fixed: once the api serves requests */
	private volatile boolean sealed = false;
	
	private final Set<String> allowedRoles = new HashSet<>();
	private final Set<String> allowedGroups = new HashSet<>();
	private final Set<String> allowedUsers = new HashSet<>();
	private final Set<String> deniedRoles = new HashSet<>();
	private final Set<String> deniedGroups = new HashSet<>();
	private final Set<String> deniedUsers = new HashSet<>();
	private final AtomicInteger concurrency = new AtomicInteger(-1);
	private final AtomicLong concurrencyWait = new AtomicLong(-1);
	private final AtomicInteger active = new AtomicInteger(0);
	private final ReentrantLock concurrencyLock = new ReentrantLock();
	private final Condition concurrencyAvailable = concurrencyLock.newCondition();
	
	private void securityCheck(Data data, User.Type user)
	{
		if( user == User.SYSTEM ) return;
		
		boolean allowed = false;
		
		for( String u : deniedUsers )
			if( user.id().equals(u) || user.name().equalsIgnoreCase(u) )
				throw new HttpException(403, "Access denied");
		
		for( String u : allowedUsers )
			if( user.id().equals(u) || user.name().equalsIgnoreCase(u) )
				allowed = true;
		
		for( String role : deniedRoles )
			if( user.hasRole(role) )
				throw new HttpException(403, "Access denied");
		
		for( String role : allowedRoles )
			if( user.hasRole(role) )
				allowed = true;
		
		for( String group : deniedGroups )
			if( user.isMemberOf(group) )
				throw new HttpException(403, "Access denied");
		
		for( String group : allowedGroups )
			if( user.isMemberOf(group) )
				allowed = true;
		
		// allow by default if there is no other allow
		if( allowedUsers.isEmpty() && allowedRoles.isEmpty() && allowedGroups.isEmpty() )
			allowed = true;
		
		if( !allowed ) throw new HttpException(403, "Access denied");
	}
	
	/**
	 * @hidden
	 */
	public final SnapshotMode snapshotMode() { return SnapshotMode.NONE; }
	/**
	 * @hidden
	 */
	public final aeonics.http.Endpoint.Rest.Type api() { return api; }
	/**
	 * @hidden
	 */
	public final aeonics.http.Endpoint.Template apitemplate() { return template; }
	
	/**
	 * Creates a new API endpoint with the provided path and method
	 * <p>
	 * A <code>{name}</code> placeholder is a path parameter, received as the <code>name</code> parameter once
	 * it is declared with {@link #parameter(String)}. It takes one or more characters of a single path segment,
	 * and the literal text around it must match as written: <code>/user/{id}.json</code> matches
	 * <code>/user/42.json</code> only. A name is made of letters, digits and <code>_</code> and is declared once,
	 * a path segment holds at most one placeholder, and a brace only opens or closes a placeholder: a path that
	 * breaks these rules is refused. The request path is percent-decoded
	 * before matching, except that an encoded slash and an encoded percent stay encoded as <code>%2F</code>
	 * and <code>%25</code>, so a path parameter receives them as is: with the path <code>/items/{id}</code>,
	 * a request to <code>/items/a%2Fb</code> gives the <code>id</code> value <code>a%2Fb</code>.
	 * <p>
	 * An endpoint answers its own method only: a request to its path with another method is a 404, as for a path
	 * no endpoint declares.
	 * @param path the path to the endpoint. The path will be prefixed with the global prefix and workspace prefix.
	 * @param method the HTTP method
	 */
	public Api(String path, String method)
	{
		if( path == null )
			throw new HttpException(422, "The api URI is invalid");
		
		// normalize the path, a character the storage paths refuse is refused here too
		try { path = "/" + Storage.normalize(path).replace('\\', '/'); }
		catch(IllegalArgumentException e) { throw new HttpException(422, "The api URI is invalid"); }
		if( path.isBlank() || path.length() <= 1 )
			throw new HttpException(422, "The api URI is invalid");
		
		if( method == null || method.isBlank() )
			throw new HttpException(422, "The api method is invalid");
		
		// set the entity category
		initialize(StringUtils.toLowerCase(Api.class), StringUtils.toLowerCase(Api.class), null, true);
		template = new aeonics.http.Endpoint.Rest() { }
			.template();
		Factory.of(aeonics.http.Endpoint.class).remove(template.type());
		
		api = template.create()
			.<aeonics.http.Endpoint.Rest.Type>cast()
			.before(this::securityCheck);
		try { api.url(path); }
		catch(IllegalArgumentException e)
		{
			// the created endpoint is not kept: it is internal until then, and an internal entity is not removed
			api.internal(false);
			Registry.of(aeonics.http.Endpoint.class).remove(api);
			throw new HttpException(422, e.getMessage());
		}
		api.method(method);
		api.internal(false);
		Registry.of(aeonics.http.Endpoint.class).remove(api);
		Registry.add(this);
	}
	
	/**
	 * Raises an error with the specified HTTP status code and an empty message
	 * @param code the HTTP error code
	 */
	public static void error(int code)
	{
		throw new HttpException(code);
	}
	
	/**
	 * Raises an error with the specified HTTP status code and message
	 * @param code the HTTP error code
	 * @param message the message
	 */
	public static void error(int code, String message)
	{
		throw new HttpException(code, message);
	}
	
	/**
	 * Raises an error with the specified HTTP status code and detailed info
	 * @param code the HTTP error code
	 * @param data more information about the error
	 */
	public static void error(int code, Data data)
	{
		throw new HttpException(code, data);
	}
	
	/**
	 * Raises an error with the specified HTTP status code caused by an internal error. The cause is logged and the
	 * response only carries the reason phrase of the code: use {@link #error(int, String)} for a message meant for
	 * the client
	 * @param code the HTTP error code
	 * @param error the root cause error
	 */
	public static void error(int code, Exception error)
	{
		throw new HttpException(code, error);
	}

	/**
	 * Call another API endpoint of this instance in-process using the GET method, preserving the current caller's identity.
	 * <p>
	 * The chained endpoint runs as the same user who called this one, so its RBAC is enforced just
	 * as if that user had reached it directly. To run as a different user (for example
	 * {@link User#SYSTEM} to escalate, or {@link User#ANONYMOUS} to drop privileges), use
	 * {@link #chain(String, String, Data, User.Type)}.
	 * @param url the full path of the other API endpoint, including the API prefix: any other path is a 404
	 * @return the other endpoint response
	 * @throws Exception in case of error
	 */
	public static Data chain(String url) throws Exception { return chain(url, "GET", Data.map(), State.user.get()); }

	/**
	 * Call another API endpoint of this instance in-process, preserving the current caller's identity.
	 * <p>
	 * The chained endpoint runs as the same user who called this one, so its RBAC is enforced just
	 * as if that user had reached it directly. To run as a different user (for example
	 * {@link User#SYSTEM} to escalate, or {@link User#ANONYMOUS} to drop privileges), use
	 * {@link #chain(String, String, Data, User.Type)}.
	 * @param url the full path of the other API endpoint, including the API prefix: any other path is a 404
	 * @param method the HTTP method
	 * @return the other endpoint response
	 * @throws Exception in case of error
	 */
	public static Data chain(String url, String method) throws Exception { return chain(url, method, Data.map(), State.user.get()); }

	/**
	 * Call another API endpoint of this instance in-process, preserving the current caller's identity.
	 * <p>
	 * The chained endpoint runs as the same user who called this one, so its RBAC is enforced just
	 * as if that user had reached it directly. To run as a different user (for example
	 * {@link User#SYSTEM} to escalate, or {@link User#ANONYMOUS} to drop privileges), use
	 * {@link #chain(String, String, Data, User.Type)}.
	 * @param url the full path of the other API endpoint, including the API prefix: any other path is a 404
	 * @param method the HTTP method
	 * @param data the parameters
	 * @return the other endpoint response
	 * @throws Exception in case of error
	 */
	public static Data chain(String url, String method, Data data) throws Exception { return chain(url, method, data, State.user.get()); }

	/**
	 * Call another API endpoint of this instance in-process as the given user.
	 * <p>
	 * The chained endpoint's RBAC is enforced against {@code user}. Passing {@link User#SYSTEM}
	 * bypasses every access check, so only do so deliberately; to keep the caller's permissions use
	 * one of the overloads without a user argument, which preserve the current caller's identity.
	 * @param url the full path of the other API endpoint, including the API prefix: any other path is a 404
	 * @param method the HTTP method
	 * @param data the parameters
	 * @param user the user to run the chained endpoint as ({@link User#SYSTEM} bypasses all access checks)
	 * @return the other endpoint response
	 * @throws Exception in case of error
	 */
	public static Data chain(String url, String method, Data data, User.Type user) throws Exception
	{
		// only the user API router is reachable: any other http endpoint would be called without its http policies
		aeonics.http.Endpoint.Type endpoint = Registry.of(aeonics.http.Endpoint.class).get(e -> e instanceof Router.Type && e.matchesMethod(method) && e.matchesPath(url));
		if( endpoint == null ) throw new HttpException(404);
		
		return endpoint.process(new Message(url)
			.content(Data.map().put("method", method).put("path", url).put("get", data))
			.user(user == null ? User.ANONYMOUS.id() : user.id())
		);
	}
	
	/**
	 * Set the API processing function.
	 * <pre>api.process(() -&gt; "OK");</pre>
	 * @param handler the process function that accepts a JSON object with populated values based on declared {@link #parameter(String)}.
	 * 		The function should return the endpoint response: a JSON object or list, or a plain value (string, number,
	 * 		boolean) which is sent as JSON (a string is quoted). Raw content such as a file is returned as a response
	 * 		object with <code>isHttpResponse</code>, <code>mime</code> and <code>body</code>: a <code>body</code> string is
	 * 		sent as octets, one byte per char, unless it holds a char above U+00FF, then as UTF-8.
	 * @return this
	 */
	public Api process(Supplier<Object> handler)
	{
		requireUnsealed();
		if( handler == null ) throw new HttpException(422, "The endpoint process function is not valid");
		process((data, user) -> handler.get());
		return this;
	}
	
	/**
	 * Set the API processing function.
	 * <pre>api.process(data -&gt; "OK");</pre>
	 * @param handler the process function that accepts a JSON object with populated values based on declared {@link #parameter(String)}.
	 * 		The function should return the endpoint response.
	 * @return this
	 */
	public Api process(Function<Data, Object> handler)
	{
		requireUnsealed();
		if( handler == null ) throw new HttpException(422, "The endpoint process function is not valid");
		process((data, user) -> handler.apply(data));
		return this;
	}
	
	/**
	 * Set the API processing function.
	 * <pre>api.process((data, user) -&gt; "OK");</pre>
	 * @param handler the process function that accepts a JSON object with populated values based on declared {@link #parameter(String)}, and the authenticated user.
	 * 		The function should return the endpoint response.
	 * @return this
	 */
	public Api process(BiFunction<Data, User.Type, Object> handler)
	{
		requireUnsealed();
		if( handler == null ) throw new HttpException(422, "The endpoint process function is not valid");
		
		final BiFunction<Data, User.Type, Object> wrapper = (data, user) ->
		{
			// the caller's context, restored when this endpoint returns
			final String previousApi = State.api.get();
			final User.Type previousUser = State.user.get();
			// true once this request has taken a concurrency slot that must be released on the way out
			boolean acquired = false;
			try
			{
				State.api.set(api().id());
				State.user.set(user);
				concurrencyLock.lock();
				try
				{
					long maxWait = concurrencyWait.get();
					long deadline = maxWait >= 0 ? System.nanoTime() + maxWait * 1_000_000L : 0;
					while (concurrency.get() > 0 && active.get() >= concurrency.get())
					{
						if (maxWait < 0)
							concurrencyAvailable.await();
						else
						{
							long remaining = deadline - System.nanoTime();
							if (remaining <= 0)
								throw new HttpException(503, "The endpoint is busy, please retry later");
							concurrencyAvailable.awaitNanos(remaining);
						}
					}
					active.incrementAndGet();
					acquired = true;
				}
				catch (InterruptedException e)
				{
					// turn the interrupt into a 503 for this request without restoring the thread interrupt flag
					throw new HttpException(503, "The request was interrupted while waiting for a free slot");
				}
				finally { concurrencyLock.unlock(); }

	            return handler.apply(data, user);
	        }
			catch(HttpException he)
			{
				throw he;
			}
			catch(Exception x)
			{
				Manager.of(Logger.class).log(Logger.INFO, Api.class, x);
				throw new HttpException(500, x);
			}
			finally
			{
				State.api.set(previousApi);
				State.user.set(previousUser);
				if( acquired )
				{
					concurrencyLock.lock();
					try
					{
						active.decrementAndGet();
						concurrencyAvailable.signalAll();
					}
					finally { concurrencyLock.unlock(); }
				}
	        }
		};
		
		api().process(wrapper);
		return this;
	}
	
	/**
	 * Fixes the configuration of this api: from then on, every method that configures it is refused. The endpoint
	 * that serves this api seals it right before it serves requests with it.
	 */
	void seal() { sealed = true; }
	
	/**
	 * Refuses a configuration change once the api is sealed
	 * @throws IllegalStateException if the api is sealed
	 */
	private void requireUnsealed()
	{
		if( sealed ) throw new IllegalStateException("The api configuration is fixed once it serves requests");
	}
	
	/**
	 * Set the endpoint display name
	 * @param value the endpoint name
	 * @return this
	 */
	public Api summary(String value)
	{
		requireUnsealed();
		apitemplate().summary(value);
		return this;
	}
	
	/**
	 * Set the endpoint description
	 * @param value the endpoint description
	 * @return this
	 */
	public Api description(String value)
	{
		requireUnsealed();
		apitemplate().description(value);
		return this;
	}
	
	/**
	 * Sets the description of returned values
	 * @param value the description of returned values
	 * @return this
	 */
	public Api returns(String value)
	{
		requireUnsealed();
		apitemplate().returns(value); 
		return this;
	}
	
	/**
	 * Checks the entries of an access rule before they are added: a null list, or a null or blank
	 * entry, would not name anything and is refused.
	 * @param entries the entries
	 * @param kind the kind of entries, for the error message
	 * @return the entries
	 * @throws HttpException 422 if the list is null or one of its entries is null or blank
	 */
	private static String[] entries(String[] entries, String kind)
	{
		if( entries == null ) throw new HttpException(422, "The " + kind + " list is null");
		for( String entry : entries )
			if( entry == null || entry.isBlank() ) throw new HttpException(422, "The " + kind + " entry is empty");
		return entries;
	}
	
	/**
	 * Allows the specified roles to access this endpoint
	 * @param role the list of roles
	 * @return this
	 * @throws HttpException 422 if the list is null or one of its entries is null or blank
	 */
	public Api allowRole(String ...role)
	{
		requireUnsealed();
		Collections.addAll(allowedRoles, entries(role, "role"));
		return this;
	}
	
	/**
	 * Allows the specified groups to access this endpoint
	 * @param group the list of groups
	 * @return this
	 * @throws HttpException 422 if the list is null or one of its entries is null or blank
	 */
	public Api allowGroup(String ...group)
	{
		requireUnsealed();
		Collections.addAll(allowedGroups, entries(group, "group"));
		return this;
	}
	
	/**
	 * Allows the specified consumer users to access this endpoint.
	 * A user is given by its id, or by its name (its login) in any letter case, never by its display name.
	 * @param user the list of consumer users
	 * @return this
	 * @throws HttpException 422 if the list is null or one of its entries is null or blank
	 */
	public Api allowUser(String ...user)
	{
		requireUnsealed();
		Collections.addAll(allowedUsers, entries(user, "user"));
		return this;
	}
	
	/**
	 * Denies access to this endpoint to the specified roles
	 * @param role the list of roles
	 * @return this
	 * @throws HttpException 422 if the list is null or one of its entries is null or blank
	 */
	public Api denyRole(String ...role)
	{
		requireUnsealed();
		Collections.addAll(deniedRoles, entries(role, "role"));
		return this;
	}
	
	/**
	 * Denies access to this endpoint to the specified groups
	 * @param group the list of groups
	 * @return this
	 * @throws HttpException 422 if the list is null or one of its entries is null or blank
	 */
	public Api denyGroup(String ...group)
	{
		requireUnsealed();
		Collections.addAll(deniedGroups, entries(group, "group"));
		return this;
	}
	
	/**
	 * Denies access to this endpoint to the specified consumer users.
	 * A user is given by its id, or by its name (its login) in any letter case, never by its display name.
	 * @param user the list of consumer users
	 * @return this
	 * @throws HttpException 422 if the list is null or one of its entries is null or blank
	 */
	public Api denyUser(String ...user)
	{
		requireUnsealed();
		Collections.addAll(deniedUsers, entries(user, "user"));
		return this;
	}
	
	/**
	 * Declares a parameter for this endpoint
	 * @param name the parameter name
	 * @return this
	 */
	public Api parameter(String name)
	{
		requireUnsealed();
		return parameter(name, null, null);
	}
	
	/**
	 * Declares a parameter for this endpoint
	 * @param name the parameter name
	 * @param description the parameter description
	 * @return this
	 */
	public Api parameter(String name, String description)
	{
		requireUnsealed();
		return parameter(name, description, null);
	}
	
	/**
	 * Declares a parameter for this endpoint
	 * @param name the parameter name
	 * @param validator the parameter validation function
	 * @return this
	 */
	public Api parameter(String name, Predicate<Data> validator)
	{
		requireUnsealed();
		return parameter(name, null, validator);
	}
	
	/**
	 * Declares a parameter for this endpoint
	 * @param name the parameter name
	 * @param description the parameter description
	 * @param validator the parameter validation function
	 * @return this
	 */
	public Api parameter(String name, String description, Predicate<Data> validator)
	{
		requireUnsealed();
		if( name == null || name.isBlank() ) throw new HttpException(422, "The parameter name is empty");
		
		Parameter p = new Parameter(name).optional(true).description(description);
		if( validator != null )
			p.validator(validator);
		apitemplate().add(p);
		
		// caution: since the instance is created before the parameter is added to the template
		// then we need to manually add the parameter to the instance too
		api().parameters().put(p.name(), Tuple.of(null, p));
		
		return this;
	}
	
	/**
	 * Sets the maximum number of requests this endpoint serves at once. Requests over the limit
	 * wait indefinitely for a running one to finish before they start; the order in which waiting
	 * requests are admitted is not guaranteed.
	 * @param level the concurrency level
	 * @return this
	 */
	public Api concurrency(int level)
	{
		requireUnsealed();
		return concurrency(level, -1);
	}

	/**
	 * Sets the maximum number of requests this endpoint serves at once, and how long a waiting
	 * request holds for a free slot. A request that does not obtain a slot within
	 * {@code maxWaitMillis} fails with HTTP 503 instead of waiting further.
	 * @param level the concurrency level
	 * @param maxWaitMillis the longest a request waits for a free slot, in milliseconds, or a negative value to wait indefinitely
	 * @return this
	 */
	public Api concurrency(int level, long maxWaitMillis)
	{
		requireUnsealed();
		concurrency.set(level);
		concurrencyWait.set(maxWaitMillis);
		return this;
	}
	
	// a single instance-wide lock shared by every endpoint; one atomic() block blocks every
	// other atomic() call on the instance
	private static final ReentrantLock atomicLock = new ReentrantLock();

	/**
	 * Executes the specified function atomically against a single instance-wide lock.
	 * <p>
	 * The lock is shared by <em>every</em> endpoint on this instance, not just this one: while a
	 * block runs, all other {@code atomic()} calls anywhere on the instance wait their turn. This
	 * is deliberate, so the block can safely read and write state that is itself shared across
	 * endpoints (such as {@link State} values or a storage). Because it
	 * serialises the whole instance, keep the block as short as possible and avoid slow I/O inside it.
	 * @param operation the function to run
	 * @throws Exception if anything happens
	 */
	public static void atomic(Runnable operation) throws Exception
	{
		atomicLock.lock();
		try { operation.run(); }
		finally { atomicLock.unlock(); }
	}
	
	/**
	 * Executes the specified function atomically against a single instance-wide lock and returns its result.
	 * <p>
	 * The lock is shared by <em>every</em> endpoint on this instance, not just this one: while a
	 * block runs, all other {@code atomic()} calls anywhere on the instance wait their turn. This
	 * is deliberate, so the block can safely read and write state that is itself shared across
	 * endpoints (such as {@link State} values or a storage). Because it
	 * serialises the whole instance, keep the block as short as possible and avoid slow I/O inside it.
	 * @param <T> the function return type
	 * @param operation the function to run and get the response
	 * @return the value returned by {@code operation}
	 * @throws Exception if anything happens
	 */
	public static <T> T atomic(Supplier<T> operation) throws Exception
	{
		atomicLock.lock();
		try { return operation.get(); }
		finally { atomicLock.unlock(); }
	}
	
	/**
	 * Executes the specified function in the background.
	 * <p>
	 * The operation runs in the context of the endpoint that defers it: it reads and writes that endpoint's
	 * {@link State#local(String) local state}, and a {@link #chain(String) chained} endpoint
	 * is called as the user that endpoint serves. Deferred outside an endpoint, it runs without one.
	 * @param operation the function to run
	 */
	public static void defer(Runnable operation)
	{
		// the context of the calling endpoint, set on the thread that runs the operation
		final String api = State.api.get();
		final User.Type user = State.user.get();
		Manager.of(Executor.class).normal(() ->
		{
			final String previousApi = State.api.get();
			final User.Type previousUser = State.user.get();
			State.api.set(api);
			State.user.set(user);
			try { operation.run(); }
			finally
			{
				State.api.set(previousApi);
				State.user.set(previousUser);
			}
		}).or(e -> 
		{
			Manager.of(Logger.class).warning(Api.class, e);
		});
	}
	
	/**
	 * Sends the specified message to the log stream.
	 * If the message contains <code>{}</code> placeholders, they will be replaced by the additional data.
	 * @param level the log level (0 - finest to 1000 - severe)
	 * @param message the message to log
	 * @param data additional data to substitute in the message
	 */
	public static void log(int level, String message, Object...data)
	{
		Manager.of(Logger.class).log(level, Api.class, message, data);
	}
	
	/**
	 * Sends the specified error to the log stream
	 * @param level the log level (0 - finest to 1000 - severe)
	 * @param error the error to log
	 */
	public static void log(int level, Exception error)
	{
		Manager.of(Logger.class).log(level, Api.class, error);
	}
	
	/**
	 * Sends the specified data to the debug stream
	 * @param tag the debug tag
	 * @param data values to debug
	 */
	public static void debug(String tag, Object...data)
	{
		if( data == null || data.length == 0 )
			Debug.stacktrace(tag);
		else
			Debug.debug(tag, data);
	}
	
	/**
	 * Increments the hit counter for the specified metric
	 * @param name the metric name
	 */
	public static void metrics(String name)
	{
		Manager.of(Monitor.class).add("uniqorn", "custom", Monitor.UNSPECIFIED, name, 0);
	}
	
	/**
	 * Increases the value of the specified metric by the given value
	 * @param name the metric name
	 * @param value the value
	 */
	public static void metrics(String name, long value)
	{
		Manager.of(Monitor.class).add("uniqorn", "custom", Monitor.UNSPECIFIED, name, value);
	}
	
	/**
	 * Fetches a custom environment variable
	 * @param name the variable name
	 * @return the value or an empty data object if not found
	 */
	public static Data env(String name)
	{
		return Manager.of(Config.class).get(Api.class, "env." + name);
	}
	
	/**
	 * Fetches a storage implementation
	 * @param name the storage name
	 * @return the storage or null if not found
	 */
	public static Storage.Type storage(String name)
	{
		return Registry.of(Storage.class).get(s ->
		{
			if( !s.type().startsWith("uniqorn.storage.") ) return false;
			return s.name().equals(name);
		});
	}
	
	/**
	 * Fetches a database implementation
	 * @param name the database name
	 * @return the database or null if not found
	 */
	public static Database.Type database(String name)
	{
		return Registry.of(Database.class).get(d ->
		{
			if( !d.type().startsWith("uniqorn.database.") ) return false;
			return d.name().equals(name);
		});
	}
}
