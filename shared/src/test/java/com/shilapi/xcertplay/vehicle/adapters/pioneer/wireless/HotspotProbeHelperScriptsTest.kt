package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

/** Locks the fixed shell text of the hostapd hotspot helper without ever executing it. */
class HotspotProbeHelperScriptsTest {
    private val files = "/data/user/0/com.shilapi.xcertplay/files"
    private val run = "$files/run/hotspot"
    private val dhcp = "/data/user/0/com.shilapi.xcertplay/code_cache/pioneer-dhcp"

    @Before fun setUp() {
        set("filesDir", File(files))
        set("runDir", File(run))
        set("dhcpBinary", File(dhcp))
        set("leaseToken", "0123456789abcdef0123456789abcdef")
    }

    private fun set(name: String, value: Any) {
        val field = HotspotProbeHelper::class.java.getDeclaredField(name)
        field.isAccessible = true
        field.set(HotspotProbeHelper, value)
    }

    private fun command(name: String): String {
        val method = HotspotProbeHelper::class.java.getDeclaredMethod(name)
        method.isAccessible = true
        return method.invoke(HotspotProbeHelper) as String
    }

    @Test fun everyFixedShellCommandParses() {
        val names = listOf(
            "prepareHeadCommand", "prepareTailCommand", "claimSessionCommand", "waitCommand",
            "stopServeCommand", "stopCommand", "downCommand", "ifaceUpCommand", "hostapdCommand", "laidCommand",
            "routesCommand", "onAirCommand", "widenCommand", "addressUpCommand", "awaitServeCommand", "serveCommand",
            "firewallCommand", "statusCommand",
        )
        for (name in names) {
            val process = ProcessBuilder("/bin/sh", "-n", "-c", command(name))
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            assertEquals("$name failed syntax check: $output", 0, process.waitFor())
        }
    }

    @Test fun prepareCopiesConfigForTheWifiUserAndLeavesLayingMarker() {
        val head = command("prepareHeadCommand")
        assertTrue(head.contains("cp hostapd.conf ap/hostapd.conf"))
        assertTrue(head.contains("chown -R wifi:wifi ap && chmod 700 ap"))
        assertTrue(head.contains(
            "chmod a+x /data/user/0/com.shilapi.xcertplay $files /data/user/0/com.shilapi.xcertplay/files/run $run",
        ))
        assertTrue(head.contains("while [ \$i -lt 80 ]"))
        assertTrue(head.contains("case \"\$(cat laying 2>/dev/null)\" in \"\$B:\"*)"))
        assertTrue(head.contains("pgrep -f \"\$H\""))
        assertTrue(head.contains("/system/bin/wl -i wlan0 scansuppress 0"))
        assertTrue(head.contains("printf '%s:%s' \"\$B\" '0123456789abcdef0123456789abcdef' > laying"))
        val tail = command("prepareTailCommand")
        assertTrue(tail.contains("E=\"\$(cat /proc/sys/kernel/random/boot_id):0123456789abcdef0123456789abcdef\""))
        assertTrue(tail.contains("[ \"\$(cat laying 2>/dev/null)\" = \"\$E\" ] || exit 0"))
        assertTrue(tail.contains("iptables -w -I INPUT 1 -i bcm1 -j ACCEPT"))
        assertTrue(tail.contains("ip6tables -w -I OUTPUT 1 -o bcm1 -j ACCEPT"))
        assertTrue(tail.contains("ndc network interface add local bcm1"))
        assertTrue(tail.contains("printf '%s' \"\$E\" > laid"))
        assertTrue(tail.contains("[ \"\$(cat laying 2>/dev/null)\" != \"\$E\" ] || rm -f laying"))
    }

    @Test fun interfaceUpCreatesBcm1OnlyWhenMissingAndKeepsTheFixedMacPrefix() {
        val script = command("ifaceUpCommand")
        assertTrue(script.contains("/system/bin/wl -i wlan0 scansuppress 1"))
        assertTrue(script.contains("/system/bin/wl -i wlan0 interface_create ap"))
        assertTrue(script.contains("ip link set \$N name bcm1"))
        assertTrue(script.contains("N=\${f##*/}"))
        assertTrue(script.contains("ip link set bcm1 address 02:\${M#*:}"))
        assertTrue(script.contains("if [ ! -e /sys/class/net/bcm1 ]"))
        // The virtual interface is never deleted: deleting it wedges the chip.
        assertFalse(script.contains("interface_destroy"))
        assertFalse(script.contains("ip link delete"))
    }

    @Test fun hostapdIsLaunchedByTheSupervisorWithTheWifiReadableConfig() {
        val hostapd = command("hostapdCommand")
        assertTrue(hostapd.contains("HP=/system/bin/hw/hostapd"))
        assertTrue(hostapd.contains("CF=$run/ap/hostapd.conf"))
        assertTrue(hostapd.contains("\$HP -B \$CF"))
        val serve = command("serveCommand")
        assertTrue(serve.contains(hostapd))
        // The supervisor itself must not match DOWN's hostapd pgrep pattern.
        assertFalse(Regex("hostapd .*$run/ap/").containsMatchIn(serve))
    }

    @Test fun widenWaitsForAirAndWidensToFortyMegahertz() {
        val script = command("widenCommand")
        assertTrue(script.contains("operstate"))
        assertTrue(script.contains("chanspec 149l"))
        assertTrue(script.contains("B=\$!"))
        assertTrue(script.contains("wait \$B || R=1"))
        assertTrue(script.contains("E=\"\$B:0123456789abcdef0123456789abcdef\""))
        assertTrue(script.contains("[ \"\$(cat laid 2>/dev/null)\" = \"\$E\" ]"))
        assertTrue(script.contains("ip -4 route show table local_network"))
        assertTrue(script.contains("ip -6 route show table local_network"))
    }

    @Test fun dhcpSupervisorConnectsFirstThenLaunchesHostapdAndTearsDown() {
        val claim = command("claimSessionCommand")
        assertTrue(claim.contains("rm -f serve.pid hostapd.launched dhcp.sock.ready"))
        assertTrue(claim.contains("printf '%s:%s' \"\$(cat /proc/sys/kernel/random/boot_id)\" '0123456789abcdef0123456789abcdef' > session"))
        val await = command("awaitServeCommand")
        assertTrue(await.contains("hostapd.launched"))
        assertTrue(await.contains("kill -0"))
        val serve = command("serveCommand")
        assertTrue(serve.contains("E=\"\$B:0123456789abcdef0123456789abcdef\""))
        assertTrue(serve.contains("[ \"\$(cat session 2>/dev/null)\" = \"\$E\" ] || exit 0"))
        assertTrue(serve.contains("printf '%s' \"\$P\" > serve.pid"))
        assertTrue(serve.contains("$dhcp bcm1 192.168.50.1 192.168.50.2 200 43200 $run/dhcp.sock"))
        assertTrue(serve.contains("dhcp.sock.ready"))
        assertTrue(serve.contains("wait \$D"))
        assertTrue(serve.contains("rm -f session addressed laying laid serve.pid"))
        val hostapdAt = serve.indexOf(command("hostapdCommand"))
        val launchedAt = serve.indexOf("printf '%s' \"\$E\" > hostapd.launched")
        assertTrue(hostapdAt >= 0 && launchedAt > hostapdAt)
        val down = command("downCommand")
        assertTrue(down.contains("[h]ostapd .*$run/ap/"))
        assertTrue(down.contains("kill \$(pidof pioneer-dhcp)"))
        assertTrue(down.contains("while iptables -w -D INPUT"))
        assertTrue(down.contains("ifconfig bcm1 down"))
        assertTrue(down.contains("/system/bin/wl -i wlan0 scansuppress 0"))
    }

    @Test fun firewallRechecksAllRulesAndLocalRouteBeforeReportingReady() {
        val script = command("firewallCommand")
        assertTrue(script.contains("iptables -w -C INPUT -i bcm1 -j ACCEPT"))
        assertTrue(script.contains("ip6tables -w -C OUTPUT -o bcm1 -j ACCEPT"))
        assertTrue(script.contains("ip -4 route show table local_network"))
    }

    @Test fun stopAndWaitRespectBootIdAndNeverDeleteTheInterface() {
        val wait = command("waitCommand")
        assertTrue(wait.contains("S=\$(cat session 2>/dev/null)"))
        assertTrue(wait.contains("case \"\$S\" in \"\$B:\"*)"))
        assertTrue(wait.contains("*-*-*-*-*"))
        val stop = command("stopCommand")
        assertTrue(stop.contains("hostapd.launched"))
        assertTrue(stop.contains("dhcp.sock.ready"))
        assertTrue(stop.contains("pgrep -f '[d]hcp.sock'"))
        assertTrue(stop.contains("kill -9"))
        assertTrue(stop.contains("case \"\$(cat laying 2>/dev/null)\" in \"\$B:\"*)"))
        assertTrue(stop.contains("rm -f session addressed laying laid serve.pid"))
        val firstDown = stop.indexOf(command("downCommand"))
        val stopSupervisor = stop.indexOf(command("stopServeCommand"))
        assertTrue("STOP must tear down DHCP/hostapd before killing its supervisor", firstDown >= 0 && firstDown < stopSupervisor)
        assertFalse(stop.contains("interface_destroy"))
    }
}
