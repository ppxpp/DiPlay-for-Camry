package com.shilapi.xcertplay.vehicle.adapters.pioneer.wireless

import android.os.Process
import android.os.SystemClock
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/**
 * Root-side Pioneer hotspot helper: runs the head unit's own hostapd on a dedicated `bcm1` AP
 * interface and serves DHCP with the bundled `pioneer-dhcp` binary, instead of driving the vendor
 * SoftAP stack (SoftApManager → wpa_supplicant → netd), which starts the AP twice (2.4 GHz first,
 * then a disable/enable cycle to 5 GHz) and is the slowest part of the wireless connection.
 *
 * The bring-up order and its measured parameter choices follow camryplay's verified Pioneer
 * hotspot implementation:
 *  - hostapd is configured for 5 GHz channel 149 at 20 MHz and widened to 40 MHz afterwards with
 *    `wl chanspec 149l`; starting at 40 MHz makes hostapd scan neighbours first and fail;
 *  - the hostapd config has no `country_code` (this driver never answers the channel-list update,
 *    which costs about 5 s before the first beacon);
 *  - `bcm1` is created with `wl -i wlan0 interface_create ap` and never deleted (deleting or
 *    creating a second AP interface wedges this chip for about 100 s);
 *  - the SSID is handed to the phone only after `/sys/class/net/bcm1/operstate` reads `up`.
 *
 * All shell structure is fixed here; the only caller-provided value is a 32-hex lease token
 * inserted after validation. The app only chooses one of the [HotspotProbeAction] values and
 * passes the two bundled binaries.
 *
 * Actions:
 *  PREPARE  copy the app-written hostapd.conf into the wifi user's `ap/` directory and, in the
 *           background, install the bcm1 ACCEPT rules and register bcm1 as a local network
 *  START    wait for wlan0, create or reuse bcm1, start a supervisor that connects DHCP to the
 *           app and then launches hostapd, wait until it is on air, widen to 40 MHz while
 *           assigning 192.168.50.1/24 and the ndc routes
 *  FIREWALL re-add the ACCEPT rules/address/route for an AP that is already running
 *  STATUS   verify bcm1 is present, up, hostapd is running and the AP address is assigned
 *  STOP     stop hostapd and remove the rules/address/route (the bcm1 interface is kept)
 */
object HotspotProbeHelper {
    const val IFACE = "bcm1"
    private const val WLAN = "wlan0"
    private const val NET = "/sys/class/net"
    const val ADDRESS = "192.168.50.1"
    const val FIRST = "192.168.50.2"
    const val POOL = 200
    const val LEASE_SECONDS = 43200
    private const val BOOT = "/proc/sys/kernel/random/boot_id"
    private const val MAX_LINES = 6000
    private const val MAX_OUTPUT = 30_000

    @Volatile private var cancellation: File? = null
    @Volatile private var workerOwnerAlive: (() -> Boolean)? = null
    private lateinit var commandRunner: File
    private lateinit var dhcpBinary: File
    private lateinit var commandGuard: File
    private lateinit var filesDir: File
    private lateinit var runDir: File
    private var leaseToken: String = ""

    private fun checkCancelled() {
        check(workerOwnerAlive?.invoke() != false && cancellation?.exists() != true) { "Vehicle hotspot cancelled" }
    }

    @JvmStatic
    @Synchronized
    fun warmShared() {
        check(Process.myUid() == 0)
    }

    /** Shared root HOTSPOT lane owns all mutable singleton state for the entire operation. */
    @JvmStatic
    @Synchronized
    fun runShared(args: Array<String>, current: java.util.concurrent.Callable<Boolean>) {
        check(args.size >= 6) { "Missing hotspot helper arguments" }
        val deadline = SystemClock.elapsedRealtime() + 175_000
        val ownerAlive = { current.call() && SystemClock.elapsedRealtime() < deadline }
        val cancelFile = File(args[2] + ".cancel")
        workerOwnerAlive = ownerAlive
        cancellation = cancelFile
        val watching = java.util.concurrent.atomic.AtomicBoolean(true)
        val watcher = Thread({
            try {
                while (watching.get()) {
                    if (!runCatching { ownerAlive() }.getOrDefault(false)) {
                        runCatching { cancelFile.writeText("cancelled") }
                        break
                    }
                    Thread.sleep(50)
                }
            } catch (_: InterruptedException) { }
        }, "hotspot-rpc-cancel").apply { isDaemon = true; start() }
        try {
            execute(args)
        } finally {
            watching.set(false)
            watcher.interrupt()
            val joinUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(250)
            var joinInterrupted = Thread.interrupted()
            while (watcher.isAlive) {
                val remaining = joinUntil - System.nanoTime()
                if (remaining <= 0) break
                try { watcher.join(maxOf(1, TimeUnit.NANOSECONDS.toMillis(remaining))) }
                catch (_: InterruptedException) { joinInterrupted = true }
            }
            if (joinInterrupted) Thread.currentThread().interrupt()
            workerOwnerAlive = null
            cancellation = null
        }
    }

    private fun execute(args: Array<String>) {
        val helperEntered = SystemClock.elapsedRealtime()
        val lines = mutableListOf<String>()
        val log: (String) -> Unit = { message -> if (lines.size < MAX_LINES) lines += message }
        val output = File(args[2])
        try {
            val action = HotspotProbeAction.valueOf(args[0])
            check(Process.myUid() == 0) { "helper is not root: uid=${Process.myUid()}" }
            val token = args.getOrNull(3).orEmpty()
            check(token.matches(Regex("[0-9a-f]{32}"))) { "Invalid hotspot lease" }
            leaseToken = token
            filesDir = output.parentFile ?: error("Missing app files directory")
            runDir = File(filesDir, "run/hotspot").apply { mkdirs() }
            commandRunner = File(checkNotNull(args.getOrNull(4)) { "Missing hotspot command runner" })
            dhcpBinary = File(checkNotNull(args.getOrNull(5)) { "Missing hotspot DHCP binary" })
            commandGuard = File(filesDir, "pioneer-hotspot-command.lock")
            cancellation = File(output.path + ".cancel")
            log("localOnly=worker pid=${Process.myPid()} action=${action.name}")
            when (action) {
                HotspotProbeAction.PREPARE -> prepare(log)
                HotspotProbeAction.START -> start(log)
                HotspotProbeAction.FIREWALL -> firewall(log)
                HotspotProbeAction.STATUS -> status(log)
                HotspotProbeAction.STOP -> stop(log)
            }
            log("localOnly=timing phase=helper_total elapsedMs=${SystemClock.elapsedRealtime() - helperEntered}")
            write(output, lines, "OK")
        } catch (failure: Throwable) {
            log("ERROR ${failure.javaClass.simpleName}: ${failure.message}")
            log("localOnly=failure cause=${failure.javaClass.simpleName}:${failure.message} at=${failure.stackTrace.take(4).joinToString(" <- ")}")
            if (output.parentFile?.exists() == true) runCatching { write(output, lines, "ERROR") }
        }
    }

    private inline fun <T> timed(phase: String, log: (String) -> Unit, action: () -> T): T {
        val start = SystemClock.elapsedRealtime()
        var complete = false
        try {
            val result = action()
            complete = true
            return result
        } finally {
            val elapsed = SystemClock.elapsedRealtime() - start
            log("localOnly=timing phase=$phase elapsedMs=$elapsed")
            log("DIPLAY_METRIC phase=$phase durationMs=${elapsed.coerceAtLeast(0)} result=${if (complete) "complete" else "failed"}")
        }
    }

    // ---------------------------------------------------------------- actions

    /**
     * Early, radio-free preparation: copy the config where the `wifi` user running hostapd can
     * read it, then install the bcm1 ACCEPT rules and register bcm1 as a local network in a
     * detached shell so the 2–5 s cold-boot cost overlaps with the rest of the connection setup.
     */
    private fun prepare(log: (String) -> Unit) {
        checkCancelled()
        awaitPreviousSession(log)
        check(File(runDir, "hostapd.conf").isFile) { "hostapd.conf has not been written by the app" }
        timed("prepare", log) { checkOk(sh(prepareHeadCommand(), 20), "prepare") }
        checkCancelled()
        launchDetached(prepareTailCommand())
        log("localOnly=prepare head ready; firewall/ndc registration scheduled")
    }

    private fun start(log: (String) -> Unit) {
        try {
            startInternal(log)
        } catch (failure: Throwable) {
            // The app may already be gone, so its OwnedPioneerHotspot.finally cannot send STOP.
            // Clean up synchronously through the supervised runner (ignoring cancellation) so no
            // detached cleaner can race the next retry after this failure is reported.
            runCatching { checkOk(sh(stopCommand(), 30, cancellable = false), "failure cleanup") }
                .onFailure { log("localOnly=start failure cleanup failed: ${it.message}") }
            log("localOnly=start failed; cleanup complete")
            throw failure
        }
    }

    private fun startInternal(log: (String) -> Unit) {
        checkCancelled()
        // A live PREPARE marker is already radio-free readiness; avoid another wait/probe
        // round-trip and go straight to interface creation. Without one, prepare first.
        if (!preparedForCurrentLease()) prepare(log)
        // Claim the lease before starting hostapd. The detached serve script checks this exact
        // boot_id:token pair before launching DHCP, so a late serve from a cancelled attempt
        // cannot attach to a newer app socket; STOP/recovery can also see that a start began.
        checkOk(sh(claimSessionCommand(), 5), "session_claim")
        timed("iface_up", log) {
            checkOk(sh("i=0; while [ ! -e $NET/$WLAN ]; do [ \$i -lt 60 ] || exit 1; sleep 0.1; i=\$((i+1)); done; sleep 0.2", 10), "wait wlan0")
            checkOk(sh(ifaceUpCommand(), 15), "iface_up")
        }
        // The detached supervisor owns the whole radio lifetime: it binds DHCP, connects back
        // to the app, and only then launches hostapd. It stays alive waiting for DHCP, so
        // whenever hostapd is up the supervisor is already there to tear it down when the app
        // socket closes—even if this root process or the app dies mid-start.
        checkCancelled()
        timed("serve", log) {
            check(File(runDir, "hostapd.conf").isFile) { "hostapd.conf missing" }
            launchDetached(serveCommand())
        }
        timed("hostapd", log) { checkOk(sh(awaitServeCommand(), 5), "hostapd_start") }
        checkCancelled()
        var wide = false
        timed("widen", log) { wide = sh(widenCommand(), 25).endsWith("[exit=0]") }
        if (!wide) timed("address_up", log) { checkOk(sh(addressUpCommand(), 15), "address_up") }
        checkOk(sh(onAirCommand(), 10), "on_air")
        log("localOnly=hotspot started interface=$IFACE address=$ADDRESS channel=149 band=5ghz")
    }

    private fun firewall(log: (String) -> Unit) {
        checkCancelled()
        timed("firewall", log) { checkOk(sh(firewallCommand(), 15), "firewall") }
    }

    private fun status(log: (String) -> Unit) {
        timed("status", log) { checkOk(sh(statusCommand(), 10), "status") }
        log("localOnly=ap ready interface=$IFACE address=$ADDRESS")
    }

    private fun stop(log: (String) -> Unit) {
        timed("stop", log) { checkOk(sh(stopCommand(), 30), "stop") }
        log("localOnly=ap stopped interface=$IFACE")
    }

    /** Wait for a previous DHCP supervisor; only tear it down when it did not finish by itself. */
    private fun awaitPreviousSession(log: (String) -> Unit) {
        timed("wait", log) { sh(waitCommand(), 30) }
        if (File(runDir, "session").isFile) {
            timed("stop", log) { checkOk(sh(stopCommand(), 30), "stale session stop") }
        }
    }

    /** PREPARE is reusable only for the current boot and random hotspot lease. */
    private fun preparedForCurrentLease(): Boolean {
        val boot = runCatching { File(BOOT).readText().trim() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return false
        val expected = "$boot:$leaseToken"
        val laying = runCatching { File(runDir, "laying").takeIf(File::isFile)?.readText()?.trim() }.getOrNull()
        val laid = runCatching { File(runDir, "laid").takeIf(File::isFile)?.readText()?.trim() }.getOrNull()
        return laying == expected || (laid == expected && laying == null)
    }

    // ---------------------------------------------------------------- fixed commands

    private fun prepareHeadCommand(): String {
        val traversable = listOfNotNull(
            filesDir.parentFile, filesDir, runDir.parentFile, runDir,
        ).map(File::getPath).distinct().joinToString(" ")
        return "cd ${runDir.path} || exit 1; B=\$(cat $BOOT); i=0; " +
            "while [ \$i -lt 80 ]; do case \"\$(cat laying 2>/dev/null)\" in \"\$B:\"*) sleep 0.1; i=\$((i+1));; *) break;; esac; done; " +
            // Recover an orphaned hostapd left by a killed root helper before launching a new one.
            "H='[h]ostapd .*${runDir.path}/ap/'; P=\$(pgrep -f \"\$H\"); " +
            "if [ -n \"\$P\" ]; then kill \$P 2>/dev/null; i=0; while [ -n \"\$(pgrep -f \"\$H\")\" ] && [ \$i -lt 20 ]; do sleep 0.1; i=\$((i+1)); done; fi; " +
            "/system/bin/wl -i $WLAN scansuppress 0 >/dev/null 2>&1; " +
            "rm -f addressed laid serve.pid hostapd.launched dhcp.sock.ready; mkdir -p ap || exit 1; " +
            "cp hostapd.conf ap/hostapd.conf && chown -R wifi:wifi ap && chmod 700 ap && " +
            // hostapd drops to the wifi user: every directory from the app root to ap/ must
            // be traversable. File contents stay private to the app (and SELinux policy).
            "chmod a+x $traversable && printf '%s:%s' \"\$B\" '$leaseToken' > laying"
    }

    /**
     * Runs detached (not through the process-group runner): heavy iptables/ndc work.
     *
     * A leaked tail from a killed app may still be running when a new lease has already
     * written its own `laying` marker. Every mutation is therefore guarded by this tail's
     * exact boot_id + token, and `laid` is only written while that lease is still current.
     */
    private fun prepareTailCommand(): String =
        "cd ${runDir.path} || exit 0; E=\"\$(cat $BOOT):$leaseToken\"; umask 022; " +
            "[ \"\$(cat laying 2>/dev/null)\" = \"\$E\" ] || exit 0; " +
            "( iptables -w -C INPUT -i $IFACE -j ACCEPT >/dev/null 2>&1 || iptables -w -I INPUT 1 -i $IFACE -j ACCEPT ) && " +
            "( iptables -w -C OUTPUT -o $IFACE -j ACCEPT >/dev/null 2>&1 || iptables -w -I OUTPUT 1 -o $IFACE -j ACCEPT ) && " +
            "( ip6tables -w -C INPUT -i $IFACE -j ACCEPT >/dev/null 2>&1 || ip6tables -w -I INPUT 1 -i $IFACE -j ACCEPT ) && " +
            "( ip6tables -w -C OUTPUT -o $IFACE -j ACCEPT >/dev/null 2>&1 || ip6tables -w -I OUTPUT 1 -o $IFACE -j ACCEPT ) && " +
            "( ndc network interface add local $IFACE >/dev/null 2>&1 || true ) && " +
            "if [ \"\$(cat laying 2>/dev/null)\" = \"\$E\" ]; then " +
            "printf '%s' \"\$E\" > laid; " +
            "[ \"\$(cat laying 2>/dev/null)\" != \"\$E\" ] || rm -f laying; fi"

    private fun claimSessionCommand(): String =
        "cd ${runDir.path} || exit 1; rm -f serve.pid hostapd.launched dhcp.sock.ready; " +
            "printf '%s:%s' \"\$(cat $BOOT)\" '$leaseToken' > session"

    private fun waitCommand(): String =
        "cd ${runDir.path} || exit 0; B=\$(cat $BOOT); S=\$(cat session 2>/dev/null); i=0; " +
            "case \"\$S\" in \"\$B:\"*) while [ \"\$(cat session 2>/dev/null)\" = \"\$S\" ] && [ \$i -lt 40 ]; do sleep 0.2; i=\$((i+1)); done;; " +
            "*-*-*-*-*) rm -f session;; esac; exit 0"

    /** Stop this lease's detached serve shell before teardown, so it cannot race a new lease. */
    private fun stopServeCommand(): String =
        "P=\$(cat serve.pid 2>/dev/null); case \"\$P\" in ''|*[!0-9]*) P=0;; esac; " +
            "case \" \$(pgrep -f '[d]hcp.sock') \" in *\" \$P \"*) " +
            "kill \$P 2>/dev/null; i=0; while [ -d /proc/\$P ] && [ \$i -lt 20 ]; do sleep 0.1; i=\$((i+1)); done; " +
            "[ ! -d /proc/\$P ] || kill -9 \$P 2>/dev/null;; esac; "

    private fun stopCommand(): String =
        "cd ${runDir.path} || exit 1; B=\$(cat $BOOT); " +
            "i=0; while [ \$i -lt 40 ]; do case \"\$(cat laying 2>/dev/null)\" in \"\$B:\"*) sleep 0.2; i=\$((i+1));; *) break;; esac; done; " +
            // Stop DHCP and hostapd first. A live serve supervisor observes DHCP exit and runs
            // its own teardown, so even an interrupted STOP cannot leave hostapd behind.
            "{ ${downCommand()}; } >/dev/null 2>&1; " +
            "P=\$(cat serve.pid 2>/dev/null); case \"\$P\" in ''|*[!0-9]*) P=0;; esac; i=0; " +
            "if [ \$P -gt 1 ]; then while [ -d /proc/\$P ] && [ \$i -lt 40 ]; do sleep 0.05; i=\$((i+1)); done; fi; " +
            stopServeCommand() +
            "{ ${downCommand()}; } >/dev/null 2>&1; " +
            "rm -f session addressed laying laid serve.pid hostapd.launched dhcp.sock.ready"

    private fun downCommand(): String =
        "H='[h]ostapd .*${runDir.path}/ap/'; kill \$(pgrep -f \"\$H\") 2>/dev/null; " +
            "kill \$(pidof pioneer-dhcp) 2>/dev/null; i=0; " +
            "while [ -n \"\$(pgrep -f \"\$H\")\" ] && [ \$i -lt 20 ]; do sleep 0.1; i=\$((i+1)); done; " +
            "while iptables -w -D INPUT -i $IFACE -j ACCEPT 2>/dev/null; do :; done; " +
            "while iptables -w -D OUTPUT -o $IFACE -j ACCEPT 2>/dev/null; do :; done; " +
            "while ip6tables -w -D INPUT -i $IFACE -j ACCEPT 2>/dev/null; do :; done; " +
            "while ip6tables -w -D OUTPUT -o $IFACE -j ACCEPT 2>/dev/null; do :; done; " +
            "ndc network route remove local $IFACE 192.168.50.0/24 2>/dev/null; ndc network route remove local $IFACE fe80::/64 2>/dev/null; " +
            "ndc network interface remove local $IFACE 2>/dev/null; " +
            "ifconfig $IFACE 0.0.0.0 2>/dev/null; ifconfig $IFACE down 2>/dev/null; " +
            "/system/bin/wl -i $WLAN scansuppress 0 >/dev/null 2>&1"

    private fun ifaceUpCommand(): String =
        "[ -e $NET/$WLAN ] || exit 1; /system/bin/wl -i $WLAN scansuppress 1 >/dev/null 2>&1; " +
            "if [ ! -e $NET/$IFACE ]; then N=; for f in $NET/wl0.*; do [ -e \$f ] && N=\${f##*/}; done; " +
            "if [ -z \"\$N\" ]; then /system/bin/wl -i $WLAN interface_create ap >/dev/null 2>&1; " +
            "i=0; while [ -z \"\$N\" ] && [ \$i -lt 20 ]; do sleep 0.1; i=\$((i+1)); for f in $NET/wl0.*; do [ -e \$f ] && N=\${f##*/}; done; done; fi; " +
            "[ -n \"\$N\" ] || exit 1; ip link set \$N down; ip link set \$N name $IFACE || exit 1; fi; " +
            "ifconfig $IFACE down; M=\$(cat $NET/$WLAN/address); ip link set $IFACE address 02:\${M#*:}; [ -e $NET/$IFACE ]"

    /**
     * Keep the literal "hostapd <config>" pair out of the serving shell's own command line:
     * downCommand finds hostapd with `pgrep -f '[h]ostapd .*<runDir>/ap/'`, and an embedded
     * literal command would make that pgrep match and kill the supervisor shell itself.
     */
    private fun hostapdCommand(): String =
        "HP=/system/bin/hw/hostapd; CF=${runDir.path}/ap/hostapd.conf; \$HP -B \$CF >/dev/null 2>&1"

    private fun laidCommand(): String =
        "B=\$(cat $BOOT); E=\"\$B:$leaseToken\"; i=0; " +
            "while [ \"\$(cat laying 2>/dev/null)\" = \"\$E\" ] && " +
            "[ \"\$(cat laid 2>/dev/null)\" != \"\$E\" ] && [ \$i -lt 100 ]; do sleep 0.1; i=\$((i+1)); done; " +
            "[ \"\$(cat laid 2>/dev/null)\" = \"\$E\" ]"

    private fun routesCommand(): String =
        "${laidCommand()} && ifconfig $IFACE $ADDRESS netmask 255.255.255.0 up && " +
            "( ip -4 route show table local_network 2>/dev/null | grep -q '192.168.50.0/24 dev $IFACE' || " +
            "ndc network route add local $IFACE 192.168.50.0/24 ) && " +
            "( ip -6 route show table local_network 2>/dev/null | grep -q 'fe80::/64 dev $IFACE' || " +
            "ndc network route add local $IFACE fe80::/64 )"

    private fun onAirCommand(): String =
        "i=0; while [ \"\$(cat $NET/$IFACE/operstate 2>/dev/null)\" != up ]; do [ \$i -lt 30 ] || exit 1; sleep 0.1; i=\$((i+1)); done"

    /**
     * Hostapd starts at 20 MHz; once it is on air, widen to 40 MHz (149l = 149 + 153) and assign
     * the AP address/routes in parallel. WIDEN can fail (no 40 MHz) without breaking the hotspot:
     * the caller then runs ADDRESS_UP separately.
     */
    private fun widenCommand(): String =
        "cd ${runDir.path} || exit 1; ( ${routesCommand()} && touch addressed ) >/dev/null 2>&1 & B=\$!; ${onAirCommand()}; " +
            "W=\"/system/bin/wl -i $IFACE\"; { \$W bss down; \$W chanspec 149l; \$W bss up; } >/dev/null 2>&1; " +
            "\$W chanspec | grep -q 149l; R=\$?; wait \$B || R=1; exit \$R"

    private fun addressUpCommand(): String =
        "cd ${runDir.path} || exit 1; if [ -e addressed ]; then rm -f addressed; else ${routesCommand()}; fi"

    /** Wait until the detached supervisor has connected DHCP to the app and launched hostapd. */
    private fun awaitServeCommand(): String =
        "cd ${runDir.path} || exit 1; B=\$(cat $BOOT); E=\"\$B:$leaseToken\"; i=0; " +
            "while [ \$i -lt 200 ]; do " +
            "if [ \"\$(cat hostapd.launched 2>/dev/null)\" = \"\$E\" ]; then P=\$(cat serve.pid 2>/dev/null); " +
            "case \"\$P\" in ''|*[!0-9]*) ;; *) kill -0 \$P 2>/dev/null && exit 0;; esac; fi; " +
            "P=\$(cat serve.pid 2>/dev/null); case \"\$P\" in ''|*[!0-9]*) ;; *) kill -0 \$P 2>/dev/null || exit 1;; esac; " +
            "sleep 0.02; i=\$((i+1)); done; exit 1"

    /**
     * Runs detached: DHCP keeps running while the app is alive, then tears hostapd down.
     * The same supervisor also launches hostapd, so there is never a hostapd without an
     * app-socket owner. The session marker is claimed by START and checked before every step;
     * a late script from a cancelled attempt therefore exits without touching a newer lease.
     */
    private fun serveCommand(): String =
        "cd ${runDir.path} || exit 1; B=\$(cat $BOOT); E=\"\$B:$leaseToken\"; P=\$\$; " +
            "[ \"\$(cat session 2>/dev/null)\" = \"\$E\" ] || exit 0; " +
            "rm -f dhcp.sock.ready hostapd.launched; " +
            "printf '%s' \"\$P\" > serve.pid; " +
            "[ \"\$(cat session 2>/dev/null)\" = \"\$E\" ] || { " +
            "[ \"\$(cat serve.pid 2>/dev/null)\" != \"\$P\" ] || rm -f serve.pid; exit 0; }; " +
            "${dhcpBinary.path} $IFACE $ADDRESS $FIRST $POOL $LEASE_SECONDS ${runDir.path}/dhcp.sock >/dev/null 2>&1 & D=\$!; " +
            "i=0; while [ ! -e dhcp.sock.ready ] && kill -0 \$D 2>/dev/null && [ \"\$(cat session 2>/dev/null)\" = \"\$E\" ] && [ \$i -lt 150 ]; do sleep 0.02; i=\$((i+1)); done; " +
            "if [ ! -e dhcp.sock.ready ] || ! kill -0 \$D 2>/dev/null || [ \"\$(cat session 2>/dev/null)\" != \"\$E\" ]; then " +
            "kill \$D 2>/dev/null; wait \$D 2>/dev/null; " +
            "if [ \"\$(cat session 2>/dev/null)\" = \"\$E\" ]; then { ${downCommand()}; } >/dev/null 2>&1; rm -f session addressed laying laid serve.pid hostapd.launched dhcp.sock.ready; " +
            "else [ \"\$(cat serve.pid 2>/dev/null)\" != \"\$P\" ] || rm -f serve.pid hostapd.launched dhcp.sock.ready; fi; exit 0; fi; " +
            "${hostapdCommand()}; H=\$?; " +
            "if [ \$H -ne 0 ]; then kill \$D 2>/dev/null; wait \$D 2>/dev/null; " +
            "if [ \"\$(cat session 2>/dev/null)\" = \"\$E\" ]; then { ${downCommand()}; } >/dev/null 2>&1; rm -f session addressed laying laid serve.pid hostapd.launched dhcp.sock.ready; " +
            "else [ \"\$(cat serve.pid 2>/dev/null)\" != \"\$P\" ] || rm -f serve.pid hostapd.launched dhcp.sock.ready; fi; exit 1; fi; " +
            "printf '%s' \"\$E\" > hostapd.launched; " +
            "wait \$D; " +
            "if [ \"\$(cat session 2>/dev/null)\" = \"\$E\" ]; then " +
            "{ ${downCommand()}; } >/dev/null 2>&1; rm -f session addressed laying laid serve.pid hostapd.launched dhcp.sock.ready; " +
            "else [ \"\$(cat serve.pid 2>/dev/null)\" != \"\$P\" ] || rm -f serve.pid hostapd.launched dhcp.sock.ready; fi"

    private fun firewallCommand(): String =
        "( iptables -w -C INPUT -i $IFACE -j ACCEPT >/dev/null 2>&1 || iptables -w -I INPUT 1 -i $IFACE -j ACCEPT ); " +
            "( iptables -w -C OUTPUT -o $IFACE -j ACCEPT >/dev/null 2>&1 || iptables -w -I OUTPUT 1 -o $IFACE -j ACCEPT ); " +
            "( ip6tables -w -C INPUT -i $IFACE -j ACCEPT >/dev/null 2>&1 || ip6tables -w -I INPUT 1 -i $IFACE -j ACCEPT ); " +
            "( ip6tables -w -C OUTPUT -o $IFACE -j ACCEPT >/dev/null 2>&1 || ip6tables -w -I OUTPUT 1 -o $IFACE -j ACCEPT ); " +
            "ndc network interface add local $IFACE >/dev/null 2>&1 || true; " +
            "ifconfig $IFACE | grep -q '$ADDRESS' || ifconfig $IFACE $ADDRESS netmask 255.255.255.0 up; " +
            "ip -4 route show table local_network 2>/dev/null | grep -q '192.168.50.0/24 dev $IFACE' || ndc network route add local $IFACE 192.168.50.0/24 >/dev/null 2>&1; " +
            "iptables -w -C INPUT -i $IFACE -j ACCEPT >/dev/null 2>&1 && " +
            "iptables -w -C OUTPUT -o $IFACE -j ACCEPT >/dev/null 2>&1 && " +
            "ip6tables -w -C INPUT -i $IFACE -j ACCEPT >/dev/null 2>&1 && " +
            "ip6tables -w -C OUTPUT -o $IFACE -j ACCEPT >/dev/null 2>&1 && " +
            "ifconfig $IFACE | grep -q '$ADDRESS' && ip -4 route show table local_network 2>/dev/null | grep -q '192.168.50.0/24 dev $IFACE'"

    private fun statusCommand(): String =
        "[ -e $NET/$IFACE ] && [ \"\$(cat $NET/$IFACE/operstate 2>/dev/null)\" = up ] && " +
            "[ -n \"\$(pgrep -f '[h]ostapd .*${runDir.path}/ap/')\" ] && ifconfig $IFACE | grep -q '$ADDRESS'"

    // ---------------------------------------------------------------- plumbing

    private fun checkOk(text: String, what: String) {
        check(text.trimEnd().endsWith("[exit=0]")) { "$what failed: ${text.trim().takeLast(400)}" }
    }

    private fun launchDetached(script: String) {
        ProcessBuilder("/system/bin/sh", "-c", script)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .redirectOutput(ProcessBuilder.Redirect.to(File("/dev/null")))
            .redirectErrorStream(true)
            .start()
    }

    private fun sh(command: String, timeoutSeconds: Long = 12, cancellable: Boolean = true): String {
        // The supervisor kills and reaps the entire process group on timeout/cancellation.
        val cancelPath = if (cancellable) cancellation?.path ?: "-" else "-"
        val process = ProcessBuilder(commandRunner.path, (timeoutSeconds * 1000).toString(),
            cancelPath, "/system/bin/sh", command, commandGuard.path, Process.myPid().toString())
            .redirectErrorStream(true).start()
        val text = StringBuilder()
        var truncated = false
        process.inputStream.bufferedReader().use { reader ->
            val chunk = CharArray(2048)
            while (true) {
                val count = reader.read(chunk)
                if (count < 0) break
                val keep = minOf(count, MAX_OUTPUT - text.length)
                if (keep > 0) text.append(chunk, 0, keep)
                if (keep < count) truncated = true
            }
        }
        val exit = process.waitFor()
        return text.toString() + (if (truncated) "\n[OUTPUT_TRUNCATED]" else "") + "\n[exit=$exit]"
    }

    private fun write(output: File, lines: List<String>, result: String) {
        output.parentFile?.mkdirs()
        val text = lines.joinToString("\n") + "\nRESULT: $result\n"
        val temp = File(output.path + ".tmp")
        FileOutputStream(temp).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        runCatching { android.system.Os.chmod(temp.path, 0x180) }
        if (!temp.renameTo(output)) {
            FileOutputStream(output).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        }
        runCatching {
            android.system.Os.chmod(output.path, 0x180)
            android.system.Os.chown(output.path, output.parentFile!!.let { android.system.Os.stat(it.path).st_uid }, -1)
        }
    }
}
