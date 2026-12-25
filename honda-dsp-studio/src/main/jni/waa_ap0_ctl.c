/*
 * Freestanding ARMv7a Linux 3.1.10 nl80211 + ioctl helper for Honda MY16ADA 5 GHz AP (WL18xxQ).
 * Zero external libc/iw/ifconfig dependencies — uses raw ARM EABI syscalls only.
 *
 * Usage:
 *   waa_ap0_ctl version
 *   waa_ap0_ctl add  <ifname> [mac_xx:xx:xx:xx:xx:xx]
 *   waa_ap0_ctl addr <ifname> <ipv4> <netmask>
 *   waa_ap0_ctl del  <ifname>
 *   waa_ap0_ctl fifo <path>
 */

typedef unsigned char      uint8_t;
typedef unsigned short     uint16_t;
typedef unsigned int       uint32_t;
typedef int                int32_t;
typedef unsigned int       size_t;

#define SYS_exit      1
#define SYS_read      3
#define SYS_write     4
#define SYS_open      5
#define SYS_close     6
#define SYS_unlink    10
#define SYS_mknod     14
#define SYS_chmod     15
#define SYS_getpid    20
#define SYS_ioctl     54
#define SYS_socket    281
#define SYS_bind      282
#define SYS_sendto    290
#define SYS_recvfrom  292

#define O_RDONLY        0
#define AF_INET         2
#define AF_NETLINK      16
#define SOCK_DGRAM      2
#define SOCK_RAW        3
#define NETLINK_GENERIC 16

#define NLM_F_REQUEST   0x01
#define NLM_F_ACK       0x04
#define NLMSG_ERROR     2
#define GENL_ID_CTRL    16

#define CTRL_CMD_GETFAMILY    3
#define CTRL_ATTR_FAMILY_ID   1
#define CTRL_ATTR_FAMILY_NAME 2

#define NL80211_CMD_SET_INTERFACE 6
#define NL80211_CMD_NEW_INTERFACE 7
#define NL80211_CMD_DEL_INTERFACE 8

#define NL80211_ATTR_WIPHY    1
#define NL80211_ATTR_IFINDEX  3
#define NL80211_ATTR_IFNAME   4
#define NL80211_ATTR_IFTYPE   5
#define NL80211_IFTYPE_AP     3

#define ARPHRD_ETHER    1
#define IFF_UP          0x0001
#define IFF_RUNNING     0x0040

#define SIOCGIFFLAGS    0x8913
#define SIOCSIFFLAGS    0x8914
#define SIOCSIFADDR     0x8916
#define SIOCSIFNETMASK  0x891C
#define SIOCSIFHWADDR   0x8924
#define SIOCGIFINDEX    0x8933

struct nlmsghdr {
    uint32_t nlmsg_len;
    uint16_t nlmsg_type;
    uint16_t nlmsg_flags;
    uint32_t nlmsg_seq;
    uint32_t nlmsg_pid;
};

struct genlmsghdr {
    uint8_t  cmd;
    uint8_t  version;
    uint16_t reserved;
};

struct nlattr {
    uint16_t nla_len;
    uint16_t nla_type;
};

struct nlmsgerr {
    int32_t         error;
    struct nlmsghdr msg;
};

struct sockaddr_nl {
    uint16_t nl_family;
    uint16_t nl_pad;
    uint32_t nl_pid;
    uint32_t nl_groups;
};

struct sockaddr_in_k {
    uint16_t sin_family;
    uint16_t sin_port;
    uint32_t sin_addr;
    uint8_t  sin_zero[8];
};

struct sockaddr_hw_k {
    uint16_t sa_family;
    uint8_t  sa_data[14];
};

struct ifreq_k {
    char ifr_name[16];
    union {
        struct sockaddr_in_k addr;
        struct sockaddr_hw_k hwaddr;
        uint16_t flags;
        int32_t  ifindex;
        uint8_t  raw[16];
    } u;
};

int c_entry(unsigned long *sp);

__attribute__((section(".text.entry"), naked))
void _start(void) {
    __asm__ volatile(
        "mov r0, sp\n"
        "bl c_entry\n"
        "mov r7, #1\n"
        "svc #0\n"
    );
}

void *memset(void *dst, int c, size_t n) {
    uint8_t *p = (uint8_t *)dst;
    while (n--) *p++ = (uint8_t)c;
    return dst;
}

void *memcpy(void *dst, const void *src, size_t n) {
    uint8_t *d = (uint8_t *)dst;
    const uint8_t *s = (const uint8_t *)src;
    while (n--) *d++ = *s++;
    return dst;
}

uint32_t __aeabi_uidiv(uint32_t num, uint32_t den) {
    uint32_t q = 0, r = 0;
    if (den == 0) return 0;
    for (int i = 31; i >= 0; i--) {
        r = (r << 1) | ((num >> i) & 1u);
        if (r >= den) {
            r -= den;
            q |= (1u << i);
        }
    }
    return q;
}

static int sys_read(int fd, void *buf, size_t len) {
    register int r0 __asm__("r0") = fd;
    register int r1 __asm__("r1") = (int)buf;
    register int r2 __asm__("r2") = (int)len;
    register int r7 __asm__("r7") = SYS_read;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_write(int fd, const void *buf, size_t len) {
    register int r0 __asm__("r0") = fd;
    register int r1 __asm__("r1") = (int)buf;
    register int r2 __asm__("r2") = (int)len;
    register int r7 __asm__("r7") = SYS_write;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_open(const char *path, int flags) {
    register int r0 __asm__("r0") = (int)path;
    register int r1 __asm__("r1") = flags;
    register int r2 __asm__("r2") = 0;
    register int r7 __asm__("r7") = SYS_open;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_close(int fd) {
    register int r0 __asm__("r0") = fd;
    register int r7 __asm__("r7") = SYS_close;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r7) : "memory");
    return r0;
}

static int sys_unlink(const char *path) {
    register int r0 __asm__("r0") = (int)path;
    register int r7 __asm__("r7") = SYS_unlink;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r7) : "memory");
    return r0;
}

static int sys_mknod(const char *path, int mode, int dev) {
    register int r0 __asm__("r0") = (int)path;
    register int r1 __asm__("r1") = mode;
    register int r2 __asm__("r2") = dev;
    register int r7 __asm__("r7") = SYS_mknod;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_chmod(const char *path, int mode) {
    register int r0 __asm__("r0") = (int)path;
    register int r1 __asm__("r1") = mode;
    register int r7 __asm__("r7") = SYS_chmod;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r7) : "memory");
    return r0;
}

static int sys_getpid(void) {
    register int r0 __asm__("r0");
    register int r7 __asm__("r7") = SYS_getpid;
    __asm__ volatile("svc #0" : "=r"(r0) : "r"(r7) : "memory");
    return r0;
}

static int sys_ioctl(int fd, unsigned long req, void *arg) {
    register int r0 __asm__("r0") = fd;
    register int r1 __asm__("r1") = (int)req;
    register int r2 __asm__("r2") = (int)arg;
    register int r7 __asm__("r7") = SYS_ioctl;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_socket(int domain, int type, int proto) {
    register int r0 __asm__("r0") = domain;
    register int r1 __asm__("r1") = type;
    register int r2 __asm__("r2") = proto;
    register int r7 __asm__("r7") = SYS_socket;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_bind(int fd, const void *addr, uint32_t len) {
    register int r0 __asm__("r0") = fd;
    register int r1 __asm__("r1") = (int)addr;
    register int r2 __asm__("r2") = (int)len;
    register int r7 __asm__("r7") = SYS_bind;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_sendto(int fd, const void *buf, size_t len, int flags, const void *addr, uint32_t alen) {
    register int r0 __asm__("r0") = fd;
    register int r1 __asm__("r1") = (int)buf;
    register int r2 __asm__("r2") = (int)len;
    register int r3 __asm__("r3") = flags;
    register int r4 __asm__("r4") = (int)addr;
    register int r5 __asm__("r5") = (int)alen;
    register int r7 __asm__("r7") = SYS_sendto;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r3), "r"(r4), "r"(r5), "r"(r7) : "memory");
    return r0;
}

static int sys_recvfrom(int fd, void *buf, size_t len, int flags, void *addr, uint32_t *alen) {
    register int r0 __asm__("r0") = fd;
    register int r1 __asm__("r1") = (int)buf;
    register int r2 __asm__("r2") = (int)len;
    register int r3 __asm__("r3") = flags;
    register int r4 __asm__("r4") = (int)addr;
    register int r5 __asm__("r5") = (int)alen;
    register int r7 __asm__("r7") = SYS_recvfrom;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r3), "r"(r4), "r"(r5), "r"(r7) : "memory");
    return r0;
}

static size_t my_strlen(const char *s) {
    size_t n = 0;
    while (s[n]) n++;
    return n;
}

static int my_streq(const char *a, const char *b) {
    while (*a && *b) {
        if (*a != *b) return 0;
        a++; b++;
    }
    return (*a == 0 && *b == 0);
}

static void puts_fd(int fd, const char *s) {
    sys_write(fd, s, my_strlen(s));
}

static void put_int(int fd, int v) {
    char buf[16];
    int i = 0;
    uint32_t u;
    if (v < 0) {
        puts_fd(fd, "-");
        u = (uint32_t)(-v);
    } else {
        u = (uint32_t)v;
    }
    if (u == 0) {
        puts_fd(fd, "0");
        return;
    }
    while (u > 0) {
        uint32_t q = 0;
        uint32_t r = u;
        while (r >= 10) { r -= 10; q++; }
        buf[i++] = (char)('0' + r);
        u = q;
    }
    while (i > 0) {
        sys_write(fd, &buf[--i], 1);
    }
}

static int hex_nibble(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

static int parse_mac(const char *s, uint8_t out[6]) {
    int idx = 0;
    while (*s && idx < 6) {
        if (*s == ':' || *s == '-') { s++; continue; }
        int hi = hex_nibble(s[0]);
        int lo = hex_nibble(s[1]);
        if (hi < 0 || lo < 0) return -1;
        out[idx++] = (uint8_t)((hi << 4) | lo);
        s += 2;
    }
    return (idx == 6) ? 0 : -1;
}

static int parse_ipv4(const char *s, uint32_t *out_net_order) {
    uint8_t b[4];
    int part = 0;
    uint32_t cur = 0;
    int digits = 0;
    while (1) {
        char c = *s;
        if (c >= '0' && c <= '9') {
            cur = cur * 10u + (uint32_t)(c - '0');
            if (cur > 255u) return -1;
            digits++;
        } else if (c == '.' || c == '\0') {
            if (digits == 0 || part >= 4) return -1;
            b[part++] = (uint8_t)cur;
            cur = 0;
            digits = 0;
            if (c == '\0') break;
        } else {
            return -1;
        }
        s++;
    }
    if (part != 4) return -1;
    *out_net_order = ((uint32_t)b[0]) | ((uint32_t)b[1] << 8) |
                     ((uint32_t)b[2] << 16) | ((uint32_t)b[3] << 24);
    return 0;
}

static uint32_t align4(uint32_t n) {
    return (n + 3u) & ~3u;
}

static uint32_t nl_put_attr(uint8_t *buf, uint32_t off, uint16_t type, const void *data, uint16_t len) {
    struct nlattr *a = (struct nlattr *)(buf + off);
    uint32_t tot = align4((uint32_t)(4u + len));
    memset(buf + off, 0, tot);
    a->nla_len = (uint16_t)(4u + len);
    a->nla_type = type;
    memcpy(buf + off + 4u, data, len);
    return off + tot;
}

static int nl_open(uint32_t *out_pid) {
    int fd = sys_socket(AF_NETLINK, SOCK_RAW, NETLINK_GENERIC);
    if (fd < 0) return fd;
    struct sockaddr_nl sa;
    memset(&sa, 0, sizeof(sa));
    sa.nl_family = AF_NETLINK;
    sa.nl_pid = (uint32_t)sys_getpid();
    int r = sys_bind(fd, &sa, sizeof(sa));
    if (r < 0) {
        sys_close(fd);
        return r;
    }
    *out_pid = sa.nl_pid;
    return fd;
}

static int nl_tx_rx(int fd, uint8_t *tx, uint32_t tx_len, uint8_t *rx, uint32_t rx_cap) {
    struct sockaddr_nl dst;
    memset(&dst, 0, sizeof(dst));
    dst.nl_family = AF_NETLINK;
    int s = sys_sendto(fd, tx, tx_len, 0, &dst, sizeof(dst));
    if (s < 0) return s;
    return sys_recvfrom(fd, rx, rx_cap, 0, (void *)0, (uint32_t *)0);
}

static int nl_get_nl80211_family(int fd, uint32_t pid) {
    uint8_t tx[128];
    uint8_t rx[1024];
    memset(tx, 0, sizeof(tx));

    struct nlmsghdr *nlh = (struct nlmsghdr *)tx;
    struct genlmsghdr *gh = (struct genlmsghdr *)(tx + 16);
    nlh->nlmsg_type = GENL_ID_CTRL;
    nlh->nlmsg_flags = NLM_F_REQUEST;
    nlh->nlmsg_seq = 1;
    nlh->nlmsg_pid = pid;
    gh->cmd = CTRL_CMD_GETFAMILY;
    gh->version = 1;

    uint32_t off = 20;
    const char fam[] = "nl80211";
    off = nl_put_attr(tx, off, CTRL_ATTR_FAMILY_NAME, fam, (uint16_t)sizeof(fam));
    nlh->nlmsg_len = off;

    int n = nl_tx_rx(fd, tx, off, rx, sizeof(rx));
    if (n < 20) return -1;

    struct nlmsghdr *rnl = (struct nlmsghdr *)rx;
    if (rnl->nlmsg_type == NLMSG_ERROR) {
        struct nlmsgerr *err = (struct nlmsgerr *)(rx + 16);
        return err->error ? err->error : -1;
    }

    uint32_t pos = 20;
    uint32_t end = rnl->nlmsg_len;
    if (end > (uint32_t)n) end = (uint32_t)n;
    while (pos + 4u <= end) {
        struct nlattr *a = (struct nlattr *)(rx + pos);
        if (a->nla_len < 4u) break;
        if ((a->nla_type & 0x3FFF) == CTRL_ATTR_FAMILY_ID && a->nla_len >= 6u) {
            uint16_t fid = 0;
            memcpy(&fid, rx + pos + 4u, 2u);
            return (int)fid;
        }
        pos += align4(a->nla_len);
    }
    return -2;
}

static int nl_check_ack(uint8_t *rx, int n) {
    if (n < 20) return -5;
    struct nlmsghdr *rnl = (struct nlmsghdr *)rx;
    if (rnl->nlmsg_type == NLMSG_ERROR) {
        struct nlmsgerr *err = (struct nlmsgerr *)(rx + 16);
        return err->error;
    }
    return 0;
}

static int get_ifindex(const char *ifname) {
    int s = sys_socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) return -1;
    struct ifreq_k ifr;
    memset(&ifr, 0, sizeof(ifr));
    size_t ln = my_strlen(ifname);
    if (ln > 15) ln = 15;
    memcpy(ifr.ifr_name, ifname, ln);
    int r = sys_ioctl(s, SIOCGIFINDEX, &ifr);
    sys_close(s);
    return (r < 0) ? -1 : ifr.u.ifindex;
}

static int set_if_up(const char *ifname, int up) {
    int s = sys_socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) return s;
    struct ifreq_k ifr;
    memset(&ifr, 0, sizeof(ifr));
    size_t ln = my_strlen(ifname);
    if (ln > 15) ln = 15;
    memcpy(ifr.ifr_name, ifname, ln);
    int r = sys_ioctl(s, SIOCGIFFLAGS, &ifr);
    if (r == 0) {
        if (up) {
            ifr.u.flags |= (IFF_UP | IFF_RUNNING);
        } else {
            ifr.u.flags &= (uint16_t)(~IFF_UP);
        }
        r = sys_ioctl(s, SIOCSIFFLAGS, &ifr);
    }
    sys_close(s);
    return r;
}

static int set_if_mac(const char *ifname, const uint8_t mac[6]) {
    int s = sys_socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) return s;
    struct ifreq_k ifr;
    memset(&ifr, 0, sizeof(ifr));
    size_t ln = my_strlen(ifname);
    if (ln > 15) ln = 15;
    memcpy(ifr.ifr_name, ifname, ln);
    ifr.u.hwaddr.sa_family = ARPHRD_ETHER;
    memcpy(ifr.u.hwaddr.sa_data, mac, 6);
    int r = sys_ioctl(s, SIOCSIFHWADDR, &ifr);
    sys_close(s);
    return r;
}

static int set_if_addr(const char *ifname, uint32_t ip, uint32_t mask) {
    int s = sys_socket(AF_INET, SOCK_DGRAM, 0);
    if (s < 0) return s;
    struct ifreq_k ifr;
    size_t ln = my_strlen(ifname);
    if (ln > 15) ln = 15;

    memset(&ifr, 0, sizeof(ifr));
    memcpy(ifr.ifr_name, ifname, ln);
    ifr.u.addr.sin_family = AF_INET;
    ifr.u.addr.sin_addr = ip;
    int r = sys_ioctl(s, SIOCSIFADDR, &ifr);
    if (r < 0) { sys_close(s); return r; }

    memset(&ifr, 0, sizeof(ifr));
    memcpy(ifr.ifr_name, ifname, ln);
    ifr.u.addr.sin_family = AF_INET;
    ifr.u.addr.sin_addr = mask;
    r = sys_ioctl(s, SIOCSIFNETMASK, &ifr);
    if (r < 0) { sys_close(s); return r; }

    sys_close(s);
    return set_if_up(ifname, 1);
}

static uint32_t read_phy0_index(void) {
    int fd = sys_open("/sys/class/ieee80211/phy0/index", O_RDONLY);
    if (fd < 0) return 0;
    char buf[16];
    int n = sys_read(fd, buf, sizeof(buf) - 1);
    sys_close(fd);
    if (n <= 0) return 0;
    buf[n] = '\0';
    uint32_t v = 0;
    for (int i = 0; i < n; i++) {
        if (buf[i] >= '0' && buf[i] <= '9') {
            v = v * 10u + (uint32_t)(buf[i] - '0');
        } else {
            break;
        }
    }
    return v;
}

static int nl_del_if(int fd, uint32_t pid, int fam_id, int ifindex) {
    uint8_t tx[128];
    uint8_t rx[512];
    memset(tx, 0, sizeof(tx));
    struct nlmsghdr *nlh = (struct nlmsghdr *)tx;
    struct genlmsghdr *gh = (struct genlmsghdr *)(tx + 16);
    nlh->nlmsg_type = (uint16_t)fam_id;
    nlh->nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK;
    nlh->nlmsg_seq = 2;
    nlh->nlmsg_pid = pid;
    gh->cmd = NL80211_CMD_DEL_INTERFACE;
    gh->version = 1;

    uint32_t off = 20;
    uint32_t idx_u32 = (uint32_t)ifindex;
    off = nl_put_attr(tx, off, NL80211_ATTR_IFINDEX, &idx_u32, 4u);
    nlh->nlmsg_len = off;

    int n = nl_tx_rx(fd, tx, off, rx, sizeof(rx));
    return nl_check_ack(rx, n);
}

static int nl_add_ap_if(int fd, uint32_t pid, int fam_id, uint32_t wiphy, const char *ifname) {
    uint8_t tx[256];
    uint8_t rx[1024];
    memset(tx, 0, sizeof(tx));
    struct nlmsghdr *nlh = (struct nlmsghdr *)tx;
    struct genlmsghdr *gh = (struct genlmsghdr *)(tx + 16);
    nlh->nlmsg_type = (uint16_t)fam_id;
    nlh->nlmsg_flags = NLM_F_REQUEST | NLM_F_ACK;
    nlh->nlmsg_seq = 3;
    nlh->nlmsg_pid = pid;
    gh->cmd = NL80211_CMD_NEW_INTERFACE;
    gh->version = 1;

    uint32_t off = 20;
    uint32_t iftype = NL80211_IFTYPE_AP;
    off = nl_put_attr(tx, off, NL80211_ATTR_WIPHY, &wiphy, 4u);
    off = nl_put_attr(tx, off, NL80211_ATTR_IFNAME, ifname, (uint16_t)(my_strlen(ifname) + 1u));
    off = nl_put_attr(tx, off, NL80211_ATTR_IFTYPE, &iftype, 4u);
    nlh->nlmsg_len = off;

    int n = nl_tx_rx(fd, tx, off, rx, sizeof(rx));
    return nl_check_ack(rx, n);
}

int c_entry(unsigned long *sp) {
    int argc = (int)sp[0];
    char **argv = (char **)(sp + 1);

    if (argc < 2 || my_streq(argv[1], "version")) {
        puts_fd(1, "WAA_AP0_CTL_OK v1\n");
        return 0;
    }

    if (my_streq(argv[1], "add") && argc >= 3) {
        const char *ifname = argv[2];
        uint32_t pid = 0;
        int nlfd = nl_open(&pid);
        if (nlfd < 0) {
            puts_fd(1, "AP0_ERR nl_open="); put_int(1, nlfd); puts_fd(1, "\n");
            return 1;
        }
        int fam = nl_get_nl80211_family(nlfd, pid);
        if (fam < 0) {
            puts_fd(1, "AP0_ERR nl80211_fam="); put_int(1, fam); puts_fd(1, "\n");
            sys_close(nlfd);
            return 2;
        }

        int old_idx = get_ifindex(ifname);
        if (old_idx > 0) {
            set_if_up(ifname, 0);
            nl_del_if(nlfd, pid, fam, old_idx);
        }

        uint32_t phy_idx = read_phy0_index();
        int rc = nl_add_ap_if(nlfd, pid, fam, phy_idx, ifname);
        sys_close(nlfd);
        if (rc < 0) {
            puts_fd(1, "AP0_ERR new_if="); put_int(1, rc); puts_fd(1, "\n");
            return 3;
        }

        int mac_rc = 0;
        if (argc >= 4 && !my_streq(argv[3], "none")) {
            uint8_t mac[6];
            if (parse_mac(argv[3], mac) == 0) {
                set_if_up(ifname, 0);
                mac_rc = set_if_mac(ifname, mac);
            }
        }

        int new_idx = get_ifindex(ifname);
        puts_fd(1, "AP0_ADD_OK if="); puts_fd(1, ifname);
        puts_fd(1, " idx="); put_int(1, new_idx);
        puts_fd(1, " mac_rc="); put_int(1, mac_rc);
        puts_fd(1, "\n");
        return 0;
    }

    if (my_streq(argv[1], "addr") && argc >= 5) {
        const char *ifname = argv[2];
        uint32_t ip = 0, mask = 0;
        if (parse_ipv4(argv[3], &ip) != 0 || parse_ipv4(argv[4], &mask) != 0) {
            puts_fd(1, "AP0_ERR bad_ip\n");
            return 4;
        }
        int rc = set_if_addr(ifname, ip, mask);
        if (rc < 0) {
            puts_fd(1, "AP0_ERR addr="); put_int(1, rc); puts_fd(1, "\n");
            return 5;
        }
        puts_fd(1, "AP0_ADDR_OK "); puts_fd(1, ifname);
        puts_fd(1, " "); puts_fd(1, argv[3]); puts_fd(1, "\n");
        return 0;
    }

    if (my_streq(argv[1], "del") && argc >= 3) {
        const char *ifname = argv[2];
        int idx = get_ifindex(ifname);
        if (idx <= 0) {
            puts_fd(1, "AP0_DEL_OK already_gone\n");
            return 0;
        }
        set_if_up(ifname, 0);
        uint32_t pid = 0;
        int nlfd = nl_open(&pid);
        if (nlfd < 0) return 1;
        int fam = nl_get_nl80211_family(nlfd, pid);
        int rc = (fam >= 0) ? nl_del_if(nlfd, pid, fam, idx) : fam;
        sys_close(nlfd);
        puts_fd(1, "AP0_DEL_OK rc="); put_int(1, rc); puts_fd(1, "\n");
        return 0;
    }

    if (my_streq(argv[1], "fifo") && argc >= 3) {
        const char *fpath = argv[2];
        sys_unlink(fpath);
        int rc = sys_mknod(fpath, 0010666, 0);
        if (rc < 0) {
            puts_fd(1, "AP0_ERR fifo="); put_int(1, rc); puts_fd(1, "\n");
            return 6;
        }
        sys_chmod(fpath, 0666);
        puts_fd(1, "AP0_FIFO_OK "); puts_fd(1, fpath); puts_fd(1, "\n");
        return 0;
    }

    puts_fd(1, "AP0_ERR usage\n");
    return 10;
}
