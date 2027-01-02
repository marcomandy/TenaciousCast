package com.tenaciouscast.core

object RemotePath {
    fun join(folder: String, name: String) = if (folder.isEmpty()) name else "$folder/$name"

    fun name(path: String) = path.substringAfterLast('/')

    fun parent(path: String) = path.substringBeforeLast('/', "")

    /** Refuses a path that can go out of the share. */
    fun requireValid(path: String): String {
        if (path.isEmpty()) return path
        val valid = path.split('/').none { it.isEmpty() || it == "." || it == ".." || '\\' in it || '\u0000' in it }
        if (!valid) throw SourceException.Other("The path is not valid")
        return path
    }
}

/** The only files that the app writes to a network drive. */
object AppFiles {
    const val LIBRARY = ".tenaciouscast-library.json"
    const val TEMPORARY_END = ".tmp"
    const val MAXIMUM_BYTES = 16 * 1024 * 1024
    private const val PROGRESS_END = ".progress.json"

    fun progress(videoName: String) = ".$videoName$PROGRESS_END"

    /** Gives the video name for a progress file, also for its temporary copy. */
    fun videoOf(name: String): String? = name.removeSuffix(TEMPORARY_END)
        .takeIf { it.startsWith(".") && it.endsWith(PROGRESS_END) && it.length > PROGRESS_END.length + 1 }
        ?.removePrefix(".")?.removeSuffix(PROGRESS_END)

    fun isPermitted(name: String) =
        name == LIBRARY || (name.startsWith(".") && name.endsWith(PROGRESS_END) && name.length > PROGRESS_END.length + 1)

    fun requirePermitted(path: String): String {
        RemotePath.requireValid(path)
        if (!isPermitted(RemotePath.name(path))) throw SourceException.Other("The app must not write this file")
        return path
    }
}
