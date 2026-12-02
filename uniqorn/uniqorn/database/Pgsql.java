package uniqorn.database;

import java.util.function.Supplier;

import aeonics.entity.Database;
import aeonics.template.Parameter;
import aeonics.template.Template;

public class Pgsql extends Database
{
	public static class Type extends Database.Type
	{
		public Type()
		{
			this.onCreate().then((data, entity) ->
			{
				parameter("driver", "org.postgresql.Driver");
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
			parameter("jdbc", "jdbc:postgresql://" + valueOf("host").asString() + ":" + valueOf("port").asString() + "/" + valueOf("database").asString()
				+ "?tcpKeepAlive=true"
				+ (valueOf("ssl").asBool() ? "&sslmode=verify-full&sslfactory=org.postgresql.ssl.DefaultJavaSSLFactory" : ""));
			// tcpKeepAlive=false by default
			// sslmode=prefer by default, verify-full checks the certificate chain and the host name
			// the default java ssl factory checks the chain against the JVM trust store
		}
	}
	
	protected Class<? extends Database.Type> defaultTarget() { return Pgsql.Type.class; }
	protected Supplier<? extends Database.Type> defaultCreator() { return Pgsql.Type::new; }
	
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
				.description("When true, the connection uses TLS and verifies the server certificate: it must be trusted and match the host. When false, TLS is still used if the server offers it, without a certificate check; to use no TLS at all, disable it on the server.")
				.format(Parameter.Format.BOOLEAN)
				.rule(Parameter.Rule.BOOLEAN)
				.optional(false)
				.defaultValue(false))
			;
	}
}
