package uniqorn.internal;

import java.util.function.Supplier;

import aeonics.data.Data;
import aeonics.entity.Entity;
import aeonics.entity.Registry;
import aeonics.entity.security.User;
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
					if( e.a == null || !e.a.valueOf("enabled").asBool() ) continue;
					uniqorn.Endpoint.Type ep = e.a.cast();
					Api api = ep.api();
					if( api == null ) continue;
					aeonics.http.Endpoint.Rest.Type r = api.api();
					aeonics.http.Endpoint.Template t = api.apitemplate();
					if( r == null || t == null ) continue;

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

		@Override
		public Data call(String toolName, Data arguments, User.Type user) throws Exception
		{
			int space = toolName.indexOf(' ');
			if( space <= 0 )
				throw new Exception("Unknown tool: " + toolName);

			Manager.of(Logger.class).log(Logger.FINE, Api.class, "MCP tool call {} authenticated as {}", toolName, user == null ? null : user.login());

			// the tool name is the method and the full path of the endpoint
			return Api.chain(toolName.substring(space + 1), toolName.substring(0, space), arguments, user);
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
