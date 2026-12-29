import { describe, expect, it } from 'vitest'
import { ago, label, money, parseAmount, qty } from './format'

describe('format', () => {
  it('shows rupees the Indian way', () => {
    expect(money(1234567.5)).toBe('₹12,34,567.50')
    expect(money(0)).toBe('₹0.00')
    expect(money(null)).toBe('-')
  })
  it('reads stock like a shopkeeper', () => {
    expect(qty(250, 'WEIGHT')).toBe('250 g')
    expect(qty(1500, 'WEIGHT')).toBe('1.5 kg')
    expect(qty(2000, 'VOLUME')).toBe('2 l')
    expect(qty(12, 'COUNT')).toBe('12 pcs')
  })
  it('accepts only sane typed amounts', () => {
    expect(parseAmount('150')).toBe(150)
    expect(parseAmount(' 150.5 ')).toBe(150.5)
    for (const bad of ['', '0', '-5', '1.234', 'abc', '1e3', '12,5', '1234567890']) expect(parseAmount(bad)).toBeNull()
  })
  it('describes time and labels', () => {
    const now = Date.parse('2026-12-29T10:00:00Z')
    expect(ago('2026-12-29T09:59:30Z', now)).toBe('just now')
    expect(ago('2026-12-29T09:15:00Z', now)).toBe('45 min ago')
    expect(ago('2026-12-27T10:00:00Z', now)).toBe('2 d ago')
    expect(label('OUT_FOR_DELIVERY')).toBe('Out for delivery')
  })
})
