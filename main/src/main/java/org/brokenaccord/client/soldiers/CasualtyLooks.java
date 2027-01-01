package org.brokenaccord.client.soldiers;

import com.google.common.collect.MapMaker;
import java.util.Map;
import org.brokenaccord.equipment.Faction;

/**
 * Keeps a soldier's confirmed side through its death animation. The roster lists the living only, so without
 * this a soldier would turn back into a pillager as it falls. Render thread only, one per renderer.
 *
 * <p>A side is only ever remembered, never inferred: an actor the roster has not confirmed resolves to null.
 *
 * @param <A> the client actor. Compared by identity, since a later entity can reuse a network id.
 */
public final class CasualtyLooks<A> {
    private final Map<A, Faction> confirmed;

    public CasualtyLooks() {
        this(new MapMaker().weakKeys().makeMap());
    }

    CasualtyLooks(Map<A, Faction> confirmed) {
        this.confirmed = confirmed;
    }

    /**
     * @param rostered the server roster's answer for this frame, or null
     * @param dying    whether the actor is dead or dying on the client
     * @return the side to draw, or null for an ordinary pillager
     */
    public Faction resolve(A actor, Faction rostered, boolean dying) {
        if (rostered != null) {
            if (confirmed.get(actor) != rostered) confirmed.put(actor, rostered);
            return rostered;
        }
        if (dying) return confirmed.get(actor);
        confirmed.remove(actor);
        return null;
    }
}
