package br.com.zwo.zwoteleport.restriction;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import br.com.zwo.zwoteleport.config.Settings;
import java.util.List;
import java.util.Set;
import org.junit.Test;

public class RestrictedWorldsTest {

    private final Settings.RestrictedWorlds vip =
        new Settings.RestrictedWorlds(Set.of("caixas"), List.of("group.vip-cobra", "group.admin"), "spawn", false);

    @Test
    public void anyListedPermissionGrantsAccess() {
        assertTrue(vip.allows("caixas", "group.admin"::equals));
        assertFalse(vip.allows("caixas", permission -> false));
    }

    @Test
    public void otherWorldsAreOpen() {
        assertTrue(vip.allows("world", permission -> false));
    }
}
