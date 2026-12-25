/*
 * Clean-room Apple MFi 2.0C /dev/i2c-2 @ 0x10 Hardware Probe & Challenge Signer
 * Target: Honda MY16ADA (NVIDIA Tegra 3 ARMv7a Linux 3.1.10, freestanding EABI)
 * Zero external libc dependencies — uses raw ARM EABI syscalls only.
 */

typedef unsigned char uint8_t;
typedef unsigned short uint16_t;
typedef unsigned int uint32_t;

#define SYS_exit      1
#define SYS_read      3
#define SYS_write     4
#define SYS_open      5
#define SYS_close     6
#define SYS_ioctl     54
#define SYS_nanosleep 162

#define O_RDWR          2
#define I2C_SLAVE       0x0703
#define I2C_SLAVE_FORCE 0x0706
#define MFI_SLAVE_ADDR  0x10

struct k_timespec {
    long tv_sec;
    long tv_nsec;
};

__attribute__((section(".text.entry"), naked))
void _start(void) {
    __asm__ volatile(
        "mov r0, sp\n"
        "bl c_entry\n"
        "mov r7, #1\n"
        "svc #0\n"
    );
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

static int sys_read(int fd, void *buf, int len) {
    register int r0 __asm__("r0") = fd;
    register void *r1 __asm__("r1") = buf;
    register int r2 __asm__("r2") = len;
    register int r7 __asm__("r7") = SYS_read;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_write(int fd, const void *buf, int len) {
    register int r0 __asm__("r0") = fd;
    register const void *r1 __asm__("r1") = buf;
    register int r2 __asm__("r2") = len;
    register int r7 __asm__("r7") = SYS_write;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static int sys_ioctl(int fd, unsigned long req, unsigned long arg) {
    register int r0 __asm__("r0") = fd;
    register unsigned long r1 __asm__("r1") = req;
    register unsigned long r2 __asm__("r2") = arg;
    register int r7 __asm__("r7") = SYS_ioctl;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r2), "r"(r7) : "memory");
    return r0;
}

static void sleep_ms(int ms) {
    struct k_timespec ts;
    ts.tv_sec = 0;
    ts.tv_nsec = (long)ms * 1000000L;
    register struct k_timespec *r0 __asm__("r0") = &ts;
    register struct k_timespec *r1 __asm__("r1") = 0;
    register int r7 __asm__("r7") = SYS_nanosleep;
    __asm__ volatile("svc #0" : "+r"(r0) : "r"(r1), "r"(r7) : "memory");
}

static int s_len(const char *s) {
    int n = 0;
    while (s[n]) n++;
    return n;
}

static void out_str(const char *s) {
    sys_write(1, s, s_len(s));
}

static void out_hex(const uint8_t *buf, int len) {
    static const char hc[] = "0123456789abcdef";
    char line[128];
    int pos = 0;
    for (int i = 0; i < len; i++) {
        line[pos++] = hc[(buf[i] >> 4) & 0xF];
        line[pos++] = hc[buf[i] & 0xF];
        if (pos >= 120) {
            sys_write(1, line, pos);
            pos = 0;
        }
    }
    if (pos > 0) sys_write(1, line, pos);
}

static void out_u32(uint32_t v) {
    static const uint32_t pow10[10] = {
        1000000000u, 100000000u, 10000000u, 1000000u, 100000u,
        10000u, 1000u, 100u, 10u, 1u
    };
    char buf[12];
    int len = 0;
    int started = 0;
    if (v == 0) {
        out_str("0");
        return;
    }
    for (int k = 0; k < 10; k++) {
        uint32_t p = pow10[k];
        uint32_t d = 0;
        while (v >= p) {
            v -= p;
            d++;
        }
        if (d > 0 || started) {
            buf[len++] = (char)('0' + d);
            started = 1;
        }
    }
    sys_write(1, buf, len);
}

static int hex_val(char c) {
    if (c >= '0' && c <= '9') return c - '0';
    if (c >= 'a' && c <= 'f') return c - 'a' + 10;
    if (c >= 'A' && c <= 'F') return c - 'A' + 10;
    return -1;
}

static int parse_hex(const char *s, uint8_t *out, int max_bytes) {
    int n = 0;
    while (*s && *(s + 1) && n < max_bytes) {
        int hi = hex_val(s[0]);
        int lo = hex_val(s[1]);
        if (hi < 0 || lo < 0) return -1;
        out[n++] = (uint8_t)((hi << 4) | lo);
        s += 2;
    }
    return (*s == 0) ? n : -1;
}

static int mfi_write_raw(int fd, const uint8_t *buf, int len) {
    for (int tries = 0; tries < 80; tries++) {
        int rc = sys_write(fd, buf, len);
        if (rc == len) return 0;
        sleep_ms(10);
    }
    return -1;
}

static int mfi_read_reg(int fd, uint8_t reg, uint8_t *buf, int len) {
    if (mfi_write_raw(fd, &reg, 1) != 0) return -1;
    for (int tries = 0; tries < 80; tries++) {
        int rc = sys_read(fd, buf, len);
        if (rc == len) return 0;
        sleep_ms(10);
    }
    return -2;
}

static int mfi_write_reg(int fd, uint8_t reg, const uint8_t *data, int len) {
    uint8_t pkt[68];
    if (len < 0 || len > 64) return -1;
    pkt[0] = reg;
    for (int i = 0; i < len; i++) pkt[1 + i] = data[i];
    return mfi_write_raw(fd, pkt, len + 1);
}

static int mfi_sign_challenge(int fd, const uint8_t *chal, int chal_len, uint8_t *sig_out, int max_sig) {
    uint8_t len_be[2];
    len_be[0] = (uint8_t)((chal_len >> 8) & 0xFF);
    len_be[1] = (uint8_t)(chal_len & 0xFF);
    if (mfi_write_reg(fd, 0x20, len_be, 2) != 0) return -10;
    if (mfi_write_reg(fd, 0x21, chal, chal_len) != 0) return -11;

    uint8_t ctrl = 0x01;
    if (mfi_write_reg(fd, 0x10, &ctrl, 1) != 0) return -12;

    uint8_t status = 0;
    int ready = 0;
    for (int poll = 0; poll < 100; poll++) {
        sleep_ms(20);
        if (mfi_read_reg(fd, 0x10, &status, 1) == 0) {
            if (status & 0x80) {
                uint8_t err = 0;
                mfi_read_reg(fd, 0x05, &err, 1);
                return -100 - (int)err;
            }
            if (((status >> 4) & 0x07) == 1) {
                ready = 1;
                break;
            }
        }
    }
    if (!ready) return -13;

    uint8_t slen_be[2];
    if (mfi_read_reg(fd, 0x11, slen_be, 2) != 0) return -14;
    int sig_len = ((int)slen_be[0] << 8) | (int)slen_be[1];
    if (sig_len <= 0 || sig_len > max_sig) return -15;
    if (mfi_read_reg(fd, 0x12, sig_out, sig_len) != 0) return -16;
    return sig_len;
}

int c_entry(unsigned long *sp) {
    int argc = (int)sp[0];
    const char **argv = (const char **)&sp[1];

    if (argc >= 2 && argv[1][0] == '-' && argv[1][1] == 'v') {
        out_str("MFI_HELPER_OK armv7_static_v1\n");
        return 0;
    }

    int fd = sys_open("/dev/i2c-2", O_RDWR);
    if (fd < 0) {
        out_str("MFI_ERR open_i2c_2_failed rc=");
        out_u32((uint32_t)(-fd));
        out_str("\n");
        return 2;
    }

    int irc = sys_ioctl(fd, I2C_SLAVE, MFI_SLAVE_ADDR);
    if (irc < 0) {
        irc = sys_ioctl(fd, I2C_SLAVE_FORCE, MFI_SLAVE_ADDR);
    }
    if (irc < 0) {
        out_str("MFI_ERR ioctl_slave_0x10_failed\n");
        sys_close(fd);
        return 3;
    }

    /* Mode 1: sign <hex_challenge> */
    if (argc >= 3 && argv[1][0] == 's' && argv[1][1] == 'i') {
        uint8_t chal[64];
        int clen = parse_hex(argv[2], chal, 64);
        if (clen != 20 && clen != 32) {
            out_str("MFI_ERR invalid_challenge_hex_len\n");
            sys_close(fd);
            return 4;
        }
        uint8_t sig[256];
        int slen = mfi_sign_challenge(fd, chal, clen, sig, 256);
        if (slen < 0) {
            out_str("MFI_ERR sign_failed code=");
            out_u32((uint32_t)(-slen));
            out_str("\n");
            sys_close(fd);
            return 5;
        }
        out_str("MFI_SIG_LEN=");
        out_u32((uint32_t)slen);
        out_str("\nMFI_SIG_HEX=");
        out_hex(sig, slen);
        out_str("\n");
        sys_close(fd);
        return 0;
    }

    /* Default Mode: full Phase 1 hardware gate probe (registers + X.509 cert + 20B test challenge) */
    uint8_t dev_ver = 0, fw_ver = 0, maj = 0, min = 0;
    uint8_t dev_id[4] = {0, 0, 0, 0};
    if (mfi_read_reg(fd, 0x00, &dev_ver, 1) != 0 ||
        mfi_read_reg(fd, 0x01, &fw_ver, 1) != 0 ||
        mfi_read_reg(fd, 0x02, &maj, 1) != 0 ||
        mfi_read_reg(fd, 0x03, &min, 1) != 0 ||
        mfi_read_reg(fd, 0x04, dev_id, 4) != 0) {
        out_str("MFI_ERR read_id_registers_failed\n");
        sys_close(fd);
        return 6;
    }

    uint8_t clen_be[2] = {0, 0};
    if (mfi_read_reg(fd, 0x30, clen_be, 2) != 0) {
        out_str("MFI_ERR read_cert_len_failed\n");
        sys_close(fd);
        return 7;
    }
    int cert_len = ((int)clen_be[0] << 8) | (int)clen_be[1];
    if (cert_len <= 0 || cert_len > 1920) {
        out_str("MFI_ERR invalid_cert_len=");
        out_u32((uint32_t)cert_len);
        out_str("\n");
        sys_close(fd);
        return 8;
    }

    uint8_t cert[1920];
    int offset = 0;
    uint8_t page_reg = 0x31;
    while (offset < cert_len && page_reg <= 0x3F) {
        int chunk = cert_len - offset;
        if (chunk > 128) chunk = 128;
        if (mfi_read_reg(fd, page_reg, cert + offset, chunk) != 0) {
            out_str("MFI_ERR read_cert_page_failed\n");
            sys_close(fd);
            return 9;
        }
        offset += chunk;
        page_reg++;
    }

    out_str("MFI_INFO dev_ver=0x");
    out_hex(&dev_ver, 1);
    out_str(" fw_ver=0x");
    out_hex(&fw_ver, 1);
    out_str(" proto=");
    out_u32(maj);
    out_str(".");
    out_u32(min);
    out_str(" dev_id=0x");
    out_hex(dev_id, 4);
    out_str(" cert_len=");
    out_u32((uint32_t)cert_len);
    out_str("\nMFI_CERT_HEX=");
    out_hex(cert, cert_len);
    out_str("\n");

    uint8_t test_chal[20];
    for (int i = 0; i < 20; i++) test_chal[i] = (uint8_t)(0xA5 ^ (i * 7));
    uint8_t test_sig[256];
    int slen = mfi_sign_challenge(fd, test_chal, 20, test_sig, 256);
    if (slen > 0) {
        out_str("MFI_TEST_CHAL_HEX=");
        out_hex(test_chal, 20);
        out_str("\nMFI_TEST_SIG_LEN=");
        out_u32((uint32_t)slen);
        out_str("\nMFI_TEST_SIG_HEX=");
        out_hex(test_sig, slen);
        out_str("\n");
    } else {
        out_str("MFI_TEST_SIGN_ERR code=");
        out_u32((uint32_t)(-slen));
        out_str("\n");
    }

    sys_close(fd);
    return 0;
}
