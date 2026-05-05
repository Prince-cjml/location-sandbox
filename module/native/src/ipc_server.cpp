/**
 * ipc_server.cpp — Unix Domain Socket IPC Server
 *
 * Listens on /dev/socket/robosandbox (abstract namespace) for commands
 * from the RoboSandbox control app. Supports START, PAUSE, RESUME,
 * STOP, SET_SPEED, and real-time FRAME data.
 */

#include "ipc_server.h"
#include <android/log.h>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <pthread.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#define LOG_TAG "RoboSandbox-IPC"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define SOCKET_PATH "robosandbox"
#define BACKLOG 4
#define BUF_SIZE 65536

static PlaybackEngine *g_engine = nullptr;
static volatile bool g_running = false;
static pthread_t g_server_thread;

static void handle_command(const char *cmd, int client_fd) {
    if (!g_engine)
        return;

    if (strncmp(cmd, "START ", 6) == 0) {
        const char *path_json = cmd + 6;
        g_engine->loadPath(path_json);
        g_engine->start();
        write(client_fd, "OK\n", 3);
        LOGI("Playback START");
    } else if (strcmp(cmd, "PAUSE") == 0) {
        g_engine->pause();
        write(client_fd, "OK\n", 3);
    } else if (strcmp(cmd, "RESUME") == 0) {
        g_engine->resume();
        write(client_fd, "OK\n", 3);
    } else if (strcmp(cmd, "STOP") == 0) {
        g_engine->stop();
        write(client_fd, "OK\n", 3);
    } else if (strncmp(cmd, "SET_SPEED ", 10) == 0) {
        float speed = atof(cmd + 10);
        g_engine->setSpeedMultiplier(speed);
        write(client_fd, "OK\n", 3);
    } else if (strncmp(cmd, "FRAME ", 6) == 0) {
        // Real-time frame push from control app
        g_engine->onFrameReceived(cmd + 6);
        write(client_fd, "OK\n", 3);
    } else {
        write(client_fd, "UNKNOWN\n", 8);
    }
}

static void *server_thread(void *arg) {
    (void)arg;
    int server_fd = socket(AF_UNIX, SOCK_STREAM, 0);
    if (server_fd < 0) {
        LOGE("Failed to create socket");
        return nullptr;
    }

    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    strncpy(addr.sun_path + 1, SOCKET_PATH, sizeof(addr.sun_path) - 2);
    // Using abstract namespace (leading null byte)

    unlink(addr.sun_path);
    if (bind(server_fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        LOGE("Failed to bind socket");
        close(server_fd);
        return nullptr;
    }

    if (listen(server_fd, BACKLOG) < 0) {
        LOGE("Failed to listen");
        close(server_fd);
        return nullptr;
    }

    LOGI("IPC server listening on @%s", SOCKET_PATH);
    g_running = true;

    while (g_running) {
        struct sockaddr_un client_addr;
        socklen_t client_len = sizeof(client_addr);
        int client_fd = accept(server_fd, (struct sockaddr *)&client_addr, &client_len);
        if (client_fd < 0)
            break;

        char buf[BUF_SIZE];
        ssize_t n = read(client_fd, buf, sizeof(buf) - 1);
        if (n > 0) {
            buf[n] = '\0';
            // Handle each line as a separate command
            char *line = buf;
            while (line && *line) {
                char *newline = strchr(line, '\n');
                if (newline)
                    *newline = '\0';
                handle_command(line, client_fd);
                if (newline)
                    line = newline + 1;
                else
                    break;
            }
        }
        close(client_fd);
    }

    close(server_fd);
    return nullptr;
}

void ipc_server_start(PlaybackEngine *engine) {
    g_engine = engine;
    if (pthread_create(&g_server_thread, nullptr, server_thread, nullptr) != 0) {
        LOGE("Failed to create IPC thread");
    }
}

void ipc_server_stop() {
    g_running = false;
    pthread_join(g_server_thread, nullptr);
}
