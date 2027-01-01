package org.rtkcollector.app.share

import java.io.File
import java.io.IOException
import org.rtkcollector.app.base.AcceptedBaseCoordinate
import org.rtkcollector.app.base.BasePositionJsonCodec

private const val BASE_SHARE_CACHE_MILLIS = 60L * 60L * 1_000L

internal fun prepareBasePositionShare(
    cache: File,
    coordinate: AcceptedBaseCoordinate,
    nowMillis: Long = System.currentTimeMillis(),
): File {
    val json = BasePositionJsonCodec.encode(coordinate)
    val directory = cache.resolve("base-position-share")
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
        throw IOException("Could not create the base position share directory.")
    }
    directory.listFiles { file -> file.isFile && file.name.endsWith(".base-position.json") }
        ?.filter { it.lastModified() < nowMillis - BASE_SHARE_CACHE_MILLIS }
        ?.forEach { runCatching { it.delete() } }
    val file = File.createTempFile("base-", ".base-position.json", directory)
    try {
        file.writeText(json)
        return file
    } catch (failure: Exception) {
        runCatching { file.delete() }
        throw failure
    }
}
