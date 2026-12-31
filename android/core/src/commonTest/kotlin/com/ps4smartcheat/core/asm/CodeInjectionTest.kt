package com.ps4smartcheat.core.asm

import com.ps4smartcheat.core.backend.ConnectOptions
import com.ps4smartcheat.core.cheat.CheatProfile
import com.ps4smartcheat.core.cheat.CheatRepository
import com.ps4smartcheat.core.cheat.CodeCheats
import com.ps4smartcheat.core.cheat.GoldHenExporter
import com.ps4smartcheat.core.cheat.GoldHenImport
import com.ps4smartcheat.core.cheat.InjectionEntries
import com.ps4smartcheat.core.cheat.PatchState
import com.ps4smartcheat.core.edit.EditDeniedException
import com.ps4smartcheat.core.edit.EditPolicy
import com.ps4smartcheat.core.edit.MemoryEditor
import com.ps4smartcheat.core.edit.WriteOutcome
import com.ps4smartcheat.core.model.MemoryRegion
import com.ps4smartcheat.core.model.regionFor
import com.ps4smartcheat.core.protocol.Ps4DebugClient
import com.ps4smartcheat.core.util.Hex
import com.ps4smartcheat.mockserver.DemoGame
import com.ps4smartcheat.mockserver.MockPs4DebugServer
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import com.ps4smartcheat.testing.assertArrayEquals
import com.ps4smartcheat.testing.assertEquals
import com.ps4smartcheat.testing.assertFalse
import com.ps4smartcheat.testing.assertNotEquals
import com.ps4smartcheat.testing.assertNotNull
import com.ps4smartcheat.testing.assertNull
import com.ps4smartcheat.testing.assertTrue
import com.ps4smartcheat.testing.fail
import kotlin.test.Test
import com.ps4smartcheat.testing.TemporaryFolder

/**
 * Code caves / Assembly injection against the mock. The mock "game" runs its routine with a small x86 interpreter
 * (MiniCpu), so the tests observe the injected code really running: the jump, the new code, the moved original
 * instructions (RIP-relative store re-encoded for the cave) and the jump back.
 */
class CodeInjectionTest {
    private val tmp = TemporaryFolder()
    @AfterTest fun deleteTemporaryFolder() = tmp.delete()
    private val server = MockPs4DebugServer().also { DemoGame.install(it); it.faults.enableNg() }
    private val client = Ps4DebugClient()
    private val tools = CodeTools(client)
    private val alloc = CaveAllocator(client, client)
    private val editor = MemoryEditor(client, { EditPolicy(editingEnabled = true, allowNonWritableRegions = true) })
    private val writer = InjectionWriter(client, editor)
    private val pid = DemoGame.PID
    private val coins get() = server.peekInt32(pid, DemoGame.COINS_ADDRESS)

    @AfterTest fun tearDown() {
        runBlocking { client.disconnect() }
        server.close()
    }

    private fun connect() = runBlocking { client.connect(ConnectOptions("127.0.0.1", server.port, readTimeoutMs = 3000)) }

    private suspend fun moduleCave(hook: Long): CaveSpace {
        val regions = client.getMemoryRegions(pid)
        val c = CaveFinder.find(client, pid, regions, hook).first()
        return CaveSpace(c.address, c.size, CaveKind.MODULE_PADDING, client.readMemory(pid, c.address, c.size), c.atSegmentEnd)
    }

    /** Plans with Target Code built from the Source Code ([target] gets the Source instructions, one per line). */
    private suspend fun plan(hook: Long, cave: CaveSpace, replaceBytes: Int = 0, target: (String) -> String): CodeInjection {
        val regions = client.getMemoryRegions(pid)
        val window = client.readMemory(pid, hook, InjectionPlanner.HOOK_WINDOW)
        val src = CaveScript.source(InjectionPlanner.sourceFor(hook, window, cave.address, cave.capacity, replaceBytes))
        return InjectionPlanner.plan(hook, window, regions.regionFor(hook), cave, target(src), replaceBytes) { text, at -> tools.assemble(text, at).bytes }
    }

    /** [code] before the original instructions, then `jmp return` (the old "original code after my code"). */
    private suspend fun plan(hook: Long, cave: CaveSpace, code: String): CodeInjection = plan(hook, cave) { "$code\n$it\njmp return" }

    private suspend fun switch(inj: CodeInjection, on: Boolean): InjectionResult =
        writer.execute(pid, inj, writer.prepare(pid, "eboot.bin", inj, on), on)

    // ------------------------------------------------------------------ cave finder

    @Test fun scanFindsPaddingButNotShortZeroRunsInsideCode() {
        val code = ByteArray(0x200) { 0x90.toByte() }
        for (i in 0x10 until 0x24) code[i] = 0 // 20 zeros inside code: probably an immediate or data, not offered
        for (i in 0x40 until 0x90) code[i] = 0xCC.toByte() // int3 padding
        for (i in 0x100 until 0x200) code[i] = 0 // zeros up to the end of the mapping
        val runs = CaveFinder.scan(code, 0x1000, 0x1200)
        assertEquals(listOf(0x1050L to 0x3F, 0x1110L to 0xF0), runs)
    }

    @Test fun finderRanksPagePaddingFirstAndSkipsReservedCaves() = runBlocking {
        connect()
        val regions = client.getMemoryRegions(pid)
        val list = CaveFinder.find(client, pid, regions, DemoGame.SUB_ONE)
        val tail = list.first()
        assertTrue(tail.atSegmentEnd)
        assertEquals(DemoGame.TEXT_START + 0x10000, tail.end)
        assertEquals("eboot.bin", tail.module!!.name)
        val int3 = list.single { it.fill == 0xCC.toByte() }
        assertEquals(DemoGame.SPEND_ROUTINE + 0x20, int3.address) // 8-byte lead margin, 16-byte aligned
        assertFalse(int3.atSegmentEnd)
        // A cave used by a saved injection is not offered again.
        val again = CaveFinder.find(client, pid, regions, DemoGame.SUB_ONE, reserved = listOf(tail.address until tail.address + 64))
        assertTrue(again.none { it.address == tail.address })
    }

    // ------------------------------------------------------------------ planner (no server)

    @Test fun plannerRefusesUnsafeHooksAndCaves() = runBlocking {
        val region = MemoryRegion("executable", 0x1000, 0x2000, 0, MemoryRegion.PROT_READ or MemoryRegion.PROT_EXEC)
        val caveBytes = ByteArray(256)
        val cave = CaveSpace(0x1E00, 256, CaveKind.MODULE_PADDING, caveBytes)
        // Target Code: "nop", the Source instructions, "jmp return".
        fun after(window: ByteArray, cave: CaveSpace, hook: Long = 0x1000) =
            "nop\n" + CaveScript.source(InjectionPlanner.sourceFor(hook, window, cave.address, cave.capacity)) + "\njmp return"
        // sub eax,1 ; sub eax,1 ; jne 0x1003 (back into the middle of the 6 bytes the jump overwrites)
        val loop = Hex.decode("83E801 83E801 75FB C3".replace(" ", "")) + ByteArray(100)
        try { InjectionPlanner.plan(0x1000, loop, region, cave, "nop\njmp return", assemble = nop); fail("no exception") } catch (e: CodePatchException) {
            assertTrue(e.message!!, e.message!!.contains("jumps into the middle"))
        }
        val plain = Hex.decode("83E801 83E801 C3".replace(" ", "")) + ByteArray(100)
        // Cave too small.
        try { CaveSpace(0x1E00, 4, CaveKind.MODULE_PADDING, ByteArray(4)).let { InjectionPlanner.plan(0x1000, plain, region, it, after(plain, it), assemble = nop) }; fail("no exception") } catch (_: CodePatchException) {}
        // Cave no longer padding.
        try { InjectionPlanner.plan(0x1000, plain, region, CaveSpace(0x1E00, 256, CaveKind.MODULE_PADDING, ByteArray(256) { 0x48 }), after(plain, cave), assemble = nop); fail("no exception") } catch (_: CodePatchException) {}
        // Not executable.
        try { InjectionPlanner.plan(0x1000, plain, region.copy(prot = MemoryRegion.PROT_READ), cave, after(plain, cave), assemble = nop); fail("no exception") } catch (_: CodePatchException) {}
        // Cave overlapping the hook.
        try { InjectionPlanner.plan(0x1000, plain, region, CaveSpace(0x1002, 256, CaveKind.MODULE_PADDING, caveBytes), after(plain, cave), assemble = nop); fail("no exception") } catch (_: CodePatchException) {}
        // A valid one: 6 bytes stolen (two whole instructions), jmp rel32 + 1 NOP.
        val ok = InjectionPlanner.plan(0x1000, plain, region, cave, after(plain, cave), assemble = nop)
        assertEquals(HookJump.REL32, ok.jump)
        assertEquals(2, ok.stolen.size)
        assertEquals(0x1006L, ok.returnAddress)
        assertEquals("E9FB0D000090", Hex.encode(ok.hookOn))
        assertEquals(listOf("nop", "sub", "sub", "jmp"), ok.caveListing.map { it.mnemonic })
        assertEquals(0x1006L, ok.caveListing.last().branchTarget)
        assertEquals("sub eax, 1\nsub eax, 1\njmp return", InjectionPlanner.template(ok.stolen))
        assertTrue(ok.replaced.isEmpty()) // both identical "sub eax, 1" lines count as kept
        assertEquals(listOf(CavePartKind.CODE, CavePartKind.ORIGINAL, CavePartKind.ORIGINAL, CavePartKind.RETURN), ok.parts.map { it.kind })
    }

    private val nop: suspend (String, Long) -> ByteArray = { text, _ -> ByteArray(text.lines().size) { 0x90.toByte() } }

    /** Target Code: the Source instructions, "nop", "jmp return" (the old "original code before my code"). */
    private fun before(hook: Long, window: ByteArray, cave: CaveSpace) =
        CaveScript.source(InjectionPlanner.sourceFor(hook, window, cave.address, cave.capacity)) + "\nnop\njmp return"

    @Test fun farCaveUsesAbsoluteJumpsAndMovesBranches() = runBlocking {
        val hook = 0x40_0000L
        val region = MemoryRegion("executable", hook, hook + 0x10000, 0, MemoryRegion.PROT_READ or MemoryRegion.PROT_EXEC)
        // mov eax,1 ; mov eax,2 ; mov eax,3  (15 bytes ≥ 14)
        val window = Hex.decode("B801000000B802000000B803000000") + ByteArray(100) { 0x90.toByte() }
        val far = 0x20_0000_0000L
        val farCave = CaveSpace(far, 256, CaveKind.ALLOCATED, ByteArray(256))
        val inj = InjectionPlanner.plan(hook, window, region, farCave, before(hook, window, farCave), assemble = nop)
        assertEquals(HookJump.ABS64, inj.jump)
        assertEquals(3, inj.stolen.size)
        assertEquals("FF2500000000" + Hex.encode(com.ps4smartcheat.core.util.LE.bytes64(far)) + "90", Hex.encode(inj.hookOn))
        assertEquals(listOf("mov", "mov", "mov", "nop", "jmp"), inj.caveListing.map { it.mnemonic })
        assertEquals("FF2500000000" + Hex.encode(com.ps4smartcheat.core.util.LE.bytes64(hook + 15)), Hex.encode(inj.caveOn.copyOfRange(16, 30)))
        assertTrue(inj.warnings.any { it.contains("14-byte") })
        assertTrue(inj.warnings.any { it.contains("cannot be saved") })

        // A short conditional branch moved 256 MiB away becomes a near one that still targets the original code.
        val jcc = Hex.decode("7520B801000000") + ByteArray(100) { 0x90.toByte() }
        val near = hook + 0x1000_0000L
        val nearCave = CaveSpace(near, 256, CaveKind.ALLOCATED, ByteArray(256))
        val moved = InjectionPlanner.plan(hook, jcc, region, nearCave, before(hook, jcc, nearCave), assemble = nop)
        assertEquals(HookJump.REL32, moved.jump)
        val jne = moved.caveListing.first()
        assertEquals(Flow.CONDITIONAL_JUMP, jne.flow)
        assertEquals(6, jne.length)
        assertEquals(hook + 0x22, jne.branchTarget)
        assertTrue(moved.warnings.any { it.contains("control-flow") })
        // A RIP-relative store moved 128 GiB away: below 4 GiB iced re-encodes it EIP-relative, still the same variable…
        val ripWindow = DemoGame.SPEND_CODE.copyOfRange(6, 16) + Hex.decode("B801000000") + ByteArray(100) { 0x90.toByte() }
        val low = InjectionPlanner.plan(DemoGame.SUB_ONE, ripWindow, region.copy(start = 0x40_0000L), farCave, before(DemoGame.SUB_ONE, ripWindow, farCave), assemble = nop)
        assertEquals(DemoGame.COINS_ADDRESS, low.caveListing.single { it.writesMemory }.ripTarget)
        // …but a variable above 4 GiB (as on the PS4) cannot be reached from there: refused, not silently broken.
        val high = 0x9_0000_0000L
        val highRegion = MemoryRegion("executable", high, high + 0x10000, 0, MemoryRegion.PROT_READ or MemoryRegion.PROT_EXEC)
        val highWindow = Hex.decode("890510000000" + "B801000000" + "B802000000") + ByteArray(100) { 0x90.toByte() }
        try {
            InjectionPlanner.plan(high, highWindow, highRegion, farCave, before(high, highWindow, farCave), assemble = nop)
            fail("no exception")
        } catch (e: CodePatchException) {
            assertTrue(e.message!!, e.message!!.contains("cannot be moved"))
        }
    }

    @Test fun stateTellsOnOffHalfAndMismatch() = runBlocking {
        val region = MemoryRegion("executable", 0x1000, 0x2000, 0, MemoryRegion.PROT_READ or MemoryRegion.PROT_EXEC)
        val inj = InjectionPlanner.plan(0x1000, Hex.decode("83E80183E801C3") + ByteArray(100), region, CaveSpace(0x1E00, 64, CaveKind.MODULE_PADDING, ByteArray(64)), "nop\njmp return", assemble = nop)
        assertEquals(InjectionState.OFF, inj.state(inj.hookOff, inj.caveOff))
        assertEquals(InjectionState.ON, inj.state(inj.hookOn, inj.caveOn))
        assertEquals(InjectionState.CAVE_ONLY, inj.state(inj.hookOff, inj.caveOn))
        assertEquals(InjectionState.MISMATCH, inj.state(inj.hookOn, inj.caveOff))
        assertEquals(InjectionState.MISMATCH, inj.state(ByteArray(6), inj.caveOn))
    }

    // ------------------------------------------------------------------ end to end in the mock game

    @Test fun injectedCodeRunsWithTheMovedOriginalAndIsRemovedCleanly() = runBlocking {
        connect()
        // Hook "sub eax, 1": the jump (5 bytes) also takes "mov [rip+…], eax", which must be re-encoded for the cave.
        val inj = plan(DemoGame.SUB_ONE, moduleCave(DemoGame.SUB_ONE), "mov eax, 1000")
        assertEquals(listOf("sub", "mov"), inj.stolen.map { it.mnemonic })
        assertEquals(DemoGame.STORE_COINS + 6, inj.returnAddress)
        val moved = inj.caveListing.single { it.mnemonic == "mov" && it.writesMemory }
        assertEquals(DemoGame.COINS_ADDRESS, moved.ripTarget) // same variable from the new place
        assertEquals(InjectionState.OFF, writer.state(pid, inj))
        assertTrue(inj.warnings.none { it.contains("zero bytes inside") }) // page padding at the end of the code
        val inner = InjectionPlanner.plan(0x1000, Hex.decode("83E80183E801C3") + ByteArray(100), null, CaveSpace(0x1E00, 64, CaveKind.MODULE_PADDING, ByteArray(64)), "nop\njmp return", assemble = nop)
        assertTrue(inner.warnings.any { it.contains("zero bytes inside") })

        // Read-only by default: nothing can be written.
        val readOnly = InjectionWriter(client, MemoryEditor(client, { EditPolicy() }))
        try { readOnly.prepare(pid, "eboot.bin", inj, true); fail("no exception") } catch (_: EditDeniedException) {}

        val steps = writer.prepare(pid, "eboot.bin", inj, true)
        assertEquals(listOf("cave 1/1", "jump"), steps.map { it.label }) // cave first, jump last
        val on = writer.execute(pid, inj, steps, true)
        assertTrue(on.message, on.ok)
        assertEquals(InjectionState.ON, on.stateAfter)

        val trace = DemoGame.spendCoin(server)
        assertEquals(999, coins) // mov eax, 1000 then the original sub 1 and store
        assertTrue(trace.any { it in inj.caveRange })
        assertTrue(DemoGame.SPEND_ROUTINE + 15 in trace) // returned to the routine's ret
        assertEquals(DemoGame.GAME_LOOP + 7, trace.last()) // and on up to its callers

        // ON twice is refused; OFF restores the jump first, then the padding.
        try { writer.prepare(pid, "eboot.bin", inj, true); fail("no exception") } catch (_: EditDeniedException) {}
        val offSteps = writer.prepare(pid, "eboot.bin", inj, false)
        assertEquals(listOf("jump", "cave 1/1"), offSteps.map { it.label })
        assertTrue(writer.execute(pid, inj, offSteps, false).ok)
        assertArrayEquals(inj.hookOff, server.peek(pid, inj.hookAddress, inj.hookOff.size))
        assertArrayEquals(inj.caveOff, server.peek(pid, inj.caveAddress, inj.caveOff.size))
        DemoGame.spendCoin(server)
        assertEquals(998, coins)
    }

    @Test fun replacingTheOriginalSkipsIt() = runBlocking {
        connect()
        // Target Code without the Source instructions: they are replaced.
        val inj = plan(DemoGame.SUB_ONE, moduleCave(DemoGame.SUB_ONE)) { "nop\njmp return" }
        assertEquals(listOf("sub eax, 1", "mov [0x500120], eax"), inj.replaced.map { it.text })
        assertTrue(inj.warnings.any { it.contains("no longer run") })
        assertTrue(switch(inj, true).ok)
        repeat(3) { DemoGame.spendCoin(server) }
        assertEquals(5000, coins) // neither the sub nor the store run any more
    }

    @Test fun theTemplateKeepsTheGameBehaviourUnchanged() = runBlocking {
        connect()
        val cave = moduleCave(DemoGame.SUB_ONE)
        val window = client.readMemory(pid, DemoGame.SUB_ONE, InjectionPlanner.HOOK_WINDOW)
        val source = InjectionPlanner.sourceFor(DemoGame.SUB_ONE, window, cave.address, cave.capacity)
        // Source Code (read-only) and the Target Code it starts with.
        assertEquals("sub eax, 1\nmov [0x500120], eax", CaveScript.source(source))
        assertEquals("sub eax, 1\nmov [0x500120], eax\njmp return", InjectionPlanner.template(source))
        val inj = plan(DemoGame.SUB_ONE, cave) { InjectionPlanner.template(source) }
        assertEquals(listOf(CavePartKind.ORIGINAL, CavePartKind.ORIGINAL, CavePartKind.RETURN), inj.parts.map { it.kind })
        assertTrue(inj.replaced.isEmpty())
        assertTrue(switch(inj, true).ok)
        DemoGame.spendCoin(server)
        assertEquals(4999, coins)
    }

    @Test fun jmpReturnCanBeUsedSeveralTimesAndConditionally() = runBlocking {
        connect()
        // Coins below 100 are no longer spent: the first "return" skips the original code.
        val inj = plan(DemoGame.SUB_ONE, moduleCave(DemoGame.SUB_ONE)) { src ->
            "cmp eax, 100\njl return   // poor: keep the coins\n$src\njmp return"
        }
        val jl = inj.caveListing.single { it.mnemonic == "jl" }
        assertEquals(inj.returnAddress, jl.branchTarget)
        assertEquals(inj.returnAddress, inj.caveListing.last().branchTarget)
        assertTrue(switch(inj, true).ok)
        DemoGame.spendCoin(server)
        assertEquals(4999, coins)
        server.pokeInt32(pid, DemoGame.COINS_ADDRESS, 50)
        repeat(3) { DemoGame.spendCoin(server) }
        assertEquals(50, coins)
    }

    @Test fun labelsWorkAcrossTheOriginalInstructions() = runBlocking {
        connect()
        // A forward label right before the moved original code: tops the coins up to 1000 when they are low.
        val inj = plan(DemoGame.SUB_ONE, moduleCave(DemoGame.SUB_ONE)) { src ->
            "cmp eax, 1000\njge rich\nmov eax, 1000\nrich:\n$src\njmp return"
        }
        val rich = inj.labels.entries.single { "rich" in it.value }.key
        assertEquals(inj.parts.first { it.kind == CavePartKind.ORIGINAL }.address, rich)
        val jge = inj.caveListing.single { it.mnemonic == "jge" }
        assertEquals(rich, jge.branchTarget)
        assertEquals(2, jge.length) // the layout settled with a short branch
        assertTrue(inj.describe().contains("rich:"))
        assertTrue(switch(inj, true).ok)
        DemoGame.spendCoin(server)
        assertEquals(4999, coins)
        server.pokeInt32(pid, DemoGame.COINS_ADDRESS, 10)
        DemoGame.spendCoin(server)
        assertEquals(999, coins)
    }

    @Test fun originalCodeDbAndJmpReturnNeedNoAssembler() = runBlocking {
        connect()
        val regions = client.getMemoryRegions(pid)
        val window = client.readMemory(pid, DemoGame.SUB_ONE, InjectionPlanner.HOOK_WINDOW)
        val cave = moduleCave(DemoGame.SUB_ONE)
        // Spacing and case of the Source lines do not matter; "db" adds raw bytes (here: sub eax, 1 once more).
        val target = "SUB  EAX,1\ndb 83 E8 01\nmov [0x500120],eax\njmp return"
        val inj = InjectionPlanner.plan(DemoGame.SUB_ONE, window, regions.regionFor(DemoGame.SUB_ONE), cave, target) { _, _ -> fail("assembler used"); ByteArray(0) }
        assertEquals(listOf(CavePartKind.ORIGINAL, CavePartKind.BYTES, CavePartKind.ORIGINAL, CavePartKind.RETURN), inj.parts.map { it.kind })
        assertTrue(switch(inj, true).ok)
        DemoGame.spendCoin(server)
        assertEquals(4998, coins)
    }

    @Test fun replacingMoreInstructionsThanTheJumpNeeds() = runBlocking {
        connect()
        // Hook the load (6 bytes are enough for the jump) but replace the load and the sub (9 bytes).
        val inj = plan(DemoGame.LOAD_COINS, moduleCave(DemoGame.LOAD_COINS), replaceBytes = 9) { src -> "$src\njmp return" }
        assertEquals(listOf("mov", "sub"), inj.stolen.map { it.mnemonic })
        assertEquals(DemoGame.STORE_COINS, inj.returnAddress)
        assertEquals("E9", Hex.encode(inj.hookOn.copyOf(1)))
        assertEquals(9, inj.hookOn.size) // jump + 4 NOPs
        assertEquals(DemoGame.COINS_ADDRESS, inj.caveListing.first().ripTarget) // the moved load still reads the coins
        assertTrue(switch(inj, true).ok)
        DemoGame.spendCoin(server)
        assertEquals(4999, coins)
    }

    @Test fun targetCodeMistakesAreRefusedBeforeAnythingIsWritten() = runBlocking {
        connect()
        val cave = moduleCave(DemoGame.SUB_ONE)
        fun refused(target: String, expect: String) = runBlocking {
            try { plan(DemoGame.SUB_ONE, cave) { target.replace("SRC", it) }; fail(target) } catch (e: CodePatchException) {
                assertTrue("${e.message} / $expect", e.message!!.contains(expect))
            }
        }
        refused("SRC", "must end with \"jmp return\"") // would run into the bytes after the cave
        refused("// only a comment", "empty")
        refused("return:\nSRC\njmp return", "reserved")
        refused("x:\nx:\nSRC\njmp return", "more than once")
        refused("eax:\nSRC\njmp return", "register name")
        refused("db 0x123\nSRC\njmp return", "not a byte")
        refused("skip:\nmov dword ptr [skip], 1\nSRC\njmp return", "not memory operands")
        // A cave more than 2 GiB away: only the absolute "jmp return" can go back.
        val region = MemoryRegion("executable", 0x40_0000L, 0x41_0000L, 0, MemoryRegion.PROT_READ or MemoryRegion.PROT_EXEC)
        val far = CaveSpace(0x20_0000_0000L, 256, CaveKind.ALLOCATED, ByteArray(256))
        val window = Hex.decode("B801000000B802000000B803000000") + ByteArray(100) { 0x90.toByte() }
        try { InjectionPlanner.plan(0x40_0000L, window, region, far, "cmp eax, 1\nje return\njmp return", assemble = nop); fail("no exception") } catch (e: CodePatchException) {
            assertTrue(e.message!!, e.message!!.contains("2 GiB"))
        }
        val ok = InjectionPlanner.plan(0x40_0000L, window, region, far, "cmp eax, 1\njne go\njmp return\ngo:\njmp return", assemble = nop)
        assertEquals(2, ok.parts.count { it.kind == CavePartKind.RETURN })
        assertTrue(ok.parts.filter { it.kind == CavePartKind.RETURN }.all { it.bytes.size == 14 })
        assertEquals(3, ok.replaced.size)
    }

    @Test fun failedEnableIsUndoneAndNeverLeavesTheJump() = runBlocking {
        connect()
        val inj = plan(DemoGame.SUB_ONE, moduleCave(DemoGame.SUB_ONE), "mov eax, 7")
        val steps = writer.prepare(pid, "eboot.bin", inj, true)
        server.faults.ignoreWrites = true // writes are acknowledged but do not stick
        val r = writer.execute(pid, inj, steps, true)
        server.faults.ignoreWrites = false
        assertFalse(r.ok)
        assertEquals(0, r.written)
        assertEquals(InjectionState.OFF, writer.state(pid, inj))
        DemoGame.spendCoin(server)
        assertEquals(4999, coins)
    }

    @Test fun allocatedCaveIsValidatedUsedAndFreed() = runBlocking {
        connect()
        val before = client.getMemoryRegions(pid)
        val a = alloc.allocateNear(pid, DemoGame.SUB_ONE, 256)
        assertTrue(before.none { it.contains(a.address) })
        assertEquals(DemoGame.TEXT_START + 0x10000, a.address) // first free 16 KiB page above the hint
        val cave = CaveSpace(a.address, a.length, CaveKind.ALLOCATED, client.readMemory(pid, a.address, a.length))
        val inj = plan(DemoGame.SUB_ONE, cave, "mov eax, 50")
        assertEquals(HookJump.REL32, inj.jump)
        assertTrue(switch(inj, true).ok)
        DemoGame.spendCoin(server)
        assertEquals(49, coins)
        // OFF only removes the jump; the allocated code stays until it is freed.
        val off = writer.prepare(pid, "eboot.bin", inj, false)
        assertEquals(listOf("jump"), off.map { it.label })
        assertTrue(writer.execute(pid, inj, off, false).ok)
        assertEquals(InjectionState.CAVE_ONLY, writer.state(pid, inj))
        DemoGame.spendCoin(server)
        assertEquals(48, coins)
        alloc.free(a)
        assertTrue(client.getMemoryRegions(pid).none { it.contains(a.address) })
        // The library refuses session-only injections.
        try { InjectionEntries.build(inj, "x", null, client.getMemoryRegions(pid)) { "id" }; fail("no exception") } catch (_: IllegalArgumentException) {}
    }

    @Test fun allocationRepliesAreNeverTrusted() = runBlocking {
        connect()
        // ps4debug-NG answers CMD_SUCCESS with the hint when the kernel call fails.
        server.faults.allocFails = true
        for (hint in listOf(DemoGame.SUB_ONE, DemoGame.TEXT_START)) {
            try { alloc.allocateNear(pid, hint, 256); fail("no exception") } catch (e: CaveAllocationException) {
                assertTrue(e.message!!, e.message!!.contains("did not allocate"))
            }
        }
        server.faults.allocFails = false
        server.faults.allocProt = 3 // rw- : code could not run there
        try { alloc.allocateNear(pid, DemoGame.SUB_ONE, 256); fail("no exception") } catch (e: CaveAllocationException) { assertTrue(e.message!!.contains("not rwx")) }
        server.faults.allocProt = 7
        try { alloc.allocateNear(pid, DemoGame.SUB_ONE, CaveAllocator.MAX_ALLOCATION + 1); fail("no exception") } catch (_: CaveAllocationException) {}
        val a = alloc.allocateNear(pid, DemoGame.SUB_ONE, 64)
        server.faults.freeIgnored = true
        try { alloc.free(a); fail("no exception") } catch (e: CaveAllocationException) { assertTrue(e.message!!.contains("still mapped")) }
        // The connection is still usable after all of this.
        assertEquals(5000, client.readMemory(pid, DemoGame.COINS_ADDRESS, 4).let { com.ps4smartcheat.core.util.LE.u32(it, 0).toInt() })
    }

    @Test fun allocationNeedsPs4debugNg() = runBlocking {
        server.faults.brand = null
        connect()
        try { alloc.allocateNear(pid, DemoGame.SUB_ONE, 64); fail("no exception") } catch (_: CodeToolUnavailableException) {}
        assertEquals(0, server.allocRequests.get())
    }

    // ------------------------------------------------------------------ library, GoldHEN

    @Test fun savedInjectionTogglesFromTheLibraryInOrderAndExportsToGoldHen() = runBlocking {
        connect()
        // 15 instructions of 5 bytes = 75 bytes of new code: the cave is stored as two chunks (≤ 64 bytes each).
        val source = (List(14) { "mov eax, 1" } + "mov eax, 300").joinToString("\n")
        val inj = plan(DemoGame.SUB_ONE, moduleCave(DemoGame.SUB_ONE), source)
        val regions = client.getMemoryRegions(pid)
        var n = 0
        val entries = InjectionEntries.build(inj, "Coins 299", null, regions) { "e${++n}" }
        assertEquals(listOf("Coins 299 · cave 1/2", "Coins 299 · cave 2/2", "Coins 299 · jump"), entries.map { it.name })
        assertTrue(entries.all { it.group == "Coins 299" && it.isPatch })
        assertEquals(source + "\nsub eax, 1\nmov [0x500120], eax\njmp return", entries.last().assembly)
        assertNotNull(entries.last().signature)

        // Stored, read back after a "restart".
        val repo = CheatRepository(tmp.root.resolve("cheats.json"))
        repo.load()
        val p = repo.createProfile("Demo", "MOCK00001", "01.00", "eboot.bin")
        entries.forEach { repo.upsertCheat(p.id, it) }
        val stored: CheatProfile = CheatRepository(tmp.root.resolve("cheats.json")).also { it.load() }.profiles.value.single()
        assertEquals(listOf(inj.caveAddress until inj.caveAddress + inj.caveOn.size).map { it.first }, InjectionEntries.reservedCaves(stored, regions).map { it.first }.take(1))

        val file = CodeCheats.asGoldHenFile(stored)!!
        val mod = file.mods.single()
        assertEquals(3, mod.patches.size)
        val readsBefore = server.readRequests.get()
        var check = GoldHenImport.check(client, pid, file, mod, regions)
        assertTrue(check.canEnable)
        assertEquals(2, server.readRequests.get() - readsBefore) // the two cave chunks in one read, the jump in another
        assertEquals(listOf(0, 1, 2), check.writeOrder(true))

        // Interrupted toggle: only the first cave chunk written → partial; Enable completes only what is missing.
        val p0 = mod.patches[0]
        assertTrue(editor.execute(editor.planBytes(pid, "eboot.bin", check.addresses[0], p0.on)) is WriteOutcome.Verified)
        check = GoldHenImport.check(client, pid, file, mod, regions)
        assertTrue(check.partial && check.canEnable && check.canDisable)
        assertEquals(listOf(1, 2), check.writeOrder(true))
        for (i in check.writeOrder(true)) {
            assertTrue(editor.execute(editor.planBytes(pid, "eboot.bin", check.addresses[i], mod.patches[i].on)) is WriteOutcome.Verified)
        }
        check = GoldHenImport.check(client, pid, file, mod, regions)
        assertEquals(PatchState.ON, check.state)
        assertEquals(InjectionState.ON, writer.state(pid, inj))
        DemoGame.spendCoin(server)
        assertEquals(299, coins)

        // OFF in reverse: the jump goes first.
        assertEquals(listOf(2, 1, 0), check.writeOrder(false))

        val export = GoldHenExporter.export(stored, "Demo", emptyList())
        assertTrue(export.errors.toString(), export.errors.isEmpty())
        val back = GoldHenImport.parse(export.json!!).mods.single()
        assertEquals(listOf(inj.caveAddress - DemoGame.TEXT_START, inj.caveAddress - DemoGame.TEXT_START + 64, DemoGame.SUB_ONE - DemoGame.TEXT_START), back.patches.map { it.offset })
        assertNull(GoldHenImport.mismatch(GoldHenImport.parse(export.json!!), "MOCK00001", "eboot.bin"))
    }

    @Test fun planningOverAPatchThatIsOnIsRefused() = runBlocking {
        connect()
        val inj = plan(DemoGame.SUB_ONE, moduleCave(DemoGame.SUB_ONE), "mov eax, 1000")
        assertTrue(switch(inj, true).ok)
        val regions = client.getMemoryRegions(pid)
        val window = client.readMemory(pid, DemoGame.SUB_ONE, InjectionPlanner.HOOK_WINDOW)
        assertEquals(0xE9.toByte(), window[0]) // the hook now holds the jump
        suspend fun replan(known: List<AppliedPatch>) =
            InjectionPlanner.plan(DemoGame.SUB_ONE, window, regions.regionFor(DemoGame.SUB_ONE), moduleCave(DemoGame.SUB_ONE + 0x40), "nop\njmp return", known = known, assemble = nop)

        // Known as this session's injection, or as library entries: refused, nothing planned.
        try { replan(AppliedPatches.of("Coins", inj)); fail("no exception") } catch (e: CodePatchException) {
            assertTrue(e.message!!, e.message!!.contains("currently changed by \"Coins (jump)\""))
        }
        var n = 0
        val saved = CheatProfile("p", "Demo", "MOCK00001", "01.00", "eboot.bin", cheats = InjectionEntries.build(inj, "Coins", null, regions) { "e${++n}" })
        try { replan(AppliedPatches.fromProfile(saved, regions)); fail("no exception") } catch (e: CodePatchException) {
            assertTrue(e.message!!, e.message!!.contains("Coins · jump"))
        }
        // Code patches too.
        try {
            CodePatchPlanner.plan(DemoGame.SUB_ONE, window, Hex.decode("90"), "nop", regions.regionFor(DemoGame.SUB_ONE), AppliedPatches.of("Coins", inj)); fail("no exception")
        } catch (e: CodePatchException) { assertTrue(e.message!!.contains("currently changed")) }

        // Unknown to the app (e.g. enabled by GoldHEN): the hook now starts with a jmp, which is refused as well.
        try { replan(emptyList()); fail("no exception") } catch (e: CodePatchException) { assertTrue(e.message!!, e.message!!.contains("is a jmp")) }

        // Switched OFF, the original code is back and the hook can be planned again.
        assertTrue(switch(inj, false).ok)
        val fresh = client.readMemory(pid, DemoGame.SUB_ONE, InjectionPlanner.HOOK_WINDOW)
        InjectionPlanner.plan(DemoGame.SUB_ONE, fresh, regions.regionFor(DemoGame.SUB_ONE), moduleCave(DemoGame.SUB_ONE), "nop\njmp return", known = AppliedPatches.of("Coins", inj), assemble = nop)
        Unit
    }

    @Test fun anInjectionReadsTheMemoryMapOncePerSwitch() = runBlocking {
        connect()
        val counting = object : com.ps4smartcheat.core.backend.DebugBackend by client {
            var maps = 0
            override suspend fun getMemoryRegions(pid: Int) = client.getMemoryRegions(pid).also { maps++ }
        }
        val countingWriter = InjectionWriter(counting, MemoryEditor(counting, { EditPolicy(editingEnabled = true, allowNonWritableRegions = true) }))
        // 15 × 5 bytes of code + the original instructions: a cave of two chunks.
        val inj = plan(DemoGame.SUB_ONE, moduleCave(DemoGame.SUB_ONE), (List(14) { "mov eax, 1" } + "mov eax, 300").joinToString("\n"))
        val steps = countingWriter.prepare(pid, "eboot.bin", inj, true)
        assertEquals(listOf("cave 1/2", "cave 2/2", "jump"), steps.map { it.label })
        assertEquals(1, counting.maps) // was one per part
        assertTrue(countingWriter.execute(pid, inj, steps, true).ok)
        assertEquals(1, counting.maps)
    }

    // ------------------------------------------------------------------ one-shot flag

    /** "mov eax, 1000" only the first time the routine runs, then the original instructions every time. */
    private suspend fun oneShot(cave: CaveSpace? = null): CodeInjection = plan(DemoGame.SUB_ONE, cave ?: moduleCave(DemoGame.SUB_ONE)) { src ->
        OneShotFlag.guard("once_done").replace("\n\nonce_done:", "\nmov eax, 1000\nonce_done:") + "\n$src\njmp return"
    }

    @Test fun oneShotFlagRunsTheCodeOnceWithoutChangingCodeBytes() = runBlocking {
        connect()
        val inj = oneShot()
        assertTrue(inj.usesFlag)
        assertNull(inj.flagAddress) // planned against a stand-in: must be bound first
        assertEquals(2, inj.flagFields.size) // cmp and mov address the flag
        try { writer.prepare(pid, "eboot.bin", inj, true); fail("no exception") } catch (e: EditDeniedException) {
            assertTrue(e.message!!, e.message!!.contains("not allocated"))
        }

        val flag = alloc.allocateNear(pid, inj.caveAddress, OneShotFlag.SIZE)
        assertArrayEquals(ByteArray(OneShotFlag.SIZE), server.peek(pid, flag.address, OneShotFlag.SIZE)) // starts at 0
        val bound = inj.withFlag(flag.address)
        assertEquals(flag.address, bound.flagAddress)
        assertEquals(listOf(flag.address, flag.address), bound.caveListing.mapNotNull { it.ripTarget }.filter { it == flag.address })
        assertTrue(switch(bound, true).ok)
        val cave = server.peek(pid, bound.caveAddress, bound.caveOn.size)

        DemoGame.spendCoin(server)
        assertEquals(999, coins) // first run: mov eax, 1000, then the original sub 1 and store
        assertEquals(1.toByte(), server.peek(pid, flag.address, 1)[0])
        DemoGame.spendCoin(server)
        DemoGame.spendCoin(server)
        assertEquals(997, coins) // later runs skip the one-shot code
        assertArrayEquals(cave, server.peek(pid, bound.caveAddress, bound.caveOn.size)) // code bytes never change
        assertEquals(InjectionState.ON, writer.state(pid, bound))

        // OFF, then the flag memory is freed (only after the jump is gone).
        assertTrue(switch(bound, false).ok)
        alloc.free(flag)
        assertTrue(client.getMemoryRegions(pid).none { it.contains(flag.address) })
        DemoGame.spendCoin(server)
        assertEquals(996, coins)
    }

    @Test fun oneShotInjectionIsSavedWithoutSessionAddressesAndRebindsInANewSession() = runBlocking {
        connect()
        val inj = oneShot()
        val first = alloc.allocateNear(pid, inj.caveAddress, OneShotFlag.SIZE)
        val bound = inj.withFlag(first.address)
        val regions = client.getMemoryRegions(pid)
        var n = 0
        val entries = InjectionEntries.build(bound, "Once", null, regions) { "e${++n}" }
        // Saved: the flag displacements are 0, never this session's flag; their positions are kept.
        val caves = entries.filter { it.usesFlag }
        assertTrue(caves.isNotEmpty())
        val saved = Hex.decode(entries.filter { it.name.contains("cave") }.joinToString("") { it.patchBytes!! })
        assertArrayEquals(bound.caveTemplate, saved)
        assertTrue(caves.all { e -> e.flagFields!!.all { f -> (0 until 4).all { Hex.decode(e.patchBytes!!)[f.at + it] == 0.toByte() } } })
        // Survives the JSON store.
        val repo = CheatRepository(tmp.root.resolve("cheats.json")).also { it.load() }
        val p = repo.createProfileWithCheats("MOCK00001", "MOCK00001", "01.00", "eboot.bin", entries)
        val stored = CheatRepository(tmp.root.resolve("cheats.json")).also { it.load() }.profile(p.id)!!
        assertEquals(entries.map { it.flagFields }, stored.cheats.map { it.flagFields })
        // GoldHEN cannot allocate the flag: the export leaves it out and says why.
        val export = GoldHenExporter.export(stored.copy(titleId = "CUSA12345"), "Demo", emptyList())
        assertNull(export.json)
        assertTrue(export.skipped.toString(), export.skipped.single().contains("one-shot flag"))

        // Switched ON from the library in this session: allocate, bind, write in order.
        val file = CodeCheats.asGoldHenFile(stored)!!
        val mod = file.mods.single()
        assertTrue(mod.applicable && mod.usesFlag)
        var check = GoldHenImport.check(client, pid, file, mod, regions)
        assertTrue(check.canEnable)
        assertNull(check.boundFlag())
        fun enable(flag: Long) {
            for (i in check.writeOrder(true)) {
                val out = runBlocking { editor.execute(editor.planBytes(pid, "eboot.bin", check.addresses[i], mod.patches[i].onFor(check.addresses[i], flag))) }
                assertTrue(out is WriteOutcome.Verified)
            }
        }
        enable(first.address)
        check = GoldHenImport.check(client, pid, file, mod, regions)
        assertEquals(PatchState.ON, check.state) // bound fields count as ON
        assertEquals(first.address, check.boundFlag())
        DemoGame.spendCoin(server)
        assertEquals(999, coins)
        // Session check agrees.
        assertTrue(com.ps4smartcheat.core.validate.SessionValidator.validate(client, pid, regions, profile = stored, processName = "eboot.bin").items
            .all { it.validity == com.ps4smartcheat.core.validate.Validity.ACTIVE })

        // OFF and free; then a "new session": a new flag at 0, bound to the same saved bytes, runs the code once again.
        for (i in check.writeOrder(false)) {
            assertTrue(editor.execute(editor.planBytes(pid, "eboot.bin", check.addresses[i], mod.patches[i].off)) is WriteOutcome.Verified)
        }
        alloc.free(first)
        check = GoldHenImport.check(client, pid, file, mod, regions)
        assertEquals(PatchState.OFF, check.state)
        val second = alloc.allocateNear(pid, check.flagHint()!!, OneShotFlag.SIZE)
        assertArrayEquals(ByteArray(OneShotFlag.SIZE), server.peek(pid, second.address, OneShotFlag.SIZE))
        enable(second.address)
        assertEquals(second.address, GoldHenImport.check(client, pid, file, mod, regions).boundFlag())
        server.pokeInt32(pid, DemoGame.COINS_ADDRESS, 5000)
        DemoGame.spendCoin(server)
        assertEquals(999, coins) // once more in the new session
        DemoGame.spendCoin(server)
        assertEquals(998, coins)
    }

    @Test fun flagSyntaxAndSavedPartsAreChecked() {
        val known = emptyList<AsmInstruction>()
        try { CaveScript.parse("mov byte ptr [flag+1], 1\njmp return", known); fail("no exception") } catch (e: CodePatchException) { assertTrue(e.message!!.contains("[flag]")) }
        try { CaveScript.parse("flag:\njmp return", known); fail("no exception") } catch (e: CodePatchException) { assertTrue(e.message!!.contains("reserved")) }
        try { CaveScript.parse("jmp flag", known); fail("no exception") } catch (_: CodePatchException) {}
        assertTrue(CaveScript.usesFlag(CaveScript.parse("CMP BYTE PTR [ Flag ], 0\njmp return", known)))
        // Saved parts never split a displacement.
        val fields = listOf(FlagField(62, 67), FlagField(130, 135))
        val starts = OneShotFlag.chunkStarts(200, 64, fields)
        assertEquals(listOf(0, 62, 126, 190), starts)
        assertTrue(fields.all { f -> starts.none { it > f.at && it < f.at + 4 } })
        assertEquals(listOf(FlagField(0, 5)), OneShotFlag.fieldsIn(fields, 62, 126))
        // ON = equal outside the fields and every field bound.
        val template = byteArrayOf(0x80.toByte(), 0x3D, 0, 0, 0, 0, 0)
        val f = listOf(FlagField(2, 7))
        assertTrue(OneShotFlag.matchesOn(OneShotFlag.bind(template, 0x1000, f, 0x5000), template, f))
        assertFalse(OneShotFlag.matchesOn(template, template, f)) // unbound
        assertEquals(0x5000L, OneShotFlag.boundTo(OneShotFlag.bind(template, 0x1000, f, 0x5000), 0x1000, f))
    }

    @Test fun reEnablingAnAllocatedOneShotCaveRebindsItToTheNewFlag() = runBlocking {
        connect()
        // An allocated cave keeps its code after OFF (only the jump is removed), still addressing the old flag.
        val caveMem = alloc.allocateNear(pid, DemoGame.SUB_ONE, 256)
        val inj = oneShot(CaveSpace(caveMem.address, caveMem.length, CaveKind.ALLOCATED, client.readMemory(pid, caveMem.address, caveMem.length)))
        val first = alloc.allocateNear(pid, inj.caveAddress, OneShotFlag.SIZE)
        val on1 = inj.withFlag(first.address)
        assertTrue(switch(on1, true).ok)
        DemoGame.spendCoin(server)
        assertEquals(999, coins)
        assertTrue(switch(on1, false).ok)
        assertEquals(InjectionState.CAVE_ONLY, writer.state(pid, on1))
        // The app frees the old flag after OFF; the next ON gets another one.
        val second = alloc.allocateNear(pid, inj.caveAddress, OneShotFlag.SIZE)
        alloc.free(first)
        assertNotEquals(first.address, second.address)
        val on2 = inj.withFlag(second.address)
        val steps = writer.prepare(pid, "eboot.bin", on2, true)
        assertTrue(steps.map { it.label }.toString(), steps.first().label.startsWith("cave")) // the cave is rewritten first…
        assertEquals("jump", steps.last().label) // …then the jump
        assertTrue(writer.execute(pid, on2, steps, true).ok)
        assertEquals(second.address, OneShotFlag.boundTo(server.peek(pid, inj.caveAddress, inj.caveOn.size), inj.caveAddress, inj.flagFields))
        server.pokeInt32(pid, DemoGame.COINS_ADDRESS, 5000)
        DemoGame.spendCoin(server) // runs against the new flag (the old one is unmapped: a read there would fail)
        assertEquals(999, coins)
        assertEquals(1, server.peek(pid, second.address, 1)[0].toInt())
        // A cave already bound to this flag is not rewritten.
        assertTrue(switch(on2, false).ok)
        // (the flag read 1, so resetting it to 0 is proposed — confirmed like any write)
        assertEquals(listOf("flag reset", "jump"), writer.prepare(pid, "eboot.bin", on2, true).map { it.label })
    }

    @Test fun theFlagIsFreedOnlyWhenNothingCanReachIt() = runBlocking {
        connect()
        val (bound, flag) = writer.allocateFlag(pid, oneShot(), alloc)
        assertEquals(flag.address, bound.flagAddress)
        assertTrue(switch(bound, true).ok)
        assertFalse(writer.releaseFlag(pid, bound, flag, alloc)) // ON: kept
        assertTrue(client.getMemoryRegions(pid).any { it.contains(flag.address) })
        assertTrue(switch(bound, false).ok)
        assertTrue(writer.releaseFlag(pid, bound, flag, alloc)) // OFF: freed
        assertTrue(client.getMemoryRegions(pid).none { it.contains(flag.address) })
    }

    @Test fun libraryOneShotSwitchAllocatesCancelsAndReportsFailures() = runBlocking {
        connect()
        val (bound, first) = writer.allocateFlag(pid, oneShot(), alloc)
        val regions = client.getMemoryRegions(pid)
        var n = 0
        val profile = CheatProfile("p", "Demo", "MOCK00001", "01.00", "eboot.bin", cheats = InjectionEntries.build(bound, "Once", null, regions) { "e${++n}" })
        alloc.free(first) // saved earlier; this is a new session
        val file = CodeCheats.asGoldHenFile(profile)!!
        val mod = file.mods.single()
        val switch = com.ps4smartcheat.core.cheat.LibrarySwitch(client, editor, alloc)

        // Not confirmed: the flag allocated for the switch is freed again, nothing was written.
        val cancelled = switch.prepare(pid, "eboot.bin", file, mod, enable = true)
        val tmp = cancelled.newFlag!!
        switch.cancel(cancelled)
        assertTrue(client.getMemoryRegions(pid).none { it.contains(tmp.address) })
        assertEquals(PatchState.OFF, GoldHenImport.check(client, pid, file, mod, client.getMemoryRegions(pid)).state)

        // The PS4 does not really allocate: a clear error (the app shows it), nothing written.
        server.faults.allocFails = true
        try { switch.prepare(pid, "eboot.bin", file, mod, enable = true); fail("no exception") } catch (e: CaveAllocationException) {
            assertTrue(e.message!!, e.message!!.contains("did not allocate"))
        }
        server.faults.allocFails = false

        // Confirmed: written in order and bound to the new flag; the one-shot code runs once.
        val on = switch.prepare(pid, "eboot.bin", file, mod, enable = true)
        val r = switch.execute(on)
        assertTrue(r.message, r.ok)
        assertEquals(on.newFlag!!.address, GoldHenImport.check(client, pid, file, mod, client.getMemoryRegions(pid)).boundFlag())
        DemoGame.spendCoin(server)
        DemoGame.spendCoin(server)
        assertEquals(998, coins)
        // Already ON: refused with the check, nothing allocated.
        try { switch.prepare(pid, "eboot.bin", file, mod, enable = true); fail("no exception") } catch (e: com.ps4smartcheat.core.cheat.SwitchRefusedException) {
            assertEquals(PatchState.ON, e.check.state)
        }
        // OFF, then the caller frees the flag.
        assertTrue(switch.execute(switch.prepare(pid, "eboot.bin", file, mod, enable = false)).ok)
        alloc.free(on.newFlag!!)
        assertEquals(PatchState.OFF, GoldHenImport.check(client, pid, file, mod, client.getMemoryRegions(pid)).state)
    }
}
