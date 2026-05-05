package com.robosandbox.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Loads reference_path.json files from the device's download/external directory.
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
        try {
            val file = File(getRoutesDir(), "$name.json")
            if (!file.exists()) {
                return@withContext Result.failure(IllegalArgumentException("Route not found: $name"))
            }
            val json = file.readText()
            val path = gson.fromJson(json, ReferencePath::class.java)
            Result.success(path)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun getRoutesDir(): File {
        // Routes are pushed via ADB to this directory
        val dir = File(context.getExternalFilesDir(null), "routes")
        dir.mkdirs()
        return dir
    }

    companion object {
        /** ADB command to push a route file to the device. */
        fun adbPushCommand(localPath: String, packageName: String = "com.robosandbox"): String {
            return "adb push $localPath /sdcard/Android/data/$packageName/files/routes/"
        }
    }
}
