package com.robosandbox.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Loads reference_path.json files from the app's private internal storage.
 *
 * Uses internal storage (context.filesDir/routes/) instead of external
 * storage because Android 11+ scoped storage prevents the app from
 * accessing files placed by ADB (shell user) in the external directory.
 *
 * To push a route from your computer:
 *   adb push route.json /data/local/tmp/
 *   adb shell run-as com.robosandbox cp /data/local/tmp/route.json files/routes/
 *   adb shell rm /data/local/tmp/route.json
 */
class RouteRepository(private val context: Context) {

    private val gson = Gson()

    /** List all route JSON files in the routes directory. */
    suspend fun listRoutes(): List<String> = withContext(Dispatchers.IO) {
        val dir = getRoutesDir()
        if (!dir.exists()) return@withContext emptyList()
        dir.listFiles()
            ?.filter { it.extension == "json" }
            ?.map { it.nameWithoutExtension }
            ?: emptyList()
    }

    /** Load a specific route by name. */
    suspend fun loadRoute(name: String): Result<ReferencePath> = withContext(Dispatchers.IO) {
        loadRouteJson(name)?.let {
            try {
                Result.success(gson.fromJson(it, ReferencePath::class.java))
            } catch (e: Exception) {
                Result.failure(e)
            }
        } ?: Result.failure(IllegalArgumentException("Route not found: $name"))
    }

    /** Load a specific route's JSON string by name. */
    suspend fun loadRouteJson(name: String): String? = withContext(Dispatchers.IO) {
        try {
            val file = File(getRoutesDir(), "$name.json")
            if (!file.exists()) return@withContext null
            file.readText()
        } catch (e: Exception) {
            null
        }
    }

    /** Returns the routes directory in app-private internal storage. */
    private fun getRoutesDir(): File {
        val dir = File(context.filesDir, "routes")
        dir.mkdirs()
        return dir
    }

    companion object {
        /**
         * ADB commands to push a route file to the app's private internal storage.
         * This bypasses Android 11+ scoped storage restrictions.
         *
         * Usage:
         *   adb push file.json /data/local/tmp/
         *   adb shell run-as com.robosandbox mkdir -p /data/data/com.robosandbox/files/routes/
         *   adb shell run-as com.robosandbox cp /data/local/tmp/file.json /data/data/com.robosandbox/files/routes/
         *   adb shell rm /data/local/tmp/file.json
         */
        fun adbPushCommands(localPath: String, packageName: String = "com.robosandbox"): List<String> {
            val fileName = File(localPath).name
            return listOf(
                "adb push \"$localPath\" /data/local/tmp/$fileName",
                "adb shell run-as $packageName mkdir -p /data/data/$packageName/files/routes/",
                "adb shell run-as $packageName cp /data/local/tmp/$fileName /data/data/$packageName/files/routes/",
                "adb shell rm /data/local/tmp/$fileName"
            )
        }
    }
}
