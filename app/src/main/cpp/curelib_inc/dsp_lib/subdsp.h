/*
 *******************************************************************************
 *  [subdsp.h]
 *
 *  This program is under the terms of the GPLv3.
 *  https://www.gnu.org/licenses/gpl-3.0.html
 *
 *  Copyright(c) 2017 Keshikan (www.keshikan.net)
 *
 *  Portable C replacements for the ARM assembly helpers (Android port).
 *******************************************************************************
 */
#ifndef SUBDSP_H_
#define SUBDSP_H_

#include <stdint.h>

/* SMULWB: signed multiply, word x halfword, return top 32 bits of the
 * 48-bit product (i.e. (op1 * (int16_t)op2) >> 16). */
static inline int32_t __SMULWB(uint32_t op1, uint32_t op2)
{
  return (int32_t)(((int64_t)(int32_t)op1 * (int64_t)(int16_t)op2) >> 16);
}

/* VCVT.U32.F32: convert float to unsigned int (truncation, saturating). */
static inline uint32_t __VCVTF32U32(float op1)
{
  if (!(op1 > 0.0f)) return 0;
  if (op1 >= 4294967296.0f) return 0xFFFFFFFFu;
  return (uint32_t)op1;
}


#ifndef PI
#define PI 3.14159265358979323846f
#endif

/* Portable replacements for ARM DSP intrinsics. */
static inline int32_t __SSAT(int32_t v, int bits)
{
  int32_t hi = (1 << (bits - 1)) - 1;
  int32_t lo = -(1 << (bits - 1));
  return v > hi ? hi : (v < lo ? lo : v);
}
static inline uint32_t __USAT(int32_t v, int bits)
{
  uint32_t hi = (uint32_t)((1u << bits) - 1u);
  return v < 0 ? 0u : ((uint32_t)v > hi ? hi : (uint32_t)v);
}
static inline uint32_t __QADD16(uint32_t a, uint32_t b)
{
  int32_t lo = __SSAT((int32_t)(int16_t)(a & 0xFFFFu) + (int32_t)(int16_t)(b & 0xFFFFu), 16);
  int32_t hi = __SSAT((int32_t)(int16_t)(a >> 16) + (int32_t)(int16_t)(b >> 16), 16);
  return ((uint32_t)(uint16_t)hi << 16) | (uint32_t)(uint16_t)lo;
}

#endif /* SUBDSP_H_ */
