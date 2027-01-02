package com.shilapi.xcertplay.pioneer;

import org.junit.Test;
import static org.junit.Assert.*;

public class PioneerRootHotspotServiceTest {
    private static final String TOKEN="0123456789abcdef0123456789abcdef";
    @Test public void allowsOnlyFixedHotspotActionsAndLeaseTokens() {
        for(String action:new String[]{"PREPARE","START","FIREWALL","STATUS","STOP"})
            assertTrue(PioneerRootHotspotService.hotspotAllowed(action,TOKEN));
        for(String action:new String[]{"WORKER","PREPARE; reboot","","start","EARLY_AP_5GHZ","STOP_OWNED"})
            assertFalse(PioneerRootHotspotService.hotspotAllowed(action,TOKEN));
        for(String token:new String[]{"",TOKEN+"/../x",TOKEN.toUpperCase(),"abcd",null})
            assertFalse(PioneerRootHotspotService.hotspotAllowed("START",token));
    }
}
