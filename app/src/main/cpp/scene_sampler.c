#define _GNU_SOURCE
#include <errno.h>
#include <poll.h>
#include <signal.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define ABSTRACT_SOCK_NAME "scene_vtools_sampler_v1"
#define BUF_SIZE 4096

static volatile sig_atomic_t g_running = 1;
static uid_t g_allowed_uid = 0;

static void on_signal(int sig) {
    (void) sig;
    g_running = 0;
}

static int read_long_checked(const char *path, long *out) {
    FILE *fp = fopen(path, "r");
    if (!fp) return -1;
    long val = 0;
    int ok = (fscanf(fp, "%ld", &val) == 1) ? 0 : -1;
    fclose(fp);
    if (ok == 0) *out = val;
    return ok;
}

static void handle_bat(int client_fd) {
    long volt = 0, temp = 0;
    int ok_v = read_long_checked("/sys/class/power_supply/battery/voltage_now", &volt);
    int ok_t = read_long_checked("/sys/class/power_supply/battery/temp", &temp);
    char resp[128];
    int n;
    if (ok_v == 0 && ok_t == 0) {
        n = snprintf(resp, sizeof(resp), "volt=%ld|temp=%ld\n", volt, temp);
    } else if (ok_v == 0) {
        n = snprintf(resp, sizeof(resp), "volt=%ld|temp=NA\n", volt);
    } else if (ok_t == 0) {
        n = snprintf(resp, sizeof(resp), "volt=NA|temp=%ld\n", temp);
    } else {
        n = snprintf(resp, sizeof(resp), "volt=NA|temp=NA\n");
    }
    if (n > 0) {
        send(client_fd, resp, (size_t) n, MSG_NOSIGNAL);
    }
}

static int read_first_line(const char *path, char *out, size_t out_sz) {
    FILE *fp = fopen(path, "r");
    if (!fp) return -1;
    if (!fgets(out, (int) out_sz, fp)) {
        fclose(fp);
        return -1;
    }
    fclose(fp);
    size_t len = strlen(out);
    while (len > 0 && (out[len - 1] == '\n' || out[len - 1] == '\r')) {
        out[--len] = '\0';
    }
    return 0;
}

static void handle_sample(int client_fd) {
    char cpu_line[256] = "";
    read_first_line("/proc/stat", cpu_line, sizeof(cpu_line));

    long current_now = -1, voltage_now = -1, bat_temp = -1;
    read_long_checked("/sys/class/power_supply/battery/current_now", &current_now);
    read_long_checked("/sys/class/power_supply/battery/voltage_now", &voltage_now);
    read_long_checked("/sys/class/power_supply/battery/temp", &bat_temp);

    long mem_total = -1, mem_avail = -1, swap_total = -1, swap_free = -1;
    FILE *mfp = fopen("/proc/meminfo", "r");
    if (mfp) {
        char line[128];
        while (fgets(line, sizeof(line), mfp)) {
            if (strncmp(line, "MemTotal:", 9) == 0) sscanf(line + 9, "%ld", &mem_total);
            else if (strncmp(line, "MemAvailable:", 13) == 0) sscanf(line + 13, "%ld", &mem_avail);
            else if (strncmp(line, "SwapTotal:", 10) == 0) sscanf(line + 10, "%ld", &swap_total);
            else if (strncmp(line, "SwapFree:", 9) == 0) sscanf(line + 9, "%ld", &swap_free);
        }
        fclose(mfp);
    }

    char resp[1024];
    int n = snprintf(
        resp,
        sizeof(resp),
        "cpu=%s|cur=%ld|volt=%ld|temp=%ld|mt=%ld|ma=%ld|st=%ld|sf=%ld\n",
        cpu_line, current_now, voltage_now, bat_temp,
        mem_total, mem_avail, swap_total, swap_free
    );
    if (n > 0) {
        send(client_fd, resp, (size_t) n, MSG_NOSIGNAL);
    }
}

static void handle_client(int client_fd) {
    struct ucred cred;
    socklen_t cred_len = sizeof(cred);
    if (getsockopt(client_fd, SOL_SOCKET, SO_PEERCRED, &cred, &cred_len) == 0) {
        if (cred.uid != 0 && (g_allowed_uid == 0 || cred.uid != g_allowed_uid)) {
            close(client_fd);
            return;
        }
    }

    char req[512];
    ssize_t r = recv(client_fd, req, sizeof(req) - 1, 0);
    if (r <= 0) {
        close(client_fd);
        return;
    }
    req[r] = '\0';
    while (r > 0 && (req[r - 1] == '\n' || req[r - 1] == '\r')) {
        req[--r] = '\0';
    }

    if (strcmp(req, "PING") == 0) {
        send(client_fd, "PONG\n", 5, MSG_NOSIGNAL);
    } else if (strcmp(req, "BAT") == 0) {
        handle_bat(client_fd);
    } else if (strcmp(req, "SAMPLE") == 0) {
        handle_sample(client_fd);
    } else if (strncmp(req, "READ ", 5) == 0) {
        char val[BUF_SIZE];
        if (read_first_line(req + 5, val, sizeof(val) - 2) == 0) {
            size_t len = strlen(val);
            val[len++] = '\n';
            send(client_fd, val, len, MSG_NOSIGNAL);
        } else {
            send(client_fd, "ERR\n", 4, MSG_NOSIGNAL);
        }
    } else if (strcmp(req, "QUIT") == 0) {
        send(client_fd, "BYE\n", 4, MSG_NOSIGNAL);
        g_running = 0;
    } else {
        send(client_fd, "ERR\n", 4, MSG_NOSIGNAL);
    }
    close(client_fd);
}

int main(int argc, char **argv) {
    for (int i = 1; i + 1 < argc; i++) {
        if (strcmp(argv[i], "--uid") == 0) {
            g_allowed_uid = (uid_t) strtoul(argv[i + 1], NULL, 10);
        }
    }

    signal(SIGPIPE, SIG_IGN);
    signal(SIGTERM, on_signal);
    signal(SIGINT, on_signal);

    int srv = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (srv < 0) return 1;

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    size_t name_len = strlen(ABSTRACT_SOCK_NAME);
    addr.sun_path[0] = '\0';
    memcpy(addr.sun_path + 1, ABSTRACT_SOCK_NAME, name_len);
    socklen_t addr_len = (socklen_t) (offsetof(struct sockaddr_un, sun_path) + 1 + name_len);

    if (bind(srv, (struct sockaddr *) &addr, addr_len) < 0) {
        close(srv);
        return 2;
    }
    if (listen(srv, 16) < 0) {
        close(srv);
        return 3;
    }

    struct pollfd pfd;
    pfd.fd = srv;
    pfd.events = POLLIN;
    while (g_running) {
        int pr = poll(&pfd, 1, 1000);
        if (pr <= 0) continue;
        int cli = accept4(srv, NULL, NULL, SOCK_CLOEXEC);
        if (cli >= 0) {
            handle_client(cli);
        }
    }

    close(srv);
    return 0;
}
