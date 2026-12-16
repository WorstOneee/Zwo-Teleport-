package br.com.zwo.zwoteleport.home;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class HomeServiceTest {

    @Test
    public void limitComesFromGrantedLimitPermissions() {
        assertEquals(8, HomeService.limitOf("zwo.home.limit.8", true));
        assertEquals(0, HomeService.limitOf("zwo.home.limit.8", false));
        assertEquals(0, HomeService.limitOf("zwo.home.limit.x", true));
        assertEquals(0, HomeService.limitOf("zwo.home", true));
    }

    @Test
    public void homeNames() {
        assertTrue(HomeService.validName("base_2"));
        assertFalse(HomeService.validName(""));
        assertFalse(HomeService.validName("com espaço"));
        assertFalse(HomeService.validName("a".repeat(17)));
        assertEquals("base", HomeService.normalize("BASE"));
    }
}
