/*
 * Minimal DHCP server for the Pioneer CarPlay hotspot (bcm1).
 *
 * Usage: pioneer-dhcp <iface> <server-ip> <first-ip> <pool-size> <lease-seconds> <app-unix-socket>
 *
 * - Answers DISCOVER/REQUEST for the AP interface only; no gateway/DNS options are advertised so
 *   the iPhone keeps using its own cellular data for everything outside 192.168.50.0/24.
 * - Addresses are sticky per MAC (FNV hash -> linear probe) so an iPhone that re-joins the same
 *   hotspot after a restart gets the address it was already using.
 * - Connects back to the app's unix socket before serving: every ACK is written as a single line
 *   ("A <ip> <mac> <host>"). When the app goes away the socket closes and this process exits, so
 *   the supervisor script that started it tears hostapd and the firewall rules down with it.
 *
 * Adapted from camryplay's DHCP server (app/src/main/jni/dhcp.c, PolyForm Noncommercial 1.0.0)
 * for DiPlay; the original project and DiPlay share the same target head unit.
 */
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define MAX_LEASES 200
#define OFFER_HOLD 10 /* seconds an OFFER is reserved before the REQUEST arrives */

enum { DISCOVER = 1, OFFER = 2, REQUEST = 3, DECLINE = 4, ACK = 5, NAK = 6, RELEASE = 7 };

struct lease {
    uint8_t mac[6];
    uint8_t used;
    int64_t expires;
};

struct pool {
    uint32_t server; /* our address, host byte order */
    uint32_t first;
    int count;
    uint32_t secs;
    struct lease l[MAX_LEASES];
};

struct result {
    int type; /* OFFER / ACK / NAK; 0 = no reply */
    uint32_t ip;
    uint32_t dest; /* unicast target; 0 = broadcast */
    uint8_t mac[6];
    char host[64];
};

static uint32_t rd32(const uint8_t *p) {
    return (uint32_t)p[0] << 24 | (uint32_t)p[1] << 16 | (uint32_t)p[2] << 8 | p[3];
}

static void wr32(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v >> 24), p[1] = (uint8_t)(v >> 16), p[2] = (uint8_t)(v >> 8), p[3] = (uint8_t)v;
}

static int owner(const struct pool *p, const uint8_t *mac) {
    for (int i = 0; i < p->count; i++)
        if (p->l[i].used && !memcmp(p->l[i].mac, mac, 6)) return i;
    return -1;
}

static int home(const struct pool *p, const uint8_t *mac) {
    uint32_t h = 2166136261u;
    for (int i = 0; i < 6; i++) h = (h ^ mac[i]) * 16777619u;
    return (int)((h ^ (h >> 16)) % (uint32_t)p->count);
}

static int is_free(const struct pool *p, int i, int64_t now) {
    return !p->l[i].used || p->l[i].expires <= now;
}

static int slot(const struct pool *p, const uint8_t *mac, int64_t now) {
    int at = owner(p, mac);
    if (at >= 0) return at;
    at = home(p, mac);
    for (int i = 0; i < p->count; i++, at = (at + 1) % p->count)
        if (is_free(p, at, now)) return at;
    return -1;
}

static void take(struct pool *p, int i, const uint8_t *mac, int64_t expires) {
    int old = owner(p, mac);
    if (old >= 0 && old != i) p->l[old].used = 0;
    memcpy(p->l[i].mac, mac, 6);
    p->l[i].used = 1;
    p->l[i].expires = expires;
}

static uint8_t *opt(uint8_t *o, int code, int len, uint32_t v) {
    *o++ = (uint8_t)code, *o++ = (uint8_t)len;
    if (len == 1) *o++ = (uint8_t)v;
    else wr32(o, v), o += 4;
    return o;
}

/* Handles one received packet; writes a reply (at least 300 bytes) into out. */
static int dhcp_handle(struct pool *p, const uint8_t *in, int n, uint8_t *out, int64_t now, struct result *res) {
    memset(res, 0, sizeof *res);
    if (n < 240 || in[0] != 1 || in[1] != 1 || in[2] != 6) return 0;
    if (in[236] != 99 || in[237] != 130 || in[238] != 83 || in[239] != 99) return 0;
    if (rd32(in + 24) != 0) return 0; /* relays are not used on this link */

    int type = 0, has_id = 0;
    uint32_t want = 0, id = 0;
    for (int i = 240; i < n;) {
        int code = in[i];
        if (code == 255) break;
        if (code == 0) {
            i++;
            continue;
        }
        if (i + 2 > n) return 0;
        int len = in[i + 1];
        const uint8_t *v = in + i + 2;
        if (i + 2 + len > n) return 0;
        if (code == 53 && len == 1) type = v[0];
        else if (code == 50 && len == 4) want = rd32(v);
        else if (code == 54 && len == 4) id = rd32(v), has_id = 1;
        else if (code == 12) {
            int k = len < 63 ? len : 63;
            for (int j = 0; j < k; j++) res->host[j] = (char)(v[j] < 0x20 || v[j] == 0x7f ? '_' : v[j]);
            res->host[k] = 0;
        }
        i += 2 + len;
    }

    const uint8_t *mac = in + 28;
    uint32_t ciaddr = rd32(in + 12);
    int idx = -1, reply = 0;

    if (type == DISCOVER) {
        idx = slot(p, mac, now);
        if (idx < 0) return 0;
        if (is_free(p, idx, now)) take(p, idx, mac, now + OFFER_HOLD);
        reply = OFFER;
    } else if (type == REQUEST) {
        if (has_id && id != p->server) {
            idx = owner(p, mac);
            if (idx >= 0) p->l[idx].used = 0;
            return 0;
        }
        if (!want) want = ciaddr;
        if (want >= p->first && want - p->first < (uint32_t)p->count) {
            idx = (int)(want - p->first);
            if (owner(p, mac) != idx && !is_free(p, idx, now)) idx = -1;
            else if (!has_id && !ciaddr && idx != slot(p, mac, now)) idx = -1;
        }
        if (idx >= 0) {
            take(p, idx, mac, now + p->secs);
            reply = ACK;
        } else {
            reply = NAK;
        }
    } else if (type == RELEASE || type == DECLINE) {
        idx = owner(p, mac);
        if (idx >= 0) p->l[idx].used = 0;
        return 0;
    } else {
        return 0;
    }

    memset(out, 0, 300);
    out[0] = 2, out[1] = 1, out[2] = 6;
    memcpy(out + 4, in + 4, 4);    /* xid */
    memcpy(out + 10, in + 10, 2);  /* flags */
    memcpy(out + 28, in + 28, 16); /* chaddr */
    out[236] = 99, out[237] = 130, out[238] = 83, out[239] = 99;
    uint8_t *o = out + 240;
    o = opt(o, 53, 1, (uint32_t)reply);
    o = opt(o, 54, 4, p->server);
    if (reply != NAK) {
        uint32_t ip = p->first + (uint32_t)idx;
        if (reply == ACK) memcpy(out + 12, in + 12, 4);
        wr32(out + 16, ip);
        o = opt(o, 51, 4, p->secs);
        o = opt(o, 58, 4, p->secs / 2);
        o = opt(o, 59, 4, p->secs / 8 * 7);
        o = opt(o, 1, 4, 0xffffff00);
        res->ip = ip;
        if (ciaddr == ip || !(in[10] & 0x80)) res->dest = ip;
    }
    *o++ = 255;
    res->type = reply;
    memcpy(res->mac, mac, 6);
    return 300;
}

#ifndef DHCP_TEST

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <net/if.h>
#include <net/if_arp.h>
#include <netinet/in.h>
#include <poll.h>
#include <signal.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

static void die(const char *what) {
    fprintf(stderr, "dhcp: %s: %s\n", what, strerror(errno));
    exit(1);
}

static uint32_t addr(const char *s) {
    struct in_addr a;
    if (inet_pton(AF_INET, s, &a) != 1) {
        fprintf(stderr, "dhcp: bad address: %s\n", s);
        exit(2);
    }
    return ntohl(a.s_addr);
}

int main(int argc, char **argv) {
    if (argc != 7) {
        fprintf(stderr, "usage: %s <iface> <server> <first> <count> <seconds> <socket>\n", argv[0]);
        return 2;
    }
    static struct pool p;
    p.server = addr(argv[2]);
    p.first = addr(argv[3]);
    p.count = atoi(argv[4]);
    p.secs = (uint32_t)atoi(argv[5]);
    if (p.count < 1 || p.count > MAX_LEASES || p.secs < 60) {
        fprintf(stderr, "dhcp: count must be 1-%d and lease at least 60 seconds\n", MAX_LEASES);
        return 2;
    }
    signal(SIGPIPE, SIG_IGN);

    struct sockaddr_un un = {.sun_family = AF_UNIX};
    if (strlen(argv[6]) >= sizeof un.sun_path) return 2;
    strcpy(un.sun_path, argv[6]);

    /* Bind the DHCP socket before telling the app we are ready, so a successful accept
     * means the server can answer packets immediately. */
    int s = socket(AF_INET, SOCK_DGRAM | SOCK_CLOEXEC, 0);
    int on = 1;
    if (s < 0) die("socket");
    setsockopt(s, SOL_SOCKET, SO_REUSEADDR, &on, sizeof on);
    if (setsockopt(s, SOL_SOCKET, SO_BROADCAST, &on, sizeof on) < 0) die("SO_BROADCAST");
    if (setsockopt(s, SOL_SOCKET, SO_BINDTODEVICE, argv[1], (socklen_t)strlen(argv[1]) + 1) < 0) die("SO_BINDTODEVICE");
    struct sockaddr_in me = {.sin_family = AF_INET, .sin_port = htons(67)};
    if (bind(s, (struct sockaddr *)&me, sizeof me) < 0) die("bind port 67");

    /* Connect to the app last: without it there is nobody to report leases to, and the app
     * closing this connection is what tears the hotspot down. */
    int app = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (app < 0 || connect(app, (struct sockaddr *)&un, sizeof un) < 0) die("connect app");

    /* The supervisor waits for this marker before starting hostapd, so hostapd is only
     * launched after the DHCP socket is bound and the app has accepted our connection. */
    char ready_path[sizeof un.sun_path + 7];
    int ready_len = snprintf(ready_path, sizeof ready_path, "%s.ready", argv[6]);
    if (ready_len < 0 || (size_t)ready_len >= sizeof ready_path) return 2;
    int ready = open(ready_path, O_WRONLY | O_CREAT | O_TRUNC | O_CLOEXEC, 0600);
    if (ready < 0) die("create ready marker");
    close(ready);

    struct pollfd fds[2] = {{.fd = s, .events = POLLIN}, {.fd = app, .events = POLLIN}};
    uint8_t in[1500], out[300];
    char line[160];
    for (;;) {
        if (poll(fds, 2, -1) < 0) {
            if (errno == EINTR) continue;
            die("poll");
        }
        /* The app never writes here; readable means it is gone. */
        if (fds[1].revents) { unlink(ready_path); return 0; }
        if (!(fds[0].revents & POLLIN)) continue;
        ssize_t got = recv(s, in, sizeof in, 0);
        if (got <= 0) continue;
        struct timespec ts;
        clock_gettime(CLOCK_BOOTTIME, &ts);
        struct result r;
        int len = dhcp_handle(&p, in, (int)got, out, ts.tv_sec, &r);
        if (!len) continue;
        struct sockaddr_in to = {.sin_family = AF_INET, .sin_port = htons(68)};
        to.sin_addr.s_addr = INADDR_BROADCAST;
        if (r.dest) {
            /* The phone has no address yet; seed the kernel ARP table before unicasting. */
            struct arpreq q;
            memset(&q, 0, sizeof q);
            q.arp_flags = ATF_COM;
            struct sockaddr_in *pa = (struct sockaddr_in *)&q.arp_pa;
            pa->sin_family = AF_INET;
            pa->sin_addr.s_addr = htonl(r.dest);
            q.arp_ha.sa_family = ARPHRD_ETHER;
            memcpy(q.arp_ha.sa_data, r.mac, 6);
            strncpy(q.arp_dev, argv[1], sizeof q.arp_dev - 1);
            if (ioctl(s, SIOCSARP, &q) == 0) to.sin_addr = pa->sin_addr;
        }
        sendto(s, out, (size_t)len, 0, (struct sockaddr *)&to, sizeof to);
        if (r.type == ACK) {
            int k = snprintf(line, sizeof line, "A %u.%u.%u.%u %02x:%02x:%02x:%02x:%02x:%02x %s\n",
                             r.ip >> 24, (r.ip >> 16) & 255, (r.ip >> 8) & 255, r.ip & 255,
                             r.mac[0], r.mac[1], r.mac[2], r.mac[3], r.mac[4], r.mac[5], r.host);
            if (k <= 0 || write(app, line, (size_t)k) < 0) { unlink(ready_path); return 0; }
        }
    }
}

#endif
