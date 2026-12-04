package uniqorn.internal;

import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import aeonics.manager.Logger;
import aeonics.manager.Manager;
import aeonics.manager.Timeout.Tracker;
import aeonics.util.Tuples.Tuple;

/**
 * The entries of the endpoint state, {@link uniqorn.State}, and the tracker that sweeps the expired ones.
 * <p>
 * Each entry is its value and the time it expires at. The tracker only frees memory: an expired entry is
 * never read, swept or not. The uniqorn plugin watches the tracker with the timeout manager when the platform runs.
 */
public class StateStore
{
	private StateStore() { /* no instances */ }
	
	public static final ConcurrentHashMap<String, Tuple<Object, Long>> entries = new ConcurrentHashMap<>();
	
	public static final Tracker<Void> tracker = new Tracker<Void>("Uniqorn State Timeout Tracker")
	{
		private final int max = 60_000; // 1min
		public long delay()
		{
			long now = System.currentTimeMillis();
			long next = max;
			Iterator<Map.Entry<String, Tuple<Object, Long>>> i = entries.entrySet().iterator();
			while( i.hasNext() )
			{
				Map.Entry<String, Tuple<Object, Long>> entry = i.next();
				Tuple<Object, Long> e = entry.getValue();
				if( e.b <= (now - max) )
				{
					Manager.of(Logger.class).finest(StateStore.class, "Expired state entry: {}", entry.getKey());
					i.remove();
				}
				// an entry that never expires does not shorten the delay
				else if( e.b != Long.MAX_VALUE )
					next = Math.min(next, e.b + max - now + 1);
			}
			
			return Math.max(next, 1);
		}
	};
}
