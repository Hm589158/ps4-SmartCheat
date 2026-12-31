//! C interface to iced-x86 (MIT) for Kotlin/Native. The field order of the output array is mirrored in
//! `X86Decoder.native.kt`; Android uses the Java build of the same iced version instead of this crate.

use iced_x86::{
    BlockEncoder, BlockEncoderOptions, Code, Decoder, DecoderError, DecoderOptions, Formatter, Instruction,
    InstructionBlock, InstructionInfoFactory, IntelFormatter, OpKind, Register,
};
use std::cell::RefCell;

/// Number of `i64` values written by [`smartcheat_x86_decode`].
pub const FIELDS: usize = 100;
const MAX_OPS: usize = 5;
const MAX_REGS: usize = FIELDS - 36;

fn formatter() -> IntelFormatter {
    let mut f = IntelFormatter::new();
    let o = f.options_mut();
    o.set_hex_prefix("0x");
    o.set_hex_suffix("");
    o.set_uppercase_hex(true);
    o.set_space_after_operand_separator(true);
    o.set_rip_relative_addresses(false);
    o.set_show_branch_size(false);
    o.set_branch_leading_zeros(false);
    f
}

thread_local! {
    static STATE: RefCell<(IntelFormatter, InstructionInfoFactory)> =
        RefCell::new((formatter(), InstructionInfoFactory::new()));
}

fn put_text(text: &str, out: *mut u8, cap: usize) -> usize {
    let n = text.len().min(cap);
    // SAFETY: the caller guarantees `cap` writable bytes at `out`.
    unsafe { std::ptr::copy_nonoverlapping(text.as_ptr(), out, n) };
    n
}

/// Decodes the instruction at the start of `bytes`. Writes [`FIELDS`] numbers to `out` and the Intel text to `text`;
/// returns the text length.
///
/// # Safety
/// `bytes` must hold `len` bytes, `out` [`FIELDS`] values and `text` `cap` bytes.
#[no_mangle]
pub unsafe extern "C" fn smartcheat_x86_decode(
    bytes: *const u8, len: usize, address: u64, out: *mut i64, text: *mut u8, cap: usize,
) -> usize {
    let data = std::slice::from_raw_parts(bytes, len);
    let o = std::slice::from_raw_parts_mut(out, FIELDS);
    o.fill(0);
    let mut decoder = Decoder::with_ip(64, data, address, DecoderOptions::NONE);
    let ins = decoder.decode();
    let valid = ins.code() != Code::INVALID && ins.len() > 0 && ins.len() <= len;
    o[0] = ins.code() as i64;
    o[1] = ins.len() as i64;
    o[2] = valid as i64;
    o[3] = (decoder.last_error() == DecoderError::NoMoreBytes) as i64;
    if !valid {
        return 0;
    }
    o[4] = ins.flow_control() as i64;
    if ins.is_call_near() || ins.is_jmp_near() || ins.is_jmp_short() || ins.is_jcc_short_or_near() || ins.is_jmp_short_or_near() {
        o[5] = 1;
        o[6] = ins.near_branch_target() as i64;
    }
    if ins.is_ip_rel_memory_operand() {
        o[7] = 1;
        o[8] = ins.ip_rel_memory_address() as i64;
    }
    let co = decoder.get_constant_offsets(&ins);
    o[9] = co.displacement_offset() as i64;
    o[10] = co.displacement_size() as i64;
    o[11] = co.immediate_offset() as i64;
    o[12] = co.immediate_size() as i64;
    let ops = (ins.op_count() as usize).min(MAX_OPS);
    o[13] = ops as i64;
    for i in 0..ops {
        let kind = ins.op_kind(i as u32);
        o[14 + i] = match kind {
            OpKind::Register => 0,
            OpKind::Memory => 1,
            _ => 2,
        };
        if kind == OpKind::Register {
            o[19 + i] = ins.op_register(i as u32) as i64;
        }
        if let Ok(v) = ins.try_immediate(i as u32) {
            o[27] = v as i64;
        }
    }
    o[24] = ins.memory_base() as i64;
    o[25] = ins.memory_index() as i64;
    o[26] = ins.memory_displacement64() as i64;
    STATE.with(|state| {
        let (fmt, info) = &mut *state.borrow_mut();
        let i = info.info(&ins);
        if let Some(m) = i.used_memory().iter().find(|m| m.base() != Register::None || m.index() != Register::None || m.displacement() != 0) {
            o[28] = 1;
            o[29] = m.access() as i64;
            o[30] = m.base() as i64;
            o[31] = m.index() as i64;
            o[32] = m.scale() as i64;
            o[33] = m.displacement() as i64;
            o[34] = m.memory_size().size() as i64;
        }
        let regs = i.used_registers();
        let n = regs.len().min(MAX_REGS);
        o[35] = n as i64;
        for (k, r) in regs.iter().take(n).enumerate() {
            o[36 + k] = r.register() as i64;
        }
        let mut s = String::with_capacity(64);
        fmt.format(&ins, &mut s);
        put_text(&s, text, cap)
    })
}

/// Name of a register number as printed by the formatter. Returns its length, 0 for an unknown number.
///
/// # Safety
/// `text` must hold `cap` bytes.
#[no_mangle]
pub unsafe extern "C" fn smartcheat_x86_register_name(register: u32, text: *mut u8, cap: usize) -> usize {
    match Register::try_from(register as usize) {
        Ok(r) => STATE.with(|s| put_text(s.borrow_mut().0.format_register(r), text, cap)),
        Err(_) => 0,
    }
}

/// Re-encodes one instruction located at `from` for address `to`, keeping its branch and RIP-relative targets.
/// Returns the number of bytes written to `out`, or `-n` with an `n`-byte message in `out`.
///
/// # Safety
/// `bytes` must hold `len` bytes and `out` `cap` bytes.
#[no_mangle]
pub unsafe extern "C" fn smartcheat_x86_relocate(
    bytes: *const u8, len: usize, from: u64, to: u64, out: *mut u8, cap: usize,
) -> isize {
    let data = std::slice::from_raw_parts(bytes, len);
    let ins: Instruction = Decoder::with_ip(64, data, from, DecoderOptions::NONE).decode();
    match BlockEncoder::encode(64, InstructionBlock::new(&[ins], to), BlockEncoderOptions::NONE) {
        Ok(r) if r.code_buffer.len() <= cap => {
            std::ptr::copy_nonoverlapping(r.code_buffer.as_ptr(), out, r.code_buffer.len());
            r.code_buffer.len() as isize
        }
        Ok(_) => -(put_text("encoded instruction too long", out, cap) as isize),
        Err(e) => -(put_text(&e.to_string(), out, cap).max(1) as isize),
    }
}
