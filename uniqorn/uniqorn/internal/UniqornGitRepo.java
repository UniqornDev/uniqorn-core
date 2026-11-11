package uniqorn.internal;

import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

import aeonics.git.GitRepo;
import aeonics.manager.Logger;
import aeonics.manager.Manager;
import aeonics.template.Template;
import aeonics.util.Tuples.Tuple;
import uniqorn.Api;
import aeonics.util.Tuples.Triple;

public class UniqornGitRepo extends GitRepo
{
	public static class Type extends GitRepo.Type
	{
		@Override
		public String onPush(
			Map<String, Tuple<String, String>> refs,
			Set<Triple<String, byte[], byte[]>> affectedFiles)
		{
			Manager.of(Logger.class).log(Logger.FINER, Api.class, "GIT push - {} affected files", affectedFiles.size());
			
			if( !refs.containsKey("refs/heads/" + branch()) )
				return "No changes detected on '" + branch() + "' branch.\nNothing to deploy.";
			return GitSync.apply(affectedFiles);
		}
	}

	protected Class<? extends GitRepo.Type> defaultTarget() { return Type.class; }
	protected Supplier<? extends GitRepo.Type> defaultCreator() { return Type::new; }

	@Override
	public Template<? extends GitRepo.Type> template()
	{
		return super.template()
			.summary("Uniqorn Git Repository")
			.description("A Git repository that auto-deploys Java endpoints on push.");
	}
}
