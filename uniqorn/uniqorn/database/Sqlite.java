package uniqorn.database;

import java.util.function.Supplier;

import aeonics.entity.Database;
import aeonics.template.Parameter;
import aeonics.template.Template;

public class Sqlite extends Database
{
	public static class Type extends Database.Type
	{
		public Type()
		{
			this.onCreate().then((data, entity) ->
			{
				parameter("size", 10);
				parameter("driver", "org.sqlite.JDBC");
				jdbc();
				refreshPoolSize();
			});
			this.onUpdate().then((data, entity) ->
			{
				jdbc();
				refreshConnections();
			});
		}
		
		/**
		 * Sets the jdbc url from the current parameters
		 */
		private void jdbc()
		{
			parameter("jdbc", "jdbc:sqlite:" + valueOf("path").asString() + "?foreign_keys=on&journal_mode=WAL&synchronous=NORMAL&busy_timeout=5000");
		}
	}
	
	protected Class<? extends Database.Type> defaultTarget() { return Sqlite.Type.class; }
	protected Supplier<? extends Database.Type> defaultCreator() { return Sqlite.Type::new; }
	
	@Override
	public Template<? extends Database.Type> template()
	{
		return super.template()
			.removeParameter("size")
			.removeParameter("driver")
			.removeParameter("jdbc")
			.add(new Parameter("path")
				.summary("Path")
				.description("The path to the database file, absolute or relative to the working directory: it may not contain any '?' or control character.")
				.format(Parameter.Format.TEXT)
				.rule(Jdbc.PATH)
				.optional(false))
			;
	}
}
