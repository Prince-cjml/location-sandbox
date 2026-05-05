#pragma once

#include "playback_engine.h"

/**
 * Start the Unix domain socket IPC server in a background thread.
 * The control app connects here to send path data and playback commands.
 */
void ipc_server_start(PlaybackEngine *engine);
void ipc_server_stop();
