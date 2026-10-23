package io.kudos.ability.file.local.init

import java.nio.file.Files
import java.nio.file.Path

/** Shared confinement policy for local storage. The configured root is trusted; its children are not. */
internal object LocalFilePaths {
    fun base(basePath: String?): Path = Path.of(requireNotNull(basePath) {
        "kudos.ability.file.local.base-path is not set"
    }).toAbsolutePath().normalize()

    fun resolve(root: Path, vararg parts: String): Path {
        var target = root
        for (part in parts) {
            // Reject traversal before normalization, including traversal into another bucket/tenant.
            // Backslashes and drive prefixes are rejected on every OS to keep the policy portable.
            if (part.startsWith('/') || '\\' in part || '\u0000' in part ||
                Regex("^[A-Za-z]:").containsMatchIn(part) || part.split('/').any { it == "." || it == ".." }) {
                throw SecurityException("Invalid local storage path")
            }
            target = target.resolve(part)
        }
        return check(root, target)
    }

    fun check(root: Path, path: Path): Path {
        val target = path.toAbsolutePath().normalize()
        if (!target.startsWith(root) || target == root) {
            throw SecurityException("Local storage path escapes its root")
        }
        var current = root
        for (segment in root.relativize(target)) {
            current = current.resolve(segment)
            // normalize()/startsWith() alone follows a linked directory outside the storage root.
            // Reject dangling links too, and links at the final file as well as parent directories.
            if (Files.isSymbolicLink(current)) {
                throw SecurityException("Symbolic links are not accepted in local storage")
            }
        }
        return target
    }
}
