package org.adaway.model.root

import android.content.Context
import com.topjohnwu.superuser.Shell
import com.topjohnwu.superuser.ShellUtils.escapedString
import org.adaway.util.Constants.COMMAND_CHMOD_644
import org.adaway.util.Constants.COMMAND_CHOWN
import timber.log.Timber
import java.io.File

/**
 * Utilities for shell commands.
 *
 * @author Bruce BUJON (bruce.bujon(at)gmail(dot)com)
 */
object ShellUtils {
    private const val EXECUTABLE_PREFIX = "lib"
    private const val EXECUTABLE_SUFFIX = "_exec.so"

    @JvmStatic
    fun mergeAllLines(lines: List<String>): String = lines.joinToString("\n")

    @JvmStatic
    @JvmName("hostsCopyCommand")
    internal fun hostsCopyCommand(source: String, target: String): String {
        val escapedTarget = escapedString(target)
        return "dd if=${escapedString(source)} of=$escapedTarget" +
            " && $COMMAND_CHOWN $escapedTarget" +
            " && $COMMAND_CHMOD_644 $escapedTarget"
    }

    @JvmStatic
    fun isBundledExecutableRunning(executable: String): Boolean {
        val needle = escapedString(EXECUTABLE_PREFIX + executable + EXECUTABLE_SUFFIX)
        return Shell.cmd("ps -A | grep $needle").exec().isSuccess
    }

    @JvmStatic
    fun runBundledExecutable(context: Context, executable: String, parameters: String): Boolean {
        val nativeLibraryDir = context.applicationInfo.nativeLibraryDir
        val execPath = nativeLibraryDir + File.separator + EXECUTABLE_PREFIX + executable + EXECUTABLE_SUFFIX
        val command = "LD_LIBRARY_PATH=${escapedString(nativeLibraryDir)} ${escapedString(execPath)} $parameters &"
        return Shell.cmd(command).exec().isSuccess
    }

    @JvmStatic
    fun killBundledExecutable(executable: String) {
        val name = escapedString(EXECUTABLE_PREFIX + executable + EXECUTABLE_SUFFIX)
        Shell.cmd("killall $name").exec()
    }

    /**
     * Check if a path is writable, first without privileges.
     *
     * @param file The file to check.
     * @return `true` if the path is writable, `false` otherwise.
     */
    @JvmStatic
    fun isWritable(file: File): Boolean =
        file.canWrite() || Shell.cmd("test -w ${escapedString(file.absolutePath)}").exec().isSuccess

    @JvmStatic
    fun remountPartition(file: File, type: MountType): Boolean {
        val partition = findPartition(file) ?: return false
        val result = Shell.cmd("mount -o ${type.option},remount ${escapedString(partition)}").exec()
        if (!result.isSuccess) {
            Timber.w("Failed to remount partition %s as %s: %s.", partition, type.option, mergeAllLines(result.err))
        }
        return result.isSuccess
    }

    private fun findPartition(file: File): String? {
        val mounts = Shell.cmd("cat /proc/mounts | cut -d ' ' -f2").exec().out
        // Check the file and each parent against mount points, nearest first.
        var current: File? = file
        while (current != null) {
            val path = current.absolutePath
            if (path in mounts) return path
            current = current.parentFile
        }
        return null
    }
}
