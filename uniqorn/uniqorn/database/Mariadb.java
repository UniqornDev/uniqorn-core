package uniqorn.database;

import java.util.function.Supplier;

import aeonics.entity.Database;
import aeonics.template.Parameter;
import aeonics.template.Template;

public class Mariadb extends Database
{
	public static class Type extends Database.Type
	{
		public Type()
		{
			this.onCreate().then((data, entity) ->
			{
				parameter("driver", "org.mariadb.jdbc.Driver");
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
			parameter("jdbc", "jdbc:mariadb://" + valueOf("host").asString() + ":" + valueOf("port").asString() + "/" + valueOf("database").asString()
				+ (valueOf("ssl").asBool() ? "?sslMode=verify-full" : ""));
			// tcpKeepAlive=true by default
			// sslMode=disable by default, verify-full checks the certificate chain and the host name
		}
	}
	
	protected Class<? extends Database.Type> defaultTarget() { return Mariadb.Type.class; }
	protected Supplier<? extends Database.Type> defaultCreator() { return Mariadb.Type::new; }
	
	@Override
	public Template<? extends Database.Type> template()
	{
		return super.template()
			.removeParameter("driver")
			.removeParameter("jdbc")
			.add(new Parameter("port")
				.summary("Port")
				.description("The database port.")
				.format(Parameter.Format.NUMBER)
				.rule(Jdbc.PORT)
				.optional(false))
			.add(new Parameter("host")
				.summary("Host")
				.description("The database host: a host name, an IPv4 address or an IPv6 address between brackets.")
				.format(Parameter.Format.TEXT)
				.rule(Jdbc.HOST)
				.optional(false))
			.add(new Parameter("database")
				.summary("Database")
				.description("The name of the database: letters, digits, '_', '-' and '$'.")
				.format(Parameter.Format.TEXT)
				.rule(Jdbc.DATABASE)
				.optional(false))
			.add(new Parameter("ssl")
				.summary("SSL")
				.description("Whether or not to use a verified TLS connection: the server certificate must be trusted and match the host.")
				.format(Parameter.Format.BOOLEAN)
				.rule(Parameter.Rule.BOOLEAN)
				.optional(false)
				.defaultValue(false))
			;
	}
}
