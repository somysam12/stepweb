#pragma once
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>
#include <cstring>
#include <cstdint>
#include <cerrno>
#include <arpa/inet.h>

static int server_sock_fd = -1;
static int client_conn_fd = -1;

static inline bool SockCreate() {
    server_sock_fd = socket(AF_UNIX, SOCK_STREAM, 0);
    return server_sock_fd >= 0;
}

static inline bool SockBind() {
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    // Abstract socket \0XARG — same 7-byte addrlen as client Connect()
    addr.sun_path[0] = '\0';
    memcpy(addr.sun_path + 1, "XARG", 4);
    int len = 2 + 5; // sizeof(sa_family_t) + 5 bytes (\0XARG)
    int opt = 1;
    setsockopt(server_sock_fd, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));
    return bind(server_sock_fd, (struct sockaddr*)&addr, len) == 0;
}

static inline bool SockListen() {
    return listen(server_sock_fd, 1) == 0;
}

static inline bool SockAccept() {
    client_conn_fd = accept(server_sock_fd, nullptr, nullptr);
    return client_conn_fd >= 0;
}

static inline void SockClose() {
    if (client_conn_fd >= 0) { close(client_conn_fd); client_conn_fd = -1; }
    if (server_sock_fd >= 0) { close(server_sock_fd); server_sock_fd = -1; }
}

// Send: length-prefix in network byte order (htonl) to match client's ntohl()
static inline bool SendAll(const void* data, size_t len) {
    const char* p = (const char*)data;
    while (len > 0) {
        ssize_t n = send(client_conn_fd, p, len, MSG_NOSIGNAL);
        if (n < 0 && errno == EINTR) continue;
        if (n <= 0) return false;
        p += n;
        len -= (size_t)n;
    }
    return true;
}

static inline bool SockSend(const void* data, uint32_t len) {
    if (client_conn_fd < 0) return false;
    uint32_t nlen = htonl(len);
    return SendAll(&nlen, sizeof(nlen)) && SendAll(data, len);
}

// Recv: length-prefix arrives as network byte order from client's htonl() — convert with ntohl()
static inline bool SockRecv(void* data, uint32_t expectedLen) {
    if (client_conn_fd < 0) return false;
    uint32_t nlen = 0;
    if (recv(client_conn_fd, &nlen, sizeof(nlen), MSG_WAITALL) != sizeof(nlen)) return false;
    uint32_t len = ntohl(nlen); // convert network→host
    if (len != expectedLen) return false;
    return recv(client_conn_fd, data, len, MSG_WAITALL) == (ssize_t)len;
}
