package app.sabbaq.core.engine

import java.io.File

/** A file of the repository by its path from the root: Gradle runs core's tests from core/, the local script from the root. */
internal fun repoFile(path: String): File =
    generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, path) }.firstOrNull { it.exists() } ?: File(path)
