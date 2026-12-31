package com.ps4smartcheat.core.model

import com.ps4smartcheat.platform.fmt
import com.ps4smartcheat.core.util.Address

/** One entry of CMD_PROC_LIST (`struct proc_list_entry { char p_comm[32]; int pid; }`). */
data class ProcessEntry(val pid: Int, val name: String)

/**
 * The game running in the foreground (ps4debug-NG `0xBDDD0006`, console.c `console_foreground_app_handle`): the first
 * `eboot.bin`, its CMD_PROC_INFO data, and the version from the title's `param.sfo` (`APP_VER` / `VERSION`, the larger).
 */
data class ForegroundApp(
    val pid: Int,
    val titleId: String,
    val contentId: String,
    val name: String,
    /** "XX.YY" from param.sfo; null when the file could not be read. */
    val appVersion: String?,
)

/** CMD_PROC_INFO response (188 bytes). */
data class ProcessInfo(
    val pid: Int,
    val name: String,
    val path: String,
    val titleId: String,
    val contentId: String,
)

/**
 * One entry of CMD_PROC_MAPS
 * (`struct proc_vm_map_entry { char name[32]; u64 start; u64 end; u64 offset; u16 prot; }`, 58 bytes packed).
 * [end] is exclusive.
 */
data class MemoryRegion(
    val name: String,
    val start: Long,
    val end: Long,
    val offset: Long,
    val prot: Int,
) {
    val size: Long get() = if (Address.lt(start, end)) end - start else 0L
    val isReadable: Boolean get() = prot and PROT_READ != 0
    val isWritable: Boolean get() = prot and PROT_WRITE != 0
    val isExecutable: Boolean get() = prot and PROT_EXEC != 0
    val isValid: Boolean get() = Address.lt(start, end)

    /** True if `[address, address+length)` lies completely inside this region. */
    fun contains(address: Long, length: Int = 1): Boolean {
        if (length <= 0) return false
        val last = address + length.toLong()
        if (Address.lt(last, address)) return false // overflow
        return Address.le(start, address) && Address.le(last, end)
    }

    fun protString(): String = buildString {
        append(if (isReadable) 'r' else '-')
        append(if (isWritable) 'w' else '-')
        append(if (isExecutable) 'x' else '-')
    }

    companion object {
        // FreeBSD VM_PROT_* flags.
        const val PROT_READ = 0x1
        const val PROT_WRITE = 0x2
        const val PROT_EXEC = 0x4
    }
}

/** Extensions detected on the connected debugger. All fields are probed, never assumed. */
data class ServerCapabilities(
    /** CMD_BRANDING text up to the first NUL (e.g. "ps4debug-NG by OSR v1.3.3"); null if unsupported. */
    val brand: String? = null,
    /** Text after the NUL in the NG branding reply (e.g. "1.1"). */
    val capabilityLevel: String? = null,
    /** CMD_PROC_AUTH handshake succeeded (unlocks ps4debug-NG scan commands). */
    val scanAuthorized: Boolean = false,
    /** TSE_* engine bitmask from Turbo Scan CAPS; null when CAPS is unavailable. */
    val turboEngines: Int? = null,
) {
    val isNg: Boolean get() = brand?.startsWith("ps4debug-NG") == true
    val serverScan: Boolean get() = isNg && scanAuthorized
    val turboResident: Boolean get() = serverScan && turboEngines != null && (turboEngines and 0x4) != 0
    val turboRescanAliasing: Boolean get() = turboResident && (turboEngines!! and 0x200) != 0
    val turboAliasing: Boolean get() = turboResident && (turboEngines!! and 0x2) != 0
    /** Phase B snapshot store with a segment list (TSE_SNAPSHOT | TSE_SNAPSHOT_SEGMENTS): unknown initial value on the PS4. */
    val turboSnapshot: Boolean get() = turboResident && (turboEngines!! and 0x18) == 0x18

    /**
     * `CMD_DEBUG_ATTACH` accepts the optional `debug_port` (connect back to a client-chosen port). Advertised as
     * capability level 1.2 (ps4debug-NG `capability.h CAPABILITY_DEBUG_ATTACH_PORT`, Pharaoh2k/ps4debug-NG PR #1).
     */
    val attachPort: Boolean get() = isNg && CapabilityLevel.atLeast(capabilityLevel, CapabilityLevel.DEBUG_ATTACH_PORT)

    /** `0xBDAACC04` bulk write with per-entry server read-back status (capability 1.0, PROTOCOL.md §2.2). */
    val bulkWrite: Boolean get() = isNg && CapabilityLevel.atLeast(capabilityLevel, CapabilityLevel.BULK_WRITE)

    /**
     * CMD_PROC_WRITE answers CMD_SUCCESS only after the PS4 read the bytes back and they match (capability 1.1,
     * proc.c `proc_write_mem_status`): the fresh read that verifies a write happens on the console.
     */
    val verifiedWrite: Boolean get() = isNg && CapabilityLevel.atLeast(capabilityLevel, CapabilityLevel.VERIFIED_WRITE)

    /**
     * Commands of the current ps4debug-NG release that older builds may lack: foreground app `0xBDDD0006`, stack walk
     * `0xBDAA0023`, FS/GS base `0xBDBB000E`, Turbo REGIONS `0xBDAACC16`. An unknown command makes the payload drop
     * the connection (server.c `cmd_handler` → error), so they are only sent to a build that guarantees them.
     */
    val ngExtras: Boolean get() = isNg && CapabilityLevel.atLeast(capabilityLevel, CapabilityLevel.NG_EXTRAS)

    companion object {
        val NONE = ServerCapabilities()
    }
}

/** ps4debug-NG capability levels ("major.minor", compared numerically: 1.10 > 1.2). */
object CapabilityLevel {
    /** Level that adds the `debug_port` field of CMD_DEBUG_ATTACH. */
    const val DEBUG_ATTACH_PORT = "1.2"
    const val BULK_WRITE = "1.0"
    const val VERIFIED_WRITE = "1.1"
    /** First level whose builds (upstream 14ce736 and later) carry every command listed at [ServerCapabilities.ngExtras]. */
    const val NG_EXTRAS = "1.2"

    /** major * 1000 + minor, or null for anything that is not exactly `digits.digits`. */
    fun value(level: String?): Int? {
        val m = Regex("^(\\d{1,4})\\.(\\d{1,3})$").matchEntire(level?.trim() ?: return null) ?: return null
        return m.groupValues[1].toInt() * 1000 + m.groupValues[2].toInt()
    }

    fun atLeast(level: String?, required: String): Boolean {
        val have = value(level) ?: return false
        val need = value(required) ?: return false
        return have >= need
    }
}

data class ConsoleInfo(
    val host: String,
    val port: Int,
    /** String returned by CMD_VERSION (e.g. "1.3" for ps4debug-NG). */
    val debuggerVersion: String,
    /** Firmware as major*100+minor (e.g. 1100) from the CMD_FW_VERSION extension; null when unknown. */
    val firmware: Int?,
    val capabilities: ServerCapabilities = ServerCapabilities.NONE,
) {
    val firmwareText: String?
        get() = firmware?.let { "%d.%02d".fmt(it / 100, it % 100) }
}

/** Finds the region containing [address] (for [length] bytes), if any. */
fun List<MemoryRegion>.regionFor(address: Long, length: Int = 1): MemoryRegion? =
    firstOrNull { it.contains(address, length) }
