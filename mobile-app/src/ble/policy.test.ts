import { describe, expect, it } from 'vitest';

import {
  decodeButtonByte,
  matchesExpectedBleName,
  talkActionForButtonPress,
  talkActionForButtonRelease,
} from './policy';

describe('BLE button policy', () => {
  it('decodes the PTT-Z01 press and release bytes', () => {
    expect(decodeButtonByte(0x01)).toBe(true);
    expect(decodeButtonByte(0xab)).toBe(true);
    expect(decodeButtonByte(0x00)).toBe(false);
    expect(decodeButtonByte(0xcd)).toBe(false);
    expect(decodeButtonByte(0x02)).toBeNull();
  });

  it('starts talk on press', () => {
    expect(talkActionForButtonPress()).toBe('startTalk');
    expect(talkActionForButtonPress({ lockedToTarget: false })).toBe('startTalk');
  });

  it('does not start talk again while already locked to the accessory target', () => {
    expect(talkActionForButtonPress({ lockedToTarget: true })).toBeNull();
  });

  it('stops talk on every release, however short the press', () => {
    expect(talkActionForButtonRelease({})).toBe('stopTalk');
    expect(talkActionForButtonRelease({ unlockOnRelease: false })).toBe('stopTalk');
  });

  it('unlocks on release when the press hit a target locked elsewhere', () => {
    expect(talkActionForButtonRelease({ unlockOnRelease: true })).toBe('unlockTalk');
  });

  it('accepts the documented button name', () => {
    expect(matchesExpectedBleName('PTT-Z01')).toBe(true);
    expect(matchesExpectedBleName('ptt-z01')).toBe(true);
    expect(matchesExpectedBleName('Other')).toBe(false);
  });
});
