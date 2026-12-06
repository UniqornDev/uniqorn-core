package uniqorn.internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import aeonics.data.Data;
import aeonics.entity.Registry;
import aeonics.entity.Storage;
import aeonics.git.Bare;
import aeonics.git.GitRepo;
import aeonics.http.HttpException;
import aeonics.manager.Config;
import aeonics.manager.Logger;
import aeonics.manager.Manager;
import aeonics.manager.Security;
import aeonics.template.Factory;
import aeonics.util.Tuples.Single;
import aeonics.util.Tuples.Triple;
import uniqorn.Api;
import uniqorn.Endpoint;
import uniqorn.Workspace;

/**
 * Synchronize files and endpoints
 */
public class GitSync
{
	public static final String src = "/src";
	public static final String www = "/www";
	
	/**
	 * The file that keeps a workspace folder in git, and so the workspace, when it holds no deployed endpoint
	 */
	public static final String KEEP = ".gitkeep";
	public static volatile aeonics.entity.Storage.Type appStorage;
	
	/**
	 * Applies the provided changes effectively by publishing, updating or removing uniqorn endpoints.
	 * 
	 * @param changes the list of changes to apply (path, previous content, new content). 
	 * 	It may contain non-applicable file paths. 
	 * 	If a file was removed, the new content is null.
	 * 	If a file was created, the old content is null.
	 * @return the complete status message to send to the client
	 */
	public static String apply(Set<Triple<String, byte[], byte[]>> changes)
	{
		long start = System.currentTimeMillis();
		StringBuilder out =   new StringBuilder();
		StringBuilder human = new StringBuilder("---------------\n");
		
		int created = 0;
		int updated = 0;
		int deleted = 0;
		int error = 0;
		Single<Integer> ignored = Single.of(0);
		
		// handle www static asset files, removed from further processing
		List<Triple<String, byte[], byte[]>> assets = new ArrayList<>();
		for( Iterator<Triple<String, byte[], byte[]>> i = changes.iterator(); i.hasNext(); )
		{
			Triple<String, byte[], byte[]> change = i.next();
			if( !change.a.startsWith(www + "/") ) continue;
			i.remove();
			assets.add(change);
		}
		// removals first, then writes, each in path order, so that a written file may take the name of a removed
		// file or of a folder the removals leave empty
		assets.sort(Comparator.comparing((Triple<String, byte[], byte[]> change) -> change.c != null).thenComparing(change -> change.a));
		for( Triple<String, byte[], byte[]> change : assets )
		{
			// the path below www/ is stored as is: it is checked as received, never normalized
			String relativePath = change.a.substring(www.length() + 1);
			String invalid = invalidAssetPath(relativePath);
			if( invalid != null )
			{
				out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "ignored").put("error", null).put("info", invalid) + "\n");
				ignored.a++;
				continue;
			}
			
			try
			{
				if( appStorage == null ) throw new IllegalStateException("No app storage");
				
				if( change.c == null )
				{
					// file removed
					if( !appStorage.containsEntry(relativePath) )
					{
						out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "ignored").put("error", null).put("info", "Nothing to remove") + "\n");
						ignored.a++;
					}
					else
					{
						removeAsset(appStorage, relativePath);
						audit(change.a, "removed");
						out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "removed").put("error", null).put("info", null) + "\n");
						human.append(change.a + " - removed\n");
						deleted++;
					}
				}
				else
				{
					// file added or modified
					boolean exists = appStorage.containsEntry(relativePath);
					appStorage.put(relativePath, change.c);
					String status = exists ? "updated" : "created";
					audit(change.a, status);
					out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", status).put("error", null).put("info", null) + "\n");
					human.append(change.a + " - " + status + "\n");
					if( exists ) updated++;
					else created++;
				}
			}
			catch(Exception e)
			{
				audit(change.a, "failed");
				out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "error").put("error", e.getMessage()).put("info", null) + "\n");
				human.append(change.a + " - " + Objects.requireNonNullElse(e.getMessage(), "null").replaceAll("\n", " ") + "\n");
				error++;
			}
		}

		// the workspaces this push touches, checked once it is applied, and the keep files of the workspace folders
		Set<String> touched = new HashSet<>();
		List<Triple<String, byte[], byte[]>> keeps = new ArrayList<>();
		changes.removeIf(change ->
		{
			// a file outside the src and www folders is never processed, and not reported
			if( !change.a.startsWith(src + "/") ) return true;
			// the keep file of a workspace folder
			if( change.a.endsWith("/" + KEEP) && change.a.indexOf('/', src.length() + 1) == change.a.lastIndexOf('/')
				&& Workspace.isName(workspaceOf(change.a)) )
			{
				keeps.add(change);
				touched.add(workspaceOf(change.a));
				return true;
			}
			// file path must be "/src/[workspace name]/[file name].java"
			if( !change.a.endsWith(".java") )
			{
				out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "ignored").put("error", null).put("info", "Not a '.java' file") + "\n");
				ignored.a++;
				return true;
			}
			if( hasControlOrFormatCharacter(change.a) )
			{
				out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "ignored").put("error", null).put("info", "Control and format characters are not allowed in a path") + "\n");
				ignored.a++;
				return true;
			}
			// checked as received, never normalized: exactly two segments below src/
			if( change.a.indexOf('/', src.length() + 1) != change.a.lastIndexOf('/') )
			{
				out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "ignored").put("error", null).put("info", "Not in workspace subfolder") + "\n");
				ignored.a++;
				return true;
			}
			if( !Workspace.isName(workspaceOf(change.a)) )
			{
				out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "ignored").put("error", null).put("info", "Invalid workspace name. Only alphanumeric and '-_.' is allowed, except '.' and '..'") + "\n");
				human.append(change.a + " - Invalid workspace name. Only alphanumeric and '-_.' is allowed, except '.' and '..'\n");
				ignored.a++;
				return true;
			}
			touched.add(workspaceOf(change.a));
			return false;
		});
		
		// first do the delete and update to keep track of the quotas
		for( Triple<String, byte[], byte[]> change : changes )
		{
			if( change.b == null ) continue; // file created
			
			Endpoint.Type endpoint = Registry.of(Endpoint.class).get((e) -> 
			{ 
				return e.valueOf("path").asString().equals(change.a);
			});
			
			Workspace.Type workspace = Registry.of(Workspace.class).get(workspaceOf(change.a));
			
			String oldUrl = null;
			if( endpoint != null )
			{
				Api api = endpoint.api();
				if( api != null )
				{
					aeonics.http.Endpoint.Type real = api.api();
					if( real != null )
					{
						oldUrl = real.method() + " " + 
							Manager.of(Config.class).get(Api.class, "prefix").asString() + 
							(workspace != null ? workspace.valueOf("prefix").asString() : "") + 
							real.url();
					}
				}
			}
			
			if( change.c == null ) // file removed
			{
				if( endpoint == null )
				{
					out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "ignored").put("error", null).put("info", "Nothing to undeploy") + "\n");
					ignored.a++;
				}
				else
				{
					Registry.of(Endpoint.class).remove(endpoint);
					audit(change.a, "removed");
					out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", oldUrl).put("status", "removed").put("error", null).put("info", null) + "\n");
					deleted++;
					if( workspace != null ) workspace.removeRelation("endpoints", endpoint);
				}
			}
			else // file updated
			{
				if( endpoint == null ) change.b = null; // mark as a create
				else
				{
					try
					{
						endpoint.updateHead();
						String newUrl = endpoint.api().api().method() + " " + 
							Manager.of(Config.class).get(Api.class, "prefix").asString() + 
							(workspace != null ? workspace.valueOf("prefix").asString() : "") + 
							endpoint.api().api().url();
						
						audit(change.a, "updated");
						out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", newUrl).put("status", "updated").put("error", null).put("info", null) + "\n");
						updated++;
					}
					catch(Exception e)
					{
						// the head is only updated once the code compiles: the version deployed before, if any, still serves
						String reason = reason(e);
						audit(change.a, "failed");
						out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", oldUrl).put("status", "error").put("error", reason).put("info", oldUrl == null ? null : "Previous version preserved") + "\n");
						human.append(change.a + " - " + reason.replaceAll("\n", " ") + "\n");
						error++;
					}
				}
			}
		}
		
		// then process the new files
		for( Triple<String, byte[], byte[]> change : changes )
		{
			if( change.b != null ) continue; // file created
			
			// create workspace if needed
			String name = workspaceOf(change.a);
			Workspace.Type workspace = Registry.of(Workspace.class).get(name);
			if( workspace == null )
			{
				synchronized(Workspace.class)
				{
					if( Registry.of(Workspace.class).size() >= Manager.of(Config.class).get(Api.class, "workspaces").asInt() )
					{
						audit(change.a, "failed");
						out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "error").put("error", "Maximum number of workspaces reached").put("info", "Could not create workspace " + name) + "\n");
						human.append(change.a + " - Maximum number of workspaces reached\n");
						error++;
						continue;
					}
					
					workspace = Factory.of(Workspace.class).get(Workspace.class).create()
						.name(name)
						.parameter("prefix", "/" + name);
				}
			}
			
			synchronized(Endpoint.class)
			{
				Endpoint.Type endpoint = null;
				try
				{
					if( Registry.of(Endpoint.class).size() >= Manager.of(Config.class).get(Api.class, "endpoints").asInt() )
						throw new Exception("Maximum number of endpoints reached");
					
					endpoint = Factory.of(Endpoint.class).get(Endpoint.class).create(Data.map().put("parameters", Data.map()
						.put("enabled", true)
						.put("path", change.a)
						.put("sha", "0")
						))
						.name("Git endpoint " + change.a)
						.<Endpoint.Type>cast();
					
					workspace.addRelation("endpoints", endpoint);
					endpoint.updateHead();
					String newUrl = endpoint.api().api().method() + " " + 
						Manager.of(Config.class).get(Api.class, "prefix").asString() + 
						(workspace != null ? workspace.valueOf("prefix").asString() : "") + 
						endpoint.api().api().url();
					
					audit(change.a, "created");
					out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", newUrl).put("status", "created").put("error", null).put("info", null) + "\n");
					created++;
				}
				catch(Exception e)
				{
					// a refused or failed create leaves no endpoint behind, nor a workspace that holds nothing else
					discard(endpoint, workspace);
					boolean dropped = prune(workspace);
					String reason = reason(e);
					audit(change.a, "failed");
					out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "error").put("error", reason)
						.put("info", dropped ? "Workspace " + name + " not kept: no deployed endpoint nor " + KEEP + " file" : null) + "\n");
					human.append(change.a + " - " + reason.replaceAll("\n", " ") + "\n");
					error++;
				}
			}
		}
		
		// a keep file makes its workspace exist, even without any endpoint
		for( Triple<String, byte[], byte[]> change : keeps )
		{
			if( change.c == null ) continue;
			String name = workspaceOf(change.a);
			synchronized(Workspace.class)
			{
				if( Registry.of(Workspace.class).get(name) != null ) continue;
				if( Registry.of(Workspace.class).size() >= Manager.of(Config.class).get(Api.class, "workspaces").asInt() )
				{
					audit(change.a, "failed");
					out.append("[@Uniqorn] " + Data.map().put("file", change.a).put("uri", null).put("status", "error").put("error", "Maximum number of workspaces reached").put("info", "Could not create workspace " + name) + "\n");
					human.append(change.a + " - Maximum number of workspaces reached\n");
					error++;
					continue;
				}
				Factory.of(Workspace.class).get(Workspace.class).create()
					.name(name)
					.parameter("prefix", "/" + name);
			}
		}
		
		// a workspace exists while it holds a deployed endpoint or a keep file
		for( String name : touched )
			prune(Registry.of(Workspace.class).get(name));
		
		long end = System.currentTimeMillis();
		human.append("Done: created=" + created + " updated=" + updated + " removed=" + deleted + " ignored=" + ignored.a + " error=" + error + " in " + (end-start) + "ms\n");
		human.append("---------------\n");
		
		return out.append(human).toString();
	}
	
	/**
	 * Logs the outcome of a pushed file. The change does not name its user: the request that made it logs its user, the
	 * git endpoint for a push, the panel endpoint for a change made there
	 * @param path the file path in the repository
	 * @param outcome the outcome
	 */
	private static void audit(String path, String outcome)
	{
		Manager.of(Logger.class).audit(Security.class, "Git deploy of {} {}", path, outcome);
	}
	
	/**
	 * Removes the endpoint a create registered before it failed
	 * @param endpoint the endpoint, or null if it was not created
	 * @param workspace the workspace of the endpoint
	 */
	private static void discard(Endpoint.Type endpoint, Workspace.Type workspace)
	{
		if( endpoint == null ) return;
		workspace.removeRelation("endpoints", endpoint);
		Registry.of(Endpoint.class).remove(endpoint);
	}
	
	/**
	 * Removes a workspace that holds no deployed endpoint, unless its folder in the repository holds a keep file: a
	 * workspace exists while it has an endpoint or a keep file, whether it was made by a push or by hand.
	 * @param workspace the workspace, or null
	 * @return true if the workspace was removed
	 */
	public static boolean prune(Workspace.Type workspace)
	{
		if( workspace == null ) return false;
		synchronized(Workspace.class)
		{
			if( workspace.relations("endpoints").iterator().hasNext() ) return false;
			GitRepo.Type repo = Registry.of(GitRepo.class).get("uniqorn");
			if( repo != null && Bare.file(repo.store(), repo.root(), src + "/" + workspace.name() + "/" + KEEP, repo.branch()) != null ) return false;
			Registry.of(Workspace.class).remove(workspace);
			return true;
		}
	}
	
	/**
	 * Returns the workspace of a name, created if needed
	 * @param name the workspace name
	 * @return the workspace, or null if the name is not a valid workspace name or the workspace limit is reached
	 */
	private static Workspace.Type workspace(String name)
	{
		if( !Workspace.isName(name) ) return null;
		synchronized(Workspace.class)
		{
			Workspace.Type workspace = Registry.of(Workspace.class).get(name);
			if( workspace != null ) return workspace;
			if( Registry.of(Workspace.class).size() >= Manager.of(Config.class).get(Api.class, "workspaces").asInt() ) return null;
			return Factory.of(Workspace.class).get(Workspace.class).create()
				.name(name)
				.parameter("prefix", "/" + name);
		}
	}
	
	/**
	 * Scans the git repository and checks that all workspaces and endpoints are created.
	 * Removing and adding as necessary.
	 */
	public static void resync()
	{
		GitRepo.Type repo = Registry.of(GitRepo.class).get("uniqorn");
		// under the lock of the repository store first, the order a push takes the locks in
		synchronized( repo.store() )
		{
			List<String> all = Bare.list(repo.store(), repo.root(), null);
		
			// first: remove endpoints
			for( Endpoint.Type endpoint : Registry.of(Endpoint.class).filter(x -> true) )
			{
				if( !all.contains(endpoint.valueOf("path").asString()) )
					Registry.of(Endpoint.class).remove(endpoint);
			}
		
			// second: remove workspaces
			for( Workspace.Type workspace : Registry.of(Workspace.class).filter(x -> true) )
			{
				if( !all.contains(src + "/" + workspace.name() + "/") )
					Registry.of(Workspace.class).remove(workspace);
			}
		
			// third: create the workspaces of the folders that hold a keep file, the others are created with their first
			// deployed endpoint; an invalid workspace is skipped: the others are still created
			for( String path : all )
			{
				if( !path.startsWith(src + "/") || !path.endsWith("/" + KEEP) ) continue;
				if( path.indexOf('/', src.length() + 1) != path.lastIndexOf('/') ) continue;
				workspace(workspaceOf(path));
			}
		
			// fourth: create endpoints
			for( String path : all )
			{
				if( !path.startsWith(src + "/") || !path.endsWith(".java") ) continue;
				if( path.indexOf('/', src.length() + 1) != path.lastIndexOf('/') || hasControlOrFormatCharacter(path) ) continue;
				if( Registry.of(Endpoint.class).get(e -> e.valueOf("path").asString().equals(path)) != null ) continue;
			
				Workspace.Type workspace = workspace(workspaceOf(path));
				if( workspace == null ) continue; // an invalid workspace name, or the workspace limit was reached
			
				synchronized(Endpoint.class)
				{
					if( Registry.of(Endpoint.class).size() >= Manager.of(Config.class).get(Api.class, "endpoints").asInt() )
						break;
				
					Endpoint.Type endpoint = null;
					try
					{
						endpoint = Factory.of(Endpoint.class).get(Endpoint.class).create(Data.map().put("parameters", Data.map()
							.put("enabled", true)
							.put("path", path)
							.put("sha", "0")
							))
							.name("Git endpoint " + path)
							.<Endpoint.Type>cast();
					
						workspace.addRelation("endpoints", endpoint);
						endpoint.updateHead();
					}
					catch(HttpException ex)
					{
						discard(endpoint, workspace);
						prune(workspace);
						Manager.of(Logger.class).warning(Endpoint.class, "Recompile of {} failed with {}", path, reason(ex));
					}
					catch(Exception e)
					{
						discard(endpoint, workspace);
						prune(workspace);
						Manager.of(Logger.class).warning(Endpoint.class, "Recompile of {} failed with {}", path, e);
					}
				}
			}
		
			// fifth: a workspace exists while it holds a deployed endpoint or a keep file
			for( Workspace.Type workspace : Registry.of(Workspace.class).filter(x -> true) )
				prune(workspace);
		}
	}
	
	/**
	 * Returns the reason of a deploy failure as the push report shows it: the message of the error a failed
	 * compilation or a refused code carries, whatever its status code, else the message of the failure, which is
	 * the HTTP reason phrase for an error without a message
	 * @param e the failure
	 * @return the reason, never null
	 */
	private static String reason(Exception e)
	{
		if( e instanceof HttpException )
		{
			Data data = ((HttpException) e).data;
			if( data != null && data.isMap() && data.isMap("error") && !data.get("error").isEmpty("message") )
				return data.get("error").asString("message");
			// a body that is not an error map is all there is to show
			if( data != null && !data.isEmpty() && !data.isMap("error") ) return data.asString();
		}
		return Objects.requireNonNullElse(e.getMessage(), e.getClass().getName());
	}
	
	/**
	 * Returns the workspace name of a path of the form <code>/src/{workspace}/{name}</code>.
	 * @param path the repository path, with exactly two segments below the src folder
	 * @return the workspace segment, as received
	 */
	private static String workspaceOf(String path)
	{
		return path.substring(src.length() + 1, path.lastIndexOf('/'));
	}
	
	/**
	 * Checks a path below the www folder as received, before any normalization, so that it names
	 * exactly the file it is stored as. A directory entry, a control or format character or a backslash
	 * anywhere, and an empty, '.' or '..' segment (even one that stays inside the www folder)
	 * are refused.
	 * @param path the path relative to the www folder
	 * @return the reason of the refusal, or null if the path is valid
	 */
	private static String invalidAssetPath(String path)
	{
		if( path.isEmpty() || path.endsWith("/") ) return "Directory entries are not extracted";
		if( hasControlOrFormatCharacter(path) ) return "Control and format characters are not allowed in a path";
		if( path.indexOf('\\') >= 0 ) return "Backslash is not allowed in a path";
		for( String segment : path.split("/", -1) )
			if( segment.isEmpty() || segment.equals(".") || segment.equals("..") ) return "Empty, '.' and '..' path segments are not allowed";
		return null;
	}
	
	/**
	 * Removes a static asset from the app storage, and the folders it leaves empty: the storage mirrors the files of
	 * the repository, which holds no empty folder, so that a file may later take the name of a removed folder.
	 * @param storage the app storage
	 * @param asset the path of the asset relative to the www folder
	 */
	public static void removeAsset(Storage.Type storage, String asset)
	{
		storage.remove(asset);
		for( int slash = asset.lastIndexOf('/'); slash > 0; slash = asset.lastIndexOf('/', slash - 1) )
		{
			String folder = asset.substring(0, slash);
			if( !storage.list(folder).isEmpty() ) break;
			storage.remove(folder);
		}
	}
	
	/**
	 * Returns the app storage path of a repository file of the www folder. This is the single rule
	 * for every extraction of static assets, on push as well as when the whole folder is extracted
	 * again from the repository.
	 * @param path the repository path
	 * @return the path relative to the www folder, or null if the file is not under the www folder
	 * 	or its path is refused
	 */
	public static String assetPath(String path)
	{
		if( path == null || !path.startsWith(www + "/") ) return null;
		String relative = path.substring(www.length() + 1);
		return invalidAssetPath(relative) == null ? relative : null;
	}
	
	/**
	 * Checks whether a path contains a control character or an invisible format character (bidirectional override,
	 * zero-width character), which makes a path display differently from what it is.
	 * @param path the path
	 * @return true if any character of the path is a control or format character
	 */
	private static boolean hasControlOrFormatCharacter(String path)
	{
		return path.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT);
	}
}
