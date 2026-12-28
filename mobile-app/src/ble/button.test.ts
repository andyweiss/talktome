import { describe, expect, it } from 'vitest';

import { BleButtonPolicy } from './button';

describe('BleButtonPolicy', () => {
  it('ignores duplicate press events', () => {
    const policy = new BleButtonPolicy();
    expect(policy.handle(true)).toBe('startTalk');
    expect(policy.handle(true)).toBeNull();
  });

  it('never locks: short taps and rapid double taps are momentary', () => {
    const policy = new BleButtonPolicy();
    for (let i = 0; i < 3; i++) {
      expect(policy.handle(true)).toBe('startTalk');
      expect(policy.handle(false)).toBe('stopTalk');
    }
  });

  it('a press on a target locked from the screen only unlocks it', () => {
    const policy = new BleButtonPolicy();
    expect(policy.handle(true, { lockedToTarget: true })).toBeNull();
    expect(policy.handle(false, { lockedToTarget: true })).toBe('unlockTalk');
    expect(policy.handle(true)).toBe('startTalk');
    expect(policy.handle(false)).toBe('stopTalk');
  });

  it('ignores a release when the accessory was not held', () => {
    const policy = new BleButtonPolicy();
    expect(policy.isHeld()).toBe(false);
    expect(policy.handle(false)).toBeNull();
    expect(policy.handle(true)).toBe('startTalk');
    expect(policy.isHeld()).toBe(true);
  });
});
