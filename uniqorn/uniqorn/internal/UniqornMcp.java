package uniqorn.internal;

import java.util.function.Supplier;

import aeonics.data.Data;
import aeonics.entity.Entity;
import aeonics.entity.Registry;
import aeonics.entity.security.User;
import aeonics.http.HttpException;
import aeonics.manager.Config;
import aeonics.manager.Logger;
import aeonics.manager.Manager;
import aeonics.mcp.Mcp;
import aeonics.template.Parameter;
import aeonics.template.Template;
import aeonics.util.Tuples.Tuple;
import uniqorn.Api;
import uniqorn.Workspace;

/**
 * Exposes the enabled workspace endpoints as MCP tools. A tool is named after the method and the full path of its
 * endpoint, API prefix included (<code>GET /upi/hello/world</code>), and calling it is the in-process call
 * {@link Api#chain(String, String, Data, User.Type)} makes as the calling user.
 */
public class UniqornMcp extends Mcp
{
	public static class Type extends Mcp.Type
	{
		@Override
		public Data tools()
		{
			Data list = Data.list();
			String prefix = Manager.of(Config.class).get(Api.class, "prefix").asString();

			for( Workspace.Type w : Registry.of(Workspace.class) )
			{
				for( Tuple<Entity, Data> e : w.relations("endpoints") )
				{
					Api api = tool(e);
					if( api == null ) continue;
					aeonics.http.Endpoint.Rest.Type r = api.api();
					aeonics.http.Endpoint.Template t = api.apitemplate();

					Data parameters = Data.map();

					for( Parameter p : t.parameters() )
					{
						parameters.put(p.name(), Data.map()
							.put("description", p.description()));
					}

					list.add(Data.map()
						// the full path, API prefix included, as an external call and Api.chain use it
						.put("name", r.method() + " " + prefix + w.valueOf("prefix").asString() + r.url())
						.put("description", "## Summary: " + t.summary() + "\n## Description: " + t.description() + "\n## Return value: " + t.returns())
						.put("inputSchema", Data.map()
							.put("type", "object")
							.put("properties", parameters)
							.put("required", Data.list())
						)
					);
				}
			}

			return list;
		}

		/**
		 * Tells whether the tool is listed, without building the list: only the endpoints of the workspace the path
		 * names are compared, by method and declared path.
		 */
		@Override
		public boolean providesTool(String toolName)
		{
			int space = toolName.indexOf(' ');
			if( space <= 0 ) return false;
			String method = toolName.substring(0, space);
			String path = toolName.substring(space + 1);

			String prefix = Manager.of(Config.class).get(Api.class, "prefix").asString();
			if( !path.startsWith(prefix + "/") ) return false;
			path = path.substring(prefix.length());

			for( Workspace.Type w : Registry.of(Workspace.class) )
			{
				String workspacePrefix = w.valueOf("prefix").asString();
				if( !path.startsWith(workspacePrefix + "/") ) continue;
				String url = path.substring(workspacePrefix.length());

				for( Tuple<Entity, Data> e : w.relations("endpoints") )
				{
					Api api = tool(e);
					if( api != null && api.api().method().equals(method) && api.api().url().equals(url) )
						return true;
				}
			}

			return false;
		}

		/**
		 * The api of an endpoint that is a tool: enabled and compiled.
		 * @param e the endpoint relation of a workspace
		 * @return the api, or null if the endpoint is not a tool
		 */
		private static Api tool(Tuple<Entity, Data> e)
		{
			if( e == null || e.a == null || !e.a.valueOf("enabled").asBool() ) return null;
			Api api = e.a.<uniqorn.Endpoint.Type>cast().api();
			if( api == null || api.api() == null || api.apitemplate() == null ) return null;
			return api;
		}

		@Override
		public Data call(String toolName, Data arguments, User.Type user) throws Exception
		{
			int space = toolName.indexOf(' ');
			if( space <= 0 )
				throw new Exception("Unknown tool: " + toolName);

			Manager.of(Logger.class).log(Logger.FINE, Api.class, "MCP tool call {} authenticated as {}", toolName, user == null ? null : user.login());

			// the tool name is the method and the full path of the endpoint
			return Api.chain(path(toolName.substring(space + 1), arguments), toolName.substring(0, space), arguments, user);
		}

		/**
		 * Fills the placeholders of a declared path with the arguments, so that the endpoint extracts them from the
		 * path as from an external call. A value goes in as the decoded path holds it: an encoded slash and an
		 * encoded percent stay encoded, so the endpoint receives the value an external call with that value would
		 * give it.
		 * @param template the declared path, placeholders included
		 * @param arguments the tool arguments
		 * @return the path to call
		 * @throws HttpException 400 if a placeholder has no value, or an empty one, in the arguments
		 */
		private static String path(String template, Data arguments)
		{
			StringBuilder path = new StringBuilder();
			int from = 0;
			while( true )
			{
				int open = template.indexOf('{', from);
				int close = open < 0 ? -1 : template.indexOf('}', open);
				if( close < 0 ) break;

				// an empty pair of braces is literal text for the endpoint too
				if( close == open + 1 )
				{
					path.append(template, from, close + 1);
					from = close + 1;
					continue;
				}

				String name = template.substring(open + 1, close);
				if( arguments.isEmpty(name) )
					throw new HttpException(400, "Missing path parameter: " + name);
				path.append(template, from, open).append(arguments.asString(name).replace("%", "%25").replace("/", "%2F"));
				from = close + 1;
			}
			return path.append(template.substring(from)).toString();
		}
	}

	protected Class<? extends Mcp.Type> defaultTarget() { return Type.class; }
	protected Supplier<? extends Mcp.Type> defaultCreator() { return Type::new; }

	@Override
	public Template<? extends Mcp.Type> template()
	{
		return super.template()
			.summary("Uniqorn MCP Provider")
			.description("Exposes Uniqorn workspace endpoints as MCP tools.");
	}
}
